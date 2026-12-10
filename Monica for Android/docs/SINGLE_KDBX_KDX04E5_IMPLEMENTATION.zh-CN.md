# KDX-04-E-5 主进程死亡、系统回收模拟、真实最近任务与敏感缓冲收口

状态：本检查点已实现并通过 Debug 编译、KDX-04 合计 80 个 JVM 用例、启动语义 3 个 JVM 用例与 41 个指定设备用例；覆盖项 1–4、6 已有设备证据，覆盖项 5（真实生物识别快捷开库）按 ADR 0005 记录为“不适用/不实现”。父任务 KDX-04 保持 `进行中`，G1 仍不能判定通过；未开始 KDX-05/06，未做 Release/R8 验收。

基线：`09478f2d`（`no-bitwarden`，执行时 HEAD）。开始前 `git status --short` 无输出。

设备：`emulator-5556`，`sdk_gphone16k_x86_64`，API 37，`x86_64,arm64-v8a`（ARM 翻译），应用 UID `10239`。Debug 模拟器验收不构成 Release/R8 通过。

## 1. 本次目标与不变量

本检查点只关闭 KDX-04 剩余覆盖缺口，不改变既有安全语义：

- 当前权威主任务被最近任务滑除或正常 `finish` 时，仍无条件撤销会话与全部租约。
- 0 分钟后台立即撤销、1 分钟窗口/边界、负超时、锁屏、显式锁定、进程重启语义不变。
- IME 解锁 Activity 交接例外仍仅在 `fromVaultUnlockActivity=true` 时生效。
- 旧任务延迟 `onDestroy` 继续被 MainActivity 实例登记令牌忽略。
- 不放宽任何既有测试断言，不引入测试专用生产旁路，不以“忽略所有 `onDestroy`”作为修复。

## 2. 取证与最小生产修复

先取证，再改代码。以下五处是可复现的生产缺口：

### 2.1 IME 读取在传输失败时未立即失效

`ImeVaultLeaseClient.detail()`、`fetchOtp()`、`fetchFields()` 与 `remainingLeaseMillis()` 原先用 `runCatching` 吞掉 AIDL 调用异常并只返回 `null`。主进程被 SIGKILL 后，若框架尚未回调 `onServiceDisconnected`/`onBindingDied`，`:ime` 仍保留缓存快照，直到 60 秒租约 TTL 才失效。

修复：只在传输失败（`RemoteException`/`SecurityException`）时于主线程调用 `loseLease()`，与既有 terminal code 路径一致；不影响业务异常与协程取消。

### 2.2 kotpass 持有调用方密钥文件缓冲区

`ActiveVaultAccessAuthority` 原先把调用方的 32 字节密钥文件数组直接交给 kotpass `Credentials.from(...)`，随后 `finally` 清零同一数组。kotpass 可能原样保留该数组，清零会破坏其内部材料，也无法区分“调用方缓冲区”与“凭据对象的缓冲区”。

修复：交给 kotpass 前 `copyOf()`，`finally` 只清零调用方缓冲区。JVM 用例证明成功、失败与仅密钥文件路径都会清零调用方副本。

### 2.3 临时源文件字节未清零

`ActiveVaultAccess.currentRevision()` 在没有 revision 探针时读取整份 KDBX 字节做 SHA-256，随后仅依赖 GC。

修复：`try { sha256(bytes) } finally { bytes.fill(0) }`。JVM 用例通过自定义 `bytesReader` 检查调用方缓冲区被清零。

### 2.4 密码进入 saved instance state

- `ActiveVaultUnlockActivity` 的 KDBX 密码使用 `rememberSaveable`，进程重建时可能写入系统保存的 Activity 状态。
- `MonicaInputMethodUi` 的生成密码使用 `rememberSaveable`。

修复：两处改为 `remember`；可见性、长度等非秘密状态保持可保存。源码守卫 JVM 用例断言这两处不再使用 `rememberSaveable`。

### 2.5 IME 撤销时未清空待删除文本缓存

IME 面板的删除撤销缓存可能包含目标应用字段原文（包括密码）。租约丢失、屏幕熄灭与 `onDestroy` 原先未清空该缓存。

修复：`handleLeaseLost()`、`handleScreenOff()` 与 `onDestroy()` 调用 `clearPendingDeleteUndo()`；`onDestroy()` 同时清空待恢复文本。源码守卫 JVM 用例断言三个位置均清理。

## 3. 设备验收

### 3.1 覆盖项 1：主进程死亡而 `:ime` 存活

测试：`Kdx04e5ImeProcessDeathDeviceTest#mainProcessSigkillLosesLeaseImmediatelyAndRestartDoesNotRestore`。

测试 APK 以 `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 构建，runner 真实运行在 `takagi.ru.monica:ime`，因此对主进程 `Os.kill(pid, SIGKILL)` 后 runner 仍存活并可观察生产客户端。

证据时间线（`/tmp/kdx04e5-ime-death.log`）：

```text
00:52:43.846  runner process=takagi.ru.monica:ime uid=10239 pid=26793
00:52:44.162  ActiveVaultUnlockBroker: request accepted uid=10239 pid=26793 database=282
00:52:51.439  client unlocked entries=2
00:52:51.790  SIGKILL main pid=27029
00:52:51.828  client lost lease
00:52:53.225  ActiveVaultUnlockBroker: request accepted (重启后的新请求)
00:52:55.128  client failed code=19 (UNLOCK_CANCELLED，测试主动 BACK 关闭新解锁界面)
```

断言结果：

- SIGKILL 后 `onLeaseLost` 在 20 秒内触发，`hasActiveLease()==false`、`currentSnapshot()==null`。
- 只读 `detail()` 与 `remainingLeaseMillis()` 均立即返回 `null`，不回退到缓存。
- 重启主进程后不恢复任何租约或快照。
- 重启后的新解锁请求仍必须再次弹出用户在场解锁界面；不会复用旧会话。

**是否为真实 LMK：否。** 本用例使用显式 `SIGKILL` 模拟主进程死亡，没有触发 Android `lowmemorykiller`，报告不把它称为 LMK。

### 3.2 覆盖项 2：低内存/系统杀进程模拟与重启不恢复

测试：`Kdx04e5ImeProcessDeathDeviceTest#simulatedReclaimDoesNotRestoreOldLeaseOrGrant`。

**明确标注为模拟：** 使用显式 `SIGKILL` 主进程模拟系统回收，不是 `lowmemorykiller` 事件，也不是 `am kill`/`am send-trim-memory`。主进程承载前台任务与绑定服务，`am kill` 不能单独定向该进程；`am send-trim-memory` 只触发内存回调，不保证杀进程。因此本检查点不声称直接触发 LMK。

证据（同一日志）：

```text
00:52:29.481  runner process=takagi.ru.monica:ime uid=10239 pid=26793
00:52:30.449  ActiveVaultUnlockBroker: request accepted database=281
00:52:41.126  SIGKILL main pid=26846
00:52:41.165  ActivityManager: Scheduling restart of crashed service
              takagi.ru.monica/.keepass.ActiveVaultUnlockBrokerService
00:52:42.543  SIMULATED_RECLAIM_OK lease=8fb75be0-f2ec-4305-8a09-84f7080a1bc7 disconnects=1
```

断言结果：

- 主进程死亡时 `:ime` 记录 reader 断连 1 次，且断连时租约仍处于活动状态。
- 对死 reader 的旧租约读取失败关闭（`postDeathReadFailedClosed=true`）。
- 重启主进程后 `:ime` 重新连接；旧租约返回 `UNKNOWN_LEASE` 或 `LOCKED`。
- 旧会话签发的 grant 重新兑换返回 `GRANT_INVALID`，不能跨主进程死亡重放。
- 重启后不恢复旧租约、会话或 grant。

补充环境事实：在后续设备回归期间，模拟器确实发生过一次真实 LMK（`00:59:01.129 lowmemorykiller` 杀死 `takagi.ru.monica:ime` pid 6008，`oom_score_adj 100`），导致一次测试环境断连。该事件不属于本检查点的受控用例，也不把受控 `SIGKILL` 称为 LMK。

### 3.3 覆盖项 3：真实最近任务滑除

测试：`Kdx04e5RecentsSwipeDeviceTest#staleTaskRecentsSwipeKeepsNewSessionAndCurrentSwipeRevokes`（`OK (1 test)`，21.7 s）。

使用系统真实 Overview（HOME + APP_SWITCH）、真实任务卡与注入滑动：

- 建立旧/新两个真实主任务，新任务打开 KDBX 并持有 `:ime` 租约。
- 滑除旧任务：旧任务消失，新任务、会话与租约保持。
- 滑除当前权威任务：会话与全部租约撤销，进程内 `onDestroy` 观察到撤销；重新启动不恢复会话或租约；旧租约继续失败关闭。
- 测试同时覆盖 `Kdx04RealLifecycleDeviceTest#realRecentsSwipeRevokesAllLeasesAndDoesNotRestore`（真实系统任务滑除后 `CODE_LOCKED`、旧 grant 不可签发、重启不恢复）。

### 3.4 覆盖项 4：CharArray/敏感字节清理审计

已修复并在 JVM 断言：

| 对象 | 处理 | 断言 |
| --- | --- | --- |
| KDBX 源文件临时字节 | SHA-256 后 `fill(0)` | `Kdx04e5SensitiveBufferTest` |
| 密钥文件调用方缓冲区 | 成功后 `fill(0)`；kotpass 收副本 | 成功/失败/仅密钥文件 3 条 |
| 解锁 Activity 密码 | `remember`，不进入 saved state | `Kdx04e5SensitiveStateGuardTest` |
| IME 生成密码 | `remember`，不进入 saved state | 源码守卫 |
| IME 删除撤销缓存 | 租约丢失、锁屏、`onDestroy` 清理 | 源码守卫 |

按 ADR 0005 如实记录的**不可保证清除边界**：

- Kotlin/JVM `String`（`ActiveVaultCredential.Password`、Compose 状态）不可变，无法原地清零；只能缩短引用生命周期。
- kotpass `Credentials`/`EncryptedValue` 内部缓冲区没有公开擦除 API；代码只清理自己持有的副本。
- 协程、Compose、Binder/Parcel、GC 复制、OS 页缓存与交换空间均可能保留瞬时副本。
- 已交付给外部应用/输入框的内容、日志与用户备份不在应用可撤回范围；本检查点未记录任何密码或秘密到日志。
- ADR 0005 明确不承诺抵抗已被完全控制的解锁进程或操作系统，也不承诺 JVM 内存的可靠物理擦除。

本检查点没有新增 `CharArray` 形式的秘密路径；现有生产秘密以 `String`（密码）和 `ByteArray`（KDBX/密钥文件）传递。

### 3.5 覆盖项 5：真实生物识别

**不适用/不实现。** ADR 0005 首版范围明确不提供生物识别快捷开库，也不为该能力持久化可重建开库能力的材料。本检查点未新增、未修改、未验收任何生物识别快捷开库能力，因此没有“真实生物识别快捷开库”设备用例可供执行。解锁界面中既有的生物识别按钮属于既有设备生物识别确认路径，不属于本检查点的快捷开库验收范围；模拟器未登记生物特征，本检查点也未对其作成功声明。

### 3.6 覆盖项 6：E-4 竞态与全部指定设备回归

最终构建按两种 instrumentation 目标分别运行并通过：默认主进程构建用于其余类；`Kdx04e5ImeProcessDeathDeviceTest` 必须使用 `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 的专用 `:ime` 构建，不能与默认构建混为一次运行。

| 设备测试类 | 结果 |
| --- | --- |
| `Kdx04e5ImeProcessDeathDeviceTest` | `OK (2 tests)`（专用 `:ime` 构建） |
| `Kdx04e5RecentsSwipeDeviceTest` | `OK (1 test)` |
| `Kdx04e4MainTaskRaceDeviceTest` | `OK (2 tests)` |
| `Kdx04RealLifecycleDeviceTest` | `OK (5 tests)` |
| `ActiveVaultAccessAuthorityDeviceTest` | `OK (7 tests)` |
| `Kdx04bLifecycleAndIpcDeviceTest` | `OK (5 tests)` |
| `Kdx04cRuntimeAndIpcDeviceTest` | `OK (5 tests)` |
| `Kdx04eUnlockBrokerDeviceTest` | `OK (7 tests)` |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` | `OK (3 tests)` |
| `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` | `OK (4 tests)` |
| **合计** | **41 个设备用例** |

E-4 的 2 个主任务竞态用例继续通过；真实生命周期 5/5、锁屏、0/1 分钟后台、负超时、显式锁定与进程重启语义未修改。`openVault` 在全部回归中均由用户在场解锁或既有授权路径完成，未出现因竞态返回 `Locked` 的失败。

## 4. 测试与构建命令

```bash
# JVM：KDX-04 全量 + 启动语义
./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest'
# BUILD SUCCESSFUL；14 个套件 83 个用例，failures=0、errors=0、skipped=0

# E5 主进程死亡验收（instrumentation 进入真实 :ime）
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest \
  -Pkdx04e5TargetProcesses=takagi.ru.monica:ime
adb -s emulator-5556 install -r app/build/outputs/apk/debug/<debug-apk>
adb -s emulator-5556 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w \
  -e class 'takagi.ru.monica.keepass.kdx04.Kdx04e5ImeProcessDeathDeviceTest' \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# OK (2 tests)

# 其余设备回归（默认主进程 instrumentation）
./gradlew :app:assembleDebugAndroidTest
adb -s emulator-5556 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w -e class '<test-class>' \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

日志：`/tmp/kdx04e5-ime-death.log`、`/tmp/kdx04e5-recents.log`（主机路径，未提交）。

### 4.1 测试基础设施取证

- `android:targetProcesses=":ime"` 会启动一个名字字面为 `:ime` 的进程，而不是 `takagi.ru.monica:ime`，生产调用者守卫因此正确返回 `CODE_CALLER_REJECTED (7)`。改用完整进程名 `takagi.ru.monica:ime` 后通过；未放宽生产守卫。
- `:ime` 中运行的 instrumentation 可以读取 `UiAutomation.rootInActiveWindow`，但 `UiAutomation.windows` 为空；`uiautomator dump` 又因 instrumentation 已注册 UiAutomation 而失败（`UiAutomationService ... already registered`）。设备用例因此通过 active window root 定位真实的解锁 Activity，并用注入输入驱动。
- shell `input text` 在快速注入时会丢字符（22 字符只到达 18 个）；改用带 120 ms 间隔的按键注入，并断言密码字段长度。
- `am instrument` 结束时系统会 force-stop 目标包，因此不能让“主进程死亡、`:ime` 存活”的观察依赖另一条 instrumentation 阶段；E5 用例必须让 runner 本身位于真实 `:ime`。
- 批次运行中的特殊环境失败：真实 LMK 杀掉 `:ime`；遗留 “Monica Icon Fixture” 测试 APK 任务卡干扰最近任务卡片选择；两类失败单独重跑均通过，均非生产回归。

## 5. 修改文件

生产/主源码：

- `app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt`
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt`
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt`
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockActivity.kt`
- `app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodUi.kt`
- `app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt`

仅 Debug / 测试基础设施：

- `app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt`（E5 断连、重连、失败关闭与租约跟踪探针）
- `app/src/androidTest/AndroidManifest.xml`（instrumentation `targetProcesses` 占位符）
- `app/build.gradle`（`kdx04e5TargetProcesses` 占位符，默认 `takagi.ru.monica`）

测试：

- `app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04e5SensitiveBufferTest.kt`（4）
- `app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04e5SensitiveStateGuardTest.kt`（5）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04e5ImeProcessDeathDeviceTest.kt`（2）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04e5RecentsSwipeDeviceTest.kt`（1）

文档：

- 本文件
- `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`

## 6. 未覆盖与剩余风险

- 未直接触发真实 `lowmemorykiller`；受控用例为显式 `SIGKILL` 并已标注为模拟。回归中观察到的一次真实 LMK 只作为环境证据记录。
- JVM `String`、kotpass 内部缓冲区、Binder/Parcel、GC/页缓存/交换空间不可可靠清零；ADR 0005 不承诺物理擦除。
- 真实生物识别快捷开库按 ADR 0005 不适用/不实现；既有设备生物识别确认路径未在本检查点验收。
- 仅在 Debug 模拟器（API 37、x86_64 + arm64 翻译）验收；未做 Release/R8、混淆 mapping、真机与真实低内存压力验收。
- KDX-05/06、正式业务/UI 实现未开始；数据源选型仍未决定；G1 不能判定通过。
