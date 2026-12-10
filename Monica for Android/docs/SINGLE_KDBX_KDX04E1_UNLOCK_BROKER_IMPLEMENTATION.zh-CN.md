# 单 KDBX 直接解锁：KDX-04-E-1 正式开库入口、解锁 Broker 与 IME PASSWORDS 租约迁移实现记录

状态：已实现并通过 Debug 编译、54 个 KDX-04 JVM 用例与 10 个新增设备用例。记录时 OTP/卡包尚未迁移；后续 [KDX-04-E-2](SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md) 已完成 AUTHENTICATORS 与 DOCUMENTS 面板迁移。KDX-04 父任务保持 `进行中`；G1 不能判定通过。
日期：2026-10-21。
前置：[KDX-04-D 实现](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)、[KDX-04-E IME 迁移设计](SINGLE_KDBX_KDX04E_IME_MIGRATION_DESIGN.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。
基线：`8811259c`（`no-bitwarden`，执行时 HEAD）。

## 1. 授权与范围

本轮按用户授权实现 KDX-04-E-1：

- 主进程唯一运行时上的正式 KDBX 开库入口，仅接受已登记、可读取的本地 KeePass 数据库与显式凭据；失败返回稳定原因，不回退 Room 成功。
- 非导出的主进程 `ActiveVaultUnlockBroker`：`:ime` 显式绑定请求，Binder 真实 UID/PID + `/proc/<pid>/cmdline` 严格校验 `packageName:ime`；服务端一次性 requestId；主进程解锁 Activity；验证成功后一次性 grant 仅经 oneway Binder 回调交付。
- 真实 `MonicaInputMethodService` 的 PASSWORDS 面板迁移到 grant + `IActiveVaultReader` 租约：列表/搜索只用元数据，密码与自定义字段仅在显式填充时读取；主进程死亡、Binder 断开、`onNullBinding`、锁屏、租约过期均清空缓存并回到待解锁。
- AUTHENTICATORS 与 DOCUMENTS 保持旧路径可编译、可运行，并明确标记未迁移；旧解锁标记不得映射为新授权。

本轮明确不做：OTP/卡包迁移（KDX-04-E 因此不能收口）、KDX-05/KDX-06、正式业务写入、KDBX 写入提交、Release/R8、混淆 mapping、Room schema/数据库版本/共享 DAO 语义变更、Gradle 与 `FeatureFlags` 变更。未创建提交、未推送。

## 2. 交付文件

### 2.1 生产（新增）

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRegisteredSource.kt`：登记库解析、本地源可读性校验、密码/密钥文件凭据构造。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockBrokerState.kt`：与 Android 无关的请求状态机（一次性 ID、单调用者单请求、TTL、容量上限）。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockBroker.kt`：主进程 Broker 适配器，回调注册、死亡通知、grant 签发与清理。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockBrokerService.kt`：同 UID、非导出服务；调用者校验与 Activity 启动。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockActivity.kt`：主进程用户在场解锁界面（密码/生物识别、取消）。
- `app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt`：`:ime` 侧 Broker + Reader 客户端，秘密按需读取。
- `app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseState.kt`：代次化租约快照缓存。
- `app/src/main/aidl/takagi/ru/monica/keepass/IActiveVaultUnlockBroker.aidl`
- `app/src/main/aidl/takagi/ru/monica/keepass/IActiveVaultUnlockCallback.aidl`（`oneway`）

### 2.2 生产（修改）

- `app/src/main/AndroidManifest.xml`：新增非导出 `ActiveVaultUnlockBrokerService` 与 `ActiveVaultUnlockActivity`（透明主题、`excludeFromRecents`、`noHistory`、独立 taskAffinity）。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt`：`registeredDatabase()`、唯一正式入口 `openRegisteredDatabase()`、按 UID/PID 撤销 grant。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultGrantStore.kt`：`revokeFor(uid, pid)`。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt`：新增 `TooManyRequests`、`UnlockDenied`、`UnlockTimeout`、`UnlockCancelled`。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt`：IME 租约存活时，后台 `timeout == 0` 的即时撤销改为持有到租约自身 TTL（见 §6 风险）。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultIpcProtocol.kt`：新增 unlock 错误码、数据库字段与错误映射。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultReaderService.kt`：IME 租约签发成功后通知 Broker，解除 Activity 的等待。
- `app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt`：PASSWORDS 租约化、解锁界面状态机、释放与清理。
- `app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodUi.kt`：`passwordVaultUnlocked` 独立授权位、按条目 UUID 观察自定义字段、按需秘密操作。
- `app/src/main/java/takagi/ru/monica/ime/MonicaImeVaultState.kt`：按面板判定授权与搜索入口。

### 2.3 仅 Debug 的验收客户端

- `app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt`：新增 Broker 绑定、请求、取消与回调记录命令，仅用于 Broker 机制测试；最终 PASSWORDS 验收由真实 IME 服务完成。

### 2.4 测试与文档

- `app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04eBrokerStateTest.kt`（9 例）
- `app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04eImeLeaseStateTest.kt`（6 例）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04eUnlockBrokerDeviceTest.kt`（7 例）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04eDeviceSupport.kt`
- `app/src/androidTest/java/takagi/ru/monica/ime/Kdx04eRealImePasswordDeviceTest.kt`（3 例）
- `app/src/androidTest/java/takagi/ru/monica/ime/MonicaImeUiTest.kt`（适配自定义字段观察签名）
- 本文件与实现 tracker。

## 3. 正式主进程开库入口

### 3.1 登记库解析

`ActiveVaultRegisteredDatabases.resolve(application, databaseId)` 只读取 Room 中的 KeePass 登记行，并验证：

- `id > 0` 且行存在；
- 非远端来源（远端同步保持关闭，远端行没有本地可读保证）；
- `INTERNAL` 路径规范化后必须位于 `filesDir` 内且是文件；
- 外部路径仅接受 `content` / `file` scheme，并通过 `ContentResolver` 实际打开验证可读；
- 源为只读，并提供字节读取与 SHA-256 修订探针。

登记不是授权：解析成功只证明“这个库可以被打开”，不会创建会话或租约。

### 3.2 唯一开库入口

`ActiveVaultRuntime.openRegisteredDatabase(databaseId, credential)` 是正式入口：

1. 重新解析登记库（不信任调用方传入的路径）；
2. 构造 `ActiveVaultOpenRequest(source, credential)`；
3. 交给 `ActiveVaultAccessAuthority.open()`；
4. 失败原样返回稳定 `ActiveVaultFailure`，不存在 Room 条目回退或伪造成功。

解锁 Activity 只使用该入口。成功开库后才调用 `completeGranted` 签发 grant；失败只显示错误，不产生 grant、租约或缓存列表。

### 3.3 用户在场

`ActiveVaultUnlockActivity` 支持：

- 主密码（`MasterPasswordPolicy` 非空校验）；
- 已配置密钥文件时组合密码 + 密钥文件；
- 生物识别解锁（仅在可用且已登记时）；存储秘密经 `SecurityManager` 解密；
- 取消/返回/`onStop`/`onDestroy` 未完成时统一 `UnlockCancelled`。

密码错误时停留原界面可重试，不签发 grant。

## 4. 解锁 Broker

### 4.1 服务与调用者校验

`ActiveVaultUnlockBrokerService` 在 Manifest 中 `exported="false"`、无 Intent Filter，只能显式绑定。每次请求从 Binder 读取真实身份：

- `Binder.getCallingUid()` 必须等于本应用 UID；
- `Binder.getCallingPid()` 必须大于 0 且不等于服务进程；
- `/proc/<pid>/cmdline`（失败回退 `ActivityManager.runningAppProcesses`）必须严格等于 `"<packageName>:ime"`；
- 协议版本、purpose（仅 `IME`）、`databaseId > 0`、非空回调缺一不可。

主进程自身、其他应用、其他内部进程、伪造 PID 或自报身份都会被拒绝；服务从不采信 Intent/Bundle 中的 PID、UID 或 requestId。

### 4.2 请求与 grant

- requestId 由主进程 `SecureRandom` 生成 16 字节十六进制；客户端不能提交或选择。
- 每个调用者（UID+PID）最多一个待处理请求；全局待处理上限 8；请求 TTL 60 秒。
- 回调必须成功 `linkToDeath`，否则请求立即作废并返回 `CALLER_REJECTED`。
- Activity 通过 `peek` 非消耗读取请求；超时/失效时 Broker 主动关闭并回调 `UNLOCK_TIMEOUT`。
- 只有 Activity 完成用户在场验证并成功开库后，Broker 才调用 `issueGrant`：绑定真实调用者 PID、`IME` purpose、60 秒 TTL。
- grant 仅通过注册的 oneway callback 交付；服务回复与 Activity result 均不含 grant、密码、密钥或 KDBX 内容。
- 重放 grant 或第二次兑换返回 `GRANT_INVALID`；重复完成请求不可能成功，因为 requestId 在 `take` 时已永久烧毁。

### 4.3 取消、死亡与超时

- 显式 `cancel`、Activity 取消、请求超时、调用者死亡、服务解绑/销毁都会关闭待处理请求。
- 回调只交付一次：`grantDelivered` 之后不再发送取消；未交付 grant 的关闭动作发送 `UNLOCK_CANCELLED` / `UNLOCK_TIMEOUT`。
- 调用者死亡触发 `linkToDeath`：撤销该 UID/PID 的全部 grant，释放租约等待者。
- grant 交付后保留 65 秒（请求 TTL + 5 秒）用于 IME 兑换租约；到期撤销该调用者 grant。
- 进程重启后 Broker 状态为空，不读取持久化数据恢复请求或 grant，天然 fail-closed。

### 4.4 与 Reader 的衔接

Activity 签发 grant 后不立即结束，而是等待 Reader 为 IME 铸造租约（最多 3 秒兜底）。Reader 在 `requestLease` 成功且 purpose 为 `IME` 时调用 `ActiveVaultUnlockBroker.onLeaseGranted(uid, pid)`，Broker 解除等待并回收请求注册，Activity 随后 `finish()`。这样可以避免“最后一个前台 Activity 退到后台”在解锁完成瞬间撤销刚签发的租约。

## 5. IME PASSWORDS 迁移

### 5.1 授权来源

`MonicaImeUiState.passwordVaultUnlocked` 与旧 `unlocked` 分离：

- PASSWORDS 只认活跃租约快照与 `passwordVaultUnlocked`；
- AUTHENTICATORS / DOCUMENTS 继续使用旧 `unlocked`；
- 旧 `SessionManager` / `SecondarySessionManager`、Room 密码行、本进程生物识别结果都不能授权 PASSWORDS；
- 搜索入口按当前面板授权判定，未授权面板不能进入搜索编辑。

### 5.2 握手与读取

`ImeVaultLeaseClient` 的流程：

1. 绑定 `ActiveVaultUnlockBrokerService`，提交 `IME` + databaseId；
2. 解锁 Activity 完成用户在场后，通过 oneway 回调收到 grant；
3. 绑定 `ActiveVaultReaderService`，以 grant 兑换租约（附 `Binder` 死亡令牌）；
4. 仅调用 `list` 获取元数据并发布快照；随后解绑 Broker；
5. 用户显式填充密码/用户名/URL/TOTP/自定义字段时，才调用 `detail(entryUuid)` 读取秘密。

列表快照不含密码、备注或自定义字段值；UI 用 `secretsOnDemand` 决定是否显示密码类操作。

### 5.3 缓存失效

以下情况全部清空快照并回到“需要解锁”：

- `ACTION_SCREEN_OFF`；
- 面板切换到 KEYBOARD/GENERATOR/其他面板（保留面板语义除外）；
- 输入视图隐藏后 500ms 宽限期结束；
- 租约 TTL 到期（客户端定时器 + 读取时二次判定）；
- `onServiceDisconnected`、`onBindingDied`、`onNullBinding`；
- 主进程死亡/服务销毁（Binder 断开）；
- 解锁返回后 10 秒内未恢复 PASSWORDS 面板；
- IME 服务销毁、切换目标应用。

`ImeVaultLeaseState` 使用代次：锁定、断连或换库后，迟到的异步结果不能重新发布旧快照。租约过期后即使没有新的读取，快照也会在读取时失效。

### 5.4 解锁界面与编辑器状态

解锁 Activity 会短暂成为前台编辑器，导致 IME 触发 `onStartInputView` / `onFinishInputView`。状态机显式区分：

- `unlockSurface`：解锁 Activity 自己的密码输入框，不取消待处理请求；
- `returnToOriginWhileUnlocking`：请求仍在等待，返回原应用时恢复加载态；
- `passwordPanelRestorePending`：租约已签发但面板尚未恢复，10 秒超时后释放租约；
- `holdPasswordPanel`：不因编辑器切换而释放租约。

### 5.5 旧面板边界

`refreshVaultEntries()` 在 PASSWORDS 分支提前转入 `refreshPasswordVaultEntries()`；AUTHENTICATORS 与 DOCUMENTS 继续走原有 Room/旧会话路径。这些面板没有迁移到租约授权，也不会把旧解锁状态映射成 PASSWORDS 授权。OTP 与卡包迁移留待后续检查点。

## 6. 风险与明确例外

- **后台超时为 0 的 IME 例外**：解锁 Activity 是主进程 UI，覆盖在别的应用之上；若严格按 `timeout == 0` 立即撤销，Activity 刚结束就会杀掉 IME 刚兑换的租约。E-1 当时仅在存在活跃 IME 租约时，把后台截止时间推迟到 `min(IME 租约到期, 会话到期)`；租约仍受 60 秒 TTL 限制。**该例外已被 KDX-04-E-3 收敛**：当前仅在 `fromVaultUnlockActivity == true` 时评估 IME 租约，MainActivity 等其他 Activity 退后台在 0 分钟时立即撤销（见 [E-3 §3.1](SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md)）。
- **CharArray 清零未重构**：主密码在 Activity、凭据对象与 IME 显式填充路径中以 `String` 短暂存在；本轮未做 `CharArray` 零化重构，作为已知内存残留风险保留。
- **Room 只存登记与元数据**：PASSWORDS 列表来自租约快照；Room 仅用于数据库登记、数据库选项与应用设置。
- **远端同步保持关闭**：登记解析拒绝远端行；未开启或修改 KeePass 远程同步、Bitwarden、MDBX、附近设备同步。

## 7. 验证证据

### 7.1 构建

| 命令 | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin :app:assembleDebugAndroidTest --console=plain` | BUILD SUCCESSFUL，13 秒，退出状态 0；仅既有弃用警告 |
| `./gradlew :app:assembleDebug --console=plain` | BUILD SUCCESSFUL，10 秒，退出状态 0 |
| 产物 | `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102112-16.APK`；`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

### 7.2 JVM 用例

命令：`./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --console=plain`，BUILD SUCCESSFUL，10 秒，退出状态 0。

| 测试类 | 用例数 | 结果 |
| --- | --- | --- |
| `ActiveVaultAccessAuthorityTest` | 19 | 通过 |
| `ActiveVaultGrantStoreTest` | 6 | 通过 |
| `ActiveVaultLifecycleProviderTest` | 5 | 通过 |
| `ActiveVaultLifecycleTest` | 7 | 通过 |
| `ActiveVaultProcessIdentityTest` | 2 | 通过 |
| `Kdx04eBrokerStateTest` | 9 | 通过 |
| `Kdx04eImeLeaseStateTest` | 6 | 通过 |
| 合计 | **54** | failures=0、errors=0、skipped=0 |

新增覆盖：非法调用者/库 ID 在签发前拒绝；单调用者单请求；`peek` 不消耗；到点即过期；`take` 烧毁 ID；取消只移除匹配调用者；过期释放调用者槽位；待处理容量与 TTL 上限；随机请求 ID 不重复；grant 对 UID/PID/purpose 一次性；旧会话不授权 PASSWORDS；旧面板保持自身授权；快照代次拒绝迟到发布；释放清空元数据；读取时强制过期；条目与自定义字段 ID 稳定。

### 7.3 设备用例

设备：`emulator-5554`，`sdk_gphone16k_x86_64`，Android API 37，ABI x86_64；应用 UID 10239。

安装：主 APK 与测试 APK 均 `adb install -r` 成功。

| 类 | 结果 | 时间 | 命令退出状态 |
| --- | --- | --- | --- |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` | `OK (3 tests)` | 55.156 秒 | 0 |
| `takagi.ru.monica.keepass.kdx04.Kdx04eUnlockBrokerDeviceTest` | `OK (7 tests)` | 119.936 秒 | 0 |

最后复跑时间戳：真实 IME 类 START `2026-10-21 04:10:23` / END `04:11:20`；Broker 类 START `04:11:22` / END `04:13:24`。

Broker 类 7 例：

1. 错误 purpose 与未知数据库在用户在场之前被拒绝。
2. 伪造 PID/身份被忽略；grant 绑定真实 `:ime` PID；按真实条目读取秘密；grant 重放返回 `GRANT_INVALID`；完成租约后回到无编辑器窗口。
3. 验证前取消：只交付一次 `UNLOCK_CANCELLED` 回调，调用者槽位释放，可再次请求。
4. 错误主密码不签发 grant；修正密码后仍可完成解锁。
5. 待处理期间调用者进程死亡：请求关闭，旧 PID 不能完成；新 `:ime` 进程可重新请求。
6. 旧 `SessionManager`/`SecondarySessionManager` 解锁标记既不签发 grant，也不授权 IME Reader。
7. 已签发租约到期后迟到读取 fail-closed。

真实 IME 类 3 例：

1. 启用并聚焦真实 IME，PASSWORDS 经 Broker → 主进程 Activity → 主密码 → Binder 回调 → 租约 → 列表/搜索/详情；密码只在显式填充时提交到输入框。
2. 旧会话标记不能让真实 PASSWORDS 面板显示租约列表。
3. 面板切换与 `KEYCODE_SLEEP` 都会清空已授权缓存；重新请求仍需解锁。

设备日志证据（过滤 `ActiveVaultUnlockBroker`/`MonicaIME`/`AndroidRuntime`）：Broker 接受请求的记录均为 `uid=10239` 且 PID 为真实 `:ime` 进程（如 24576、26081）；调用者死亡时输出 `caller died; pending request closed`；取消场景输出 `PASSWORDS unlock failed: code=19`；无 `AndroidRuntime` 致命异常。

### 7.4 验收项映射

| 验收场景 | 证据 |
| --- | --- |
| 真实 IME 启用/聚焦，PASSWORDS 全链路 | 真实 IME 用例 1 |
| 解锁 → 主进程 Activity → 主密码 → Binder 回调 | Broker 用例 2/4、真实 IME 用例 1 |
| 列表/搜索/详情 | 真实 IME 用例 1 |
| 取消 | Broker 用例 3、真实 IME 用例 3 |
| 验证失败可重试 | Broker 用例 4 |
| 错误 purpose | Broker 用例 1 |
| grant 重放 | Broker 用例 2 |
| 伪造 PID/身份 | Broker 用例 2 |
| 租约过期 | Broker 用例 7 |
| `KEYCODE_SLEEP` / 亮屏 | 真实 IME 用例 3 |
| `:ime` 进程死亡/重启 | Broker 用例 5 |
| 锁屏/亮屏清除缓存 | 真实 IME 用例 3 |
| 旧标记不得授权 KDBX | Broker 用例 6、真实 IME 用例 2 |
| 主进程死亡而 `:ime` 存活 | 未在设备执行（见 §8）；由 Binder 断开清理与 JVM 状态用例间接覆盖 |
| 最近任务滑除 | 未在设备执行（见 §8） |

## 8. 未覆盖与限制

- **KDX-04-E 未完成**：OTP 与卡包尚未迁移到租约读取；本轮只迁移 PASSWORDS。
- **主进程死亡而 `:ime` 存活**：instrumentation 运行在主进程，直接杀死主进程会同时终止测试；本轮未设计独立的外部驱动。生产路径已实现 `onServiceDisconnected` / `onBindingDied` / `onNullBinding` / `linkToDeath` 清理，并由 `Kdx04eImeLeaseStateTest` 验证释放与迟到结果拒绝，但没有端到端设备证据。
- **生物识别**：模拟器未登记生物特征，`startBiometric()` 分支只经过编译与代码审查，未做设备验收。
- **最近任务滑除**：解锁 Activity 为 `excludeFromRecents`，本轮没有执行真实 MainActivity 滑除；主任务移除仍沿用 KDX-04-D 的运行时钩子证据。
- **CharArray 清零**：未重构，见 §6。
- **环境波动**：早期设备运行出现过模拟器 `android.hardwar` 反复 `Fatal signal 6`、NFC 进程死亡与 IME show 请求取消；重启模拟器并将测试隔离（HOME、KEYCODE_SLEEP/WAKEUP、IME 禁用/重启用、面板锁定、转换期延迟回退点击）后，最终两次设备类复跑均干净通过。这些归类为环境失败，不是产品断言失败。
- **Release/R8**：未执行 `assembleRelease`、混淆 mapping 或真机 Release 验收；模拟器 Debug 通过不构成 Release 通过。
- **未开始**：KDX-05、KDX-06、正式业务写入、KDBX 提交、正式 UI/导航扩展。

## 9. 工作区与 Git 状态

- 未修改 Gradle、Room schema、数据库版本、共享 DAO 语义或 `FeatureFlags`。
- 未修改或启用 Bitwarden、MDBX、附近设备同步、KeePass 远程同步。
- 仅使用 KDX-02 虚构夹具；未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容。
- 未创建提交、未推送、未发布 Issue、未安装新依赖、未启动子 agent。
- KDX-04 父任务保持 `进行中`；KDX-04-E 保持未完成；G1 不能判定通过。

## 10. 下一检查点

需用户另行授权后推进：

1. OTP/卡包迁移与 KDX-04-E 收口验收。
2. 主进程死亡而 `:ime` 存活的独立驱动验收（非 instrumentation 主进程内 kill）。
3. 真实生物识别与真实最近任务滑除。
4. 密码 `CharArray` 生命周期治理。
5. Release/R8 与 mapping 验收。
6. KDX-05/KDX-06 与正式业务写入。
