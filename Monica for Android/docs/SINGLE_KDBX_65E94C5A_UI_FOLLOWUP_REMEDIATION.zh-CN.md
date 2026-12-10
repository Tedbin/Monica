# 单 KDBX：65e94c5a 后四项 UI 遗留问题的代码级整改方案

日期：2026-10-25。基线：`no-bitwarden`，`65e94c5a0dbe49b305717704e768f0bf8113f6bb`。

## 1. 交付范围与证据边界

本文接续 [342fabc 后续整改方案](SINGLE_KDBX_342FABC_FOLLOWUP_REMEDIATION.zh-CN.md)，只处理本轮反馈的密码库/Steam 无效菜单、验证器计数不一致、密码页工具栏与编辑器未恢复、验证器固定搜索框与工具栏未恢复。本文是待实施的代码修改方案，不是修复完成报告。

- 本次核对的 HEAD 即用户指定提交；工作区开始时干净。
- 原产品表现层继续以 `da73ad9aae38df507e4ba5e86bd7e5f997654f38` 为对照；不得把旧多库/Room 容器原样接回 active 路由。对照结果：`PasswordListTopSection.kt`、`AddEditPasswordScreen.kt` 相对该提交没有变化；`TotpListContent.kt` 仅有身份验证相关差异，原顶部布局仍可作为抽取来源。
- 证据为本地 Git 与一手源码。未执行构建、单测、安装、设备复现或截图比对；源码可证明的接线缺口与设备实际表现分别标注。
- 只新增本文；不修改 Kotlin、资源、数据库、旧 tracker 的完成勾选或其他历史验收记录，不提交代码。
- 下文缩略源码路径均相对 `app/src/main/java/takagi/ru/monica/`；行号固定于上述基线，实施前按符号重新定位。

## 2. 已确认的问题与修改方向

| 用户反馈 | 基线源码事实 | 整改目标 |
| --- | --- | --- |
| 密码库、Steam 的文件夹/管理数据库内容无意义 | 概览共享工具栏仍渲染数据库选择器与管理入口；active 概览传空数据库列表和空 scope 回调。Steam 复用原多源工具栏，需同样按单库能力收敛 | 去掉普通页的数据库切换/内容管理入口，保留真实当前库分组浏览和有用菜单 |
| 验证器卡片数与打开后数量不同 | snapshot 按条目主类型计数，打开列表却接受 `kind == TOTP || otpAvailable` | 统一同一当前库快照上的验证器成员集合；不能靠强行刷新或改文案掩盖 |
| 密码标签未恢复，换库冗余，新建仍简陋 | `ActiveVaultPasswordPane` 只复用了 `ExpressiveTopBar` 外壳，actions 仍是搜索/换库/新增/锁定；新增仍进入五字段简易编辑器 | 恢复原筛选、搜索、更多与显示设置；复用原编辑器表现层，保留 active 写入路径 |
| 验证器固定搜索框与同类工具栏缺失 | `ActiveVaultAuthenticatorPane` 委托 `ActiveVaultContentPane`；共享列表仍是自画标题行 + 常驻 `OutlinedTextField` | OTP 正式入口接原搜索交互和原工具栏能力，不影响钱包/笔记的现有安全边界 |

## 3. 文件级证据、修改接口与实施步骤

以下新增符号均为**建议设计，尚未实现**；现有符号和拟新增符号分开说明。实施应提取原 renderer、接 active adapter，而不是再建一套外观近似的简化 UI。

### 3.1 密码库与 Steam：删除的是跨库入口，不是全部文件夹功能

#### 3.1.1 密码库概览

源码依据：

- `ui/vaultv2/VaultOverviewScreen.kt:160–163` 无条件绘制文件夹图标，语义是 `vault_overview_choose_database`，不是当前库分组。
- 同文件 `:175` 无条件调用 `DatabaseManagerMenuItem`，`:190–205` 仍挂载跨库选择菜单。
- `keepass/ActiveVaultOverviewPane.kt:128–143` 调用共享 screen 时传入空的三类数据库列表，`onSelectScope = {}`、`onOpenSource = {}`。因此沿用旧数据库选择器不是完整功能恢复。
- `ui/screens/DatabaseManagerMenu.kt:20–24` 在参数非空时渲染并打开管理页；它不是必然无响应的空函数。本轮移除理由是单库正式页面不需要重复的数据库内容管理入口，不能误报为该方法本身失效。
- `ActiveVaultOverviewPane.kt:245–247` 的概览内部列表还残留换库文本按钮，应一并去除，避免仅修概览首页。

最小修改：

1. 为共享 `VaultOverviewScreen` 增加明确的展示能力参数，例如拟新增 `VaultOverviewUiCapabilities(showDatabaseScopePicker, showDatabaseContentManager, canScanFido)`。保留 legacy 调用默认语义；active 调用明确关闭前两项。不用空列表、回调是否为空或当前数据库数量推断产品模式。
2. 将 scope 图标、`showSources` 菜单和数据库管理菜单项都置于对应 capability 下；能力关闭时同时收起已展开菜单，并移除无意义的弹出层。保留搜索、概览定制及确有可执行链路的其他菜单。
3. 不删除 `DatabaseManagerMenuItem`、原生管理页、导航路由、实体或 DAO；只移除本轮普通页面的入口。禁用后端继续使用既有 feature flag，不新增绕过开关。
4. 保留 `onOpenFolder`、概览 `FOLDERS` 模块和当前库分组筛选。删除“选择数据库”的 Folder 按钮不等于取消 KDBX 原生分组。
5. 删除 active 内部列表的 `overview_filter_switch` 按钮；锁定能力保留，读写能力和原搜索行为不变。共享工具栏收窄后复核标题保留空间，不留下按旧三个按钮硬编码的多余空白。

概览当前还传 `onScanFidoQr = {}`（`:164`）。不能因为保留更多菜单而继续渲染无动作的扫码入口：从正式宿主注入受会话约束的真实回调，或在能力未接入时不展示；这与删除数据库管理是两项不同工作。

#### 3.1.2 Steam

源码依据：

- Steam 没有 `ActiveVaultSteamPane.kt`；正式实现是 `steam/ui/SteamScreen.kt`，由 `SimpleMainScreen.kt:2701`、`:3114` 两处布局分支调用。
- `SteamScreen.kt:1348–1371` 组装多源选择菜单；`SteamRootTopBar:1903–1908` 无条件显示数据库来源 Folder 图标；`:1937` 无条件挂载菜单；`SteamTopActionsMenu:2014–2018` 显示管理数据库内容入口。
- `steam/ui/SteamViewModel.kt:237` 已使用 `SteamActiveVaultBridge.isSingleVaultMode()`，`:381` 在单库模式拒绝非 KeePass 来源。UI 却仍渲染多源选择器，属于展示与业务模式不一致。

修改落点：

- `SteamScreen` 从同一个模式来源取得单库状态，并给 `SteamRootTopBar`、`SteamTopActionsMenu` 传明确能力；单库关闭来源按钮、来源弹层和数据库内容管理项。保留共享组件与 legacy 分支，避免物理删除兼容实现。
- 模式/会话变化时关闭旧 `showStorageSourceMenu`，取消失效的来源选择回调。双栏与单栏都通过同一能力接线，不能只改 `SimpleMainScreen` 的一个调用点。
- 保留令牌、确认、库存、市场的分区切换、待确认徽标、搜索、原刷新条件、添加账号和独立设置入口，不把整个更多菜单删掉。Steam 自身登录/确认网络能力不等于已禁用的数据库远程同步，不能一起短路。
- 检查隐藏选择器后的旧 `folderId`：`SteamViewModel.selectFolderFilter:368–372` 会保存筛选，`SteamScreen:406–408` 会使用它过滤。单库默认页面应明确归一为当前库全部账号，避免旧筛选继续隐形减少结果；若将来保留当前库分组，则提供独立可见的分组筛选，而不是重新开放数据库来源菜单。
- 保留 `selectStorageSource` 等底层访问守卫。隐藏入口不是授权；非当前库、旧会话或迟到选择仍应被既有 active 边界拒绝。

#### 3.1.3 “移除换库”的准确边界

本轮移除普通已解锁页面的冗余换库按钮，不取消显式更换活动库能力。`MainActivity.kt:1364–1370` 的 `onSwitchVault` 会先撤销旧会话再导航到 `ActiveVaultStart`，应保留。

- `ActiveVaultPasswordPane.kt:245–247`、`ActiveVaultContentPane.kt:306–308` 及概览内部列表不再显示换库。
- 不直接删除整条 `onSwitchVault` 参数链；`ActiveVaultLocked` 仍用它退出/修复/重新选择文件（`ActiveVaultPasswordPane.kt:105–108`）。开始页继续承接库选择与创建。
- 本轮不要求在设置页再增加重复入口，也不自动删除旧库登记或文件。锁库后不得继续显示条目数或摘要。

### 3.2 验证器数量：统一“列表成员”而不是修改主类型

#### 3.2.1 直接原因与可验证示例

| 环节 | 基线行为 | 定位 |
| --- | --- | --- |
| 概览卡片 | `items.groupBy { it.type }`，带 OTP 的密码仍映射成 PASSWORD | `ActiveVaultOverviewSnapshotAdapter.kt:31,39,77–80` |
| 卡片数字 | 直接显示 `snapshot.typeCounts` 对应值 | `ui/vaultv2/VaultOverviewTypeGrid.kt:39–41` |
| 点击后内部列表 | AUTHENTICATOR 接受 `kind == TOTP || otpAvailable` | `ActiveVaultOverviewPane.kt:157,180–188` |
| 验证器标签页 | `filterAuthenticator()` 使用同一 OR；VM 经 `bridge.authenticatorRows(query)` 获取 | `ActiveVaultContentReadModel.kt:185–188`；`ActiveVaultContentReadViewModel.kt:608–615` |

虚构数据：1 个独立 OTP、1 个带 OTP 的登录、1 个不带 OTP 的登录。基线卡片数字为 **1**，打开集合为 **2**。`ActiveVaultAuthenticatorIntegrationTest.kt:15–62` 已有这种三行 fixture，并断言列表为 2，但没有断言概览 adapter 的计数。

这是静态调用链可以直接证明的口径差异，不是已证实的 Room 缓存、后台同步或跨库混入。实际设备数据的具体差额仍需运行验收。

#### 3.2.2 最小代码修改

在 `ActiveVaultContentReadModel.kt` 附近提取纯成员谓词，三处共用。示意代码仅说明改法，尚未落地：

```kotlin
internal fun ActiveVaultContentIndexRow.belongsToAuthenticatorList(): Boolean =
    kind == ActiveVaultContentKind.TOTP || otpAvailable

// ActiveVaultOverviewSnapshotAdapter.toSnapshot()
val typeCounts = items.groupingBy { it.type }.eachCount().toMutableMap().apply {
    this[VaultV2ItemType.AUTHENTICATOR] =
        rows.count { it.belongsToAuthenticatorList() }
}
```

同步将 `ActiveVaultContentIndex.filterAuthenticator()` 和概览 AUTHENTICATOR 筛选改为此谓词。也可提取 `authenticatorRows()` 集合选择器，但不要只在 adapter 复制一遍 OR 继续留下三套策略。

关键约束：

- 不把登录主类型强制改为 AUTHENTICATOR，不给 `snapshot.items` 追加 OTP 副本，不为显示创建 Room 行或新 UUID。带 OTP 登录同时属于密码/验证器两类，但“全部条目”只出现一次，所以类型卡片数字之和不必等于总条目数。
- 保留 native UUID/uiKey 身份；不按标题、账号、seed 或瞬时代码合并。同名不同 UUID 和相同 seed 的独立条目仍是不同条目。
- 数字定义为“可进入该验证器列表的条目数”，不是“现在能生成时间码的数量”。`otpAvailable` 对 HOTP 有特殊处理（`ActiveVaultContentReadModel.kt:287–290`），独立 TOTP-kind HOTP 依靠 OR 左侧仍在集合内；不能简化成只计 `otpAvailable`。登录 HOTP 的策略扩展另行定义，不在修数字时悄悄迁移语义。
- 相等断言限定同一活动库、同一源修订、同一范围、空搜索。开启搜索后结果数可以少于全量卡片数；若展示筛选结果数字，要从该筛选集合派生。
- 不跨会话缓存 counts。计数和列表都从有效 lease 对应的索引产生；源修订变化、锁定与切库后的刷新不能发布旧结果。

相邻体验缺口：`ActiveVaultOverviewPane.kt:297–305` 的内部列表目前对所有类型都画 `PasswordEntryCard`，并按 `row.kind` 打开详情；带 OTP 的登录由 `SimpleMainScreen.kt:2104–2109` 送入密码详情。这不是数字差额的原因。若要求验证器类型列表与 OTP 标签一致，应按**展示上下文**选 `TotpCodeCard` 与 OTP 详情适配，不篡改条目主类型/UUID，也不切换底部标签。计数修复不能单独作为“验证器体验完全恢复”的凭证。

### 3.3 密码标签：恢复原操作区，而不是只使用原搜索框

#### 3.3.1 当前路径与缺失点

`ActiveVaultPasswordPane.kt:125–136` 的正式列表走私有 `ActiveVaultList`。`:217–264` 虽然调用 `ExpressiveTopBar`，actions 只有只读提示、搜索、换库、新增和锁定；原分类与更多菜单未接入。`:266–295` 的横向分组 chips 不能替代原筛选面板、原显示设置与完整操作区。

原实现仍在 `ui/password/PasswordListTopSection.kt`（package 实为 `takagi.ru.monica.ui`）：

- `:214` 起为 `ExpressiveTopBar`；`:236` 起分类、搜索、更多操作。
- `:545–555` 调用 `CommonPasswordTopActionsMenuItems`，包含显示选项、常用账号模板、时间线、回收站、归档、可选设置、FIDO 扫码等；具体菜单定义在 `ui/password/PasswordTopActionsMenu.kt:98` 起。
- `:839–854` 使用 `PasswordDisplayOptionsSheet`，更新堆叠、分组和卡片显示模式。

原 `PasswordListTopSection` 的签名直接要求 `PasswordViewModel`、多后端 ViewModel、Room 分类与后端 repository（`:85–157`），不能原样放进 active 页面。

#### 3.3.2 抽取与接线方案

1. 从原 top section 抽取纯显示部分，例如拟新增 `PasswordListToolbarSurface`：接收当前库显示状态、搜索状态、能力和显式回调/slots；不得内部调用 DAO、旧解密或按旧 ID 加载数据。legacy 容器也调用同一 renderer，避免复制两套工具栏。
2. active 容器提供真实的当前库筛选。分类按钮仍可用，但内容只包括当前库分组、收藏等合法筛选，不提供库来源切换、Monica 本地、Bitwarden/MDBX。本轮要求删除的是数据库来源 Folder，不是密码标签有实际筛选能力的分类按钮。
3. 恢复原顺序的分类/搜索/更多和原弹层锚点，新增沿用原 FAB/入口布局；保留锁库能力，但不要让额外的换库/加号/锁头挤掉原工具栏。若锁库移入更多菜单，必须有可访问标签和真实回调。
4. 复用 `PasswordDisplayOptionsSheet`；显示/分组/堆叠选项必须实际影响 active 列表，不是只更新偏好。必要的列表纯显示部分从 `PasswordListContent` 提取，由 active adapter 供数据；不能为了展示旧堆叠而重新读取 Room 内容副本。
5. 模板接新的 active 编辑器；FIDO/设置从宿主传真实动作。时间线/回收站/归档只能在有当前 KDBX 能力适配时接入，禁止直接连旧 `TimelineViewModel` 或旧 Room 列表。缺能力必须列为待完成并说明，不用空回调或把全部能力设 false 来宣称恢复。
6. 原页面存在但分支明确禁用的功能继续隐藏：关联独立笔记、禁用后端、远程同步和附近同步。原样式恢复不等于重新启用它们。

建议在实现 PR 附逐项能力表：**原入口 → active 实现 → 可写/只读条件 → 行为测试**。核心分类、搜索、更多、显示模式和新建未闭环前，不标记密码标签恢复完成；范围外的历史/归档能力明确列出缺口。

### 3.4 新建/编辑密码：恢复原编辑器表现层与字段契约

#### 3.4.1 为什么仍是简陋模式

- `SimpleMainScreen.kt:1343–1344` 在有效 active 状态调用 `activeVaultReadViewModel.startCreate()`，并不进入 legacy `AddEditPasswordScreen`。
- `ActiveVaultPasswordPane.kt:111–119` 选择简易 `ActiveVaultPasswordEditor`；`:462–519` 仅绘制标题、用户名、密码、网址、备注五个字段，`:522–546` 为底部取消/保存按钮。
- `ActiveVaultPasswordReadViewModel.kt:42–50` 的草稿仅支持上述五字段；`:408–415` 写入转换也只传这五项。只改 Card 圆角或跳回旧路由都不能恢复完整编辑器。
- 原 `ui/screens/AddEditPasswordScreen.kt` 的 `AddEditPasswordScreen:291`、私有 `PasswordEntryEditor:397` 耦合旧 ViewModel 和加载/保存；大量字段使用 `rememberSaveable`（`:490` 起）。直接调用会带回旧持久化/身份假设。
- 原布局尚在：`Scaffold/TopAppBar:3566–3582`、保存 FAB/凭据编辑条 `:3584–3655`、IME 与 LazyColumn `:3657–3673`、存储位置卡片 `:3678`、多网址 `:3946–4042`、自定义字段 `:4626`、生成器 `:5206`、图标与模板选择 `:5260–5270`。

#### 3.4.2 必须拆成“原表现层 + 两类容器”

```text
原 AddEditPasswordScreen（兼容容器） ─┐
                                  ├─ PasswordEditorSurface（拟从原布局提取）
ActiveVaultPasswordPane（会话容器） ─┘       ↑ state / field changes / actions
       └─ ActiveVaultPasswordReadViewModel
             └─ active create/update bridge → KDBX transaction → 读回校验
```

实施要求：

- 共享 Surface 不自行读取 `PasswordViewModel`、DAO、旧密码 ID、storage target 默认值；把图标、模板、生成器、字段/section 与保存回调显式传入。旧容器保留兼容逻辑，不复制整份数千行 editor。
- active 使用会话内 draft/state holder，按有效 session/generation 绑定；不得照搬 `rememberSaveable`、`SavedStateHandle`、DataStore 或 Room 草稿。URI/最小登记元数据与标题、分组、密码、搜索词等内容分开。
- 保留原 Scaffold、导航、卡片层级、间距、按钮/FAB、显隐/生成器、字段展开、内容模式/经典模式和设置驱动外观。当前库的位置展示允许改为不可换库的当前位置，不渲染多目标选择器或空目标默认回退。
- `ActiveVaultPasswordReadViewModel.startCreate/startEdit/updateDraft/save:208–257` 与 `ActiveVaultPasswordEditorDraft` 扩展字段契约；再同步 create draft、update draft、编码、提交后读回验证。仅给 UI 新增字段但 `toWriteDraft()` 丢弃，属于保存缺陷而不是恢复完成。

| 原编辑能力 | active 数据/动作要求 | 本轮验收边界 |
| --- | --- | --- |
| 标题、用户名、密码、网址、备注 | 延续现有 native UUID 更新与五字段映射，密码原样输入 | 原卡片、显隐、键盘/保存状态恢复，重开 KDBX 值一致 |
| 图标、模板、密码生成器 | 图标与模板走当前库可持久化表示；生成器只改内存草稿 | 入口可用，不退回另一套五字段页面 |
| 多网址、凭据组、应用匹配、自定义字段 | 建立原格式 codec/展示 adapter；保留字段保护属性与未改动字段 | 不能只显示后丢弃；未实现必须明确阻止相应编辑并列待办 |
| 当前库分组/位置 | 当前会话的原生 group 身份；创建/移动 writer 能力逐项补足 | 不回落根组冒充选中组，不开放跨库写入 |
| 登录自带 OTP | 扩展 editor 对 `ActiveVaultPasswordDraft.otp/clearOtp` 的显式接线 | 编辑密码其他字段不清 OTP；删除 OTP 只在显式意图下发生 |
| 嵌入备注/钱包、附件等 section | 沿用现有当前库内容 codec/lease-bound 能力，缺失时补接口 | 不混成独立笔记，不恢复关联笔记，不为 UI 读取旧附件副本 |

`ActiveVaultContentFields.updateFields:228–245` 当前明确保留未列出的字段。新增完整 editor 时应延续这种局部修改语义，可采用拟新增的 `Unchanged / Set(value) / Remove` patch 表示：**没有编辑该能力**不等于**保存空值删除该字段**。多值、受保护自定义字段、原生图标、OTP、附件和内容块都要有 round-trip 测试；不能用默认空集合覆盖用户未编辑的内容。

复用 `ActiveVaultPasswordWrite.kt`、`ActiveVaultPasswordWriteBridge.kt` 既有事务、修订和校验边界，按需扩展而非另建 Room 保存通道。保存按钮只能在 KDBX 持久化/读回契约完成后报成功，`DurableNeedsRecovery`、源冲突、失权和只读保留准确结果。取消或锁库后清除草稿引用；已落盘事务不承诺可撤回。

### 3.5 验证器标签：单独恢复 OTP 的顶部与搜索

#### 3.5.1 漏改路径

`ActiveVaultAuthenticatorPane.kt:40–69` 只是把 OTP surface 传给 `ActiveVaultContentPane`。后者 `ActiveVaultContentList:283–323` 仍自画标题/换库/新增/锁定行，`:324–333` 无条件放 `OutlinedTextField`。上一轮密码和概览使用了 `ExpressiveTopBar`，不会自动覆盖这条独立路径。

原验证器工具栏在 `ui/totp/TotpListContent.kt:730–872`：分类/搜索/更多、快速扫码、FIDO 扫码、标准/瓷砖布局切换和可选设置。该容器依赖 `TotpViewModel`、`PasswordViewModel`、Room 与旧分类管理，不能整体接回。

#### 3.5.2 修改落点

1. 从原 OTP 列表提取拟新增 `AuthenticatorToolbarSurface`（或同等纯展示组合），使用现有 `ExpressiveTopBar` 与原菜单视觉。与密码页共用基础胶囊，不强行合并两类不同的菜单和筛选。
2. 在 `ActiveVaultAuthenticatorPane` 接 OTP 专属 list/header。可给共享 `ActiveVaultContentPane` 增加可选 header/list slot，或提取共用的状态/详情/写入外壳；不要为 OTP 修搜索而盲改钱包、笔记所有 surface 的标题和菜单。
3. 删除 OTP 列表的常驻搜索框与换库按钮，使用搜索图标/下拉展开原胶囊。`query` 继续连接 OTP 自己的 ViewModel，不能与密码页共享可变查询。
4. 恢复当前库内分类/分组筛选、更多菜单、快速扫码与标准/瓷砖布局切换。布局切换必须实际改变 active 列表而不是只写偏好；沿用 `TotpCodeCard`/原布局组件及设置，不复制第二套倒计时。
5. `SimpleMainScreen.RenderActiveVaultOtp:1913` 起补真实回调/设置接线。扫码结果只放内存草稿，由有效、可写的当前库保存；返回扫码时锁库或切库必须拒绝旧结果。只读库允许阅读/搜索/合法复制，隐藏或禁用导入写入并解释。
6. 不在更多菜单重新带回 `DatabaseManagerMenuItem`、跨库来源、Bitwarden/MDBX 或附近同步。FIDO 与设置只在有效能力下呈现，不能使用 `{}` 空动作。

### 3.6 密码、概览、OTP 的共同交互与安全退出条件

- 复用 `ExpressiveTopBar.kt:75–113` 的既有搜索返回契约：IME 显示时先收键盘，后续返回才清查询/焦点并退出搜索；按详情/多选状态设置 `searchBackEnabled`，避免外层 `BackHandler` 抢走事件。
- 列表与空态都能下拉搜索，详情、编辑、多选等不应误触发。保留中英文 IME composition、光标位置、滚动、键盘避让和原动效；不要重写已验证的 Expressive 输入算法。
- 页面状态用有效会话身份/generation 绑定。库 ID 不足以区分同一库锁定后重新解锁；退出组合也不等于异步结果自动失效。搜索、筛选、菜单、列表、代码和草稿都不能跨会话复活。
- 纯显示偏好可留设置；含内容的筛选值、分组名、搜索词和条目不能进入 SavedState/普通持久化投影。复用原 renderer 时审计其 `rememberSaveable`；例如 `VaultOverviewScreen.kt:97–98` 仍保存查询状态，不能不加处理直接搬用。
- 写、复制、揭示、OTP 生成与附件输出最终执行点维持 lease/revision 检查。锁定、超时、切库、系统锁屏和迟到结果都应拒绝旧内容；只隐藏按钮不能替代授权。
- 不改现有 Room schema、列、历史迁移、sealed 后端或 `boundNoteId`。不改生物识别登记和 R8 配置；本轮无需因为 UI 改造提升数据库版本。

### 3.7 建议文件清单与实施顺序

| 文件/模块 | 修改职责 |
| --- | --- |
| `keepass/ActiveVaultOverviewSnapshotAdapter.kt`、`ActiveVaultContentReadModel.kt` | 提取验证器成员谓词，统一计数/筛选，不重复投影条目 |
| `keepass/ActiveVaultOverviewPane.kt` | 移除内部列表换库、注入单库菜单能力；按需补 OTP 类型列表的展示上下文 |
| `ui/vaultv2/VaultOverviewScreen.kt` | 按能力隐藏 scope/管理入口，保留定制、搜索、当前库分组；清理失效弹层状态 |
| `steam/ui/SteamScreen.kt`、必要时 `SteamViewModel.kt` | 根顶部/更多菜单按单库收敛；消除不可见的旧 folder 筛选，保留业务分区与授权 |
| `ui/password/PasswordListTopSection.kt`、`PasswordTopActionsMenu.kt`、原列表表现层 | 提纯原工具栏、显示设置和列表渲染；legacy 保留兼容调用 |
| `keepass/ActiveVaultPasswordPane.kt`、`ui/PasswordTabPane.kt` | 使用共享工具栏与 editor；移除正常页换库；保持锁定/详情/编辑状态门 |
| `ui/screens/AddEditPasswordScreen.kt`、拟新增共享 editor Surface | 提取原布局、字段和动作接口，不把旧 VM/持久化状态带入 active |
| `keepass/ActiveVaultPasswordReadViewModel.kt`、create/update draft、codec 与 bridge | 全字段内存草稿/patch、保存和读回校验闭环，保留未修改字段与保护标记 |
| `ui/totp/TotpListContent.kt`、`ActiveVaultAuthenticatorPane.kt`、`ActiveVaultContentPane.kt` | 提纯 OTP 原顶部/布局，替换 OTP 常驻搜索，不误伤其他 surface |
| `ui/SimpleMainScreen.kt` | active OTP/密码/概览回调与能力接线，覆盖窄宽屏调用，不回到旧数据容器 |
| `app/src/test/`、`app/src/androidTest/` | 成员集合/计数、能力、完整编辑 round-trip、active 正式入口和截图回归 |

执行顺序及退出门槛：

1. **先锁定回归输入**：三行 OTP fixture + 带完整字段的虚构 KDBX；为 count、菜单能力、编辑保存建立红灯断言。入口使用正式 active 容器，不用仅检查源码字符串的测试代替。
2. **小步修计数与冗余入口**：统一成员策略、移除密码库/Steam 来源与管理入口、移除正常页换库；退出条件是同修订集合一致且有用菜单不丢。
3. **提纯并恢复两个工具栏**：密码与 OTP 使用原表现层，补显示模式、筛选、真实菜单回调及搜索契约；退出条件是无常驻 OTP 搜索、无空壳按钮、偏好真实生效。
4. **完整恢复密码编辑器**：抽原 Surface，扩充 active 草稿/codec/读回验证，再同时替换新增与编辑；退出条件是非空复杂条目保存后可重新开库且未编辑字段不丢。
5. **正式入口与生命周期验收**：完成下一节矩阵和同配置截图对照，分别记录通过/失败/未执行。有必需能力未接入时只记录部分完成，不沿用旧 tracker 的勾选宣称本轮通过。

## 4. 验收与交付状态

### 4.1 必补测试与用户可见验收矩阵

| 场景 | 必须断言 |
| --- | --- |
| 三行 OTP fixture | 独立 OTP + 登录自带 OTP + 普通登录：卡片=2、默认验证器列表=2，`Set<uiKey>` 相同，密码主类型和全部总数不变 |
| OTP 边界 | 空列表、HOTP、不可用材料、同名不同 UUID、同 seed 不同条目；沿用定义的成员策略，不伪造时间码或复制条目 |
| 概览范围 | 无来源 Folder、无管理内容项；有搜索/定制；当前库分组模块仍打开正确范围，内部列表无换库 |
| Steam 单库 | 无来源 Folder/弹层和管理内容；四分区、徽标、搜索、适用刷新、添加账号保留；旧 folder 筛选不隐形隐藏账号 |
| 密码顶部 | 当前库分类/搜索/更多可见可点，显示设置真实影响卡片/分组；无冗余换库，锁库仍可达 |
| 原新建/编辑 | 底部 FAB、顶部新增和详情编辑若存在均进共享原 Surface；经典/内容模式、图标、生成器、显隐、多字段与保存反馈正确 |
| KDBX round-trip | 多网址、凭据/自定义字段保护属性、OTP、嵌入内容、附件/图标/分组按支持能力保存；只修改普通字段不丢其他内容，不清 `boundNoteId` |
| OTP 顶部 | 默认无固定搜索框；分类/搜索/更多、扫码、布局切换按能力可用；密码和 OTP 查询互不串词 |
| 搜索与返回 | 图标/下拉、空态、中英文输入/光标、先收 IME 后退出搜索、清词、详情/多选优先级；无重复输入框或外层返回抢占 |
| 只读与失败 | 禁写不禁浏览；源失权/锁定/冲突/写失败无 Room-only 成功，恢复待完成不伪装已保存；重复点击不重复创建 |
| 生命周期 | 搜索/编辑/扫码/菜单展开中锁库、切库、超时或系统锁屏；旧内容/计数清空，迟到结果不能复制、保存或发布到新库 |
| 正式路由和视觉 | 概览、密码、OTP、Steam；窄屏/双栏、大字体、深浅主题、动态色与 reduced motion；同虚构数据/设置对照原设计，不能只测未被路由使用的旧组件 |

建议新增测试名（**均未实现**）：`ActiveVaultOverviewSnapshotAdapterTest`、`SingleVaultToolbarCapabilitiesTest`、`ActiveVaultPasswordEditorRoundTripTest`、`ActiveVaultToolbarUiTest`。扩展已有 `ActiveVaultAuthenticatorIntegrationTest`、`kdx06b/ActiveVaultPasswordWriteServiceTest`、`ActiveVaultPasswordWriteIsolationTest`、`kdx08a/ActiveVaultContentReadTest` 及 Expressive 系列测试，覆盖真实 adapter 与正式调用链。

特别检查 `app/src/test/java/takagi/ru/monica/ui/SteamTopBarUiRegressionGuardTest.kt`：其首个测试仍要求源码中 Folder/Search/More 顺序，而且用 `private fun SteamRootTopBar(` 截取，当前实际函数已是 `internal fun`。实施时应替换为模式能力/实际渲染断言；保留 legacy 模式对照，不简单删除测试或把预期改成“源码不含 Folder”来规避。

### 4.2 实施后的建议验证命令

以下为**后续实施时运行，本轮未执行**。新增测试须落地后再加入精确选择器；构建成功不等于视觉验收成功。

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest \
  --tests takagi.ru.monica.keepass.ActiveVaultAuthenticatorIntegrationTest \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx06b.*' \
  --tests 'takagi.ru.monica.keepass.kdx08a.*' \
  --tests takagi.ru.monica.ui.SteamTopBarUiRegressionGuardTest \
  --tests 'takagi.ru.monica.ui.components.ExpressiveTopBar*'
./gradlew assembleDebug
```

设备验证按项目 AGENTS：先核实 Android CLI/同套 Linux ADB 与设备已连接，再安装对应 APK、抓取布局/截图和 AndroidRuntime；黑屏或未知应用解锁密码按可观测性/解锁前置条件处理，不清数据绕过。仅用虚构 KDBX，不在报告记录 OTP seed、真实密码或内容。无设备或未完成原图对照时明确写“未验证”；若后续涉及 R8/Release 配置另按完整 Release 流程，不以 Debug 代替。

### 4.3 本轮交付状态

- 完成：指定提交与原方案对照、四项反馈的文件/符号定位、计数差异证据、原工具栏/editor 抽取边界、文件清单、实施顺序及验收矩阵。
- 仅新增本文；未实施 Kotlin/资源/测试修改，未更改旧 tracker，未提交。
- 未执行构建、单测或设备 UI/截图复现；本文不声称四项问题已经修复，原 tracker 的既有“完成”也不构成本轮验收证据。
