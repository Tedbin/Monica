# 单 KDBX：342fabc 后指纹登记与原界面恢复的二次修订方案

日期：2026-10-24。状态：代码审计与修改设计，尚未实施。

## 1. 范围与判定

本文只处理本轮四项反馈：指纹登记密码报错及缺少显隐按钮、密码库页未恢复原设计、密码详情仍为简化界面、密码/密码库搜索框不是原设计。

- 当前分支：`no-bitwarden`；审计 HEAD：`342fabcff7ab6e6c29bfef28440f92213e5a9a73`，即用户提供的 `342fabc`。
- 上轮修复前对照：`6d5e09abfe70a979c89986ee2b6a9c4a4621d738`；原产品界面对照：`da73ad9aae38df507e4ba5e86bd7e5f997654f38` 及当前保留的旧表现组件。
- 审计开始时工作区干净。本轮仅新增本文，不改业务代码、测试、schema、构建配置或 tracker，不提交。
- 依据：上一轮 `SINGLE_KDBX_UX_REGRESSION_REMEDIATION.zh-CN.md`、原单库规格、`CONTEXT.md`、ADR 0005/0006、本轮实际反馈。
- 方法：源码与 Git 历史静态对照，读取现有生成 DAO 作线程链路辅助证据。未执行构建、单测或设备复现，未读取用户 KDBX。不能将本文称为设备根因复现或修复验收。

下文代码简写相对 `app/src/main/java/takagi/ru/monica/`；行号固定于本次 HEAD。历史读取使用 `git show da73ad9:./app/...`，当前工作目录不等于 Git 根目录。

| 反馈 | 当前可证实的问题 | 修订目标 |
| --- | --- | --- |
| 指纹登记输入正确密码仍提示错误 | Compose 点击直接同步验证，沿途同步 Room 查询；异常被转成 null/false，统一显示“密码错误” | 后台验证完整凭据、类型化失败、主线程只渲染和启动 Prompt；登记绑定原验证上下文 |
| 没有显示密码按钮 | 登记对话框永久 `PasswordVisualTransformation()`，没有 trailingIcon 或 visibility 状态 | 原样保留 KDBX 输入字节语义的凭据框，加显隐、提交/忙碌/取消状态 |
| 密码库不符原设计 | 新建 `ActiveVaultOverviewPane` 的独立简化布局，不是原 `VaultV2Pane` 表现层的适配 | 抽取并复用原概览/列表/操作/布局，数据改接受保护活动库 |
| 详情简陋 | 仍调用 `ActiveVaultPasswordPane` 内私有 `ActiveVaultDetail` | 原详情表现组件及内容计划接入活动库 snapshot/action adapter |
| 两页搜索简陋 | 两处仍直接放普通 `OutlinedTextField`，未复用原 ExpressiveTopBar/搜索行为 | 使用同一原搜索表现组件与交互契约，不仅调整圆角/边框 |

核心结论：`342fabc` 增加了部分卡片和字段、拆分了概览标签、引入了指纹密文模块，但“恢复原表现层”尚未完整成立。新的概览页与旧切片详情/搜索仍然代替着原页面。下一轮不能再以“出现卡片、分类 chip、搜索框”作为恢复完成标准。

## 2. 指纹登记：验证逻辑与错误提示

### 2.1 登记时重输数据库密码是否合理

合理。启用快捷开库会新增可释放 KDBX 密码分量的设备端受保护记录，应在有效活动库会话内确认完整 KDBX 凭据，再通过强生物识别登记；不要求也不能恢复 Monica 应用主密码。问题不是“让用户输入数据库密码”本身，而是验证线程、失败归类、复合凭据和登记生命周期不完整。

### 2.2 正确密码被误报的高置信度调用链

1. `ui/screens/MasterPasswordLockingSettingsScreen.kt:235–243` 的 `TextButton.onClick` 直接调用 `ActiveVaultIdentityVerifier.verifyPassword(passwordForEnroll)`，没有协程或 dispatcher 切换。该 UI 回调运行在主线程。
2. `keepass/ActiveVaultIdentityVerifier.kt:20–24` 先判断会话，再同步调用 `ActiveVaultBackupBridge.verifyMasterPassword()`。
3. `keepass/ActiveVaultBackupAdapters.kt:167–170` 调用 `ActiveVaultRuntime.registeredDatabase()`；后者在 `ActiveVaultRuntime.kt:150–153` 委托 `ActiveVaultRegisteredDatabases.resolve()`。
4. `keepass/ActiveVaultRegisteredSource.kt:35–42` 在 `runCatching` 中执行 `localKeePassDatabaseDao().getAllDatabasesSync()`，并以 `.getOrNull() ?: return null` 吞掉查询失败。
5. `data/LocalKeePassDatabase.kt:296–297` 声明的是非 suspend 同步 Room 查询；`data/PasswordDatabase.kt:2483–2576` 的生产 builder 未启用 `allowMainThreadQueries()`。主线程查询违反 Room 的线程约束。
6. 注册源解析失败变成 false，UI 第 242 行不区分原因，统一显示 `kdx07_biometric_wrong_password`。这条路径可以在实际比较 KDBX 凭据之前结束，故该提示并不能证明用户密码错误。

现有 `app/build/generated/ksp/debug/java/.../LocalKeePassDatabaseDao_Impl.java:950` 也显示它直接走同步 `DBUtil.query`，没有自动切后台；生成代码只是辅助证据，不是权威源码，也不作为本轮重新编译产物。

**证据边界**：上述线程缺陷与错误折叠由静态链路可证；尚未采集本设备在这次点击时抛出的 Room 异常。后续用同一真实生产入口、生产 Room 配置和虚构库补回归测试，不能把所有错误都先验归咎于用户密码。

即使只修复同步 Room 查询，后续源文件读取、原密钥文件读取和 KDBX KDF/解码也不能留在 UI 线程；否则仍会卡顿、ANR 或在超时期间产生错误授权状态。

### 2.3 其它直接相关的登记缺口

- `MasterPasswordLockingSettingsScreen.kt:85` 在开始 Prompt 前又同步查数据库名称，同样会触发上述解析失败；名称应从已验证上下文/安全元数据状态获取。
- 第 216–230 行的密码框无显隐按钮。第 80 行的 `passwordForEnroll` 也未在取消、关闭对话框、Prompt 成功/失败等终态统一清空。
- 第 237 行的验证没有 `Verifying` 状态与防重入。单一 Boolean 无法区分错误凭据、库已锁定、原文件失权、密钥文件丢失、源变化、查询异常或资源不足。
- 当前 `forPassword()` 已在 `ActiveVaultRegisteredSource.kt:141–164` 支持仅密钥文件组合，本轮不能沿用旧报告中“先拒绝空密码”的历史判断。但仅密钥文件库不应被强制登记“空密码密文”；按 ADR 0006 保留原文件开库，显示相应能力说明。
- `VaultUnlockCoordinator.promptBiometricEnrollment()` 的成功回调（`:112–128`）直接把传入 password 写入登记，没有再次校验原会话、源身份、锁定世代及取消状态。把验证异步化后更需要关闭“验证 A、切到 B 或锁库后，迟到回调仍登记”的窗口。

### 2.4 建议的修改边界

禁止用 `allowMainThreadQueries()`、取消重新验证、比较输入与缓存密码、把所有失败当错密、或直接调用 `openRegisteredDatabase()` 替换当前会话来修复。

已有 `ActiveVaultRuntime.verifyRegisteredCredential()`（`:181`）和 `ActiveVaultAccessAuthority.verifyCredential()`（`:128`）提供非开库式真实验证：重解码当前源，解码后重验原会话，不撤销/替换会话、不顺带发放新授权。应优先评估复用该 seam，而不是另造 backup Boolean 校验链。

### 2.5 先建立可区分失败的异步验证 seam

建议将设置页登记逻辑移到专用 `VaultBiometricEnrollmentViewModel` / coordinator（拟新增），而不是让 Composable 负责查询、解码和持久化。可在共享身份模块内部增加 suspend 接口，并维持暂未迁移调用方的兼容，但禁止新的 UI 再调用同步 Boolean 方法。

```kotlin
// 设计草图：不是当前代码已经具有的接口。
sealed interface EnrollmentUiState {
    data object Idle : EnrollmentUiState
    data object EnteringCredential : EnrollmentUiState
    data object VerifyingCredential : EnrollmentUiState
    data class AwaitingBiometric(val requestId: String) : EnrollmentUiState
    data object SavingEnrollment : EnrollmentUiState
    data object Enrolled : EnrollmentUiState
    data class Failed(val reason: EnrollmentFailure) : EnrollmentUiState
}

// 内部请求绑定，不可伪造的 proof 应只由验证器签发并单次消费。
// 真正接口的可见性需与 ActiveVaultSession/internal 类型一致。
internal suspend fun verifyForEnrollment(
    expected: EnrollmentContext,
    credential: ActiveVaultCredential,
): EnrollmentVerificationResult
```

`EnrollmentContext` 至少包含 requestId、databaseId、sessionId、sourceId/规范化源 URI 绑定、sourceRevision、lockGeneration 和取消/消费状态；不得包含普通持久化的明文密码。当前会话的 `sourceId` 是登记身份而非 URI 本身，需显式校验登记行是否仍指向原源，不能仅比较数据库 ID。

具体执行顺序：

1. 用户打开对话框时捕获当前活动库上下文；没有活动库、已过期或当前模式不支持登记则显示相应说明。用强生物识别 provider 的实际能力，不依赖旧全局 `biometricEnabled` 或弱认证警告后继续。
2. 点击确认后进入 Verifying，禁用重复确认/开关，保持对话框可见并显示进度。通过 `viewModelScope` 启动任务，数据库/文件读取放 `Dispatchers.IO`，KDF/解码放明确的后台执行环境；不在主线程 `.get()`/`runBlocking` 等待。
3. 在后台解析原登记和原密钥文件，构建完整 `ActiveVaultCredential`。通过 `verifyRegisteredCredential(expected.databaseId, credential)` 真实验证；在调用前后比对完整 expected 上下文，不能只靠 databaseId 的相同推断还是原会话。
4. authority 的 Verified 结果只是对验证瞬时会话有效，不是登记永久许可。派生一个短期、一次性、用途为 `BIOMETRIC_ENROLLMENT` 的 proof，回主线程启动 `BiometricPrompt`。
5. Prompt 成功时确认 crypto 对象属于同一次请求，后台完成密文封装/保存；在最终持久化点再次校验取消状态、会话/源身份与世代。锁库、切库、凭据变更、源修订改变均应拒绝本次登记并提示重新开始。检查与提交须在同一协调边界，不能只是无保护的两个 if。
6. 只有存储成功且上下文仍成立才发布 Enrolled 和成功提示。IO 失败、取消或迟到结果都不把开关显示为成功；终态释放凭据、关闭未使用 cipher、清理该次临时 key/proof。

普通业务保存改变 sourceRevision 后，可要求进行中的登记重新验证；**已经登记**的绑定不能简单固定文件 hash 导致每次普通保存失效。其后开库仍真实解码最新 KDBX。进行中 proof 的修订一致性与长期登记的源/凭据代次绑定是两个层次。

`runCatching` 不应把 `CancellationException` 当作错误密码；结构化并发取消应继续传播，最终发布仍需世代校验。不能在后台加载完整凭据后仅靠协程取消来保证迟到回调不提交。

### 2.6 错误类型与用户文案

| 真实失败 | 页面行为 | 不应采用的行为 |
| --- | --- | --- |
| KDBX 解码明确拒绝完整凭据 | “数据库凭据不匹配，请核对密码及密钥文件” | 所有 false 一律显示“密码错误” |
| 原数据库缺失/读取失权 | “数据库文件不可访问”，提供修复授权 | 要用户反复重输密码 |
| 原密钥文件缺失/失权 | “请重新选择原密钥文件” | 用内部副本/旧缓存补齐 |
| 会话锁定/过期 | 清空输入、返回开库或显示需重新解锁 | 继续使用之前验证结果登记 |
| 源变化/换库/凭据变化 | 终止本次登记，要求重新确认当前库 | 将旧密码封装给新上下文 |
| 查询/IO/KDF 资源异常 | 本地化“验证暂时失败”，可重试；诊断仅记无秘密的阶段和错误分类 | 显示原异常路径或伪装错密 |
| 指纹不可用/用户取消 | 保持未启用，回到合适的输入/设置状态 | 触发旧应用密码、设备免认证密钥或弱认证回退 |
| Keystore 或持久化失败 | 明确未启用，不发布成功 | 保存失败仍开关为 true |

诊断信息可记录请求阶段（REGISTERED_SOURCE、KEY_FILE、KDBX_DECODE、PROMPT、ENROLLMENT_COMMIT）和受控错误类别，不记录密码、原密钥字节、密文、条目或用户私有 URI/路径。需要异常堆栈时先脱敏，不通过日志泄露用户数据。

### 2.7 密码显隐：复用视觉，不复用输入过滤

登记弹窗应增加独立 `passwordVisible` 状态和显隐图标，默认隐藏，支持 TalkBack 的“显示数据库密码/隐藏数据库密码”，切换时保留光标与文本。密码框 enabled、confirm enabled、IME Done 都应与 Verifying/Saving 状态一致。退出输入、取消/成功、锁定、切库和页面释放时清理输入并恢复隐藏；不写 `rememberSaveable`、SavedState、偏好或日志。

**不能直接把现有 `MasterPasswordTextField` 原封不动搬入来完成显隐。** 它虽然有 `visible` / `onVisibilityChange` / `showVisibilityToggle`（`ui/components/MasterPasswordTextField.kt:27–43`），但第 54–55 行调用 `MasterPasswordPolicy.transformInput()`；`security/MasterPasswordPolicy.kt:11–15` 会过滤 ISO control 字符。KDBX 复合凭据不属于 Monica 应用主密码格式，输入必须原样传递，不能 trim、过滤、Unicode 归一化或加应用密码长度要求。

建议从原组件抽出纯显示的 `CredentialPasswordTextField` / `KdbxPasswordTextField`，保留原形状、图标、IME 与无障碍，直接调用 `onValueChange(raw)`。旧应用密码组件继续使用自身 policy，不为迁移新字段而改变旧兼容语义。

若原开库/创建流程也曾套用旧过滤，应对“实际输入字节”作专项回归：比较传入解码器的凭据，而不是比较肉眼看到的文本。新登记输入必须与真正打开该数据库时使用的原始密码一致，不能以 UI 名称或框内显示判断。

### 2.8 与这次修复直接相连的登记绑定缺口

当前 `VaultBiometricEnrollmentStore.kt:6–11` 只存 databaseId、alias、IV、密文和时间，没有 ADR 0006 要求的源 URI 绑定；provider 的 `completeEnrollment()`（`:42–59`）也不接验证 proof。这不等同于已证明可以越权打开其他数据库——恢复密码后仍应真实解码——但确实不能支撑“只登记刚刚验证的当前库”的产品与安全承诺。

在新的登记协调器接线时，应一并把源绑定、记录版本/凭据登记代次与 proof 消费接入 store/provider，而不是只把 UI 查询包到 IO 后宣称完整。源绑定可作为 AEAD AAD 等受认证上下文，具体编码及兼容按既有密码学规范评审，不自行设计新算法。旧缺少绑定的记录按明确版本策略标为需要重登记，不删除 KDBX 或旧业务数据。

provider 当前 `prepareEnrollmentCryptoObject()`（`:35–38`）先删除固定 alias。重试/取消不应损坏本来有效的登记；建议每次尝试使用独立 pending alias，在验证和持久化提交成功后切换，取消只清理本次材料。不能把“永久关闭指纹”的撤销与“本次提示取消”混作同一动作；若要调整 ADR 0006 对取消/回退的既定条款，应显式记录，不在本修复里悄悄改变策略。

## 3. 密码库、详情与搜索的恢复边界

恢复的是 `da73ad9` 的原产品视觉与交互，不是“风格类似”的第四套简易 UI。原单库授权、UUID 路由、只读、锁定撤销和不持久化普通内容投影的边界全部保留；不能直接退回旧 Repository/MDK/Room 查询。

### 3.1 三个页面为何仍然简陋

| 范围 | `342fabc` 的实际正式路径 | 原设计仍存在的位置 | 判定 |
| --- | --- | --- | --- |
| 密码库标签 | `ui/SimpleMainScreen.kt:2008–2041` 在非 Inactive 状态提前进入 `ActiveVaultOverviewPane` 并 return | 后面的 `VaultV2TabPane` / `VaultV2Pane`；`VaultV2Pane.kt:3365` 概览分支 | 不是主题/颜色问题，而是整页绕过原表现层 |
| 密码详情 | `keepass/ActiveVaultPasswordPane.kt:137–145` 调用私有 `ActiveVaultDetail`；主体在 `:395–524` | `ui/screens/PasswordDetailScreen.kt:170` 及其内容组件 | 当前提交没有恢复详情主体；其 diff 主要是分组 chip 和列表卡片参数 |
| 密码搜索 | `ActiveVaultPasswordPane.kt:247–256` 直接放常驻 `OutlinedTextField` | `PasswordListContent` → `PasswordListTopSection` → `ExpressiveTopBar` | 没有走原搜索组件及展开/收起行为 |
| 密码库搜索 | `ActiveVaultOverviewPane.kt:168–178` 自建另一个常驻输入框 | 概览的 `VaultOverviewScreen.kt:150`，以及普通列表的 `VaultV2Pane.kt:3427` | 原概览搜索与普通列表搜索都没有恢复 |

`ActiveVaultOverviewPane.kt` 是本提交新增的独立 417 行页面：`:137–178` 自建顶部 Row 和搜索框，`:182–283` 用类型及路径字符串 chip 筛选，`:301–417` 自建通用条目卡片。原页面的模块排序/折叠、卡包堆叠、选择态、分层列表、搜索结果和详情容器并不在这条路径中。

`SimpleMainScreen.kt:2020–2037` 还把概览点击转为切换底部标签：密码转 Passwords、TOTP 转 Authenticator、笔记转 CardWallet，其它类型落入密码详情。恢复时要把“打开内容”与“切换首页标签”拆开，不能把所有未知类型当密码打开。

### 3.2 密码库：恢复原概览及其内部列表两层

原路径是：

```text
VaultV2TabPane                       原小屏/宽屏容器
  └─ VaultV2Pane
       ├─ showOverview → VaultOverviewContent → VaultOverviewScreen
       └─ 全部/类型/文件夹列表 → ExpressiveTopBar + VaultV2List
```

**不能直接把整个旧容器接回活动库。** `VaultOverviewContent.kt:62–68` 会读取 `PasswordDatabase`、旧 usage manager、旧密码 quick-access 和 Room trash count；后续还包含旧多来源投影。`VaultOverviewScreen` 本身也接收旧实体列表及 `SecurityManager`，`:92–98` 将搜索词等放入 `rememberSaveable`。这些都需要提纯，不是“传入 Active 数据”就自然安全。

建议修改：

1. `ActiveVaultOverviewPane` 只保留 Inactive/Locked/Active 状态门与适配职责；Active 分支改为调用提纯后的原概览 renderer，不继续给新简易页加卡片。
2. 从 `VaultOverviewScreen` 提取只依赖展示输入、配置、能力和回调的内容。名称可为 `VaultOverviewContentSurface`（拟新增）；legacy 容器和 active 容器共用它，避免复制一整套再逐渐偏离。去除 renderer 内 DAO、解密和旧来源判断。
3. 为当前 lease 生成 `ActiveVaultOverviewSnapshotAdapter`（拟新增）。可以复用 `VaultOverviewSnapshot` 形状或增加 presentation DTO，但不得为了适配旧 `VaultV2Item` 而先写 Room 行、分配正 Long ID 或重新加密到 MDK。
4. 提取普通 `VaultV2List` / `VaultV2ItemCard` 的展示层，并恢复原全部/类型/文件夹列表、排序、选择与显示设置。概览首页和普通列表分别验收，不能只恢复其中一个默认模式。
5. 恢复 `VaultV2TabPane` 的小屏进入/返回与宽屏列表—详情布局。用显式 `ActiveVaultContentId` / `uiKey + kind` 路由到当前库对应详情，保留来源页、筛选和滚动；不再隐式跳底部标签。未支持的内容类型应明确不可操作，不可错误路由到密码详情。

原模块定义位于 `data/VaultOverviewConfig.kt:10–11`，逐项适配如下：

| 原模块 | 当前库数据与适配要求 |
| --- | --- |
| CARDS | 保留 `VaultOverviewCards.kt` 的原卡片、堆叠浏览和选中效果；内容从当前会话解析，不用旧 `SecurityManager` 解旧实体 |
| RECENT / ITEMS | 保留最近/常用模块的布局与真实语义；时间不等于访问频率，不可用创建时间冒充最近访问；会话内统计或经策略允许的 opaque 元数据需明确区分 |
| FAVORITES | 当前 KDBX 收藏标记与原收藏交互；写操作走现有 KDBX writer，只读禁写，不留下看似可用但无回调的收藏按钮 |
| TYPES | 当前库真实类型计数，点击打开原类型列表；不能将所有安全条目当密码 |
| FOLDERS | 当前 KDBX group UUID、父子关系、真实数量；`groupPath` 只作显示，不能作唯一身份 |
| DATABASES | 保留适用的模块视觉，语义收敛为当前数据库/显式切库，不恢复旧多库聚合或已禁用来源 |
| ARCHIVE / TRASH | 接当前 KDBX 对应受保护读写路径；没有实现时明确不可用/不展示，并列为待补功能，不接 Room 全局垃圾箱或显示虚构零值 |

可复用锚点：`VaultOverviewScreen.kt:242–350` 模块框架，`:402` 条目行、`:454` 文件夹行、`:473` 来源行、`:512` 起的定制面板；`VaultOverviewCards.kt:59/98/141` 卡片构建/模块/堆叠浏览；`VaultOverviewTypeGrid.kt`、`VaultOverviewSearch.kt`、`VaultOverviewPageMotion.kt`、`VaultOverviewSelectionState.kt`。

保留原模块排序、隐藏、折叠等纯显示配置。旧 pin/usage 的 ID 语义不能直接套到 active handle；若持久化，必须仅使用政策允许的 opaque 当前库身份。不得将标题、路径、搜索词或条目内容作为配置存入 Room/DataStore/SavedState。无对应当前库能力的模块不能靠默认空集合宣称恢复完成。

### 3.3 详情：提取原表现层，而不是直接调用旧 Screen

当前 `ActiveVaultDetail` 只有普通标题/编辑/删除、凭据卡片、备注、嵌入内容和自定义字段，缺少原详情布局与内容编排。`PasswordDetailScreen.kt` 相对 `da73ad9` 仍保留原实现，但直接接回有两类错误：

- 它的签名和内部读取依赖 `PasswordViewModel`、Room、附件 DAO 和旧 backend 状态（`:170–217`），不是纯展示函数。
- `ui/password/PasswordDetailSnapshot.kt:68` 明确拒绝 `passwordId <= 0`；`keepass/ActiveVaultHomeRead.kt:33–50` 明确 active handle 是负值且不是 Room ID。把负 handle 传入原 `observe()` 会 NotFound；改成正值、取绝对值或暂写 Room 都是错误修复。

建议形成：

```text
ActiveVaultPasswordReadViewModel
  └─ active detail adapter：当前 ref + lease/generation + 完整展示快照
       └─ 原 PasswordDetailContent/Surface（从旧 Screen 提取，拟新增）
            ├─ 原内容计划/section 顺序
            ├─ 原 Scaffold / 标题 / 操作区 / 卡片
            └─ ActiveVaultDetailActions：读、复制、编辑、删除等显式回调
```

`PasswordDetailContentPlan.kt:36–76` 提供 data-only 输入，`:152` 的 build 可复用内容排序和能力策略；它**不是**原 screen 已完全统一使用的 renderer。实施中既要抽布局，也要接计划；仅调用 build 或新画几个相同标题的 Card 不算恢复。

| 原布局/组件 | 当前文件定位 | active 接线要求 |
| --- | --- | --- |
| Scaffold / TopAppBar / ActionStrip | `PasswordDetailScreen.kt:516–591` | 原导航、收藏/编辑/删除、更多菜单与自适应布局；操作目标为当前 ref，非旧 Room Long ID |
| HeaderSection / PasswordDetailIcon | `:1642 / :1738`，主体 `:768` 起 | 标题、原图标/模板头和 AppSettings；不要硬编码显示策略 |
| ProjectCredentialDetailCard | `:3031`，主体 `:794` 起 | 仅当前 KDBX 的相应内容；不合并旧库/Room replica |
| BasicInfoCard / PasswordListCard | `:2161 / :3081` | 原账号/密码组、显隐、复制与验证交互；内部副作用提成回调 |
| WebsiteCard | `:1838` | 多网站及原网址卡片布局；点击外跳时复核有效会话 |
| PasswordAuthenticatorCard | 主体 `:899–903` | 当前条目真实 OTP，沿用 ownership 去重，不额外生成独立 Steam 副本 |
| 内容块 / 嵌入备注 / 嵌入钱包 | 主体 `:890–912 / :963–967` | 原富内容设计，数据走活动库 reader，不恢复密码关联独立笔记 |
| CustomFieldsCard / NotesCard | `:2773 / :2657` | 原受保护字段、显隐、复制及 Markdown/富内容，不能用 InfoField 明文平铺 |
| SecurityAnalysis / StorageInfoCard / TimeInfoCard | `:1889 / :1996 / :2121` | 真实当前库分析、当前位置与时间；不读旧副本或用当前时间填缺失值 |
| PasswordHistorySection | 主体 `:1068–1083` | 当前 KDBX 历史；未支持需显式标注，不能伪造空历史宣称完成 |
| 附件区 | 原详情及 `ActiveVaultAttachment*` | 复用原视觉与 lease-bound 流；禁止为显示而恢复旧附件 DAO 或明文临时缓存 |

支持哪些 section 必须来自明确 capability，不可把所有功能 flag 置 false 躲避恢复。关联笔记、Bitwarden/MDBX、远端同步仍按分支开关关闭；独立备注、条目备注和嵌入备注不混写、不清空 `boundNoteId`。只读禁写不禁合法读取/复制；不可写的操作隐藏或禁用并解释，最后执行点仍拒绝写。

### 3.4 数据适配不能靠填默认值蒙混通过

`ActiveVaultEntry`（`ActiveVaultAccess.kt:145`）当前已有 URL、附件元数据、创建/修改时间、自定义图标 UUID；索引行（`ActiveVaultContentReadModel.kt:117`）已有收藏与 OTP 可用信息。这些不再属于“完全未提供”的字段，应实际接入原组件。

但现有扁平映射仍有需要补齐的契约：

- group 只带 path，缺 group UUID/父子结构。扩展当前会话的 group 描述，不从旧缓存猜分组，不用同名字符串合并。
- `customFields: Map<String, String>` 丢失字段受保护属性，mapper（`ActiveVaultAccess.kt:282` 起）只保留 `value.content`。应在受保护详情适配中保留字段类型/保护标记，不在列表索引塞入字段值。
- 当前 Entry 没有完整历史等原详情数据。按 section 补 lease-bound 读取，不一次把所有历史秘密放进首页 StateFlow。缺失的原数据需给“未知/不可用”，不能显示 1970 年、现在时间或假历史。
- 从 `PasswordDetailContentPlan` 复用的输入还要求非空 `storageInfo`；必须包含真实当前位置。临时创建 display-only 旧 DTO 时，禁止其 ID 进入任何 DAO，renderer 也不得按 ID 自行读取。
- 列表可用字段与详情秘密分开。所有含内容的快照只活在有效会话内；锁定、超时、切库及后台撤销后清理搜索、选中、详情、展开字段、弹窗和在途结果。Compose 离开并不等于副作用自动失效，复制/揭示/TOTP/附件输出最终执行点还需复核 lease/generation。

恢复列表卡片时也要移除 `ActiveVaultPasswordPane.kt:317–324` 的硬编码偏好和空动作：`iconCardsEnabled = true` 应尊重原设置，收藏不能永远 null，长按不能永远 `{}`。不能只恢复顶部后继续留下原卡片功能的空壳。

### 3.5 搜索：恢复三个入口的原组件与完整状态行为

精确复用路径：

| 入口 | 原调用链 | 应保留的差异 |
| --- | --- | --- |
| 密码标签 | `ui/password/PasswordListContent.kt:1787` → `PasswordListTopSection.kt:85/214` → `ui/components/ExpressiveTopBar.kt:75` | 密码过滤 pill、原顶部操作、显示/排序选项、密码范围结果 |
| 密码库概览 | `VaultOverviewScreen.kt:150` → ExpressiveTopBar；`:219` → `VaultOverviewSearchResults` | 全类型概览结果、模块/详情/选择态协同，不降级成只搜密码 |
| 密码库内部普通列表 | `VaultV2Pane.kt:3427` → ExpressiveTopBar，配合原列表 | 当前类型/文件夹范围、原列表筛选、返回概览与滚动 |

`PasswordListTopSection.kt` 的 package 仍为 `takagi.ru.monica.ui`，不是按目录推测的包名；本仓库没有可直接使用的 `PasswordListTopBar.kt`。其完整签名仍依赖旧多后端 VM，因此要抽纯显示 top section/actions/filter slots，不能把整个旧容器连回来。

`ExpressiveTopBar` 本身可复用，参数包含 query/expanded/change、navigation、actions、pill bounds 与 `searchBackEnabled`。必须保留：

1. 原胶囊收起/展开、搜索按钮及 pull-to-search，不再常驻另一个 `OutlinedTextField`；详情/堆叠/多选时按原规则抑制下拉触发。
2. 原光标与 IME composition 同步、中英文输入、焦点与键盘遮挡处理，不在重组中重置 TextFieldValue。
3. 返回优先级：详情/多选由各自状态处理；搜索内先收键盘，再退出搜索；退出清 query/focus。沿用组件的实际处理与 `searchBackEnabled`，不能让多个 BackHandler 抢事件。
4. 每页保留各自的会话内查询与滚动，跨页不串词；过滤结果与 count 来自当前库/当前范围。不存在的查询不回退旧 Room。
5. 新 active state holder 用 `remember(sessionIdentity/generation)` 或等价可撤销内存状态。不能直接搬原 screen 的 `rememberSaveable` 搜索词/选中条目，也不能把含内容的导航状态写入 SavedStateHandle。
6. 共用原主题、动态色、字体、间距、图标、圆角、转场与无障碍；窄屏/宽屏、大字体和 reduced motion 按原设置工作，不新建另一套视觉系统。

## 4. 文件级修改与验收计划

本文的最终修改清单与逐项验收以本轮四个反馈为边界，不将前一提交自述的编译/测试通过当作本轮指纹成功或视觉恢复证据。

### 4.1 文件与职责清单

以下新增类/文件名是建议，不表示当前已经存在；旧 schema、实体、迁移、禁用后端桩均不删。

| 文件/模块 | 需要修改的职责 |
| --- | --- |
| `ui/screens/MasterPasswordLockingSettingsScreen.kt` | 移除同步查询/验证；收集登记状态，增加显隐、进度、取消及准确错误，避免重复提交；成功状态按当前库登记记录刷新 |
| `keepass/ActiveVaultIdentityVerifier.kt` / `ActiveVaultRegisteredSource.kt` | 提供后台、类型化的当前库验证/源解析入口；旧 Boolean 兼容调用与新 UI 隔离，不吞异常伪装错密 |
| `keepass/ActiveVaultRuntime.kt` / `ActiveVaultAccessAuthority.kt` | 复用 `verifyRegisteredCredential` / `verifyCredential`；如需扩展，补用途 proof 与提交检查 seam，不用 open 替代验证，不改变现有系统请求授权 |
| `keepass/biometric/` + 拟新增 enrollment ViewModel/coordinator | 请求上下文、单次 proof、强 Prompt、pending alias、持久化提交/取消、源绑定与版本策略；兼容已有记录的重登记提示 |
| `ui/components/MasterPasswordTextField.kt` + 拟新增 KDBX 凭据输入表现组件 | 抽显隐视觉；KDBX 输入原样传递，旧应用密码 policy 保留在旧组件中 |
| `keepass/ActiveVaultAccess.kt` / `ActiveVaultContentReadModel.kt` / reader | 只补当前库所需分组结构、受保护字段语义和详情 capabilities；秘密不进入索引或普通持久化投影 |
| `keepass/ActiveVaultOverviewPane.kt` | 删除其 Active 分支的独立替代布局，改为状态门 + 原概览/列表表现层适配；旧数据结构不作物理删除 |
| `ui/vaultv2/VaultOverviewScreen.kt` / Cards / Search / VaultV2Pane | 提纯原模块、搜索、普通列表和操作 callback，剥离 Room/旧解密依赖，共享同一个原 renderer |
| `ui/SimpleMainScreen.kt` / `VaultV2TabPane.kt` | 接 active 概览与详情容器；移除点击即切底部标签和未知类型转密码详情的接线 |
| `ui/screens/PasswordDetailScreen.kt` / `ui/password/PasswordDetailContentPlan.kt` | 提取共享原详情 Surface/内容 renderer；复用 section 策略，内部读取/副作用留给各自 adapter |
| `keepass/ActiveVaultPasswordPane.kt` / `ActiveVaultPasswordReadViewModel.kt` | 简易 ActiveVaultDetail 替换为原 renderer + active snapshot/actions；恢复列表偏好、长按/收藏、原搜索 |
| `ui/password/PasswordListTopSection.kt` / `ui/components/ExpressiveTopBar.kt` | 抽可复用纯展示组合，尽量不改已验证的 Expressive 光标/返回算法；保留现有 legacy 调用兼容 |
| `app/src/test/` / `app/src/androidTest/` | 补真实登记入口、active adapter/导航、原组件非空内容及截图回归，不只做源码字符串匹配 |

### 4.2 实施顺序与分段退出条件

1. **先补红灯回归，再修指纹链路**：虚构 KDBX + 真实登记入口覆盖“正确凭据仍报错”；保留生产 Room 的主线程限制，测出实际调度与错误类别。随后接异步状态机、原样密码框及显隐。退出：正确/错误/IO/锁定不再混淆，UI 不阻塞。
2. **补登记提交的绑定与取消**：测试验证后锁库/切库、源变化、Prompt 取消、迟到成功、并发尝试、保存失败。退出：失败不标成功，不将旧上下文密文登记到新库；持久化与撤销遵守 ADR 0006。
3. **恢复原概览和搜索共同表现层**：先提纯 renderer，再接当前库 adapter；保留概览与内部列表两层以及原布局配置。退出：真实 active 入口渲染原模块、原搜索和正确类型导航，不再走简易页。
4. **恢复原详情与全部入口**：提取原 Surface/section/action，补缺失 reader 数据，替换 ActiveVaultDetail。退出：非空内容 fixture 的支持 section 完整展示，列表/概览/搜索/文件夹入口均正确，窄/宽屏返回不跳错标签。
5. **统一行为与视觉验收**：完成下面的矩阵、定向单测、编译和设备对比；每项标通过/失败/未执行。存在必须展示的 section 缺失或设备证据缺口时只标待验证，不能标“恢复完成”。

第 1–2 步涉及安全核心，不能只由 UI 任务修改一个 Boolean 解决。单库规格/ADR 对元数据或取消策略存在冲突时，先记录明确决策，不为恢复外观降低保护要求。

### 4.3 指纹与输入回归矩阵

| 场景 | 必须观察到的结果 |
| --- | --- |
| 已用完整凭据打开库，正确密码登记 | 真实 KDBX 验证成功，强 Prompt 成功且保存成功才显示已启用；冷启动/锁定后可恢复密码并再次真实解码 |
| 错误密码 / 错误密钥文件 | 凭据不匹配，不创建有效登记；修正输入可重试 |
| 数据库或原密钥文件失权/缺失 | 显示文件访问/密钥文件修复提示，不伪装成密码错误，不读内部副本 |
| 仅密码 / 密码+密钥文件 / 仅密钥文件 | 前两者验证完整组合且仅封装密码分量；后者不要求登记空密码，说明模式能力 |
| 密码显隐与原始输入 | 默认隐藏，按钮可访问，切换不丢文本/光标；Unicode、空白、特殊字符原样传入，与实际开库凭据一致，不套应用密码 policy |
| 重复确认、慢 KDF、取消/关闭页面 | 有进度、无主线程 KDF/同步 DAO，无重复 Prompt；终态解除引用并恢复隐藏，不写 SavedState/日志 |
| 验证中/Prompt 中/保存前锁库、切库、改源 | 后续结果被拒绝；旧 proof 不可复用，不残留对新上下文有效的登记 |
| Prompt 取消/错误、设备弱认证、Keystore 失效 | 按 ADR 0006 拒绝或撤销并提供完整数据库凭据入口，不回退应用主密码或免认证密钥 |
| pending key 保存失败/重试、已有记录 | 失败不标成功，临时材料能清理；明确区分取消尝试与 ADR 要求的撤销，不留下不可读但显示已启用的旧记录 |
| 旧无源绑定记录、同 ID 更换源 | 按版本策略要求重登记；源绑定不能仅靠 databaseId；普通成功保存不应使长期登记每次失效 |

补充：既有 `ActiveVaultFailure` 可覆盖 Locked/Expired/SourceChanged/InvalidCredential 等，但源解析目前会丢失异常，KDF/资源异常等也需要编排层受控映射。新增 `EnrollmentFailure` 不等于底层已经拥有完整诊断；`CorruptedSource` 不得直接翻译成“密码错误”。JVM String 无法保证原地擦除，清理应表述为解除引用和尽量缩短生命周期，可擦除字节副本在 finally 清理，不作不可证明的内存零化承诺。

### 4.4 原设计与 active 接线验收矩阵

| 范围 | 必须覆盖的内容与通过标准 |
| --- | --- |
| 视觉基线 | 同一脱敏虚构 KDBX 内容、主题、字号、显示设置、概览配置和屏幕尺寸，对照 `da73ad9` 原设计截图；允许单库/禁用能力的明确差异，不允许整体布局被替换 |
| 密码库概览 | 非空 fixture 含密码、OTP、卡片、收藏、嵌套分组；支持模块的数据/计数真实、原卡片/堆叠/类型网格/定制面板出现；隐藏、排序、折叠和固定生效 |
| 概览内部列表 | 全部、类型、同名不同组、嵌套组及重命名场景；按 UUID 保持身份；列表原样式、操作和返回概览正确 |
| 密码详情 | 账号、多个网站、密码组、受保护自定义字段、普通备注、嵌入备注/钱包、OTP、附件、历史、位置、真实时间与对应模板；支持的原 section 不缺失，不能只测标题或空条目 |
| 详情入口 | 密码列表、概览项、概览搜索结果、文件夹列表；手机单栏/平板双栏；返回保留原页和滚动，不意外切底部标签，不把非密码类型送入密码详情 |
| 搜索 | 按钮/下拉触发、原胶囊展开收起、中英文 IME/光标、第一次返回收键盘/后续关搜索、清空、详情/多选优先级、不同范围结果；锁定/切库清除查询及结果 |
| 偏好与无障碍 | 列表原卡片/图标开关、长按/收藏、动态色/深浅主题、reduced motion、小屏/大字号/TalkBack；无硬编码中文新 chip 或空回调装饰按钮 |
| 安全与只读 | 锁定后数量/摘要/详情/搜索结果不可见，迟到回调不能复制/揭示旧内容；只读拒绝所有持久化变更，写失败不宣称成功且不回退 Room |

截图/布局树验收只使用虚构数据。若设备防截屏导致黑屏，先按项目可观测性规则处理；没有设备、未知解锁凭据或未完成截图比对时明确标记缺口，不以源码有组件名代替视觉证据。

### 4.5 现有测试为何没挡住本次回归

- `app/src/test/java/takagi/ru/monica/keepass/biometric/VaultBiometricEnrollmentStoreTest.kt` 只验证偏好记录存取/删除，使用任意测试密文，没有覆盖设置页点击 → 生产 Room → 真实 KDBX 验证 → Prompt → 登记提交，所以无法发现主线程错误被折叠为 false。
- `SingleKdbxRouteGuardTest` 的源码字符串断言不能证明正式 active 分支渲染原组件，更不能证明详情内容和视觉一致。
- 原 `VaultOverviewScreenTest`、`PasswordDetailM3eTest` 和 Expressive 系列测试即使通过，也可能只覆盖仍保留但被 active 路由绕过的旧组件。新测试必须从 active 容器或真实导航入口启动。
- 主线程回归不能使用 `allowMainThreadQueries()` 的测试数据库掩盖；单元级假 verifier 也不能代替一次带生产 Room 线程限制和真实虚构 KDBX 的集成场景。Prompt 可用受控平台适配做竞态测试，硬件 crypto 另做设备验收。

建议复用并扩展的现有测试：

- 单测：`PasswordDetailContentPlanTest`、`PasswordDetailSnapshotModuleTest`、`PasswordDetailDeleteModuleTest`、`VaultOverviewProjectionTest`、`VaultOverviewSelectionStateTest`、`VaultOverviewKeePassFolderTest`、`VaultOverviewConfigTest`、`ExpressiveTopBarCursorRegressionTest`、`ExpressiveTopBarKeyboardRegressionGuardTest`。
- Compose/设备：`VaultOverviewScreenTest`、`VaultOverviewMainActivityTest`、`VaultOverviewPaneTest`、`PasswordDetailM3eTest`、`ExpressiveTopBarSearchDismissalTest`、`PullToSearchInteractionTest`；补 active fixture、非空模块、真实入口和锁定后清空断言。
- 拟新增：enrollment coordinator 的调度/类型错误/取消/提交竞态测试，生产登记入口集成测试，active overview/detail adapter 与导航测试，四项反馈的截图对比证据。

以下仅为**实施后的建议命令，本轮未执行**；新增测试名待实现后补入精确选择器：

```bash
./gradlew compileDebugKotlin --console=plain
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.biometric.*'
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.ui.password.*' --tests 'takagi.ru.monica.ui.vaultv2.*' --tests 'takagi.ru.monica.ui.components.ExpressiveTopBar*'
./gradlew assembleDebug
# 连接并确认测试设备后，运行目标 androidTest 和虚构数据 UI/截图流程。
# 如包含 Release/R8/ProGuard 变更，另按项目规则 clean assembleRelease、签名及设备验证。
```

### 4.6 本轮交付状态

- 已完成：四项反馈的源码/Git 对照、主线程错误折叠链路、原组件精确定位、文件级修订与验收方案。
- 仅新增本文；未实施 Kotlin/资源/测试修改，未变更 tracker，未提交。
- 未执行：构建、单测、真实点击复现、设备指纹/Keystore 验证和视觉截图对比。不能据此宣布问题已修复。
