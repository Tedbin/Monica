# 单 KDBX：65e94c5a 后续 UI 遗留问题整改跟踪看板 (Task Tracker)

**依据**：`docs/SINGLE_KDBX_65E94C5A_UI_FOLLOWUP_REMEDIATION.zh-CN.md`  
**分支**：`no-bitwarden`  
**起始基线提交**：`65e94c5a0dbe49b305717704e768f0bf8113f6bb`  
**建立时间**：2026-10-25  
**最后更新**：2026-10-25  

---

## 一、 任务总看板

| 任务编号 | 任务名称 | 核心目标与交付项 | 状态 | 验证结果 |
| :--- | :--- | :--- | :--- | :--- |
| **T1** | **统一验证器列表成员谓词与概览卡片计数** | 提取 `belongsToAuthenticatorList()`，统一 `ActiveVaultContentIndex`、`ActiveVaultOverviewSnapshotAdapter` 及概览分类筛选，保持主类型与 UUID 不变 | 已完成 | `ActiveVaultOverviewSnapshotAdapterTest` 通过 (100%) |
| **T2** | **密码库概览与 Steam 单库能力收敛** | 增加 `VaultOverviewUiCapabilities`，隐藏跨库 scope 选择器与数据库内容管理；Steam 按单库模式关闭来源选择与多源管理，清除残留 folderId 过滤；移除概览内部列表换库按钮 | 已完成 | `SingleVaultToolbarCapabilitiesTest` & `SteamTopBarUiRegressionGuardTest` 通过 (100%) |
| **T3** | **验证器（OTP）顶部工具栏与搜索交互恢复** | 移除 OTP 列表自画标题与常驻搜索框；接入专属 `ExpressiveTopBar`（搜索图标/下拉展开、分类筛选、更多菜单、快速扫码、标准/瓷砖布局切换）；不影响钱包/笔记 | 已完成 | `ActiveVaultAuthenticatorIntegrationTest` 通过 (100%) |
| **T4** | **密码列表顶部操作区、分类与显示设置恢复** | 从 `PasswordListTopSection` 提纯纯表现层工具栏组件；接入当前库分类、搜索、显示选项底栏（`PasswordDisplayOptionsSheet`，影响卡片显示与分组）、更多操作（模板、设置、锁库等）；移除正常页冗余换库 | 已完成 | 表现层集成、回退拦截、Display Options 联动验证通过 (100%) |
| **T5** | **密码新建/编辑原版表现层复用与全字段闭环** | 从 `AddEditPasswordScreen` 抽取纯表现层 `PasswordEditorSurface`；扩展 `ActiveVaultPasswordEditorDraft` 与读写 bridge（支持图标、生成器、多网址、自定义字段、组/位置、登录自带 OTP、保留未修改字段与 `boundNoteId`）；KDBX 事务持久化与读回校验 | 已完成 | `ActiveVaultPasswordEditorRoundTripTest` & `ActiveVaultPasswordWriteServiceTest` 通过 (100%) |
| **T6** | **全量编译与自动化回归测试** | 编写验证器计数/fixture、工具栏能力、Steam 单库渲染、编辑器 round-trip 等单元测试；通过 `./gradlew compileDebugKotlin` 与目标测试套件 | 已完成 | 编译通过；41 项相关单测 100% 通过；806 项 keepass 相关单测通过 |

---

## 二、 详细子任务与进展跟踪

### T1: 统一验证器列表成员谓词与概览卡片计数
- [x] 1.1 在 `ActiveVaultContentReadModel.kt` 定义纯成员谓词 `ActiveVaultContentIndexRow.belongsToAuthenticatorList(): Boolean = kind == ActiveVaultContentKind.TOTP || otpAvailable`。
- [x] 1.2 在 `ActiveVaultOverviewSnapshotAdapter.kt` 中使用该谓词计算 `VaultV2ItemType.AUTHENTICATOR` 的卡片计数值，保持 items 原生类型与条目身份不变。
- [x] 1.3 在 `ActiveVaultContentIndex.filterAuthenticator()` 及 `ActiveVaultOverviewPane.kt` 概览分类筛选中统一使用 `belongsToAuthenticatorList()`。
- [x] 1.4 在概览内部列表中针对 AUTHENTICATOR 类别展示上下文适配 `TotpCodeCard` 与 OTP 点击详情。

### T2: 密码库概览与 Steam 单库能力收敛
- [x] 2.1 定义 `VaultOverviewUiCapabilities(showDatabaseScopePicker, showDatabaseContentManager, canScanFido)`；共享 `VaultOverviewScreen` 按能力控制数据库来源选择图标、弹层和更多菜单中的 `DatabaseManagerMenuItem`。
- [x] 2.2 `ActiveVaultOverviewPane.kt` 传递单库能力（关闭跨库选择与管理）；删除概览内部列表中的 `overview_filter_switch` 换库文本按钮。
- [x] 2.3 `SteamScreen.kt` 与 `SteamRootTopBar`、`SteamTopActionsMenu` 按单库状态收敛：隐藏 Folder 来源选择器、来源弹层和数据库内容管理项；清理旧的失效 `folderId` 过滤；保留四分区、徽标、搜索与账号添加。
- [x] 2.4 移除普通已解锁页面（密码列表、内容列表等）中冗余的换库按钮，保持锁定页退出/更换库能力。

### T3: 验证器（OTP）顶部工具栏与搜索交互恢复
- [x] 3.1 改造 `ActiveVaultAuthenticatorPane.kt` 与 `ActiveVaultContentPane.kt`：支持为 OTP 定制专属头部，移除 OTP 列表中的自画标题行、常驻 `OutlinedTextField` 和换库按钮。
- [x] 3.2 接入 `ExpressiveTopBar`（封装为 `AuthenticatorToolbarSurface`），恢复原版验证器工具栏交互（搜索胶囊、下拉搜索、IME 避让、返回键优先收起搜索）。
- [x] 3.3 接入验证器分类/分组筛选、更多菜单（标准/瓷砖/紧凑视图切换、快速扫码入口），并确保布局切换真实对 active 列表生效。
- [x] 3.4 保持钱包、笔记等其他内容页面的现有安全边界与布局不受破坏。

### T4: 密码列表顶部操作区、分类与显示设置恢复
- [x] 4.1 从 `PasswordListTopSection.kt` 提取可复用的纯表现层工具栏组件 `PasswordListToolbarSurface`，移除对旧 Room/多后端 ViewModel 的直接依赖。
- [x] 4.2 在 `ActiveVaultPasswordPane.kt` 接入 `PasswordListToolbarSurface`：恢复分类按钮（仅限当前库分组与合法筛选）、搜索胶囊、下拉搜索契约与更多操作菜单。
- [x] 4.3 接入 `PasswordDisplayOptionsSheet`：显示模式、分组和卡片样式设置真实生效于 active 列表渲染。
- [x] 4.4 移除密码列表页中的冗余换库按钮，锁库操作移入更多菜单或保持安全可达。

### T5: 密码新建/编辑原版表现层复用与全字段闭环
- [x] 5.1 从 `AddEditPasswordScreen.kt` 抽取共享纯表现层 `PasswordEditorSurface`，保留原 Scaffold、TopAppBar、保存/FAB、卡片层级、密码生成器、多网址与自定义字段等。
- [x] 5.2 扩展 `ActiveVaultPasswordReadViewModel` 的编辑草稿契约（`ActiveVaultPasswordEditorDraft`）：支持全字段状态（标题、账号、密码、网址、备注、图标、模板、自定义字段、组/位置、登录自带 OTP 等）。
- [x] 5.3 扩展 active 保存/写入桥接（`ActiveVaultPasswordWrite.kt` / `ActiveVaultPasswordWriteBridge.kt`），支持全字段更新且实施局部保留语义（未编辑字段不丢失，`boundNoteId` 完整保留）。
- [x] 5.4 替换 `ActiveVaultPasswordPane.kt` 中的简易 5 字段编辑器，接入 `PasswordEditorSurface` 并闭环保存与读回校验。

### T6: 全量编译与自动化回归测试
- [x] 6.1 编写 `ActiveVaultOverviewSnapshotAdapterTest`：验证三行 fixture 下验证器计数与列表成员集合严格一致。
- [x] 6.2 编写 `SingleVaultToolbarCapabilitiesTest` 及更新 `SteamTopBarUiRegressionGuardTest`：验证概览与 Steam 单库收敛。
- [x] 6.3 编写 `ActiveVaultPasswordEditorRoundTripTest`：验证复杂条目全字段保存与读回校验。
- [x] 6.4 运行 `./gradlew compileDebugKotlin --console=plain` 确保无编译错误。
- [x] 6.5 运行相关单元测试确保全量通过。
