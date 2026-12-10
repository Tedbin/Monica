# KDX-16-UI 活动库凭据变更与恢复告知 UI 设计规范

- **任务 ID**：`KDX-16-UI`（KDX-16 的交互与表现层设计切片）
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`f34d8f10`
- **角色**：Android UX / Compose 设计师（凭据变更与恢复告知）
- **定位**：单 KDBX 架构下活动库凭据变更（修改密码、绑定/解绑/更换密钥文件、复合凭据）与恢复告知界面的交互、视觉、文案及可访问性规范。

---

## 1. 设计背景与核心架构不变量

在 Monica 单 KDBX 直接解锁架构（遵循 [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)）中，保险库的主密码、密钥文件或二者构成的复合凭据是保护所有业务秘密的核心防线。

凭据变更直接操作底层的 KeePass KDBX 文件，具有极高的不可逆性与数据风险。因此，本 UI 设计必须严格贯彻以下核心架构不变量：

### 1.1 硬性安全边界与设计准则

1. **绝对禁止内部密钥文件副本**：
   - 历史旧版本 Monica 曾提供“保留密钥文件内部副本”选项；
   - 在单 KDBX 架构中，**严禁在应用内部私有目录保留密钥文件副本**。应用仅持有外部 SAF URI 的持久化读取授权，并在开库/改密时直接流式消费；
   - 界面设计中**彻底移除“保存内部副本”选项**，并向用户强化提示：外部密钥文件丢失将导致保险库永久无法打开。
2. **原子替换不可回滚声明**：
   - 写入协议在 fsync 候选 KDBX 并通过原子重命名覆盖源文件时即达到提交点（Commit Point）；
   - 提交一旦成功，文件内容已在磁盘持久化为新凭据加密，**不存在任何应用内部备用密码、恢复密钥或回滚后门**。
3. **历史备份文件与外部副本的凭据边界**：
   - 用户在此前导出的手动备份文件、历史备份副本、网盘同步历史文件等，**仍然且只能由旧凭据打开**；
   - 凭据变更绝不会也不可能追溯修改既有的历史备份。界面必须明确告知此区别，避免用户误用新凭据去尝试解密旧备份。
4. **只读外部来源的绝对阻断**：
   - 若当前活动库来源于只读 SAF URI、无写权限的外部存储提供程序，或被标记为只读，**必须在入口处显式禁用改密，或在进入后展示不可关闭的只读阻断卡片**，坚决不提供任何假修改或本地假成功。
5. **并发源修订冲突阻断**：
   - 若在用户准备提交时检测到磁盘上的数据库文件已被外部修改（源修订版本号或内容哈希不匹配），必须立即中止提交，原库保持不变，引导用户重新加载最新库，杜绝覆盖外部数据。
6. **零秘密驻留（Zero Secret Leaks）**：
   - 新旧主密码绝对不得进入 `SavedState`（`rememberSaveable`）、系统剪贴板（除非显式临时复制）、Logcat 日志、崩溃分析或任何持久化偏好草稿；
   - 页面销毁、超时锁库或退出时立即清除内存中的临时字符缓冲。

---

## 2. 状态动作矩阵（11 种状态）

本设计严格基于 [KDX-03-B 原型记录](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md) 验证的六阶段写入与恢复状态机（`PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`SOURCE_WRITE`、`REGISTRATION_UPDATE`、`PROJECTION_FINALIZE`），梳理出面向用户的 11 种完整交互状态：

| 状态 ID | 状态名称 | 触发条件 / 前置要求 | 允许显示的界面要素 | 可用交互动作 | 返回/取消行为 | 恢复入口与安全断言 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **S01** | **Idle (未操作/概览)** | 活动库已解锁，处于保险库设置或安全中心页 | 保险库名称、当前凭据类型摘要（仅密码/仅密钥文件/复合）、上次修改时间（若有）、只读标志 | 点击“更改主凭据”按钮 | 正常返回上一级设置 | 若当前库为只读，按钮置灰禁用并展示只读说明 |
| **S02** | **Preparing (准备校验中)** | 用户点击“更改主凭据”，核心校验租约与可写性 | 居中循环进度指示器、文案“正在准备变更会话并校验库可写性…” | 无（拦截重复点击） | 允许按返回键取消准备操作并退出 | 校验写权限、当前源修订号、主进程会话有效性；若失败直接转入 S08 或 S10 |
| **S03** | **VerifyOldCredentials (旧凭据身份复核)** | 防范他人借用已解锁设备篡改凭据的身份门禁 | 当前主密码输入框（带掩码切换）、错误提示（如有）、“核验身份”按钮 | 输入当前密码、切换掩码、点击核验、点击取消 | 点击“取消”或返回键：安全退出流程，原库保持原状 | 验证成功方可进入 S04；连续输错触发安全延时；锁定状态直接退出 |
| **S04** | **InputNewCredentials (输入新凭据)** | 身份复核通过，进入新凭据设定主表单 | 新密码输入框、确认密码输入框、密钥文件模式单选组（保持/移除/更换/新增）、已选外部密钥文件信息卡片、有效组合预测徽标 | 输入新密码、切换掩码、选择密钥文件模式、调用 SAF 文件选择器、点击“下一步：审查风险” | 点击“取消”或返回键：弹出“放弃修改？”二次确认弹窗后安全退出 | **有效性约束**：新密码与确认密码必须一致，且必须满足“新密码非空”或“有效密钥文件”至少有一项（不可两者皆空） |
| **S05** | **RiskReview (双重验证确认/风险告知)** | 表单校验合法，进入高危风险审查阶段 | 核心风险警示卡片（红框高亮，包含不可回滚、历史备份需旧凭据、无内部副本、提交不可中断 4 大要点）、显式勾选框 | 阅读条款、勾选确认复选框、点击“确认原子提交”、点击“返回修改” | 点击“返回修改”或按返回键：安全回退到 S04 重新调整表单 | **防误触保障**：必须显式勾选“我已完整阅读并知晓上述不可逆风险…”后，“确认原子提交”按钮才激活 |
| **S06** | **Committing (提交原子写入中)** | 用户确认风险并点击提交，核心写入管道执行中 | 模态进度对话框/卡片、当前执行阶段文案（步骤 1/4 编码候选 -> 步骤 2/4 核验新凭据 -> 步骤 3/4 原子替换落盘 -> 步骤 4/4 更新注册表）、警示文案“请勿退出或关闭电源” | **禁止所有用户交互动作**（所有按钮置灰禁用） | **严格拦截返回键与预测性返回手势**（`BackHandler(enabled = true)`），禁止任何取消 | 处于原子提交临界区；提交前失败进入 S08；提交后中断进入 S09；严禁人为打断造成半写状态 |
| **S07** | **Success (落盘成功)** | 候选文件原子替换源库成功，注册表与内存会话已更新 | 大号成功对勾图标（Theme Primary）、成功标题、生效说明、安全保存建议卡片（提醒牢记密码、备份密钥文件） | 点击“完成”按钮 | 点击“完成”或按返回键：关闭流程，返回保险库主页并刷新凭据元数据 | 数据库物理文件已更新；旧凭据完全失效；内存租约与会话无缝平滑切换，无需强制冷重启 |
| **S08** | **PreCommitFailed (提交前失败/取消)** | 候选编码失败、新凭据自检不通过，或在提交点前主动取消 | 警告图标、失败原因描述、安全声明卡片（“原数据库完好无损，当前仍旧使用原凭据，临时文件已清理”） | 点击“重试”按钮（若允许）、点击“返回”按钮 | 点击“返回”或按返回键：关闭并退出流程 | **安全承诺**：源数据库字节完全未动；候选临时文件与恢复基线已安全清理；不产生任何悬挂脏数据 |
| **S09** | **PostCommitExternalFailed (提交后外部系统失败)** | 候选 KDBX 已原子覆盖源文件，但随后的应用注册表更新或投影回放因进程被杀/IPC 异常而中断 | 红色警示图标（Error Container）、强提示标题“数据库已落盘，但会话收尾中断”、新文件不可回滚声明、持久化修订号、恢复指引 | 点击“使用新凭据重新加载保险库”主操作按钮 | 拦截返回键；引导用户执行恢复操作 | **Durable 恢复保证**：源文件已持久化为新凭据，绝不使用旧凭据回滚覆盖；点击后引导用户直接使用新凭据重新验证开库，回放索引 |
| **S10** | **ReadOnlyRejected (只读外部库拒绝)** | 保险库来源于只读 SAF 路径、无写入权限或元数据只读 | 锁图标、只读警告标题、外部来源路径 URI、只读限制原因阐述、另存为可写副本的操作指导 | 点击“返回”按钮 | 点击“返回”或按返回键：安全返回上一级 | 彻底杜绝在只读库上发起改密尝试，源文件字节与哈希恒定保持不变 |
| **S11** | **ConcurrentRevisionConflict (并发修订冲突阻断)** | 准备提交时检测到底层数据库文件被外部应用或云同步修改（修订哈希不一致） | 冲突警示图标、磁盘当前版本号、冲突解释说明（“为防止覆盖外部变更，本次修改已安全阻断”） | 点击“重新加载最新库”、点击“返回” | 点击“返回”或按返回键：退出流程并丢弃草稿 | 保持源文件外部更新完整；保留临时恢复材料以备排查；引导用户重新获取最新数据后再做改密 |

---

## 3. 风险告知与文案设计（中英文对照规范）

凭据变更直接关乎用户资产与密码库安全，文案必须严谨、准确、无歧义，消除技术黑话，清晰告知不可逆后果。

### 3.1 核心警示与告知文案表

| 编号 | 场景 / 键名 | 中文文本（`values-zh-rCN` / `values-zh`） | 英文文本（`values`） | 语义目的与设计考量 |
| :---: | :--- | :--- | :--- | :--- |
| **W01** | **不可回滚声明**<br>`credential_change_risk_irreversible` | 候选数据库文件原子覆盖原文件后即生效，没有任何应用内部备用密码或自动恢复后门。 | The candidate database replaces the original file atomically. There are no backdoor recovery keys or internal backup passwords. | 破除用户“忘记密码还能找回”的心理预期，明确本地无后门。 |
| **W02** | **历史备份凭据声明**<br>`credential_change_risk_historical_backups` | 此前导出的手动备份文件、历史备份副本或云端同步副本，仍必须使用原主凭据才能打开；本次变更不会也不可能追溯修改旧文件。 | Previously exported backups and historical file copies can still ONLY be opened using the old credentials. This change does not retroactively alter them. | 消除歧义，防止用户在若干月后用新密码去解密旧备份失败而误判文件损坏。 |
| **W03** | **无内部副本声明**<br>`credential_change_risk_no_internal_copy` | 若您启用了密钥文件，请自行在多个安全介质中妥善保管该文件。应用绝不保存密钥文件私有副本，密钥文件丢失将导致数据库永久锁定！ | Monica never stores a private copy of your key file. If your key file is lost or damaged, your vault will be permanently locked! | 强调单 KDBX 架构中无内部密钥文件副本的规范，强提醒备份。 |
| **W04** | **提交不可中断声明**<br>`credential_change_risk_non_cancellable` | 一旦点击确认提交，写入流程将在后台以原子事务执行，期间请勿强制退出应用、锁屏或关闭设备电源。 | Once submitted, the update is executed as an atomic transaction. Do not exit the app, lock the screen, or power off the device. | 引导用户在提交阶段保持应用在前台，防范硬件掉电。 |
| **W05** | **显式确认勾选**<br>`credential_change_risk_checkbox` | 我已完整阅读并知晓上述不可逆风险，已妥善记录新凭据并备份了密钥文件。 | I have read and understand these irreversible risks, and I have securely backed up my new credentials and key file. | 强制用户进行积极确认，消除滑指误触可能。 |
| **W06** | **只读库拒绝提示**<br>`credential_change_readonly_rejected` | 当前数据库来源于只读存储，禁止修改主密码或密钥文件。如需修改，请将数据库另存为可写副本后再操作。 | This vault is stored in a read-only source. Modifying credentials is prohibited. Please save a writable copy to proceed. | 明确只读拒绝原因与正规替代路径。 |
| **W07** | **提交后恢复提示**<br>`credential_change_durable_recovery` | 数据库文件已成功使用新凭据落盘，但应用索引收尾中断。此变更不可回滚。请使用新凭据重新解锁以完成恢复。 | The database file was successfully updated with new credentials, but finalizing the session was interrupted. Please unlock with new credentials to complete recovery. | 在出现极端进程中断时，坚定告知文件已落盘，防止用户尝试使用旧凭据重复覆盖。 |
| **W08** | **并发冲突阻断提示**<br>`credential_change_concurrent_conflict` | 检测到数据库文件已被外部修改，修订冲突。为防止覆盖外部变更，本次修改已中止，原文件未作修改。 | An external modification was detected on the database file. To prevent overwriting external changes, this operation was aborted safely. | 解释修订版本冲突，保证外部写入安全。 |
| **W09** | **有效凭据组合预测**<br>`credential_change_composite_summary` | 有效组合预测：%1$s | Effective credential configuration: %1$s | 动态辅助提示（仅密码 / 仅密钥文件 / 双因素复合保护）。 |

---

## 4. 界面形态与组件复用规范

### 4.1 界面形态选型：全屏页面 vs 模态对话框

```mermaid
flowchart TD
    Entry["保险库设置 / 安全中心入口"] --> CheckForm{"设备形态与窗口环境"}
    CheckForm -- "移动端常规竖屏 / 折叠屏主屏 (推荐)" --> FullScreen["全屏配置工作流 (ActiveVaultCredentialChangeScreen)"]
    CheckForm -- "平板横屏双栏 / 桌面多窗口环境" --> ModalDialog["自适应模态对话框 (ActiveVaultCredentialChangeDialog)"]
    
    FullScreen --> S03["S03: 旧密码身份复核"]
    ModalDialog --> S03
    S03 --> S04["S04: 设定新凭据表单"]
    S04 --> S05["S05: 核心风险告知审查"]
    S05 --> S06["S06: 原子提交临界区 (拦截退出)"]
    S06 --> S07["S07: 持久化成功反馈"]
```

1. **推荐主形态：全屏配置页 (`ActiveVaultCredentialChangeScreen`)**：
   - **选型理由**：凭据变更包含“身份复核 -> 新密码输入 -> 确认密码 -> 密钥文件模式 -> SAF 文件挑选 -> 4 项不可逆风险详尽审查 -> 显式勾选”等较多步骤。在移动端小屏或虚拟键盘弹出时，全屏页面具备充裕的垂直滚动空间，能够天然利用 `Scaffold`、`TopAppBar` 与 `imePadding()`，杜绝弹窗高度受限导致的按钮被截断或挤出可视区域的问题；
2. **辅助兼容形态：自适应模态对话框 (`ActiveVaultCredentialChangeDialog`)**：
   - 适用于平板设备横屏双栏布局、折叠屏展开态或快捷桌面模式。对话框最大高度限制为 `heightIn(max = 480.dp)`，内部必须包含 `Modifier.verticalScroll(rememberScrollState())` 保护。

### 4.2 Monica 现有组件与 Material 3 令牌复用

本设计严格复用 Monica 现有视觉语言，不引入任何第三方 UI 库：

1. **容器与圆角**：
   - 面板容器：统一使用 [`DatabaseManagementPanelShape`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/DatabaseManagementComponents.kt#L37) (`RoundedCornerShape(24.dp)`)；
   - 输入框与按钮：统一使用 [`DatabaseManagementFieldShape`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/DatabaseManagementComponents.kt#L38) (`RoundedCornerShape(16.dp)`)；
   - 卡片背景：采用 `MaterialTheme.colorScheme.surfaceContainerLow`，与 Monica 既有设置项保持一致。
2. **键盘行为规范**：
   - 密码输入框严格复用 [`keepassCredentialKeyboardOptions`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/KeePassCredentialKeyboardOptions.kt#L8)：
     * `keyboardType = KeyboardType.Text`
     * `capitalization = KeyboardCapitalization.None`
     * `autoCorrectEnabled = false`（绝对禁止输入法拼写联想与单词记忆）
     * 新密码字段设置 `imeAction = ImeAction.Next`，直接聚焦至确认密码字段；确认密码字段设置 `imeAction = ImeAction.Done`。
3. **密码掩码与实时匹配指示**：
   - 默认采用 `PasswordVisualTransformation()` 遮罩；
   - 提供显式 `IconButton` 切换显隐，图标具备准确的无障碍描述（“显示密码” / “隐藏密码”）；
   - 确认密码失焦或输入期间实时检查匹配状态，不一致时呈现 `MaterialTheme.colorScheme.error` 边框与辅助文字。

---

## 5. 交互、视觉与无障碍适配规范检查表

### 5.1 深色主题色彩令牌与高对比度规范 (WCAG AA/AAA)

- [x] **语义色彩令牌解耦**：
  - 严禁硬编码 `#FFFFFF`、`#000000` 或纯灰色；
  - 页面背景使用 `MaterialTheme.colorScheme.surface`；
  - 卡片容器使用 `surfaceContainerLow` 与 `surfaceContainerHighest`；
  - 风险警示卡片采用 `MaterialTheme.colorScheme.errorContainer`（暗色下提供经过 M3 配色的深红底色），文字与图标采用 `MaterialTheme.colorScheme.onErrorContainer`，确保文本与背景在深色主题下对比度至少大于 **7:1**（满足 WCAG AAA 级高对比度要求）；
  - 成功界面采用 `MaterialTheme.colorScheme.primary` 与 `onPrimary`。

### 5.2 大字体缩放 (>1.3x - 2.0x) 与横屏/小屏防挤出防护

- [x] **无硬编码固定高度**：
  - 根容器与所有卡片内文字容器弃用 `Modifier.height(xxx.dp)`，全面改用 `wrapContentHeight()` 或 `heightIn(min = 48.dp)` 弹性尺寸；
- [x] **全链路垂直滚动容器**：
  - 内容区域最外层配置 `Modifier.verticalScroll(rememberScrollState())`；
- [x] **横屏极限空间防护**：
  - 在横屏（如 720x360dp 或更低高度）环境下，由于标题、警示卡片及按钮可上下平滑滚动，底部“确认原子提交”按钮绝对不会滑出屏幕无法点击；
- [x] **文本换行与单行截断原则**：
  - 核心警告段落必须允许自动多行折叠换行（不设 `maxLines = 1`）；
  - 文件路径与名称采用 `maxLines = 1` 结合 `TextOverflow.Ellipsis`，避免长路径撑爆横向布局。

### 5.3 软键盘焦点切换、遮挡避让与掩码开关

- [x] **根部 Padding 注入**：
  - `Scaffold` 外层显式声明 `Modifier.imePadding()`；
  - 当软键盘弹出时，整个可滚动区域自动缩减并往上顶起，保证当前聚焦的密码输入框与下方操作按钮处于视口之内；
- [x] **双密码框焦点链**：
  - 新密码输入框按下键盘确认键（Next）时自动聚焦至确认密码框；
  - 确认密码框按下完成键（Done）时收起虚拟键盘。

### 5.4 返回键与手势层级 (BackHandler Hierarchy)

- [x] **提交临界区绝对锁定**：
  - 在进入 `S06 Committing` 状态时，`BackHandler(enabled = true) { /* no-op 拦截 */ }`，系统返回键与屏幕边缘返回手势全部静默失效；
  - 顶部 `TopAppBar` 的返回箭头与任何关闭按钮均设为 `enabled = false`；
- [x] **表单编辑态安全退出**：
  - 在 `S04 InputNewCredentials` 状态下，若用户已输入内容，按返回键弹出放弃确认对话框，防止误触导致新输入的复杂密码丢失；
- [x] **风险告知态分级回退**：
  - 在 `S05 RiskReview` 状态下，按返回键平滑回到 `S04` 重新修改，不直接退出整个流程。

### 5.5 TalkBack 屏幕朗读语义、角色标注与实时反馈区域

- [x] **标题语义标记**：
  - 所有小节大标题配置 `Modifier.semantics { heading() }`，方便屏幕阅读器用户快速按标题跳跃导航；
- [x] **控件角色与状态标注**：
  - 密钥文件选项行明确标注 `role = Role.RadioButton`，并传递 `selected = true/false`；
  - 勾选确认卡片标注 `role = Role.Checkbox`；
- [x] **实时区域播报 (Live Region)**：
  - `S06 Committing` 容器配置 `Modifier.semantics { liveRegion = LiveRegionMode.Assertive }`，确保原子提交进入各子阶段（如“步骤 3/4：正在执行原子文件替换…”）时，TalkBack 能够立即插话播报；
  - `S07 Success` 容器配置 `Modifier.semantics { liveRegion = LiveRegionMode.Polite }`，提交成功后即时朗读“主凭据变更成功”；
  - `S09 PostCommitExternalFailed` 配置 `LiveRegionMode.Assertive`，第一时间向视障用户警示不可回滚风险并播报恢复指导。

---

## 6. Compose 独立静态预览设计与实现

为方便无外部依赖的静态走查、单元测试及多分辨率走查，在 [`takagi.ru.monica.ui.settings.kdx16.ActiveVaultCredentialChangePreview.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangePreview.kt) 中实现了完整的纯 Compose Preview：

1. **状态契约实现**：完整定义了 `CredentialChangeUiState`（11 态 Sealed Interface）、`CredentialFormDraft`（内存临时草稿）、`KeyFileOption`、`CommitPhase` 及 `CompositeType`；
2. **表现层组件交付**：
   - `ActiveVaultCredentialChangeScreen`：全屏自适应配置页；
   - `ActiveVaultCredentialChangeDialog`：模态弹窗备用形态；
   - `IdleSection`、`VerifyOldCredentialsSection`、`InputNewCredentialsSection`、`RiskReviewSection`、`CommittingSection`、`SuccessSection`、`PostCommitExternalFailedSection` 等 10 个独立视图组件；
3. **9 套静态 Preview 覆盖**：
   - `PreviewInputLight`（浅色模式新凭据表单）
   - `PreviewInputDark`（深色模式新凭据表单）
   - `PreviewRiskReview`（核心风险告知与双重勾选审查）
   - `PreviewCommitting`（原子提交步骤进度指示）
   - `PreviewSuccess`（持久化落盘成功反馈）
   - `PreviewPostCommitDurableRecovery`（提交后中断的持久化恢复引导）
   - `PreviewReadOnlyRejected`（只读外部库拒绝）
   - `PreviewConcurrentConflict`（并发修订版本冲突）
   - `PreviewLandscapeLargeFont`（横屏 720x360dp、1.5x 大字体防挤出预览）
4. **单元测试验证**：在 [`takagi.ru.monica.ui.settings.kdx16.CredentialChangeUiStateTest`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/test/java/takagi/ru/monica/ui/settings/kdx16/CredentialChangeUiStateTest.kt) 中编写了 7 个单元测试用例，覆盖空凭据阻断、密码不一致阻断、仅密码有效性、仅密钥文件有效性、复合凭据有效性、缺失外部文件阻断及安全不变量状态判定，JVM 测试 `BUILD SUCCESSFUL` 全部通过。

---

## 7. 接力契约与下游开发接口说明

当后续核心会话（KDX-16-A / KDX-16-B）正式实现凭据变更执行器时，表现层与核心业务层之间的接口交互契约定义如下：

### 7.1 UI 所需的输入数据模型（从 ViewModel / 核心读取）

```kotlin
data class ActiveVaultCredentialMetadata(
    val vaultId: String,
    val vaultName: String,
    val sourceUri: Uri,
    val isReadOnly: Boolean,
    val currentCompositeType: CompositeType,
    val currentKeyFileName: String?,
    val currentSourceRevision: String
)
```

### 7.2 UI 发起原子提交的请求契约（向核心提交）

```kotlin
data class ActiveVaultCredentialChangeRequest(
    val vaultId: String,
    val expectedBaseRevision: String,
    val newPassword: CharArray?,          // 仅在提交管道内使用，用后清零
    val keyFileMode: KeyFileOption,
    val replacementKeyFileUri: Uri?
)
```

### 7.3 核心返回的执行结果模型（从核心返回给 UI）

```kotlin
sealed interface ActiveVaultCredentialChangeResult {
    /** 成功落盘并更新会话 */
    data class Success(val newRevision: String) : ActiveVaultCredentialChangeResult

    /** 提交前安全中止（原库完好） */
    data class PreCommitAborted(val reason: String, val canRetry: Boolean) : ActiveVaultCredentialChangeResult

    /** 提交后外部中断（文件已落盘，需 durable 恢复） */
    data class PostCommitDurableRecoveryNeeded(
        val newRevision: String,
        val guidanceMessage: String
    ) : ActiveVaultCredentialChangeResult

    /** 只读被拒 */
    object ReadOnlyRejected : ActiveVaultCredentialChangeResult

    /** 并发源修订冲突 */
    data class ConcurrentConflict(val diskRevision: String) : ActiveVaultCredentialChangeResult
}
```

> [!CAUTION]
> **绝对禁止的反模式（Anti-patterns）**：
> - 核心模块绝对不得向 UI 暴露已解密的当前密码明文或试图回写应用私有密钥文件；
> - UI 绝对不得因为“方便用户记忆”而提供“将密码明文导出到剪贴板或本地日志”的按钮；
> - 严禁在 Composable 内部自建布尔标志假装成功而跳过底层 KDBX 真实落盘校验。

---

## 8. 残余风险与声明

1. **任务边界严格受限**：
   本工作为纯 UI 与交互设计切片（`KDX-16-UI`），交付物包括规范设计文档、独立静态 Preview 及状态机模型单元测试。未在正式导航图与正式设置界面中接入生产后端；
2. **KDX-16 父任务状态**：
   父任务 `KDX-16` 依旧严格保持为 `待开始` 状态。不得因本次 UI 交互设计完成而宣称规格 T16–T20 或风险关卡 G1 通过；
3. **下一步建议**：
   等待用户授权启动 KDX-16 的核心写入与故障注入开发（KDX-16-A/B），或进入其他已就绪模块的后续评审。
