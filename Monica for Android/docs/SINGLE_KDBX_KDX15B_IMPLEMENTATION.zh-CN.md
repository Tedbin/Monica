# KDX-15-B 逐次授权明文导出与 KDX-15-A 生产接线

- **任务 ID**：`KDX-15-B`
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`d3fa5323`（KDX-15-A 已完成并本地提交）
- **角色**：Android 备份/存储可靠性 + Compose UI + 安全验证
- **状态**：T23 核心与生产入口、KDX-15-A 生产适配器、JVM 测试与模拟器验收完成；KDX-15 父任务仍为“进行中”，不宣称 T22–T23 或 G1 整体通过

---

## 1. 完成行为

### 1.1 逐次授权明文导出（T23）

新增 `backup/PlaintextExportContracts.kt`、`PlaintextExportIdentityGate.kt`、`PlaintextExportService.kt`：

- **范围**：`FullVault`、`Categories`（按 KDBX 组路径）、`Entries`（原生 UUID）；导出前由 `PlaintextExportPlanner` 读取活动库并展示预计条数。
- **格式**：CSV、JSON、KeePass 2 XML（未加密）。三种格式均在本服务内实现，不依赖缺失组件，也不会静默降级为其他格式。
- **逐次身份门禁**：
  - 每次导出必须先 `begin(plan)` 生成绑定到“格式 + 范围 + 源修订”的挑战；
  - 只有当前用户操作产生的 `PlaintextExportIdentityProof`（生物识别或重新输入主密码）才能换取单次授权；
  - 授权只能 `consume` 一次，过期、换范围、重放均被拒绝；
  - 活动库已解锁状态本身不能生成授权。
- **归档读取源**：生产适配器只通过 `ActiveVaultRuntime.currentSessionSnapshot()`、`requestBackupExportLease()`（`ActiveVaultPurpose.BACKUP_EXPORT`）和权威 `list` 读取活动 KDBX 会话；没有 Room、旧本地库或文件系统投影回退，也不触发 KDBX 写入。
- **零本地明文临时文件**：条目直接写入调用方提供的 SAF `OutputStream`；服务不调用 `FileOutputStream`、`createTempFile`、`cacheDir` 或 `filesDir`。
- **取消/锁定/写入失败**：每写一条前检查控制状态；用户中止、锁屏/会话失效或写入异常立即停止新输出、关闭流，返回 `Aborted`/`Failed` 与已写条数，绝不返回成功。
- **不可撤回告知**：UI 的 E08 明确展示“已写入外部文件的部分物理上无法撤回，请手动删除”；成功页展示红色清理警示。
- **机密边界**：导出内容只包含条目业务字段（标题、用户名、密码、URL、备注、组路径、自定义字段）；不包含主密码、密钥文件字节、会话材料或派生密钥。

### 1.2 KDX-15-A 生产接线

新增 `keepass/ActiveVaultBackupAdapters.kt`：

1. **只读加密快照适配器**
   - `ActiveVaultBackupBridge.openBackupSnapshot(databaseId)` 要求活动会话与目标库一致，申请 BACKUP_EXPORT 租约后读取注册源加密字节；
   - 快照 SHA-256 必须等于活动会话 `sourceRevision`，条目数通过同一租约读取；
   - 返回的快照关闭时零化内存中的加密字节；
   - 只读来源允许备份，不打开任何写端口。
2. **显式凭据校验器**
   - `KotpassKdbxCredentialVerifier` 只用调用方提供的密码/密钥文件重新解码 KDBX；
   - 错误凭据、损坏格式、内存不足分别映射为 `WrongCredentials`、`CorruptOrUnsupported`、`Unavailable`，不会伪装成功。
3. **活动库原子替换**
   - `ActiveVaultFileRestoreTarget` 在替换前重新校验显式凭据、拒绝只读来源与用户只读开关；
   - 读取并哈希当前内部 KDBX，校验源修订未变化；
   - `KeePassRawFileOperations.saveCopy` fsync 后原子替换；
   - 替换后重新解码磁盘文件，并用同一显式凭据调用 `ActiveVaultRuntime.openRegisteredDatabase`；
   - 任一失败（含打开失败、OOM、修订冲突）回滚原字节并返回失败；现有库保持不变；
   - 外部 content URI 来源与内部只读设置均拒绝成为可写活动库。
4. **旧 Monica 备份**
   - `ManualRestoreService.inspect` 在不替换任何东西的前提下返回条目数、SHA-256、密钥文件要求或旧条目隔离数量；
   - UI 显示“已隔离旧本地业务条目 N 条”和“不恢复为本地库、不混入活动 KDBX”说明；
   - 用户确认后仍只在内存隔离通道暂存，不写 Room 业务行、不切换活动库。
5. **生产入口**
   - `设置 → Database & Backup` 新增“单 KDBX 手动备份与明文导出”三项入口：创建加密快照备份、从外部备份恢复、明文数据导出（高危）；
   - `KeePassNativeDatabaseSettingsScreen` 也提供同一组入口；
   - 备份成功展示 SHA-256 与“密钥文件未打包”提醒；
   - 恢复流程强制显式输入主密码和/或选择原密钥文件；密钥文件字节仅按本次尝试读取，使用后零化；UI 不持久化凭据。
6. **SAF**
   - 备份使用 `CreateDocument("application/octet-stream")`；
   - 明文导出按格式使用 `text/csv`、`application/json`、`application/xml`，文件名保留正确扩展名；
   - 恢复使用 `OpenDocument`，每次校验/恢复重新打开输入流，不缓存归档明文。

---

## 2. 修改文件

主源码：

- `app/src/main/java/takagi/ru/monica/backup/PlaintextExportContracts.kt`（新增）
- `app/src/main/java/takagi/ru/monica/backup/PlaintextExportIdentityGate.kt`（新增）
- `app/src/main/java/takagi/ru/monica/backup/PlaintextExportService.kt`（新增）
- `app/src/main/java/takagi/ru/monica/backup/ManualBackupContracts.kt`（新增 `ManualRestoreInspection`）
- `app/src/main/java/takagi/ru/monica/backup/ManualRestoreService.kt`（新增只检查不提交的 `inspect`）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultBackupAdapters.kt`（新增生产适配器）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt`（新增 BACKUP_EXPORT 租约入口）
- `app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportFlow.kt`（新增生产 Compose 流程）
- `app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportPreview.kt`（身份门禁接入真实生物识别回调）
- `app/src/main/java/takagi/ru/monica/ui/screens/SyncBackupScreen.kt`（正式入口）
- `app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeDatabaseSettingsScreen.kt`（正式入口）

测试：

- `app/src/test/java/takagi/ru/monica/backup/PlaintextExportServiceTest.kt`（14）
- `app/src/test/java/takagi/ru/monica/backup/PlaintextExportIsolationGuardTest.kt`（3）
- `app/src/test/java/takagi/ru/monica/keepass/ActiveVaultFileRestoreTargetTest.kt`（7）
- 既有 KDX-15-A 39 个 backup 用例保持通过
- 既有 KDX-15 UI 状态测试 10 个保持通过

未修改：Room schema/版本（保持 82）、共享 DAO、历史迁移、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远端同步、Gradle/Manifest。

---

## 3. 验证结果

### 3.1 编译与单元测试

```text
./gradlew compileDebugKotlin --console=plain
→ BUILD SUCCESSFUL

./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.backup.*' \
  --tests 'takagi.ru.monica.keepass.ActiveVaultFileRestoreTargetTest' \
  --tests 'takagi.ru.monica.ui.settings.kdx15.*' --console=plain
→ BUILD SUCCESSFUL
→ 8 个测试类，共 73 个用例，0 failures / 0 errors

BackupCoreIsolationGuardTest          5
BackupSettingsPolicyTest             10
ManualBackupServiceTest               8
ManualRestoreServiceTest             16
PlaintextExportIsolationGuardTest     3
PlaintextExportServiceTest           14
ActiveVaultFileRestoreTargetTest      7
BackupRestoreExportUiStateTest       10
```

覆盖：

- 无授权、授权重放、授权绑定错误范围、授权过期均拒绝；
- 全库/分类/UUID 范围过滤；
- CSV 转义、JSON 结构、KeePass XML 良构；
- 取消、锁定、写入异常截断且不返回成功；
- 源修订变化失败关闭；
- 服务与适配器不创建应用侧明文临时文件、不引用 Room 业务 DAO；
- 正确显式凭据替换、错误凭据/损坏快照/只读目标/修订冲突不替换；
- 替换后打开失败回滚原字节；
- 旧数据隔离不触发活动库替换。

### 3.2 模拟器验收（emulator-5554，Debug APK）

1. 创建并打开测试 KDBX（1 条密码条目，主密码为测试值），首页显示活动库与条目。
2. 手动备份到 SAF `Downloads`：
   - 生成 `Monica_Backup_20261024_100014.monicabackup`（1,957 字节）；
   - ZIP 仅含 `vault.kdbx`（1,421 字节）与 `manifest.json`；
   - manifest SHA-256 与页面展示一致：`10355ada…43b37`；
   - manifest 声明 `containsCredentialMaterial/containsKeyFileBytes/containsSessionCache = false`，`keyFile = null`。
3. 错误密码恢复：
   - 提示“凭据校验失败 / 原活动库未改变”；
   - 内部 KDBX 仍可正常打开，文件哈希未变化。
4. 正确密码恢复：
   - R06 显示来源文件名与 KDBX 条目数；
   - 确认后半秒内显示“保险库恢复成功”，活动库条目数 1；
   - 内部文件 SHA-256 与备份 manifest 完全一致。
5. 旧 Monica 备份：
   - 构造含 2 个业务条目和 1 个 `monica_config` 配置的 ZIP；
   - UI 显示“已隔离旧本地业务条目：2 条”；
   - 勾选知晓后显示“当前活动库：未切换活动库 / 已隔离 2 项”；
   - `files/keepass` 未新增数据库文件，活动 KDBX 哈希不变。
6. 明文导出：
   - 首次 CSV 导出需重新输入主密码；错误主密码被拒绝且不打开 SAF；
   - 正确主密码后创建 `Monica_Plaintext_*.csv`，内容为表头 + 所选条目业务字段（密码值已人工确认一致，本文不记录明文），与所选范围一致；
   - 成功页展示红色“安全清理特别警示”；
   - JSON/XML 路径由单元测试覆盖。
7. 锁屏截断：
   - 在 300 条/7.5 MB 测试库上点击 SAF 保存后立即锁屏；
   - 应用按安全策略返回解锁页，目标明文文件为 0 字节（无任何条目写出）；
   - 未观察到部分写入，因此没有展示“已写入 N 条不可撤回”的 E08 页面；该状态由单元测试覆盖。
8. 明文临时文件与日志：
   - `run-as` 扫描 `cache/`、`files/`，未发现 `.csv/.json/.xml/.tmp` 明文导出文件；
   - `adb logcat -d` 未出现测试密码、条目密码或主机密；
   - 最终验收运行 `AndroidRuntime` 无 `FATAL EXCEPTION`。

测试结束后已删除设备 `Downloads` 中的明文测试文件与临时大库，并恢复原始 1 条目测试库。

---

## 4. 残余风险与未完成项

1. **E08 设备态未直接展示**：屏幕锁定会按既有单 KDBX 安全策略撤销会话并返回解锁页；本次锁屏测试在写入前完成截断（0 字节），未能在设备上观察到“部分已写 + E08 卡片”。取消/锁定/写入失败的截断与非成功语义由 JVM 测试覆盖。
2. **超大库二次复核内存**：30 MB 测试库的显式主密码复核触发过一次 `OutOfMemoryError`（kotpass 解码整库）。现已捕获 OOM 并安全失败（不崩溃、不导出、不误判成功），但尚未用 30 MB 库重新完整验证；建议在 KDX-17 评估页头级凭据校验或流式解码。
3. **备份/快照内存模型**：只读快照仍以完整加密字节承载，恢复服务也读取归档到内存；超大库可能触发 OOM 安全失败。KDX-15-A 已记录该风险。
4. **恢复后打开依赖显式凭据再次解码**：成功后由恢复目标的显式凭据重新打开活动库；若库超大或内存不足，会回滚原库并返回失败，不会伪装成功。
5. **旧数据隔离仍仅内存**：进程重启后隔离批次丢失；UI 文案说明为受限预览，未提供持久化迁移清单。
6. **生物识别未在模拟器实测**：模拟器未录入强生物识别，设备验收使用主密码复核；`BiometricPrompt` 路径复用项目既有 `BiometricAuthHelper`，仅接受强生物识别。
7. **Release/R8、真实设备、超大库、真实进程死亡**未验证。
8. **T22–T23/G1**：核心与生产接线已具备证据，但 KDX-17 全系统落盘/日志审计与 KDX-18 Release 验收未完成，不宣称整体通过。

---

## 5. 下一检查点

建议进入 **KDX-15-CLOSE 收口评审**（核对 T22/T23 的设备证据与残余风险），或在用户授权下直接进入 **KDX-17** 全系统落盘/日志审计。不得自动开始 KDX-17/18 或其他未授权任务。
