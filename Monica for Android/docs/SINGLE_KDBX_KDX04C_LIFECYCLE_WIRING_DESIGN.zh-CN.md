# 单 KDBX 直接解锁：KDX-04-C 生产生命周期接线设计

状态：已实施（C1–C5），实现与设备证据见 [KDX-04-D 实现记录](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)。KDX-04 父任务保持 `进行中`。
日期：2026-10-21。
前置：[KDX-04-A 实现](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)、[KDX-04-B 实现](SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

## 1. 目标与不变量

把 `ActiveVaultAccessAuthority`、`ActiveVaultLifecycleCoordinator`、`ActiveVaultAndroidLifecycleWiring` 接到生产启动路径，使锁定、锁屏、后台超时、主任务移除和进程重启作用于授权本身。

必须保持：

- 授权只来自本次显式开库材料；`SessionManager`、持久化时间戳、设备密钥、旧密码和内部密钥文件副本都不能授权新会话。
- 主进程与 `:ime` 进程不共享内存授权；跨进程只能走显式 IPC（见 IPC 契约评审）。
- 锁屏和任务移除立即撤销全部主/请求租约；解锁、前台恢复和配置变更不重建授权。
- 后台计时只遵循用户配置；进程死亡后没有持久化恢复。
- 生命周期回调不读 KDBX、不解析条目、不持有秘密；授权对象的生命周期由主进程唯一持有者管理。

## 2. 现有结构事实

- `MonicaApplication.onCreate` 已有同步安全启动次序：`SessionManager.attachAppContext`、`BackgroundAutoLockManager.initialize`、`AutofillSessionGrants.initialize`、`AppUpdateSecurityGuard`。
- `MonicaApplication` 在所有应用进程中实例化，包括 `android:process=":ime"`。任何在 `onCreate` 中无条件创建授权对象的写法都会在 IME 进程产生第二个空授权实例。
- `SessionManager` 保存旧会话状态并可恢复持久化时间戳；新授权对象是纯内存对象，不能借用该状态。
- `BackgroundAutoLockManager` 使用 `ProcessLifecycleOwner`，驱动旧 `SessionManager`；它不应成为新授权的所有者，也不应以“旧会话已解锁”为新库授权。
- `MainTaskSessionGuard` 通过 `MainActivity.onCreate/onDestroy` 与 `ActivityManager.appTasks` 处理主任务移除，已证明不需要常驻 Service。
- `MainActivity` 是唯一主任务 Activity；`:ime` 有自己的 Activity（`ImeBiometricAuthActivity`、`ImeUnlockActivity`）。
- 现有灭屏处理分散在 `AutofillSessionGrants`、`MonicaAutofillServiceNg`、`AutofillSaveTransparentActivity`；新授权需要唯一、进程级接收器，不应再按页面重复注册。

## 3. 推荐架构

### 3.1 主进程唯一运行时

新增 `ActiveVaultRuntime`（名称暂定，放在 `takagi.ru.monica.keepass`）：

- 持有 `ActiveVaultAccessAuthority`、`ActiveVaultLifecycleCoordinator`、`ActiveVaultAndroidLifecycleWiring`。
- 只在主进程创建；`MonicaApplication.onCreate` 通过进程名判断：
  - API 28+ 使用 `Application.getProcessName()`；
  - API 26–27 读取 `/proc/self/cmdline`（本应用可读），不用反射。
- 比较进程名与 `packageName`，仅主进程初始化；`:ime` 等进程不得创建第二份授权对象。
- 初始化只做内存分配和回调注册，不做磁盘读取、不打开 KDBX、不触碰 Room。
- 对外提供窄接口：`lock()`、`onMainTaskRemoved()`、`onProcessRestarted()`、`open(...)`、租约请求，以及给 IPC 层使用的只读能力。调用方不得直接持有 `ActiveVaultAccessAuthority`。

### 3.2 前台/后台

沿用已经通过设备验证的 `ActiveVaultAndroidLifecycleWiring`（`ActivityLifecycleCallbacks`）：

- `MonicaApplication` 主进程 `onCreate` 中 `attach(application)`。
- 首个 Activity `onActivityStarted` → 前台；最后一个 `onActivityStopped` 且 `!isChangingConfigurations` → 后台。
- 配置变更不触发后台计时；多 Activity 计数归零才进入后台。
- 多窗口/PiP 策略需产品确认：当前实现以“没有任何 started Activity”为后台；PiP 中仍视为前台。若安全策略要求 PiP 不延长授权，应在 `onActivityPaused` 或窗口失焦时另行处理，不能只靠本设计默认值。
- 不改为 `ProcessLifecycleOwner` 的原因：现有适配层已有设备证据，且 `ProcessLifecycleOwner` 的 ON_STOP 延迟与旧自动锁定耦合；如后续要求统一，需要单独评审并补测。

### 3.3 屏幕锁定

- 主进程 `Application` 上下文注册唯一屏幕状态接收器，使用 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)`（minSdk 26，避免 API 33 分支散落）。
- `ACTION_SCREEN_OFF` → `coordinator.onScreenLocked()`。
- `ACTION_SCREEN_ON`、`ACTION_USER_PRESENT` → `coordinator.onScreenUnlocked()`（空操作，不恢复授权）。
- 注册/注销必须幂等；测试可以显式注销，生产只在进程销毁时随进程消失。
- 防御性检查：前台恢复时若 `PowerManager.isInteractive == false` 或 `KeyguardManager.isKeyguardLocked == true`，立即 `lock()`，覆盖广播丢失/延迟。
- 接收器注册失败不得静默继续：记录可观测错误，并让运行时进入“生命周期不可用”状态，拒绝新的 `open`，直到修复；具体失败 UI 归后续 UX 任务。

### 3.4 后台超时

- 时长来源：现有 `SessionManager.getAutoLockTimeout()` 的分钟配置可复用为配置来源，但只读取数值，不读取旧解锁状态。
- 推荐把 `backgroundTimeoutMillis` 改为在后台事件发生时求值的 provider，而不是构造时固定值：
  - `> 0`：从进入后台时刻起算；
  - `0`：立即锁定；
  - `< 0`（现有“从不锁定”）：不启动后台计时，但锁屏、任务移除、进程重启仍撤销。
- 设置变更策略：前台时变更只影响下一次后台；已在后台时，按新值从当前时刻重新计时或立即锁定。该策略需用户确认。
- 时钟：生产注入 `SystemClock.elapsedRealtime()`，保证单调并覆盖深睡眠；不要用 `System.currentTimeMillis()` 计算安全截止时间。`ActiveVaultAccessAuthority` 当前默认 wall clock，实施前需要把默认值/适配层改为单调时钟，测试继续注入假时钟。
- 前台返回未超时 → 清除后台截止；已超时 → 会话标记 `Expired`，不得因解锁或前台恢复而复活。

### 3.5 主任务移除

不新增常驻 Service，不修改 Manifest。复用现有主任务模型：

- `MainActivity.onDestroy()` 中，在 `isFinishing && !isChangingConfigurations` 时调用 `ActiveVaultRuntime.onMainTaskRemoved()`，与 `MainTaskSessionGuard.onMainTaskDestroyed` 并列。
- `MainActivity` 不是唯一可能承载授权的页面时，应在每个主任务根 Activity 使用同一规则；不得只在 Compose 页面关闭时调用。
- 可选补偿：主进程前台恢复时用 `ActivityManager.appTasks` 核对已跟踪任务是否仍存在；缺失则锁定。补偿只用于广播/生命周期丢失，不作为唯一路径。
- 后台计时与任务移除是两个独立信号：任务移除立即 `Locked`，不是 `Expired`。
- 进程死亡：新进程 `onCreate` 创建空授权对象；不恢复任何会话。`onProcessRestarted()` 仅用于记录接线/未来若授权对象被 Service 持有的场景；不得据此读取持久化状态。

### 3.6 进程与多进程

- 主进程：唯一授权所有者。
- `:ime`：不得持有授权对象；通过生产 IPC 请求租约（见 IPC 契约评审）。
- Autofill/Credential Provider 当前无独立 `android:process`，与主进程同进程；仍应走同一租约接口，不能直接读授权对象或旧 `SessionManager` 状态。
- 如果未来新增进程，必须默认不初始化授权，并显式登记为 IPC 客户端。

### 3.7 线程与锁

- 生命周期信号来自主线程或 Binder 线程；`lock()`、后台/前台切换是同步短操作。
- `open()` 含源读取和 KDBX 解析，必须在工作线程执行；不得在 `Application.onCreate` 或主线程调用。
- 读取/写入通过租约在工作线程执行；发布前二次校验发生在同一调用栈，`beforePublish` 不持锁等待 UI。
- `IBinder.DeathRecipient` 在 Binder 线程回调 `cancelRequest`；授权对象内部同步必须避免与主线程生命周期回调形成锁顺序反转。
- 日志只记录信号名、失败分类、时间段和调用者 UID/PID；不记录密码、密钥文件、条目字段或 KDBX 内容。

### 3.8 可观测性与测试钩子

- `ActiveVaultLifecycleCoordinator` 的接线记录目前无上限，仅适合测试。生产接线前必须改为：
  - 测试构建使用有限环形缓冲；或
  - 通过注入 sink 记录到调试日志，生产默认关闭。
- 生产接线需要设备测试覆盖：真实灭屏/亮屏、后台超时、主任务移除、配置变更、多窗口、IME 跨进程撤销。
- 注册失败、时钟回拨、重复 attach、重复 register、Application 重建都必须有明确测试或失败策略。

## 4. 实施拆分（后续授权）

1. **C1 运行时与主进程守卫**：新增 `ActiveVaultRuntime`，进程名判断，构造注入时钟/超时 provider；单元测试覆盖 `:ime` 不初始化。
2. **C2 生命周期接线**：`MonicaApplication` attach、屏幕接收器、失败关闭策略；设备测试复用 04-B 用例。
3. **C3 主任务移除**：`MainActivity.onDestroy` 接入与补偿核对；设备测试。
4. **C4 时钟与配置**：单调时钟、超时 provider、设置变更策略；单元与设备测试。
5. **C5 观测上限**：接线记录限界/生产关闭；内存测试。
6. **C6 正式入口**：仅在 KDX-05/06 提供开库入口后，运行时才可能持有活动会话。

C1–C5 需要修改 `MonicaApplication`、`MainActivity` 和 keepass 运行时文件；如需要修改生产 Manifest、Gradle、Room schema 或共享 DAO，必须先停止并请求追加授权。

## 5. 需要确认的决策

- 后台超时 `-1`（从不）是否允许；若允许，锁屏和任务移除仍是强制撤销。
- 多窗口/PiP 是否算后台；当前实现视为前台。
- 生命周期注册失败时是否拒绝开库（推荐 fail closed）。
- 设置变更在后台时的即时性：立即按新值锁定，或下次进入后台才生效。
- `SessionManager` 与旧启动锁定的去留：新授权不得读取旧解锁状态，但旧 UI 过渡期是否继续维护旧状态需产品决定。

实现确认（2026-10-21，用户“授权并确认”）：允许后台超时 `-1`（不因后台计时撤销，但锁屏与任务移除仍强制撤销）；多窗口/PiP 暂按前台处理；生命周期接线注册失败时 fail closed，拒绝新开库；后台设置在该次进入后台时读取最新值；新授权不读取 `SessionManager` 或任何持久化解锁状态。实现记录见 [KDX-04-D](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)。

## 6. 明确不做

- 本设计不新增 Service、Worker、前台服务或 Manifest 组件。
- 不实现持久化会话、设备密钥回退、旧密码回退或内部密钥文件副本。
- 不接入正式 UI/Compose/导航，不开始 KDX-05/KDX-06。
- 不把 04-B 的测试 provider 或测试 agent 晋升为生产 IPC。
