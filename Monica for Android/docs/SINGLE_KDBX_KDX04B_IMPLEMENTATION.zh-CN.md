# 单 KDBX 直接解锁：KDX-04-B 生命周期与撤销契约

状态：KDX-04-B `待验证`（模块级、真实系统锁屏广播与系统 force-stop 回收模拟通过；LMK 未直接触发，生产生命周期接线与正式 IPC 契约仅完成设计与评审）。KDX-04 父任务保持 `进行中`。
日期：2026-10-21。
基线：KDX-04-A 提交 `6701fb66`（执行时 HEAD，`git status` 显示开始前无未提交改动）。
依据：[规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[KDX-04-A 实现记录](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)、[KDX-02-B 原型](SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md)、[KDX-03-A](SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md)/[KDX-03-B](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md)。

## 1. 检查点范围

本检查点把活动库授权的生命周期与撤销契约提升为模块级正式行为：

- 主动锁定、进程重启钩子、主任务移除钩子：立即撤销活动会话、主租约和请求租约。
- 屏幕锁定：作用于授权本身，不依赖页面状态；设备解锁不恢复任何授权。
- 应用后台超时：后台停留超过配置时长后会话过期；窗口内返回保持有效。
- 迟到的读取/发布：失效后拒绝，不发布内容，不覆盖新会话结果。
- 跨进程撤销：测试专用独立进程取得请求租约；主应用锁定后旧请求与迟到结果被拒绝；进程死亡取消租约，重启后 PID/nonce 变化。
- 换库/重开：旧会话、旧租约、旧请求 ID 不能用于新库。

补充验证：真实 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 广播，以及 `am force-stop` 触发的系统回收模拟（进程死亡、`linkToDeath`、重启后 PID/nonce 变化）。LMK 本身仍无法被确定性触发。

明确不做：生产 IPC 实现、正式 SessionManager/workspace/Repository/UI 接入、生产 Application/Service 生命周期接线、真实 LMK 触发、KDBX 写入、数据源选型。生产生命周期接线与正式 IPC 仅形成设计与评审文档，未落地代码。

## 2. 生产代码

### `ActiveVaultAccessAuthority.kt`（修改）

新增构造参数：

- `backgroundTimeoutMillis`：默认等于 `sessionTimeoutMillis`。仅用于应用后台窗口，不替代租约 TTL。
- 新增 `backgroundDeadlineMillis` 状态；会话截止时间取 `min(会话 TTL, 后台截止时间)`。

生命周期入口：

- `onScreenLocked()`：等价 `lock()`，递增锁世代并撤销会话与全部租约。
- `onScreenUnlocked()`：显式空操作；解锁不重建会话、不延长旧时间戳。
- `onApplicationBackgrounded(atMillis)`：存在活动会话且尚未设置截止时间时，设置 `atMillis + backgroundTimeoutMillis`。重复进入后台不延长窗口。
- `onApplicationForegrounded(atMillis)`：未超时则清除后台截止时间；达到或超过截止时间则使会话过期。
- `onMainTaskRemoved()`、`onProcessRestart()`：等价 `lock()`。

失效分类：

- 锁定、锁屏、任务移除、进程重启、换库：`Locked`，锁世代递增，此前活动租约记录为终态 `Locked`。
- 后台超时：会话保留登记但标记 `invalidatedFailure = Expired`，活动租约记录为终态 `Expired`；之后的前台/解锁都不恢复。
- 单个租约 TTL 到期：只让该租约返回 `Expired`，不使整个会话失效（与 04-A 语义一致）。
- 源修订变化：沿用 `SourceChanged`。

请求 ID 非复用：

- `usedRequestIds` 在授权对象生命周期内不再因 `open()` 或 `revokeAllLocked()` 清空。一个库发放过的请求 ID 永远不能授权后续库的请求；重复使用返回 `RequestIdReused`。

未修改 `ActiveVaultAccess.kt`；未修改 `app/src/main/AndroidManifest.xml`、Gradle、Room schema、共享 DAO、数据库版本或 FeatureFlags。

### `ActiveVaultLifecycleCoordinator.kt`（新增）

无 Android 依赖的纯 Kotlin 协调器：

- `ActiveVaultLifecycleSignal`：`APPLICATION_BACKGROUNDED`、`APPLICATION_FOREGROUNDED`、`SCREEN_LOCKED`、`SCREEN_UNLOCKED`、`MAIN_TASK_REMOVED`、`PROCESS_RESTARTED`。
- 每个信号先记录 `ActiveVaultLifecycleWiringPoint(signal, hook, atMillis)`，再调用授权对象。
- 记录的 hook 字符串明确写出预期接线点，例如 `Application.ActivityLifecycleCallbacks.onActivityStopped(last activity)`、`BroadcastReceiver ACTION_SCREEN_OFF / Keyguard locked`、`Service.onTaskRemoved wiring hook (test double drives it in KDX-04-B)`。

### `ActiveVaultAndroidLifecycleWiring.kt`（新增）

Android 平台适配层，**未接入生产启动代码**：

- `Application.ActivityLifecycleCallbacks`：首个 Activity `onActivityStarted` 触发前台；最后一个 `onActivityStopped` 且非配置变更触发后台。
- `registerScreenStateReceiver` / `unregisterScreenStateReceiver`：注册 `ACTION_SCREEN_OFF`、`ACTION_SCREEN_ON`、`ACTION_USER_PRESENT`；API 33+ 使用 `RECEIVER_NOT_EXPORTED`。`SCREEN_OFF` 映射为锁定，`SCREEN_ON`/`USER_PRESENT` 映射为不恢复的解锁信号。
- `onMainTaskRemoved()`：未来持有 Service 在 `Service.onTaskRemoved` 调用的唯一钩子；`onProcessRestarted()`：未来 `Application.onCreate` 在进程死亡后调用的钩子。

## 3. 测试专用跨进程契约

仅在 `app/src/androidTest` 中实现，不进入生产 Manifest：

- `Kdx04bTestAuthorityProvider.java`：声明在 `app/src/androidTest/AndroidManifest.xml`，`android:process=":kdx04b_authority"`，`exported=true`，代码中要求同签名调用者且包名为目标应用或测试包。它不打开 KDBX、不访问 Room、不保存内容，只转发 Binder 事务。
- `Kdx04bIpcProtocol.java`：测试事务码、键和状态常量；方法包括 `bind-agent`、`status`、`request-lease`、`read`、`read-late`、`complete`、`cancel`、`die`。
- `Kdx04bMainBinder.java`：Java `Binder` 端点，避免 Kotlin `onTransact` 签名问题；读取调用方真实 UID/PID。
- `Kdx04bMainProcessAgent.kt`：运行在 instrumentation（目标应用）进程，持有生产授权对象。每个请求：
  - 拒绝同 UID 调用与 PID 不匹配的声明；
  - 以真实 `callingUid/callingPid` 构造 `ActiveVaultCaller`；
  - 请求租约、读取、完成/取消都经生产授权校验；
  - 通过 `linkToDeath` 观察 provider 进程死亡并取消租约；
  - 提供 `read-late` 发布门闩，用于在读取构建完成后、发布前锁定。

该契约只证明跨进程撤销语义，不是生产 IPC 设计，不得晋升。

## 4. 测试与验证

### JVM（`app/src/test/java/takagi/ru/monica/keepass/kdx04/`）

`ActiveVaultLifecycleTest.kt` 新增 7 个用例：

1. 锁屏撤销会话与租约，解锁不恢复。
2. 后台超时在截止点使会话/租约/请求失效。
3. 窗口内返回保持会话有效并正确重新计时。
4. 主任务移除与进程重启钩子撤销并留下接线记录。
5. 锁屏后迟到的读取发布被拒绝且不覆盖新库结果。
6. 新库/重开库拒绝旧会话、旧租约、旧请求 ID（另测伪造租约 ID 为 `UnknownLease`）。
7. 单个租约 TTL 到期不使会话整体失效。

原有 `ActiveVaultAccessAuthorityTest.kt` 19 个用例保持不变，作为 T01/T02 回归。

结果：

```text
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --console=plain
BUILD SUCCESSFUL in 12s
ActiveVaultAccessAuthorityTest tests=19 skipped=0 failures=0 errors=0
ActiveVaultLifecycleTest        tests=7  skipped=0 failures=0 errors=0
```

### 设备（`emulator-5554`）

设备：型号 `PHY110`，Android API 35，ABI `x86_64`。主 APK 与 androidTest APK 均安装成功。

`Kdx04bLifecycleAndIpcDeviceTest.kt` 含 5 个用例：

1. 模块级生命周期：锁屏、后台超时、主任务移除撤销活动会话；解锁/前台不恢复；记录包含 `onTaskRemoved` 的接线点；同时注册/注销屏幕状态接收器。
2. 真实系统锁屏广播：通过 UiAutomation 发送 `KEYCODE_SLEEP`（必要时回退 `KEYCODE_POWER`），等待运行时接收器收到 `SCREEN_LOCKED`；断言接线 hook 含 `ACTION_SCREEN_OFF`，旧租约与新租约均返回 `Locked`；`KEYCODE_WAKEUP` + `wm dismiss-keyguard` 后等待 `SCREEN_UNLOCKED`，租约仍为 `Locked`。
3. 系统回收模拟：`am force-stop takagi.ru.monica.test` 终止测试 APK 的 `:kdx04b_authority` provider 进程；`linkToDeath` 观察到死亡并取消租约；provider 重启后 PID 与 process nonce 均变化；旧租约返回 `RequestCancelled`，旧请求 ID 返回 `RequestIdReused`；新请求可正常读取；主应用锁定后新租约返回 `Locked`。
4. 跨进程租约与迟到发布：独立进程取得请求租约并读取；完成后旧租约返回 `RequestCompleted`、请求 ID 复用返回 `RequestIdReused`；迟到读取在发布门闩处等待，主应用锁定并打开另一库后，迟到结果返回 `Locked`，已发布内容保持新库值；旧租约读取/完成返回 `Locked`。
5. 独立进程死亡：独立进程请求并读取后被 `Process.killProcess` 杀死；`linkToDeath` 观察到死亡并取消租约；provider 重启后 PID 与 process nonce 均变化；旧租约返回 `RequestCancelled`，旧请求 ID 返回 `RequestIdReused`；新请求可正常读取；主应用锁定后新租约返回 `Locked`。

```text
./gradlew compileDebugKotlin --console=plain                       BUILD SUCCESSFUL in 6s
./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain
                                                                   BUILD SUCCESSFUL in 38s
./gradlew assembleDebugAndroidTest assembleDebug --console=plain   BUILD SUCCESSFUL in 49s
adb -s emulator-5554 install -r Monica-Android-arm64-v8a-1.0.320-26102112-02.APK   Success
adb -s emulator-5554 install -r app-debug-androidTest.apk                          Success
```

仪器结果：

```text
ActiveVaultAccessAuthorityDeviceTest          OK (7 tests)   INSTRUMENTATION_CODE: -1
Kdx04bLifecycleAndIpcDeviceTest（分项复跑）    OK (5 tests)   INSTRUMENTATION_CODE: -1
两类联合复跑（最终）                           OK (12 tests)  Time: 1.647  命令退出状态 0
```

真实广播与系统回收模拟的证据：

- 灭屏用例观察到的 wiring point hook 为 `BroadcastReceiver ACTION_SCREEN_OFF / Keyguard locked`；亮屏后 `SCREEN_UNLOCKED` 到达，但旧租约和新租约都返回 `Locked`。
- `am force-stop takagi.ru.monica.test` 只终止测试 APK 的 provider 进程，instrumentation 与目标应用进程继续存活；因此该用例验证的是“系统终止一个持有租约的独立进程”后的死亡通知与重启语义，而不是目标应用主进程本身被回收。
- 系统回收用例的 KDoc 明确标注这是 system-reclaim 模拟：provider 被 instrumentation 以前台 provider 连接持有，`am kill` 不会回收；LMK 无法由测试确定性触发。不得把该用例表述为 LMK 验收通过。

构建时产物路径：

- 主 APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102112-02.APK`
- 测试 APK：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`

最终 04-C 复跑时仅重新安装并运行 `app-debug-androidTest.apk`；主 APK 已安装于设备，但当前构建输出目录中不再保留该文件。测试结果不依赖重新构建主 APK。

首次设备运行发现两处**测试侧**缺陷，均在测试代码内修正后复跑：

- provider 使用 `ApplicationInfo.processName` 报告主进程名，改为 `Application.getProcessName()`。
- 迟到读取用例用错库夹具密码，改为 `other-registered.kdbx` 对应的测试口令。

其中一次失败复跑在测试 2 中断后出现 `Process crashed.`；该现象只出现在被测用例提前中止的中间运行，最终干净复跑未复现，未观察到生产代码崩溃日志。

## 5. 验收映射

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| T07 主动锁定、超时、重启、主任务移除 | 通过（模块级 + 真实系统锁屏广播 + 系统回收模拟）；LMK 未直接触发 | JVM 用例 1–4/7；设备用例 1–3 |
| T09 构建中锁定与迟到结果 | 通过（模块级 + 跨进程） | JVM 用例 5；设备用例 4 发布门闩 |
| T10 主会话复用与系统请求 | 模块级沿用 04-A；跨进程请求锁定后返回 `Locked`，不恢复主会话 | 设备用例 4/5 |
| T11 完成、取消、超时、换库后旧请求 | 通过 | JVM 用例 6/7；设备用例 4/5；进程死亡取消 |
| T01/T02 回归 | 通过 | 原 19 个 JVM 用例 + 7 个设备用例 |

退出条件核对：

1. 锁屏与后台超时使活动会话失效，旧会话/租约返回 `Locked`/`Expired`，不返回内容：**满足**（模块级钩子 + 真实 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 广播）。
2. 主任务移除钩子有真实生命周期事件接线且可验证撤销：**仅测试替身**。`ActiveVaultAndroidLifecycleWiring.onMainTaskRemoved` 是唯一入口，设备测试驱动该入口并核对记录的接线点；未接入生产 Service。
3. 失效后迟到读取/发布被拒绝且不覆盖新结果：**满足**。
4. 测试专用独立进程取得请求租约；锁定后旧请求与迟到结果被拒绝；进程重启 PID 变化：**满足**。
5. 换库/重开后旧会话、租约、请求 ID 不可用：**满足**（JVM）。
6. 目标测试通过并列出未覆盖项：**满足**。

真实系统锁屏广播与系统 force-stop 回收模拟已补齐，但 LMK 仍未直接触发；生产生命周期接线与正式 IPC 契约在本检查点仅有设计与评审文档，未实现。因此 KDX-04-B 标记 `待验证`，不标 `已完成`；KDX-04 父任务保持 `进行中`。后续 [KDX-04-D](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md) 已实现生产接线与正式 IPC，并保持本检查点的撤销契约。

## 6. 未覆盖与风险

- **真实系统锁屏广播**：已通过 UiAutomation 的真实 sleep/wake 验证 `SCREEN_OFF`/`SCREEN_ON` 到达运行时接收器，并驱动撤销；亮屏不恢复。该结论只覆盖本设备与当前接收器注册方式。
- **低内存进程死亡**：只验证了显式 `Process.killProcess` 与 `am force-stop` 的系统回收模拟；LMK 本身、真实内存压力下的时序、`onTaskRemoved` 与进程重启的真实组合未验证。不得宣称 LMK 验收通过。
- **生产生命周期接线**：04-B 时仅有[设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)，主任务移除只有测试替身。后续 [KDX-04-D](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md) 已把运行时挂到 `MonicaApplication`/`MainActivity` 并通过 Debug 编译与设备用例验证；真实“最近任务滑除”仍未执行。
- **正式 IPC 契约**：04-B 时仅有[评审](SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md)。后续 KDX-04-D 已实现同 UID `exported=false` 绑定服务、调用者 UID/PID/进程名校验、服务端签发请求/租约 ID、用户在场 grant、载荷上限与死亡注销；测试 provider 与测试 agent 未被晋升。
- **请求 ID 内存策略**：`usedRequestIds` 在授权对象生命周期内只增不减，跨库不复用以换取安全；生产前需定义上限、淘汰或持久化策略，避免长生命周期进程内存增长。
- **会话状态仅内存**：进程死亡后自然无会话；没有持久化恢复，也不应据此新增设备密钥或旧密码回退。
- **屏幕信号语义**：`SCREEN_ON` 也被视为“解锁”信号，但处理为空操作，不会恢复授权。
- 未接入正式 UI/Compose/导航，未修改生产 Manifest、Gradle、schema、共享 DAO、FeatureFlags；未使用真实密码、密钥文件或真实 KDBX 内容。

## 7. 下一检查点

本检查点已补齐真实锁屏广播与系统回收模拟，并完成两份评审稿：

1. [生产生命周期接线设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)：主进程唯一运行时、进程名守卫、屏幕接收器、后台超时、主任务移除、单调时钟、线程模型与 C1–C5 拆分。
2. [正式 IPC 契约评审](SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md)：同 UID 非导出 AIDL 服务、调用者解析、服务端签发 ID、用户在场 grant、载荷上限、死亡注销、IME 迁移边界与拒绝测试 provider 晋升。

后续由用户另行授权：

1. ~~生产生命周期接线实现（C1–C5）~~：已由 [KDX-04-D](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md) 完成；
2. ~~正式 IPC 实现（新增 AIDL 与生产 Manifest 服务）~~：已由 KDX-04-D 完成；
3. IME 从直接 Room 读取迁移到租约读取；
4. 真实主任务滑除、前后台 Activity 设备驱动、LMK 直接触发与 Release/R8 验收；
5. 之后才进入 KDX-05/KDX-06 或正式数据源接入。

在获得上述授权前不得自动开始下游任务，不得宣称 G1 通过。
