# KDX-15-A 单 KDBX 手动加密备份与显式凭据恢复核心实现

- **任务 ID**：`KDX-15-A`
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`94d80463dc0d8a21c1de46233e477055a6a83452`
- **角色**：Android 备份/存储可靠性 / 架构安全
- **状态**：核心服务、恢复通道与 JVM 单元测试完成；生产 UI/SAF/KDBX 服务接线、设备验证与 T22 全链路判定未开始

---

## 1. 范围与边界

本次检查点只实现单 KDBX 手动加密备份与显式凭据恢复的**核心服务与隔离通道**，严格对齐 [T22 手动备份与恢复规范](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md) 与 [ADR 0004](adr/0004-keepass-only-business-storage.md)。

已实现：

1. 一致加密 KDBX 快照 + 非秘密应用设置的归档生成；
2. 显式重新提供密码/密钥文件的手动恢复；
3. 旧 Monica 备份业务条目的受限内存隔离通道；
4. 备份机密隔离、错误凭据拒绝、旧数据隔离与失败不可逆保护的 JVM 测试。

明确不在本次范围：

- KDX-15-B 逐次授权明文导出；
- KDX-17 全系统落盘/日志审计；
- 生产导航图、设置页、SAF 选择器与 UI 状态机接线；
- Room schema/DAO/数据库版本变更；
- 旧 Monica 主密码/MDK、旧本地业务数据或旧备份业务条目的自动迁移。

---

## 2. 核心架构

### 2.1 备份服务

`ManualBackupService` 只依赖两个抽象：

- `ManualBackupSnapshotSource`：返回 `ReadOnlyKdbxSnapshot`，只暴露一次性加密 KDBX 输入流、显示名、条目数与密钥文件提示；**没有写入、密码、密钥文件字节或会话访问端口**。
- `NonSecretSettingsSource`：由调用方提供非秘密设置候选值，服务通过白名单与机密模式校验后才能写入归档。

备份过程直接在目标 `OutputStream`（生产环境为 SAF 输出流）中流式写出 ZIP，不创建应用私有明文中间文件。快照以 64 KiB 缓冲读取，边写边计算 SHA-256 与长度，随后写入 manifest。备份失败时源库只读字节不变；目标端可能留下不完整归档，需由 UI 按 B07 说明引导用户重试/清理。

### 2.2 恢复服务

`ManualRestoreService` 只接受调用方显式构造的 `RestoreCredentialMaterial`：

- 没有访问 `ActiveVaultRuntime`、`SecurityManager`、当前活动库会话、Room 加密密码或已记住密钥文件的路径；
- 校验顺序为：显式凭据存在 → 归档格式/路径/大小 → manifest → 快照大小与 SHA-256 → KDBX 签名 → 密钥文件要求 → 显式凭据重新开库校验 → 原子替换端口；
- 任意一步失败都返回类型化失败，**不会把错误凭据或提交失败伪装为成功**；
- 目标为只读位置时，在凭据校验前拒绝恢复为可写活动库；旧数据隔离不写入活动库，因此不受此限制。

`ActiveVaultRestoreTarget` 是生产接线契约：实现方必须原子替换，并在返回 `Failed` 时保持现有数据库不变；本检查点用测试替身验证调用边界，实际 KDBX 原子替换接线留给后续检查点。

### 2.3 旧数据隔离

旧 Monica 备份 ZIP 的业务条目按路径分类后进入 `LegacyMigrationIsolationChannel`：

- 只接收密码、认证器、卡包/证件、笔记、Passkey、回收站、附件与其他业务历史等条目；
- `monica_config/`、`webdav_connection`、`bitwarden_vaults`、`keepass_*`、`native_api_tokens` 等配置或秘密文件**不进入隔离批次**；
- 默认实现 `InMemoryLegacyMigrationIsolationChannel` 只保存在内存，`transientOnly = true`，没有 apply/import/Room 写入方法，并支持 `release()`/`clear()` 零化字节；
- 旧备份为 `MONICA_ENC_V1` 加密容器时，`MonicaLegacyBackupDecryptor` 使用显式密码在内存中解密，解密得到的 ZIP 在解析后立即零化；错误密码返回拒绝，不产生隔离批次；
- 纯旧备份恢复结果只有 `LegacyEntriesIsolated`，绝不会调用活动库替换端口。

---

## 3. 归档格式

扩展名建议：`.monicabackup`。ZIP 包含且仅包含两个条目：

| 条目 | 内容 | 约束 |
| :--- | :--- | :--- |
| `vault.kdbx` | 当前活动库的一致加密 KDBX 原始字节 | 必须匹配 KDBX 签名；边写边计算 SHA-256；最大 512 MiB |
| `manifest.json` | 格式版本、创建时间、库显示名、条目数、快照长度/SHA-256、密钥文件名称/URI 提示、白名单设置 | 最大 1 MiB；未知/额外条目、重复条目、路径穿越一律拒绝 |

`manifest.json` 不包含：主密码、密钥文件字节/副本、数据库加密密码、开库会话缓存、派生密钥、设备密钥、恢复令牌。密钥文件提示只允许 `displayName` 与无 user-info、无 query、无 fragment 的 `content://`/`file://` URI。

归档读取会重新校验：

- `format == monica.single-kdbx.manual-backup` 且版本为 1；
- `containsCredentialMaterial`、`containsKeyFileBytes`、`containsSessionCache` 必须为 false；
- manifest 中的设置重新通过白名单与机密模式检查，未知 key 视为篡改；
- 快照长度与 SHA-256 必须匹配；
- 快照必须以 KDBX 签名开头。

---

## 4. 机密隔离策略

`BackupSettingsPolicy` 采用**白名单 + 机密模式拒绝**：

- 仅允许语言、主题、自动锁定、自动填充开关、排序、卡包视图等非秘密标量设置；
- 键名归一化后包含 `password`、`passwd`、`secret`、`token`、`credential`、`privatekey`、`masterkey`、`apikey`、`keyfile`、`session`、`cookie`、`authorization`、`dek`、`mdk` 时直接中止备份；
- 值包含换行/NUL、PEM 私钥标记、64+ 位十六进制、128+ 位 Base64、JWT 形态或 JSON 结构字符时中止备份；
- 未知但非机密的新设置会被丢弃，避免上游新增设置破坏备份；
- 一旦发现疑似机密，归档写入尚未开始，目标输出保持 0 字节。

`ManualBackupService` 源码守卫测试确认其不引用 `RestoreCredentialMaterial`、`password`、Room DAO、`SecurityManager`、`ActiveVaultRuntime` 或日志 API。

---

## 5. 失败语义

| 场景 | 结果 | 现有库/源库 |
| :--- | :--- | :--- |
| 快照源不可用 | `SNAPSHOT_UNAVAILABLE` | 源库不变 |
| 快照非加密 KDBX | `NOT_AN_ENCRYPTED_KDBX` | 源库不变，目标 0 字节 |
| 设置/提示含机密 | `SECRET_MATERIAL_REJECTED` / `INVALID_KEY_FILE_HINT` | 源库不变，目标 0 字节 |
| 未提供显式凭据 | `CREDENTIALS_REQUIRED` | 不读取归档，不校验，不替换 |
| 错误凭据 | `CREDENTIAL_REJECTED` | 不调用替换端口，现有库不变 |
| 备份缺失密钥文件 | `KEY_FILE_REQUIRED` | 不校验，不替换 |
| 归档篡改/校验失败 | `INTEGRITY_FAILURE` | 不校验，不替换 |
| 只读目标 | `READ_ONLY_DESTINATION` | 不校验，不替换 |
| 替换端口失败 | `COMMIT_FAILED` | 替换端口契约要求现有库不变 |
| 旧业务备份 | `LegacyEntriesIsolated` | 仅内存隔离，不写 Room/KDBX |
| 旧加密备份密码错误 | `CREDENTIAL_REJECTED` | 不产生隔离批次 |

---

## 6. 实现文件

主源码：

- `app/src/main/java/takagi/ru/monica/backup/ManualBackupContracts.kt`
- `app/src/main/java/takagi/ru/monica/backup/BackupSecretPolicy.kt`
- `app/src/main/java/takagi/ru/monica/backup/ManualBackupArchive.kt`
- `app/src/main/java/takagi/ru/monica/backup/ManualBackupService.kt`
- `app/src/main/java/takagi/ru/monica/backup/ManualRestoreService.kt`
- `app/src/main/java/takagi/ru/monica/backup/LegacyMigrationIsolation.kt`
- `app/src/main/java/takagi/ru/monica/backup/LegacyArchiveDecryptor.kt`

测试：

- `app/src/test/java/takagi/ru/monica/backup/ManualBackupTestSupport.kt`
- `app/src/test/java/takagi/ru/monica/backup/BackupSettingsPolicyTest.kt`（10）
- `app/src/test/java/takagi/ru/monica/backup/ManualBackupServiceTest.kt`（8）
- `app/src/test/java/takagi/ru/monica/backup/ManualRestoreServiceTest.kt`（16）
- `app/src/test/java/takagi/ru/monica/backup/BackupCoreIsolationGuardTest.kt`（5）

---

## 7. 验证结果

```text
./gradlew compileDebugKotlin --console=plain
→ BUILD SUCCESSFUL

./gradlew testDebugUnitTest --tests 'takagi.ru.monica.backup.*' --console=plain
→ BUILD SUCCESSFUL
→ BackupCoreIsolationGuardTest: 5 tests, failures=0
→ BackupSettingsPolicyTest: 10 tests, failures=0
→ ManualBackupServiceTest: 8 tests, failures=0
→ ManualRestoreServiceTest: 16 tests, failures=0
→ 合计 39 tests, 0 failures
```

覆盖行为：

- 备份包含唯一加密快照、SHA-256、白名单设置，且不含密钥文件字节/条目；
- 机密设置、机密值、user-info/query URI 提示在写归档前拒绝；
- 明文快照、源不可用、非法数据库 ID 失败关闭；
- 未显式提供凭据、错误凭据、密钥文件缺失、归档篡改、只读目标均不触发替换；
- 替换失败不伪装成功且现有库保持原状；
- 旧业务备份进入内存隔离，配置/秘密文件被排除，替换与校验端口调用次数为 0；
- 旧加密备份必须使用显式密码，错误密码拒绝且不产生批次；
- 凭据对象 `toString()` 脱敏，关闭后不可再读取。

未执行：生产 KDBX 服务/SAF/UI 接线、设备或模拟器备份恢复、Release/R8、真实大库与进程死亡验证。

---

## 8. 不变量与残余风险

保持不变：

- Room schema、实体、历史迁移与共享 DAO 未修改；基线实际 `@Database(version = 82)`，本次未改动（任务描述中的 84 与基线实际不一致，按实际基线保持）；
- `FeatureFlags.ENABLE_BITWARDEN / ENABLE_MDBX / ENABLE_NEARBY_SYNC / ENABLE_KEEPASS_REMOTE_SYNC / ENABLE_PASSWORD_BOUND_NOTES` 未修改，源码守卫确认仍为 false；
- 未修改 Bitwarden/MDBX/附近同步/KeePass 远端同步组件；
- 未提交、未推送。

残余风险：

1. **生产接线未完成**：核心服务尚未接入 `KeePassKdbxService` 只读快照、SAF 文件选择器、设置页和导航图；`ActiveVaultRestoreTarget` 的实际原子替换实现待后续检查点。
2. **恢复内存占用**：当前核心恢复会读取整个归档到内存，并保留加密快照共享给校验与替换端口；超大库需在生产适配器中改为受控流/加密临时文件策略。
3. **目标端半写文件**：备份写 SAF 失败时无法物理撤回已写出的不完整归档；源库不受影响，UI 必须明确提示清理/重试。
4. **旧数据隔离仅在内存**：进程重启后隔离批次丢失，尚无受限持久化迁移预览或加密落盘方案；不自动应用、不写 Room 是当前安全取舍。
5. **旧备份布局覆盖有限**：按现有 Monica ZIP 路径模式识别；未知旧布局会失败关闭为未识别归档。旧备份若使用密钥文件而非密码加密，本检查点不支持。
6. **T22/G1 未全链路判定**：核心层退出条件已由 JVM 测试覆盖，但生产接线、设备/Release 验证与 KDX-17 全系统审计未完成，不宣称 T22 或 G1 整体通过。

---

## 9. 下一检查点

建议进入 **KDX-15-B：逐次授权明文导出与 UI/生产接线**：

- 将 `ManualBackupService` 接入活动库只读快照与 SAF 输出；
- 将 `ManualRestoreService` 的显式凭据、旧数据隔离告知与 `ActiveVaultRestoreTarget` 接入正式设置页/导航；
- 实现 T23 逐次身份复核、SAF 直接流式明文输出、零应用侧明文临时文件与不可撤回提示；
- 在设备/模拟器完成备份、错误凭据、恢复、只读拒绝与旧数据隔离验收。

不得在未授权情况下开始 KDX-17 全系统落盘审计或其他下游任务。
