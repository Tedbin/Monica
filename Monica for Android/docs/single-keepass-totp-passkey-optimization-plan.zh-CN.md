# 单 KeePass 数据库与 TOTP/通行密钥问题修改方案

本文档只描述代码层面的实施方案，不包含本次代码修改。方案以 `no-bitwarden` 分支现有
KeePass-Only 约束为前提，保留 Room 实体、外部后端列和历史迁移，不删除任何表或字段。

## 复核结论

现有方案的方向正确，但初稿仍有四处与当前代码不完全对应：

- `MultiStorageTargetPickerBottomSheet` 目前只对 MDBX/Bitwarden 做开关过滤，KeePass 数据库仍
  全量展示；`AddEdit*` 屏幕还通过 `RememberedStorageTarget` 和 `normalizedBusinessStorageTargets`
  维护多目标，因此必须在策略层统一收敛，不能只改底部弹窗。
- TOTP 的即时绑定和旧数据整理共用 `otp_consolidation_title`，批量整理页在
  `KeePassOtpConsolidationDialog` 中也使用同一标题。必须新增即时绑定专用资源，不能直接重命名
  旧资源，否则设置页的“迁移旧绑定验证器”仍会被误导。
- `MonicaInputMethodService` 明确把 `SecureItem` 列表和 `ImePasswordRow` 的虚拟 TOTP 拼接后再
  过滤；安全分析则只收到 `PasswordEntry`，而 `KeePassEntryData.hasPasskeyFields` 在投影到
  `PasswordEntry` 时没有保留。虽然 `PasswordEntry.isPurePasskeyEntry()` 已存在，但安全分析
  没有调用它。因此去重和纯 Passkey 过滤必须分别修在这两个边界，不能只在 Compose UI 过滤。
- 密码库页面的“按类型”实际走 `ui/vaultv2/VaultV2Pane.kt`，不是只走旧的
  `TotpListContent`。其中 `mergeVaultV2ImmediatePasswordItems()` 和 `secondaryLists.totp`
  都有“绑定密码可见时丢弃 AUTHENTICATOR”的去重逻辑；该逻辑在类型页会把唯一的验证器行也
  丢掉，必须按页面上下文改为“保留一行而不是无条件丢弃”。

以下方案已按上述现状补充具体入口、数据边界和验收矩阵。

## 目标与边界

1. 普通业务运行时只使用一个可写 KeePass KDBX；隐藏多数据库选择器和普通页面入口。
2. TOTP 绑定密码的交互与通行密钥绑定一致：显示候选密码、明确推荐项，并使用“绑定验证器”语义。
3. 密码库按类型筛选时，绑定在密码条目上的 TOTP 仍可按该密码的数据库/分组显示。
4. Monica 键盘的 TOTP 列表对绑定 TOTP 只显示一次。
5. 安全分析不把纯通行密钥投影当作普通密码参与弱密码、重复密码、泄露密码和 2FA 分析。
6. TOTP 和 Passkey 创建流程自动落到唯一 KeePass 目标；其他保存路径不再因为多数据库选择而失败。

不改变 `FeatureFlags.ENABLE_BITWARDEN/ENABLE_MDBX/ENABLE_KEEPASS_REMOTE_SYNC` 等现有开关，
也不恢复任何 Bitwarden、MDBX 或远端同步能力。

## 1. 单数据库运行策略

### 1.1 增加统一解析层

应扩展现有 `data/BusinessStorageTargetResolver.kt`（必要时抽出
`KeePassSingleDatabasePolicy` 作为其策略参数），不要再并行创建第二个解析器，
负责：

- 从 `LocalKeePassDatabaseDao` 读取数据库登记，解析“主数据库 ID”；优先使用
  `SettingsManager` 已记忆且仍登记的 `keepassDatabaseId`，其次使用 `isDefault == true`，再
  使用唯一数据库；多个数据库且没有合法记忆值时保留现有
  `BusinessStorageTargetResolution.NeedsDatabaseSelection`，但只允许一次性迁移/设置流程消费，
  普通业务页面不得展示候选库或静默选第一项导致秘密写错库。
- 扩展现有 resolver 的 `explicitTarget`/`activeFilterTarget` 语义：单库模式只校验并接受主库
  的 `StorageTarget.KeePass`，但保留其中的 `groupPath`；非主库目标返回 `Unavailable`/迁移提示，
  不能把分组路径清空后换到主库根目录。
- 暴露 `StateFlow<SingleKeePassTarget>`（`Ready`、`Missing`、`Unavailable`），所有新建、
  更新、绑定和导入写入在 ViewModel/Repository 边界调用同一解析器。
- 写入前再次校验数据库可写、会话已解锁和登记仍存在；目标失效时进入解锁/修复流程，不能
  回退成 Room-only 成功。
- 保留多个 `local_keepass_databases` 行及其历史数据；“单数据库”是业务目标和 UI 模式，不是
  物理删除其他 KDBX。指向非主库的旧条目进入迁移预览/只读兼容通道，不自动复制秘密或改写
  `keepassDatabaseId`。

建议复用 `KeePassDatabaseAccessPolicy`、`writeOperationAvailability()` 和
`BusinessStoragePolicy`，避免在各个屏幕复制“取第一项数据库”的逻辑。

### 1.2 隐藏普通多数据库 UI

以下组件改为消费解析器的单一目标，不再让用户选择数据库：

- `ui/components/MultiStorageTargetPickerBottomSheet.kt`、`MultiStorageTargetSelectorCard.kt`：
  在业务模式下退化为“主库分组选择卡片”：传入的 `keepassDatabases` 只能包含主库，主库名称
  固定展示，仍通过 `getKeePassGroups()` 允许选择 Group/Path；移除添加其他目标、数据库切换、
  多选和跨库复制。`forceMultiSelectionMode`、多选切换和复制目标模式不注册。不能把分组选择
  一并屏蔽，否则条目会落到错误的根分组或形成空目标。不能仅依赖当前的
  `ENABLE_MDBX/ENABLE_BITWARDEN` 过滤。
- `ui/components/FilterMenuDatabaseSection.kt`、`DatabaseFilterChipContent.kt` 以及密码、
  TOTP、卡包、Passkey、笔记等列表的数据库筛选：删除普通列表中的数据库 Chips，保留“全部”
  和分类/收藏/未分类筛选；已保存的旧数据库筛选在恢复时规范化为“全部”。
- `DatabaseManagerNavigation.kt`、`DatabaseManagerScreen.kt`、`LocalKeePassScreen.kt`：
  普通导航不注册多数据库浏览页，也不显示数据库列表切换；只保留单 KDBX 的导入、解锁、
  凭据修复和迁移预览入口。历史数据库管理若必须保留，必须标记为维护入口并禁止作为业务
  保存目标，不能从普通密码库页面进入。
- `ui/SimpleMainScreen.kt`、`ui/password/PasswordListContent.kt`、`ui/password/PasswordDatabaseFiltersSection.kt`、
  `ui/vaultv2/VaultV2Pane.kt`、`ui/totp/TotpListContent.kt`、`ui/screens/PasskeyListScreen.kt`、
  `CardWalletScreen.kt`、`TimelineScreen.kt`：隐藏数据库 Chips/筛选菜单，仅保留“全部”和
  内容类型/分类筛选；`MonicaInputMethodService.buildDatabaseOptions()` 也只返回“全部”或主库，
  不得让键盘成为绕过单库策略的第二个选择器。
- `AddEditPasswordScreen.kt`、`AddEditTotpScreen.kt`、安全条目各 Add/Edit 屏幕及导入目的地：
  将目标参数统一改为 `BusinessStorageTargetResolver` 返回的单一
  `StorageTarget.KeePass(id, group)`；数据库 ID 固定，Group/Path 仍由上述分组卡片选择。

兼容性要求：`StorageTarget` 的所有 sealed 分支仍保留；旧记录的数据库 ID 不改写，读取时若不
是主数据库只进入迁移/修复提示，不静默复制秘密。

### 1.3 保存路径收敛

- TOTP：`AddEditTotpScreen` 去掉“选择保存位置”作为必经步骤，创建时使用 resolver 的根分组
  （或当前上下文分组），编辑时沿用条目所属分组；`TotpViewModel` 的保存、绑定和迁移入口
  统一调用同一目标解析器。页面进入且数据库列表/解析器状态 ready 后立即预填
  `selectedStorageTargets = [StorageTarget.KeePass(primaryDbId, rememberedGroupPath)]`；只有
  分组仍可由用户调整，点击保存不再触发“请选择 KeePass 数据库”的空集合 Toast。
- Passkey：`PasskeyCreateActivity`、`KeePassPasskeyCreateExecutor` 及绑定流程使用同一目标，
  进入创建页面即预填主库根分组（或调用上下文分组），创建与绑定仍在单 KDBX session 内完成；
  移除跨库选择导致的空目标分支，不能在无 KeePass 目标时隐式回退 `MODE_BW_COMPAT`。
- 其他安全条目、自动填充保存、Credential Exchange、Steam/卡包写入均通过 resolver，发现
  多目标参数时只保留主目标并记录诊断日志。
- 逐一复核 `NoteEditorViewModel`、`AddEditBankCardScreen`、`AddEditDocumentScreen`、
  `AddEditBillingAddressScreen`、`AddEditSshKeyScreen`、`AddEditWifiScreen`、GPG/API Token
  保存，以及 `PasswordListCategoryChipMenuBottomActions` 的批量移动/复制；这些路径不能继续
  依赖空的 `selectedStorageTargets` 或隐式 MonicaLocal 回退。
- 对“无数据库/不可写”提供选择创建、解锁或修复流程；禁止回退到 Monica Room 本地写入。
- 其他 Add/Edit 页面在 `remember`/`LaunchedEffect` 收到 resolver 的 `Ready` 后同样预填主库目标；
  resolver 尚未 ready 时按钮显示加载/禁用，而不是把空 `selectedStorageTargets` 送入
  `validateBusinessStorageTargets()` 后再用 Toast 拦截。

## 2. TOTP 绑定交互

### 2.1 推荐密码

`PasswordEntryPickerBottomSheet` 已支持 `matchingContext: PasskeyMatchingContext?`，应将
TOTP 的 issuer/account/domain 映射为同一候选评分上下文，并复用通行密钥绑定使用的
`PasskeyBindingMatcher`/候选评分（必要时抽出为通用 credential binding matcher），增加推荐排序/分组：

1. 同一 KeePass 数据库且同一分组优先；
2. TOTP issuer、accountName 与密码标题、用户名、网站域名的规范化匹配；
3. 当前已绑定密码固定置顶；其余按标题排序。

`AddEditTotpScreen` 调用 Picker 时传入该 context，候选行显示“推荐”标记和匹配原因，并在存在唯一高置信度候选时预选该密码；不自动覆盖用户
已有绑定。选择后沿用现有网站、应用包名回填逻辑，并由
`TotpViewModel.preparePasswordOtpBinding()` 做最终数据库归属校验。没有可信候选时保持未选择，
避免把同域名多个账号错误绑定。

### 2.2 对话框语义和默认选择

- `KeePassOtpConsolidationDialog.kt` 中用于即时绑定的 `KeePassOtpBindingDialog` 使用新增的
  `otp_binding_title/otp_binding_subtitle`（“绑定验证器到密码/登录”）；保留
  `otp_consolidation_title` 给设置页和批量旧数据整理，不能直接改动该资源。
- 只有设置页/数据库维护页的批量旧数据整理继续使用 `TotpMigrationReviewDialog` 和
  `otp_consolidation_*` 的迁移文案。
- `ConsolidationCandidate` 增加推荐选项（目标已有 OTP 时优先保留目标，目标为空时默认使用来源；
  无额外字段时默认移除冗余来源），UI 初始 Radio/Checkbox 即反映推荐值，但冲突仍要求显式确认。
- 所有取消、跨数据库（历史数据）和不可读 OTP 情况保持安全失败，不删除源条目。

## 3. 密码库类型筛选中的绑定 TOTP

该问题有两个独立层次，不能只修 `TotpViewModel`：

1. `TotpViewModel.mergeStoredAndVirtualTotps()` 同时产生存储 TOTP 和密码 `authenticatorKey`
   的虚拟 TOTP；筛选又直接依赖 `SecureItem.resolveOwnership()`，会漏掉仅存在于密码投影的条目。
2. `ui/vaultv2/VaultV2Pane.kt` 的 `mergeVaultV2ImmediatePasswordItems()` 与
   `secondaryLists.totp`（约 2525 行）为了避免普通总览重复，当前对
   `boundPasswordId in visiblePasswordIds` 的验证器直接 `return@mapNotNull null`。在
   `overviewItemType == VaultV2ItemType.AUTHENTICATOR` 的按类型页面中，密码行本来会被类型
   过滤掉，这个去重条件就变成了“把唯一验证器删除”。这才是需求 3 的直接根因。

建议：

- 引入统一 `TotpDisplayProjection`（或扩展 `KeePassTotpDisplaySource`），为每个展示项计算
  `effectivePasswordId`、`effectiveDatabaseId`、`effectiveGroupPath/Uuid`、`bound`。
- 对绑定项优先使用绑定密码的 KeePass 归属；对独立 TOTP 使用自身归属。数据库、分组、收藏、
  未分类过滤全部基于该投影，不再直接读取原始 `SecureItem` 列。
- 绑定密码只有 `authenticatorKey` 且没有独立 SecureItem 时也必须生成虚拟项；若 SecureItem
  与原生 KeePass OTP 已合并，则使用 `KeePassTotpDisplaySource.ownsNativeProjection()` 去重。
- 修改 `VaultV2Pane.kt` 的两处去重逻辑为上下文感知：普通总览仍可将密码自带 OTP 与独立
  投影合并为一行；当 `overviewItemType == AUTHENTICATOR` 或当前内容类型为验证器时，必须
  保留绑定 TOTP 的 `VaultV2Item`，并确保同一 `boundPasswordId` 最多一行。不要简单地全局删除
  `boundPasswordId in visiblePasswordIds` 判断，否则会重新造成总览重复。
- 检查 `VaultOverviewProjection.kt`/`VaultOverviewAggregation.kt` 的 `typeCounts` 输入是否
  使用了上述已被过滤的 `allItems`；概览“验证器”卡片的计数必须包含独立 TOTP、绑定密码的
  虚拟 TOTP 以及密码自带 `authenticatorKey`，但每个逻辑绑定只计一次。类型卡片打开后的列表
  与计数必须共享同一个 `TotpDisplayProjection` 去重结果。
- `TotpListContent` 的 `UnifiedCategoryFilterSelection` 到 ViewModel 的映射也必须改用该投影的
  effective owner；不能只修 `TotpViewModel` 的 `categoryFiltered`，否则筛选 Chip 显示正确但
  导航恢复后仍会漏项。
- 修复 `setCategoryFilter()`、保存/恢复筛选状态：旧的数据库筛选若目标不存在转为 `All`，
  单数据库模式下默认选中主数据库或“全部”。

验收必须直接覆盖 `VaultV2Pane`：总览模式验证密码自带 TOTP 不重复，AUTHENTICATOR 类型模式
验证绑定 TOTP 可见；`VaultOverviewProjection` 的验证器计数与实际列表长度一致。

## 4. Monica 键盘 TOTP 去重

在 `MonicaInputMethodService.buildAuthenticatorEntries()` 建立显式身份索引：

- 解析 SecureItem 的 `TotpData.boundPasswordId`；若绑定密码存在，则该 SecureItem 作为来源
  投影，不再与密码虚拟项同时加入，或直接以密码虚拟项替代（推荐后者，保证来源标签/归属一致）。
- 去重键优先使用 `boundPasswordId`，其次使用规范化 `(issuer, accountName, secret, otpType)`；
  不再仅用标题/发行者/账号字符串，避免同名独立验证器被错误合并。
- 虚拟密码项与存储项使用相同的 `effectiveDatabaseId`，再应用数据库范围筛选；刷新缓存时保持
  稳定 ID，避免 Compose 闪烁和重复动画。
- 扩展 `MonicaImeAuthenticatorEntry`/内部候选模型携带 `boundPasswordId` 和规范化 secret
  指纹；当前 `toImeAuthenticatorEntryOrNull()` 没有该字段，无法可靠区分“同名不同密钥”。
  先按绑定 ID 折叠，再按 `(scope, secret, otpType, issuer, account)` 折叠，最后才使用标题作为
  展示排序键。

补充 `MonicaInputMethodService` 单测：绑定 TOTP、独立 TOTP、同名不同密钥、无可读密钥、切换
数据库范围各断言一次且仅一次。

## 5. 安全分析排除纯 Passkey

`SecurityAnalysisViewModel` 当前从 `PasswordRepository.getAllPasswordEntries()` 建立缓存，纯
Passkey KeePass 投影可能表现为无密码的 `PasswordEntry`，从而进入密码强度/重复/2FA 分析。

优先复用现有 `PasswordEntry.isPurePasskeyEntry(resolvePlainPassword)`（该方法已识别
`[Passkey]` 标题和解密后空密码），并在 Repository/原生同步边界补充完整投影判定：

- `KeePassEntryData.hasPasskeyFields` 已在原生扫描阶段可用，但当前没有进入 `PasswordEntry`；
  对标题不含 `[Passkey]` 的历史残留行，在投影同步时构建按 `(databaseId, keepassEntryUuid)`
  的瞬态 `PurePasskeyProjectionIndex`，或通过 `PasskeyDao` 的 KeePass 身份补齐判定。不要用新的
  Room 列替代既有 schema，也不要仅以“密码为空”判断（空密码登录仍是合法密码条目）。
- 对历史 Room 残留行，索引需同时匹配 `PasskeyDao` 的 KeePass 条目身份/credential 记录；匹配
  到“纯 Passkey 且无真实登录字段”才排除，不能把含真实密码的 Passkey 登录排除。
- `SecurityAnalysisViewModel.refreshRealtimeAnalysis()` 在 `applyIncrementalChanges` 前调用
  `entry.isPurePasskeyEntry(::decryptPassword)`，再叠加瞬态索引过滤；绑定了 Passkey 但含真实密码的登录条目保留，并由现有
  `passwordIdsWithPasskeys` 排除“未启用 Passkey”告警。
- 过滤同时作用于缓存、索引、范围计数、泄露查询和安全评分，避免只在 UI 隐藏导致计数不一致。
- 增加回归用例：纯 Passkey、含密码的 Passkey 登录、仅 `passkeyBindings` 的普通登录、空密码
  普通登录分别验证分析结果。

## 6. 验证与验收

### JVM/Compose 测试

- 单数据库 resolver：唯一库、多个库、无库、不可写库、旧筛选状态恢复。
- 所有 Add/Edit 保存路径断言目标为同一 KeePass ID，失败不产生 Room-only 成功。
- TOTP 推荐排序、绑定对话框默认选项和迁移文案分离。
- TOTP 类型筛选覆盖绑定密码投影、独立 TOTP、组筛选和收藏/未分类。
- `VaultV2Pane` 总览与 AUTHENTICATOR 类型页覆盖绑定 TOTP；`VaultOverviewProjection` 的
  `typeCounts[AUTHENTICATOR]` 与去重后的验证器列表计数一致。
- Monica 键盘绑定/独立 TOTP 去重。
- 安全分析纯 Passkey 排除及含真实密码条目保留。
- 多数据库保存回归矩阵：每种 `AddEdit` 安全条目、自动填充保存、Passkey 创建/绑定、TOTP
  创建/绑定、批量导入和批量移动，在“多个历史库、主库记忆有效/失效、无主库”三种状态下
  断言目标解析、失败提示和无 Room-only 回退。

### Android 验收

1. 设备存在两个历史 KDBX 时，普通新建密码/TOTP/Passkey 不出现数据库选择器，均写入主库；
   管理/迁移页仍能读取历史登记。
2. 创建 TOTP 时显示推荐密码，绑定后密码库按类型和分组可见且只显示一项；键盘只显示一项。
3. 创建并绑定 Passkey 后安全分析不增加普通密码问题；含真实密码的登录仍参与分析。
4. 锁定、主库不可写、主库被删除等异常进入修复/解锁流程，不回退到本地 Room。
5. 按 AGENTS.md 执行 `./gradlew compileDebugKotlin`、相关单测和必要的 Debug/Release 设备验证；
   不修改 Room 版本或实体 schema，不加载 MDBX/Bitwarden/LAN 同步组件。

