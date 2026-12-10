# 单 KDBX 直接解锁：KDX-04-E-3 实现记录（真实生命周期失败根因、启动期设置语义与 IME 例外收敛）

状态：已实现并通过 Debug 编译、KDX-04 合计 67 个 JVM 用例、启动期设置语义 3 个 JVM 用例与全部指定设备用例（`Kdx04RealLifecycleDeviceTest` 5/5）；KDX-04 父任务保持 `进行中`；G1 不能判定通过。

日期：2026-10-22。
基线：`2b159ecb`（`no-bitwarden`，执行时 HEAD）；实现提交 `348cc6cf`。
前置：[KDX-04-E-2 实现记录](SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md)、[KDX-04-E IME 迁移设计](SINGLE_KDBX_KDX04E_IME_MIGRATION_DESIGN.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

---

## 1. 检查点目标与结论

E-2 把 `Kdx04RealLifecycleDeviceTest` 的失败归因于“MainActivity 启动期设置读取失败后回退 `AppSettings()` 默认 5 分钟”，但未确认根因。本检查点先取证、不改代码，结论如下：

| 结论 | 结果 |
| --- | --- |
| 启动期设置读取失败回退 5 分钟是失败原因 | **不成立**。日志中启动后 `STARTED ... timeout=0`，没有 DataStore/`startup_load_error` 记录；8 秒后的 `Auto-lock timeout updated to 5 minutes` 与 `TestRunner: failed` 同一毫秒，是 `tearDown` 恢复原值 |
| 真实根因 A | E-1 的 IME 租约例外（`ActiveVaultAccessAuthority.onApplicationBackgrounded`）在 `timeout == 0` 且存在任意活跃 IME 租约时不撤销，导致 `backgroundZero` 必现失败 |
| 真实根因 B | 整类运行时，测试刚写入 1/-1 后立即读 `settingsFlow.first()`，共享流可能仍回放旧值 5，`setAutoLock` 在断言处失败 |
| 真实根因 C | 上一测试任务残留的 `MainActivity.onDestroy` 可能在新库打开期间触发无条件的 `onMainTaskRemoved()`，导致 `openVault` 返回 `Locked` |

处理原则：未放宽任何测试断言；未删除或弱化 0 分钟自动锁定规则；把 E-1 的 IME 例外收敛到其设计初衷（解锁 Activity 交接），并修复启动期“读取失败不得写回默认值”的语义。

## 2. 取证证据

设备：`emulator-5556`（`sdk_gphone16k_x86_64`、Android API 37、x86_64 + arm64 翻译、应用 UID 10239）。APK 经 `adb install -r -t` 安装后以 `am instrument -w` 运行。

### 2.1 单跑 `backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground`

结果：`Tests run: 1, Failures: 1`，`Time: 8.345`，断言 `0-minute timeout did not revoke when the last activity stopped; probeStartedCount=0`。日志 `/tmp/kdx04e3-repro-logcat.txt`：

```text
16:02:22.354 Kdx04eProbe: SETUP marked=null original=5 settings=5 session=5
16:02:22.368 SessionManager: Auto-lock timeout updated to 0 minutes
16:02:22.822 Kdx04eProbe: STARTED takagi.ru.monica.MainActivity count=1 timeout=0 session=true
16:02:25.953 Kdx04eProbe: STOPPED takagi.ru.monica.MainActivity changingConfig=false count=0 timeout=0 session=true
16:02:30.625 SessionManager: Auto-lock timeout updated to 5 minutes
16:02:30.626 TestRunner: failed: backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground
```

`STARTED` 时超时仍为 0，证明启动期读取成功且没有覆盖设置；`STOPPED` 时 `session=true`，证明会话未在 0 分钟规则下撤销；5 分钟写入与失败同毫秒，是 `tearDown` 的恢复动作，而非 MainActivity 启动回退。

### 2.2 修复前整类运行

结果：`Tests run: 5, Failures: 2`，`Time: 25.611`。日志 `/tmp/kdx04e3-class-logcat.txt`：

```text
16:03:27.220 Auto-lock timeout updated to 0 minutes
16:03:27.419 Kdx04eProbe: STARTED MainActivity count=1 timeout=0 session=false
16:03:30.297 Kdx04eProbe: STOPPED MainActivity count=0 timeout=0 session=true
16:03:34.982 TestRunner: failed: backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground

16:03:35.061 Auto-lock timeout updated to 1 minutes
16:03:35.587 Auto-lock timeout updated to 5 minutes
16:03:35.588 TestRunner: failed: backgroundOneMinuteKeepsLeaseInsideWindowAndExpiresAtBoundary
    at ...Kdx04RealLifecycleDeviceTest.setAutoLock(Kdx04RealLifecycleDeviceTest.kt:368)
```

第二个失败发生在 `setAutoLock` 的 `settingsFlow.first()` 断言（`expected:<1> but was:<5>`）：DataStore 已写入 1，但共享流的回放值尚未更新。

### 2.3 根因 A 的代码路径

`ActiveVaultAccessAuthority.onApplicationBackgrounded` 原逻辑：

```kotlin
if (timeoutMillis == 0L) {
    val imeHold = imeLeaseHoldDeadlineLocked(atMillis)
    if (imeHold != null) {
        backgroundDeadlineMillis = minOf(imeHold, sessionExpiry)
        return
    }
    revokeAllLocked()
    return
}
```

测试在按 HOME 前已创建 IME 租约（默认 TTL 60 秒），因此命中 `imeHold` 分支；E 设计第 10 节要求“0 分钟超时在最后一个 Activity 停止时立即撤销”，而 E-1 记录 §6 把“存在活跃 IME 租约时推迟”登记为有意例外。两者冲突，且测试早于 E-1，未同步。

## 3. 生产代码改动

### 3.1 IME 例外收敛到解锁 Activity 交接

- `ActiveVaultAccessAuthority.onApplicationBackgrounded(atMillis, fromVaultUnlockActivity = false)`：只有 `fromVaultUnlockActivity == true` 时才评估 IME 租约持有；其他 Activity 退后台仍按 0 分钟立即撤销。
- `ActiveVaultLifecycleCoordinator.onApplicationBackgrounded(fromVaultUnlockActivity = false)` 透传该标志。
- `ActiveVaultAndroidLifecycleWiring.onActivityStopped` 以 `activity is ActiveVaultUnlockActivity` 判定。

这样保留 E-1 的真实目的：解锁 Activity 覆盖在目标应用之上，`finish()` 的瞬间不能误杀 IME 刚兑换的租约；但不再因为“任意 IME 租约存活”把 MainActivity 的 0 分钟撤销推迟到最长 60 秒。

### 3.2 启动期设置读取失败不再写回默认值

新增 `MainAppStartupSettings`：

- 读取成功：应用持久化的 `autoLockMinutes`，并在 `disablePasswordVerification` 为真时触发 bypass。
- 读取失败（`null`）：返回当前 `SessionManager` 超时，`disablePasswordVerification = false`，不调用任何写入或 bypass 回调。

`MainActivity` 启动 `LaunchedEffect` 改为：

```kotlin
val settingsSnapshot = runCatching { settingsManager.currentSettings() }.getOrNull()
```

失败时不再构造 `AppSettings()`，因此不会把默认 5 分钟写回 `SessionManager`，也不会触发 `unlockVaultForDeveloperBypass`。

### 3.3 权威设置快照

`SettingsManager.currentSettings()` 直接读取 `dataStore.data.first()` 并映射，避免 `settingsFlow`（`shareIn(replay = 1)`）在刚写入后回放旧值。启动路径使用该快照。

## 4. 测试与夹具改动

- `Kdx04RealLifecycleDeviceTest`
  - `setUp`、`setAutoLock`、`tearDown` 改用 `currentSettings()`；`setAutoLock` 仍断言最终值等于目标值，只增加等待共享流收敛的检查。
  - 生命周期探针新增 `destroyCount`；`launchMainActivity()` 在 top resumed 后等待 500 ms 生命周期静默窗口，避免上一任务残留实例的 `onDestroy` 在 `openVault` 期间撤销新会话。
  - 未改动任何既有断言，包括 0 分钟立即撤销、1 分钟边界、负超时不失效与最近任务滑除。
- `ActiveVaultLifecycleProviderTest` 新增 2 个 JVM 用例：
  - MainActivity 后台 + 活跃 IME 租约 + 0 分钟：立即撤销，旧租约返回 `Locked`。
  - 解锁 Activity 后台 + 活跃 IME 租约 + 0 分钟：持有到租约自身 TTL，到期后返回 `Expired`。
- `MainAppStartupSettingsTest` 新增 3 个 JVM 用例：读取失败不写超时、不触发 bypass；读取成功应用超时与 bypass；无 bypass 时不触发回调。

## 5. 验证结果

### 5.1 JVM

命令：

```bash
./gradlew testDebugUnitTest --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' \
  --tests 'takagi.ru.monica.keepass.kdx04.*'
```

结果：`BUILD SUCCESSFUL`，11 个套件共 70 个用例（KDX-04 67 + 启动语义 3），`failures=0`、`errors=0`、`skipped=0`。

### 5.2 设备（emulator-5556）

| 用例 | 结果 |
| --- | --- |
| `Kdx04RealLifecycleDeviceTest` | `OK (5 tests)`，88.8 秒；修复后首次整类运行出现 `negativeTimeout` 的 `openVault: Locked`，定位为残留 `MainActivity.onDestroy` 竞态，加入生命周期静默窗口后通过 |
| `ActiveVaultAccessAuthorityDeviceTest` + `Kdx04bLifecycleAndIpcDeviceTest` | `OK (12 tests)`，3.2 秒 |
| `Kdx04cRuntimeAndIpcDeviceTest` | `OK (5 tests)`，4.4 秒 |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` | `OK (3 tests)`，62.4 秒 |
| `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` | 首次整类运行 1 个 UI 驱动失败（`No editable window containing 'Unlock in Monica'`），单方法重跑 `OK (1 test)` 11.8 秒，整类重跑 `OK (4 tests)` 56.9 秒 |
| `Kdx04eUnlockBrokerDeviceTest` | `OK (7 tests)`，108.1 秒 |

构建与安装：

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
adb -s emulator-5556 install -r -t app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-02.APK
adb -s emulator-5556 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w -e class <类名> takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

日志：`/tmp/kdx04e3-repro-logcat.txt`、`/tmp/kdx04e3-class-logcat.txt`、`/tmp/kdx04e3-reallifecycle-pass2*.txt`、`/tmp/kdx04e3-04ab.txt`、`/tmp/kdx04e3-04d.txt`、`/tmp/kdx04e3-ime-password.txt`、`/tmp/kdx04e3-ime-panel*.txt`、`/tmp/kdx04e3-broker.txt`。

## 6. 未覆盖与后续

- **残留 Activity 撤销竞态**：生产代码中，旧任务 `MainActivity` 的延迟 `onDestroy` 仍可能撤销刚打开的新会话；本检查点只在测试编排中等待生命周期静默，未修改生产钩子。建议后续评估按任务身份限定 `onMainTaskRemoved()`。
- 真实最近任务滑除、LMK 直接触发、主进程死亡而 `:ime` 存活、真实生物识别、`CharArray` 清零。
- Release/R8、混淆 mapping 与真机 Release 验收；本检查点仅为 Debug 模拟器验收。
- 数据源选型仍未决定；G1 不能判定通过。

下一检查点：由用户另行授权残留 Activity 撤销竞态修复、KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入。
