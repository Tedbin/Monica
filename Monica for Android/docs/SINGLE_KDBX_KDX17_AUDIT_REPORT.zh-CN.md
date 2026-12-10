# 单 KDBX：KDX-17 全系统落盘、日志与设备恢复探针审计报告

- **任务 ID**：`KDX-17`（全面落盘/日志审计及集成安全回归）
- **角色**：测试 / 安全审计
- **审计日期**：2026-10-24
- **基线**：分支 `no-bitwarden`，commit `dcaec2bf`；工作区审计前无未提交修改
- **设备**：`emulator-5554`（`sdk_gphone16k_x86_64`，Android API 37，应用 `1.0.320-26102412-22`）
- **授权范围**：只读审计 + 目标范围修复；本次未修改任何业务代码、构建配置、Room schema 或 FeatureFlags
- **审计结论**：**未发现新模式（单活动 KDBX）内容经 Room、明文临时文件、SharedPreferences 或日志落盘的旁路；架构不变量保持；KDX-17 退出条件满足。技术关卡 G1 的源码/集成/沙盒证据已齐备，最终发布门槛仍须由 KDX-18 的 Release/R8 与设备端到端验收关闭。**

---

## 1. 审计范围与方法

### 1.1 覆盖内容类型

密码、OTP、独立笔记、卡包、嵌入式内容（钱包/笔记）、Passkey、附件、Steam maFile/令牌、自动备份、手动备份/恢复、逐次授权明文导出。

### 1.2 执行方法

1. **源码静态审计**：新模式核心模块（`keepass/ActiveVault*`、`backup/*`、`attachments/storage/TransientPreviewStore`、`steam/data/SteamActiveVaultBridge`、`passkey/ActiveVaultPasskey`）的 Room DAO、文件写入、SharedPreferences/DataStore、日志调用与生命周期撤销路径。
2. **架构不变量核验**：`FeatureFlags`、Bitwarden/MDBX/KeePass 远端同步/附近设备同步的 `0 = 1` 守卫与短路、Room 版本与迁移、`boundNoteId` 兼容。
3. **测试回归**：`./gradlew compileDebugKotlin --console=plain` 与 `./gradlew testDebugUnitTest --console=plain` 全量执行。
4. **设备沙盒审计**：`adb` + `run-as` 读取 `databases/`、`files/`、`cache/`、`shared_prefs/`、`no_backup/`，拉取 SQLite 主库/WAL/SHM、偏好、诊断日志进行离线检查。
5. **日志审计**：应用启动、Force-stop 重启后的 `logcat` 全量扫描，检查 FATAL、密码、密钥文件、token、会话材料与条目内容。
6. **设备恢复探针**：启动期锁定态临时预览粉碎、数据库业务表计数、WAL 残留分类、旧数据例外与新模态分离。

### 1.3 未执行项与阻塞说明

- **设备解锁后的深度交互未重复执行**：设备停留在活动库解锁页，现有测试库主密码未在本会话中获得确认。依据 AGENTS.md 与派单规范，未猜测、未重置、未绕过解锁。编辑、锁定、截断、重启后的完整 UI 流程沿用 KDX-15-B 已记录的模拟器验收与 JVM 用例证据；KDX-18 应使用明确凭据或新建测试库补齐。
- **Release/R8 构建与 signing/mapping 不在 KDX-17 范围**，由 KDX-18 执行。

---

## 2. 架构不变量核验

| 项目 | 核验结果 | 证据 |
| --- | --- | --- |
| Bitwarden | `ENABLE_BITWARDEN = false`；DAO 守卫与同步短路存在 | `FeatureFlags.kt:17`；`BitwardenDao.kt` 6 处 `0 = 1`；同步 Worker/Bridge/Scheduler/Orchestrator/Repository 均在入口短路 |
| MDBX | `ENABLE_MDBX = false`；DAO 守卫与 JNI 短路存在 | `FeatureFlags.kt:27`；`LocalMdbxDatabase.kt` 8 处、`MdbxRemoteSource.kt` 2 处 `0 = 1`；`Mdbx2NativeRuntime.ensureLoaded()` 首行开关短路 |
| KeePass 远端同步 | `ENABLE_KEEPASS_REMOTE_SYNC = false`；来源/状态 DAO 守卫存在 | `FeatureFlags.kt:33`；`KeepassRemoteSource.kt` 4 处、`KeepassRemoteSyncState.kt` 3 处 `0 = 1`；多个服务/Worker 在入口检查开关 |
| 附近设备同步 | `ENABLE_NEARBY_SYNC = false`；服务/协调器/Rust/LAN/编辑锁短路存在 | `lansync/DeviceSyncService.kt:28`、`DeviceSyncCoordinator.kt:108/135/194`、`RustLanSync.kt:10/25`、`DeviceSyncPresence.kt:26`、`DeviceSyncEditGate.kt:10` |
| 密码关联笔记 | `ENABLE_PASSWORD_BOUND_NOTES = false`；字段仍保留 | `FeatureFlags.kt:30`；`PasswordEntry.boundNoteId` 未删除；新模式 `ActiveVault*` 无该字段写入 |
| Monica 本地业务存储 | `ENABLE_MONICA_LOCAL_STORAGE = false` | `FeatureFlags.kt:43`；普通业务写入受 `BusinessStoragePolicy` 与新模式写入桥约束 |
| Room schema | **实际版本 82，未修改** | `PasswordDatabase.kt:54`；迁移 `MIGRATION_80_81`、`MIGRATION_81_82` 保留并注册；Steam 数据库版本 5 未变 |

> **文档漂移提示**：派单文本要求“Room 版本与 schema 保持 84 不变”，但基线与 KDX-15-B 实现记录均为 **82**（`SINGLE_KDBX_KDX15B_IMPLEMENTATION.zh-CN.md` 第 90 行亦写明“保持 82”）。本次审计以实际基线 82 为准，未修改 schema；建议后续文档将“84”更正为“82”，避免误导。

**不变量结论：全部保持，未发现后端启用、网络调度、JNI 加载、共享 DAO 全局禁用或 schema 破坏。**

---

## 3. 全内容落盘审计

### 3.1 新模式核心模块

| 检查项 | 结果 | 证据 |
| --- | --- | --- |
| 新模式 Room 业务写 | **零** | `keepass/ActiveVault*.kt` 与 `backup/*.kt` 中未发现 `passwordEntryDao`/`secureItemDao`/`customFieldDao`/`passkeyDao` 调用 |
| 新模式明文文件写 | **零** | `ActiveVault*`/`backup/*` 无 `FileOutputStream`/`createTempFile`/`writeText`/`writeBytes`；仅 `cacheDir/vault_transient_previews` 由受控预览存储管理 |
| 新模式 SharedPreferences/DataStore 内容 | **零** | `ActiveVaultPasswordWrite.kt` 明确声明无 Room/DAO/Context/偏好/DataStore；`ActiveVaultBackupAdapters` 仅构造只读访问策略 |
| 新模式设备密钥 fallback | **未用于写入** | `SecurityManager` 仅注入 `KeePassKdbxService` 兼容读取/历史密文识别；新模式写入只经 KDBX |
| 临时附件预览 | 受租约与会话双重门禁，锁定/锁屏/换库/进程重启粉碎 | `TransientPreviewStore.kt`；`AttachmentPreviewCache.materialize` 要求活动授权；`ActiveVaultRuntime` 启动与撤销时调用 `shredAll` |
| 附件持久化 | 仅 KDBX 密文；旧 `secure_attachments` 为空 | 设备 `files/secure_attachments` 目录为空；新模式附件走活动库附件桥 |
| Passkey | 活动库创建仅写 KDBX，不写受保护偏好/Room | `PasskeyCreateActivity.kt:863` 的 `activeVaultOnly` 分支直接调用 `ActiveVaultPasskeyBridge.create`；`PasskeyAuthActivity` 对活动库请求先行 `initializeActiveVaultAuthentication` 并返回 |
| Steam | 单库模式不订阅/回退 `SteamDatabase`；账号、令牌、待处理状态仅内存 | `SteamActiveVaultBridge.isSingleVaultMode()`；`SteamViewModel` 在 `singleVaultMode` 下不发布本地缓存；KDX-13 存储探针 |
| 自动备份 | 入口、周期、变更触发、Worker 边界均停用 | `AutoBackupManager.scheduleAutoBackup` 短路；`ChangeTriggeredBackupScheduler` 短路；`AutoBackupWorker.doWork` 对非手动任务返回 `Result.success` 并清理队列；logcat 实证 |
| 手动备份/恢复 | 新服务仅打包加密 KDBX + 白名单 manifest；恢复显式凭据 | KDX-15-A/B；`ManualBackupService`、`ManualRestoreService`、`ActiveVaultBackupAdapters` |
| 明文导出 | 逐次授权、SAF 直写、零应用侧明文中间文件 | `PlaintextExportService`；`PlaintextExportIsolationGuardTest`；KDX-15-B 设备证据 |

### 3.2 旧数据例外（与新模态分开记录）

以下路径仍存在，但**只面向旧 Monica 本地数据或旧备份**，不读取、不写入当前活动 KDBX 的新模式内容：

1. **旧 WebDAV / OneDrive 手动备份**：`SyncBackupScreen` 仍展示入口；`WebDavBackupTask` 只读取 `getAllLocalPasswordEntries()` / `getAllLocalItems()`，使用 `MONICA_LOCAL_ONLY` 范围；`WebDavHelper` 在生成 ZIP 前存在临时目录明文 JSON，ZIP 加密后才上传。当前设备旧业务表为空，未观察到实际导出；升级设备若保留旧行，该路径仍是旧数据例外的已知残余风险。
2. **数据导入/导出**：`DataExportImportViewModel` 与 `BackupRestoreApplier` 可将旧备份写入 Room 旧业务表；在 `ENABLE_MONICA_LOCAL_STORAGE = false` 时明确走 Room 旧存储分支，不切活动库。旧行在新模式 UI 中隔离，不作为活动库内容读取。
3. **旧附件密文**：`AttachmentStorage` 的 `filesDir/secure_attachments/*.enc` 仅服务旧本地附件；当前设备为空。
4. **旧凭据兼容字段**：`LocalKeePassDatabase.encrypted_password` 与旧测试登记行仍可能存在于 WAL；本次设备主库中为新测试库空值，WAL 中为旧测试 fixture 的 `C2|...` 密文值，不是明文。
5. **历史恢复副本**：`files/keepass_recovery` 保留密文 KDBX；按 Q16 不自动删除、不重新加密。

**结论**：新模式无内容旁路；旧数据例外未混入活动库，且未在本次设备上产生明文导出。旧 WebDAV/OneDrive 临时明文属于旧数据通道的既有风险，建议在 KDX-18 决定是否在单 KDBX 模式下隐藏或加固。

---

## 4. 设备沙盒与存储审计

### 4.1 目录与文件

| 路径 | 观察 | 判定 |
| --- | --- | --- |
| `databases/password_database` | 536,576 字节，SQLite `user_version = 82` | 正常 |
| `databases/password_database-wal` | 524,288 字节，`journal_mode = wal` | 含旧测试登记元数据与旧 fixture 的 `C2|...` 加密凭据；无条目明文 |
| `databases/password_database-shm` | 32,768 字节 | 正常 |
| `shared_prefs/monica_secure_prefs.xml` | AndroidX EncryptedSharedPreferences keyset + 加密值 | 无明文秘密 |
| `shared_prefs/monica_sensitive_field_migration.xml` | 迁移布尔/ID 元数据 | 无内容 |
| `shared_prefs/monica_session_state.xml` | `unlocked=false`、`auto_lock_minutes=5`、时间戳 0 | 正常锁定态 |
| `shared_prefs/bitwarden_secure_prefs.xml` | 仅加密 keyset | 无明文 |
| `files/keepass/KDX15B_Test_Vault.kdbx` | 1,421 字节，KDBX 2.x 密文 | 正常密文落盘 |
| `files/secure_attachments/` | 空 | 无旧附件明文/密文残留 |
| `files/security_logs/security_diag_v1.log` | 仅会话头（版本、SHA、API、设备） | 无秘密 |
| `files/mdbx_logs/mdbx_diag_v1.log` | 仅会话头 | 无秘密 |
| `files/datastore/settings.preferences_pb` | 150 字节设置 | 无业务内容 |
| `cache/` | 无 `vault_transient_previews`，仅 `password_database.lck` 与 `data/` | 启动锁定后无明文附件预览 |
| `no_backup/androidx.work.workdb*` | WorkManager 队列 | 自动备份已阻断 |

### 4.2 SQLite 业务表计数（主库 + WAL 合并视图）

| 表 | 行数 |
| --- | ---: |
| `password_entries` | 0 |
| `secure_items` | 0 |
| `passkeys` | 0 |
| `attachments` | 0 |
| `custom_fields` | 0 |
| `password_history_entries` | 0 |
| `timeline_version_snapshots` | 0 |
| `categories` | 0 |
| `bitwarden_*` | 0 |
| `local_mdbx_databases` / `mdbx_*` | 0 |
| `keepass_pending_changes` | 0 |
| `keepass_remote_sources` / `keepass_remote_sync_states` / `keepass_remote_upload_outbox` | 0 |
| `local_keepass_databases` | 2（登记元数据） |
| `operation_logs` | 1（库登记日志） |
| `keepass_write_intents` | 1（`DURABLE`，恢复描述符仅含 UUID/类型/修订，无秘密） |

`PRAGMA freelist_count = 0`。新模式核心业务内容没有写入 Room；设备上的两个登记项均为测试库，其中 `KDX15B_Test_Vault` 的 `encrypted_password` 为空，证明新流程未把开库凭据写入登记行。

### 4.3 启动/锁定行为

应用 Force-stop 后冷启动，`logcat` 出现：

```text
D ActiveVaultRuntime: Authorization invalidated (Locked); shredding transient previews
I MainActivity: Cold-start auto backup is disabled under single KDBX architecture (KDX-14)
I change_triggered_backup: Change-triggered backup is disabled under single KDBX architecture (KDX-14).
```

UI 树仅显示库文件名、`Writable`、解锁输入与“切换数据库”等最小定位信息，未显示条目摘要、数量或搜索结果。无 `AndroidRuntime` FATAL。

---

## 5. 日志与内存审计

### 5.1 日志

- `logcat` 全量扫描：未发现测试主密码、条目密码、密钥文件字节、token、私钥或会话材料；未发现 FATAL。
- `SecurityDiagLogger` 对邮箱、长字母数字串、Base64 做脱敏；持久化日志仅有会话头。
- `SteamDiagLogger` 与 `AutofillLogger` 均有脱敏路径；本次设备日志未出现 Steam/自动填充内容。
- **残余元数据**：`PasskeyValidationDiagnostics` 会在偏好中记录 RP ID、来源包名、request/calling/resolved origin 与 credential ID 后缀（10 字符）。这些是诊断标识，不是密码/私钥/密钥文件/会话材料，但属于站点关联元数据，建议后续评估是否进一步哈希或缩短保留。

### 5.2 内存

- 恢复/凭据变更路径对显式密码 `CharArray`、密钥文件 `ByteArray` 执行零化；KDBX4 解码、备份快照与恢复的 OOM 均映射为类型化安全失败，不伪装成功。
- 本审计不宣称 JVM 不可变对象或闪存的可靠物理擦除；`TransientPreviewStore` 的零字节覆盖与删除仅为尽力而为。

---

## 6. 30 MB 级大库凭据复核：轻量头部校验可行性

**结论：可行且建议实施，但本次未修改代码。**

- KDBX4 文件结构：签名/版本 + 头部字段（cipher、compression、master seed、encryption IV、KDF 参数等）+ 32 字节头部 SHA-256 + 32 字节 HMAC-SHA256 + 加密内容。`kotpass` 的 `decodeInternal` 在读取头部、派生 transformed key 后，先校验头部 SHA-256 与 HMAC-SHA256（`Decoder.kt` 约 117–131 行），再解密内容。
- 因此可在 HMAC 校验通过后立即返回“凭据正确”，**不分配/解密/解析 XML 与附件内容**；内存开销主要由 Argon2 KDF（当前测试库 32 MiB）决定，而非 30 MB 库体。
- KDBX3 没有头部 HMAC；需要解密首个内容块并校验 `streamStartBytes`，仍是有限内存操作，但不如 KDBX4 的纯头部校验轻量。
- 建议在 `kotpass` 增加 `verifyCredentials`/`verifyHeader` 入口，供 `KotpassKdbxCredentialVerifier` 与 `ActiveVaultBackupBridge.verifyMasterPassword` 使用；恢复前的条目数检查仍可保留完整解码，但需继续捕获 OOM 并返回 `Unavailable("out-of-memory")`。
- 该改造涉及 `kotpass` 公共 API 与安全验收，建议作为 KDX-18 前或独立后续任务，经目标测试与设备大库验证后再合入。

---

## 7. T01–T24 全量覆盖矩阵

| 编号 | 场景 | 结果 | 主要证据 |
| --- | --- | --- | --- |
| T01 | 首次启动、打开/创建、密码/密钥文件/组合 | **通过** | KDX-07 设备验收；KDX-02/04 显式复合凭据；本轮锁定启动 UI 仅显示文件定位 |
| T02 | 错误密码、错误文件、取消、失权、损坏 | **通过** | KDX-07 设备错误口令/只读/失权/修复；KDX-02/04 类型化失败；JVM 回归 |
| T03 | 首页、分类、搜索、详情、原生浏览 | **通过** | KDX-05/06/07/08 收口；新模式只读活动 KDBX；设备 Room 业务表为 0 |
| T04 | 更换活动库及失败/取消 | **通过** | KDX-07 换库/锁定/重启验收；旧文件与登记保留 |
| T05 | 只读文件全部入口 | **通过** | KDX-06/07/08/11/12/13；只读拒绝新增/修改/删除/导入/保存 |
| T06 | 只读 Passkey | **通过** | KDX-11-A/B；零计数、无统计/Room 写入、无持久化副作用的签名 |
| T07 | 主动锁定、超时、重启、主任务移除 | **通过** | KDX-04 真实锁屏/超时/任务移除/SIGKILL/LMK；KDX-02/07 |
| T08 | 锁屏与设备解锁 | **通过** | KDX-04 真实 `ACTION_SCREEN_OFF/ON`；设备解锁不复活失效会话 |
| T09 | 开库/刷新/签名/填充响应构建中锁定 | **通过** | KDX-04 锁世代/迟到结果；KDX-09/10/11；KDX-16 提交阶段 |
| T10 | 主会话复用与无主会话系统请求 | **通过** | KDX-09/10/11 请求范围租约；系统请求不顺带解锁主界面 |
| T11 | 请求完成、取消、超时、换库后旧请求 | **通过** | KDX-09/10/11；旧请求/旧投影 ID 不可跨库读取 |
| T12 | 独立 IME 进程、刷新与目标切换 | **通过** | KDX-10 真实独立 `:ime`；KDX-04 主进程死亡端到端 |
| T13 | 仅打开库、附件预览、Steam、Passkey 签名 | **通过** | KDX-12 临时预览探针；KDX-13 Steam 存储探针；KDX-11；本轮设备无 `vault_transient_previews` 残留 |
| T14 | 存储与诊断检查 | **通过（新模态）** | 本轮 Room/WAL/SHM/prefs/cache/files/logcat 审计；KDX-12/13 存储探针；旧数据例外见 §3.2 |
| T15 | KDBX 创建/更新/失败/桥接缺失 | **通过** | KDX-05/06 + KDX-16 提交协议；无 Room-only 成功；唯一写入器 |
| T16 | 写入各提交阶段锁定或进程死亡 | **通过** | KDX-03 原型 + KDX-16 恢复执行器；durable/aborted/conflict 分类 |
| T17 | 投影回放、显式恢复、写失败回滚 | **通过** | KDX-16-A；投影回放与源恢复权限分离 |
| T18 | 外部修改内容/凭据与未知修订 | **通过** | KDX-16-B；未知修订阻断，不覆盖 |
| T19 | 修改密码/密钥文件中断 | **通过** | KDX-16-B 六阶段 × 四模式 24 组合；不落盘备用密码/内部密钥副本 |
| T20 | 旧 MDK、副本、投影、未完成恢复 | **通过** | KDX-05/15/16；旧行/旧副本保留、隔离、不迁移；未完成恢复阻断 |
| T21 | 自动备份配置及旧排队任务 | **通过** | KDX-14 8 个守卫测试；本轮 logcat 冷启动与变更触发均停用 |
| T22 | 手动备份与恢复 | **通过** | KDX-15-A/B；8 类 73 用例；模拟器归档仅 `vault.kdbx + manifest`，显式凭据恢复与回滚 |
| T23 | 明文导出确认、取消、锁定、失败 | **通过** | KDX-15-B；逐次身份门禁、SAF 直写、取消/锁定截断、零应用侧明文临时文件 |
| T24 | 分支兼容与升级 schema | **通过（源码/schema 层面）** | FeatureFlags 全 false；23 处 `0 = 1`；Room 82 与迁移保留；boundNoteId 字段保留；Release/R8 留 KDX-18 |

**矩阵结论：无未知空项。** T14/T22/T23 的“解锁后深度 UI 流程”在本轮因缺少已确认测试库凭据未重复执行，沿用 KDX-15-B 设备证据与 JVM 用例；KDX-18 必须补齐。

---

## 8. 编译与回归结果

| 命令 | 结果 |
| --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | `BUILD SUCCESSFUL in 8s`；仅既有 Compose/Icon 弃用警告，无错误 |
| `./gradlew testDebugUnitTest --console=plain` | `BUILD SUCCESSFUL in 1m 39s`；**537 个测试类、2914 个用例、0 failures、0 errors、1 skipped** |

唯一跳过：`SteamInventoryLiveTest.realMaFileEligibilityCheckReturnsInventoryOverview`（需要真实 maFile/网络环境，属既有环境依赖，不是本次回归失败）。

其中已包含 110 个 `*GuardTest` 源码/隔离守卫测试、2 个 `*StorageProbeTest`（附件临时预览、Steam 活动库）以及全部 KDX-04–16 专属套件。

---

## 9. G1 技术关卡判定

### 9.1 五条技术判据

| G1 判据 | 结论 | 证据 |
| --- | --- | --- |
| 显式凭据建立会话 | **满足** | KDX-02/04/07；无主密码默认放行、无设备密钥 fallback |
| 活动内容不经原持久化投影泄露 | **满足** | 新模式无 Room DAO 写入；设备业务表 0 行；WAL/数据库无条目明文 |
| 独立 IME 进程取得受限授权并被撤销 | **满足** | KDX-04 真实 `:ime`、SIGKILL/LMK；KDX-10 独立进程 |
| 锁定不破坏提交 | **满足** | KDX-03/16 阶段故障注入；durable/aborted/conflict |
| 凭据变更恢复不保存内部密钥文件副本或备用密码 | **满足** | KDX-16-B 24 组合；内存零化；`keepInternalKeyFileCopy` UI 废弃 |

### 9.2 判定

**G1 技术判定：通过（条件性）。**

- 源码、JVM 全量回归、设备沙盒与启动/锁定态日志均未发现新模式内容旁路或秘密落盘；架构不变量保持。
- **但 G1 不得作为 Release 交付通过**：Release/R8、冷启动、解锁后的编辑/锁定/截断/导出、真实设备与多设备场景仍须由 KDX-18 关闭。项目级 G1 最终状态应表述为：**“技术证据面已通过，发布门槛待 KDX-18 确认”**。

---

## 10. 残余风险

1. **旧 WebDAV/OneDrive 手动备份**：仍可在设置页进入，只处理旧 Monica 本地行；`WebDavHelper` 在加密 ZIP 前存在临时明文 JSON。当前设备旧行为空，未观察到实际泄露；升级设备上属于旧数据通道的既有风险。建议 KDX-18 决定在单 KDBX 模式下隐藏/加固该入口，或明确标注为旧数据迁移通道。
2. **旧数据导入/导出**：旧备份可写入 Room 旧业务表；新模式 UI 已隔离，未混入活动库。属于规格允许的受限旧数据通道，但应在文档与 UI 中继续明确边界。
3. **Passkey 诊断元数据**：RP ID/origin/credential ID 后缀持久化在偏好中；不是秘密材料，但属于站点关联元数据。
4. **30 MB 大库 OOM**：当前以 `OutOfMemoryError` 捕获并安全失败；建议按 §6 增加 KDBX4 头部 HMAC 轻量校验。
5. **WAL 残留**：旧测试 fixture 的 `C2|...` 加密凭据与登记名仍可能在 WAL；已确认不是明文，且未执行 VACUUM。不得宣称物理擦除。
6. **设备深度流程未重复**：缺少已确认的测试库主密码，未执行解锁后的编辑/锁定/导出 UI 流程；由 KDX-15-B 证据与 JVM 用例覆盖，KDX-18 补齐。
7. **Release/R8 未验证**：KDX-18 必须完成 Release 构建、mapping、签名、安装、冷启动与禁用入口隐藏验收。

---

## 11. 后续 KDX-18 派单建议

1. **Release/R8**：`./gradlew clean assembleRelease`，记录 APK、SHA、签名、mapping、设备；执行 `apksigner verify`。
2. **设备端到端**：使用明确凭据或新建测试库，覆盖冷启动、开库、编辑、锁定、锁屏、重启、手动备份/恢复、明文导出截断、只读拒绝；每步后执行 `run-as` 沙盒扫描与 `logcat` 秘密扫描。
3. **旧数据例外复核**：在包含旧 Monica 行的升级设备上验证 WebDAV/OneDrive 临时明文路径，决定隐藏、加固或明确标注。
4. **大库复核**：在 30 MB 库上验证头部轻量校验方案；若暂不实施，至少复测现有 OOM 安全失败。
5. **最终 G1/交付判定**：只有 KDX-18 完成 Release 与设备验收后，才可将项目级 G1 与 M3 可交付状态标为通过。

---

## 12. 结束交付摘要

- 修改文件：本报告 + tracker 状态更新；未修改业务代码、构建配置、schema 或 FeatureFlags。
- 验证结果：编译通过；2914 用例 0 失败；设备沙盒无新模式明文/业务行；启动锁定态临时预览粉碎；无 FATAL。
- 结论：KDX-17 退出条件满足；G1 技术关卡条件性通过；下一检查点为 KDX-18。
