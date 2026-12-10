# KDX-07-A 首次开库主流程交互与视觉设计规范

- **任务 ID**：`KDX-07-A`（KDX-07 的首次开库主流程交互与视觉设计切片）
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`8d87fa1e`
- **角色**：Android UX / Compose 设计师（首次开库主流程交互与视觉设计）
- **定位**：单 KDBX 架构下首次启动无库引导、打开现有/创建新库、凭据输入（密码/密钥文件）、开库中/取消/失败/失权、换库确认与旧状态阻断等完整流程的交互、视觉、文案及可访问性规范。

---

## 1. 设计背景与核心架构不变量

在 Monica 单 KDBX 直接解锁架构（遵循 [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)）中，首次启动与开库流程直接决定了用户对应用安全模型的第一印象。
与旧版 Monica 或常见密码管理器强制用户先设置一套“应用主密码”、再在内部创建/导入数据库的繁琐逻辑不同，单 KDBX 架构贯彻 **Vault-First 原则**：用户选定的 KeePass KDBX 文件即是唯一的业务持久化载体，文件主凭据（主密码、密钥文件或二者复合）即是唯一防线。

在进行视觉与交互设计时，必须严格遵守以下核心架构不变量（对齐 T01–T05 规格）：

### 1.1 硬性架构不变量与设计准则

1. **Vault-First 原则（冷启动直达开库台，对齐 T01）**：
   - 首次冷启动（未认证状态）直接呈现单库开库界面（`active_vault_start`）；
   - **绝对不要求用户先预设一套应用级主密码**；
   - 界面明确告知用户：无需记忆两套密码，KDBX 自身凭据即是安全钥匙；
   - 仅对历史旧本地数据（若存在旧 Room 业务行）保留底部的辅助入口“使用应用主密码（旧数据恢复）”，避免旧数据阻塞新架构体验。
2. **内存会话凭据（Ephemeral Credentials in Memory Only）**：
   - 用户输入的主密码字符串与外部密钥文件字节**仅在当前开库尝试的进程内存中保留**；
   - 锁屏、换库、进程退出或开库失败时，**立即彻底清空内存中的凭据缓冲区**；
   - **绝对禁止**将主密码或密钥文件字节写入 `SavedState`（如 `rememberSaveable`）、系统剪贴板（除非用户显式要求）、Logcat 日志或持久化偏好草稿；
   - 界面输入框在开库失败或取消后，强制清空密码字段，不保留陈旧口令。
3. **独立权限修复（Independent SAF Permission Repair，对齐 T02）**：
   - 当外部 KDBX 文件的持久化 SAF URI 访问权限被 Android 系统收回（`PERMISSION_LOST`）或文件不可访问（`UNAVAILABLE`）时，界面提供独立的修复引导卡片；
   - 修复动作（`reauthorizeExternalSource`）**仅用于在系统文件选择器中重新取得 SAF 读取授权**，绝不要求持久化密码，亦不将权限修复与口令解密混为一谈。
4. **单库隔离与纯净视觉（Single Vault Isolation）**：
   - 彻底屏蔽多库聚合、分库概览、多存储目标底栏；
   - 严格短路并隐藏 Bitwarden、自研 MDBX、附近设备同步（LAN Sync）以及 KeePass 远程同步（WebDAV/OneDrive/Google Drive）的所有入口；
   - 界面只呈现当前选定的单一活动数据库与清晰的“切换数据库”操作。
5. **只读来源保护（Read-Only Source Protection，对齐 T05）**：
   - 当数据库来源于外部只读 SAF 路径、只读媒体或被标记为只读时，开库页与后续主界面必须展示明确的“只读来源”徽标与防护警示卡片；
   - 解锁后，所有新增、编辑、删除入口完全隐藏；系统自动填充与保存请求中，只读保存必须被明确拒绝，坚决不制造假保存或本地伪持久化。
6. **换库安全阻断与二次确认（Switch Vault Security Contract，对齐 T04）**：
   - 换库操作具有破坏性清空效应：在切换至另一数据库前，协调器必须**先锁定当前活动会话，并彻底注销所有租约与内存凭据**；
   - 界面设计必须包含“换库二次确认弹窗”，清晰提示用户换库将导致当前库被锁定，避免用户在未保存状态下意外切库。

---

## 2. 状态机模型与交互流程图

### 2.1 状态流转图（Mermaid）

```mermaid
flowchart TD
    ColdStart["应用冷启动 / 未认证"] --> CheckDB{"检测已登记数据库"}
    
    CheckDB -- "无任何已登记库" --> S01["S01: 无库首次启动 (NoVault)"]
    CheckDB -- "已有登记库" --> CheckAccess{"校验文件可读性"}
    
    S01 -->|"点击打开现有 KDBX"| SAFOpen["系统文件选择器 (SAF Open)"]
    S01 -->|"点击创建新 KDBX"| CreateDialog["新建 KDBX 对话框"]
    S01 -->|"点击使用应用主密码"| LegacyUnlock["旧数据迁移/主密码验证"]
    
    SAFOpen -->|"选定外部文件"| S02
    CreateDialog -->|"创建成功并登记"| S02
    
    CheckAccess -- "正常可用" --> S02["S02: 准备解锁 (Ready)"]
    CheckAccess -- "SAF 权限丢失 / 文件缺失" --> S05["S05: 外部文件失权 (Unavailable)"]
    
    S02 -->|"输入凭据并点击解锁"| S03["S03: 开库中 (Opening)"]
    S02 -->|"点击切换数据库"| S06A["S06A: 选择目标数据库"]
    S02 -->|"只读库标识呈现"| S07["S07: 只读来源保护状态"]
    
    S03 -->|"用户点击取消 / 按返回键"| S02
    S03 -->|"核心解密成功"| S08["S08: 导航终态 (Opened)"]
    S03 -->|"凭据错误 / 文件损坏 / 锁超时"| S04["S04: 开库失败 (OpenFailed)"]
    
    S04 -->|"清空密码并点击重试"| S02
    S04 -->|"点击打开其他文件"| SAFOpen
    
    S05 -->|"点击重新授权 (修复 SAF)"| SAFRepair["系统 SAF 授权重选"]
    SAFRepair -->|"重新获取权限成功"| S02
    S05 -->|"点击打开其他可用文件"| SAFOpen
    
    S06A -->|"选定不同数据库"| S06B["S06B: 换库二次确认 (SwitchVaultConfirm)"]
    S06B -->|"确认换库并锁定"| S02
    S06B -->|"点击取消"| S02
    
    S08 -->|"消费导航信号"| HomeScreen["Monica 主页 (SimpleMainScreen)"]
```

---

### 2.2 状态动作矩阵（8 大完整交互状态）

本设计基于 [`ActiveVaultStart.kt`](app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStart.kt) 与 [`ActiveVaultStartScreen.kt`](app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt) 状态机，梳理出 8 种细分交互状态：

| 状态 ID | 状态名称 | 触发条件 / 前置要求 | 允许显示的界面要素 | 可用交互动作 | 返回/取消行为 | 恢复入口与安全断言 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **S01** | **NoVault (无库首次启动)** | 应用初次安装或所有历史数据库已注销，列表为空 | Monica 品牌 Logo 徽标、标题、Vault-First 架构说明（无需预设应用主密码）、“打开现有 KDBX”主按钮、“创建新 KDBX”按钮、“使用应用主密码（旧数据恢复）”辅助文本按钮 | 1. 点击“打开现有 KDBX”启动 SAF 选择器；<br>2. 点击“创建新 KDBX”弹出新建表单；<br>3. 点击“使用应用主密码”回退到旧密码验证 | 按返回键：系统退出应用 | **安全断言**：完全不提示用户设置应用级主密码；旧本地数据隔离保护；无任何默认测试秘密预置 |
| **S02** | **Ready (准备解锁)** | 已检测到选定数据库，存储源正常可访问 | 数据库名称、URI 路径缩略、只读/可读写高对比度药丸徽标、密码输入框（带掩码切换与键盘 Done 动作）、密钥文件选择卡片、解锁主按钮、辅助操作区（换库、打开其他、新建） | 1. 输入数据库主密码；<br>2. 切换密码明文/掩码；<br>3. 选择/清除外部密钥文件；<br>4. 点击“解锁保险库”；<br>5. 点击“切换数据库”/“打开其他文件”/“新建” | 按返回键：系统退至桌面（后台保持未解锁） | **激活规则**：满足“密码非空”或“已选密钥文件”或“数据库需要记住的密钥文件”任一条件时，解锁按钮激活；密码不进 SavedState |
| **S03** | **Opening (开库中 / 进度)** | 用户提交凭据，主进程核心解密与租约申请进行中 | 选定数据库名称、居中循环进度指示器（CircularProgressIndicator）、阶段提示文本（“正在安全校验密钥并建立内存会话…”）、“取消开库”按钮 | 1. 点击“取消开库”；<br>2. 拦截并阻止表单重复提交 | **返回与取消**：允许按系统返回键或点击“取消开库”，立即中止当前协程，强制回退至 S02，确保运行时处于锁定状态 | **防卡死保障**：开库请求带超时期保护；取消时迟到解码结果无条件丢弃并锁定，绝不泄漏部分会话 |
| **S04** | **OpenFailed (开库失败分类)** | 凭据错误、KDBX 损坏、生命周期不可用或超时 | 选定数据库名称、错误警示卡片（Error Container，包含错误类型标题与详细排错指引）、密码输入框（已强制清空）、重试按钮、切换库按钮 | 1. 重新输入密码并重试；<br>2. 更改密钥文件；<br>3. 点击“重试”清除错误；<br>4. 切换其他可用数据库 | 按返回键：清除错误反馈并回到 S02 | **安全清空原则**：失败发生时，输入框已键入的旧密码被强制清空，严禁残留错误凭据进行重试尝试 |
| **S05** | **Unavailable (文件失权/不可用)** | 持久化 SAF URI 权限丢失（`PERMISSION_LOST`）或本地文件被移动/删除（`UNAVAILABLE`） | 警告图标卡片、数据库名称、失权原因详述、大号“重新选择文件以恢复授权”按钮（仅限 PERMISSION_LOST）、“打开其他文件”按钮、“切换其他库”按钮 | 1. 点击重新选择文件（启动 SAF 重新授权）；<br>2. 点击打开其他可用文件；<br>3. 切换到其他已登记数据库 | 按返回键：退出应用或停留在当前错误屏 | **独立修复保障**：`reauthorizeExternalSource` 仅重新授予 SAF URI 读取权限，不涉及密码输入，权限恢复后自动刷新回 S02 |
| **S06** | **SwitchVaultConfirm (换库二次确认)** | 用户已选定其他数据库，准备执行切换 | 换库安全警示弹窗、当前库与目标库名称对照、4 项安全操作告知清单（立即锁定当前库、清空内存临时凭据、废弃草稿、重新输入凭据）、“确认切换并锁定”危险按钮、“取消”按钮 | 1. 点击“确认切换并锁定”执行原子换库；<br>2. 点击“取消”放弃切换并保持当前状态 | 按返回键：关闭确认弹窗，停留在当前数据库的 S02 状态 | **原子锁定保证**：点击确认后，协调器先调用 `environment.lock()` 撤销当前活动会话与租约，再加载新库的 S02 |
| **S07** | **ReadOnly (只读来源保护)** | 选定数据库标记为 `readOnly = true`（外部 SAF 只读提供程序） | 琥珀色/青色只读药丸徽标（`只读来源`）、常驻只读警示横幅（说明仅供查询/搜索/填充，禁用所有写操作，不制造假保存） | 正常输入凭据并解锁（解锁后首页隐藏新增 FAB 与编辑菜单） | 同 S02 | **防欺骗承诺**：开库界面明确说明只读性质，消除用户保存失败的挫败感；后台端口严格拦截一切写入尝试 |
| **S08** | **Opened (开库成功导航终态)** | 核心解码通过，活动会话与主租约已就绪 | 快速淡出过渡，过渡提示“正在进入保险库…” | 一次性状态，界面层通过 `consumeOpened()` 消费事件并导航 | 不可返回 | **单向导航**：成功信号消费后，导航栈直接推进到 `MainScreen`，开库界面不在返回栈中堆叠 |

---

## 3. 风险告知与文案设计（中英文对照规范）

开库主流程直接面对最终用户，文案必须清晰易懂、消除歧义，并向用户明确单 KDBX 的安全契约。

### 3.1 核心警示与告知文案表

| 编号 | 场景 / 键名 | 中文文本（`values-zh-rCN` / `values-zh`） | 英文文本（`values`） | 语义目的与设计考量 |
| :---: | :--- | :--- | :--- | :--- |
| **T01** | **无库标题与说明**<br>`kdx07_no_vault_title`<br>`kdx07_no_vault_description` | **尚未打开任何 KDBX 数据库**<br>Monica 采用 Vault-First 架构，您的 KDBX 数据库即是唯一持久化保险库。无需预设应用主密码，随时打开现有文件或创建新数据库。 | **No KeePass database yet**<br>Monica uses a Vault-First architecture. Your KDBX database is your only persistent vault. No app master password is required first. | 消除用户“必须先设置一套应用软件主密码”的困惑，明确 KDBX 凭据即唯一凭据。 |
| **T02** | **主密码输入标签**<br>`kdx07_database_password_label` | 数据库密码 | Database password | 精确使用“数据库密码”而非模糊的“主密码”，强化这是针对当前 KDBX 文件的密码。 |
| **T03** | **密钥文件选择**<br>`kdx07_use_key_file`<br>`kdx07_remembered_key_file`<br>`kdx07_clear_key_file` | 使用外部密钥文件（可选）<br>使用已记住的外部密钥文件授权<br>移除密钥文件 | Use external key file (optional)<br>Using remembered key file authorization<br>Remove key file | 标明“外部”，并说明无私有内部副本；已记住授权时清晰告知来源。 |
| **T04** | **开库中进度文案**<br>`kdx07_unlocking`<br>`kdx07_unlocking_detail` | 正在打开数据库…<br>正在安全校验密钥并建立内存会话，未写入任何持久密码 | Opening database…<br>Verifying credentials and creating in-memory session. No persistent secrets are stored. | 在较慢的 KDF 解码期间提供安抚，并明确告知凭据不会落盘。 |
| **T05** | **凭据错误警示**<br>`kdx07_error_invalid_credential` | 密码或密钥文件不正确。请仔细核对密码大小写，或选择匹配的密钥文件。 | Wrong password or key file. Please verify caps lock or choose the matching key file. | 明确区分是凭据本身不匹配，引导用户排查大写锁定或密钥文件。 |
| **T06** | **文件损坏警示**<br>`kdx07_error_corrupted` | 该文件并非合法的 KDBX 数据库格式，或文件头部签名已损坏，无法解析。 | This file is not a valid KDBX database or its header signature is corrupted. | 明确提示文件格式错误，避免用户反复尝试输密码。 |
| **T07** | **存储不可用警示**<br>`kdx07_error_source_unavailable` | 数据库物理文件无法访问。文件可能已被移动、重命名或从存储中移除。 | The database file is unavailable. It may have been moved, renamed, or deleted. | 针对 I/O 与文件缺失的具体说明。 |
| **T08** | **权限失效修复**<br>`kdx07_permission_lost_title`<br>`kdx07_permission_lost_description`<br>`kdx07_reselect_file` | **外部文件读取授权已失效**<br>Android 系统已收回对外部存储 SAF 文件的持久访问权限。请重新选择该文件以恢复授权，无需输入密码。<br>**重新选择文件以恢复授权** | **File permission lost**<br>Android revoked persistent SAF access to this external file. Re-select the file to restore authorization without entering passwords.<br>**Re-select file to restore access** | 关键指引：明确这是系统授权到期，且修复仅需“重选”，无需重新输入口令。 |
| **T09** | **换库确认警示**<br>`kdx07_switch_confirm_title`<br>`kdx07_switch_confirm_desc`<br>`kdx07_switch_confirm_action` | **确认切换数据库？**<br>切换数据库将立即锁定当前保险库，彻底清除内存中的活动会话与临时凭据，未提交的草稿将被丢弃。<br>**确认切换并锁定** | **Confirm switching database?**<br>Switching databases will immediately lock the current vault and clear all active in-memory sessions and ephemeral credentials. Unsaved drafts will be discarded.<br>**Confirm Switch & Lock** | 消除意外换库造成的会话中断风险，强化安全锁定感知。 |
| **T10** | **只读来源保护**<br>`kdx07_read_only_badge`<br>`kdx07_read_only_notice` | **只读来源**<br>外部只读来源保护：您可以正常查询、搜索与自动填充，但应用将严格禁用新增、编辑、删除与持久保存，杜绝制造假保存。 | **Read-only source**<br>External read-only protection: Browsing, searching, and autofill are available. Creating, editing, and deleting are strictly disabled to prevent fake saves. | 杜绝假保存，清晰树立只读边界。 |
| **T11** | **旧数据兼容**<br>`kdx07_use_app_password` | 使用应用主密码（旧数据恢复） | Use app master password (legacy data) | 置于底部的兼容入口，明确是针对旧数据，不干扰新流程。 |

---

## 4. 界面形态与组件复用规范

### 4.1 界面形态与布局结构

开库界面的核心定位是**高聚焦度的启动门禁台**。

1. **居中卡片架构（Centered Card Layout）**：
   - 采用 `Card` 配合 `DatabaseManagementPanelShape`（24dp 圆角），默认在屏幕垂直居中；
   - 宽度自适应：在手机竖屏下占屏幕宽度的 `92%`（`Modifier.fillMaxWidth(0.92f)`），在大屏/平板/折叠屏下最大宽度限制为 `440.dp`（`Modifier.widthIn(max = 440.dp)`），避免大屏下输入框过宽导致视线分散；
   - 高度自适应：采用 `wrapContentHeight()`，内容自然堆叠，配合全局 `verticalScroll(rememberScrollState())` 与 `imePadding()`，杜绝软键盘弹出时顶栏或底部操作按钮被截断。
2. **顶栏品牌区（Brand Header）**：
   - 居中 54dp 圆形容器，背景为 `MaterialTheme.colorScheme.primaryContainer`；
   - 核心图标：`Icons.Default.Security`（28dp，Theme Primary）；
   - 大字标：“Monica”，副标：“KeePass 保险库直连”。

---

### 4.2 现有主题与组件复用清单

本设计严格复用 Monica 现有 Material 3 主题系统，坚决不引入外部第三方 UI 库：

| 设计元素 | 复用组件 / 令牌来源 | 参数与规范 | 目的与效果 |
| :--- | :--- | :--- | :--- |
| **主卡片容器** | `Card` / `CardDefaults` | `shape = DatabaseManagementPanelShape` (24dp), `elevation = 6.dp`, `containerColor = MaterialTheme.colorScheme.surface` | 统一管理面板视觉深度，保持与数据库管理、备份设置风格一致 |
| **输入框与子卡片** | `OutlinedTextField` / `OutlinedCard` | `shape = DatabaseManagementFieldShape` (16dp), `singleLine = true` | 优雅舒适的圆角字段容器，防眩光 |
| **主密码输入** | `OutlinedTextField` + `MasterPasswordPolicy` | `keyboardType = KeyboardType.Password`, `imeAction = ImeAction.Done`, `visualTransformation = PasswordVisualTransformation()` | 遵循主密码输入过滤策略，支持软键盘快速回车提交 |
| **密码可见性切换** | `IconButton` + `Icons.Default.Visibility/Off` | 附带 TalkBack `contentDescription`（“显示密码” / “隐藏密码”） | 满足无障碍测试标准 |
| **外部密钥文件卡片** | `OutlinedCard` | 内置 `Icons.Default.Key`/`KeyOff`、文件名单行省略、文件路径副标、右侧“选择/更改”与“清除”图标按钮 | 凸显密钥文件的外部文件属性，消除“保存在应用内部”的误解 |
| **主操作按钮** | `Button` | `shape = DatabaseManagementFieldShape`, `colors = primary` | 强化主路径（解锁、重新授权）的视觉吸引力 |
| **次操作按钮** | `OutlinedButton` / `TextButton` | `shape = DatabaseManagementFieldShape` | 明确主次动作分级（重试、切换库、打开其他） |
| **错误警示容器** | `Card` | `containerColor = MaterialTheme.colorScheme.errorContainer`, `contentColor = MaterialTheme.colorScheme.onErrorContainer` | WCAG AAA 级高对比度错误提示区 |
| **只读来源保护卡** | `Surface` | `color = tertiaryContainer.copy(alpha = 0.5f)`, `border = tertiary 1dp` | 醒目而不具攻击性的警示色彩 |

---

## 5. 响应式与可访问性设计规范（全覆盖检查表）

本设计针对严苛的真实 Android 使用场景进行了系统性防护：

### 5.1 深色主题与高对比度（WCAG AAA 级）

- **背景与表面**：深色模式下背景为系统纯暗色，卡片容器为 `MaterialTheme.colorScheme.surface`，形成清晰的分层感知；
- **错误状态**：失败与失权采用 `errorContainer`（暗深红）与 `onErrorContainer`（高亮浅粉红），对比度达到 7:1 以上，满足 WCAG AAA 文本可读性标准；
- **只读状态**：采用 `tertiaryContainer` 与 `onTertiaryContainer`，对比度 > 7:1，区分于严重错误；
- **边框对比度**：输入框与密钥文件卡片在暗色模式下使用 `outlineVariant` 或 `primary.copy(alpha = 0.5f)`，确保在各种亮度屏幕上轮廓清晰。

---

### 5.2 大字体缩放适配（Font Scale > 1.3x）

- **全流程滑动兜底**：主外层 Box 配置 `verticalScroll(rememberScrollState())`，在 1.5x 或 2.0x 极端字体放大下，内容纵向自由延伸，不出现文字重叠；
- **文本单行与省略保护**：数据库名称与密钥文件名配置 `maxLines = 1, overflow = TextOverflow.Ellipsis`，在大字体下右侧操作按钮不会被推挤出可视边界；
- **按钮尺寸灵活性**：所有按钮高度采用内边距撑开，不写死固定的过小高度（如固定 36dp），保证大字体下文字垂直居中不被裁切。

---

### 5.3 横屏与小屏防挤出防护（720x360dp 极端用例）

- **防裁切保证**：在 720x360dp 等极端车载横屏、小屏或分屏模式下，卡片 `wrapContentHeight()` 结合滑动视图，确保解锁按钮与次要操作完整可触达；
- **横向边距保护**：水平内边距使用弹性比例（`fillMaxWidth(0.92f)` + `widthIn(max = 440.dp)`），避免横屏下卡片铺满全屏导致左右内容空旷或比例失调。

---

### 5.4 软键盘避让与焦点切换

- **输入法避让**：外层容器统一添加 `Modifier.imePadding()`，软键盘升起时，界面自动向上平滑平移，保证输入框与主操作按钮恒定停留在键盘上方；
- **焦点链闭环**：密码输入框绑定 `ImeAction.Done`；用户在软键盘上点击“完成/回车”键时，若当前凭据有效，直接触发 `onUnlock()` 解锁逻辑，无需收起键盘再手动点击按钮。

---

### 5.5 系统返回键与手势层级

1. **开库中（S03: Opening）**：
   - 挂载 `BackHandler(enabled = true) { onCancel() }`；
   - 用户在开库中按下返回键或滑动侧边返回手势，立即安全取消当前解密协程，安全回退至 S02 准备页，绝不退出应用。
2. **换库二次确认（S06: SwitchVaultConfirm）**：
   - 弹窗支持点击外部空白处或系统返回键安全 Dismiss，原库状态保持锁定前原貌。
3. **无库首次启动（S01: NoVault）**：
   - 无任何可回退上级页面，按下返回键系统直接退出应用。

---

### 5.6 TalkBack 无障碍与屏幕朗读

- **标题语义标注**：品牌区域使用 `Modifier.semantics { heading() }`，TalkBack 能够优先朗读页面核心标题；
- **实时区域动态插播**：开库进度指示器与失败横幅标注 `Modifier.semantics { liveRegion = LiveRegionMode.Polite }`，当状态从 Ready 变为 Opening 或 OpenFailed 时，TalkBack 会主动向视障用户语音朗读当前进度和失败原因；
- **按钮角色声明**：所有自绘文本与药丸按钮显式标注 `Modifier.semantics { role = Role.Button }`；
- **密码图标朗读**：密码可见性切换按钮提供动态中英文 `contentDescription`（“显示密码” / “隐藏密码”）。

---

## 6. 静态 Preview 与单元测试设计

### 6.1 静态 Compose Preview 场景覆盖（11 套典型场景）

全部预览独立实现于 [`app/src/main/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartPreview.kt`](app/src/main/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartPreview.kt)：

1. `PreviewNoVaultLight`：无库首次启动（浅色模式，展示品牌与打开/新建双卡片）；
2. `PreviewNoVaultDark`：无库首次启动（深色模式）；
3. `PreviewReadyWritable`：准备解锁（可写普通库，已输入主密码，解锁按钮高亮激活）；
4. `PreviewReadyReadOnlyWithKeyFile`：准备解锁（只读库 + 已选外部密钥文件 + 只读警告横幅）；
5. `PreviewOpeningWithCancel`：开库中（循环进度条 + 阶段文案 + 取消开库按钮）；
6. `PreviewOpenFailedInvalidCredential`：开库失败（凭据不匹配，错误卡片高亮，密码清空）；
7. `PreviewOpenFailedCorrupted`：开库失败（文件损坏，格式无法解析排错指引）；
8. `PreviewUnavailablePermissionLost`：外部失权（权限丢失，展示大号“重新选择文件以恢复授权”主按钮）；
9. `PreviewSwitchVaultConfirm`：换库二次确认弹窗（明确告知锁定当前会话与清空凭据）；
10. `PreviewSmallLandscape`：720x360dp 极端小屏横屏适配预览；
11. `PreviewLargeFontScale`：1.5x 系统大字体缩放适配预览。

---

### 6.2 状态机单元测试覆盖（12 项测试）

全部用例实现于 [`app/src/test/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartUiStateTest.kt`](app/src/test/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartUiStateTest.kt)：

1. `no vault state is single object without initial credentials`：无库状态不预置任何凭据；
2. `ready state unlock enabled when password is provided`：输入密码激活解锁；
3. `ready state unlock enabled when keyfile is picked without password`：仅密钥文件库激活解锁；
4. `ready state unlock enabled when database requires remembered keyfile without typing password`：已记住密钥文件库激活解锁；
5. `ready state unlock disabled when password empty and keyfile absent on optional keyfile db`：空凭据阻断解锁；
6. `ready state unlock disabled when source access is permission lost or unavailable regardless of input`：文件失权时输入密码亦阻断解锁；
7. `draft clearSecret clears password and visibility while preserving selected keyfile`：清除机密时正确擦除密码与掩码，保留密钥文件选择；
8. `draft toString does not reveal master password`：`toString()` 输出 `[PROTECTED]`，杜绝 Logcat 泄露；
9. `unavailable state correctly distinguishes permission lost vs unavailable`：严格区分失权与文件缺失；
10. `switch vault confirm state retains target database and current database`：换库二次确认完整保留新旧库上下文；
11. `read only source protection invariant is marked in database item`：只读属性精准标记；
12. `opening state has valid phase message and database` / `open failed state retains failure type and draft for safe retry`：开库与失败恢复状态模型完整。

---

## 7. 残余风险与未覆盖状态说明

1. **系统 SAF 文件选择器外部取消**：
   - 当用户在系统文件选择器（`OpenDocument`）中点击物理返回键或取消时，系统返回 `null` URI；界面必须保持在原状态，不触发意外报错；
2. **外部只读文件在系统文件管理器中被修改或撤销写权限**：
   - 若外部云盘同步客户端在后台将只读文件篡改，核心层将通过 `SourceChanged` 进行防御性锁定；界面在接收到错误信号后将回到 S04 引导重新加载；
3. **折叠屏展开与极小分屏窗口**：
   - 依赖 Compose 的弹性 `Box` 与 `verticalScroll`，在极其极端的 200dp 高度分屏下可能需要连续滑动，建议用户在全屏模式下完成首次开库。
4. **下游接入与设备验收依赖**：
   - 本设计交付后，由下游接入任务与 QA 结合真机/模拟器进行无障碍朗读、分屏焦点、实体外接键盘 Tab 键切换以及多语言布局验收。
