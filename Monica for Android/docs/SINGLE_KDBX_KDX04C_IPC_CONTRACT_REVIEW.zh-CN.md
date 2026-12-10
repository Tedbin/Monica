# 单 KDBX 直接解锁：KDX-04-C 正式 IPC 契约评审

状态：已实施；正式 AIDL、非导出生产服务与调试 `:ime` 客户端已落地，设备证据见 [KDX-04-D 实现记录](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)。KDX-04 父任务保持 `进行中`。
日期：2026-10-21。
前置：[KDX-04-A 实现](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)、[KDX-04-B 实现](SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md)、[KDX-04-C 生命周期接线设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

## 1. 结论摘要

1. **生产 IPC 采用同 UID、`exported=false`、无 Intent Filter 的显式绑定 AIDL 服务**，服务只作为主进程授权对象的窄只读门面，不持有第二份授权、不开库、不写入。
2. **拒绝把 04-B 测试 provider 或测试 agent 晋升为生产 IPC**。其导出模型、调用者校验方向、客户端提供请求 ID、测试门闩和原始 `Bundle` 协议都不满足生产要求。
3. **授权只存在于主进程内存**。`:ime` 等进程只能通过租约读取，不能读取 `SessionManager` 旧状态、SharedPreferences、广播或持久化令牌来获得授权。
4. **同 UID 不是安全隔离边界**。IPC 的价值是进程内存隔离、生命周期正确性、最小权限和可审计性，不是防御已攻陷的同 UID 代码；若要求后者，必须先完成存储迁移，不能靠新增 IPC 达成。
5. **正式实现需要修改生产 Manifest（新增服务）并新增 AIDL**，当前授权不允许，必须另行批准。本评审不产生任何生产 IPC 代码。

## 2. 现有进程与 IPC 事实

### 2.1 进程拓扑

- `MonicaApplication.onCreate` 在所有应用进程中执行，包括 `android:process=":ime"`（`MonicaApplication.kt:44`）。任何在主进程限定之外创建授权对象的接线都会产生第二份空授权。
- `:ime` 进程：`MonicaInputMethodService`（`AndroidManifest.xml:454-467`）、`ImeBiometricAuthActivity`（`:469-477`）、`ImeUnlockActivity`（`:479-487`）。
- 主进程：Autofill 服务（`AndroidManifest.xml:286-297`，`exported=false`）、Credential Provider 服务（`:300-314`，`exported=true`，受系统权限约束）、`MainActivity`、正式授权对象预期归属。
- 当前唯一的应用内跨进程业务面是 IME 进程。Autofill/Credential Provider 没有独立 `android:process`，与主进程同进程。

### 2.2 IME 当前如何获得数据

- `MonicaInputMethodService.onCreate` 直接 `PasswordDatabase.getDatabase(applicationContext)`（`MonicaInputMethodService.kt:175`），并在本进程内查询 Room。
- 解锁状态来自本进程的 `SessionManager.isUnlocked` 与 `SecondarySessionManager.isUnlocked`（`MonicaInputMethodService.kt:208-224`）。
- IME 解锁结果通过本进程内广播 `ACTION_IME_BIOMETRIC_RESULT` 传递（`MonicaInputMethodService.kt:86,122-187`），该广播不是主库授权。
- `SessionManager` 是进程内 `StateFlow` 加 SharedPreferences（`SessionManager.kt:100-138`），新进程固定先 `markLocked()`（`:125-131`）。它不是跨进程授权通道。
- IME 现有模型可在不触碰主应用会话的情况下完成本进程验证，这符合“系统请求不得解锁主应用”的既有方向；但它读的是旧 Room 投影，不是新的活动 KDBX 授权。

### 2.3 现有 AIDL 先例

- `app/build.gradle:167` 已启用 `aidl true`。
- 现有 AIDL 使用显式事务号、`Bundle` 入参与 `destroy() = 16777114`（`IMonicaDefaultManager.aidl`、`IMonicaClipboardPolicy.aidl`）。事务号与销毁约定可作为新接口的最低兼容基线，但**不应照搬无类型 `Bundle` 作为秘密载荷格式**。
- 现有 AIDL 实现面向 Shizuku 用户服务，不是本应用内同 UID 绑定服务，不能直接作为安全边界样板。

### 2.4 现有灭屏与授权信号

- `AutofillSessionGrants.initialize` 已在 Application 上下文注册 `ACTION_SCREEN_OFF`，使用 `RECEIVER_NOT_EXPORTED`，并清除 grant/请求（`AutofillSessionGrantStore.kt:118-138`）。
- 该模型被注释明确为“进程内自动填充授权，绝不解锁主应用或 IME 会话”（`AutofillSessionGrantStore.kt:113`），与新授权对象是两套独立状态。
- 新增屏幕状态接收器必须避免与现有接收器重复注册或语义冲突；但不能复用广播作为跨进程授权来源。

## 3. 信任模型

### 3.1 边界定义

| 调用方 | 关系 | 默认结论 |
| --- | --- | --- |
| 主进程内组件（Autofill/Credential Provider/Activity） | 同进程 | 可走进程内窄接口；仍不得直接持有授权对象 |
| `:ime` | 同 UID、不同进程 | 唯一需要生产 IPC 的内部调用方；必须显式绑定并逐调用校验 |
| 其他应用 | 不同 UID | 一律拒绝；当前没有任何外部调用方被授权 |
| 系统（Autofill/Credential 框架） | 通过主进程服务间接进入 | 不直接接触新 IPC；仍受“不得解锁主应用”约束 |
| 测试 APK | 不同 UID（当前测试环境） | 仅测试 provider；不得作为生产调用方模型 |

### 3.2 同 UID 的边界含义

- 同 UID 进程可以读取同一份私有数据、绑定非导出组件；因此 IPC 不能防御“应用自身被完全攻陷”。
- IPC 仍然必要，因为：
  - 授权对象只应存在于主进程内存，`:ime` 崩溃或重启不得复制、持久化或恢复它；
  - IME 的后台/系统触发路径不应默认获得库内容，必须每次显式请求；
  - 生命周期撤销（锁屏、任务移除、进程重启）必须在主进程唯一裁决；
  - 调用面可审计、可限流、可版本化，避免 IME 直接依赖 Room/KDBX 内部结构。
- 任何把同 UID 视为敌对进程的设计都必须先完成存储隔离和进程拆分，不能通过在本 IPC 上叠加字符串校验实现。

## 4. 生产契约要求

### 4.1 传输与组件

- 新增主进程 `Service`，`android:exported="false"`，**不声明 Intent Filter**，仅允许显式 `Intent(context, Service::class.java)` 绑定。
- 不新增 `android:permission`，除非未来出现跨 UID 调用方；当前 `exported=false` 已把外部应用排除。若未来需要外部调用，必须使用 `signature` 级权限并重新评审，不能复用本契约。
- 服务必须运行在主进程：声明中不得设置 `android:process`；`onCreate` 中校验当前进程名等于 `packageName`，否则 `stopSelf()` 并从 `onBind` 返回 `null`。
- 服务不得成为授权所有者：授权对象由主进程运行时单例持有，服务只是门面。服务销毁/重建不得清空或重建授权。
- 绑定方（`:ime`）使用 Application 上下文；`onServiceDisconnected`、`onBindingDied`、`onNullBinding` 一律视为授权不可用：立即清除本地缓存、关闭敏感 UI、失败关闭，不做自动静默重试风暴。

### 4.2 调用者解析

- 只接受 `Binder.getCallingUid()` 与 `Binder.getCallingPid()`，**不得接受载荷中自报的 UID/PID/进程名/组件名**。
- 要求 `callingUid == Process.myUid()`；不同 UID 一律拒绝并记录。
- 要求 `callingPid` 属于本应用允许的进程集合（当前仅 `:ime`）。校验方式：
  - API 28+ 读取 `/proc/<pid>/cmdline` 或等价的本应用进程枚举；
  - API 26–27 使用 `/proc/<pid>/cmdline`（同 UID 可读）；
  - 校验失败、读取失败或 PID 已消失时 fail closed，不缓存“已验证 PID”跨调用永久信任。
- PID 会复用，不得把 PID 当作秘密或长期身份。每次事务重新解析；握手阶段建立的客户端记录必须绑定 `IBinder` 死亡通知，死亡即注销。
- 04-B 测试 agent 因测试 APK 是不同 UID 而**拒绝同 UID 调用**（`Kdx04bMainProcessAgent.verifyCaller`）；生产逻辑方向相反：**只接受同 UID**。该差异必须在实现时显式测试，不能复制粘贴。

### 4.3 授权证明与用户在场

- `ActiveVaultCaller` 的 `callerId`/`component` 是自报字符串，不是授权证明。生产 IPC 不得仅凭一个自报调用者标识发放租约。
- 推荐租约请求必须携带一次性 `grantHandle`：
  - 由调用进程完成显式用户验证（`BiometricPrompt`/PIN）后，向主进程申请；
  - 绑定 `callingUid`、`callingPid`、用途（`AUTOFILL`/`IME`）与短 TTL（建议 ≤ 60 秒）；
  - 单次使用；过期、用途不符、PID 变化、锁屏、任务移除、进程重启均作废；
  - 不得持久化到 SharedPreferences、磁盘、`onSaveInstanceState` 或日志。
- `grantHandle` 不改变“系统请求不得解锁主应用”：发放租约不得调用 `SessionManager.markUnlocked`、不得启动主界面、不得改变主会话 UI 状态。
- 如果未来由主进程 Activity 统一完成生物识别，则 `grantHandle` 由该 Activity 签发；如果由 `:ime` 本地完成，主进程只能信任同 UID 声明。两种方案的安全含义不同，需要用户确认；本评审不替用户选定。

### 4.4 请求 ID 与租约 ID

- **请求 ID 由服务端生成**（`SecureRandom`，至少 128 bit），客户端不得提供。04-B 的客户端提供 `requestId` 仅用于测试“非复用”语义，不能作为生产契约。
- 租约 ID 同样由服务端生成、不可猜测、不可复用；不得包含时间戳明文、PID、用途或任何秘密。
- 请求 ID 与租约 ID 仅在授权对象生命周期内有效；进程死亡即全部失效，不做持久化恢复。
- 服务端维护有界登记：
  - 已完成/已取消租约保留到其 TTL 结束或固定上限（建议 256 条，按最旧淘汰）；
  - 淘汰只影响诊断/重复查询的返回分类，不得让已失效 ID 重新变为有效；
  - 请求 ID 不复用通过随机性 + 绑定租约实现，不依赖无限增长的集合。
- 同一租约的 `complete`/`cancel` 幂等：重复调用返回同一终态，不改变会话或其他租约。

### 4.5 租约生命周期

- 租约 TTL 取 `min(会话剩余时间, 单次请求 TTL)`；进入后台后若存在后台截止时间，再取 `min(..., 后台截止时间)`。
- `Expired` 只终止该租约，不自动终止整个会话；后台超时则使会话 `Expired`，所有租约终态为 `Expired`。
- 锁屏、主任务移除、进程重启、主动锁定：立即 `Locked`，撤销会话与全部租约。
- 换库/重开：旧会话、旧租约、旧 `grantHandle` 全部失效。
- 源修订变化：返回 `SourceChanged`，不得返回旧修订内容。
- 任何失败都不得返回部分内容；失败回复不得包含条目字段、路径、口令或内部异常消息。

### 4.6 读取与发布

- 读取必须沿用 04-A 的两阶段校验：构建结果后在发布前再次校验会话、租约、修订、锁世代。
- Binder 回复就是发布动作。校验通过后到回复写入之间仍可能发生锁屏；该窗口无法由服务端撤回。因此：
  - 客户端在收到 `ACTION_SCREEN_OFF`/锁屏信号时必须立即丢弃缓存并关闭敏感 UI，不能把“已收到回复”当作仍可展示的授权；
  - 服务端在校验时应优先检查锁屏/前台状态，缩短窗口；
  - 设备测试必须覆盖“回复在途时锁屏”的客户端清理行为，而不只是服务端返回值。
- 迟到的读取、完成、取消都不得覆盖新会话内容；测试沿用 04-B 的发布门闩语义，但生产不得保留可被外部触发的测试门闩。
- 仅允许读取最小字段集：标题、用户名、用途所需字段、目标条目 ID。**不得通过 IPC 传输 KDBX 原文、附件二进制、密钥文件、TOTP 种子以外的额外秘密**；附件与写入不在本契约范围。

### 4.7 载荷与限流

- 明确定义最大返回条目数（建议 ≤ 50）、单字段长度（建议 ≤ 4 KiB）、单次回复总大小（建议 ≤ 64 KiB）。超限返回 `PayloadTooLarge`，不得静默截断。
- Binder 事务缓冲约 1 MiB 且按进程共享；不得接近上限，避免 `TransactionTooLargeException`。
- 每个调用 PID 的并发租约数、未完成请求数、每秒请求数必须有上限；超限返回 `TooManyRequests`，防止自身 DoS。
- 禁止在一次事务中读取多条完整条目后由客户端筛选；筛选谓词应在服务端执行并返回最小结果。

### 4.8 线程、重入与超时

- 生命周期锁、租约登记、会话状态只做同步短操作；不得在主线程或 Binder 线程执行 KDBX 解析或磁盘 I/O。
- `read` 若保证为内存读取，可同步返回；一旦包含解密、附件或 I/O，必须改为“提交 + 一次性回调/轮询”的异步契约，并设置硬超时。
- 第一版不支持服务端同步回调客户端，避免 Binder 重入和锁顺序反转；若未来需要通知，使用 `oneway` 且不得在持有授权锁时调用。
- 服务端工作线程池必须有界；排队超限直接失败，不无限堆积。
- 客户端绑定与单次调用都必须有超时；超时后清理本地状态并失败关闭。

### 4.9 版本、错误与可观测性

- AIDL 必须包含显式接口描述符与版本常量；版本不匹配返回 `VersionMismatch`，不得尝试兼容未知字段。`destroy() = 16777114` 沿用仓库现有约定（`IMonicaDefaultManager.aidl`）。
- 错误码使用稳定整数/枚举：`OK`、`Locked`、`Expired`、`RequestCompleted`、`RequestCancelled`、`UnknownLease`、`SourceChanged`、`CallerRejected`、`GrantInvalid`、`PayloadTooLarge`、`TooManyRequests`、`VersionMismatch`、`Internal`。不得把 `Throwable.message` 直接回传。
- 日志只记录：方法名、调用 UID/PID、用途、耗时、结果码、租约 ID 的截断哈希。不得记录密码、密钥、条目字段、KDBX 路径或内容。
- 审计记录使用有界环形缓冲；生产默认不把接线记录无上限保留（生命周期协调器当前记录无上限，必须在接线前修正）。

### 4.10 持久化禁令

- 授权、租约、请求 ID、`grantHandle`、屏幕状态缓存一律不落盘。
- 不得使用 `SharedPreferences`、文件、数据库、`onSaveInstanceState`、静态跨进程可写状态或广播携带上述令牌。
- 不得通过 `SessionManager` 的持久化解锁状态恢复新授权；新进程授权恒为空。

## 5. 建议接口形态（设计示意，未实现）

```aidl
// 设计示意，不属于本检查点交付物。
interface IActiveVaultReader {
    Bundle handshake(in Bundle clientInfo) = 1;   // 返回接口版本、服务进程 nonce
    Bundle requestLease(in Bundle request) = 2;   // grantHandle、用途、deathToken；返回 requestId/leaseId/TTL
    Bundle read(in Bundle request) = 3;           // leaseId、查询谓词；返回最小字段集
    void complete(in Bundle request) = 4;         // 幂等
    void cancel(in Bundle request) = 5;           // 幂等；死亡通知也走此语义
    void destroy() = 16777114;
}
```

实现前需要确定：

- 使用显式 `Parcelable` DTO 替代无类型 `Bundle`。`Bundle` 便于版本演进但无法在编译期约束键，秘密载荷容易出现遗漏校验；若继续使用 `Bundle`，必须集中定义键、逐字段校验、拒绝未知/多余字段。
- `handshake` 是否必要。若每次调用都解析调用者，可以省略；保留时只返回版本与服务进程 nonce，不返回会话状态。
- `read` 是否异步。若包含附件、解密或大结果，必须改为异步。

## 6. 对 04-B 测试契约的逐项评审

| 04-B 设计 | 评审结论 | 理由 |
| --- | --- | --- |
| `Kdx04bTestAuthorityProvider`（`exported=true`，签名+包名校验） | **拒绝晋升** | 生产不需要导出；ContentProvider URI 可被系统/其他组件探测，签名校验不是同 UID 内存隔离，且测试 provider 不持有授权对象，只转发到测试 agent |
| `android:process=":kdx04b_authority"` | **仅测试** | 生产授权必须留在主进程；额外进程会引入第二份状态与生命周期歧义 |
| 原始 `onTransact` + `Bundle` | **拒绝晋升** | 无 AIDL 类型约束、无版本描述符、事务码手写易漂移 |
| 测试 agent 拒绝同 UID 调用 | **方向相反** | 测试 APK 与目标应用不同 UID；生产只接受同 UID 的 `:ime` |
| 客户端提供 `requestId` | **需修改** | 生产应由服务端生成不可猜测 ID；客户端提供会引入碰撞、重放与登记膨胀 |
| `KEY_DEATH_BINDER` + `linkToDeath` | **接受概念** | 生产每个客户端令牌都必须死亡注销；令牌由客户端传入，不能由服务端猜测 |
| `read-late` 发布门闩 | **不得进入生产** | 测试专用阻塞钩子会成为拒绝服务与竞态入口；生产用内部两阶段校验 |
| 完成后旧租约 `RequestCompleted`、请求 ID 复用 `RequestIdReused` | **接受语义，需调整载体** | 生产用服务端租约登记与幂等终态；请求 ID 复用不应依赖无限集合 |
| 进程死亡取消租约、重启 PID/nonce 变化 | **接受** | 生产同样要求；nonce 只用于诊断，不作为授权 |
| `am force-stop` 验证系统回收 | **接受为模拟** | 证明 `linkToDeath` 与进程重启语义；**不等于 LMK**，不得宣称低内存验收通过 |
| provider 内不打开 KDBX、不访问 Room | **正确原则** | 生产服务同样只转调主进程授权对象，不自行读库 |

## 7. 与现有生产组件的迁移关系

### 7.1 IME

- 目标：`:ime` 不再为新单 KDBX 流程直接查询 Room/KDBX；改为绑定主进程服务，凭 `grantHandle` 请求租约，只读取本次输入所需最小字段。
- 现有 `PasswordDatabase.getDatabase`、`SessionManager`/`SecondarySessionManager` 读取属于旧模型；迁移时不得把旧解锁状态映射为新授权。
- IME 必须在本地注册 `ACTION_SCREEN_OFF`（或等价信号）以清除缓存并关闭敏感 UI；仅依赖主进程撤销不足，因为在途回复可能已到达。
- IME 进程重启后没有租约；必须重新用户验证并重新请求。不得持久化租约或 grant。
- IME 被系统销毁/重绑期间，主进程授权不受影响；反向，主进程死亡时 IME 必须失败关闭，不能退回直接读 Room 的旧路径作为“降级成功”。

### 7.2 Autofill / Credential Provider

- 与主进程同进程，不需要新增 IPC；仍应通过运行时窄接口取得租约，不得直接读授权对象。
- 现有 `AutofillSessionGrants` 是独立授权，不得与新授权互相代替或互相解锁。
- Credential Provider 的 `exported=true` 面向系统框架；其内部不得把系统回调直接当作新授权，仍需要用户在场与租约。

### 7.3 屏幕接收器

- 主进程新增唯一屏幕接收器（设计文档 3.3）与现有 `AutofillSessionGrants` 接收器并存时，必须明确各自清理范围，避免重复注册和顺序依赖。
- `:ime` 需要自己的屏幕清理接收器；不得通过广播把授权令牌传给 `:ime`。

## 8. 未来实现验收标准（另需授权）

### 8.1 静态与清单

- 服务 `exported=false`、无 Intent Filter、运行在主进程。
- 生产 Manifest 变更获得单独授权；不得与生命周期接线混在同一次授权中默认放行。
- `dumpsys package takagi.ru.monica` 输出可证明服务导出状态与权限。

### 8.2 JVM

- 服务端生成请求/租约 ID；客户端提供的 ID 被忽略或拒绝。
- TTL 取会话/请求/后台截止时间最小值；锁屏、任务移除、换库、进程重启的终态分类正确。
- 一次性 grant：过期、PID 变化、用途不符、重复使用均拒绝。
- 载荷上限、并发上限、版本不匹配、幂等完成/取消。
- 无持久化写入、无秘密日志。

### 8.3 设备

- `:ime`（或等价独立进程）成功绑定并读取；调用者 PID 被替换/伪造时拒绝。
- 客户端进程死亡触发服务端死亡注销，旧租约不可用；服务进程死亡时客户端清除缓存并失败关闭。
- 真实 `ACTION_SCREEN_OFF` 后，在途读取的客户端不展示内容；锁屏后新请求返回 `Locked`。
- 主任务移除后旧租约不可用；`am force-stop` 模拟系统回收后 PID/nonce 变化，旧租约不可用。
- 其他 UID 绑定被拒绝：至少用 `am startservice`/`dumpsys` 证明非导出；若无独立辅助 APK，需在报告中明确“平台保证 + 静态证据”，不得声称已完成跨应用行为测试。
- 系统请求不改变主应用解锁状态、不启动主界面、不写 `SessionManager`。

### 8.4 证据纪律

- 不以接口存在、字符串匹配、布尔开关或编译成功作为安全验收。
- 区分：未执行、仍在运行、环境失败、客户端断开、真实失败。
- 任何 IPC 测试必须报告进程 PID、UID、租约终态和实际返回值，不只报告测试计数。

## 9. 需要用户确认的决策

1. **传输方式**：推荐 AIDL 绑定服务 + `exported=false`；是否接受新增生产 Manifest 服务。
2. **用户在场证明**：由主进程统一 Activity 验证，还是信任 `:ime` 本地验证后签发 `grantHandle`；两者安全含义不同。
3. **请求 ID 生成方**：推荐服务端生成；是否接受与 04-B API 的差异。
4. **`read` 同步/异步**：若未来包含附件或解密，必须异步；首版是否只做内存字段读取。
5. **多窗口/PiP 与任务移除语义**：任务移除是否无条件撤销 IME 租约（推荐是）。
6. **外部调用方**：是否永久禁止其他应用调用；推荐永久禁止，除非未来单独设计签名权限与用户授权。
7. **测试辅助 APK**：如需真实验证跨 UID 拒绝，是否授权新增测试模块/辅助 APK；否则只能提供静态与 shell 证据。
8. **生产服务与生命周期接线的授权拆分**：建议先批准运行时/生命周期接线，再单独批准 Manifest + IPC 实现。

实现确认（2026-10-21，用户“授权并确认”）：用户在场 grant 只在主进程内签发，任何 IPC 方法都不能签发；请求 ID 由服务端生成；首版采用同步、有界的内存字段读取；主任务移除无条件撤销全部租约。实现记录见 [KDX-04-D](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)。

## 10. 明确不做

- 不实现 AIDL、不新增 Service、不修改生产 Manifest、Gradle、Room schema、共享 DAO、FeatureFlags。
- 不把 04-B 的测试 provider、测试 agent、测试门闩或测试事务码晋升生产。
- 不迁移 IME 到新 IPC；该迁移属于后续检查点。
- 不实现数据源选型、KDBX 写入、附件、Passkey/Steam/备份或正式 UI。
- 不以本评审宣称 G1 通过或 KDX-04 完成。

## 11. 风险与未决项

- **同 UID 内部威胁**：本契约不能防御被攻陷的同 UID 进程；现有 IME 直接读 Room 已超出该边界。
- **在途回复竞态**：锁屏发生在校验后、回复写入前时，客户端可能短暂收到有效内容；必须依赖客户端锁屏清理，并在设备测试中验证。
- **进程存活**：主进程被回收后 `:ime` 失去授权；重启后的授权为空，用户体验需要后续设计与提示资源。
- **请求/租约登记上限**：04-B 的 `usedRequestIds` 在授权对象生命周期内只增不减；生产必须改为有界策略，且不能因淘汰而复活旧 ID。
- **回调与重入**：首版禁止服务端回调；若未来加入，必须单独评审锁顺序与线程模型。
- **其他 UID 测试**：没有独立辅助 APK 时无法做完整跨应用绑定行为测试；只能依赖平台非导出保证、静态检查和 shell 命令证据。
- **IME 迁移规模**：从直接 Room 读取迁移到租约读取会触及 IME 数据路径与 UI 缓存，必须作为独立检查点验收，不能与 IPC 实现混合提交。
