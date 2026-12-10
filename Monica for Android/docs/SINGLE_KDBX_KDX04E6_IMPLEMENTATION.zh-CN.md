# KDX-04-E-6 真实 LMK 直接触发与 Release/R8 收口

状态：本检查点已关闭 KDX-04 剩余两项验收缺口：由系统 `lowmemorykiller` 自行选择并杀死主进程或 `:ime` 的真实 LMK，以及 Release/R8 clean 构建、签名、安装与核心流程验收。父任务 KDX-04 保持 `进行中`，G1 仍不能判定通过；未开始 KDX-05/06，未做正式业务/UI 实现。

基线：`93c94b4c`（`no-bitwarden`，执行时 HEAD）。开始前 `git status --short` 无输出。

设备：`emulator-5556`，`sdk_gphone16k_x86_64`，API 37，`x86_64,arm64-v8a`（ARM 翻译），应用 UID `10239`。Debug 模拟器验收不构成真机通过；Release 也只在同一模拟器验收。

## 1. 本次目标与不变量

本检查点只关闭 KDX-04 的剩余证据缺口，不改变既有安全语义：

- 当前权威主任务被最近任务滑除或正常 `finish` 时，仍无条件撤销会话与全部租约。
- 0 分钟后台立即撤销、1 分钟窗口/边界、负超时、锁屏、显式锁定、进程重启语义不变。
- IME 解锁 Activity 交接例外仍仅在 `fromVaultUnlockActivity=true` 时生效。
- 旧任务延迟 `onDestroy` 继续被 MainActivity 实例登记令牌忽略。
- 不放宽任何既有测试断言，不引入测试专用生产旁路，不以“忽略所有 `onDestroy`”作为修复。
- LMK 必须是系统真实事件；不把 `kill -9`、`am kill`、`am send-trim-memory` 称为 LMK。

## 2. 取证与根因

### 2.1 LMK 可观测性与压力工具

设备为 production build，`adb root`、`dmesg` 不可用；但 `persist.sys.lmk.reportkills=true`、`init.svc.lmkd=running`，lmkd 以 tag `lowmemorykiller` 输出真实 kill 行（lmkd pid 302）：

```text
I lowmemorykiller: Kill '<process>' (<pid>), uid <uid>, oom_score_adj <adj> to free ...;
reason: min watermark is breached [and swap is low (...)]
```

只使用仅测试的独立压力生成器：NDK 编译的 x86_64 原生程序，分配并填充**不可压缩的匿名页**，只制造内存压力，不检查、不发送信号、不针对任何进程。它由 `adb shell` 启动，继承 `oom_score_adj=-1000`，因此 LMK 不会选中压力进程；由设备上的 guard shell 在目标 PID 从进程表消失后立即 `SIGTERM` 释放压力。

早期尝试用零填充页只能制造可压缩匿名内存：zram 把 2.4 GB 压进约 0.5 GB，`MemAvailable` 保持 1.8 GB，未触发 LMK。改为每页伪随机填充后，匿名页真正占用 RAM，随即可触发真实 min-watermark 击杀。该工具属于测试基础设施，未进入生产代码。

### 2.2 LMK 目标与进程重要性

- 主进程被杀场景：解锁完成后将主任务退到后台（默认自动锁定 5 分钟，`auto_lock_minutes=5`，租约在窗口内仍有效），系统把主进程降到 `oom_score_adj=100`，而 `:ime` instrumentation 进程为 `0`；LMK 按系统策略先选中主进程。
- `:ime` 被杀场景：主进程持有前台 MainActivity（adj `0`），`:ime` 调试客户端为绑定服务（adj `100`）；LMK 先选中 `:ime`。
- 两种场景都不使用 `kill`、`am kill` 或 trim 作为触发；被杀 PID 与 LMK 日志行由测试按精确 PID 断言。

## 3. 真实 LMK 验收

### 3.1 场景 A：主进程被杀而 `:ime` 存活

测试：`Kdx04e6RealLmkMainDeathDeviceTest#realLmkMainDeathLosesLeaseImmediatelyAndRestartDoesNotRestore`。测试 APK 以 `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 构建，runner 真实运行在 `takagi.ru.monica:ime`。

时间线与证据（`/tmp/kdx04e6-lmk-main.*`）：

```text
03:43:07.009  READY target=main main_pid=8481 ime_pid=8406 main_adj=100 ime_adj=0
              main_rss=377700kB ime_rss=516096kB
              杀前 meminfo: MemFree=125044kB MemAvailable=1605488kB SwapFree=427924kB
03:43:08.388  lmkd(302): Kill 'takagi.ru.monica' (8481), uid 10239,
              oom_score_adj 100 ... reason: min watermark is breached even after kill
03:43:08.423  client lost lease；loss_ms=1414
              杀后 meminfo: MemFree=1460896kB MemAvailable=2398024kB SwapFree=516336kB
```

断言结果：

- 主进程 PID 8481 从进程表消失；`:ime` PID 8406 存活。
- 租约在 1.4 秒内失败关闭：`hasActiveLease()==false`、`currentSnapshot()==null`。
- 只读 `detail()` 与 `remainingLeaseMillis()` 均返回 `null`，不回退缓存。
- 重启主进程后不恢复租约或快照；新的解锁请求再次弹出用户在场解锁界面。
- 测试按精确 PID 匹配到 lmkd 的 min-watermark kill 行，并断言 reason 含 `min watermark`。

**是否为真实 LMK：是。** 触发者为 Android `lowmemorykiller`（lmkd pid 302），非 SIGKILL/am kill/trim。

### 3.2 场景 B：`:ime` 被杀而主进程存活

测试：`Kdx04e6RealLmkImeDeathDeviceTest#realLmkImeDeathDoesNotLeaveUsableLeaseOrGrant`。使用默认主进程 instrumentation；主进程直接通过生产运行时开库，`:ime` 调试客户端取得 grant + lease。

时间线与证据（`/tmp/kdx04e6-lmk-ime.*`）：

```text
03:44:17.347  READY target=ime ime_pid=10307 main_pid=10170 ime_adj=100 main_adj=0
              ime_rss=302880kB main_rss=552520kB
              杀前 meminfo: MemFree=647008kB MemAvailable=1772996kB SwapFree=443976kB
03:44:20.188  lmkd(302): Kill 'takagi.ru.monica:ime' (10307), uid 10239,
              oom_score_adj 100 ... reason: min watermark is breached and swap is low
              (69456kB < 75104kB)
03:44:20.243  KILL_OBSERVED；loss_ms=2895
              杀后 meminfo: MemFree=2130300kB MemAvailable=2641992kB SwapFree=335744kB
```

断言结果：

- 主进程 PID 10170 在压力期间存活；前台主任务会话保持有效（`hasActiveSession()==true`）。
- 重新启动的 `:ime` 进程 PID 10707 与旧 PID 不同。
- 旧租约返回 `CODE_UNKNOWN_LEASE (5)`；不可用。
- 为旧 PID 签发、未兑换的 grant 在新进程中兑换返回 `CODE_GRANT_INVALID`。
- 新 `:ime` 进程的 tracked leases = 0、reader disconnects = 0，未继承任何快照或租约。
- 测试按精确 PID 匹配到 lmkd kill 行，并断言 reason 含 `min watermark`。

**是否为真实 LMK：是。** 系统在同一次压力事件中还击杀了其他缓存/系统进程；guard 在目标 PID 消失后立即释放压力，测试日志保留了目标进程的精确证据。

## 4. Release/R8 验收

### 4.1 首次构建失败与证据

命令与结果：

```bash
./gradlew clean assembleRelease --console=plain
# BUILD FAILED in 3m 57s；退出状态 1
```

R8 错误（完整日志 `/tmp/kdx04e6-release-r8-failure.log`）：

```text
ERROR: Missing classes detected while running R8.
ERROR: R8: Missing class com.squareup.moshi.adapters.PolymorphicJsonAdapterFactory
(referenced from: void com.microsoft.identity.deviceregistration.java.protocol.packer
.DeviceRegistrationProtocolMoshiSerializer.<clinit>())
```

AGP 自动生成的 `app/build/outputs/mapping/release/missing_rules.txt`（保存于 `/tmp/kdx04e6-missing_rules.txt`）：

```text
-dontwarn com.squareup.moshi.adapters.PolymorphicJsonAdapterFactory
```

根因：MSAL 8.3.2 的 deviceregistration Moshi 序列化器静态引用 `moshi-adapters` 传递类，而该 artifact 不在 classpath；调用链属于 OneDrive/KeePass 远程同步，当前分支 `FeatureFlags.ENABLE_KEEPASS_REMOTE_SYNC=false`。R8 `usage.txt` 显示该序列化器已被移除。

处置：仅在 `app/proguard-rules.pro` 加入 AGP 建议的 `-dontwarn`，不新增 keep 规则、不改 `proguard-android.txt` 为 optimize、不改变依赖。若未来重新启用 OneDrive/远程同步，应补齐 `moshi-adapters` 依赖而不是依赖该告警抑制。

### 4.2 最终构建与产物

```bash
./gradlew clean assembleRelease --console=plain
# BUILD SUCCESSFUL in 5m 12s；退出状态 0
```

| 项目 | 值 |
| --- | --- |
| Release APK | `app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-01.APK`（38 MB） |
| R8 mapping | `app/build/outputs/mapping/release/mapping.txt`（171 MB） |
| 其他 R8 产物 | `configuration.txt`、`seeds.txt`、`usage.txt`、`resources.txt` |
| versionName | `1.0.320-26102212-01` |

签名校验：

```bash
apksigner verify --verbose <release-apk>   # 退出状态 0
# Verified using v2 scheme (APK Signature Scheme v2): true
# v1/v3/v3.1/v4: false
apksigner verify --print-certs <release-apk>
# CN=Android Debug
# SHA-256: 579abf392d61b54ad8111dab6b3989d75ac0621b4c8dd347114438cc9c9e1e2d
```

**签名结论：非正式发布签名。** 产物使用仓库 `release` 变体现有的 debug keystore（`signingConfigs.debug`）签名，仅用于本机模拟器功能验证，不可用于分发。安装前已执行 `apksigner verify`，v2 校验通过。

### 4.3 安装、冷启动与核心流程

- `adb -s emulator-5556 install -r <release-apk>`：`Success`。Debug/Release 使用同一 debug keystore，签名无冲突；应用数据保留，未执行卸载、`pm clear` 或重置。
- 冷启动（force-stop 后 `am start`）：正常进入首次启动“设置主密码”界面，无 FATAL。
- 设置主密码：使用仅本机验收的测试数字密码（不记录到日志或本文档），两次输入一致后完成；随后跳过 7 步引导。
- 点击底部 `Pwd`：进入密码库页面（首次启动无 KDBX，列表为空），无 FATAL。
- `am force-stop` 后重启：显示“Enter your master password”；输入同一测试密码后成功解锁并回到主界面。
- 全程 `logcat` 未发现 `FATAL EXCEPTION`、`Process: takagi.ru.monica`、`ClassNotFoundException`、`NoSuchMethodError`、`VerifyError`、`NoClassDefFoundError`。

Release 运行期入口核对：

| 入口 | 证据 | 结论 |
| --- | --- | --- |
| Bitwarden | 设置搜索 `bitwarden` → `No settings found`；主界面与顶部菜单无入口 | 隐藏 |
| MDBX | 设置搜索 `mdbx` → `No settings found`；Developer Settings 仅日志/验证/开发者功能 | 隐藏 |
| 附近设备同步 | 顶部 More Options 仅 Display & grouping、Scan passkey QR、Common Account Info、Timeline、Recycle Bin、Archived；设置搜索无结果 | 隐藏 |
| KeePass 远程同步 | Database & Backup → Local KeePass Database 仅显示 `Local databases`（0 databases），无 WebDAV/OneDrive/Google Drive 来源 | 隐藏 |

说明：Database & Backup 页仍显示 `WebDAV Backup` 与 `OneDrive Backup`，它们是**应用级备份/恢复**（ADR 0002 保留能力），不是 KeePass 数据库远程来源；KeePass 页面本身没有远程来源入口。

### 4.4 截图限制与文本证据

本检查点曾尝试用 `android screen capture` 保存 Release 页面，但应用启用了 Screenshot Protection（`MainActivity` 的 `FLAG_SECURE`），产物全部为黑屏。**这些 PNG 不能作为界面视觉证据，也不代表空白页或崩溃。** 按 [AGENTS.md](../AGENTS.md) 第七节，入口隐藏与冷启动结论改以 uiautomator 文本为准；2026-10-22 的收口补证又用同一方式复核了 Release `1.0.320-26102212-06` 的冷启动文本与 logcat（见 [KDX-04 收口评审](SINGLE_KDBX_KDX04_CLOSURE_REVIEW.zh-CN.md) §5.4）。

### 4.5 历史 `:ime` 负圆角崩溃的后续处置

E-6 期间设备 Dropbox 保留了两条 2026-10-21 的 `:ime` `data_app_crash`（v1.0.320-26102112-19，Compose 负圆角）。该路径已在 2026-10-22 的收口补证中用受控 40dp `maxHeight` 在当前构建稳定复现，并仅在 `MonicaKeyboardLayout.kt` 加入键高下界 `coerceAtLeast(0.dp)`；新增 JVM/设备守卫测试，真实 IME 与 `:ime` 进程死亡类重跑通过。详见 [KDX-04 收口评审](SINGLE_KDBX_KDX04_CLOSURE_REVIEW.zh-CN.md) §5.5。

## 5. 回归

### 5.1 JVM

```bash
./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest'
# BUILD SUCCESSFUL；退出状态 0
# 14 个套件 / 83 个用例，failures=0、errors=0、skipped=0
```

### 5.2 设备

默认主进程 instrumentation（`am instrument`，非 `connectedDebugAndroidTest`）：

| 设备测试类 | 结果 |
| --- | --- |
| `Kdx04e4MainTaskRaceDeviceTest` | `OK (2 tests)` |
| `Kdx04RealLifecycleDeviceTest` | `OK (5 tests)` |
| `ActiveVaultAccessAuthorityDeviceTest` | `OK (7 tests)` |
| `Kdx04bLifecycleAndIpcDeviceTest` | `OK (5 tests)` |
| `Kdx04cRuntimeAndIpcDeviceTest` | `OK (5 tests)` |
| `Kdx04eUnlockBrokerDeviceTest` | `OK (7 tests)` |
| `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` | `OK (3 tests)` |
| `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` | `OK (4 tests)` |
| `Kdx04e5RecentsSwipeDeviceTest` | `OK (1 test)` |

`-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 构建：

| 设备测试类 | 结果 |
| --- | --- |
| `Kdx04e5ImeProcessDeathDeviceTest` | `OK (2 tests)` |
| `Kdx04e6RealLmkMainDeathDeviceTest` | `OK (1 test)`（真实 LMK，外部压力） |

默认构建下的 E6 IME 死亡用例：

| 设备测试类 | 结果 |
| --- | --- |
| `Kdx04e6RealLmkImeDeathDeviceTest` | `OK (1 test)`（真实 LMK，外部压力） |

合计：39（默认）+ 2（E5 `:ime`）+ 2（E6 LMK）= **43 个设备用例**。

### 5.3 环境噪声与重跑

- 模拟器在冷启动/高负载时 `input text` 会丢字符（实测 19/22、18/22、6/9、5/9）；失败用例在模拟器预热后整类重跑均通过。未放宽任何长度或安全断言。
- 本机镜像的 vendor UWB HAL（`/vendor/bin/hw/android.hardware.uwb-service`）持续 abort 重启，增加 CPU/Binder 负载，导致调试客户端 broker 绑定变慢并短暂返回 `CODE_LIFECYCLE_UNAVAILABLE (14)`；预热后 broker 类 7/7 通过。该 HAL 崩溃不属于应用 FATAL。
- 真实 LMK 会按系统策略连带杀死其他缓存/系统应用；必要时重启模拟器并重新安装 APK，所有最终通过结果均来自重启/预热后的独立运行。
- 测试侧 `meminfo()` 日志在 `:ime` runner 下为空；杀前/杀后 `/proc/meminfo` 由主机 guard 日志完整记录，故证据链完整。

## 6. 修改文件

生产/构建配置：

- `app/proguard-rules.pro`（仅新增 MSAL/deviceregistration 缺失类的 `-dontwarn`，附证据说明）

设备测试（仅 androidTest）：

- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04e6RealLmkMainDeathDeviceTest.kt`（1）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04e6RealLmkImeDeathDeviceTest.kt`（1）

文档：

- 本文件
- `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`

未修改：任何生产锁定/租约/授权语义、Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步代码、`proguard-android.txt`。**行为变化：E-6 当时无生产运行时行为变化；仅 R8 告警抑制与新增验收测试。**

> 2026-10-22 收口补证另在 `MonicaKeyboardLayout.kt` 增加了 IME 键高下界，用于修复上述历史负圆角崩溃；该改动不属于 E-6 范围，见 §4.5 与收口评审 §5.5。

## 7. 测试基础设施与命令

```bash
# 压力工具（仅测试；NDK x86_64，16 KB 页对齐）
x86_64-linux-android30-clang -O2 -Wl,-z,max-page-size=16384 \
  -Wl,-z,common-page-size=16384 -o /tmp/kdx04e6_pressure /tmp/kdx04e6_pressure.c
adb -s emulator-5556 push /tmp/kdx04e6_pressure /data/local/tmp/kdx04e6_pressure
adb -s emulator-5556 shell chmod 755 /data/local/tmp/kdx04e6_pressure

# 宿主编排：启动 instrumentation，等待 READY 标记，启动压力，
# 目标 PID 消失后立即 SIGTERM 压力进程，收集 guard/meminfo/logcat。
/tmp/kdx04e6_lmk_driver.sh \
  'takagi.ru.monica.keepass.kdx04.Kdx04e6RealLmkMainDeathDeviceTest' \
  'Kdx04e6LmkMain' main /tmp/kdx04e6-lmk-main

/tmp/kdx04e6_lmk_driver.sh \
  'takagi.ru.monica.keepass.kdx04.Kdx04e6RealLmkImeDeathDeviceTest' \
  'Kdx04e6LmkIme' ime /tmp/kdx04e6-lmk-ime
```

压力工具行为：`mmap(MAP_PRIVATE|MAP_ANONYMOUS)` 分块分配匿名页，以 xorshift 伪随机字填满以抵抗 zram 压缩；不读取/信号/杀死任何其他进程；`SIGTERM` 仅释放自身内存。设备 guard 以 `oom_score_adj=-1000` 运行，LMK 不会选择它。

证据路径（主机 `/tmp`，未提交）：

- `/tmp/kdx04e6-lmk-main.instrument.log`、`.guard.log`、`.lmk.log`、`.logcat.log`
- `/tmp/kdx04e6-lmk-ime.instrument.log`、`.guard.log`、`.lmk.log`、`.logcat.log`
- `/tmp/kdx04e6-release-r8-failure.log`、`/tmp/kdx04e6-missing_rules.txt`
- `/tmp/kdx04e6-release-launch.png`、`-pwd.png`、`-menu.png`、`-search-bitwarden.png`、`-search-mdbx.png`

## 8. 未覆盖与剩余风险

- 仅在 `emulator-5556`（API 37、x86_64 + arm64 翻译）验收；未做真机、真实低内存硬件或 Release/R8 下的 LMK 组合验收。
- Release 产物使用 debug keystore，**非正式发布签名**，不可分发；Release 验收未覆盖创建/解锁真实 KDBX 内容（首次启动库为空）。
- R8 对 MSAL deviceregistration 缺失类只做 `-dontwarn`；该路径当前由 `ENABLE_KEEPASS_REMOTE_SYNC=false` 隔离。若重新启用远程同步，必须补齐依赖并重新验收，不能把告警抑制当作功能可用。
- LMK 杀手由系统选择，会连带杀死其他应用并可能使模拟器不稳定；本检查点的受控证据只以目标 PID 的 lmkd 行为断言，不把连带击杀归因于应用。
- 输入注入与 UI 驱动在冷启动/高负载下存在环境性丢字符；最终结果均来自预热后的独立重跑，未修改任何生产语义或断言。
- Bitwarden/MDBX/附近同步/KeePass 远程同步通过设置搜索、主界面/菜单与 KeePass 页面缺失验证；未逐屏审计所有深层页面。
- KDX-04 父任务保持 `进行中`；G1 不能判定通过；KDX-05/06 未开始；数据源选型仍未决定。
