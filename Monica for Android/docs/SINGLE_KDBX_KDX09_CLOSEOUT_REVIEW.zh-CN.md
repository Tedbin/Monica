# 单 KDBX：KDX-09 自动填充读取、认证及保存适配父任务收口评审

- **任务 ID**：`KDX-09`（自动填充读取、认证及保存：请求范围租约、仅元数据候选、选择后认证与按需读取、发布前复验、保存唯一写入器与只读拒绝、表现层多状态交互与自适应无障碍）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-09 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `965a8901`。
- **后续变更（2026-11-01）**：`AutofillPickerActivityV2` 的“安全转发”已回退；手动选择数据集现直接由 V2 承载并通过活动库 Token 读取候选；锁定请求解锁后的候选选择也使用 V2 选择页。随后恢复原 V2 操作能力：建议分组、填充、填充并保存 URI、复制用户名/密码、智能复制、查看详情均可用；保存 URI 通过活动库 KDBX 写入桥执行。本评审其余结论不变。

---

## 1. 评审背景与子任务交付核查

KDX-09 负责将 Android 自动填充框架服务（`MonicaAutofillServiceNg`）接入单 KDBX 统一活动库授权体系，彻底淘汰原有基于 Room `passwordRepository.getAllPasswordEntries()` 的全量数据库扫描，阻断无授权泄露与旁路写入。本任务由两项核心工作构成：
1. **`KDX-09`（核心服务与活动库接入切片）**：
   - 候选发现绑定请求范围租约（`ActiveVaultPurpose.AUTOFILL`），列表/搜索仅含元数据；
   - 凭据仅在用户显式选择候选并完成认证后按需读取一次；
   - 发布前校验租约有效性、锁定世代、数据库/来源及源修订；
   - 保存经过 KDX-06-B 唯一写入器与类型化草稿，只读来源在写端口前明确拒绝并保持源文件哈希不变；
   - 修复服务重绑定初始 `false` 误清空保存提案的竞态（`drop(1)`）；
   - 4 个专属 JVM 测试类（26 用例）与模拟器 Debug 验收（13 个测试步骤、FATAL=0）。
2. **`KDX-09-UI`（表现层适配切片）**：
   - 候选选择器（`AutofillPickerActivity` / `AutofillPickerActivityV2`）：Loading、Locked、Expired、Empty、Ready、Filtered、NoResults、Authenticating 8 类状态闭环；
   - 搜索栏实时过滤与返回键两级分级拦截导航（第一级清空搜索关键字，第二级退出选择器）；
   - 保存确认弹窗（`AutofillSaveTransparentActivity`）：M3 统一样式，无明文密码预览，只读来源标红警告且禁用确认按钮；
   - 小屏与横屏滚动防护（卡片内部 `verticalScroll`，避免按钮被挤出可视区域）；
   - 大字体缩放（>1.3x 弹性高度与内边距）、软键盘避让（`imePadding`）、深色主题令牌与 TalkBack 结构化朗读语义（`heading`、`autofill_candidate_desc`）；
   - 专属 UI 单元测试 `ActiveVaultAutofillUiTest`（6 用例）。

### 1.1 交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-09 核心** | 核心模型与匹配器 | [`ActiveVaultAutofillModels.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillModels.kt)、[`ActiveVaultAutofillMatcher.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillMatcher.kt) | 已交付 (`eedda1fd`) |
| | 会话管理与响应构建 | [`ActiveVaultAutofillSessionManager.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSessionManager.kt)、[`ActiveVaultAutofillResponseBuilder.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillResponseBuilder.kt) | 已交付 (`eedda1fd`) |
| | 保存协调与唯一写入接入 | [`ActiveVaultAutofillSaveCoordinator.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSaveCoordinator.kt)、[`ActiveVaultPasswordWriteBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt)（`createForLease`） | 已交付 (`eedda1fd`) |
| | 服务与认证入口接入 | [`MonicaAutofillServiceNg.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/MonicaAutofillServiceNg.kt)、[`AutofillSecretResolver.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSecretResolver.kt)、[`AutofillUnlockActivity.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/AutofillUnlockActivity.kt) | 已交付 (`eedda1fd`) |
| | 核心实现记录 | [`docs/SINGLE_KDBX_KDX09_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX09_IMPLEMENTATION.zh-CN.md) | 已交付 (`8597487f`) |
| | 核心单元测试套件 | `ActiveVaultAutofillCandidateTest` (3)、`ActiveVaultAutofillIsolationTest` (5)、`ActiveVaultAutofillRequestTest` (10)、`ActiveVaultAutofillSaveTest` (8) | **26/26 passed** |
| | 模拟器真机验收证据 | `docs/verification/kdx09-device/`（13 步骤、11 xml、8 png、logcat、sha256 校验） | **已验证 (FATAL=0)** |
| **KDX-09-UI** | 选择器与表现层适配 | [`AutofillPickerActivity.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivity.kt)、[`AutofillPickerActivityV2.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivityV2.kt)（2026-11-01 起由 V2 直接承载活动库手动选择；原安全转发已回退） | 已交付 (`ecec1177`) |
| | 保存确认弹窗 | [`AutofillSaveTransparentActivity.kt`](../app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSaveTransparentActivity.kt)（M3 弹窗、垂直滚动防护、只读禁用） | 已交付 (`ecec1177`) |
| | 多语言与文案资源 | `res/values/strings.xml`、`res/values-zh-rCN/strings.xml`（中英文对齐） | 已交付 (`ecec1177`) |
| | UI 表现层实现记录 | [`docs/SINGLE_KDBX_KDX09_UI.zh-CN.md`](SINGLE_KDBX_KDX09_UI.zh-CN.md) | 已交付 (`fd197db5`) |
| | UI 单元测试套件 | `ActiveVaultAutofillUiTest` (6 用例全过) | **6/6 passed** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 架构决策审计
1. **纯请求租约快照与仅元数据候选（Request-scoped Lease & Metadata-only Candidates）**：
   - `MonicaAutofillServiceNg.onFillRequest` 不再调用 `passwordRepository.getAllPasswordEntries()` 或任何 Room 业务列表；
   - 候选发现只向 `ActiveVaultRuntime` 申请 `ActiveVaultPurpose.AUTOFILL` 目的的请求范围短期租约，并从当前内存会话解码生成仅元数据候选（`ActiveVaultAutofillCandidate`）；
   - 候选模型不含密码、OTP secret、卡号、CVV 或地址；Dataset 字段值全为 `null`，选择条目时 PendingIntent 只携带临时 token 与原生 UUID。**审查通过**。
2. **选择后认证与按需单次秘密读取（Resolve Credential on Demand）**：
   - 用户选择候选后由 `AutofillUnlockActivity` 进行生物识别或主密码门禁认证；
   - 认证成功后通过 `markAuthenticated(token)` 授权；
   - `AutofillSecretResolver.resolveForActiveVault` 是唯一读取秘密的通道，读取前严格核验：token 未超时（<5min）、未被新请求取代、未换库、源修订未变、租约仍有效且该 token 已认证；
   - 读取详情后及向系统发布 Dataset 前再次双重校验上述条件，期间发生锁定或源修订变化立即丢弃。**审查通过**。
3. **5 分钟 TTL、范围覆盖与失效机制（ActiveVaultAutofillSessionManager）**：
   - 内存 Token 具备 5 分钟 TTL，单次使用；
   - 范围键 `packageName|webDomain|fieldSignatureKey`：同范围新请求使旧请求置为 `Superseded`；
   - 锁定、换库、源修订变更、租约结束、进程重启均立即使旧请求失败关闭；
   - 熄屏广播立即清理所有请求、目标与临时授权；
   - 修复服务重绑定初始 `false` 竞态（使用 `drop(1)` 过滤初始值，仅响应真实锁库事件）。**审查通过**。
4. **保存路径复用 KDX-06-B 唯一写入器与只读前置拦截（Save Flow & Read-only Guard）**：
   - `onSaveRequest` 仅在内存生成 `AutofillSaveProposal`，密码绝不进入 Intent；仅单次临时 token 传给确认弹窗；
   - 保存提交经由 `ActiveVaultPasswordWriteBridge.createForLease` 路由至 KDX-06-B 唯一写入器与类型化草稿（`ActiveVaultPasswordDraft`），提交后执行读回校验与 rebase；
   - 只读来源在任何租约申请与写端口调用前即刻拒绝（返回 `ReadOnly`），弹窗展示只读提示并禁用确认按钮，源文件哈希（SHA-256）保持严格不变。**审查通过**。
5. **表现层 8 状态闭环、返回键分级导航与自适应无障碍（KDX-09-UI）**：
   - 候选选择器覆盖 Loading、Locked、Expired、Empty、Ready、Filtered、NoResults、Authenticating 8 类状态闭环；
   - 返回键分级导航（搜索输入激活时优先清空搜索关键字，再次返回才取消退出选择器）；
   - 保存确认弹窗卡片配置 `Modifier.verticalScroll(rememberScrollState())`，彻底杜绝小屏/横屏/大字体（>1.3x）下确认与取消按钮被挤出可视区域的问题；
   - 全面支持 Material 3 语义色彩、`imePadding` 软键盘避让、长文本截断（`maxLines` + `TextOverflow.Ellipsis`）与 TalkBack 结构化朗读语义。**审查通过**。

---

## 3. 规格 T05、T09–T11 退出条件逐项核对

依据实施计划与跟踪表退出条件要求：
> “退出：主会话可校验复用；临时解锁不放开主应用；完成/取消/锁定/切库后的旧请求无效；只读保存明确拒绝，符合 T05、T09–T11。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T05** | **只读来源保护与写操作拦截** | 只读活动库正常提供自动填充候选并可完成填充；保存提议检测到只读库后，在写端口前直接拒绝；确认弹窗标红显示只读警示并禁用确认按钮。 | **通过**。<br>• 单元测试：`save rejects read only source before write port` 验证写端口前拒绝；<br>• UI 测试：`save proposal for read-only vault marks read-only in ui`；<br>• 模拟器证据：`10-readonly-save-blocked.xml/.png/.log` 确认弹窗禁用 Confirm，`10-readonly-source-sha256.txt` 证明源文件 SHA-256 在保存尝试前后严格一致。 |
| **T09** | **开库/刷新/填充响应构建中锁定** | 主应用锁定或活动库锁定后，旧请求立即失效；下一次填充请求直接跳过；已展示的选择器进入锁定状态；凭据发布前若发生锁定立即丢弃结果。 | **通过**。<br>• 模拟器证据：`08-locked-no-suggestion.xml/.log`（日志记录 `Skip fill request: no readable active vault {failure=Locked}`，界面无候选弹出）；<br>• 单元测试：`locked vault rejects fill request and secret resolution`、`lock during detail fetch discards secret and publish` 全部通过。 |
| **T10** | **主会话复用与无主会话系统请求** | 有效主会话通过 `AUTOFILL` 租约快照复用；用户选择候选后拉起认证门禁（生物识别/主密码），认证仅授权本请求 token，不解锁主界面，不放开主应用全局会话。 | **通过**。<br>• 模拟器证据：`09-auth-gate.xml/.png` 证明点击候选拉起独立认证门禁，取消认证记录 `authentication_cancelled` 且未填充任何凭据；<br>• 单元测试：`unauthenticated token cannot resolve secret`、`auth grant is scoped to token and does not unlock main session`。 |
| **T11** | **请求完成、取消、超时、换库后旧请求** | 临时 token 与租约受 5 分钟 TTL 限制，消费后立即失效；取消请求清空状态；同范围新请求取代旧请求；换库或源修订变化导致校验失败关闭。 | **通过**。<br>• 单元测试：`expired token cannot resolve secret`、`superseded request cannot resolve secret`、`source revision change invalidates request`、`switching vault rejects stale token` 全部通过；<br>• UI 测试：`expired request shows expired UI and finish on click`。 |

---

## 4. 全量测试与回归验证

### 4.1 JVM 专属单元测试（6 类 42 用例，0 失败，0 错误）
- `ActiveVaultAutofillCandidateTest`：**4 passed**（候选模型脱敏、元数据构建、排除非密码条目）；
- `ActiveVaultAutofillIsolationTest`：**5 passed**（源码 AST 隔离守卫，严格禁止引用 `PasswordRepository`、`PasswordDatabase`、`PasswordEntry`、`rememberSaveable`、`FeatureFlags`）；
- `ActiveVaultAutofillRequestTest`：**13 passed**（请求范围租约、认证后读取、生命周期失效、并发修订校验）；
- `ActiveVaultAutofillSaveTest`：**8 passed**（保存提议单次 token、唯一写入器、只读拦截、读回校验、源文件保护）；
- `ActiveVaultAutofillUiTest`：**6 passed**（8 状态映射、返回键分层、横屏/大字体滚动、V2 活动库 Token 直接承载且不再转发）。
- `ActiveVaultAutofillBindingDraftTest`：**6 passed**（网站/应用绑定写回草稿、浏览器包名拦截、无变更跳过）。
- **KDX-09 专属小计：42/42 全部通过**。
- **Autofill 模块全集（60 个测试套件，446 用例）：446/446 全部通过**（2026-11-01 复跑）。

### 4.2 模拟器宿主验收
- 在 `emulator-5556`（Android 17 / API 37，x86_64）上完成 13 步骤全流程验收：
  - 候选仅元数据展示、填充成功（`01`, `02`）；
  - 密码修改场景框架保存提示、保存确认弹窗展示（`03`, `04`, `05`）；
  - KDBX 提交写入、列表刷新、条目详情读回校验（`06`, `07`）；
  - 锁定后点击输入框跳过请求无候选（`08`）；
  - 开启自动填充验证后选择条目拉起认证门禁、取消认证后表单保持为空（`09`）；
  - 外部只读库保存被弹窗明确拒绝且确认按钮置灰，源文件 SHA-256 严格不变（`10`）；
  - 全流程 `FATAL EXCEPTION = 0`，证据归档于 `docs/verification/kdx09-device/`。

### 4.3 编译与构建状态
- `./gradlew compileDebugKotlin`：`BUILD SUCCESSFUL`，零错误；
- `./gradlew assembleDebug`：成功生成 `Monica-Android-arm64-v8a-1.0.320-26102412-10.APK`。

---

## 5. 残余风险与前瞻审计项

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：全系统关卡 G1 要求覆盖附件存储流（KDX-12）、Steam 内容与网络操作（KDX-13）、正式写入恢复与中断协议（KDX-16）及全量内存/落盘审计（KDX-17）。自动填充模块的收口不能替代整体架构的安全裁决。
2. **结构化内容填充（Wallet/Passkey/Cards）**：
   - 现行设计中，银行卡、证件等结构化内容在自动填充边界安全失败关闭（fail-closed），不回退读取 Room 旧数据；结构化自动填充由独立需求推进。
3. **设备端主密码输入已知限制**：
   - 模拟器环境中由于预置了未知的应用主密码且无法模拟真实指纹录入，设备验证中覆盖了认证门禁展示与取消，认证成功分支由严格的 JVM 单元测试覆盖。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-09 核心服务与 KDX-09-UI 表现层适配均已达到既定交付要求与工程规范**；
- **T05、T09–T11 退出条件在 JVM 单元测试与模拟器实测中完整闭环**；
- **请求范围短期租约、仅元数据候选、选择后认证按需读取、发布前复验、只读前置拒绝与保存原子性均已严格落实验证**；
- **表现层 8 状态闭环、返回键分级导航、小屏/横屏/大字体滚动防护与 TalkBack 无障碍均已就绪**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、无 Room 业务回退**；
- **裁决结果**：**同意 KDX-09 父任务正式收口，状态更新为 `已完成`**。
