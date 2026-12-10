# 单 KDBX 实际使用偏差：代码审计与修改方案

日期：2026-10-24。状态：设计文档，尚未实施。

## 1. 范围、依据与结论

- 本文对应本轮反馈的五项实际使用问题；仅新增此文档，不修改业务代码、数据库、构建配置或既有任务完成状态。
- 审计分支：`no-bitwarden`；HEAD：`6d5e09abfe70a979c89986ee2b6a9c4a4621d738`。审计开始时工作区干净。
- 历史对照起点：`da73ad9aae38df507e4ba5e86bd7e5f997654f38`，提交日期为 2026-10-19；它是本轮单库改造的历史参照，不把当前分支回退到该版本。
- 需求依据：`SINGLE_KDBX_AGENT_PROMPTS.zh-CN.md`、`SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md`、ADR 0005、根目录 `CONTEXT.md` 及本轮用户反馈。派单模板不是全部产品规格，也不自动授权实施。
- 方法：静态调用链、历史实现对照和官方上游源码参考。没有操作用户数据库、安装 APK 或进行设备复现；用户观察与代码可证事实分开记录。本文不是运行时漏洞复现或修复验收报告。

下文代码简写路径相对 `app/src/main/java/takagi/ru/monica/`，测试路径另行注明；行号固定于上述 HEAD，实施时应按函数名重新定位。历史读取使用 `git show da73ad9:./app/...`：当前工作目录位于 Git 根目录的子目录，不应漏掉 `./` 导致查错路径。

核心判断：这不是五个互不相关的视觉问题，而是“单库安全切片被用作正式产品界面、旧应用认证和设置链路未完整收口、外部文件能力被过度收窄”三类问题叠加。

| 用户反馈 | 静态审计结论 | 修改方向 |
| --- | --- | --- |
| 选文件后固定只读 | 已证实：开库 UI、源模型和持久化授权都有相关限制 | 按真实 URI 能力和用户只读意愿建立统一访问能力；接入现有 SAF 写事务 |
| 密码库和密码页过于简陋 | 已证实：两个标签被路由到相同的活动库切片 | 恢复原有展示组件，数据改接授权内存模型，不回退 Room 内容投影 |
| 没有指纹，却留下应用主密码 | 主启动页没有生物识别动作，却无条件展示旧应用密码入口；旧规格还明确排除了快捷开库 | 移除日常应用主密码入口；以本轮新增范围设计真正的 KDBX 生物识别快捷开库 |
| 验证页退化、出现两条 Steam OTP | 退化已证实；两条是否重复、是否来自不同真实条目，不能由静态代码确定 | 恢复验证器卡片与 OTP 归属规则，另做不泄密的身份级复现 |
| 设置仍是多库/应用密码设计 | 已证实：单库入口与旧设置体系并存 | 设置围绕当前数据库及显式备份；保留通用设置，隔离旧流程 |

### 1.1 本轮需求与旧规格冲突的处理

旧规格的 Solution、Out of Scope 和 ADR 0005 明确写着“首版无生物识别快捷开库”，而本轮用户明确要求保留指纹开库。这是新要求对首版范围的调整，不能把恢复指纹简单描述为“把原有按钮放回来”。

后续实现应先同步规格、派单约束、tracker 的新增验收范围，并追加记录快捷开库例外的新 ADR；历史 ADR 0005 保留原决策及其时序，不悄悄改写为当初已允许。本文不替代该决策记录，也不自动把方案标为已实施。

其余底线不变：一个活动 KDBX、无第二套日常应用主密码、锁定后全内容不可读、系统请求不顺带解锁主应用、原密钥文件不复制、不恢复已禁用的同步后端、不迁移或删除旧数据。

## 2. 问题一：手动打开外部 KDBX 后不可修改

### 2.1 已证实的三层限制

1. `keepass/ActiveVaultStartScreen.kt:147` 调用 `LocalKeePassViewModel.importExternalDatabase()`，显式传入 `requireWritePermission = false`（第 153 行）。
2. `viewmodel/LocalKeePassViewModel.kt:1949` 的对应分支只尝试持久化读取授权（第 1959–1963 行），没有尝试保留提供方实际授予的写权限。`false` 不是“在可写时自动采用写权限”。
3. `keepass/ActiveVaultStartBridge.kt:115` 用 `readOnly = !internal` 展示状态；`keepass/ActiveVaultRegisteredSource.kt:85` 的 `externalSource()` 更直接写死 `readOnly = true`（第 96 行）。即使提供方实际支持修改，正式会话也会是只读。

`ActiveVaultAccessAuthority` 按源会话执行只读拒绝，因此下游隐藏编辑动作、拒绝保存是结果，不应通过放宽授权校验修复。

另一个一致性问题：注册源的 `internalSource()` 默认可写，未在这里合并用户的 `KeePassDatabaseAccessPolicy`。服务写入时又会检查该策略，可能出现 UI 标为可写但最终保存被拒绝。新能力解析应同时解决内外部源状态不一致。

### 2.2 不能采用的表面修复

- 不能只把两个 `readOnly` 改成 `false`；那会把只读提供方、用户主动只读、权限失效混为可写。
- 不能把 `requireWritePermission` 一律改为 `true`；这会拒绝规格要求支持的真正只读数据库。
- 不能自动复制到内部目录并把副本当成成功保存；用户选择的原 URI 仍是业务源。
- 不能探测权限时使用 `w`、`wt`、`rwt` 等可能截断内容的模式。

### 2.3 代码级方案

新增一个窄的能力解析器（建议名 `ActiveVaultSourceAccessResolver`，为拟新增接口）：

```kotlin
// 设计草图，不是已有接口；具体类型服从现有错误与会话模型。
data class VaultSourceAccess(
    val readable: Boolean,
    val writable: Boolean,
    val reason: SourceAccessReason?,
)
```

统一推导：`effectiveReadOnly = userRequestedReadOnly || !sourceWritable`。`sourceWritable` 必须包含真实文件/提供方能力和有效授权，不能由 INTERNAL/EXTERNAL 枚举代替。源不可读应进入失权/不可用状态，而不是只读成功。

| 修改点 | 具体改动 |
| --- | --- |
| `ActiveVaultStartScreen.kt` 文件选择 | 数据库选择请求读写能力；保留用户显式只读选项。读取返回 Intent 的实际授权 flags，不能假设请求一定获准 |
| `LocalKeePassViewModel.importExternalDatabase()` | 将“必须写才允许打开”和“尽力保留可用写授权”分开；持久化实际授予的读/写位，写权失败时允许明确只读开库 |
| `utils/KeePassUriPermission.kt` | 复用并修正统一能力探测；`r` 用于读能力，非截断的 `rw` 用于写能力辅助判断，提供方 flags/授权只是信号，提交仍须处理失败 |
| `ActiveVaultStartBridge.toStartDatabase()` | 去掉 `!internal` 推导，与实际源解析共用同一能力结果和原因文案 |
| `ActiveVaultRegisteredDatabases.fromRow()` | 内外部源都合并用户只读策略；`ActiveVaultSource.readOnly` 与启动页、会话及实际 writer 一致 |
| `reauthorizeExternalSource()` | 返回后重新探测并撤销旧租约，再建立与新能力绑定的会话；不原地篡改旧授权为可写 |
| 写操作入口 | 每次提交仍重验活动库、租约、源修订、用户只读策略和 URI 访问能力，处理操作中撤权 |

AndroidX 的 `OpenDocument` 回调当前只给 URI。若要可靠保留实际授权 flags，应使用返回结果 Intent 的现有/自定义 contract 或 `StartActivityForResult`，把解析隐藏到一个选择器适配器中，不在每个 Composable 重复实现。

`KeePassUriPermission.kt:18` 的当前实现还存在一个应纳入测试的边界：`rw` 探测失败且无持久 grant 时直接返回 MISSING，没有探测临时授权下是否仍能 `r` 读取。不要把“当前可读”和“重启后仍可读”合并成同一个结论；不能持久化时要明确提示重启后需重选。

### 2.4 复用现有事务，而不是另造 SAF writer

`ActiveVaultPasswordWriteBridge.kt:44` 已走 `KeePassKdbxService.executeWriteSession()`，并传递当前内存凭据和期望修订。

`utils/KeePassKdbxService.kt:9384` 已有 SAF 候选校验，`:9405` 重验源修订，`:9413` 区分内部/外部提交；`:10601` 的 `writeExternal()` 已保留原修订恢复副本、校验写后摘要和处理失败。应复用这些机制，验证新活动库接线不会写普通内容投影。

通用 SAF provider 不应被承诺具备内部文件 rename 的原子性。现有外部 writer 是覆盖、回读和恢复机制；对提供方失败、外部并发、部分写入及进程死亡必须补行为测试。发生冲突不能用旧副本覆盖更新的外部文件，无法安全完成时报告恢复状态，不伪装成功。

还有独立边界：`ActiveVaultBackupAdapters.kt:395` 的恢复提交仍限制 INTERNAL。开放普通外部编辑不自动表示外部恢复、密码轮换、KDF 调整已全部支持；每项能力单独检测和接线，不能展示可点击但必失败的菜单。

## 3. 问题二、四：恢复原有页面，而不恢复旧持久化

### 3.1 路由级根因，而不是主题配置

| 页面 | 当前接线证据 | 被绕过、仍保留的原设计 |
| --- | --- | --- |
| 密码标签 | `ui/PasswordTabPane.kt:114–152`：活动库状态不是 Inactive 就调用 `ActiveVaultPasswordPane` 并 return | 第 157 行起的 `PasswordListContent`、窄屏列表与宽屏详情分栏 |
| 密码库标签 | `ui/SimpleMainScreen.kt:1993–2024`：`RenderVaultV2Tab()` 同样提前显示 `ActiveVaultPasswordPane` | 第 2043 行起的 `VaultV2TabPane` / `VaultV2Pane`，混合类型、概览与分组体验 |
| 验证标签 | `SimpleMainScreen.kt:2402`、`:2815`：窄屏和宽屏都转入 `RenderActiveVaultOtp()` | 原 `AuthenticatorTabPane`、`TotpListContent`、列表/磁贴与验证码卡片 |
| 主创建动作 | `SimpleMainScreen.kt:3183` 附近，活动库模式关闭原 FAB | 原统一新增动作被 pane 顶部简易新增按钮替换 |

这是“适配安全数据源时替换了正式页面”的回归。旧组件没有被整体删除，恢复不需要 checkout 整个旧分支。

历史定位：`e73cfdcf`（KDX-06-A）引入活动库密码读取切片，`5107d9e0` 增加写入，`88d9c5d7` 接单库启动；`ec69a61c`（KDX-08-A）引入 OTP/笔记通用切片。与 `da73ad9` 比较，原 `PasswordListContent.kt`、`TotpListContent.kt` 没有改动，关键退化集中在接线层。应修复调用关系与表现接口，不回退这些提交中已经建立的安全核心。

`ActiveVaultPasswordPane.kt:270–277` 实际已复用 `PasswordEntryCard`，但强制关闭图标、卡片 OTP、shared bounds，长按为空、收藏回调为空。`ActiveVaultPasswordProjection.kt:13–27` 又把 URL 设空、时间设为 `Date(0L)`、图标类型设为 NONE。因而不是把 `iconCardsEnabled` 改为 true 就能恢复原设计：列表模型缺少真实显示字段与交互。

`ActiveVaultContentPane.kt:339–374` 对 OTP 仅显示标题和副标题/组路径；`ActiveVaultContentReadViewModel.kt:527` 的 `refreshOtpCode()` 只针对当前详情计算验证码，列表未接逐项验证码与倒计时。

### 3.2 恢复的产品表面

- **密码页**：恢复原顶部搜索/操作栏、类别筛选、分组/堆叠、用户卡片显示设置、图标、收藏、长按多选、原新增动作和详情布局；内容只来自当前活动库。
- **密码库页**：恢复原概览、混合内容、分类与文件夹/类型导航、自适应列表及详情；单库不意味着退化为第二份密码列表。移除多库聚合和多目标写入，不移除原单库内有价值的概览体验。
- **验证码页**：恢复原列表/磁贴样式、发行方/账号/图标、验证码、共享时钟、剩余时间/进度、搜索筛选、复制和原设置行为；完整覆盖独立 OTP 和登录所属 OTP。
- **公共行为**：保持现有主题、动画偏好、字体、滚动、FAB、返回/取消、平板分栏、无障碍和大字体；只读显示状态且禁用持久写入，不禁用查看、搜索、选择或经授权的复制。

“恢复原设计”不要求恢复旧的跨库/本地库功能，但不允许拿掉单库内的收藏、分组、OTP 等交互来规避适配。若既有 writer 缺少动作，应先实现并验收对应 KDBX 事务；本轮修复不以长期隐藏原功能作为完成标准。

### 3.3 用原表现层 + 新活动库 adapter 替换切片

建议提取三个表现面，命名为提案而非现有 API：

```kotlin
@Composable
fun PasswordListSurface(state: PasswordListUiState, onEvent: (PasswordListEvent) -> Unit)

@Composable
fun VaultOverviewSurface(state: VaultOverviewUiState, onEvent: (VaultOverviewEvent) -> Unit)

@Composable
fun AuthenticatorListSurface(state: AuthenticatorListUiState, onEvent: (AuthenticatorListEvent) -> Unit)
```

接线应是：

```text
ActiveVaultRuntime / ActiveVaultAccessAuthority
  -> 合法 HOME lease + ActiveVaultContentReader
  -> 会话内列表、分组、详情和能力 adapter
  -> 原视觉组件组成的三个独立 Surface

Surface 事件
  -> 带活动库身份、租约、源修订的业务 intent
  -> 既有活动库写服务 / executeWriteSession
  -> 提交并回读，再更新当前会话显示
```

| 可以复用的代码 | 如何复用 | 不可原样带回的依赖 |
| --- | --- | --- |
| `ui/password/PasswordEntryCard.kt:39` | 保留卡片视觉与设置参数；过渡期可用会话内展示实体，后续改为专用显示模型 | 临时实体不得进入旧 Repository、DAO 或被当成真实 Room ID |
| `ui/components/ExpressiveTopBar.kt:75` | 保留标题、搜索、展开状态和操作 slot | 搜索词属于库内容相关状态，不进入 SavedState 或普通持久缓存 |
| `ui/vaultv2/VaultV2TabPane.kt:32` | 已接收 `listContent` / `detailContent` 等表现参数，可直接作为自适应容器 | `VaultV2Pane` 内部旧多 ViewModel、旧认证及 Repository 聚合不能原样接回 |
| `QuickStatusBar`、`ListPane` / `DetailPane`、滚动条、分类与选择栏 | 抽出 state/events 接口，沿用旧样式与布局 | 统计与分类在有效会话内计算，锁定后不得显示旧数量或组名 |
| `ui/totp/TotpItemCard.kt:16` / `ui/components/TotpCodeCard.kt:74` | 复用验证码/倒计时/磁贴视觉和偏好，增加接受“代码显示状态”的重载 | 当前接口会接收含 seed 的 `TotpData` 并在组件中生成码；不要为了复用而把 seed 长期放到列表状态 |
| `ui/components/M3IdentityVerifyDialog.kt:35` | 复用验证对话框视觉，扩展复合凭据输入或认证 slot | 不复用旧应用主密码校验；组合/仅密钥文件库不能只收非空字符串 |

`PasswordListContent.kt:311`、`VaultV2Pane.kt:1556`、`TotpListContent.kt:215` 是数据/表现混合容器，不能直接把活动库 UI 分支删掉再落回它们。尤其 `TotpListContent` 内部仍创建旧 UI 状态并读 DAO，多库分类、绑定修复与排序也有旧持久化路径。

### 3.4 读模型、身份及撤销要补齐

1. 基于当前读模型补充 URL、真实 KDBX 创建/修改时间、原生图标/自定义图标、收藏、类型、原生 group UUID/父子关系，以及原设计实际消费的堆叠/归档/回收站元数据。只在有效会话内持有，不回写普通 Room 内容投影。
2. 当前 `ActiveVaultEntry` 和 mapper 主要保留 groupPath；组路径只是显示值。嵌套组、同名组、含 `/` 的组名必须按原生 UUID 导航，不能切字符串充当稳定身份。
3. 行/动作身份使用 `(databaseId, entryUuid, subKey)`。`ActiveVaultHomeRead.kt:39` 的负句柄是内存显示兼容层，不是 Room ID，也不能跨会话持久化。
4. 一个会话感知的 presentation owner 供三页消费，但分别保存各自页面状态，避免两个同类无 key 的 ViewModel 偶然共用/覆盖。读取与最终动作继续经过 reader/authority，不从裸 `Active.rows` 绕过校验。
5. `VaultV2RetainedStateViewModel` 原本保留概览/列表快照；若复用，必须在锁库、超时、换库、请求撤销和源变化时立即清理，而非等 `onCleared()`。相关 remember、选中项、搜索词、分组树、生成码与详情同样清理。
6. Favorite、移动、分组、拖动排序、归档/回收站和批量动作全部接原生业务事务；若源文件没变就不能报告成功。只读拒绝这些修改，但不妨碍只读查看。
7. 列表图标不为显示便利而无审查地联网请求当前库 URL；沿用受审查的本地图标策略，不能引入新内容泄露或禁用网络能力的旁路。

### 3.5 OTP 内容遗漏与两条 Steam 的判断

除视觉退化，还存在可独立证实的内容筛选错误：

- `ActiveVaultContentReadViewModel.kt:24` 将 OTP surface 绑定为 `ActiveVaultContentKind.TOTP`，`:610` 调用 `bridge.rows(activeSurface.kind, query)`。
- `ActiveVaultContentReadModel.kt:174` 按 `row.kind == kind` 筛选；同文件 `:253` 先把含密码/URL 的登录项归类 PASSWORD，`:273` 又允许该项 `otpAvailable = true`。
- 因此登录所属 OTP 已被索引标记，但验证页没有消费它。仅恢复卡片不能修复这类遗漏。

应新增受租约保护的 `authenticatorRows(query)` 或等价 projection，选择独立 TOTP **以及** PASSWORD 中可用的 OTP。统一使用已有 `ActiveVaultPanelProjection.totpData(entry)` / KeePass OTP codec 兼容字段，借鉴 IME 解析语义，但不能复用 IME 请求授权为 HOME 授权。

`authenticator/AuthenticatorInventory.kt:82` 已有纯领域的 owner 解析及每 owner 单可见记录策略。可抽取或用新的会话内 adapter 复用；不能连回旧 `TotpViewModel` 的 Room 查询链。

**两条 Steam 暂不能判定为重复 bug。** 源码没有“固定展示两条 Steam”的样例逻辑；不同 UUID 的同名条目可能合法。`ActiveVaultContentIndexBuilder` 还会拒绝重复原生 UUID，不能简单按标题、验证码或 secret 做 `distinctBy`。后续用虚构测试库分别验证：独立 Steam OTP、登录所属 Steam OTP、同 owner 多投影、两个同名不同 owner，以及 Steam maFile 账号路径。

编辑/移除登录所属 OTP 只能改 owner 的 OTP 字段，不能删除整个登录；删除独立 OTP 才删除其独立条目。Steam 保留五字符算法，不强转成普通六位 TOTP；专用 Steam 账号功能仍通过既有会话约束保留。

列表使用单一共享 ticker，输出当前码、剩余时间、周期与可用动作；seed 不进入 SavedState、日志或普通缓存。锁定/换库立即停止 ticker，丢弃旧结果；复制、二维码/显示 seed 等动作在实际发布前再次验证租约，不把生成时授权当作永久许可。若复用旧卡片内部复制，应将最终发布改为受控回调，不能让组件绕过校验直接写剪贴板。

当前切片不提供可用的 HOTP（`ActiveVaultContentReadViewModel.kt:320`）。恢复外观不能顺便把 HOTP“下一码”变成无事务的假成功；若恢复该能力，必须增加计数器 KDBX 事务和只读拒绝测试，未支持时明确标示。

## 4. 问题三：移除应用主密码，保留真正的指纹开库

### 4.1 当前行为需要准确区分

- `MainActivity.kt:1023` 已将默认未认证入口改为 `Screen.ActiveVaultStart`；当前代码不是所有新用户都必须先设置应用主密码。
- 但 `ActiveVaultStartScreen.kt:344` 无条件显示 `onUseAppPassword` 按钮，并通过 `MainActivity.kt:1312` 跳到旧 `Screen.Login`。这保留了与单库目标相冲突的日常入口。
- `ActiveVaultStartScreen.kt:600` 虽复用名为 `MasterPasswordTextField` 的通用组件，标签实际是 `kdx07_database_password_label`；不能仅因组件名字就把数据库密码框删掉。
- 主启动页没有生物识别动作；系统请求页 `ActiveVaultUnlockActivity.kt:137` 却依赖全局 `settings.biometricEnabled` 展示指纹入口，`:200` 调用 `ActiveVaultRegisteredCredentials.forStoredSecret()`。
- 后者位于 `ActiveVaultRegisteredSource.kt:196`，依赖旧 `SecurityManager.unlockVaultWithBiometric()` 和登记行 `encryptedPassword`。而新开库明确 `persistCredential = false`，两条链路并非同一套能力。不能把它直接接回主启动页。

额外静态边界：`ActiveVaultStartBridge.credentialFor()` 在本次显式选了 keyFile 时能构造 `KeyFileOnly`，但只记住 URI 后再次开库会转到 `ActiveVaultRegisteredCredentials.forPassword()`；后者第 143 行先拒绝空密码，再读取登记密钥文件。因此“仅密钥文件库、已记住原 URI、未重新手动选择文件”的正常重开路径仍会被错误拒绝。`forRequestVerification()` 已有空密码 + 原文件的组合判断，可参考其语义统一构造函数，不应简单取消数据库解码验证或要求用户添加本不存在的密码。

### 4.2 产品语义

1. 所有正常开库、重试及密码回退都使用 **KDBX 数据库密码及原密钥文件**，不要求创建或验证 Monica 应用主密码。
2. 生物识别为当前数据库显式启用的可选快捷开库；第一次必须完整凭据开库成功，并经清晰授权后登记。建议默认关闭，不自动沿用旧全局开关。
3. 这里的生物识别不是“指纹通过后把 isAuthenticated 设为 true”。冷启动想不输入 KDBX 密码仍能开库，就必须有明确的、受生物识别保护的开库材料；该例外需要写入安全承诺。
4. 无支持的强生物识别、未登记、已失效、取消或锁定时，回退完整 KDBX 凭据；不回退应用主密码、设备独立可解密缓存或弱认证。
5. 自动填充、IME、Passkey 共用凭据获取机制，但依然授予各自请求范围；快捷认证不自动授予 HOME。

### 4.3 拟新增的安全边界

建议新增 `keepass/biometric/` 小模块，将平台提示、受保护记录和统一开库授权分离：

- `VaultBiometricEnrollmentStore`：仅保存密文、认证密钥别名、随机 nonce/认证参数、数据库绑定及版本；不复用登记行 `encryptedPassword` 或旧 MDK 保护。
- `VaultBiometricCredentialProvider`：只在关联的加密操作认证成功后恢复本次开库所需的密码分量；不自行发布会话。
- `VaultUnlockCoordinator`：统一手输和生物识别两种凭据来源，最终仍调用既有 authority/runtime 的完整 KDBX 解码、源修订和范围发布链。

记录需绑定数据库 ID 与源 URI/受控源身份、凭据登记代次。普通业务保存会改变源修订，不能简单把每次普通保存都视为指纹失效；必须仍对当前文件真实解码，检测外部换库、错误密码及失效登记。数据库密码/密钥文件变更、显式关闭快捷开库、密钥失效时撤销该库登记。

安全实现要求：

- 使用 Android Keystore 中单独的认证约束密钥和经过验证的 AEAD 封装；`BiometricPrompt.CryptoObject` 绑定实际解密操作，而不是成功回调之后再读取一个无需认证的密钥。
- 建议要求 `BIOMETRIC_STRONG`、每次密码学使用均认证；API 30+ 对应 `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`，低版本按官方能力实现，不能静默退化成无认证密钥。
- 指纹新增、删除或密钥失效应失败关闭，要求完整凭据重新登记；取消、切库、锁库、请求终止和迟到回调必须重验授权世代。
- 密钥文件继续读取原 URI，不缓存原始字节，不创建内部副本；组合凭据库的指纹登记只封装密码分量。原文件丢失/失权时，指纹不能代替文件。仅密钥文件库仍按实际组合凭据规则验证，不伪造额外数据库密码。
- 生物识别记录不进入普通手动备份、明文导出或设备自动备份。可备份设置不含密文封装、密钥别名或“已登记可开库”的有效状态；恢复后重新登记。
- 生命周期锁定撤销明文材料和授权，不必等同于用户永久关闭已登记的快捷开库；其可用时长和进程重启语义须在新规格中明确，不能靠残留会话恢复。
- 不宣称指纹可以替代 KDBX 密码本身；它是用户同意后由设备安全硬件保护的凭据释放方式。不宣称能抵御已完全控制的解锁进程或系统。

### 4.4 清理旧入口而非删除旧密钥

| 修改点 | 目标 |
| --- | --- |
| `ActiveVaultStartScreen` / `MainActivity` | 移除正常界面 `onUseAppPassword`；增加指纹能力状态和动作，回退项写“使用数据库密码” |
| `MainAppLockPolicy.resolveAccessState()` | 单库正常内容入口只承认有效 HOME 授权，不用旧主密码、旧 SessionManager 或开发者免验证恢复内容访问 |
| `ActiveVaultUnlockActivity` | 使用同一数据库级指纹能力和凭据 provider，移除单库请求对 `forStoredSecret()` 的依赖 |
| 旧 Login/忘记密码/安全问题 route | 保留兼容代码和旧数据；正常导航、深链、通知和返回栈不得把它当成新库授权 |
| 敏感动作二次验证 | 将“输入应用主密码”替换为当前 KDBX 凭据或已授权策略下的生物识别确认，不把恢复旧 MDK 当成成功 |

`MainAppLockPolicy.kt:50` 仍保留旧免验证与会话恢复分支。要测试“旧应用认证成立但没有活动库授权”不会进入可用内容流程；不要因当前读层能拒绝秘密访问就保留错误的产品级解锁状态。

## 5. 问题五：围绕当前库收敛设置

### 5.1 不仅是删除“本地 KeePass 数据库”一项

`ui/screens/SyncBackupScreen.kt:154` 无条件显示本地 KeePass 数据库，路由通过 `MainActivity.kt:4345` 到 `LocalKeePassScreen`。后者仍有创建/导入、默认库、移库、内部密钥文件副本管理等旧多库契约（`:143`、`:295`、`:380` 附近）。`LocalKeePassViewModel.kt:1106` 还保留实际内部副本方法。

这里只能确认旧 UI/方法可达，不能声称本次运行过或用户数据已经被复制；但它们不应作为单库日常设置暴露。移除可见入口并增加路由守卫，保留历史字段、方法和旧数据，不做物理删除。

| 当前项目 | 处理 | 目标位置与条件 |
| --- | --- | --- |
| 本地 KeePass 数据库/默认库/多库登记管理 | 替换 | “当前数据库”：名称、位置、来源、访问能力、修复授权、辅助原生分组浏览及有效的数据库设置 |
| 创建/打开另一个库 | 收敛 | 开库/显式换库流程，先撤销旧授权；不在设置里把新库“导入并聚合” |
| 应用主密码、安全问题、忘记/重置应用密码 | 正常模式隐藏并守卫旧 route | “解锁与安全”；数据库密码/密钥文件变更指向 KDX-16 当前库凭据流程 |
| 全局指纹 bool | 替换实际语义 | 当前数据库的已登记/未登记/不可用/失效状态，不把旧设置 true 当作可开库 |
| 自动锁定、防截屏、剪贴板、主题、显示、自动填充/IME/Passkey | 保留 | 按现有功能适配活动库授权，不因精简而删除通用能力 |
| 迁移本地数据至 KeePass | 日常入口隐藏 | 首版无旧状态迁移；保留受限 legacy 代码与资料，另行授权才启用 |
| 去重、多目标/跨库操作 | 单库化或隔离 | 去重必须限当前库、受租约与事务保护；未适配前不宣称可用，不做跨库聚合 |
| 手动加密备份、恢复、逐次授权明文导出 | 保留并合并重复入口 | 统一 KDX-15 安全链，准确称“数据库密码/原密钥文件”，不含快捷开库材料 |
| 导入条目 | 有条件保留 | 与“打开 KDBX”区分；受支持格式导入当前可写库，经统一 writer，不回到 Room-only |
| 自动备份、后台复制、KeePass 远端实时同步、附近设备同步 | 继续禁用 | 入口、旧任务和运行边界都保持拦截，不恢复禁用后端 |
| 应用级 WebDAV/OneDrive 手动备份 | 单独核对并收敛 | 这是备份目标，不等于实时数据库同步；仅通过适配后的显式手动能力使用 |

`SyncBackupScreen.kt:178` 仍显示应用云备份入口，`:192` 附近有旧导入/导出。不能仅凭入口存在就断言自动任务仍运行：`WebDavBackupScreen.kt:524` 的自动备份 UI 已改为停用。应合并或守卫重复手动入口，确认不会进入旧明文中间文件/主密码流程；不能为简化设置而删除仍被手动备份用到的 provider 和依赖。

### 5.2 还有两处当前库定位错误

`SyncBackupScreen.kt:64–71` 在找不到 activeId 时 `?: databases.firstOrNull()`。改为“无活动库/登记失效”，禁用相关操作并引导开库/修复；绝不能把第一条历史登记当成当前备份或恢复目标。

同文件 `:87–88` 又用 INTERNAL/EXTERNAL 推导恢复目标只读。应由统一 capability 表达，不复制外部恒只读规则；但不能因此越过 `ActiveVaultBackupAdapters.kt:395` 当前内部恢复实现边界。未实现外部恢复时明确说明，或者以独立事务任务扩展后再启用。

### 5.3 设置搜索、深链与旧返回栈同步处理

- `SettingsScreen.kt:384`、`:453`、`:603` 无条件显示“主密码与锁定”；`MasterPasswordLockingSettingsScreen.kt:179–190` 仍提供安全问题和重置应用主密码，自动锁定本身（`:172`）应保留。
- `SettingsSearchCatalog.kt:32`、`:40–43`、`:79` 无条件索引旧主密码/安全问题/本地 KeePass 等项目；`SettingsSearchNavigation.kt:40–50` 直接按搜索结果 route 导航。
- `MainActivity.kt:3297` 附近还注册旧主密码设置、重置、安全问题 route。只删除卡片或搜索词，不能阻止旧保存返回栈/深链到达。

建议用一个稳定的单库模式策略和 `ActiveVaultUiCapabilities`（拟新增）生成卡片、设置 catalog 与允许动作，再对旧 route 做入口重定向。不能以 `state != Inactive` 作为唯一“是否单库模式”：冷启动、未开库和锁定也属于该模式。catalog 负责筛选条目，`SettingsSearchIndex` 保持通用排序；展示 capability 不代替核心授权。

### 5.4 身份验证调用必须同步迁移

| 残留调用 | 问题及修改 |
| --- | --- |
| `SettingsScreen.kt:1088–1110` 开发者验证、`:1395–1427` 清空数据 | 仍调用 `SecurityManager.verifyMasterPassword()`，部分逻辑受 `disablePasswordVerification` 绕过；替换为明确操作范围的当前库验证，不用关闭验证解决卡住 |
| `ui/password/PasswordListDialogs.kt:313`、`:387` | 批量/单项操作仍依赖旧应用密码；接入统一敏感动作验证，并确保所有写入走活动库事务 |
| `PasswordDetailScreen.kt:247` / `PasswordDetailDeleteModule.kt:54` | 已可注入验证函数，适合替换为当前库验证 seam，保留原 M3 交互 |
| `ExportDataScreen.kt:281–285` | `!isMasterPasswordSet() || verifyMasterPassword(...)` 不能沿用；新模式不设应用密码，不代表明文导出可以自动通过 |
| `ActiveVaultBackupAdapters.kt:163–196` | 此处同名 `verifyMasterPassword()` 已重新解码当前 KDBX，并非旧应用主密码，不能误删；但非空密码前置/`forPassword` 不完整支持仅密钥文件库，应推广为复合凭据 |

拟设 `ActiveVaultIdentityVerifier`，输入动作、当前库/会话/源修订及完整 KDBX 凭据，或符合新明确策略的敏感动作生物识别确认。输出只对当前动作与授权代次有效，不能是跨入口永久 true。快捷开库的凭据封装与“有效会话内身份确认”是两个能力，不能混成同一个全局 bool。

旧“清空全部数据”不应在单库模式继续执行含糊的全库删除。可先仅提供清理非秘密应用设置的明确动作；如要删除当前 KDBX 内容/文件，必须单独定义目标、风险确认、原生事务或 SAF 删除语义及备份提示，不能把清 Room 投影当作删除数据库成功。

### 5.5 建议的正常设置目录

```text
当前数据库
  当前文件、访问模式、原生分组辅助入口、可用数据库设置
  更改数据库凭据、修复文件授权、锁定、显式更换数据库
解锁与安全
  当前数据库指纹快捷开库、自动锁定、防截屏、剪贴板
手动备份与数据交换
  加密 KDBX 快照、显式恢复、逐次授权明文导出
  经适配的条目导入、手动备份目标
显示与体验 / 自动填充 / 输入法 / Passkey / 关于
  保留原通用设置，按当前库能力接线
```

## 6. 实施顺序与验收

### 6.1 可拆分的实施任务

| 顺序/优先级 | 任务 | 主要文件/接口 | 退出条件 |
| --- | --- | --- | --- |
| R0 / 前置 | 本轮需求及快捷开库例外记录 | Spec、Agent prompts、tracker 新增范围、新 ADR | 明确无应用主密码、默认可写但真实只读保留、原 UI 恢复、指纹材料/超时/撤销规则；不改历史验收结果 |
| R1 / P1 | 文件访问能力与原 URI 写入 | StartScreen、StartBridge、RegisteredSource、UriPermission、LocalKeePassViewModel、SyncBackupScreen | 同一库能力全链一致；可写 provider 真正保存，真只读可浏览、不可变更；无首个历史库 fallback |
| R2 / P1 | 恢复密码与密码库原表现 | PasswordTabPane、SimpleMainScreen、原卡片/分栏、活动库 read/presentation adapter | 两页职责不同，分类/搜索/详情/FAB/原设置生效；不恢复普通内容持久投影 |
| R3 / P1 | 恢复验证器表现与库存 | AuthenticatorTabPane、原 Totp 卡片、ContentReader/Index、owner adapter | 独立/登录所属 OTP 完整、Steam 正确、无错误去重、生成/复制可撤销 |
| R4 / P1，安全关卡 | 移除正常应用密码链并接指纹 | Start/Main/LockPolicy、数据库级 biometric 模块、系统请求与敏感验证 seam | 没有第二套日常密码；新指纹真实解码 KDBX；取消/换库/迟到结果/失效/请求隔离全部通过 |
| R5 / P1 | 设置、搜索和旧路由收口 | Settings、MasterPasswordLocking、SyncBackup、SearchCatalog/Navigation、Main routes | 无旧多库/主密码/内部 keyfile 副本日常入口；有效通用及手动能力保留，无过期搜索入口 |
| R6 / 发布前 | 行为、UI 与 Release 集成验收 | 目标单测、设备测试、虚构 KDBX、同版本 APK/mapping | 五项反馈逐项通过；全内容保护与禁用后端不回归，记录真实构建和设备证据 |

R1–R3 不必等待新增指纹密码学模块才开展；R0 和共同 state/event/capability 契约先确定。R4、R5 必须同步处理所有消费者，不能先交付一个看似可用但没有登记材料的指纹开关。每项修改范围限定后再实施，不借本轮恢复 UI 升级工具链、改 schema 或删除兼容代码。

### 6.2 行为验收矩阵（本次均未执行）

| 范围 | 测试输入/动作 | 必须观察到的结果 |
| --- | --- | --- |
| SAF 可写 | 用虚构库手动选可读写 URI，改字段、保存、强停重开 | 原 URI 文件确实改变、用完整凭据可重开且字段正确；重启后写权仍有效或明确重选 |
| 真只读 | 只读提供方、用户主动只读、写权撤销 | 显示准确原因；浏览/搜索/读取填充可用；创建/编辑/删除/导入/收藏/排序等持久写拒绝，源 hash 不变 |
| 提供方失败 | 只有流/临时读授权、输出失败/部分写、源外部变化、提交中死亡 | 不将可读误报缺失，不承诺持久授权；无假成功，不覆盖更新外部源；恢复状态与密文副本完整 |
| UI 对照 | 同一虚构库与基线界面人工/截图对照 | 密码、密码库、验证页各自保留原布局、卡片、搜索、分类、主题、偏好；不是两个标签同一列表 |
| 组与排序 | 同名组、嵌套组、组名含斜线、真实修改时间 | 以 UUID 正确定位，时间排序真实；不混入其他登记库或旧本地条目 |
| 多屏幕 | 手机/平板、横竖屏、大字体、TalkBack、键盘、返回 | 两套 Main 分支都覆盖；分栏、选择、FAB 和取消正常，输入不被遮挡 |
| OTP 集合 | 独立 TOTP、PASSWORD+OTP、各兼容字段格式 | 可见集合完整，同 owner 一条视图，不创建持久副本；编辑/移除 OTP 不删整个登录 |
| Steam 身份 | 两个同名不同 UUID、同 owner 多投影、Steam 专用账号 | 五字符码正确、原卡片恢复；只按可靠身份归一，不按标题/secret/生成码合并真实账号 |
| OTP 发布 | ticker、复制、显示/二维码进行中锁定或换库 | 旧代次无新发布，码与列表状态清理；只读不因复制产生写入，HOTP 不假造成功 |
| 新装认证 | 无应用主密码，密码库/组合凭据库/仅密钥文件库 | 可直接开库和进入原界面，无应用密码创建/忘记密码步骤；所有身份确认支持实际组合凭据 |
| 指纹生命周期 | 手输成功后显式登记、冷启动、超时、主动锁定、请求解锁 | 按新规格逐次认证并真实解码当前 KDBX；默认未登记不可指纹开库，系统请求不解锁 HOME |
| 指纹失败 | 未登记/弱认证/新增指纹/Keystore 失效/取消/文件丢失/迟到回调 | 安全失败并回退完整 KDBX 凭据；不使用旧 MDK、无认证兼容密钥或内部 keyfile 副本 |
| 凭据轮换 | 改 KDBX 密码/密钥文件、换库、普通保存 | 凭据变更撤销对应指纹登记；普通保存不靠旧源快照开库；旧库的迟到结果不进入新库 |
| 设置导航 | 卡片、搜索、旧深链、保存返回栈、通知入口 | 无日常应用主密码/安全问题/旧多库/内部密钥副本入口；无活动库不自动选第一条历史库 |
| 导出/备份 | 未设置应用密码、普通手动备份、设置恢复、云目标 | 明文导出仍逐次授权；备份不含密码/密钥文件/指纹开库材料，恢复后重新登记指纹；自动任务仍阻断 |
| 锁定落盘 | 打开全部三页、搜索/详情/复制后锁定并重启 | 新模式内容不落普通 Room/SavedState/日志/明文临时文件；以行为与落盘探针验证，非字符串阴性推断 |
| 全局回归 | 全部禁用后端、关联笔记、Room 历史结构 | 开关维持 false，无网络/JNI/后台同步复活，不删旧字段/实体/迁移，不清 boundNoteId，不删旧文件 |

### 6.3 后续代码实施时的验证命令

以下仅列为验收计划，不是本次已运行结果。目标类应随实际新增测试调整，保留现有行为用例，不以放宽源码 guard 代替新测试。

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx07.*' --console=plain
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx06b.*' --console=plain
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx08a.*' --console=plain
./gradlew testDebugUnitTest --console=plain
./gradlew assembleDebug --console=plain
```

新增测试至少覆盖统一访问能力、真实 SAF provider、原 UI Compose 状态、OTP owner、数据库级指纹凭据/失效/迟到结果、旧路由守卫和敏感动作验证。旧 `ActiveVaultStartIsolationTest` 仍断言 `requireWritePermission = false` 等实现细节；改造后应换成“可写采用实际授权、只读仍允许、无凭据持久化旁路”的行为断言，不能把删除断言当作通过。`ActiveVaultSessionCredentialGuardTest` 对 runtime 不持久化会话凭据的约束仍需保留；快捷开库登记只能存在于独立受保护模块及显式例外。

需要设备证据的部分包含 SAF 授权跨进程/重启、Keystore 和生物识别、锁屏、IME 独立进程、自动填充及实际页面。先按项目规范确认 Android CLI/同一 Linux ADB 工具链与可用设备；没有设备只报告未执行，不能把编译当成验收。测试只能使用虚构库和授权设备，不读用户真实秘密、不猜应用解锁密码、不清数据。

发布验收保留 APK、对应 Git SHA、签名、mapping 和日志；涉及 R8/ProGuard/资源压缩/ABI 修改时按规范执行 `./gradlew clean assembleRelease`，并实际安装该 Release 冷启动及核心流程测试。编译耗时、客户端断开、环境失败和应用失败分开记录。单纯文档变更无需伪造一次业务编译结果。

本文尚未实施以上修改，不将既有 KDX 完成状态或历史 Release 验收自动延伸为本轮 UI、指纹与 SAF 写入验收。

## 7. 外部参考

参考仅作设计输入，不复制 KeePassDX 的完整缓存或认证策略：

- Android 官方：`https://developer.android.com/training/data-storage/shared/documents-files?hl=en`，文件选择、实际授予的 URI 权限、持久化与提供方能力。
- Android 官方：`https://developer.android.com/identity/sign-in/biometric-auth`，认证约束密钥、`CryptoObject`、逐次认证及认证类型兼容性。
- KeePassDX 上游源码固定参考：`Kunzisoft/KeePassDX@25493ea30139adab14d937602f28d5243d3f9ecc`（提交时间 2026-10-17T20:26:21Z）。`app/src/main/java/com/kunzisoft/keepass/biometric/DeviceUnlockManager.kt` 的 `getSecretKey()` 附近、`initEncryptData()` / `initDecryptData()` / `decryptData()`，以及 `app/database/CipherDatabaseAction.kt` 的数据库 URI 绑定密文记录。上游支持的认证组合和超时不直接当成本项目已批准策略。

以上两个官方页面和该固定版本源码已在本次通过只读网络请求核对；不是对 KeePassDX 安装行为或 Monica 指纹实现的设备测试，也不据此声称两者安全策略等同。
