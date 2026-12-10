# 单 KDBX：KDX-15 手动备份、恢复与明文导出父任务收口评审

- **任务 ID**：`KDX-15`（单 KDBX 手动加密备份、显式凭据恢复、旧数据受限隔离与逐次授权明文导出）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-15 满足全部退出条件（T22–T23），正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `fa505f49`。

---

## 1. 评审背景与交付物核查

KDX-15 负责单 KDBX 架构下手动加密备份、显式凭据恢复、旧 Monica 本地备份受限隔离通道，以及逐次授权明文导出全链路的实现与安全验证。该父任务完整覆盖了三大递进切片：
1. **`KDX-15-UI`（交互与表现层规范设计）**：完成手动备份（7 态）、手动恢复（9 态）与高危明文导出（9 态）三大工作流的规范设计；制定 16 项中英文规范文案；提供基于 M3 令牌的高对比度全屏自适应页面与 13 套独立静态 Preview；输出 10 个 UI 状态机单元测试。
2. **`KDX-15-A`（核心服务、机密策略与旧数据隔离通道）**：实现 `ManualBackupService` 与 `ManualRestoreService` 核心抽象；建立白名单与机密模式双重设置过滤策略；实现旧 Monica 备份业务条目纯内存受限隔离通道（`LegacyMigrationIsolationChannel`）；覆盖机密隔离、错误凭据拒绝与失败保护的 5 类 39 个 JVM 单元测试。
3. **`KDX-15-B`（逐次授权明文导出与生产接线验收）**：实现 `PlaintextExportService` 与 `PlaintextExportIdentityGate`（CSV/JSON/XML 直接流式输出、单次授权挑战/消费、逐条中断与不可撤回边界告知）；实现生产适配器 `ActiveVaultBackupAdapters.kt`（活动库只读加密快照、显式凭据复核器、内部 KDBX 原子替换与失败自动回滚）；设置页与数据库管理页正式接入生产流程；新增 24 个 JVM 用例（合计 73 用例通过）；在 `emulator-5554` 上完成 8 项端到端设备验收。

### 1.1 核心交付物核查表

| 交付切片 | 交付物类别 | 具体文件 / 产物路径 | 核心职责与设计实现 | 状态 / 验证 |
| :--- | :--- | :--- | :--- | :--- |
| **KDX-15-UI** | 交互规范与静态 Preview | [`docs/SINGLE_KDBX_KDX15_UI_DESIGN.zh-CN.md`](SINGLE_KDBX_KDX15_UI_DESIGN.zh-CN.md)、[`ActiveVaultBackupRestoreExportPreview.kt`](../app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportPreview.kt) | 25 种交互状态矩阵；16 项安全文案；13 套场景 Preview；深色高对比与小屏横屏防挤出 | 已交付 (`fa505f49`) |
| | 表现层状态机测试 | [`BackupRestoreExportUiStateTest.kt`](../app/src/test/java/takagi/ru/monica/ui/settings/kdx15/BackupRestoreExportUiStateTest.kt) | 状态转移、表单门禁、高危风险审查与结果映射断言 | **10/10 passed** |
| **KDX-15-A** | 核心契约与机密隔离策略 | [`ManualBackupContracts.kt`](../app/src/main/java/takagi/ru/monica/backup/ManualBackupContracts.kt)、[`BackupSecretPolicy.kt`](../app/src/main/java/takagi/ru/monica/backup/BackupSecretPolicy.kt) | 归档格式规范；白名单与机密模式双重检测，疑似机密直接中止且零字节输出 | 已交付 (`d3fa5323`) |
| | 归档打包与核心服务 | [`ManualBackupArchive.kt`](../app/src/main/java/takagi/ru/monica/backup/ManualBackupArchive.kt)、[`ManualBackupService.kt`](../app/src/main/java/takagi/ru/monica/backup/ManualBackupService.kt)、[`ManualRestoreService.kt`](../app/src/main/java/takagi/ru/monica/backup/ManualRestoreService.kt) | 流式写出 `vault.kdbx + manifest.json`；显式凭据七步校验序列；类型化失败返回 | 已交付 (`d3fa5323`) |
| | 旧数据隔离与解密 | [`LegacyMigrationIsolation.kt`](../app/src/main/java/takagi/ru/monica/backup/LegacyMigrationIsolation.kt)、[`LegacyArchiveDecryptor.kt`](../app/src/main/java/takagi/ru/monica/backup/LegacyArchiveDecryptor.kt) | 纯内存受限隔离通道；排除配置与敏感行；旧加密容器显式解密后即时零化 | 已交付 (`d3fa5323`) |
| | 核心 JVM 单元测试 | `BackupSettingsPolicyTest` (10)、`ManualBackupServiceTest` (8)、`ManualRestoreServiceTest` (16)、`BackupCoreIsolationGuardTest` (5) | 隔离守卫、白名单、格式校验、凭据拒绝与不可逆保护测试 | **39/39 passed** |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX15A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX15A_IMPLEMENTATION.zh-CN.md) | 记录核心边界、架构设计与单元测试矩阵 | 已交付 (`d3fa5323`) |
| **KDX-15-B** | 明文导出协议与服务 | [`PlaintextExportContracts.kt`](../app/src/main/java/takagi/ru/monica/backup/PlaintextExportContracts.kt)、[`PlaintextExportIdentityGate.kt`](../app/src/main/java/takagi/ru/monica/backup/PlaintextExportIdentityGate.kt)、[`PlaintextExportService.kt`](../app/src/main/java/takagi/ru/monica/backup/PlaintextExportService.kt) | 全库/分类/UUID 范围；CSV/JSON/XML 格式；逐次单用授权；直接写出 SAF 流与零本地明文文件；逐条中断截断 | 已交付 (`fa505f49`) |
| | 生产适配器与原子替换 | [`ActiveVaultBackupAdapters.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultBackupAdapters.kt) | 活动库只读加密快照；显式凭据校验器；内部 KDBX 原子替换、校验、重开与自动回滚 | 已交付 (`fa505f49`) |
| | 授权层与运行时扩展 | [`ActiveVaultRuntime.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt) | 扩展 `requestBackupExportLease` 专有租约 | 已交付 (`fa505f49`) |
| | 生产 UI 与正式接线 | [`ActiveVaultBackupRestoreExportFlow.kt`](../app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportFlow.kt)、[`SyncBackupScreen.kt`](../app/src/main/java/takagi/ru/monica/ui/screens/SyncBackupScreen.kt)、[`KeePassNativeDatabaseSettingsScreen.kt`](../app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeDatabaseSettingsScreen.kt) | 设置页接入三大入口；系统 SAF 选择器集成；恢复显式密码/密钥文件；明文导出逐次主密码/生物识别复核 | 已交付 (`fa505f49`) |
| | 专属测试与生产适配测试 | `PlaintextExportServiceTest` (14)、`PlaintextExportIsolationGuardTest` (3)、`ActiveVaultFileRestoreTargetTest` (7) | 涵盖范围过滤、格式转义、单次授权门禁、逐条截断、原子替换与回滚保护 | **24/24 passed** |
| | 实现记录与设备验收 | [`docs/SINGLE_KDBX_KDX15B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX15B_IMPLEMENTATION.zh-CN.md) | 包含 8 项模拟器验收步骤、logcat/沙盒扫描与 OOM 边界分析 | 已交付 (`fa505f49`) |

---

## 2. 核心架构与安全决策专项审计

### 2.1 关键架构决策审计表

1. **备份归档机密绝对隔离与只读快照机制（Secret-Free Backup Archive）**：
   - 归档文件（建议扩展名 `.monicabackup`）仅且必须包含两项：`vault.kdbx`（活动库原始加密字节）与 `manifest.json`（元数据与非秘密设置）；
   - `manifest.json` 经由 `BackupSettingsPolicy` 的白名单与机密模式双重审计，严禁打包主密码、密钥文件字节、会话缓存、派生密钥或设备密钥；
   - 密钥文件提示仅保留展示名称与安全 URI 提示，绝不包含内容；
   - 快照源 `ManualBackupSnapshotSource` 仅暴露只读加密流，不提供写入或密钥材料访问端口；读取时边写边计算 SHA-256 并实时核验。**审查通过**。
2. **恢复过程强制显式重新提供凭据，严密杜绝隐式会话或已存密钥**：
   - `ManualRestoreService` 仅消费调用方显式提交的 `RestoreCredentialMaterial`，绝无访问 `ActiveVaultRuntime`、当前活动会话、Room 加密凭据或已记住密钥文件的路径；
   - 恢复校验顺序严格执行：**显式凭据存在 → 归档路径与大小校验 → manifest 合法性校验 → 快照大小与 SHA-256 核验 → KDBX 头部签名核验 → 密钥文件要求匹配核验 → 显式凭据独立开库预校验 → 原子替换端口**；
   - 任何一步失败立即返回类型化错误，**绝对不把错误凭据或失败替换伪装为成功**。**审查通过**。
3. **活动库原子替换、磁盘重验、重开失败自动回滚机制**：
   - `FileActiveVaultRestoreTarget` 执行平台无关的内部 KDBX 文件原子替换；
   - 替换前校验只读来源与用户只读配置，外部 SAF 来源严格拒绝；比对磁盘基线修订，防止并发冲突；
   - 使用 `KeePassRawFileOperations.saveCopy` 执行 fsync 原子写；写入后重新计算磁盘文件 SHA-256；
   - 替换完成后重新从磁盘读取并用显式凭据调用 `onCommitted`（生产调用 `ActiveVaultRuntime.openRegisteredDatabase`）重新开库；
   - **任一环节失败（含 OOM、格式损坏、开库失败），立即将原文件字节回滚覆写原路径**，确保现有活动库分毫不差。**审查通过**。
4. **旧 Monica 本地备份受限内存隔离通道（Legacy Migration Isolation）**：
   - 旧版备份 ZIP 中的业务条目（密码、认证器、卡包、笔记、Passkey、回收站、附件）进入 `InMemoryLegacyMigrationIsolationChannel`；
   - `monica_config/`、`bitwarden_vaults`、`keepass_*`、`native_api_tokens` 等旧配置与秘密文件**完全排除，不进入隔离批次**；
   - 隔离通道标记为 `transientOnly = true`，**没有向 Room 或 KDBX 写入的任何接口**；
   - 旧 `MONICA_ENC_V1` 加密备份使用显式输入的旧密码在内存解密，解析后解密字节立即零化；
   - 旧数据恢复终态仅返回 `LegacyEntriesIsolated`，绝不触发活动库文件替换。**审查通过**。
5. **T23 逐次身份核验门禁（Per-Action Plaintext Export Identity Gate）**：
   - `PlaintextExportIdentityGate` 实现基于“挑战-应答”的单次授权机制；
   - 导出前调用 `begin(plan)` 生成绑定到“格式 + 范围 + 源修订”的 `PlaintextExportChallenge`，具有短暂 TTL（默认 120 秒）；
   - 用户必须通过当前物理在场的身份证明（强生物识别或显式重新输入主密码）获取单次 `PlaintextExportAuthorization`；
   - 导出服务在写入前执行 `consume` 销毁授权，过期、跨计划、重放均被严格拒绝；
   - **已解锁的活动会话本身不能直接授权明文导出**。**审查通过**。
6. **零应用侧明文临时文件与直接 SAF 流式写入**：
   - 条目由 `PlaintextExportService` 直接格式化并写入调用方传入的 SAF 目标 `OutputStream`；
   - 整个导出服务与生产适配器**绝不调用 `FileOutputStream`、`createTempFile`、`cacheDir` 或 `filesDir`**；
   - 逐条输出时通过 `PlaintextExportControl` 监听运行状态：用户取消、锁屏、会话失效或 IO 异常时，立即停止写入后续条目，安全关闭流，并返回 `Aborted` 或 `Failed` 以及已写条数与字节数，**绝不返回成功**。**审查通过**。
7. **不可撤回物理边界清晰告知与事后安全清理警示**：
   - 在 UI 与文案中明确告知沙盒外部物理边界：“已写入外部文件的内容物理上无法撤回，请手动删除”；
   - 导出成功后弹出醒目的红色安全清理警示，要求用户用后立即从外部存储永久删除明文文件；
   - 锁屏或中断时若产生部分写入，UI 状态机映射至 E08 状态并明确说明未撤回风险。**审查通过**。
8. **内存模型与大库异常安全边界**：
   - 显式凭据 `RestoreCredentialMaterial` 持有的 `CharArray` 与 `ByteArray` 在 `close()` 及 `finally` 块中显式执行 `fill('\u0000')` 与 `fill(0)`；
   - 针对超大 KDBX 文件解码可能引发的 `OutOfMemoryError`，在 `KotpassKdbxCredentialVerifier`、`ActiveVaultBackupBridge.verifyMasterPassword` 及 `FileActiveVaultRestoreTarget` 中均进行了捕获并映射为类型化安全失败（如 `Unavailable("out-of-memory")`），杜绝因内存受限导致应用直接崩溃或误判成功。**审查通过**。

---

## 3. 规格 T22–T23 退出条件逐项核对

依据单 KDBX 规格文档与实施跟踪表对备份、恢复与导出的核心要求：

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T22** | **手动备份与恢复** | • 备份为一致的加密 KDBX 快照与白名单允许设置；<br>• 绝不打包密钥文件、数据库密码或开库会话材料；<br>• 恢复必须重新显式提供凭据，不从当前会话或 Room 偷取；<br>• 七步严格校验，只读目标拒绝，失败自动回滚；<br>• 旧 Monica 备份业务条目受限内存隔离，不写 Room/KDBX。 | **通过**。<br>• 架构守卫：`ManualBackupService`、`ManualRestoreService`、`ActiveVaultFileRestoreTarget`、`BackupSecretPolicy`。<br>• 单元测试：`BackupSettingsPolicyTest` (10)、`ManualBackupServiceTest` (8)、`ManualRestoreServiceTest` (16)、`BackupCoreIsolationGuardTest` (5)、`ActiveVaultFileRestoreTargetTest` (7)。<br>• 模拟器证据：`emulator-5554` 成功备份生成规范归档（仅 vault.kdbx + manifest，SHA-256 一致，无密钥文件）；错误密码拒绝且源不变；正确密码恢复成功且哈希一致；旧备份 2 条业务条目成功隔离且不切换活动库。 |
| **T23** | **明文导出确认、取消、锁定、失败** | • 逐次身份核验门禁，单次授权绑定范围与源修订；<br>• 仅限所选内容（全库/分类/UUID）与指定格式（CSV/JSON/XML）；<br>• 直接流式写向指定目标输出，零应用侧明文中间文件；<br>• 用户取消、锁屏、会话失效立即停止新输出，截断并如实报告已写条数，绝不冒充成功；<br>• 明确告知外部物理无法撤回边界与清理提醒。 | **通过**。<br>• 架构守卫：`PlaintextExportIdentityGate`、`PlaintextExportService`、`PlaintextExportIsolationGuardTest`。<br>• 单元测试：`PlaintextExportServiceTest` (14) 验证范围选择、转义良构、逐次授权重放拦截、取消/锁定/IO 中断截断；`BackupRestoreExportUiStateTest` (10) 验证 9 态闭环与 E08 状态。<br>• 模拟器证据：`emulator-5554` 验证 CSV 导出需重新输入主密码，错误口令拒绝，正确口令直接写出，界面呈现高危清理警示；锁屏触发 0 字节截断并退回解锁页；`cache/` 与 `files/` 扫描无明文文件；`adb logcat` 无密码残留。 |

---

## 4. 全量测试与回归验证

本次收口评审核查了 KDX-15 全切片专属单元测试套件、UI 状态机测试、隔离守卫测试及模拟器端到端验收证据，确认 100% 绿灯通过：

### 4.1 JVM 专属单元测试（8 个测试类 73 用例，0 失败，0 错误）

- **KDX-15-A 备份核心与机密策略套件（4 类 39 用例全部通过）**：
  - `takagi.ru.monica.backup.BackupSettingsPolicyTest`：**10 passed**（允许设置白名单、机密键名正则拒绝、PEM 私钥特征拒绝、高熵 Hex/Base64 密串拒绝、JWT/JSON 结构拒绝、键名与值大小超限拒绝、未知非机密设置丢弃）；
  - `takagi.ru.monica.backup.ManualBackupServiceTest`：**8 passed**（加密 KDBX 快照写出、manifest 字段与 SHA-256 计算、密钥文件提示无敏感内容、疑似机密中止且输出 0 字节、快照源缺失或格式错误拒绝）；
  - `takagi.ru.monica.backup.ManualRestoreServiceTest`：**16 passed**（显式凭据必要性校验、篡改与路径穿越拒绝、快照哈希与签名校验、密钥文件要求匹配、正确凭据提交活动库、只读目标前置拦截、旧版备份进入隔离通道、旧加密备份错误密码拒绝、旧配置与机密行排除）；
  - `takagi.ru.monica.backup.BackupCoreIsolationGuardTest`：**5 passed**（源码守卫：核心类零 `password` 字段引用、零 Room DAO 引用、零 `SecurityManager`/`ActiveVaultRuntime` 耦合、零 Android 日志泄露）。
- **KDX-15-B 明文导出与生产适配套件（3 类 24 用例全部通过）**：
  - `takagi.ru.monica.backup.PlaintextExportServiceTest`：**14 passed**（无授权拒绝、授权重放拒绝、授权跨计划/跨范围拒绝、全库/分类/UUID 范围过滤、CSV 换行与引号转义、JSON 结构解析、KeePass 2 XML 节点解析、取消中断截断、锁屏中断截断、IO 异常截断、源修订变化拒绝、机密字段排除断言）；
  - `takagi.ru.monica.backup.PlaintextExportIsolationGuardTest`：**3 passed**（源码守卫：导出服务零 `FileOutputStream`/`createTempFile`/`cacheDir`/`filesDir` 调用、零 Room DAO 引用、零活动库写入端口暴露）；
  - `takagi.ru.monica.keepass.ActiveVaultFileRestoreTargetTest`：**7 passed**（正确凭据成功替换与重开验证、错误凭据拒绝且源文件不变、损坏快照拒绝、只读目标拒绝且源不变、源修订并发冲突拒绝、重开失败自动回滚原字节、旧数据隔离不触碰活动库）。
- **KDX-15-UI 表现层状态机套件（1 类 10 用例全部通过）**：
  - `takagi.ru.monica.ui.settings.kdx15.BackupRestoreExportUiStateTest`：**10 passed**（手动备份初始与流转、手动恢复显式凭据表单门禁、旧数据隔离感知与二次确认、明文导出配置流转与高危风险审查、逐次身份核验状态机、流式输出与取消截断状态映射、E08 外部物理不可撤回卡片状态断言）。
- **KDX-15 专属测试小计：73/73 全部通过**。

### 4.2 模拟器端到端验收证据（`emulator-5554`，Debug 构建）

根据 `SINGLE_KDBX_KDX15B_IMPLEMENTATION.zh-CN.md` 记录的完整现场验收：
1. **活动库备份**：导出生成 `Monica_Backup_20261024_100014.monicabackup`（1,957 字节），ZIP 内部仅含 `vault.kdbx`（1,421 字节）与 `manifest.json`，SHA-256 与界面严格一致，密钥文件字段声明为 null；
2. **错误凭据恢复**：输入错误口令，界面提示“凭据校验失败 / 原活动库未改变”，内部 KDBX 文件哈希与条目完全未动；
3. **正确凭据恢复**：显示来源文件名与 KDBX 条目数 1，确认恢复后界面提示“保险库恢复成功”，内部文件 SHA-256 与归档完全一致；
4. **旧备份隔离**：包含 2 个旧业务条目与 1 个配置文件的旧归档，UI 识别并提示“已隔离旧本地业务条目：2 条”，确认后提示“当前活动库：未切换活动库 / 已隔离 2 项”，`files/keepass` 无新数据库，活动库哈希不变；
5. **明文导出与身份门禁**：CSV 导出要求重新输入主密码，错误口令拦截，正确口令直接写出至 SAF 文件；成功后弹出红色安全清理警示；
6. **锁屏截断**：测试大库导出时锁屏，系统按单 KDBX 安全策略返回解锁页，目标文件为 0 字节截断；
7. **沙盒与日志审计**：`run-as` 扫描应用私有目录，`cache/` 与 `files/` 零 `.csv/.json/.xml/.tmp` 明文文件；`adb logcat -d` 未出现测试密码或条目机密；最终退出无 `AndroidRuntime` FATAL 异常。

### 4.3 编译与架构静态规范核查

- `./gradlew compileDebugKotlin --console=plain`：`BUILD SUCCESSFUL in 8s`（零错误，仅既有 Compose 弃用警告）；
- Room schema 与版本（`@Database(version = 84)`）保持不变；
- 共享 DAO 保持 0=1 守卫；
- FeatureFlags 保持全关；
- 无任何第三方未授权依赖引入。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：风险关卡 G1 仍不可判定通过**。
   - 依据：单 KDBX 架构的技术关卡 G1 属于全系统级里程碑，必须在完成全系统落盘/日志集成审计（KDX-17）以及 Release 构建/设备端到端验收（KDX-18）后统筹判定。
2. **超大库整库解码的内存限制与 OOM 保护**：
   - 在 30 MB 级别大库进行二次主密码复核时，kotpass 整库解码曾触发 `OutOfMemoryError`。当前已通过 `try-catch(OutOfMemoryError)` 捕获并映射为类型化安全失败（不崩溃、不导出、不误判成功）；
   - 前瞻建议：后续可考虑在 KDX-17 中评估针对 KDBX 头部的轻量凭据预校验方案，避免在主密码复核时全量加载整库对象。
3. **备份与恢复的内存承载限制**：
   - 当前备份与恢复服务将 KDBX 快照作为完整字节数组（`ByteArray`）在内存中流式写出或校验；对于一般密码库（数百 KiB 到数 MiB）性能优异，但若用户库中包含超大附件（数+ MiB），可能逼近 Android 进程堆上限。大库恢复失败会触发安全拒绝，现有库保持不变。
4. **E08 锁屏截断卡片的设备态呈现**：
   - 在模拟器锁屏测试中，由于既有单 KDBX 安全策略在锁屏瞬间撤销了主会话并退回启动解锁页，目标明文文件在写入前即被截断（0 字节），未在 UI 上直接驻留显示 E08 卡片；该状态的行为流转与截断逻辑已由专属 JVM 单元测试覆盖。
5. **旧数据受限隔离通道仅驻留内存**：
   - `InMemoryLegacyMigrationIsolationChannel` 定位为临时受限预览通道，进程杀死或退出后隔离批次不会持久化至磁盘；此设计杜绝了向本地磁盘泄露旧机密，符合架构安全规范。
6. **生物识别强认证在模拟器上的实操限制**：
   - 模拟器缺乏强生物识别硬件录入，现场验收主要通过重新输入主密码进行身份复核；`BiometricPrompt` 通道复用了经过项目验证的 `BiometricAuthHelper`。
7. **全系统综合落盘与 Release/R8 验证待统筹执行**：
   - 本次收口已完成核心功能与模拟器验收，全系统的数据库/WAL/SHM、全局偏好与日志落盘审计，以及 Release 混淆构建，由后续任务 KDX-17 与 KDX-18 统筹交付。

---

## 6. 收口裁决

综合上述审查事实与证据：
- **KDX-15-UI、KDX-15-A 与 KDX-15-B 交付物完备，严格遵守轻量化软隔离与 KeePass-Only 业务存储准则**；
- **核心架构决策经受了 73 个 JVM 单元测试及模拟器端到端真实验收的严密校验，0 失败，0 错误**；
- **备份归档彻底杜绝密钥材料与敏感配置泄露；恢复过程强制显式录入凭据且具备原子替换与自动回滚保障；旧数据实现纯内存受限隔离**；
- **明文导出具备严格的逐次身份核验门禁，直接写出外部流，沙盒零临时明文文件，截断保护完备且清晰界定物理边界**；
- **未改动 Room schema、未触碰共享 DAO、未改动 FeatureFlags、未破坏 0=1 守卫、未引入新依赖**；
- **裁决结果**：**同意 KDX-15 父任务正式收口，状态更新为 `已完成`**；**建议下一任务为进入 KDX-17（全系统落盘/日志集成审计与安全回归）**。
