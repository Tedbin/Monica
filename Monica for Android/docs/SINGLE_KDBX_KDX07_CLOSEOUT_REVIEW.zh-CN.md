# 单 KDBX：KDX-07 首次启动、开库/创建、单库首页与换库父任务收口评审

- **任务 ID**：`KDX-07`（首次启动、开库/创建、单库首页与换库）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-07 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `367b7fe5`。

---

## 1. 评审背景与子任务交付核查

KDX-07 属于单 KDBX 架构中首个打通端到端主应用入口的核心交互任务。本任务在规划中分为两个协同切片：
1. **`KDX-07-A`（交互与视觉设计切片）**：负责无库引导、凭据输入、只读保护、失权修复、换库确认与旧数据隔离的规范化设计与状态机建模；
2. **`KDX-07-B`（表现层接入与工程验证切片）**：负责将状态机接入 Compose 界面、实现开库协调器与凭据注入桥接，并在模拟器上完成真实无库/创建/解锁/只读/失权/换库/重启的验收。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-07-A** | 设计规范文档 | [`docs/SINGLE_KDBX_KDX07A_UI_DESIGN.zh-CN.md`](SINGLE_KDBX_KDX07A_UI_DESIGN.zh-CN.md) | 已交付 (`c8b2f395`) |
| | 独立静态 Preview | [`ActiveVaultStartPreview.kt`](../app/src/main/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartPreview.kt)（11 套典型场景） | 已交付 (`43b829f7`) |
| | 状态机单元测试 | [`ActiveVaultStartUiStateTest.kt`](../app/src/test/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartUiStateTest.kt)（13/13 passed） | 已交付 (`43b829f7`) |
| **KDX-07-B** | 核心协调器代码 | [`ActiveVaultStart.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStart.kt)（8 态完整状态机） | 已合入 (`e492dc4a`) |
| | 凭据注入与 SAF 桥 | [`ActiveVaultStartBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartBridge.kt)（外部登记、内存凭据） | 已合入 (`e492dc4a`) |
| | ViewModel 与 UI | [`ActiveVaultStartViewModel.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartViewModel.kt)、[`ActiveVaultStartScreen.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt) | 已合入 (`e492dc4a`) |
| | 导航与开门策略 | [`MainAppLockPolicy.kt`](../app/src/main/java/takagi/ru/monica/security/lock/MainAppLockPolicy.kt)（支持 `active_vault_session` 直达首页） | 已合入 (`e492dc4a`) |
| | 协调器单元测试 | [`ActiveVaultStartCoordinatorTest.kt`](../app/src/test/java/takagi/ru/monica/keepass/kdx07/ActiveVaultStartCoordinatorTest.kt)（15/15 passed） | 已合入 (`e492dc4a`) |
| | 架构隔离守卫测试 | [`ActiveVaultStartIsolationTest.kt`](../app/src/test/java/takagi/ru/monica/keepass/kdx07/ActiveVaultStartIsolationTest.kt)（8/8 passed） | 已合入 (`e492dc4a`) |
| | 内存凭据守卫测试 | [`ActiveVaultSessionCredentialGuardTest.kt`](../app/src/test/java/takagi/ru/monica/keepass/kdx07/ActiveVaultSessionCredentialGuardTest.kt)（5/5 passed） | 已合入 (`e492dc4a`) |
| | 模拟器验收证据 | [`docs/verification/kdx07-20261022/`](verification/kdx07-20261022/)（16 份 uiautomator XML，FATAL=0） | 已归档 (`e492dc4a`) |

---

## 2. 规格 T01–T05 退出条件逐项核对

依据 [单 KDBX 直接凭据开库规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md) 与跟踪表退出条件要求：
> “退出条件：T01–T05 的主应用流程可演示，错误凭据/取消/只读/失权都有明确状态；不要求用户先设应用主密码，不通过清数据完成验收。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T01** | **冷启动、无库开库直达与无应用主密码** | 冷启动未认证时直达 `active_vault_start`；无库呈现“No KeePass database yet”，提供打开与创建入口；无需先设置应用主密码；输入密码即可直接进入首页。 | **通过**。<br>• 模拟器证据：`01-no-vault.xml`（无库）、`08-home-after-create.xml`（创建后直接进入活动库）、`11-home-unlocked.xml`（打开现有库直达）。<br>• 未执行 `pm clear`，已有应用主密码保留未覆盖。 |
| **T02** | **凭据错误、取消与独立权限修复** | 输错密码明确报错且不发布会话；取消文件选择平稳返回；外部 SAF URI 失权展示 `PERMISSION_LOST`；提供独立修复 `reauthorizeExternalSource` 重新获取 URI 读权限，不依赖已存密码。 | **通过**。<br>• 模拟器证据：`02-wrong-password.xml`（口令错误提示并清空）、`19-permission-lost.xml`（文件失权）、`20-permission-repaired.xml`（权限修复重新进入）。<br>• `ActiveVaultStartCoordinatorTest` 覆盖全部取消与重选分支。 |
| **T03** | **单库首页与活动库约束** | 首页与密码页绑定活动 KDBX，仅显示该库条目；新增条目直接持久化入源 KDBX；旧 Room 身份与跨库请求阻断。 | **通过**。<br>• 模拟器证据：`12-after-save.xml`（保存新增条目 `KDX07_UI_ENTRY` 成功，详情掩码显示，源 KDBX 重新读取校验一致）。<br>• `ActiveVaultStartIsolationTest` 阻断旧本地行。 |
| **T04** | **显式换库先锁定与会话注销** | 从首页发起换库，先注销旧会话、清空临时内存凭据、释放租约；新库未打开或取消时保持锁定状态，旧数据绝不回显。 | **通过**。<br>• 模拟器证据：`17-switch-locked-start.xml`（换库后立即锁定并回到启动台）、`18-switch-picker.xml`（重新选库要求重新输入口令）。<br>• 修复提交与读回的 `bridgeLock` 串行化。 |
| **T05** | **只读来源保护与写入口隐藏** | 外部只读 SAF URI 标注“Read-only source”；开库后新增 FAB 隐藏，详情页无编辑/删除按钮；写端口底层前置拒绝。 | **通过**。<br>• 模拟器证据：`15-read-only-list.xml`（无 Add 按钮）、`16-read-only-detail.xml`（无 Edit/Delete 按钮）、`21-read-only-home.xml`。<br>• 单元测试验证只读拒绝且源文件字节哈希不变。 |

---

## 3. 全量测试与回归验证

本次收口复核运行了 KDX-07 专属的全部 4 个测试类以及跨模块关联测试，并在当前最新 HEAD 上确认通过：

1. **KDX-07 核心测试（4 类 41 用例，0 失败，0 错误）**：
   - `takagi.ru.monica.keepass.kdx07.ActiveVaultStartCoordinatorTest`：**15 passed**；
   - `takagi.ru.monica.keepass.kdx07.ActiveVaultStartIsolationTest`：**8 passed**；
   - `takagi.ru.monica.keepass.kdx07.ActiveVaultSessionCredentialGuardTest`：**5 passed**；
   - `takagi.ru.monica.ui.start.kdx07.ActiveVaultStartUiStateTest`：**13 passed**；
   - **合计：41/41 全部通过**（执行时间 14s）。
2. **Kotlin 编译**：
   - `./gradlew compileDebugKotlin --console=plain`：`BUILD SUCCESSFUL in 7s`（0 error）。
3. **关联模块与 UI 守卫回归**：
   - KDX-14 自动备份守卫测试：8/8 passed；
   - KDX-15/16 状态机测试：17/17 passed；
   - 敏感本地存储守卫测试：passed。

---

## 4. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：G1 属于全架构风险关卡，要求显式凭据开库、全内容投影不泄露、跨进程租约撤销、提交与恢复协议以及凭据变更无明文备用副本的完整闭环。KDX-07 的收口仅代表启动、开库与单库导航完成，不能替代未收口任务（如 KDX-02、05、06、08、11、16 等）的安全结论。
2. **内存态凭据边界（JVM 平台已知限制）**：
   - 主密码以 `String` 形式随会话驻留主进程易失内存，锁屏、换库、进程被杀时虽然清空引用并置 null，但由于 Java 字符串不可变性，无法强制进行物理内存覆写；密钥文件字节每次按需流式读取。该项已对齐 KDX-04 设计，并已列入 KDX-17 全面落盘/内存审计清单。
3. **外部系统文件变动边界**：
   - 若外部应用在 Android 文件管理器中静默撤销了 SAF 写入权限或删除了原文件，单 KDBX 架构统一按 `PERMISSION_LOST` 或 `UNAVAILABLE` 阻断，并提示重新选择文件；此项完全依赖系统的 DocumentProvider 回调。

---

## 5. 收口裁决

综合上述审计事实：
- **KDX-07-A 与 KDX-07-B 均已达到既定交付要求与质量标准**；
- **T01–T05 退出条件在 JVM、模拟器与真实 UI 树中完整闭环**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、未引入第三方不安全依赖**；
- **裁决结果**：**同意 KDX-07 父任务正式收口，状态更新为 `已完成`**。
