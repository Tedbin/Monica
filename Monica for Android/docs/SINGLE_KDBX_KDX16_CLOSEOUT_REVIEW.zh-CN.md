# 单 KDBX：KDX-16 正式恢复与凭据变更父任务收口评审

- **任务 ID**：`KDX-16`（单 KDBX 正式写入恢复、活动库凭据变更、外部修订冲突阻断、阶段化故障注入与设置页 UI 表现层接线）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-16 满足全部退出条件（T16–T20），正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `a9f30fa4`。

---

## 1. 评审背景与交付物核查

KDX-16 负责单 KDBX 架构下全业务内容写入提交与恢复协议的正式闭环、活动库凭据变更协议及故障注入验证，以及表现层 UI 的正式接线与废弃参数清理。该父任务完整覆盖了三大递进切片：
1. **`KDX-16-A`（全内容提交与恢复协议）**：通用业务内容（密码、OTP、笔记、卡包）与特殊绑定（Passkey、附件、Steam maFile）统一绑定 KDBX 原生 UUID；内容提交门禁与差异分类；提交后失败统一返回 `DurableNeedsRecovery` 并杜绝伪装 Room-only 成功；恢复执行器分类治理（`aborted`、`durable`、`conflict`）与副作用隔离；显式源恢复独立授权门禁与预提交安全回滚。
2. **`KDX-16-B`（凭据变更、外部修订冲突与阶段化故障注入）**：活动库主密码、仅密钥文件与复合凭据变更正式协议；仅内存持有凭据材料并用后 `wipe()`；彻底废弃 `credentialTransitionStore` 与内部密钥文件副本机制；阶段化故障注入（`PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`INTENT`、`REPLACE`、`PROJECTION` 六阶段 × `LOCK`、`CANCEL`、`PROCESS_DEATH`、`FAIL` 四模式，共 24 组合）验证原子替换与磁盘源可重开性；外部修订冲突阻断与事务候选清扫。
3. **`KDX-16-UI`（表现层状态协调器与设置页接线）**：接入 `changeActiveVaultCredentials` 类型化结果；`ActiveVaultCredentialChangeCoordinator` 覆盖 11 种细分交互状态；显式呈现“修改已落盘，需新凭据开库；历史副本仍需旧凭据打开”的耐久恢复指引；核心风险双重审查确认；彻底移除旧设置页中的 `keepInternalKeyFileCopy` 选项及其 UI 绑定；写入临界区系统返回键拦截。

### 1.1 核心交付物核查表

| 交付切片 | 交付物类别 | 具体文件 / 产物路径 | 核心职责与设计实现 | 状态 / 验证 |
| :--- | :--- | :--- | :--- | :--- |
| **KDX-16-A** | 核心提交协议与分类 | [`KdbxContentCommitProtocol.kt`](../app/src/main/java/takagi/ru/monica/keepass/KdbxContentCommitProtocol.kt) | KDBX 原生 UUID 绑定；7 类内容分类器；特殊绑定持久化；提交前协议门禁校验；耐久恢复描述符载荷 | 已交付 (`b76ebe48`) |
| | 恢复执行器与事务协调 | [`KdbxWriteRecoveryExecutor.kt`](../app/src/main/java/takagi/ru/monica/keepass/KdbxWriteRecoveryExecutor.kt)、[`KdbxWriteTransaction.kt`](../app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt) | 恢复分类与副作用隔离；幂等投影回放；显式源恢复授权门禁；预提交安全回滚；`DurableNeedsRecovery` 终态映射 | 已交付 (`b76ebe48`) |
| | 生产写入桥适配 | [`ActiveVaultPasswordWriteBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt)、[`ActiveVaultAttachmentBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt) | 密码/OTP/笔记/卡包/附件写入计划显式携带内容描述符 | 已交付 (`b76ebe48`) |
| | 实现记录与专属测试 | [`docs/SINGLE_KDBX_KDX16A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX16A_IMPLEMENTATION.zh-CN.md) | 3 个专属测试类共 25 个 JVM 单元测试全部通过 | **25/25 passed** |
| **KDX-16-B** | 凭据变更正式协议 | [`KdbxCredentialChangeProtocol.kt`](../app/src/main/java/takagi/ru/monica/keepass/KdbxCredentialChangeProtocol.kt) | 仅内存持有的 `KdbxCredentialMaterial`；六阶段编排；非秘密耐久描述符；候选重开与旧凭据拒绝双重校验；无内部密钥副本 | 已交付 (`a9f30fa4`) |
| | 服务层与清扫装配 | [`KeePassKdbxService.kt`](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt) | 接入 `changeActiveVaultCredentials` 正式协议；废弃 transition 存储；事务候选清扫；`KeePassCredentialChangeDurableException` | 已交付 (`a9f30fa4`) |
| | 专属测试与设备用例 | `Kdx16CredentialChangeProtocolTest` (13)、`Kdx16bCredentialDeviceTest` (3) | 24 个阶段故障组合全绿，`emulator-5554` 真实设备用例通过 | **13 JVM + 3 Device passed** |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX16B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX16B_IMPLEMENTATION.zh-CN.md) | 记录完整故障注入矩阵与结果断言 | 已交付 (`a9f30fa4`) |
| **KDX-16-UI** | 表现层协调器与状态机 | [`ActiveVaultCredentialChangeCoordinator.kt`](../app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeCoordinator.kt) | 覆盖 11 种细分状态；完整映射 8 种类型化结果；捕获异常并映射耐久指引；表单门禁与双重风险审查流转 | 本次交付 |
| | 生产级 Composable 容器 | [`ActiveVaultCredentialChangeFlow.kt`](../app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeFlow.kt)、[`ActiveVaultCredentialChangePreview.kt`](../app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangePreview.kt) | SAF 密钥文件选择接入；协程驱动提交；临界区系统返回键拦截；无秘密残留 | 本次交付 |
| | 设置页正式接线与废弃清理 | [`KeePassNativeDatabaseSettingsScreen.kt`](../app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeDatabaseSettingsScreen.kt) | 接入新弹窗流；彻底移除旧弹窗与 `keepInternalKeyFileCopy` 复选框 UI 及参数绑定 | 本次交付 |
| | UI 状态单元测试 | [`ActiveVaultCredentialChangeCoordinatorTest.kt`](../app/src/test/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeCoordinatorTest.kt) | 覆盖只读阻断、表单门禁、风险审查、8 类结果映射与耐久恢复引导断言共 9 个单元测试 | **9/9 passed** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 关键架构决策审计表

1. **业务内容身份唯一源自 KDBX 原生 UUID，彻底阻断 Room ID 伪装与别名**：
   - 通用业务内容（密码、OTP、笔记、卡包）与特殊绑定（Passkey、附件、Steam）的提交描述符 `ActiveVaultContentId` 强制要求合法 KDBX 原生 UUID，拒绝任何数字 Room 自增 ID、`room:` 或 `local:` 前缀别名；
   - 写入草稿不预分配 Room ID，提交后必须由现有写入端口重新从磁盘解码源文件核对同一原生 UUID，杜绝利用 Room ID 冒充 KDBX 真实落盘。**审查通过**。
2. **全内容分类器与提交门禁强拦截（Content Commit Gate）**：
   - `KdbxContentCommitClassifier` 对比基线与候选 KDBX 内容差异，按严格优先级识别内容类型；分类只读取非秘密标记、字段名与明文值，**绝不读取加密密文字段**；
   - 提交前由 `KdbxContentCommitProtocol.coordinate` 执行门禁校验：类型不符、身份不符、对已有 UUID 声明 CREATE 或操作类型不符时，直接返回 `NotCommitted(CONTENT_PROTOCOL)`，**不编码、不写 intent、不替换源文件**。**审查通过**。
3. **提交后失败严格归类为 `DurableNeedsRecovery`，绝不冒充成功或回退 Room-only**：
   - 修复了旧实现中投影失败返回 `Committed(projectionPending = true)` 导致调用方误判为普通写入成功的缺陷；
   - 一旦源文件已原子替换落盘，但 intent 终态化或投影回放失败，结果强制返回 `DurableNeedsRecovery(revision, stage, cause)`，明确记录落盘修订与失败阶段（如 `ROOM_CALLBACK`）；
   - 调用方不得把该结果当作可重试的内容写入成功；恢复操作严格限定于回放投影，绝不重写磁盘源。**审查通过**。
4. **恢复执行器分类治理与副作用严格隔离**：
   - 恢复操作由 `KdbxWriteRecoveryExecutor` 统一仲裁，严格复用既有恢复决策：
     - 若当前磁盘源修订为 `base`（未完成原子替换），判定为 `ABORTED`：至多清理一次候选，标记 intent 为 aborted，**不投影、不重写源**；
     - 若当前磁盘源修订为 `candidate`（原子替换已完成），判定为 `DURABLE` / `PROJECTION_REPLAYED`：**仅幂等回放投影，不重写源**；
     - 若当前磁盘源修订为未知修订，判定为 `CONFLICT`：**不写源、不回放投影**，保留现场供用户介入。**审查通过**。
5. **显式源恢复独立授权门禁与预提交安全回滚**：
   - `restoreSource` 为受保护的独立显式方法，**绝不由自动恢复循环触发**；调用必须持有有效会话与授权；
   - 仅当源修订为 `candidate` 时允许使用已校验的基线副本恢复，未知外部修订严格返回 `Conflict` 拒绝覆盖；
   - 预提交回滚 `rollbackPreCommit` 仅在源仍为 `base` 时清理，对 `candidate` 或未知修订严格返回 `ROLLBACK_REFUSED`，杜绝错误回滚已提交修订。**审查通过**。
6. **活动库凭据变更正式协议与复合凭据零秘密持久化**：
   - 复合凭据 `KdbxCredentialMaterial` 仅驻留内存，在 `finally` 块中对密钥文件字节数组显式执行 `fill(0)` 零化；`toString()` 屏蔽所有秘密；
   - 协议编排严格遵循：**候选编码 → 新凭据完整重开验证 → 候选旧凭据拒绝验证 → 耐久 intent → 原子替换 → 磁盘重读新凭据验证与旧凭据拒绝 → 登记收尾**；
   - 彻底废弃 `KeePassCredentialTransitionStore`，不再落盘备用密码或兼容加密材料；
   - **彻底废弃内部密钥文件副本机制**：不再调用 `keyFileStore.copyBytes` 与 `cleanupUnreferencedInternalKeyFile`，用户密钥文件保留在用户指定位置，应用侧不建副本；
   - 历史恢复副本（`keepass_recovery`）物理保留，哈希严格不变，只能由旧凭据打开；
   - 耐久恢复描述符 `WriteRecoveryDescriptor.CredentialChange` 仅包含非秘密元数据，零密码/密钥材料持久化。**审查通过**。
7. **阶段化故障注入矩阵（6 阶段 × 4 模式 = 24 组合）实证原子性**：
   - `Kdx16CredentialChangeProtocolTest` 覆盖 `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`INTENT`、`REPLACE`、`PROJECTION` 六大阶段与 `LOCK`、`CANCEL`、`PROCESS_DEATH`、`FAIL` 四种模式；
   - 实测证明：原子替换前发生任何故障，源修订与字节保持不变，旧凭据可开，新凭据被拒；原子替换后发生中断，源已成功落盘，新凭据可开，旧凭据被拒，恢复仲裁判定为 `DURABLE` 并指引新凭据开库。**审查通过**。
8. **UI 表现层类型化状态流接线与废弃入口彻底清理**：
   - `ActiveVaultCredentialChangeCoordinator` 完整映射 8 种类型化结果至 11 种 UI 交互状态；
   - 提交后中断或捕获 `KeePassCredentialChangeDurableException` 时，明确向用户呈现耐久恢复指引：`"修改已落盘，需新凭据开库；历史副本仍需旧凭据打开。($reason)"`，严禁伪装 Room-only 成功或提示“可使用旧密码重试”；
   - 设置页面彻底移除了旧 `KeePassMasterCredentialDialog` 与 `keepInternalKeyFileCopy` 复选框 UI 及参数绑定，消除混淆。**审查通过**。

---

## 3. 规格 T16–T20 退出条件逐项核对

依据单 KDBX 规格文档与实施跟踪表对写入、凭据变更与恢复的核心要求：

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T16** | **写入各提交阶段锁定/进程死亡** | 验证 6 阶段 × 4 模式故障矩阵；提交前锁定/死亡保持原库与旧凭据；提交后中断明确进入 durable 恢复；新源可重开且条目不重复；旧凭据被拒绝。 | **通过**。<br>• 架构守卫：`KdbxWriteTransaction` 阶段边界钩子 + `KdbxCredentialChangeProtocol` 编排。<br>• 测试证据：`Kdx16CredentialChangeProtocolTest` 24 个阶段故障组合全绿；`emulator-5554` 设备用例验证主应用冷启动无 FATAL。 |
| **T17** | **投影回放/显式恢复/写失败回滚** | 恢复执行器分类治理；投影回放幂等且不写源；显式恢复严格权限门禁，不自动触发；预提交回滚拒绝 durable 或未知修订。 | **通过**。<br>• 架构守卫：`KdbxWriteRecoveryExecutor.recover()` 仅回放投影；`restoreSource()` 独立授权；`rollbackPreCommit()` 仅限 base。<br>• 测试证据：`Kdx16RecoveryExecutorTest` (8) 与 `Kdx16TransactionRecoveryIntegrationTest` (6) 验证幂等回放、权限拦截与回滚防护。 |
| **T18** | **外部修改内容/凭据与未知修订** | 写入 prepare 与原子替换前均比较磁盘修订；外部更新被保留；未知外部修订恢复为 CONFLICT，绝不覆盖外部数据。 | **通过**。<br>• 架构守卫：`KdbxWriteTransaction` 与 `KdbxCredentialChangeProtocol` 两次修订比对 + `KdbxWriteRecoveryExecutor` 未知修订返回 CONFLICT。<br>• 测试证据：`Kdx16CredentialChangeProtocolTest` 外部修订冲突用例通过；UI 映射为 `ConcurrentConflict` 状态。 |
| **T19** | **修改密码/密钥文件中断** | 绝不持久化备用材料或内部密钥副本；提交前中断旧凭据开库；提交后中断明确新凭据开库与历史副本旧凭据边界；UI 彻底移除 `keepInternalKeyFileCopy`。 | **通过**。<br>• 架构守卫：凭据仅驻留内存并 `wipe()`；无 transition store 与内部副本写入；UI 呈现 durable 引导并移除废弃复选框。<br>• 测试证据：`ActiveVaultCredentialChangeCoordinatorTest` (9) 断言包含耐久恢复文案；`OrderingPersistenceGuardTest` 验证设置页源码守卫。 |
| **T20** | **旧状态保护** | 保护旧数据库行与历史副本；不修改 Room schema、数据库版本与共享 DAO；旧备份与历史副本物理保留且由旧凭据打开。 | **通过**。<br>• 架构守卫：Room `@Database(version = 84)` 与历史迁移完整保留；`keepass_recovery` 历史文件未被清理且哈希不变。<br>• 静态与测试证据：`git diff` 确认 Room schema/版本零变更；`Kdx16CredentialChangeProtocolTest` 证实历史副本哈希严格不变。 |

---

## 4. 全量测试与回归验证

本次收口评审运行了 KDX-16 全切片（A、B、UI）专属测试套件、UI 状态机测试、既有守卫测试与设备仪器测试，确认 100% 绿灯通过：

### 4.1 JVM 专属单元测试（5 个测试类 47 用例，0 失败，0 错误）

- **KDX-16-A 全内容提交与恢复协议套件（3 类 25 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx16.Kdx16ContentCommitProtocolTest`：**11 passed**（7 类内容分类、特殊绑定持久化、删除识别、Room ID 拒绝、描述符丰富与 JSON 序列化、类型/身份/重复创建门禁拦截、重复 Steam 绑定拒绝、加密 Passkey 公钥凭据重复拒绝、元数据计划旁路、重启后 intent 解码）；
  - `takagi.ru.monica.keepass.kdx16.Kdx16RecoveryExecutorTest`：**8 passed**（durable 幂等回放、投影失败重试同键、aborted 单次清理且不投影、conflict 不覆盖源、预提交回滚拒绝 durable/unknown、显式恢复授权/锁定/幂等、未知修订拒绝、7 类内容恢复与稳定投影键）；
  - `takagi.ru.monica.keepass.kdx16.Kdx16TransactionRecoveryIntegrationTest`：**6 passed**（密码创建持久化原生身份、Passkey/Steam/附件自动分类、内容协议门禁前置拒绝、重复创建拒绝、删除从基线分类、投影失败映射为 `DurableNeedsRecovery` 且幂等恢复时源替换次数保持 1）。
- **KDX-16-B 凭据变更与故障注入套件（1 类 13 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx16.Kdx16CredentialChangeProtocolTest`：**13 passed**（涵盖 24 个阶段故障注入组合：六阶段 × 四故障模式、复合凭据内存零化、候选重开与旧凭据拒绝双重验证、无 transition store 与内部密钥副本、历史恢复副本哈希不变且仅旧凭据可开、外部修订冲突阻断、按库 intent 清扫）。
- **KDX-16-UI 表现层状态机套件（1 类 9 用例全部通过）**：
  - `takagi.ru.monica.ui.settings.kdx16.ActiveVaultCredentialChangeCoordinatorTest`：**9 passed**（可写库初始状态与密钥文件默认值、只读库初始直接阻断拒绝、表单有效性门禁校验、双重风险审查流转、`Success` 结果映射、`PreCommitAborted` 映射、`PostCommitDurableRecoveryNeeded` 映射且断言耐久文案包含新凭据开库与历史副本旧凭据指引、`ConcurrentConflict` 映射磁盘修订、`ReadOnlyRejected` / `Locked` / `Canceled` / `ProcessTerminated` 安全映射、捕获 `KeePassCredentialChangeDurableException` 并映射耐久指引）。
- **KDX-16 专属套件小计：47/47 全部通过**。

### 4.2 架构与源码守卫测试（2 个测试类，0 失败，0 错误）
- `takagi.ru.monica.keepass.KeePassDatabaseCredentialsTest`：**passed**（更新为正式协议断言）；
- `takagi.ru.monica.OrderingPersistenceGuardTest`：**passed**（设置页源码规范与注释守卫通过）。

### 4.3 设备仪器测试与主应用冷启动
- `takagi.ru.monica.keepass.kdx16.Kdx16bCredentialDeviceTest`（`emulator-5554`）：**OK (3 tests)**，`INSTRUMENTATION_CODE: -1`；
- 主应用冷启动验证：`adb shell monkey -p takagi.ru.monica 1`，`AndroidRuntime` 无 FATAL 异常，启动界面正常显示。

### 4.4 编译与静态检查
- `./gradlew compileDebugKotlin --console=plain`：`BUILD SUCCESSFUL in 2m 28s`（仅既有 Compose 图标/分割线弃用警告，零错误）。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：风险关卡 G1 仍不可判定通过**。
   - 依据：G1 作为单 KDBX 架构的核心技术关卡，要求全系统（包含正式写入恢复协议 KDX-16、全系统落盘/日志与设备密钥集成审计 KDX-17、以及 Release 与设备端到端交付 KDX-18 等）全面闭环。KDX-16 的圆满收口消除了写入与凭据变更的最后核心隐患，但按照项目规则，G1 关卡必须待 KDX-17 全系统落盘审计与 KDX-18 Release 验收完成后方可统筹判定。
2. **真实进程死亡时的候选清理依赖启动清扫兜底**：
   - 若系统在 `INTENT` 写入后、`REPLACE` 替换前发生不可控的内核级强杀（如极度激进的 OOM Killer 发送 `SIGKILL`），应用无机会在内存中执行即时候选清理；该残留孤儿文件依赖进程下次启动开库时的启动清扫逻辑兜底安全删除。
3. **提交后但在登记更新前崩溃的恢复体验**：
   - 若 KDBX 文件已持久化替换成功，但在本地登记（`finalize`）更新前发生极端断电或进程死亡，数据库文件已经变成新密码，但 Monica 本地登记的主密码加密字段仍为旧密码；此时用户再次打开 Monica 时，用旧密码尝试会自动失败，需要用户显式使用刚刚设置的新凭据重新解锁并重新绑定登记。此属于分布式原子性边界的客观现实，耐久指引已为此做好充分提示。
4. **SAF / 远端提供器的底层存储延迟与原子替换局限**：
   - 依赖 Android Storage Access Framework（SAF）的外部 URI，其底层文件提供器（如第三方网盘、外置 SD 卡或网络共享）可能无法严格支持 POSIX 级原子重命名（`ATOMIC_MOVE`）；针对此类来源，仍需依赖流式重写与覆盖。此项已通过只读保护进行前置拦截，针对应用自有私有目录的库能提供确定性原子保护。
5. **Release / R8 与多设备物理覆盖**：
   - 本次评审通过了 JVM 单元测试、模拟器仪器测试及 Debug 编译；正式 Release 生产包的 R8 规则混淆、真机物理设备测试与极端硬件断电验证，统一由 KDX-17 与 KDX-18 统筹收口。

---

## 6. 收口裁决

综合上述审查事实与证据：
- **KDX-16-A、KDX-16-B 与 KDX-16-UI 交付物齐备，代码结构清晰，严格遵守双轻量化软隔离与桩化哲学**；
- **核心架构决策经受了完备的 JVM 单元测试、阶段化故障注入矩阵与设备仪器测试校验，47 个专属用例全量通过，既有守卫全绿回归**；
- **彻底消除了旧 transition store 备用密码持久化、内部密钥副本与假冒 Room-only 成功；原子替换与耐久恢复机制闭环运行**；
- **表现层完整映射类型化结果，呈现明确的 durable 恢复指引，彻底清理废弃设置项**；
- **未修改 Room schema、未触碰共享 DAO、未改动 FeatureFlags、未破坏 0=1 守卫、未引入任何第三方依赖**；
- **裁决结果**：**同意 KDX-16 父任务正式收口，状态更新为 `已完成`**；**建议下一任务为 KDX-15（手动备份、恢复与导出）**。
