# KDX-10-UI 输入法三面板表现层与交互适配记录

日期：2026-10-24。分支：`no-bitwarden`。基线：`cebb8066`。角色：Android UX/Compose（IME 面板适配，与 KDX-11-A 并行）。

---

## 1. 任务背景与表现层定位

本切片是 KDX-10 的表现层切片，聚焦于 **输入法三个面板（PASSWORDS / AUTHENTICATORS / DOCUMENTS）的交互与视觉适配**。
严格遵守 AGENTS.md 与 `docs/SINGLE_KDBX_AGENT_PROMPTS.zh-CN.md` 第 3 节 Compose 接入补充。

### 1.1 硬性安全与架构边界
1. **严格消费租约快照**：三面板界面内容严格且唯一来自主进程签发的请求范围租约快照（`ImeVaultLeaseSnapshot` / `MonicaImeUiState`），不引入任何 Room 查询、`SessionManager`、`DeveloperVerificationPolicy` 或全局静态标志。
2. **禁止本地伪造解锁**：不得在 Composable 或本地状态中使用假布尔值模拟“已解锁”或“已授权”。锁定与失权状态只展示最小信息（保险库标签、错误提示文案与去解锁按钮）。
3. **零敏感数据驻留**：密码明文、TOTP 密钥、银行卡号与 CVV 等敏感机密绝对不进入 `SavedState`、日志、持久化草稿或界面快照。
4. **不触碰授权与核心逻辑**：只修改表现层与状态展示，不改变 `ImeVaultLeaseClient` 授权判定、请求生命周期释放语义或 `ImeVaultFillPolicy` 填充策略。
5. **并行会话隔离**：严格隔离并行执行的 `KDX-11-A`（Passkey 模块）改动，不回退、不修改、不认领并行会话生成的文件。

---

## 2. 状态/动作矩阵（三面板 × 8 状态）

| 状态 | PASSWORDS 面板 | AUTHENTICATORS 面板 | DOCUMENTS 面板 | 允许的交互动作 |
| :--- | :--- | :--- | :--- | :--- |
| **空状态 (Empty)** | 展示 `EmptyVaultState`，显示图标与无自动填充条目文案；保留搜索栏与库选择器 | 展示 `EmptyVaultState`，显示无验证器文案（`ime_empty_authenticator_title` & `message`） | 展示 `EmptyVaultState`，显示无卡包文案（`ime_empty_card_wallet_title` & `message`） | 点击切换面板、切换数据库范围、返回输入键盘 |
| **加载中 (Loading)** | 顶部展示 `AutofillLoadingState` 加载指示条与辅助文本（`ime_autofill_loading`），列表骨架淡入 | 顶部展示加载指示条，`ime_autofill_loading` 提示正在同步租约投影 | 顶部展示加载指示条，`ime_autofill_loading` 提示正在同步租约投影 | 支持取消并返回键盘；拦截重复加载触发 |
| **锁定 (Locked)** | 展示 `ImeUnlockFloatingPanel`，显示锁图标、保险库名称与“去解锁”按钮，不展示任何旧条目 | 同左，统一引导至主进程解锁 Broker | 同左，统一引导至主进程解锁 Broker | 点击“去解锁”（触发 `onOpenUnlockApp` / Broker 意图）；点击返回键退出面板 |
| **失权 (Revoked / Lost Lease)** | 顶部出现 `errorContainer` 警示横幅与锁定图标，即时提示“访问已过期或已撤销”，元数据列表清空 | 同左，即时清空 TOTP 列表，警示横幅提示失权 | 同左，即时清空卡包列表，警示横幅提示失权 | 引导点击横幅或按钮重新获取临时授权，或切换回键盘输入 |
| **只读 (Read-Only)** | 正常浏览、搜索、展示条目卡片与点击填充用户名/密码；无任何“新建/编辑/删除”操作入口 | 正常展示 TOTP 验证码与倒计时进度条，支持点击填充验证码；无编辑入口 | 正常展示卡片与证件字段，支持点击对应字段单项填充；无编辑入口 | 点击条目或字段填充；复制/填充反馈；无写操作可能 |
| **搜索中 (Search)** | 激活 `ImeSearchToolbar`，支持实时拼音/前缀过滤，高亮匹配结果并展示条数指示 | 支持搜索验证码标题与发行方（Issuer），展示匹配项数量 | 支持搜索卡片名称、持卡人与证件名称，展示匹配项数量 | 输入文本实时过滤、清除输入文本、点击返回键退出搜索编辑态 |
| **无结果 (No Results)** | 展示带搜索词的 `EmptyVaultState`（提示无匹配项），并提供“清除搜索”按钮 | 展示无匹配验证器提示与清除搜索按钮 | 展示无匹配卡片/证件提示与清除搜索按钮 | 点击“清除搜索”恢复全量投影；切换数据库范围扩大搜索 |
| **长文本 (Long Text)** | 标题与用户名通过 `TextOverflow.Ellipsis` 单行省略，展开卡片后提供完整文本与滚动 | 长 Issuer/Account 标题单行省略，展开后展示完整信息与剩余秒数 | 卡片持卡人/号码标签在按钮内自适应单行省略（`singleLine = true`），避免多行撑爆高度 | 点击卡片折叠/展开；长按或点击查看无截断内容并填充 |

---

## 3. 面板切换与返回键导航层级

### 3.1 返回键（Back Navigation）分层处理
输入法作为全局系统窗口，返回键优先级需严格分层处理，避免用户误触导致键盘直接关闭：
1. **第 1 层（搜索编辑中）**：
   - 当 `uiState.isSearchEditing == true` 时，拦截返回键（`onKeyDown`/`onKeyUp`）。
   - 触发 `finishImeSearchEditing()`，收起软键盘搜索输入焦点并退出搜索模式，保留当前面板与已加载列表。
2. **第 2 层（在辅助或保险库面板中）**：
   - 当处在 `PASSWORDS`、`AUTHENTICATORS`、`DOCUMENTS` 或 `GENERATOR` 面板且未处于搜索编辑态时（`canHandleBack() == true`）。
   - 拦截返回键，触发 `exitVaultPanel()`（或 `handlePanelSelection(KEYBOARD)`），平滑释放请求租约（`complete()`），重置过滤词与错误状态，返回主输入键盘。
3. **第 3 层（主输入键盘）**：
   - 当处于基础 `KEYBOARD` 面板时，`canHandleBack() == false`。
   - 放行并委托给系统 `super.onKeyDown`/`super.onKeyUp`，正常收起输入法窗口。

### 3.2 面板切换文案与视觉反馈
- 工具栏各面板 Tab 统一配备图标与 `label`，使用 `Role.Tab` 与 `selected` 语义，TalkBack 聚焦时即时朗读选中状态。
- 面板切换时清空旧的筛选词，重置展开状态，租约按需请求对应面板的元数据投影，无缝平滑过渡。

---

## 4. 视觉与交互适配检查表

| 适配维度 | 适配前潜在问题 | 实施改造与防御措施 |
| :--- | :--- | :--- |
| **深色主题 (Dark Theme)** | 硬编码颜色可能导致在深色模式下对比度过低或背景发白 | 全面使用 Material 3 语义色彩令牌：`MaterialTheme.colorScheme.surface`、`surfaceContainer`、`errorContainer`、`onErrorContainer`、`onSurfaceVariant`；错误横幅与解锁卡片在深色模式下具有 WCAG AA 级别对比度。 |
| **大字体缩放 (Font Scale > 1.3x)** | 大字体下文本换行撑破面板高度，按钮重叠，底部解锁按钮不可见 | 1. `ImeUnlockFloatingPanel` 外层 Column 增加 `.verticalScroll(rememberScrollState())`。<br>2. `ImeGeneratorPane` 增加垂直滚动支持。<br>3. `ImeFillAction` 对卡包细分字段支持 `singleLine = true` 并结合 `widthIn(min = 48.dp, max = 200.dp)` 限制，防止溢出。 |
| **小屏幕与横屏 (Landscape & Small Screen)** | 横屏高度受限（通常约 180~200dp），固定高度容器容易产生内容裁剪或无法滚动 | 1. 解锁面板、生成器面板、空状态均加入可滚动修饰符，确保在 192dp 横屏高度下任意内容可滚动查看。<br>2. 条目卡片高度紧凑化，内边距按 8dp~12dp 规范控制。 |
| **键盘遮挡 (Occlusion)** | 浮动面板与键盘输入区域重叠造成点击穿透或交互混淆 | 独立分层控制：密码库面板与全键盘面板采用互斥显示逻辑；进入密码库时切换全屏浮动容器，退出时通过 `exitVaultPanel()` 平滑切换回键盘。 |
| **TalkBack 可访问性** | 图标按钮缺少语义、展开折叠状态无法播报、加载/错误无法即时通知屏幕阅读器 | 1. 工具栏 Tab 明确绑定 `Role.Tab` 与 `selected = selected`。<br>2. 搜索按钮绑定 `Role.Button` 与动态 `contentDescription`（含当前查询词与匹配数量）。<br>3. 数据库下拉切换器绑定 `Role.DropdownList` 与 `stateDescription`（展开/收起）。<br>4. 卡片头部 `ImeEntryHeader` 传递 `expanded` 状态并绑定对应 `stateDescription`。<br>5. 错误提示与加载指示器添加 `liveRegion = LiveRegionMode.Polite`，便于即时无障碍播报。 |

---

## 5. 关键文案与多语言

更新与规范了中英文资源，消除了“引导解锁”在已开库但库为空时的误导文案：

```xml
<!-- values/strings.xml -->
<string name="ime_empty_authenticator_title">No authenticators yet</string>
<string name="ime_empty_authenticator_message">No TOTP authenticator codes found in this vault.</string>
<string name="ime_empty_card_wallet_title">No card wallet items yet</string>
<string name="ime_empty_card_wallet_message">No bank cards or documents found in this vault.</string>

<!-- values-zh/strings.xml -->
<string name="ime_empty_authenticator_title">暂无验证器</string>
<string name="ime_empty_authenticator_message">当前保险库中暂无保存的 TOTP 验证码。</string>
<string name="ime_empty_card_wallet_title">暂无卡包条目</string>
<string name="ime_empty_card_wallet_message">当前保险库中暂无保存的银行卡或证件。</string>
```

---

## 6. 组件复用与结构

1. **严格复用现有基础组件**：
   - 保持 `PasswordListInitialLoadingIndicator()`，避免引入未受保护的动态指示器而破坏 `MonicaImeRegressionGuardTest`。
   - 复用 `EmptyVaultState`，适配空库与无搜索结果两类状态。
   - 复用 `ImeEntryHeader`、`ImeEntryActions`、`ImeFillAction` 实现条目一致化折叠展开与操作流。
2. **不引入新第三方设计规范**：
   - 纯原生 Jetpack Compose + Material 3 基础控件，零新增依赖。

---

## 7. 验证结果与残余风险

### 7.1 验证执行结果
1. **Kotlin 编译**：`flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew compileDebugKotlin"` 成功（31 actionable tasks，0 error）。
2. **IME 单元测试全集**：
   `flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew testDebugUnitTest --tests 'takagi.ru.monica.ime.*'"` 全部通过：
   - `MonicaImeRegressionGuardTest`: **PASSED**（严格 AST 检查通过）
   - `MonicaImeVaultStateTest`: **PASSED**（包含新增的 `backNavigationIsAvailableOnlyWhenSearchEditingOrInAuxiliaryPanels` 与 `exitVaultPanelResetsActivePanelAndClearsQuery`）
   - `MonicaImePanelUiAdaptationTest`: **PASSED**（新增 6 个测试用例：三面板隔离授权、面板条目计数投影、搜索词保留与清理、返回键层级、长文本安全展示、安全退出）
   - 其余既有测试（`MonicaImeSearchTest`、`MonicaImeServiceTest` 等）全部通过。
3. **KDX-10 租约与 IPC 回归测试**：
   `flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx10.*'"` 全部通过（10/10）。

### 7.2 残余风险与声明
1. **输入法模拟器 UI 限制**：由于 Android 系统安全隔离机制，IME 窗口在某些自动化无界面框架（如普通 uiautomator dump）中不作为主窗口层级暴露，主要依赖系统级 `dumpsys input_method`、logcat 与截图进行真机/模拟器核验。
2. **KDX-10 整体状态**：本工作为表现层切片（KDX-10-UI），父任务 KDX-10 仍处于 `进行中`，不得据此宣称 T05/T09–T11 或 G1 通过。
