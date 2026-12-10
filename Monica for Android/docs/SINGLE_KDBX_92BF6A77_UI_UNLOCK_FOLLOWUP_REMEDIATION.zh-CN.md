# 单 KDBX：92bf6a77 后六项 UI / 指纹解锁问题的代码级整改方案

日期：2026-10-25。基线：`no-bitwarden`，`92bf6a77ebd0c11f36c89897888cfa7fea7e62d0`。

## 1. 交付范围与证据边界

本文接续 [65e94c5a 后 UI 整改方案](SINGLE_KDBX_65E94C5A_UI_FOLLOWUP_REMEDIATION.zh-CN.md)，处理本轮反馈的六项遗留问题。**这是待实施的代码修改文档，不是修复完成或设备验收通过报告。**

- 开始核对时 HEAD 与用户指定 SHA 一致，工作区干净；本轮只新增本文，不改 Kotlin、资源、数据库、R8、历史方案或 tracker 勾选，不自动提交。
- 证据来自该提交的一手源码。下文源码路径除另行说明外，均相对 `app/src/main/java/takagi/ru/monica/`；行号固定于该基线，实施时按符号重新定位。
- 已执行问题 5 的生产 coordinator 状态机红灯探针，证明失败后的再次开库被状态守卫拒绝；不等同于设备指纹、Keystore 或真实 KDBX 解码复现。其余为静态接线审计，尚未做 Compose 操作、截图或设备耗时测量。
- 未执行 Gradle 构建、项目单测、Android CLI/ADB 安装、Debug/Release 设备验收。不得把上一轮 tracker 的通过记录当作本轮正式入口已通过。
- 遵循 [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)、[ADR 0004](adr/0004-keepass-only-business-storage.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md) 与 [ADR 0006](adr/0006-biometric-kdbx-credential-binding.md)。旧直接解锁规格中的“首版无指纹快捷开库”已被 ADR 0006 修正，本轮不撤回按库显式登记的能力。

## 2. 六项反馈与证据结论

| 编号 | 用户反馈 | 本基线的代码证据 | 整改目标 / 结论边界 |
| --- | --- | --- | --- |
| F1 | 密码库右上更多为方形，其他页圆角 | active 密码列表 `ActiveVaultPasswordPane.kt:328–331` 使用裸 `DropdownMenu`；OTP `ActiveVaultAuthenticatorPane.kt:233` 和概览 `VaultOverviewScreen.kt:180` 已用共享圆角菜单 | 密码列表改用共享菜单。**实际 VaultV2 概览在源码上已经圆角**，若反馈指该页，须以实际路由、APK SHA 与截图进一步核对，不能错误归因并全局改主题 |
| F2 | 密码页不遵循页面调整，堆叠切换无效 | 设置回调已接入 `PasswordTabPane.kt:153–155`；但 active 列表未消费多数设置，`stackCardModeEnum` 仅供选项底栏显示，实际只按路径分组、逐条绘卡 | 补齐“设置 → 当前会话展示策略 → 实际 renderer”闭环，不再把偏好成功写入等同于界面生效 |
| F3 | 密码、验证器有两个新建，密码上方新建无响应 | 内层列表各自有 FAB；外层 `MainScreenFabOverlay` 仍显示。外层 OTP 添加还调用 legacy handler | 建立唯一新建 owner，并让所有动作进入同一 active 写入状态；双按钮静态可证，上方无响应的具体点击原因尚未设备确认 |
| F4 | 验证器可选回收站文件夹 | 原生 mapper 遍历全部组；条目/索引没有回收站标记；OTP 从行路径无条件生成分类 | 按原生回收站 UUID 及子树统一排除普通内容，保留维护/恢复的显式读取；不能只按文件夹名字隐藏 |
| F5 | 空密码失败后指纹也失败，必须退出 | `ActiveVaultStartCoordinator.open` 仅接受 `Ready`，失败进入 `OpenFailed`，后续指纹成功提交再次被拒绝 | 修可重试状态机和请求门控；普通密码直接二次提交也需恢复，不能只在指纹按钮前清错误 |
| F6 | 启动不自动弹指纹；指纹后仍停留解锁页 | 无自动 prompt 接线；成功发布、home sync、consume 和导航分多阶段交错 | 加合法入口的一次性自动提示；home 真正就绪后单点导航。实际耗时与各阶段占比仍需设备测量 |

## 3. F1：统一更多菜单，但先区分“密码库”路由

### 3.1 已确认的差异

- `ui/password/PasswordTopActionsMenu.kt:37–79` 的 `PasswordTopActionsDropdownMenu` 已提供 `RoundedCornerShape(20.dp)`、宽度、偏移、容器色、阴影、裁剪和描边。
- `keepass/ActiveVaultPasswordPane.kt:327–378` 的 `moreMenuContent` 没有复用它；分类菜单 `:292` 也仍是裸菜单。
- `keepass/ActiveVaultAuthenticatorPane.kt:210、233` 分别复用分类胶囊菜单与更多圆角菜单；`ui/vaultv2/VaultOverviewScreen.kt:180` 同样复用了更多圆角菜单。`ActiveVaultOverviewPane.kt:138` 确实把正式概览接到该组件。

### 3.2 修改落点

1. 密码列表 `moreMenuContent` 替换为 `PasswordTopActionsDropdownMenu`，保留显示设置、模板、适用设置入口与锁库动作；分类弹层改用现有 `UnifiedCategoryFilterChipMenuDropdown`，不复制新的 shape/shadow 实现。
2. `PasswordListToolbarSurface` 继续只提供按钮与 slot，不将弹层套进第二个 `Surface`、嵌套 `DropdownMenu` 或额外 Popup。保持弹层在正确的更多按钮锚点；分类与更多分别使用适当锚点，避免统一圆角后弹到错误位置。
3. 不全局修改 `MaterialTheme.shapes` 来补某一页，不改变 Steam/OTP/概览已正确的菜单外观，也不带回跨库管理或附近同步入口。
4. 若现场仍声称 **VaultV2 概览** 为方形，先记录 `currentTab`、root testTag、菜单 testTag、安装包构建 SHA、主题和截图。已有共享组件并不能证明安装 APK 正确，不为满足描述强改无证据路径。

验收：正式密码、OTP、概览菜单在同一主题与字号下圆角/描边一致；窄宽屏和大字号时锚点正确、点击有效、返回可关闭。使用截图或实际渲染测试，不用 `source.contains("RoundedCornerShape")` 代替视觉验收。

## 4. F2：恢复页面调整与真实堆叠，不只恢复底栏

### 4.1 现有断点

- 设置页 `ui/screens/PageAdjustmentCustomizationScreen.kt:363–371、411–424` 会联动聚合内容、新建按钮模式与类型顺序；`data/AppSettings.kt:557–599` 定义堆叠、分组、图标、字段、OTP、快捷筛选、文件夹、顶部模块等偏好。
- `ui/PasswordTabPane.kt:118–160` 已把 `appSettings` 和三类显示回调传给 active pane。因此不能把根因笼统写成“设置没有传入”。但 active 分支在 `:161` 提前返回，原参数 `visibleContentTypes/selectedContentTypes` 与 legacy 列表的完整展示链并未自动复用。
- `ActiveVaultPasswordPane.kt:262–275` 把堆叠枚举传给选项 sheet；`:446–450` 将任何非 `none` 的分组方式都当成 `groupPath` 分组；`:480–523` 仍逐条绘制 `PasswordEntryCard`。没有使用堆叠模式决定实际展开或堆叠形态。
- 分组 chips `:381–413` 只要有组就显示，没有遵从分类快捷筛选/模块顺序等开关。卡片 `:489–498、512–521` 仅传少数设置，忽略 `passwordPageIconEnabled`、自定义显示字段、OTP 显隐/隐藏其他内容等既有契约。
- `ActiveVaultHomeRead.kt:74–75` 的 `passwordRows()` 固定取 PASSWORD，`ActiveVaultPasswordReadViewModel.kt:457–468` 只消费该集合。把设置页的“聚合”打开，不会自动把其他当前库类型接进密码页。
- 旧列表 `ui/password/PasswordListRows.kt:265–280、375–383` 才实际消费堆叠与卡片完整参数；`PasswordGrouping.kt:56–84` 区分 folder/note/website/app/title/smart，`:268–271` 的真实堆叠枚举只有 **AUTO / ALWAYS_EXPANDED**，不要发明不存在的第三模式。

### 4.2 建议改造契约

```text
SettingsViewModel.settings（唯一显示偏好）
  + 当前合法 lease/index/原生身份
  -> ActivePasswordPresentationPolicy（拟新增，纯展示策略）
  -> 顶部模块 + 筛选 + 内容类型 + 分组/堆叠 + 卡片样式
  -> 共享原 renderer / active renderer adapter
       点击一律回传原生 uiKey，不传投影 Long ID 到保存链
```

拟新增类名只是方案，不代表基线已有 API。优先提纯已有表现层与策略，不把 `PasswordListContent` 连同旧 VM/DAO 整块接回 active。

| 设置族 | active 必须落实的行为 | 实施边界 |
| --- | --- | --- |
| `stackCardMode` | AUTO 下真实生成可展开堆叠；ALWAYS_EXPANDED 展开成员；同组两项时两种模式应可观察地区别 | 展开集合绑定 session/generation；不能只改底栏选中态 |
| `passwordGroupMode`、`passwordWebsiteStackMatchMode` | 按原 folder/note/website/app/title/smart 语义生成分组，而非统一路径 sticky header | 复用/提纯原规则并验证严格/宽松 URL 归并；只有真实存在的值才入配置 |
| 图标与卡片字段 | 使用 `iconCardsEnabled && passwordPageIconEnabled`、字段顺序/显隐、未匹配图标策略、卡片显示模式 | 不改设置值来迁就 renderer；不能把敏感字段默认绘成空值后声称支持 |
| 卡片 OTP | 按 `passwordCardShowAuthenticator`、隐藏其他内容、时间偏移与进度偏好呈现 | 使用当前 lease 的 OTP display adapter，不给 metadata-only `PasswordEntry` 伪造 OTP secret |
| 快捷筛选/分类/文件夹/路径/模块顺序 | 对应开关真正控制模块，顺序遵从 `passwordListTopModulesOrder`；关闭后不残留占位与点击面 | 内容范围仅当前库普通条目；筛选、分组身份不得持久保存到普通 saved state |
| 聚合内容与类型顺序 | 关闭仅密码；开启按启用类型与顺序渲染当前库内容，类型点击进入对应 active 详情 | 从同一 current index 建投影，复用 OTP 成员谓词；确定去重身份与登录自带 OTP 的呈现，不能重复计数或强改主类型 |
| 最近/经常打开、回到顶部 | 数据与滚动命令必须对应当前 active 列表 | 不继续使用旧 Room password ID、旧页面 scroll handler 或跨库历史内容 |
| 新建模式与菜单顺序 | 使用设置中的直建/展开菜单、启用动作和顺序 | 与 F3 的唯一 FAB owner 一并实现；所有动作具有真实当前库 writer 能力 |

不能用“一律隐藏当前尚未接通的开关”当作本轮完整整改。应逐项建立设置能力清单；确有未实现项时清楚列为未完成并给出可解释的禁用状态，不留下“开启但无效果”的开关。

### 4.3 分组与投影的安全限制

- `ActiveVaultPasswordProjection.kt:14–35` 生成负数展示 handle，密码、备注为空，也没有完整来源/应用字段。**不能直接把该投影喂给旧智能去重/密码项目分组后认定语义等价**：备注分组可能失效，基于空密码的比较可能误合并，folder 归属也可能丢失。
- 按旧规则真正需要的数据分两类处理：非秘密元数据在合法 lease 下投影；涉及备注/凭据相等性的分组，在授权域中计算会话内、不落盘的分组身份/展示信息。不要为复用旧函数把全体密码/备注复制进长期 metadata index，更不能写 Room/DataStore 草稿或普通日志。
- 拟新增 `ActivePasswordListItem.Single/Stack` 等纯展示模型，用 `uiKey`/原生 UUID 与原生 group UUID 定位。复用原卡片动画/布局时，把点击与复制/OTP 读取转换为 active 回调，不调用旧仓库保存。
- 跨会话、锁库、切库、源修订变化要清理列表、分组、展开集与筛选；同一个 databaseId 重新解锁不代表可以复用旧 generation。设置中不含库内容的纯显示偏好可以持久保留。

验收必须同时证明：设置页修改后实际列表变化、右上选项修改后设置页读回一致、重开页面偏好仍在且旧会话内容不在。按组模式与堆叠枚举做参数化测试，再在正式 active 路由测真实卡片数量/展开操作。

## 5. F3：唯一新建 owner 与统一 active intent

### 5.1 双入口及错误分流

- 密码内层：`ActiveVaultPasswordPane.kt:529–544` 自带 FAB。
- OTP 内层：`ActiveVaultAuthenticatorPane.kt:371–383` 自带 FAB。
- 外层：`SimpleMainScreen.kt:3271–3347` 仍构建 `MainScreenFabOverlay`；`:3297–3300` 只按 active/只读粗略限制，没有按 active 详情/编辑状态消除双入口。
- `ui/MainScreenFab.kt:143–176` 的详情/编辑判断仍使用旧 inline 状态；`:184–196` 设置独立 FAB 底部偏移。内层 16.dp 与外层不同位置共同解释了“上下两个新建”的结构来源。
- 外层密码添加 `SimpleMainScreen.kt:1342–1344` 已调用 active password VM；外层 OTP 添加 `:1378–1384` 仍走 `onNavigateToAddTotp`/legacy inline 编辑器，内层 OTP 则调用 active content VM。两个按钮不只是视觉重复，还可能进入不同编辑链。

**无响应证据限制**：源码没有证明上方密码按钮使用空回调；外层 handler 已重建（`:1659`），不能臆断为缓存旧 lambda。父级与 `PasswordTabPane.kt:114–116` 都按默认 owner/key 取同类 VM，不等于必定是两份 VM。点击遮挡、手势、实际 VM owner 或状态尚需正式路由验证，不把其中任何一项写成已确认唯一根因。

### 5.2 建议采用的唯一所有权

**保留 `MainScreenFabOverlay` 为正式主页面唯一新建 owner**，因为它已承载直建/展开菜单、设置顺序、位置与全局布局。移除正式密码/OTP 列表中的新建 FAB，或增加显式 `showCreateFab=false` 并保证所有正式调用均关闭；独立预览/单独承载页面如确需 FAB，必须显式启用，不能默认又显示。

1. 从父容器传递明确的 active 状态与动作，不让子页和 overlay 各自创建新建规则。可将 active password VM 提升为父级唯一持有并显式注入，或传 state/actions；这属于收敛所有权，不是未经证实的“双 VM 根因”修复。
2. 拟新增纯 `MainCreateActionState`：当前 tab、active session identity、只读、详情/编辑/多选/提交中状态、允许动作及其 dispatcher。**显示条件与执行条件使用同一份状态**，不能只隐藏按钮而执行点继续信任旧状态。
3. 密码/OTP 列表可写且无详情/编辑时恰有一个新建；编辑器只保留其自己的保存动作；详情、锁定、只读、会话失效时不显示创建。打开内存 draft 前再次检查当前会话与可写能力，保存端保持原有事务验证。
4. 外层 `handleTotpAddOpen` 先分流 active OTP：调用 `activeVaultOtpViewModel.startCreate()`；密码保持调用同一正式 pane 观察的 active password VM。聚合菜单的笔记、卡包等也按相同 dispatcher 逐项接 active writer。
5. 不能只判断 `state is Active`，然后把 `Locked/Unavailable` 当作 legacy else 自动进入旧编辑器。单 KDBX 模式下无有效目标应进入解锁/选择/修复，不得因动作被禁用而绕到 Room-only。
6. Overlay 的快捷访问、快滚、回到顶部可分开保留；移除新建重复不等于移除所有悬浮能力。其 active 数据源与滚动目标按 F2 同步修正。

### 5.3 “上方点不动”的验证与最小观测

先在正式 compact/wide 容器为唯一创建按钮和当前 editor 加稳定 testTag，进行真实 `performClick()`：断言 `writeState` 进入 Editing 且 editor 可见。必要时仅记录非秘密的 `action/owner/attempt accepted/rejected/state category`，不记录草稿内容。

若 dispatcher 未收到点击，再检查 overlay zIndex、Popup/scrim、全屏手势区和 hit target；若收到了而 draft 未显示，检查 VM owner/key 与被观察的 state；若 state 转换被拒绝，反馈具体锁定/只读原因。**不要先加高 zIndex 或加延时掩盖。**

退出条件：列表恰好一个新建；点击立即进入正确 active 编辑器；取消返回原列表；保存再开库可读回；两页、空态、搜索态、宽屏均覆盖；锁定与只读零创建入口。

## 6. F4：以原生回收站身份过滤整棵子树

### 6.1 不只是菜单漏了一条名字

`ActiveVaultEntryMapper.flatten`（`ActiveVaultAccess.kt:245–266`）递归遍历所有组，没有读取 `database.content.meta.recycleBinUuid`。`ActiveVaultEntry`（`:145–164`）与 `ActiveVaultContentIndexRow`（`ActiveVaultContentReadModel.kt:117–130`）均无 `isInRecycleBin/groupUuid`，builder（`:195–228`）不做回收站区分。

OTP 菜单 `ActiveVaultAuthenticatorPane.kt:175–179、221–229` 从所有 rows 的 `groupPath` 生成筛选项。因此源码不但允许出现回收站分类，也缺少把回收站条目排除普通列表的这一层信息。**设备上的具体已删除条目、数量及是否泄露展示尚未检查**，但修复不能只隐藏分类名、继续在“全部”或搜索中显示它们。

### 6.2 修改契约

1. mapper 在遍历时获取原生 meta 回收站 UUID，并传递 `inRecycleBin = parentInRecycleBin || group.uuid == recycleBinUuid`。按需给进程内 `ActiveVaultEntry`/索引附加 `groupUuid/isInRecycleBin`；不需要变更 Room schema。回收站改名与任意深度子组都受同一继承策略约束。
2. 优先建立显式读取范围，如拟新增 `ORDINARY_CONTENT / MAINTENANCE_ALL`，普通内容默认排除回收站。**不要将共享 `flatten()` 全局改成丢弃回收站**：它还被 authority、写后读回、附件与其他维护路径使用（`ActiveVaultAccessAuthority.kt:81`、`ActiveVaultPasswordWriteBridge.kt:352`、`ActiveVaultAttachmentBridge.kt:335`）；应保留维护所需完整原生视图，审计所有调用后在普通 reader/snapshot 边界收敛。
3. `ActiveVaultContentReader.snapshot/list/listAuthenticator`、home rows、概览适配和分组菜单共同使用相同普通成员集合；F2 的聚合、搜索、收藏与计数不能另取未过滤集合。普通详情、OTP/复制及普通 writer 也应在最终执行点拒绝已进入回收站的目标，防止旧 uiKey 绕过列表隐藏。
4. 普通新建/移动目标拒绝回收站及其子组；独立维护、恢复/回收站功能保留显式范围与原授权检查，不物理删除数据、分组或历史记录。
5. UUID 为零/缺失/悬空时不可凭 `Recycle Bin`、`回收站` 或本地化路径猜测并过滤同名普通文件夹。按原生元数据及既有维护策略判断；元数据需要修复时走明确修复，不为浏览列表调用 `KeePassRecycleBinPolicy.ensure()`，因为它可修改 meta/创建组。
6. 借鉴 `repository/DatabaseManagerRepository.kt:60–65` 的 `isInRecycleBin` 使用语义，但不要绕回 Room manager 作为 active 内容数据源；普通读取与维护视图必须明确隔离。

测试 fixture 至少有：原生回收站（改名）、其子组/孙组内 OTP、登录自带 OTP、同名普通组、正常嵌套组，以及空/零/悬空 UUID。断言菜单无回收站树，全部/搜索/计数无回收站条目，普通 uiKey 不能直读/写入回收站，维护视图和恢复仍可访问。

## 7. F5：修复失败后再次开库的状态机

### 7.1 已确认的根因与红灯证据

正式主应用路径如下，**不是 IME 的 request broker 解锁页**：

```text
ActiveVaultStartScreen
 -> ActiveVaultStartViewModel.unlockWithBiometric
 -> VaultUnlockCoordinator.promptBiometricUnlock
 -> CryptoObject 成功恢复密码
 -> ViewModel.unlock -> ActiveVaultStartCoordinator.open
 -> ActiveVaultRuntime.openRegisteredDatabase（真实开库）
```

`keepass/ActiveVaultStart.kt:152–157`：

```kotlin
if (current !is ActiveVaultStartState.Ready) return current
```

错误/空密码经 `failureState:283–299` 进入 `OpenFailed`。界面 `ActiveVaultStartScreen.kt:124–144、340–355` 在该状态仍提供输入与指纹；`ActiveVaultStartViewModel.kt:119–120` 在指纹成功后再次调用 `unlock()`，最终被 Ready-only 守卫提前拒绝。**普通密码的直接第二次提交也受影响**。只有手动点错误区重试（`dismissFailure`）或重新进入启动页才恢复 Ready；不能把“退出应用”作为正常要求。

本次已在明确创建的 `/tmp/monica-92bf6a77-review/` 中，以最小环境替身直接编译未修改的生产 `ActiveVaultStart.kt`，执行：

```bash
python3 /tmp/monica-92bf6a77-review/run_unlock_retry_probe.py
```

返回码 **1（预期红灯）**，核心输出：

```text
after_empty_failure=OpenFailed; backend_calls=1; expected_backend_calls=2
RED: unchanged production coordinator rejects a new valid retry from OpenFailed before backend.open
```

这是实际 coordinator 的确定性状态转移探针，不是项目 Gradle 单测或真实指纹复现；临时探针不作为仓库永久测试交付。实施时将此场景迁入现有 `app/src/test/java/takagi/ru/monica/keepass/kdx07/ActiveVaultStartCoordinatorTest.kt`，先确认红灯再改生产代码。

### 7.2 最小正确修复与并发约束

1. 在 coordinator 统一提取可尝试的 locked selection，允许 **Ready 和可恢复 OpenFailed** 开始下一次尝试；Unavailable 仍修复目标，Opening/成功准备中拒绝并发。不要把守卫简单改成“任何非 Opening 都接受”。
2. 同步/原子的拟新增 `beginAttempt(expectedSelection, method)` 校验目标、来源可用性，清旧错误、生成 attempt token、设置 busy；普通输入、IME Done、手动指纹和自动指纹走同一个 single-flight 入口。指纹等待阶段也必须占用门控，不能等到解码开始才算 busy。
3. `failCredential:214–217` 当前同样仅接受 Ready，应改为针对当前 token 结束失败；`reportFailure/cancelOpen/refresh` 一并支持新增的认证/准备阶段。失败/取消需释放 busy，不能让旧回调覆盖新状态。
4. token 固定 `attemptId + databaseId + source identity + selection/lockEpoch`。现 VM `unlockWithBiometric:114–120` 捕获了 prompt 的库，却在成功后调用会重新读当前选择的 `unlock()`；改为向原 token 提交恢复凭据，不能把旧库密码提交到新库或同 ID 的新锁定周期。
5. `VaultUnlockCoordinator.promptBiometricUnlock` 返回可取消 handle（或等价 request-scoped cancel）；页面失去有效 ownership、后台、锁屏、锁库、换库时作废 token，迟到成功不再 open。prompt 自身引发的短暂停顿不能误当新的启动入口；取消规则和生命周期需在设备上验证。
6. VM 的 `onError = { _ -> }`（`:122` 附近）改为 token-scoped 可见错误；取消进入手动模式，永久失效/平台 lockout 给出明确处理。不能静默吞错误，让用户误以为按钮未点击。
7. 普通空密码 `InvalidCredential` **不证明** 生物识别封装或原库损坏，不据此删除合法 enrollment、重建 Keystore key。保留 ADR 0006 的显式撤销与可证实失效流程；取消/切换密码方式是否持久撤销，按第 8.2 节先明确契约。
8. 不以全局 `password.isBlank()` 禁止提交代替状态机修复。保留合法空密码/密钥文件组合的语义；本反馈中错误空输入继续安全失败，但失败后必须可在原页面重新尝试。

## 8. F6：自动指纹与成功导航分开修

### 8.1 自动指纹是缺失接线

`keepass/ActiveVaultStartScreen.kt:87–94` 只有 refresh 和 Opened effect；`:141–144` 的按钮才调用指纹，没有启动自动 prompt。不要通过恢复旧全局 `settings.biometricEnabled` 解决：ADR 0006 要求 **当前 KDBX 的显式登记与 source 绑定**。

建议 VM/纯策略层暴露不含秘密的自动提示决策，Compose 在正式启动路由 **可见、RESUMED、系统已解锁** 且无弹层/其他请求时执行平台 prompt。门控必须在显示前原子消费：

```text
registrationLoaded && sourceAvailable && currentVaultEnrolled
 && strongBiometricAvailable && !liveSession && !attemptInFlight
 && startRouteOwnsForeground && !sourcePickerOrCreationVisible
 && !autoPromptConsumed(entryEpoch, databaseId, sourceIdentity)
```

- `(entry/lockEpoch, databaseId, sourceIdentity)` 为一次性 key；配置变化由 VM 保留消费状态，新进程从锁定启动可重新提示。无秘密的门控状态与密码/代码/草稿严格分离。
- 重组、旋转、prompt 返回后的 resume、失败、dismissFailure 不重新自动提示。用户取消/选择密码后本轮手动操作，不自动弹窗循环；显式点击指纹能否重试由登记与平台能力决定。
- 对主动锁库、超时、主动切库是否开启新一轮自动提示写成确定规则并测试；不要每次 onResume 都触发，更不能在锁屏时触发。
- 原 keyfile 每次从原 URI 实时读取；指纹只恢复登记的密码分量，不免除密钥文件、真实 KDF/解码或 lease 校验。
- 现 `VaultBiometricCredentialProvider.completeUnlock` 有 `expectedSourceId` 可选校验参数，主应用调用未显式提供；补 token/source 绑定时同时核对 enrollment 创建/恢复路径，旧记录不完整绑定应失败闭合并要求重登记，不能凭 databaseId 继续信任。

### 8.2 先澄清取消/回退与登记撤销的既有文字

ADR 0006 第 5 节将“用户主动使用数据库密码、生物识别失败/取消”也列入失效/撤销；而“启动自动提示取消后保留显式重试”涉及 **本轮抑制自动提示** 和 **持久删除 enrollment** 两个不同动作。

实施前明确采用哪种语义并同步 ADR/界面/测试：如果取消持久撤销，后续不能仍显示可用指纹，须完整凭据后重登记；如果只是本轮手动回退，则保留受保护登记但不自动重弹。**本方案不授权悄悄放宽现有撤销策略**，也不能让一次普通密码输错误触发永久撤销。修复应按错误来源、用户显式意图和可证实的 key/source 失效分类处理。

### 8.3 解锁页停留：区分必要工作与发布竞争

真实开库和首页索引准备存在必要耗时，不能承诺“指纹回调即瞬时显示内容”。静态可确认的顺序是：

1. `ActiveVaultStartCoordinator.open:191–198` 先发布 `Opened`。
2. `ActiveVaultStartViewModel.openAndPublish:128–135` 随后才执行 `ActiveVaultHomeReadBridge.sync()`；此处可能慢或失败，可导航信号先于首页读面完成。
3. Screen `:89–94` 先 `consumeOpened()`（coordinator `:251–254` 将状态设回 Ready），再回调 `onVaultOpened()`；路由尚未退出时可再次渲染可输入解锁页。
4. `MainActivity.kt:1292–1306` 冷启动先恢复 UI authenticated，另一个 `LaunchedEffect(isAuthenticated):1119–1128` 再导航；已 authenticated 的换库返回则走直接导航。存在双阶段导航与成功消费交错。

上述竞争有源码证据；**未测量设备帧，不认定它是用户可见停留的唯一原因，也不把正常 KDF 时间当缺陷**。

建议状态契约（新增名字仅为示意）：

```text
LockedReady / LockedFailed
 -> Authenticating(token)                   // 指纹期间可取消
 -> Opening(token)                          // 真实 KDBX 解码
 -> PreparingHome(token, sessionIdentity)    // lease + reader/index 发布
 -> OpenedReady(token, sessionIdentity)      // 唯一可导航成功
 -> Main                                    // 单次确认，不经过 Ready 闪回
```

修改职责：

- coordinator/runtime 成功后先进入不可交互 PreparingHome；VM sync 成功、会话身份及 generation 仍匹配才发布 OpenedReady。当前 Opened 不再提前代表“首页可显示”。
- sync 失败、源变更、锁屏、取消或失权必须转 locked/error 并撤销本次未交付的 session；只在该 session 仍属于当前 token 时撤销，不能把新尝试的会话一起锁掉。所有迟到结果都要校验 token。
- 主线程 **单一导航 owner** 处理最终成功：核对 live session/读面后恢复 UI 状态并 `navigate(Main)`，singleTop、移除 start 返回栈。与既有 auth effect 协调，不能保留两条同时 push Main 的路径。
- 不在导航前调用现有 `consumeOpened()` 退回 Ready；可采用不回退表单的 consumed terminal，或在 Main 安全落地后 ack。等待期间显示安全过渡/打开中，不提供再次输入/指纹的活动表单。
- 不加 `delay(100/300/500)` 遮盖闪页；不以 `isAuthenticated=true` 或指纹成功替代 runtime 授权，不关闭锁屏/超时检查换取顺滑。
- 主应用启动页与 `ActiveVaultUnlockActivity.kt` 的 broker 请求解锁不同，后者有独立 busy、grant 和 awaitLease。其 3 秒 fallback 不是本次主页面延迟证据，**不修改 broker 超时来修主应用**，不让临时请求顺带解锁主界面。

性能测量仅记录无秘密的 attemptId、阶段、单调时钟与错误类别：prompt success → crypto complete → KDBX open start/end → home sync end → navigation commit → Main first frame。阈值先由代表性测试库测量；硬性验收是“成功后不重现可输入解锁页、只进一次 Main”，不是要求所有 KDBX 解码零延迟。

## 9. 文件清单与实施顺序

| 任务 | 主要文件 | 核心修改 / 退出门槛 |
| --- | --- | --- |
| R1 菜单 | `ActiveVaultPasswordPane.kt`、`PasswordListToolbarSurface.kt`、现有共享菜单组件 | 共享圆角和正确锚点；正式路由截图一致，概览不无证据重写 |
| R2 设置/堆叠 | `PasswordTabPane.kt`、`ActiveVaultPasswordPane.kt`、`ActiveVaultPasswordReadViewModel.kt`、`ActiveVaultHomeRead.kt`，提纯原 grouping/rows/top modules | 设置、类型、分组、堆叠实际驱动 renderer；原生身份和授权保留 |
| R3 唯一创建 | `SimpleMainScreen.kt`、`MainScreenFab.kt`、两个 active pane、必要的纯 action policy | 一个 FAB，active intent 单路由；只读/锁定/编辑禁止创建，无 legacy 回落 |
| R4 回收站 | `ActiveVaultAccess.kt`、`ActiveVaultContentReadModel.kt`、home read/overview adapter、必要的普通 writer target 校验 | UUID 子树策略在普通内容统一生效；维护/恢复和写后校验不被全局裁剪破坏 |
| R5 可重试解锁 | `ActiveVaultStart.kt`、`ActiveVaultStartViewModel.kt`、`biometric/VaultUnlockCoordinator.kt` | Ready/可恢复失败同入口、single-flight、token、取消与可见错误；红灯场景转绿 |
| R6 自动提示/单导航 | `ActiveVaultStartScreen.kt`、上述 VM/coordinator、`MainActivity.kt`、必要的纯 prompt policy | RESUMED 合法入口一次提示，home 就绪后单路由成功，不闪回 Ready |
| R7 回归 | 现有 `kdx07`、`kdx05a`、`kdx06b` 测试 + 拟新增 active route Compose 测试 | 覆盖连续交互、正式容器、生命周期，记录未执行项而非仅写通过 |

推荐顺序：

1. 建立问题对应的真实行为红灯：解锁连续两次调用、active route 双 FAB、设置变化的实际 renderer 输出、回收站树成员集合。F1 真概览与 F3 点击细因无设备证据时先补观测，不先猜修。
2. 先修 R5 的失败恢复和 token，再 R6 的自动 prompt/发布导航；二者共用 attempt 契约，不叠加另一套并发状态。
3. R1 与 R3 收敛菜单和创建所有权，防止恢复聚合/堆叠时又生成第二个入口；R4 普通成员策略就绪后再完成 R2 的聚合/筛选/计数。
4. 做正式路由 Compose 回归与 Debug 设备验收，最后 Release 冷启动/指纹/重启路径；不复用旧 tracker 100% 结论。历史记录保持原貌，实施完成后另记本轮验收。

## 10. 必补回归矩阵

| 层级 / 问题 | 输入或操作 | 必须断言 |
| --- | --- | --- |
| 菜单 / F1 | 密码、OTP、VaultV2 正式顶部，明暗主题/大字号/窄宽屏 | 使用一致圆角视觉，定位正确，动作可点；记录实际路由与 APK SHA |
| 设置 / F2 | 逐项切换图标、字段顺序/显隐、快捷筛选/分类/文件夹、模块顺序 | 实际列表/卡片随设置变化，关闭无残留点击面，回设置读值一致 |
| 堆叠 / F2 | 同域两条、不同域、同名不同组；各真实分组模式 × AUTO/ALWAYS_EXPANDED | 真实分组身份/数量/展开不同；无空密码误去重，无 uiKey 丢失 |
| 聚合 / F2 | 开关、启用类型/顺序；独立 OTP 与登录自带 OTP | 当前库类型范围正确、计数与成员一致、详情走对应 active 路径 |
| 创建 / F3 | 两页有数据/空态/搜索态，compact/wide | 恰有一个创建按钮，真实点击进入观察中的 active editor，取消返回，不进入旧路由 |
| 创建限制 / F3 | 详情/编辑/提交中/只读/锁定，点击前后会话失效 | 无额外创建；迟到点击拒绝，不能回落 Room-only；保存后重新开库读回 |
| 回收站 / F4 | 原生回收站改名、嵌套子组、同名普通组、异常 meta | 普通列表/菜单/搜索/收藏/计数统一排除回收站树，不错杀普通同名组 |
| 读取/维护 / F4 | 旧 uiKey 直读/OTP/普通修改、恢复与附件/写后校验 | 普通路径拒绝回收站目标，显式维护仍可用；未物理删条目/组 |
| Coordinator / F5 | 空/错误密码失败 → 直接再输正确密码，不点重试 | backend.open 第二次真正执行，结果不被 OpenFailed 守卫吞掉 |
| VM / F5 | 空密码失败 → fake biometric success → 真实 VM 提交链 | 使用同一当前 token 重新开库；不是只测孤立 retry helper |
| 并发 / F5–6 | 连点密码/指纹/IME、迟到取消/错误 | 单 prompt/单 open，busy 正确释放，旧结果不覆盖新请求 |
| 生命周期 / F5–6 | prompt 中切库/后台/锁屏/锁库/页面退出 | token 失效，迟到恢复密码不开库，不复活旧会话 |
| 自动提示 / F6 | 已登记冷启动，重组/旋转/resume/失败/dismiss | 合法前台首次恰好一次；同轮不重弹，手动行为符合 ADR |
| 自动提示拒绝 / F6 | 未登记、无强指纹、source 失权、已有有效会话 | 不弹错误对象，不重复开库，仍有合法完整凭据/修复路径 |
| 生物识别错误 / F5–6 | 取消、lockout、KeyInvalidated、源变化 | 错误可见，不假成功；登记撤销和本轮回退按明确策略区分 |
| 复合凭据 / F5–6 | 密码+原 keyfile、仅 keyfile、原 URI 失权 | 实时读取原文件，指纹不替代 keyfile，失权可修复且不绕过 |
| 发布导航 / F6 | open 成功但 home sync 延迟/失败，成功前锁屏 | 未就绪不导航，失败闭合，成功不闪回表单，仅一个 Main 且返回不回 start |
| 设备分层 | Debug/Release 正式入口，重启/升级，指纹登记后连续操作 | 记录实际包/SHA/签名/设备，日志无秘密；不要求退出才能重试 |

既有 `SingleVaultToolbarCapabilitiesTest` 只验证能力对象与开关，不能证明菜单圆角、设置生效或唯一 FAB；已有 wrong-password 单次测试不能覆盖失败后的连续重试。新增测试必须到达正式调用链，不以源码字符串断言或单个 helper 通过替代交互验收。

## 11. 实施后的验证命令与安全红线

建议先运行：

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx07.ActiveVaultStartCoordinatorTest' \
  --tests 'takagi.ru.monica.keepass.kdx05a.ActiveVaultContentReadModelTest' \
  --tests 'takagi.ru.monica.keepass.ActiveVaultOverviewSnapshotAdapterTest'
```

再补实际新增的 VM/展示策略/回收站/Compose 测试类与正式 active route instrumentation。上述命令为**实施后建议**，不是本轮执行结果；完整 Kotlin 编译按 AGENTS 等待要求判断，不把客户端断连误判为源码错误。

设备验收依项目规范先 `android --version`、`android info`、同一套 Linux `platform-tools/adb devices -l`；CLI 锁/权限失败保留原错并回退同工具链 ADB。无设备只报告编译/单测，应用解锁密码未知先询问，不猜、不清数据；黑屏且 layout 失败按安全窗口可观测性阻塞处理。实际运行日志、截图、报告均不得写入密码、OTP、密钥文件内容或可恢复凭据。

Debug 使用 `assembleDebug`；Release 验收使用独立 Release 构建与对应 APK，保留 Git SHA、签名检查、`mapping.txt`、设备和 AndroidRuntime 日志。Debug 通过不替代 Release 真正安装、冷启动、输入凭据、指纹、重启与入口隐藏检查。若触及 R8/资源压缩/ABI 配置，必须按 AGENTS 执行 `clean assembleRelease` 及完整验证；本方案不要求修改这些配置。

所有实现继续保持：Bitwarden/MDBX/KeePass 远程同步/Nearby/关联笔记开关关闭，既有守卫与 no-op 不撤回；Room 实体、列、迁移与后端 sealed 分支不删除；编辑其他内容保留 `boundNoteId`；新业务写入只走当前合法 KDBX 事务，不回落 Room-only；指纹成功不能绕过真实解码、原 keyfile、session/lease/revision 校验。文件写入限项目与明确创建的 `/tmp`，不得改写 Windows 挂载盘。

## 12. 本轮交付状态

- 已完成：六项反馈的源码级定位、证据分级、修复契约、文件清单、实施顺序与验收矩阵；问题 5 的生产 coordinator 连续重试红灯探针已执行。
- 尚未完成：任何生产代码修复、项目编译/单测、Compose/设备复现、截图、指纹时延与 Release 验收。
- 需实施时收敛的两项证据：F1“密码库”的真实页面/安装包与截图；F3 上方密码新建无响应的点击派发/状态观测。现有差异足以给出定向修复任务，不足以把未验证的设备原因写成定论。
