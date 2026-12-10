# 单 KDBX 直接解锁：KDX-04-E-4 实现记录（旧任务延迟销毁撤销新会话竞态修复）

状态：已实现并通过 Debug 编译、KDX-04 合计 71 个 JVM 用例、启动期设置语义 3 个 JVM 用例、新增竞态设备用例 2 个与全部指定设备回归（`Kdx04RealLifecycleDeviceTest` 5/5）。KDX-04 父任务保持 `进行中`；G1 不能判定通过。

日期：2026-10-22。
基线：`f13f7da3`（`no-bitwarden`，执行时 HEAD，工作区干净）；实现提交 `187db689`。
前置：[KDX-04-E-3 实现记录](SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

---

## 1. 检查点目标与结论

修复 E-3 遗留的生产竞态：旧任务残留的 `MainActivity` 延迟 `onDestroy` 会无条件调用 `ActiveVaultRuntime.onMainTaskRemoved()`，把新任务已经打开的库会话连同全部租约撤销，表现为 `openVault` 偶发返回 `Locked`。

| 结论 | 结果 |
| --- | --- |
| 竞态在生产代码中真实存在 | **成立**。两个真实系统任务并存时，销毁旧任务会把新任务的活动库会话从 `true` 变为 `false` |
| 根因位置 | `MainActivity.onDestroy` 的 `isFinishing && !isChangingConfigurations` 分支无条件触发撤销；运行时没有“当前权威主任务”身份 |
| 修复方式 | MainActivity 在 `onStart` 登记实例令牌；运行时只接受仍为当前权威的令牌执行无条件撤销 |
| 是否放宽既有断言 | **否**。未修改任何既有测试断言，未引入测试旁路，未改变 0/1/-1 分钟或 IME 交接语义 |
| taskId 方案 | 未采用。任务号可能复用、Activity 重建保持同一任务号、多窗口并存时“当前任务”不唯一；实例令牌按引用判定，不受这些影响 |

## 2. 根因取证

设备：`emulator-5556`（`sdk_gphone16k_x86_64`、Android API 37、应用 UID 10239）。修复前 APK 经 `adb install -r -t` 安装，以 `am instrument -w` 运行新增用例 `Kdx04e4MainTaskRaceDeviceTest`。

### 2.1 场景构造

新增设备用例通过真实系统路径构造两个主任务：

1. `HOME` 后以 `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK` 启动旧任务；`dumpsys`/日志显示其 taskId 为 505。
2. 再次 `HOME` 后以相同标志启动新任务；taskId 为 506，旧任务留在最近任务中。
3. 在新任务内通过正式 `ActiveVaultRuntime.open` 打开 KDBX，并创建真实 `:ime` 租约。
4. 在新会话存活期间移除旧任务（`finishAndRemoveTask`），等待其 `onDestroy`。

### 2.2 修复前结果

`Tests run: 1, Failures: 1`。日志 `/tmp/kdx04e4-prefix2-logcat.txt`、`/tmp/kdx04e4-prefix2-instrument.txt`：

```text
23:56:05.434 Kdx04e4Race: STARTED MainActivity task=505 session=false
23:56:07.381 Kdx04e4Race: STARTED MainActivity task=506 session=false
23:56:09.081 Kdx04e4Race: CYCLE 0 supersededTask=505 currentTask=506 sessionBeforeStaleDestroy=true
23:56:09.088 Kdx04e4Race: FINISH label=superseded cycle=0 instance=15384220 task=505 session=true
23:56:09.172 Kdx04e4Race: DESTROYED MainActivity task=505 finishing=true changingConfig=false session=false
23:56:10.013 TestRunner: java.lang.AssertionError: cycle 0: a stale MainActivity task destroy revoked the new session
```

同一时刻的 `dumpsys activity activities` 快照（由用例执行并写入 logcat，标签 `ACTIVITY_SNAPSHOT before-stale-destroy cycle=0`）显示任务 506 为 `topResumedActivity`，任务 505 仍作为独立根任务存在；系统 `WindowManager` 日志记录了两个任务各自 `Task{...#505}`/`Task{...#506}` 的创建与前后台切换。

### 2.3 代码路径

- `MainActivity.onDestroy()`：`isFinishing && !isChangingConfigurations` 时直接调用 `ActiveVaultRuntime.onMainTaskRemoved()`。
- `ActiveVaultRuntime.onMainTaskRemoved()`：调用协调器并清空缓存的 session/grants。
- `ActiveVaultLifecycleCoordinator.onMainTaskRemoved()` → `ActiveVaultAccessAuthority.onMainTaskRemoved()` → `lock()` → `revokeAllLocked()`：锁世代递增、清空会话与全部租约。

旧实例的 `isFinishing=true` 与“它是否仍是当前主任务”无关，因此新会话被误杀。

## 3. 生产代码改动

### 3.1 当前权威主任务登记（`ActiveVaultMainTaskRegistry.kt`，新增）

- `ActiveVaultMainTaskToken`：每实例登记生成一个对象；权威判定使用引用相等，令牌本身不可伪造复用。
- `ActiveVaultMainTaskRegistry`：
  - `register()`：返回新令牌并把它设为当前权威；
  - `consumeIfCurrent(token)`：只有传入令牌仍是当前权威时才返回 `true` 并清除当前登记；
  - `clear()`：仅用于测试重置。

### 3.2 运行时接线（`ActiveVaultRuntime.kt`）

- `registerMainActivityInstance()`：登记最近一次可见的 MainActivity。
- `onMainActivityDestroyed(token)`：令牌不是当前权威时记录 `Ignoring destroy of a superseded main task` 并直接返回；是当前权威时调用原有的无条件 `onMainTaskRemoved()`。
- `onMainTaskRemoved()` 保持原语义，供权威移除信号与既有测试直接驱动。
- `resetForTesting()` 额外清空登记。

### 3.3 MainActivity（`MainActivity.kt`）

- `onStart()`：每次实例可见时登记并保存令牌。这样同一实例重新回到前台也会重新成为权威，避免“切回旧任务后再滑除”漏撤销。
- `onDestroy()`：`isFinishing && !isChangingConfigurations` 时改为 `onMainActivityDestroyed(token)`；当前实例仍走无条件撤销，旧实例被忽略。

未修改 `ActiveVaultAccessAuthority`、超时判定、锁屏广播、IME 例外或 Manifest。

## 4. 不变量核对

| 不变量 | 结果 |
| --- | --- |
| 当前主任务最近任务滑除仍撤销会话与全部租约 | `Kdx04RealLifecycleDeviceTest#realRecentsSwipeRevokesAllLeasesAndDoesNotRestore` 通过（真实滑除，`revoked=true`）；新增用例亦验证当前任务移除后租约返回 `CODE_LOCKED` |
| 正常 finish 仍撤销 | 新增用例与既有 `Kdx04RealLifecycleDeviceTest` 通过 |
| 0 分钟后台立即撤销 | `backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground` 通过 |
| 1 分钟后台窗口与边界 | `backgroundOneMinuteKeepsLeaseInsideWindowAndExpiresAtBoundary` 通过 |
| 负超时不在后台失效 | `negativeTimeoutDoesNotExpireInBackground` 通过 |
| 锁屏撤销 | `ActiveVaultAccessAuthorityDeviceTest` + `Kdx04bLifecycleAndIpcDeviceTest` 12/12 |
| 进程重启不恢复 | 运行时初始化与既有 04-B/04-D 用例保持通过 |
| IME 解锁 Activity 交接例外 | 真实 IME 密码 3/3、面板 4/4、Broker 7/7 通过；例外仍仅在 `fromVaultUnlockActivity=true` 时生效 |
| 未引入测试旁路 | 登记/撤销均为生产路径；`resetForTesting` 仅清登记，不改变授权判定 |
| 未放宽断言 | 既有测试文件未修改 |

## 5. taskId 方案评估

未采用 taskId 作为权威判定，原因：

- **任务号复用**：任务移除后 Android 可复用同一 taskId，旧实例迟到的销毁可能匹配新任务。
- **实例重建**：配置变更/Activity 重建通常保留 taskId，无法区分同一任务内的新旧实例。
- **多窗口**：两个主任务可同时可见；taskId 无法表达“最近可见且应负责撤销”的唯一实例。

实例令牌按引用比较，并在每次 `onStart` 重新登记，直接对应“最近可见的主界面实例”。

## 6. 测试与夹具改动

- 新增 `ActiveVaultMainTaskRegistryTest`（4 个 JVM 用例）：仅最新令牌可消费、重新可见会取代另一任务、未知/缺失令牌不影响当前登记、`clear` 后旧令牌失效。
- 新增 `Kdx04e4MainTaskRaceDeviceTest`（2 个设备用例）：
  - `staleTaskDestroyDoesNotRevokeNewSession`：3 轮“旧任务 + 新任务 + 真实打开 KDBX + 真实 `:ime` 租约 + 旧任务移除”，断言新会话与租约保持，随后移除当前任务断言会话与租约撤销、重新前台不恢复；
  - `currentTaskRemovalStillRevokesSessionAndLeases`：单任务当前移除的基线语义。
- 未修改 `Kdx04RealLifecycleDeviceTest` 及其静默窗口；该窗口仍作为测试编排保留，不构成生产修复。

## 7. 验证结果

### 7.1 编译与 JVM

```bash
./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin --console=plain
# BUILD SUCCESSFUL

./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --console=plain
# BUILD SUCCESSFUL
```

结果：12 个套件 74 个用例（KDX-04 71 + 启动语义 3），`failures=0`、`errors=0`、`skipped=0`。

### 7.2 构建

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL
```

产物：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-04.APK`、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`。

### 7.3 设备（`emulator-5556`）

| 用例 | 结果 |
| --- | --- |
| `Kdx04e4MainTaskRaceDeviceTest`（新增） | `OK (2 tests)`，29.9 秒；连续复跑 `OK (2 tests)`，每轮 3 次旧任务销毁均被忽略 |
| `Kdx04RealLifecycleDeviceTest` | `OK (5 tests)`，86.3 秒；真实最近任务滑除 `revoked=true` |
| `ActiveVaultAccessAuthorityDeviceTest` + `Kdx04bLifecycleAndIpcDeviceTest` | `OK (12 tests)`，2.6 秒 |
| `Kdx04cRuntimeAndIpcDeviceTest` | `OK (5 tests)`，4.0 秒 |
| `Kdx04eUnlockBrokerDeviceTest` | `OK (7 tests)`，108.0 秒 |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` | 首次整类 2/3（UI 驱动未出现解锁窗口，窗口内无 broker 请求）；单方法重跑通过；整类重跑 `OK (3 tests)`，54.0 秒 |
| `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` | 首次整类 2/4（同类 UI 驱动失败）；整类重跑 `OK (4 tests)`，57.9 秒 |

修复后关键日志 `/tmp/kdx04e4-postfix-class-logcat.txt`、`/tmp/kdx04e4-race-second-logcat.txt`：

```text
CYCLE 0 supersededTask=507 currentTask=508 sessionBeforeStaleDestroy=true
ActiveVaultRuntime: Ignoring destroy of a superseded main task
DESTROYED MainActivity task=507 finishing=true changingConfig=false session=true
STALE_DESTROY_OK cycle=0 session=true
DESTROYED MainActivity task=508 finishing=true changingConfig=false session=false
CURRENT_DESTROY_REVOKED cycle=0
```

日志路径：`/tmp/kdx04e4-prefix2-logcat.txt`、`/tmp/kdx04e4-prefix2-instrument.txt`、`/tmp/kdx04e4-postfix-class-logcat.txt`、`/tmp/kdx04e4-postfix-class-instrument.txt`、`/tmp/kdx04e4-race-second-logcat.txt`、`/tmp/kdx04e4-race-second-instrument.txt`、`/tmp/kdx04e4-reallifecycle2-*.txt`、`/tmp/kdx04e4-04ab-*.txt`、`/tmp/kdx04e4-04d-*.txt`、`/tmp/kdx04e4-broker-*.txt`、`/tmp/kdx04e4-ime-password2-*.txt`、`/tmp/kdx04e4-ime-panel2-*.txt`。

## 8. 剩余风险与未覆盖

- 旧任务销毁仍会经过 `MainTaskSessionGuard.onMainTaskDestroyed`，可能把旧 `SessionManager` 标记为锁定；本检查点验证 `ActiveVaultRuntime` 会话不受影响，但旧会话标记的 UI 表现未纳入本次范围。
- IME 设备用例首次整类运行存在 UI 驱动偶发失败（失败窗口无 broker 请求），重跑通过；未修改测试断言。
- 真实生物识别、LMK 直接触发、主进程死亡而 `:ime` 存活、`CharArray` 清零仍未覆盖。
- 模拟器 Debug 验收不构成 Release/R8 或真机验收。
- KDX-04 父任务仍为 `进行中`；G1 不能判定通过。

下一检查点：由用户另行授权 KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入。
