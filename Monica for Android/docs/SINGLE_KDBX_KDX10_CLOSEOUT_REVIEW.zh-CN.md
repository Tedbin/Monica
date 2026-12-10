# 单 KDBX：KDX-10 独立 IME 进程与请求生命周期适配父任务收口评审

- **任务 ID**：`KDX-10`（独立 IME 进程与请求生命周期适配：IPC 契约、请求范围租约、三面板交互与视觉适配、生命周期释放与目标世代校验）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-10 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `377ec38b`。

---

## 1. 评审背景与子任务交付核查

KDX-10 负责将 Android 独立输入法进程（`:ime`）接入单 KDBX 统一活动库授权体系，彻底淘汰原有的共享明文库、SecondarySessionManager 跨进程会话旁路及开发者绕过机制。本任务划分为两个协同切片：
1. **`KDX-10-A`（核心 IPC、租约生命周期与填充策略切片）**：实现主进程请求范围租约签发、`:ime` 独立连接客户端（`ImeVaultLeaseClient`）、`ImeVaultFillPolicy` 目标世代复验、`ActiveVaultIpcCallerPolicy` 真实进程身份核验、两阶段完成/释放机制与本地 TTL 到期清空；
2. **`KDX-10-UI`（三面板表现层交互与视觉适配切片）**：完成 PASSWORDS / AUTHENTICATORS / DOCUMENTS 三面板在 Empty、Loading、Locked、Revoked、ReadOnly、Search、NoResults、LongText 8 类状态下的交互与视觉闭环；实现搜索、面板、系统三层分级返回键拦截导航；完成深色模式 M3 语义色彩令牌、大字体（>1.3x）与横屏弹性滚动、TalkBack 无障碍语义适配。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-10-A** | 核心 IPC 客户端与服务 | [`ImeVaultLeaseClient.kt`](../app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt)、[`ActiveVaultReaderService.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultReaderService.kt)、[`ActiveVaultUnlockBrokerService.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockBrokerService.kt) | 已交付 (`8597487f`) |
| | 填充策略与调用方校验 | [`ImeVaultFillPolicy.kt`](../app/src/main/java/takagi/ru/monica/ime/ImeVaultFillPolicy.kt)、[`ActiveVaultIpcCallerPolicy.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultIpcCallerPolicy.kt) | 已交付 (`8597487f`) |
| | 输入法服务接入 | [`MonicaInputMethodService.kt`](../app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt)（删除 Room 回退/会话绕过，仅消费租约快照） | 已交付 (`8597487f`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX10_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX10_IMPLEMENTATION.zh-CN.md) | 已交付 (`8597487f`) |
| | 专属单元测试 | `Kdx10ImeLeaseContractTest`（10 用例全部通过） | **10/10 passed** |
| | 模拟器仪器验收 | `app/src/androidTest/.../ime/Kdx10RealImeMainLockDeviceTest.kt`（2 用例）、`Kdx04e5ImeProcessDeathDeviceTest` 回归（7 用例） | **`OK` (全部通过)** |
| **KDX-10-UI** | 三面板交互与状态机 | [`ImeVaultPanels.kt`](../app/src/main/java/takagi/ru/monica/ime/ImeVaultPanels.kt)、[`ImeFloatingPanel.kt`](../app/src/main/java/takagi/ru/monica/ime/ImeFloatingPanel.kt)（8 状态闭环） | 已交付 (`cebb8066`) |
| | 分层导航与适配修饰符 | [`MonicaInputMethodService.kt`](../app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt)（返回键三层分级拦截）、`ImeFillAction.kt`（单行省略与滚动防挤出） | 已交付 (`cebb8066`) |
| | 多语言与文案规范 | `res/values/strings.xml`、`res/values-zh/strings.xml`（中英文对齐） | 已交付 (`cebb8066`) |
| | 表现层适配记录文档 | [`docs/SINGLE_KDBX_KDX10_UI.zh-CN.md`](SINGLE_KDBX_KDX10_UI.zh-CN.md) | 已交付 (`cebb8066`) |
| | 表现层适配测试 | `MonicaImePanelUiAdaptationTest`（6 用例全部通过） | **6/6 passed** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 架构决策审计
1. **统一独立进程请求范围租约模型（Scoped Lease via IPC）**：
   - `:ime` 侧不再读取 `SessionManager`、`SecondarySessionManager`、开发者绕过标志或任何本地 Room 业务条目；
   - 唯一内容来源为主进程通过 `ActiveVaultReaderService` 签发的请求范围租约快照，列表仅含元数据，机密（密码、验证码、卡号、CVV）仅在用户显式点击后按需通过 IPC 读取。**审查通过**。
2. **两阶段显式请求生命周期（Complete vs Release）与本地 TTL 失败关闭**：
   - 显式区分“用户完成操作”（`complete()`）与“面板切换/取消/失焦”（`release()`）；
   - 退出时本地先递增世代、清空快照，再异步通知主进程解绑服务，杜绝旧请求与迟到结果复用；
   - `expireIfNeeded()` 在本地租约 TTL 到期时主动清空元数据并通知服务，避免超时后界面仍残留旧数据快照。**审查通过**。
3. **输入目标世代与填充安全策略（ImeVaultFillPolicy）**：
   - 每次填充前必须严格复核目标面板一致性、IME 视图可见性、输入目标世代一致性、输入连接有效性与条目归属租约；
   - 顺序填充在每步操作前均执行复验，防止因输入焦点转移或快速切换导致密码误填到非预期应用。**审查通过**。
4. **严格 IPC 调用方校验（ActiveVaultIpcCallerPolicy）**：
   - Unlock Broker 与 Reader 服务统一收敛至 `ActiveVaultIpcCallerPolicy`：严格校验调用方 UID（同应用 UID）、进程 PID（非主进程 PID）以及系统解析的真实进程名为 `:ime`；绝不采信客户端自报身份。**审查通过**。
5. **表现层三面板 × 8 状态闭环与三层返回键导航（KDX-10-UI）**：
   - PASSWORDS / AUTHENTICATORS / DOCUMENTS 三面板覆盖 Empty、Loading、Locked、Revoked、ReadOnly、Search、NoResults、LongText 8 状态闭环；
   - 返回键三层分级拦截导航（第 1 层：搜索编辑态退出并保留列表；第 2 层：辅助/保险库面板平滑释放租约并返回主键盘；第 3 层：主键盘放行收起输入法）；
   - 全面适配 Material 3 语义色彩令牌（深色 WCAG AA）、大字体缩放（>1.3x 垂直滚动）、横屏/小屏弹性滚动防护、以及 TalkBack 语义（`Role.Tab`/`Role.Button`/`Role.DropdownList`/`LiveRegionMode.Polite`）。**审查通过**。

---

## 3. 规格 T05、T09–T12 退出条件逐项核对

依据跟踪表退出条件要求：
> “退出条件：真实独立进程中的请求范围、进程重启、面板结束、目标切换及主应用锁定可验证；不靠共享明文库或持久开库凭据实现复用。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T05** | **只读来源保护与写操作拦截** | IME 无任何写入路径；只读来源正常展示并按需读取填充，任何变更在写端口前被直接拒绝。 | **通过**。<br>• 单元测试：`read only source fills but rejects writes before persistence` 验证只读来源可读但写端口前拒绝且源文件不变。<br>• 表现层：三面板均不渲染新建、编辑或删除入口。 |
| **T09** | **开库/刷新/面板构建中锁定** | 主应用锁定广播或主进程锁定后，旧请求立即失效，租约计数清零，列表即刻清空。 | **通过**。<br>• 模拟器证据：`02-main-lock-cleared.png` 验证主应用锁定后 IME 列表立即消失并呈现锁定提示。<br>• 单元测试：`lock vault switch source revision and restart invalidate panel leases` 验证失效。 |
| **T10** | **主会话复用与无主会话系统请求** | IME 请求通过 Unlock Broker 请求用户在场授权；临时面板请求结束不顺带解锁主界面。 | **通过**。<br>• 模拟器证据：`instrumentation-kdx04e-realime.txt` 验证真实 `:ime` 进程触发解锁 Broker 并完成按需填充。<br>• 单元测试：无全局 secondary 宽限授权。 |
| **T11** | **请求完成、取消、超时、换库后旧请求** | 面板结束调用 `complete()`，切换调用 `release()`，本地 TTL 到期清空元数据；迟到读取与旧世代结果断然丢弃。 | **通过**。<br>• 单元测试：`completed panel request rejects late reads and cannot be reused`、`late lease results are discarded after request end and expiry` 全部通过。<br>• 模拟器证据：`05-panel-end-after.png` 验证面板结束立即释放租约。 |
| **T12** | **独立 IME 进程、刷新与目标切换** | 库授权和输入目标双重校验；进程重启/面板结束不继承无范围 secondary 授权；真实 `:ime` 进程校验。 | **通过**。<br>• 模拟器证据：`instrumentation-processdeath.txt` 验证主进程 SIGKILL 与系统回收后旧租约与 grant 不恢复。<br>• 单元测试：`ImeVaultFillPolicy` 验证目标世代与连接校验，`ActiveVaultIpcCallerPolicy` 验证真实 `:ime` 进程名。 |

---

## 4. 全量测试与回归验证

本次收口复核运行了 IME 与 KDX-10 专属全部测试类以及跨模块关联测试，并在最新 HEAD (`377ec38b`) 上确认通过：

### 4.1 JVM 专属单元测试（12 类 82 用例，0 失败，0 错误）
- **KDX-10 核心租约契约套件（10 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx10.Kdx10ImeLeaseContractTest`：**10 passed**；
- **IME 表现层与状态机套件（11 类 72 用例全部通过）**：
  - `MonicaImePanelUiAdaptationTest`：**6 passed**（三面板隔离、面板计数、搜索词保留、返回键分层、长文本适配、安全退出）；
  - `MonicaImeRegressionGuardTest`：**13 passed**（严格 AST 检查）；
  - `MonicaImeVaultStateTest`：**10 passed**；
  - `MonicaImeSequentialFillTest`：**18 passed**；
  - `MonicaImeSearchTest` (8)、`MonicaImeAuthenticatorMergeTest` (6)、`ImeKeyboardBehaviorTest` (3)、`ImePasswordIndexTest` (3)、`ImeKeyHeightTest` (2)、`MonicaImeSearchContentTest` (2)、`ImeKeyGeometryTest` (1)。
- **IME 模块小计：82/82 全部通过**（执行耗时约 20s）。

### 4.2 模拟器宿主验收
- 真实 `:ime` 独立进程在 `emulator-5554` 上完成全流程验收：
  - KDX-04-E 真实 `:ime` 解锁与按需填充：**7/7 passed**；
  - KDX-10 面板结束与主应用锁定失效：**2/2 passed**；
  - 主进程 SIGKILL 与系统回收模拟重启：**2/2 passed**；
  - 全流程 `FATAL EXCEPTION = 0`，详细证据归档于 `docs/verification/kdx10-device/`。

### 4.3 编译状态
- `./gradlew compileDebugKotlin`：`BUILD SUCCESSFUL`，零错误。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：全系统关卡 G1 要求覆盖附件存储流（KDX-12）、Steam 内容与网络操作（KDX-13）、正式写入恢复与中断协议（KDX-16）及全量内存/落盘审计（KDX-17）。IME 切片的收口不能替代整体架构的安全裁决。
2. **静态保留代码说明**：
   - 为降低与上游合并冲突，源码中保留了未使用的旧 Room 投影辅助函数及未导出的旧 IME 解锁 Activity。生产执行路径已完全切断且由 AST 守卫保护，后续 KDX-17 将进行代码审计。
3. **密码面板内联 TOTP 说明**：
   - 现行设计中，TOTP 统一从 AUTHENTICATORS 面板按需生成并填充；密码面板卡片不再显示/执行内联 TOTP，符合各面板独立租约边界。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-10-A 与 KDX-10-UI 均已达到既定交付要求与工程质量标准**；
- **T05、T09–T12 退出条件在 JVM 单元测试与真实独立进程模拟器测试中完整闭环**；
- **三面板 8 状态视觉适配、返回键三层分级导航、输入目标世代复验与调用方身份核验均已落实验证**；
- **不靠共享明文库或持久开库凭据实现复用，无 Room 回退**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫**；
- **裁决结果**：**同意 KDX-10 父任务正式收口，状态更新为 `已完成`**。
