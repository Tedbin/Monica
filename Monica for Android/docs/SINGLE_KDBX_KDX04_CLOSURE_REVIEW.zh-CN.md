# 单 KDBX 直接解锁：KDX-04 收口评审与 G1 前置复核（只读）

状态：**KDX-04 已完成（KDX-04-CLOSE-3，用户在本任务发起时确认收口）**。CLOSE-2 的补证与最小烟测均已复核；未修改生产锁定/租约/授权语义、Room schema/版本、共享 DAO、`FeatureFlags`、Gradle 或 Manifest。G1 仍**不可判定通过**；未开始 KDX-05/06。

日期：2026-10-22（初版评审 `ea17289b`；收口补证基线 `7b56f8ef`；收口确认基线 `94ed55f9`）。各次工作开始与结束时 `git status --short` 均无输出。

设备：`emulator-5556`，`sdk_gphone16k_x86_64`，Android API 37，ABI `x86_64,arm64-v8a`（ARM 翻译），应用 UID `10239`。以下均为模拟器结果，不构成真机通过，也不构成正式 Release 签名通过。

## 1. 执行摘要

| 问题 | 结论 |
| --- | --- |
| KDX-04 是否可收口 | **已完成（用户已确认收口）**。初版评审列出的三项最小补证均已完成：IME 负圆角路径已在当前构建定向复现并做最小下界修复，真实 IME 类重跑通过；Release 冷启动 uiautomator 文本与 logcat 已归档；文档不一致已修正。Release 解锁复验按用户选择跳过，列为剩余风险，不作为收口阻断项。CLOSE-3 已复核文档与 HEAD `94ed55f9` 一致，并完成 Release 安装/冷启动/IME 守卫最小烟测。 |
| G1 是否可判定通过 | **不可判定通过**。5 项 G1 条件中，显式凭据、IME 受限授权、提交与凭据变更原型已有证据；但“活动内容不经原持久化投影泄露”仍缺真实内容/已选数据源证据，正式提交/恢复与凭据变更也未接入。不能以 KDX-04 的设备通过替代 G1。 |
| KDX-04 状态 | `已完成`（用户确认收口；CLOSE-3 烟测通过）。 |
| G1 状态 | 不判定通过。 |

本次补证重跑结果（详见 §10）：

- JVM：规定命令退出状态 0；14 个套件、83 个用例（KDX-04 80 + 启动语义 3），`failures=0`、`errors=0`、`skipped=0`。另新增 `ImeKeyHeightTest` 2 个用例，单独运行通过。
- IME 崩溃路径：在 `emulator-5556` 上以 40dp 可用高度约束当前 HEAD 的 `MonicaKeyboard`，稳定复现 `IllegalArgumentException: Corner size in Px can't be negative`（`topStart=-3.0...`），与 2026-10-21 的两条 `:ime` Dropbox 崩溃同类同路径；加入最小高度下界后同一用例 `OK (1 test)`。
- 设备：默认主进程构建运行 10 个类、41 个用例；其中 `Kdx04RealLifecycleDeviceTest` 首次整类出现 1 次 recents 滑动手势驱动失败，单类复跑 `OK (5 tests)`；专用 `:ime` 构建运行 `Kdx04e5ImeProcessDeathDeviceTest`，首次因解锁输入注入丢字符失败 2/2，复跑 `OK (2 tests)`。最终有效证据为 43 个设备用例；未重跑真实 LMK，引用 E-6 归档。
- Release：`clean assembleRelease` 4m51s、退出 0；v2 签名、debug 证书、mapping 与安装哈希复核通过；重新安装后冷启动进入 `Enter your master password`，uiautomator 文本已归档，`FATAL EXCEPTION` 计数 0，Dropbox 无新增崩溃。按用户选择跳过“输入主密码解锁”复验。

## 2. 证据清单

| 检查点 | 交付/证据 | 结果与路径 |
| --- | --- | --- |
| KDX-04-A | 显式复合凭据、会话发布、主/请求租约分离、锁世代 | [KDX-04-A 记录](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)；19 JVM + 7 设备（`emulator-5554`、API 35） |
| KDX-04-B | 锁屏、后台超时、任务移除、进程重启、跨进程撤销 | [KDX-04-B 记录](SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md)；7 JVM + 5 设备，含真实 `ACTION_SCREEN_OFF` 与 `am force-stop` 回收模拟；明确未触发 LMK |
| KDX-04-C | 生产生命周期接线设计与正式 IPC 契约评审 | [生命周期设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)、[IPC 评审](SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md)；设计完成，未在 C 阶段实现 |
| KDX-04-D | 主进程唯一运行时、生产生命周期接线、同 UID 非导出 AIDL | [KDX-04-D 记录](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)；13 新增 JVM、5 设备；JVM 累计 39 |
| KDX-04-E-1 | 正式开库入口、解锁 Broker、真实 IME PASSWORDS 租约 | [KDX-04-E-1 记录](SINGLE_KDBX_KDX04E1_UNLOCK_BROKER_IMPLEMENTATION.zh-CN.md)；JVM 54、新增设备 10（Broker 7 + 真实 IME 3） |
| KDX-04-E-2 | AUTHENTICATORS/DOCUMENTS 面板租约迁移 | [KDX-04-E-2 记录](SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md)；JVM 65、真实 IME 面板 4 |
| KDX-04-E-3 | 修正生命周期测试根因、启动设置语义、IME 例外收敛 | [KDX-04-E-3 记录](SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md)；JVM 67 + 启动 3、生命周期 5/5 |
| KDX-04-E-4 | 旧任务延迟 `onDestroy` 撤销新会话竞态修复 | [KDX-04-E-4 记录](SINGLE_KDBX_KDX04E4_IMPLEMENTATION.zh-CN.md)；JVM 71、新增竞态设备 2 |
| KDX-04-E-5 | 主进程 SIGKILL、系统回收模拟、真实最近任务、敏感缓冲 | [KDX-04-E-5 记录](SINGLE_KDBX_KDX04E5_IMPLEMENTATION.zh-CN.md)；JVM 80、设备 41；显式标注 SIGKILL 非 LMK |
| KDX-04-E-6 | 真实 LMK 两场景、Release/R8、签名与入口隐藏 | [KDX-04-E-6 记录](SINGLE_KDBX_KDX04E6_IMPLEMENTATION.zh-CN.md)；JVM 80 + 启动 3、设备 43 |

原始证据路径（主机 `/tmp`，未提交）：

- LMK：`/tmp/kdx04e6-lmk-main.{instrument,guard,lmk,logcat}.log`、`/tmp/kdx04e6-lmk-ime.{instrument,guard,lmk,logcat}.log`
- E-5 `:ime` 最终归档：`/tmp/kdx04e6-e5-final.log`（`OK (2 tests)`）、`/tmp/kdx04e6-e5-instr3.log`
- Release 构建：`/tmp/kdx04e6-release-r8-failure.log`、`/tmp/kdx04e6-release-build2.log`、`/tmp/kdx04e6-missing_rules.txt`
- Release 文本：`/tmp/kdx04e6-release-settings-texts.txt`
- 本次复核：`/tmp/kdx04close-jvm.log`、`/tmp/kdx04close-dev-summary.log`、`/tmp/kdx04close-dev-*.log`、`/tmp/kdx04close-coldstart.xml`

## 3. 文档与 tracker 一致性核对

### 3.1 用例数量

| 检查点 | JVM 声明 | JVM 核对 | 设备声明 | 设备核对 |
| --- | --- | --- | --- | --- |
| KDX-04-A | 19 | 当前 `ActiveVaultAccessAuthorityTest` 为 20，E-2 后增加 1；E-1 的 19 是当时快照 | 7 | 源文件 7 |
| KDX-04-B | +7 | `ActiveVaultLifecycleTest` 7 | +5 | 源文件 5 |
| KDX-04-D | +13，累计 39 | 19+6+5+7+2=39 | +5，累计 17 | 源文件 5 |
| E-1 | 54 | 19+6+5+7+2+9+6=54 | 新增 10 | Broker 7 + 真实 IME 3 |
| E-2 | 65 | 54+11=65 | 新增 4 | 面板 4 |
| E-3 | 67 + 启动 3 | 65+2=67 | 5/5 生命周期 | 源文件 5 |
| E-4 | 71 + 启动 3 | 67+4=71 | 新增 2 | 源文件 2 |
| E-5 | 80 + 启动 3 | 71+4+5=80 | 41 | 2+1+2+5+7+5+5+7+3+4=41 |
| E-6 | 80 + 启动 3 | 本次 XML：14 套件 / 83 用例 | 43 | 39 默认 + 2 E-5 `:ime` + 2 E-6 LMK |

本次 JVM XML 明细：`ActiveVaultAccessAuthorityTest` 20、`ActiveVaultGrantStoreTest` 6、`ActiveVaultLifecycleProviderTest` 7、`ActiveVaultLifecycleTest` 7、`ActiveVaultMainTaskRegistryTest` 4、`ActiveVaultProcessIdentityTest` 2、`Kdx04e5SensitiveBufferTest` 4、`Kdx04e5SensitiveStateGuardTest` 5、`Kdx04eBrokerStateTest` 9、`Kdx04eImeLeaseStateTest` 7、`Kdx04ePanelFixtureGeneratorTest` 1、`Kdx04ePanelLeaseFixtureTest` 3、`Kdx04ePanelProjectionTest` 5、`MainAppStartupSettingsTest` 3；合计 83。

设备源文件方法数：`ActiveVaultAccessAuthorityDeviceTest` 7、`Kdx04bLifecycleAndIpcDeviceTest` 5、`Kdx04cRuntimeAndIpcDeviceTest` 5、`Kdx04RealLifecycleDeviceTest` 5、`Kdx04e4MainTaskRaceDeviceTest` 2、`Kdx04e5RecentsSwipeDeviceTest` 1、`Kdx04eUnlockBrokerDeviceTest` 7、`Kdx04eRealImePasswordDeviceTest` 3、`Kdx04eRealImePanelDeviceTest` 4、`Kdx04e5ImeProcessDeathDeviceTest` 2、`Kdx04e6RealLmkMainDeathDeviceTest` 1、`Kdx04e6RealLmkImeDeathDeviceTest` 1；合计 43。数量口径一致。

### 3.2 类名、包名与构建参数

- 真实 IME 测试类实际位于 `takagi.ru.monica.ime`：
  - `takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest`（3）
  - `takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest`（4）
- E-1 §7.3 与 E-6 §5.2 已写全包名；E-2/E-3/E-4/E-5 文档与部分 tracker 记录使用短类名，未写包名。短名本身不与实际位置矛盾，但不利于按类执行，建议统一补全。
- `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 与 `app/build.gradle`、`app/src/androidTest/AndroidManifest.xml` 的占位符一致；E-5/E-6 主进程死亡用例在 `setUp` 中明确断言 runner 进程为 `<package>:ime`。使用字面 `:ime` 会被生产调用者守卫拒绝，文档已说明。
- 设备序列号：E-1 为 `emulator-5554`，E-2 起为 `emulator-5556`；E-2 已记录 `emulator-5554` 无法注入触摸，属于环境迁移。E-1 的真实 IME 用例在 5554 通过，而 E-2 称 5554 无法触摸，二者不构成数量矛盾，但缺少对 E-1 输入方式的说明，建议补一句“E-1 未依赖触摸注入”。
- E-6 的 PID/时间线与原始日志一致：
  - 主进程死亡：lmkd `302`，主进程 `8481`（adj 100），`:ime` `8406`（adj 0），`loss_ms=1414`；
  - `:ime` 死亡：lmkd `302`，`:ime` `10307`（adj 100），主进程 `10170`（adj 0），`loss_ms=2895`，新 `:ime` `10707`。

### 3.3 发现的文档不一致（均已在 KDX-04-CLOSE-2 修正）

1. E-2 文档内部失败数不一致：表格写 `Kdx04RealLifecycleDeviceTest`“5 个用例中 3 个在整类运行失败”，tracker 的 E-2 记录与 E-3 记录写“2 个失败”。E-3 §2.2 的复现也为 `Tests run: 5, Failures: 2`。应以 2 为准，修正 E-2 表格。
2. E-2 §4.1 将失败归因于“启动期 DataStore 读取失败回退默认 5 分钟”。E-3 已证明该归因不成立（5 分钟写入是 `tearDown` 恢复）。E-2 文档未标注“已被 E-3 取代”，读者可能引用错误根因。
3. E-2 §4.1 写“该用例在 E-1 记录中通过于另一台设备”，但 E-1 文档没有 `Kdx04RealLifecycleDeviceTest` 的记录；该说法缺少出处。
4. E-1 §6 仍把“存在活跃 IME 租约即推迟 0 分钟撤销”写成当前例外；E-3 已把例外收敛为仅 `fromVaultUnlockActivity=true`。E-1 文档未加“已被 E-3 修正”标注。
5. E-5 §3.6 表头写“最终构建（默认主进程 instrumentation）上逐类运行”，但表中包含必须使用 `-P...:ime` 构建的 `Kdx04e5ImeProcessDeathDeviceTest`。E-6 §5.2 已按默认 39 + `:ime` 2 + LMK 2 重新表述；E-5 表头应注明“默认构建 + 专用 :ime 构建”。
6. `Kdx04RealLifecycleDeviceTest`（5 个设备用例）由提交 `71421276` 引入，但 tracker 没有独立的“真实生命周期设备验收”检查点记录；E-2 之后才在回归表中出现。这使 43 个设备用例中的 5 个缺少创建时的验收记录，建议补一条历史记录或在 E-2/E-3 中注明来源。
7. 证据可追溯性：E-6 的 Release 截图（`/tmp/kdx04e6-release-*.png`）全部为黑屏，原因是应用启用了 Screenshot Protection（`MainActivity.kt` 的 `FLAG_SECURE`）。这些 PNG 不能作为界面视觉证据；E-6 的 `-settings-texts.txt` 与本次 uiautomator 文本才是有效证据。

## 4. 不变量核对

| 不变量 | 代码/测试证据 | 结论 |
| --- | --- | --- |
| 当前权威主任务被最近任务滑除或正常 `finish` 时无条件撤销 | `MainActivity.onStart` 登记实例令牌，`onDestroy` 仅当前权威调用撤销（`MainActivity.kt:403-420`；`ActiveVaultRuntime.kt:286-303`）；`Kdx04e4MainTaskRaceDeviceTest`、`Kdx04e5RecentsSwipeDeviceTest`、`Kdx04RealLifecycleDeviceTest` 通过 | 成立 |
| 旧任务延迟 `onDestroy` 被令牌忽略 | `ActiveVaultMainTaskRegistry.consumeIfCurrent` 引用比较；E-4 复现旧任务 505 销毁后新任务 506 会话保持，日志 `Ignoring destroy of a superseded main task` | 成立 |
| 0 分钟后台立即撤销 | `ActiveVaultAccessAuthority.onApplicationBackgrounded` 的 `timeoutMillis == 0` 分支；`backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground` 与 JVM provider 用例通过 | 成立 |
| 1 分钟窗口与边界 | 截止时间 `atMillis + timeout`，前台到达/超过截止时间过期；`backgroundOneMinuteKeepsLeaseInsideWindowAndExpiresAtBoundary` 通过 | 成立 |
| 负超时不在后台失效 | `timeoutMillis < 0` 直接返回，不设截止时间；`negativeTimeoutDoesNotExpireInBackground` 通过 | 成立 |
| 锁屏撤销且解锁不恢复 | `ACTION_SCREEN_OFF` → `onScreenLocked`，`SCREEN_ON`/`USER_PRESENT` → 空操作；真实锁屏广播用例与 JVM 用例通过 | 成立 |
| 显式锁定撤销 | `lock()` → `revokeAllLocked()`；`explicit lock clears the live session indicator` 通过 | 成立 |
| 进程重启不恢复 | 运行时内存状态为空，`onProcessRestart` → `lock()`；无持久化会话读取 | 成立 |
| IME 解锁 Activity 交接例外仅 `fromVaultUnlockActivity=true` | `ActiveVaultAndroidLifecycleWiring.onActivityStopped` 以 `activity is ActiveVaultUnlockActivity` 判定；`ActiveVaultAccessAuthority.onApplicationBackgrounded` 仅在该标志为真时评估 IME 租约（`ActiveVaultAccessAuthority.kt:433-466`）；两个 JVM 用例分别覆盖 MainActivity 立即撤销与解锁 Activity 持有到租约 TTL | 成立 |
| 旧兼容认证不得授权新模式 | 解锁 Broker 用例与真实 IME 用例验证旧 `SessionManager`/`SecondarySessionManager` 标记不签发 grant、不授权 PASSWORDS/面板 | 成立 |
| Bitwarden 入口隐藏 | `FeatureFlags.ENABLE_BITWARDEN=false`；Release 设置搜索 `bitwarden` → `No settings found` | 成立 |
| MDBX 入口隐藏 | `FeatureFlags.ENABLE_MDBX=false`；Release 设置搜索 `mdbx` → `No settings found`；More Options 无 MDBX | 成立 |
| 附近设备同步入口隐藏 | `FeatureFlags.ENABLE_NEARBY_SYNC=false`；Release 设置搜索 `nearby` → `No settings found`；More Options 仅 Display & grouping、Scan passkey QR、Common Account Info、Timeline、Recycle Bin、Archived | 成立 |
| KeePass 远程同步入口隐藏 | `FeatureFlags.ENABLE_KEEPASS_REMOTE_SYNC=false`；Release 的 KeePass 页面仅 `Local databases`/`0 databases`，无 WebDAV/OneDrive/Google Drive 来源；Database & Backup 中的 WebDAV/OneDrive 是应用级备份，按 ADR 0002 保留 | 成立 |
| 未修改 Room schema/版本、共享 DAO、FeatureFlags | 本次评审只读；当前 HEAD 与 E-6 文档一致，`git status` 干净 | 成立 |

## 5. E-6 LMK 与 Release 证据复核

### 5.1 真实 LMK：主进程被杀而 `:ime` 存活

原始证据：`/tmp/kdx04e6-lmk-main.lmk.log`、`.guard.log`、`.instrument.log`。

```text
03:43:07.009 READY target=main main_pid=8481 ime_pid=8406 main_adj=100 ime_adj=0
             main_rss=377700kB ime_rss=516096kB
             杀前 MemFree=125044kB MemAvailable=1605488kB SwapFree=427924kB
03:43:08.388 lmkd(302): Kill 'takagi.ru.monica' (8481), uid 10239,
             oom_score_adj 100 ... reason: min watermark is breached even after kill
03:43:08.419 client lost lease；loss_ms=1414
             杀后 MemFree=1460896kB MemAvailable=2398024kB SwapFree=516336kB
```

- 触发者为系统 `lowmemorykiller`（lmkd PID 302），不是 `kill -9`、`am kill` 或 trim；压力进程以 `adb shell` 身份运行且不针对目标进程。
- 测试源码 `Kdx04e6RealLmkMainDeathDeviceTest` 断言：租约丢失、`hasActiveLease=false`、`currentSnapshot=null`、`detail=null`、`remainingLeaseMillis=null`；重启主进程不恢复；新请求再次要求用户在场解锁。
- instrument 结果：`OK (1 test)`，23.423 秒，退出状态 0。
- 该场景的 2.1 MB logcat 中 `FATAL EXCEPTION` 计数为 0。

**结论：真实 LMK，证据成立。**

### 5.2 真实 LMK：`:ime` 被杀而主进程存活

原始证据：`/tmp/kdx04e6-lmk-ime.lmk.log`、`.guard.log`、`.instrument.log`。

```text
03:44:17.347 READY target=ime ime_pid=10307 main_pid=10170 ime_adj=100 main_adj=0
             ime_rss=302880kB main_rss=552520kB
             杀前 MemFree=647008kB MemAvailable=1772996kB SwapFree=443976kB
03:44:20.188 lmkd(302): Kill 'takagi.ru.monica:ime' (10307), uid 10239,
             oom_score_adj 100 ... reason: min watermark is breached and swap is low
             (69456kB < 75104kB)
03:44:20.243 KILL_OBSERVED；loss_ms=2895
             杀后 MemFree=2130300kB MemAvailable=2641992kB SwapFree=335744kB
03:44:28.291 OLD_LEASE_AFTER_IME_DEATH code=5
03:44:28.300 IME_RESTART new_pid=10707 old_lease_code=5 session=true
```

- 测试源码断言：主进程会话保持；旧租约返回 `UNKNOWN_LEASE (5)`；为旧 PID 签发、未兑换的 grant 在新进程兑换返回 `GRANT_INVALID`；新进程 tracked leases=0、reader disconnects=0。
- instrument 结果：`OK (1 test)`，16.625 秒，退出状态 0。
- 该场景的 2.1 MB logcat 中 `FATAL EXCEPTION` 计数为 0。

**结论：真实 LMK，证据成立。**

### 5.3 Release/R8 产物与签名

| 项目 | 复核结果 |
| --- | --- |
| 首次构建 | `clean assembleRelease` 退出 1，3m57s；R8 缺 `com.squareup.moshi.adapters.PolymorphicJsonAdapterFactory`，引用方为 MSAL `DeviceRegistrationProtocolMoshiSerializer`；AGP `missing_rules.txt` 建议单条 `-dontwarn` |
| 最终构建 | `clean assembleRelease` `BUILD SUCCESSFUL in 5m12s`，退出 0 |
| APK | `app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-01.APK`，38 MB，SHA-256 `93545f102cd0f496292688ace6b9ae27cf968093caf4c478b61e1425af2f35d3` |
| mapping | `app/build/outputs/mapping/release/mapping.txt`，171 MB；同目录存在 `configuration.txt`、`seeds.txt`、`usage.txt`、`resources.txt` |
| 签名 | `apksigner verify` 退出 0；v2=true，v1/v3/v3.1/v4=false；证书 `CN=Android Debug`，SHA-256 `579abf392d61b54ad8111dab6b3989d75ac0621b4c8dd347114438cc9c9e1e2d` |
| 签名性质 | **非正式发布签名**，仅用于模拟器功能验证，不可分发 |
| 安装一致性 | 复核时设备已安装的 Release `base.apk` SHA-256 与本地产物相同 |

### 5.4 Release 流程与入口隐藏

本次补证复核（KDX-04-CLOSE-2）：

- 在包含 IME 下界修复的当前代码上重新执行 `./gradlew clean assembleRelease --console=plain`：`BUILD SUCCESSFUL in 4m 51s`，退出 0。
- 新产物：`app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-06.APK`（38 MB），SHA-256 `c28e552288a1b07ea82ed3fa6a02ed543b5eaad12e4ddcedc8177a304e1ac8a0`；`apksigner verify` 退出 0，v2=true，v1/v3/v3.1/v4=false，证书仍为 `CN=Android Debug`（SHA-256 `579abf39...`）；mapping 171 MB，`configuration.txt`/`seeds.txt`/`usage.txt`/`resources.txt` 齐全。
- 重新安装（`adb install -r -d`，Success）后 `am force-stop` + `am start`；设备安装的 `base.apk` SHA-256 与本地产物一致（`c28e5522...`），versionName `1.0.320-26102212-06`。
- 冷启动 uiautomator 文本：`Monica` / `Enter your master password` / `Master Password` / `Show password` / `Unlock` / `Forgot Password?`；`FATAL EXCEPTION` 计数 0；Dropbox 仅保留 2026-10-21 两条历史 `:ime` 崩溃，无新增 `data_app_crash`/`data_app_anr`。证据：`/tmp/kdx04close2-coldstart.xml`、`/tmp/kdx04close2-release-logcat.txt`。
- 解锁复验：用户明确选择“跳过解锁验证”，因此本次未输入主密码、未执行 `pm clear`、未猜测或绕过解锁。“输入密码解锁、点击 Pwd、force-stop 后再次解锁”仍引用 E-6 的操作记录，未独立重做，已列入 §8 剩余风险。
- 入口隐藏（uiautomator 文本，非截图）：
  - 设置搜索 `bitwarden`、`mdbx`、`nearby` 均得到 `No settings found` / `Try another keyword`；
  - 顶部 More Options 仅 `Display & grouping`、`Scan passkey QR`、`Common Account Info`、`Timeline`、`Recycle Bin`、`Archived`；
  - `Database & Backup` 页面可见 `Local KeePass Database`、`WebDAV Backup`、`OneDrive Backup`；进入 `Local KeePass Database` 后仅 `Storage Location` / `Local databases` / `0 databases`，无远程来源连接入口。
- 截图说明：`/tmp/kdx04e6-release-*.png` 均为黑屏，原因是应用的 Screenshot Protection（`MainActivity.kt` 中 `FLAG_SECURE`）生效；这不是空白页或崩溃。按 [AGENTS.md](../AGENTS.md) 第七节，截图不能作为视觉证据，必须使用 uiautomator 文本；E-6 文档应补充这一说明。
- 未保存 E-6 Release 阶段的 logcat 归档；文档中的“全程无 FATAL”目前只能由本次冷启动 0 FATAL、本次 39 个设备用例 0 FATAL 与 E-6 操作记录共同支持，缺少当时 Release 解锁阶段的原始 logcat。

### 5.5 历史 `:ime` 崩溃：定向复核与最小修复（已完成）

设备 Dropbox 中保留了 E-6 之前的两条崩溃：

```text
2026-10-21 13:42:39 data_app_crash
Process: takagi.ru.monica:ime
Package: takagi.ru.monica v12 (1.0.320-26102112-19)
java.lang.IllegalArgumentException: Corner size in Px can't be negative
(topStart = -9.0, topEnd = -9.0, bottomEnd = -9.0, bottomStart = -9.0)!
  at androidx.compose.foundation.shape.CornerBasedShape.createOutline

2026-10-21 13:52:38 data_app_crash（同一异常、同一版本、PID 不同）
```

- 该崩溃发生在 E-2 前后的 `:ime` 构建（`26102112-19`），E-1～E-6 文档原未记录；本次已补齐。
- 当前布局在 `MonicaKeyboardLayout.kt:62`（补证前）使用 `height = (maxHeight - 24.dp) / 4`，`:195` 使用 `RoundedCornerShape(if (capsule) height / 2 else 8.dp)`，无下限保护；代码自 2026-09-28 提交 `49c6faba` 起存在，不是 KDX-04 引入。
- **复现（当前 HEAD `7b56f8ef`）**：新增设备用例 `takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest`，在 Compose 测试中把 `MonicaKeyboard` 的可用高度约束为 40dp（受控 `maxHeight`，不是分屏真机场景）。补证前运行结果：
  ```text
  java.lang.IllegalArgumentException: Corner size in Px can't be negative
  (topStart = -3.0, topEnd = -3.0, bottomEnd = -3.0, bottomStart = -3.0)!
    at androidx.compose.foundation.shape.CornerBasedShape.createOutline
  Tests run: 1, Failures: 1
  ```
  异常类、调用栈末端的 `createOutline` 与历史崩溃一致，证明当前代码路径仍可触发。
- **最小修复**：仅在本文件提取 `imeKeyHeight(maxHeight: Dp)`，对计算键高执行 `.coerceAtLeast(0.dp)`；胶囊键半径为 `height / 2 = 0.dp`，不再产生负圆角。未修改 IME 授权、租约、面板语义或其他布局。
- **JVM 守卫**：新增 `takagi.ru.monica.ime.ImeKeyHeightTest` 2 个用例（正常 216dp→48dp、156dp→33dp；24/16/0/负值均钳制为 0dp），通过。
- **修复后设备结果**：`Kdx04eImeShortHeightGuardDeviceTest` `OK (1 test)`；`takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest` `OK (3 tests)`；`takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest` `OK (4 tests)`；`Kdx04e5ImeProcessDeathDeviceTest`（专用 `:ime` 构建）`OK (2 tests)`（首次输入注入失败，复跑通过）。
- 该修复只覆盖“负键高/负圆角”路径；未做分屏/小窗真机 IME 窗口矩阵验证，也未把本次结果表述为真机通过。

## 6. G1 结论

**G1 不可判定通过。** 按 tracker §3 的五项条件逐条核对：

| G1 条件 | 现有证据 | 结论 |
| --- | --- | --- |
| 显式凭据能建立会话 | KDX-02-A/B 原型；KDX-04-A 正式模块级与设备测试；密码/仅密钥文件/组合凭据 | 已证明 |
| 活动内容不经原持久化投影泄露 | KDX-02-A/B、KDX-04-A 仅有测试 seam、内存条目与存储探针；真实数据源未选型，KDX-05 未开始；未对全部内容类型证明不走旧 Room 投影 | **未证明** |
| 独立 IME 进程可取得受限授权并被撤销 | KDX-02-B 原型；KDX-04-D 正式 AIDL；E-1/E-2 面板迁移；43 个设备用例含真实 LMK/进程死亡 | 已证明（正式实现层面） |
| 锁定不会破坏提交 | KDX-03-A/B 原型覆盖提交点前/后、锁定、取消、进程死亡、重试幂等 | 仅原型；正式提交/恢复未接入（KDX-16 未开始） |
| 凭据变更恢复不保存内部密钥文件副本或备用密码 | KDX-03-B 原型覆盖密码/仅密钥文件/组合变更、历史副本边界与故障注入 | 仅原型；正式凭据变更执行器未接入（KDX-16 未开始） |

G1 的退出条件要求这些结论都有可重复行为证据，不能用编译通过或单一模块测试替代。当前阻塞点不是 KDX-04 的授权与生命周期，而是：

1. **数据源与投影选型仍未决定**（KDX-02 仍为 `进行中`），因此“活动内容不经原持久化投影泄露”没有真实内容路径证据。
2. **正式提交/恢复与凭据变更尚未实现**（KDX-16），锁定不破坏提交、凭据变更多材料只停留在原型。
3. **全内容类型覆盖不足**：T03–T06、T08、T12–T24 未完成；G1 不能以密码列表和测试夹具代表全部内容。

最小补证路径（不要求先做完整 KDX-05/06）：

1. 先关闭数据源/投影决策（KDX-02 收口或 KDX-05-A 设计）：明确普通业务读取不经过旧 Room 明文投影，并给出真实内容类型的落盘探针。
2. 把 KDX-03 的提交/恢复协议接入正式写入路径的最小纵向切片（KDX-16-A），做锁定/取消/进程死亡故障注入与源库重开验证。
3. 为 T01–T24 建覆盖表，至少补齐 T03–T06/T08/T12–T24 的证据归属；在设备上重跑对应目标。
4. 完成以上后再单独评审 G1，不以 KDX-04 的设备结果替代。

## 7. KDX-04 收口结论

**结论：KDX-04 已完成（KDX-04-CLOSE-3，用户在本任务发起时确认收口）。**

功能与生命周期退出条件已经满足：

- T01–T02、T07–T11 的模块级行为通过；
- 主会话与临时请求租约不混用；
- 旧兼容认证模块保留且不授权新模式；
- 真实 LMK、真实最近任务滑除、真实锁屏、主进程死亡、`:ime` 死亡与 Release/R8 均有证据；
- 本次规定 JVM 命令 83/83 通过；新增 IME 高度守卫 JVM 2/2、设备 1/1 通过；默认设备 41 个用例与专用 `:ime` 2 个用例均有最终通过记录（两处首次运行的驱动偶发失败已单类复跑通过）；入口隐藏与 Release 冷启动无 FATAL。

初版评审列出的最小补证项完成情况：

1. **IME 负圆角崩溃复核：已完成。** 在当前 HEAD 以受控 40dp `maxHeight` 稳定复现同一 `CornerBasedShape.createOutline` 异常；仅对 `MonicaKeyboardLayout` 键高加入 `coerceAtLeast(0.dp)` 下界，并新增 JVM 与设备守卫测试；三个指定真实 IME/进程死亡类重跑通过。详见 §5.5。
2. **Release 流程证据归档：已完成冷启动部分。** 重建的 Release 冷启动 uiautomator 文本与 logcat 已归档，无 FATAL；用户明确选择跳过解锁复验，该步骤作为剩余风险保留，不作为收口阻断项。详见 §5.4。
3. **文档修正：已完成。** E-2 失败数改为 2 并标注根因被 E-3 推翻；E-1 §6 标注 IME 例外已收敛；补充 `71421276` 引入 `Kdx04RealLifecycleDeviceTest` 的来源；E-2～E-5 与 tracker 的真实 IME 测试类统一为 `takagi.ru.monica.ime.*`；E-5 §3.6 区分默认构建与 `:ime` 专用构建。

CLOSE-3 已确认上述结论与 HEAD `94ed55f9` 一致：生产修复提交 `a081f3ad` 的 `imeKeyHeight`/`coerceAtLeast(0.dp)` 与两个守卫测试存在，Release APK 哈希与 §5.4 记录一致；Release 重装、冷启动、FATAL 计数与 IME 高度守卫单用例复跑均通过（§9.2）。因此 KDX-04 状态落定为 `已完成`。G1 不受本次收口影响，仍不可判定通过。

## 8. 未覆盖项与剩余风险

- **真机**：全部结果为 `emulator-5556`（API 37、x86_64 + arm64 翻译）模拟器；不构成真机通过。
- **Release 签名**：使用仓库 debug keystore，非正式发布签名；不可分发。
- **Release 内容**：Release 首次启动库为空，未创建/解锁真实 KDBX 内容；未验证真实内容在 R8 产物下的完整读写。
- **Release + LMK 组合**：LMK 只在 Debug 构建验收；Release 下未触发 LMK。
- **Release 冷启动/解锁**：冷启动已复核并归档；按用户选择跳过输入主密码、Pwd、force-stop 再解锁的复验，仍引用 E-6 操作记录，未独立重做。
- **历史 `:ime` 崩溃**：2026-10-21 两条负圆角 FATAL 已定向复现并做最小下界修复，守卫测试与真实 IME/`:ime` 类重跑通过；本次复现使用受控 40dp `maxHeight`，未覆盖分屏、小窗和不同厂商 IME 窗口高度的真机矩阵。
- **IME 高度下界**：修复只保证键高/圆角非负；极小窗口下键盘仍可能因空间不足而不可用（布局溢出），这不是崩溃，但未做可用性验收。
- **敏感缓冲**：JVM `String`、kotpass 内部缓冲、Binder/Parcel、GC/页缓存/交换空间不可可靠清零，ADR 0005 不承诺物理擦除。
- **旧任务 SessionManager**：旧任务销毁仍会触发 `MainTaskSessionGuard.onMainTaskDestroyed`，可能锁定旧 `SessionManager`；KDX-04 验证活动库会话不受影响，但旧会话标记的 UI 表现未纳入。
- **R8 告警抑制**：MSAL deviceregistration 缺失类仅以 `-dontwarn` 处理；当前由 `ENABLE_KEEPASS_REMOTE_SYNC=false` 隔离，若重新启用远程同步必须补齐 `moshi-adapters` 并重新验收。
- **数据源选型**：仍未决定；G1 不能判定通过。
- **KDX-05/06**：未开始；本评审未推进。

## 9. 本次验证命令与退出状态

```bash
git status --short
# 无输出；退出 0

./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' \
  --console=plain
# BUILD SUCCESSFUL；退出 0；14 套件 / 83 用例；failures=0 errors=0 skipped=0

./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL in 1m59s；退出 0

adb -s emulator-5556 install -r -d app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-02.APK
adb -s emulator-5556 install -r -d app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# 两者均 Success；退出 0

adb -s emulator-5556 shell am instrument -w -r -e class <class> \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# 9 个类、39 个用例，全部 exit=0、OK

apksigner verify --verbose --print-certs \
  app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-01.APK
# Verifies；退出 0；v2=true，v1/v3/v3.1/v4=false

adb -s emulator-5556 install -r -d <release-apk>
adb -s emulator-5556 shell am force-stop takagi.ru.monica
adb -s emulator-5556 shell am start -n takagi.ru.monica/.MainActivity
# Success；冷启动显示 Enter your master password；FATAL EXCEPTION=0
```

设备回归明细（`/tmp/kdx04close-dev-summary.log`）：

```text
04:54:27Z ActiveVaultAccessAuthorityDeviceTest       exit=0 OK (7 tests)
04:54:30Z Kdx04bLifecycleAndIpcDeviceTest            exit=0 OK (5 tests)
04:54:36Z Kdx04cRuntimeAndIpcDeviceTest              exit=0 OK (5 tests)
04:54:43Z Kdx04RealLifecycleDeviceTest               exit=0 OK (5 tests)
04:56:18Z Kdx04e4MainTaskRaceDeviceTest              exit=0 OK (2 tests)
04:56:58Z Kdx04e5RecentsSwipeDeviceTest              exit=0 OK (1 test)
04:57:26Z Kdx04eUnlockBrokerDeviceTest               exit=0 OK (7 tests)
04:59:24Z Kdx04eRealImePasswordDeviceTest            exit=0 OK (3 tests)
05:00:35Z Kdx04eRealImePanelDeviceTest               exit=0 OK (4 tests)
```

归档的 `:ime`/LMK 结果（未重跑）：

```text
/tmp/kdx04e6-e5-final.log                 OK (2 tests)   # E-5 主进程 SIGKILL，:ime runner
/tmp/kdx04e6-lmk-main.instrument.log      OK (1 test)    # E-6 主进程真实 LMK
/tmp/kdx04e6-lmk-ime.instrument.log       OK (1 test)    # E-6 :ime 真实 LMK
```

### 9.1 KDX-04-CLOSE-2 命令与退出状态（2026-10-22）

基线 `7b56f8ef`；`git status --short` 开始/结束均无输出。设备 `emulator-5556`（`sdk_gphone16k_x86_64`、API 37、`x86_64,arm64-v8a`、UID 10239）。

```bash
# 修复前复现（当前 HEAD）
adb -s emulator-5556 shell am instrument -w -r -e class \
  takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# Tests run: 1, Failures: 1（Corner size in Px can't be negative, topStart=-3.0）
# 证据：/tmp/kdx04close2-shortheight-prefix.log

# 修复后
adb -s emulator-5556 shell am instrument -w -r -e class \
  takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest ...
# OK (1 test)；证据：/tmp/kdx04close2-shortheight-postfix.log

./gradlew testDebugUnitTest --tests 'takagi.ru.monica.ime.ImeKeyHeightTest' --console=plain
# BUILD SUCCESSFUL；退出 0；2 个用例

./gradlew testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --console=plain
# BUILD SUCCESSFUL；退出 0；14 套件 / 83 用例；failures=0 errors=0 skipped=0

./gradlew clean assembleRelease --console=plain
# BUILD SUCCESSFUL in 4m 51s；退出 0

apksigner verify --verbose --print-certs \
  app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-06.APK
# Verifies；退出 0；v2=true；CN=Android Debug

adb -s emulator-5556 install -r -d <release-apk>
adb -s emulator-5556 shell am force-stop takagi.ru.monica
adb -s emulator-5556 shell am start -n takagi.ru.monica/.MainActivity
adb -s emulator-5556 shell uiautomator dump /sdcard/kdx04close2-coldstart.xml
# Success；冷启动文本见 §5.4；FATAL EXCEPTION=0

./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL；退出 0
adb -s emulator-5556 install -r -d <debug-apk>
adb -s emulator-5556 install -r -d app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# 均 Success

./gradlew :app:assembleDebugAndroidTest \
  -Pkdx04e5TargetProcesses=takagi.ru.monica:ime --console=plain
# BUILD SUCCESSFUL；退出 0；仅用于 Kdx04e5ImeProcessDeathDeviceTest
```

默认主进程设备结果（`/tmp/kdx04close2-dev-summary.log`；每条均为 `adb shell am instrument -w -r -e class ...`）：

```text
05:51:03Z ActiveVaultAccessAuthorityDeviceTest   exit=0 OK (7 tests)
05:51:06Z Kdx04bLifecycleAndIpcDeviceTest        exit=0 OK (5 tests)
05:51:11Z Kdx04cRuntimeAndIpcDeviceTest          exit=0 OK (5 tests)
05:51:19Z Kdx04RealLifecycleDeviceTest           exit=0 Tests run: 5, Failures: 1
05:58:56Z Kdx04RealLifecycleDeviceTest (rerun)   exit=0 OK (5 tests)
05:53:02Z Kdx04e4MainTaskRaceDeviceTest          exit=0 OK (2 tests)
05:53:42Z Kdx04e5RecentsSwipeDeviceTest          exit=0 OK (1 test)
05:54:11Z Kdx04eUnlockBrokerDeviceTest           exit=0 OK (7 tests)
05:56:10Z Kdx04eRealImePasswordDeviceTest        exit=0 OK (3 tests)
05:57:26Z Kdx04eRealImePanelDeviceTest           exit=0 OK (4 tests)
05:58:44Z Kdx04eImeShortHeightGuardDeviceTest    exit=0 OK (1 test)
```

- `Kdx04RealLifecycleDeviceTest` 首次失败为 `realRecentsSwipeRevokesAllLeasesAndDoesNotRestore` 的 “recents swipe did not remove task 908”，属 Overview 手势驱动偶发；单类复跑 5/5，未修改断言。
- 专用 `:ime` 构建：`Kdx04e5ImeProcessDeathDeviceTest` 首次 `Tests run: 2, Failures: 2`（`typedField.text.length` 21/43，注入丢/重字符）；复跑 `OK (2 tests)`，未修改断言。证据：`/tmp/kdx04close2-dev-final-Kdx04e5ImeProcessDeathDeviceTest*.log`。
- 本任务未重跑 E-6 的真实 LMK（`Kdx04e6RealLmk*`）；继续引用 §5.1/§5.2 归档证据，不把 `kill -9`、`am kill`、trim 表述为 LMK。

### 9.2 KDX-04-CLOSE-3 收口确认与最小烟测（2026-10-22）

基线 `94ed55f9`；开始与结束 `git status --short` 均无输出（提交前仅有本次文档改动）。设备 `emulator-5556`（`sdk_gphone16k_x86_64`、API 37、`x86_64,arm64-v8a`、UID 10239）。

```bash
# 文档与产物复核
sha256sum app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-06.APK
# c28e552288a1b07ea82ed3fa6a02ed543b5eaad12e4ddcedc8177a304e1ac8a0，与 §5.4 一致
git show --stat a081f3ad
# imeKeyHeight + coerceAtLeast(0.dp)、Kdx04eImeShortHeightGuardDeviceTest、ImeKeyHeightTest

# 最小烟测
adb -s emulator-5556 install -r -d app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-06.APK
# Success；退出 0
adb -s emulator-5556 shell am force-stop takagi.ru.monica
adb -s emulator-5556 logcat -c
adb -s emulator-5556 shell am start -n takagi.ru.monica/.MainActivity
# 退出 0；uiautomator 文本：Monica / Enter your master password / Master Password / Unlock / Forgot Password?
adb -s emulator-5556 shell uiautomator dump /sdcard/kdx04close3-coldstart.xml
adb -s emulator-5556 pull /sdcard/kdx04close3-coldstart.xml /tmp/kdx04close3-coldstart.xml
adb -s emulator-5556 logcat -d > /tmp/kdx04close3-release-logcat.txt
# 2293 行；FATAL EXCEPTION=0

# IME 高度守卫（默认主进程 runner）
./gradlew :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL in 27s；退出 0
adb -s emulator-5556 install -r -d app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w -r -e class \
  takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# OK (1 test)；退出 0

# 恢复 Release 设备状态
adb -s emulator-5556 install -r -d <release-apk>
adb -s emulator-5556 shell am force-stop takagi.ru.monica
adb -s emulator-5556 shell am start -n takagi.ru.monica/.MainActivity
# Success；最终冷启动仍为 Enter your master password；FATAL EXCEPTION=0
```

- 首次直接运行 CLOSE-2 遗留的 `:ime` 专用 androidTest APK 时，`Kdx04eImeShortHeightGuardDeviceTest` 因 runner 位于 `takagi.ru.monica:ime`、无法启动主进程 Activity 而失败（`Intent ... resolved to different process takagi.ru.monica`）。这是构建目标不匹配，不是断言失败；重建默认 runner 后 `OK (1 test)`，未修改断言或生产代码。
- 未输入或猜测主密码，未执行 `pm clear`；解锁流程继续引用 E-6 记录及用户书面接受说明。
- 证据：`/tmp/kdx04close3-coldstart.xml`、`/tmp/kdx04close3-release-logcat.txt`、`/tmp/kdx04close3-assemble-androidtest.log`、`/tmp/kdx04close3-shortheight.log`、`/tmp/kdx04close3-shortheight-rerun.log`、`/tmp/kdx04close3-final.xml`、`/tmp/kdx04close3-final-logcat.txt`。

## 10. 工作区与提交

- 生产修复：`app/src/main/java/takagi/ru/monica/ime/MonicaKeyboardLayout.kt`（仅提取 `imeKeyHeight` 并加 `coerceAtLeast(0.dp)` 下界）。
- 测试：新增 `app/src/androidTest/java/takagi/ru/monica/ime/Kdx04eImeShortHeightGuardDeviceTest.kt`、`app/src/test/java/takagi/ru/monica/ime/ImeKeyHeightTest.kt`；`Kdx04eDeviceSupport.awaitStatus` 增加对 broker 连接的等待（测试驱动竞态，未放宽断言）。
- 文档：本文件、E-1、E-2、E-3、E-4、E-5 与 tracker。
- CLOSE-3：仅更新本文件与 tracker（状态落定为 `已完成`、追加 §9.2 与 tracker CLOSE-3 记录）；未新增或修改生产代码、测试、Gradle、Manifest、Room schema/版本、共享 DAO 或 `FeatureFlags`。
- 未修改：锁定/租约/授权语义、Room schema/版本、共享 DAO、`FeatureFlags`、Gradle、Manifest 或既有测试断言。
- 设备结束时恢复为 Release `1.0.320-26102212-06` 安装，应用数据保留；冷启动停留在 `Enter your master password`，未执行 `pm clear` 或密码猜测。
- 提交：CLOSE-2 的 `fix(ime): ...` 与 `docs(keepass): ...`，以及 CLOSE-3 的 `docs(keepass): ...` 均为本地提交；未推送。
