# KDX-09-UI 自动填充表现层与弹窗适配实现记录

日期：2026-10-24。分支：`no-bitwarden`。基线：`f47a5e61`。
角色：Android UX/Compose（Autofill 表现层适配），与 KDX-11 并行。

> **2026-11-01 回退说明**：手动选择数据集已从旧 `AutofillPickerActivity` 回退到 `AutofillPickerActivityV2`。V2 收到 `EXTRA_REQUEST_TOKEN` 后直接读取活动库元数据候选并在 V2 页面展示，选择后进入 `AutofillUnlockActivity` 认证；不再执行 `FLAG_ACTIVITY_FORWARD_RESULT` 转发。锁定请求在 `AutofillUnlockActivity` 解锁后需要候选选择时，同样使用 `ActiveVaultV2Picker`，不再回落到旧 `AutofillPickerScreen`。本文 2026-10-24 的“V2 安全转发”描述仅保留为历史基线。
>
> **2026-11-01 能力恢复**：V2 Token 模式已恢复原 V2 的操作弹窗与建议区，包括填充、填充并保存 URI、复制用户名/密码、智能复制和查看详情；候选点击打开弹窗（与原 V2 一致，不使用长按）。保存 URI/应用关联通过活动库 KDBX 写入桥执行，不读取或写入 Room 业务行。

---

## 1. 范围与概述

本切片聚焦于单 KDBX 架构下自动填充表现层的交互与视觉适配：
- **候选选择器**（`AutofillPickerActivity` 及 `AutofillPickerActivityV2` 入口）：完整支持 Loading、Vault Locked、Request Expired、Empty Candidates、Ready 列表、搜索实时过滤、No Results 无结果、长文本截断、认证中防重复点击等状态。
- **保存确认弹窗**（`AutofillSaveTransparentActivity`）：基于 Material 3 统一卡片与遮罩层，提供账号/网址凭据安全预览、只读库拒绝提示、保存中进度反馈、失权与锁定提示，并通过垂直滚动防护确保小屏/横屏/大字体下操作按钮绝对不被截断。
- **认证提示界面**（`AutofillUnlockActivity` / `AutofillDeviceVerification`）：保持生物识别与主密码门禁提示规范，返回键与取消分层处理，失权时安全快速退出。

---

## 2. 核心架构不变量与硬性边界遵从

严格遵守 `AGENTS.md`、ADR 0004/0005 及单 KDBX 实施规范：
1. **纯请求租约与 Token 预览**：候选与保存提议数据仅来自请求范围租约快照（`ActiveVaultAutofillRequests.manager.candidates(token)`）与内存临时 Token 预览（`ActiveVaultAutofillSaves.coordinator.preview(token)`）。
2. **严禁越界查询**：严禁在 Composable 或表现层中重新引入 Room 查询（`PasswordRepository`、`PasswordDatabase`、`getAllPasswordEntries`）、`SessionManager` 状态伪造或 `DeveloperVerificationPolicy` 全局解锁绕过。
3. **真实授权与零秘密驻留**：不得在 Composable 中使用本地布尔值伪造已解锁/已授权状态；秘密（密码、TOTP seed、私钥）严禁进入 `SavedState`（`rememberSaveable`）、Intent、持久草稿或日志。
4. **V2 活动库 Token 入口**：`AutofillPickerActivityV2` 收到附带 `EXTRA_REQUEST_TOKEN` 的请求时必须直接承载手动选择页面，不得转发到旧 `AutofillPickerActivity`；候选与建议分组仅通过 `ActiveVaultAutofillRequests.manager.candidates(token)` / `suggested(token)` 读取，绝不在该路径触发 Room 数据库装载。选择动作后只以 token + identity + `ActiveVaultPickerAction` 启动 `AutofillUnlockActivity`，秘密读取仍由认证后的按需通道完成。
5. **保存 URI 的活动库写入**：`FillAndSaveUri` 在数据集发布后通过 `VaultContentWrites` 的 Home 租约更新同一 KDBX 条目；不得复用基于 Room 的 `saveUriBinding()`，不得在请求租约未完成前写入（写入会 rebase 源修订并使请求失效）。

---

## 3. 状态与动作矩阵

### 3.1 候选选择器 (`AutofillPickerActivityV2` 活动库 Token 模式)

| 状态 | 触发条件 | 允许显示的信息 | 可用动作 | 返回/取消行为 |
| :--- | :--- | :--- | :--- | :--- |
| **Loading** | 初始化读取租约候选快照中 | 进度环、文案“正在加载候选…” | 等待 | 取消并退出（`RESULT_CANCELED`） |
| **Locked** | 活动库处于锁定状态或源修订已变更 | 锁图标、标题“密码库已锁定”、提示“活动数据库已锁定，请先解锁后再使用自动填充” | 点击“关闭”按钮 | 取消并退出（`RESULT_CANCELED`） |
| **Expired** | Token 缺失、超时（>5min）或已被新请求取代 | 时钟图标、标题“请求已失效”、提示“该自动填充请求已过期或已被取代” | 点击“关闭”按钮 | 取消并退出（`RESULT_CANCELED`） |
| **Empty** | 活跃库已解锁但请求范围内没有密码候选 | 搜索空图标、标题“未找到候选条目”、提示“当前活动数据库中没有匹配的密码条目” | 点击“关闭”按钮 | 取消并退出（`RESULT_CANCELED`） |
| **Ready - 列表** | 成功获取请求租约候选 | “建议填充”分组（上下文匹配）与“其他条目/所有条目”分组；标题、用户名提示、域名/分组路径（脱敏，无密码/OTP）；长文本自动省略截断 | 搜索输入、点击候选打开操作弹窗、点击关闭 | 弹窗打开时返回键先关闭弹窗；若搜索框有文本则先清空搜索；无文本则取消退出 |
| **Ready - 过滤** | 用户输入搜索过滤关键字 | 标题、用户名、网址、分组路径实时匹配候选；建议分组与其余条目同步过滤 | 清除搜索关键字、点击候选 | 按返回键优先清空搜索关键字 |
| **Action Dialog** | 用户点击某一候选 | 与原 V2 相同的操作弹窗：填充、填充并保存 URI（存在可绑定目标时）、复制用户名/密码、智能复制（通知可用时）、查看详情；激活库不显示无障碍填充 | 选择任一动作 | 关闭弹窗返回列表 |
| **Detail** | 用户选择“查看详情”并完成认证 | 标题、用户名、分组路径、网站、可显隐密码、复制按钮；“填充”和“填充并保存 URI”按钮 | 填充、填充并保存、复制用户名/密码、关闭 | 关闭时丢弃请求并退出（`RESULT_CANCELED`） |
| **No Results** | 搜索关键字未匹配到任何条目 | “无匹配凭据”、说明“未找到与‘%1$s’匹配的凭据” | 点击“清除搜索”按钮、按返回键 | 优先清空搜索关键字恢复全量列表 |
| **Authenticating** | 用户选择动作后进入认证前过渡态 | 禁用列表重复点击、显示底栏进度环与“正在验证身份…” | 等待系统认证界面启动 | 取消认证流程返回 |

### 3.2 保存确认弹窗 (`AutofillSaveTransparentActivity`)

| 状态 | 触发条件 | 允许显示的信息 | 可用动作 | 返回/取消行为 |
| :--- | :--- | :--- | :--- | :--- |
| **Proposal Preview** | 收到保存提议 Token 且当前库可写 | 标题（如应用名）、用户名（如有）、应用包名或网站域名；无明文密码 | 点击“确认”（发起写入）、点击“取消” | 取消提议并退出（`RESULT_CANCELED`） |
| **Read-Only Rejected** | 提案来源数据库为只读外部 KDBX | 标红只读警示条“该数据库为只读，凭据未保存”；“确认”按钮置灰禁用 | 仅允许点击“取消” | 退出弹窗，不修改源文件 |
| **Saving** | 用户点击确认，后台写入正在执行 | 进度环、“正在保存至数据库…”；操作按钮置灰防重入 | 等待异步写入完成 | 禁用返回键，避免提交中断产生脏状态 |
| **Locked / Changed** | 写入时活动库已锁定或源修订发生并发冲突 | Toast 提示“活动库已锁定或已切换，凭据未保存” | 自动退出并释放临时 Token | 取消并退出（`RESULT_CANCELED`） |

---

## 4. 关键文案与多语言对照

| 键名 | 中文（`res/values-zh-rCN/strings.xml`） | 英文（`res/values/strings.xml`） | 用途 |
| :--- | :--- | :--- | :--- |
| `autofill_picker_empty_title` | 未找到候选条目 | No candidates found | 候选列表为空时的大标题 |
| `autofill_picker_empty_desc` | 当前活动数据库中没有匹配的密码条目。 | No matching passwords found in the active database. | 候选列表为空时的说明 |
| `autofill_picker_loading` | 正在加载候选… | Loading candidates… | 候选加载中反馈 |
| `autofill_picker_locked_title` | 密码库已锁定 | Vault is locked | 活动库锁定时的大标题 |
| `autofill_picker_locked_desc` | 活动数据库已锁定，请先解锁后再使用自动填充。 | Please unlock your database to use autofill. | 活动库锁定时的指引 |
| `autofill_picker_authenticating` | 正在验证身份… | Verifying identity… | 点击候选后拉起认证前过渡提示 |
| `autofill_picker_no_results` | 无匹配凭据 | No matching credentials | 搜索无结果标题 |
| `autofill_picker_no_results_desc` | 未找到与“%1$s”匹配的凭据 | No results matching \"%1$s\" | 搜索无结果说明（带输入词参数） |
| `autofill_picker_clear_search` | 清除搜索 | Clear search | 搜索清空按钮文字与无障碍描述 |
| `autofill_picker_expired_title` | 请求已失效 | Request expired | Token 失效大标题 |
| `autofill_picker_expired_desc` | 该自动填充请求已过期或已被取代。 | This autofill request has expired or was superseded. | Token 失效说明 |
| `autofill_save_saving` | 正在保存至数据库… | Saving to database… | 保存提交执行中提示 |
| `autofill_candidate_desc` | %1$s，用户名：%2$s | %1$s, username: %2$s | TalkBack 候选卡片朗读语义格式 |
| `autofill_save_read_only` | 该数据库为只读，凭据未保存。 | This vault is read-only. The credential was not saved. | 只读数据库保存明确拒绝文案 |
| `autofill_save_locked` | 活动库已锁定或已切换，凭据未保存。 | The active vault is locked or changed. The credential was not saved. | 锁定/失效时拒绝保存文案 |

---

## 5. 交互、视觉与无障碍适配检查表

- [x] **深色主题 (Dark Theme)**：
  - 接入 `SettingsManager.settingsFlow` 实时感知用户设定的 `ThemeMode`（System、Light、Dark）与自定义动态配色方案。
  - 顶层使用 `Surface(color = MaterialTheme.colorScheme.background)` 显式包裹，杜绝在深色主题下系统默认亮色窗口背景渗透导致的低对比度问题。
- [x] **大字体缩放 (>1.3x - 2.0x)**：
  - 弃用任何写死的高度约束，全部改用 `wrapContentHeight()` 与弹性内边距；
  - 文本排版严格遵循 `MaterialTheme.typography`，大字体下换行与滚动平滑自适应。
- [x] **小屏与横屏滚动防护 (Small Screen & Landscape Protection)**：
  - 保存确认弹窗在卡片内使用 `Modifier.verticalScroll(rememberScrollState())`，在横屏（高度约 360dp 或更低）环境下，标题、卡片内容、只读警告及“确认/取消”按钮完全可向上滚动查看，彻底杜绝按钮滑出屏幕可视区域导致的无法操作问题；
  - 候选选择器使用 `LazyColumn` 结合 `systemBarsPadding()`，确保状态栏和手势导航条不遮盖顶部搜索栏和底部项。
- [x] **软键盘遮挡防护 (Soft Keyboard Insets)**：
  - 搜索栏与根容器配置 `Modifier.imePadding()`；当虚拟键盘弹出时，列表与操作区自动抬起，键盘不遮挡当前搜索结果与清除按钮。
- [x] **返回键分层处理 (Predictive Back / BackHandler Hierarchy)**：
  - 候选选择器：当搜索栏处于有文本状态时，按返回键优先清空搜索框（恢复全量候选），再次按返回键才退出选择器（`cancelAndFinish()`）；
  - 保存确认弹窗：按返回键安全触发取消回调，正在保存中（`saving == true`）时锁死返回拦截，防止破坏写入原子性。
- [x] **TalkBack 与无障碍语义 (Accessibility & Semantics)**：
  - 各状态大标题配置 `Modifier.semantics { heading() }`，方便屏幕阅读器按标题跳转；
  - 候选卡片配置结构化描述 `autofill_candidate_desc`，一次性向视障用户朗读“标题，用户名”；
  - 搜索清空图标、关闭按钮、保存进度环均配置专用 `contentDescription`。
- [x] **长文本截断与字符安全 (Text Truncation & Sanitization)**：
  - 所有用户可控字符串统一经过 `toSafeComposeText()` 过滤无效代理对与不可见控制字符；
  - 标题、用户名均配置 `maxLines = 1` 与 `TextOverflow.Ellipsis`，长网址配置 `maxLines = 2` 与 `TextOverflow.Ellipsis`，长字符串不爆框。

---

## 6. 组件复用与设计一致性

- 遵循 Monica Android 现有 Material 3 设计规范（圆角 16dp / 24dp，`surfaceContainerHigh` 容器层级）；
- 保留 `SaveConfirmation`、`CandidatePickerContent`、`LoadingPickerContent`、`VaultLockedContent`、`RequestExpiredContent`、`EmptyCandidatesContent` 的完整 `@Preview`，便于快速静态走查与回归；
- `AutofillPickerActivityV2` 在包含 `EXTRA_REQUEST_TOKEN` 时直接承载活动库手动选择页面，通过请求管理器读取元数据候选与建议分组且不读取 Room；选择动作后交由 `AutofillUnlockActivity` 完成认证与填充/复制/详情。旧 `AutofillPickerActivity` 仅保留为兼容/共享表现层代码，不再是手动选择数据集的目标。
- 操作弹窗已提取为数据源无关的 `CredentialActionDialog`；Room 条目通过 `PasswordActionDialog` 包装保持原有行为，活动库候选直接使用同一布局，仅隐藏不支持的无障碍填充。
- “填充并保存 URI”由 `ActiveVaultAutofillBindingWriter` 在数据集发布后写入同一 KDBX 条目；网站域名追加到 URL 列表，原生应用绑定包名/应用名，浏览器包名永不绑定。

---

## 7. 验证结果与证据

### 7.1 JVM 单元测试与隔离审计

运行命令：
```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew testDebugUnitTest --tests 'takagi.ru.monica.autofill_ng.kdx09.*'"
```
结果：`BUILD SUCCESSFUL`，6 个测试套件共 42 个用例全部通过（0 failure, 0 error, 0 skipped）：
- `ActiveVaultAutofillCandidateTest` (4/4)
- `ActiveVaultAutofillIsolationTest` (5/5) — 严格核验生产文件严禁包含 `PasswordRepository`、`PasswordDatabase`、`PasswordEntry`、`rememberSaveable`、`FeatureFlags`
- `ActiveVaultAutofillRequestTest` (13/13)
- `ActiveVaultAutofillSaveTest` (8/8)
- `ActiveVaultAutofillUiTest` (6/6) — 覆盖元数据过滤、超长/控制字符脱敏、生命周期状态映射、保存提议无敏感信息、Robolectric 下缺少 Token 取消结束、V2 附带 Token 直接承载且不再转发等断言。
- `ActiveVaultAutofillBindingDraftTest` (6/6) — 覆盖网站域名追加/去重、入口无 URL 时的主 URL、应用绑定合并、浏览器包名不绑定、无变更不写库。

### 7.2 回归验证

运行命令：
```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.autofill_ng.kdx09.*' \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx05b.*' \
  --tests 'takagi.ru.monica.keepass.kdx06a.*' \
  --tests 'takagi.ru.monica.keepass.kdx06b.*' \
  --tests 'takagi.ru.monica.keepass.kdx07.*' \
  --tests 'takagi.ru.monica.keepass.kdx08a.*' \
  --tests 'takagi.ru.monica.keepass.kdx08b.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest'"
```
结果：`BUILD SUCCESSFUL in 13s`，合计 265 个用例全部通过（0 failure, 0 error, 0 skipped）。

### 7.3 构建产物

运行命令：
```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew assembleDebug"
```
产物：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102412-10.APK`
SHA-256：`80180c463961488dda578b362d9ea56b88fa973224d073f42e083ba7a0144e7a`

### 7.4 2026-11-01 手动选择目标回退验证

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.autofill_ng.kdx09.ActiveVaultAutofillUiTest \
  --tests takagi.ru.monica.autofill_ng.kdx09.ActiveVaultAutofillIsolationTest \
  --tests takagi.ru.monica.autofill_ng.AutofillDetectionIntegrationGuardTest \
  --tests takagi.ru.monica.autofill_ng.AutofillDirectOtpResponseTest
```

结果：编译、上述测试与 `assembleDebug` 均 `BUILD SUCCESSFUL`。`ActiveVaultAutofillUiTest` 已断言 V2 收到活动库 Token 后不再转发到旧选择器；`AutofillDetectionIntegrationGuardTest` 已断言锁定请求解锁后使用 `ActiveVaultV2Picker` 而非旧 `AutofillPickerScreen`。

Debug APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.323-26110112-09.APK`，SHA-256 `5e0a7eb589d645069b0bcc78286661b6cf014f92541828aa369ab85573f09746`。

设备验证：已安装到 `cffda7cb`（PJZ110）并完成冷启动；`AndroidRuntime` 无 FATAL 异常。受活动库解锁状态限制，未执行解锁后的输入法内联手动选择 UI 全流程验收。

### 7.5 2026-11-01 原 V2 能力恢复验证

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest --console=plain --tests 'takagi.ru.monica.autofill_ng.kdx09.*'
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.autofill_ng.AutofillDetectionIntegrationGuardTest
```

结果：编译与测试均 `BUILD SUCCESSFUL`。`ActiveVaultAutofillUiTest` 6/6、`ActiveVaultAutofillBindingDraftTest` 6/6（新增）、KDX-09 套件合计 42 用例 0 失败；`AutofillDetectionIntegrationGuardTest` 9/9，新增断言 V2 候选页保留 `CredentialActionDialog`、`FillAndSaveUri`、`SmartCopy*`、`ViewDetails`、建议分组，以及锁定解锁候选页同样使用这些动作。

Debug APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.323-26110112-10.APK`，SHA-256 `169fc908d46b9d73e09fc354a35902278c6853ad6d8c4b4c73b80c49e5e4fc5c`。

说明：本次未新增设备侧 UI 全流程验收；活动库写回路径由纯 JVM 草稿测试覆盖，未在真实 KDBX 上执行“填充并保存 URI”端到端设备验证。构建时 `adb devices` 无可用设备，未执行安装与冷启动。

---

## 8. 残余风险与后续事项

1. **并行会话隔离**：本任务执行期间严格遵守与 KDX-11-B 并行约束，未修改、未回滚、未认领任何 `passkey/` 相关改动，测试运行与 Gradle 编译均在 `flock` 锁保护下串行执行。
2. **KDX-09 状态约束**：本次仅为 KDX-09 的 UI 表现层适配切片，KDX-09 父任务保持 `进行中`，不得宣称 T05/T09–T11 或 G1 通过。
3. **下一步**：等待用户对 KDX-09 整体收口评审或启动后续任务。
