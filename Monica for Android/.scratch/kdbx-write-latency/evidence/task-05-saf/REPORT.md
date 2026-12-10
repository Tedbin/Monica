# TASK-05-SAF Monica KeePass SAF `content://` 实体验收报告

日期：2026-09-28
基线/验证源码提交：`a908dad3e918c8dc5a201df9f3eee03433fda3ff`
分支：`no-bitwarden`
最终状态：**DEFERRED**

## 1. 范围与结论

本次只评估 KeePass SAF `content://` 正式入口。实体 ARM64 设备在线，但仓库没有可控的 SAF `DocumentsProvider` fixture；现有 `StaleSizeContentProvider` 是普通 `ContentProvider`，不能参与系统 `OpenDocument` picker，也没有本任务要求的 provider 写入失败/进程终止控制。因此没有执行 SAF instrumentation 或宣称 live PASS。

DEFERRED 的唯一原因是缺少 SAF provider fixture/instrumentation 条件。设备可用；不涉及 KeePass Remote 或 TASK-04G。Issue 04 保持 CLOSED。本任务没有启动 remote live 验证、没有创建/启动 TASK-04G，也没有更改生产 KDF/cipher 默认值或 Bitwarden/MDBX 隔离。

## 2. 验证环境与产物

| 项目 | 结果 |
| --- | --- |
| Git SHA | `a908dad3e918c8dc5a201df9f3eee03433fda3ff` |
| 设备 | serial `R52N80SAVVT`; Samsung `SM-X810`; `arm64-v8a`; Android 16 / API 36; `ro.kernel.qemu=0` |
| Android CLI | `1.0.16406183` |
| Debug APK | `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092812-02.APK`; SHA-256 `8dd8d86cfc75eea9c37e45d4406805c28270fd778ddc0c940bffa0b78f482af2` |
| androidTest APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`; SHA-256 `27dfd845c3ee4a2c1d68854fbc2f8301dc7c4cbf781a39a6d3b1fce46ada2516` |

APK 元数据、哈希、设备属性和 ADB 设备列表见 `raw/`。本次未安装 APK；未运行 SAF instrumentation，故没有本任务产生的 instrumentation、运行期 AndroidRuntime 或 provider failure 日志。`androidruntime-before-live.txt` 只是未启动测试前的设备日志快照，不作为 SAF 运行证据。

## 3. 指定验证命令

| 命令 | 结果 | 输出 |
| --- | --- | --- |
| `./gradlew :kotpass:test --console=plain` | PASS | `raw/kotpass-test.txt` |
| `./gradlew testDebugUnitTest --tests takagi.ru.monica.keepass.KeePassWriteRecoveryTest --tests takagi.ru.monica.keepass.KeePassUriBindingPreservationTest --tests takagi.ru.monica.utils.KeePassWriteSessionContractTest --console=plain` | PASS | `raw/focused-unit-tests.txt` |
| `./gradlew compileDebugKotlin --console=plain` | PASS；既有 Compose deprecation warnings | `raw/compile-debug-kotlin.txt` |
| `./gradlew assembleDebug --console=plain` | PASS | `raw/assemble-debug.txt` |
| `./gradlew assembleDebugAndroidTest --console=plain` | PASS；仅构建 test APK，未安装/运行 | `raw/assemble-debug-android-test.txt` |

Focused tests 覆盖 URI binding preservation、base/candidate/unknown recovery decision、intent/candidate-durable/projection/outbox 状态及幂等恢复；它们不是 SAF provider live round-trip 测试。

## 4. SAF 代码审计与证据边界

- `LocalKeePassScreen.kt` 使用 `KeePassOpenDocumentContract` 启动系统文件选择器；选择后由 import flow 处理 URI。
- `LocalKeePassViewModel.importExternalDatabase` 读取 provider 内容并验证完整凭据；申请持久化 READ/WRITE URI permission，并保存 `filePath=content://...`、`storageLocation=EXTERNAL`、`sourceType=LOCAL_DOCUMENT_URI`。该路径对 persistable grant 获取失败记录 warning 后仍继续，因此其实际 provider 权限状态需由 live fixture 验证。
- `KeePassKdbxService.currentSourceRevision` 从 provider stream 读取 revision；写入前重新读取并比对 base revision。`writeExternal` 先将源写入 app-private recovery store，再写候选；写后从 provider 重新读取并比较 candidate revision/hash。异常时尝试恢复原文件并再次比对原 revision；恢复无法验证时保留 recovery copy 并记录路径。
- `writeExternalFile` 使用 `openOutputStream(uri, "wt")`，遇到 `FileNotFoundException` 回退为 `"rwt"`。不同 provider 对 truncation、临时文件和原子替换的语义需要 fixture/live 证据。
- 普通 writer 对 candidate 的通用 post-write decode verification 当前由 `ENABLE_POST_WRITE_DECODE_VERIFICATION=false` 关闭；写后检查的是 revision/hash。`candidateVerifier` 只在显式提供时执行。故本次没有声称 SAF candidate reopen 与语义内容/history/unknown/custom fields/meta custom data/binary 的实体 round-trip 已通过；这些要求保留为 deferred gate。

本次没有触发真实 import/write，因此没有真实 source、candidate、recovery copy、失败输入或 revision/hash 可保存。未用合成数据冒充 provider live 产物。SAF/provider failure 注入、错误凭据/HMAC、stale revision、cancel/process death、provider 写后 re-read、恢复成功与恢复失败均未执行。

## 5. 必须保留的限制

- Provider TOCTOU：写入前检查与实际 provider mutation 不是原子操作。
- 无 provider-level CAS：其他进程可在检查与写入之间修改文件。
- Writer lock 仅 process-local，不能串行化其他 app/process 的写入。
- Provider 是否支持原子替换未知；`wt`/`rwt` 的中断行为依 provider 实现。
- Provider 写入失败后的恢复分支有代码实现，但在受控 provider 上的写入失败、恢复成功/失败及 recovery-copy 留存均未实测。
- 只有 live fixture 验收成功后才能验证 recovery copy 是否仅在成功验证后删除，以及 Room projection/ledger 是否与 provider durable revision 收敛。

## 6. 后续状态

保留 DEFERRED，等待仅用于 SAF 的可控 `DocumentsProvider` fixture（`OpenDocument`、input/output、内容回读、故障注入、进程终止/重启）后再补实体验收。KeePass Remote 和 TASK-04G 永远不构成本任务 blocker。Issue 04 仍 CLOSED。

## 7. TASK-05-SAF-LIVE 追加验收（2026-09-28）

本节保留第 1-6 节作为原 TASK-05-SAF 历史，不覆盖原 DEFERRED 记录。基线/当前 HEAD 为
`8850146f8684cfcafd108524a1e939a62b8d5998`，分支 `no-bitwarden`。本次最终状态仍为
**DEFERRED**：没有从 Monica 正式 picker 完成真实 KDBX import/write-back 与 projection/ledger
故障矩阵。

### 7.1 设备与产物

- 设备 serial `R52N80SAVVT`，Samsung `SM-X810`，`arm64-v8a`，Android 16 / API 36，`ro.kernel.qemu=0`；Android CLI `1.0.16406183`。原始输出见 `raw/live-adb-devices.txt`、`raw/live-device-*.txt`。
- app APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092812-03.APK`，SHA-256 `321f413142f63d363059a371c8b1b4a2331ef118787ec8a4b0f72e317ef456aa`。
- androidTest APK：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，SHA-256 `f64339fe3a489cbe671daae8a9d0aca858e28e61d7887dea92fc8e209cc91739`。
- APK 哈希见 `raw/live-apk-sha256.txt`；Git SHA 见 `raw/live-git-sha.txt`。

### 7.2 Test-only SAF provider

新增 `SafAcceptanceDocumentsProvider` 仅在 `app/src/androidTest` 和 androidTest manifest，
不进入 release。Authority 为 `takagi.ru.monica.test.saf-documents`，暴露单个 KDBX 文档，
支持 input/output stream、内容回读、一次性写前失败、部分/截断写入、写后损坏、恢复写入
失败、阻塞写及外部源替换。fixture 普通 `wt`/`rwt` 写是原位 truncate，不提供原子替换。

构建/安装和清理：

```bash
./gradlew assembleDebug assembleDebugAndroidTest --console=plain
adb -s R52N80SAVVT install -r app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092812-03.APK
adb -s R52N80SAVVT install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s R52N80SAVVT uninstall takagi.ru.monica.test
```

安装 test APK 后，系统 DocumentsUI 的 picker 曾枚举 `Monica SAF Acceptance` root；该次
发现记录未保存原 UI dump，且没有从 Monica 页面选择文件。provider 必须保留 Android 要求
的 `MANAGE_DOCUMENTS` 保护；直接从目标 app instrumentation 调用 provider 会被系统因缺少
URI grant 拒绝。探测 harness 还因 test APK 私有 `filesDir` 与目标 APK UID 隔离而无法 seed
文档，故未保留为测试。探测中的 provider manifest 崩溃和 `ENOENT` 原始输出见
`raw/provider-fixture-first-failure.log`、`raw/live-androidruntime-provider.log`、
`raw/live-provider-instrumentation.txt`。最终 `assembleDebugAndroidTest` 通过，但 provider
transaction instrumentation 没有通过，不能记为 fixture live PASS。

### 7.3 最小 SAF 修正与验证

- `importExternalDatabase` 现在必须取得并确认持久化 READ/WRITE grant 后才登记外部 URI；失败不再 warning 后继续。
- `LOCAL_DOCUMENT_URI` 普通 writer 在 provider mutation 前用完整复合凭据重开 app-private encoded candidate，并检查格式、cipher、压缩、KDF work profile、语义内容、KDBX4 public custom data、inner stream 与 binaries。它不再依赖关闭的普通 writer decode 开关或可选 `candidateVerifier`；写后 revision/hash 相等不等价于 candidate semantic verification。
- `KeePassWriteSessionContractTest` 增加 SAF candidate-before-provider-write 契约检查。
- `:kotpass:test` PASS：`raw/live-kotpass-test.txt`。
- 指定 focused unit tests PASS：`raw/live-focused-unit-tests.txt`。
- `compileDebugKotlin` PASS：`raw/live-compile-debug-kotlin.txt`。
- `assembleDebug` PASS：`raw/live-assemble-debug.txt`。
- 最终 `assembleDebugAndroidTest` PASS（只构建）：`raw/live-assemble-debug-android-test-final.txt`。

### 7.4 未完成的实体验收

没有经 Monica 正式 UI 选择 KDBX4，因此没有本次 SAF source/candidate/recovery/failure 样本，
也没有可报告 revision/hash。以下均未验收：persistable grant 与 Room 的 `filePath`/
`storageLocation`/`sourceType`；完整复合凭据及 HMAC 失败；transaction 中 candidate 单次编码、
暂存/reopen；semantic fields、history、unknown/custom fields、meta custom data 与 binary 的
真实 provider round-trip；写前 stale source；provider write/post-write corruption；recovery
restore 成功/失败与 copy 删除/保留；Room projection/ledger 收敛；取消与 process death/restart。
没有输出用户真实凭据/KDBX 内容，也没有观察到可以报告的 UI false-success 或 projection 错误；
这些负向属性因未跑事务而未被证明。

生产路径目前由代码实现写前 revision/hash 检查、app-private recovery copy、provider 写后重读
及 restore 尝试；restore 验证失败时保留 copy 并记录错误。但本次没有实际 provider transaction，
不报告恢复真实行为或 copy 路径/hash 为通过。

### 7.5 并发与最终状态

- Provider TOCTOU 仍存在；没有 provider-level CAS；writer lock 仅 process-local。
- Provider 原子替换能力：fixture 不支持，普通写会原位 truncate；第三方 provider 的行为依其实现。
- 由于没有 SAF correctness failure、数据丢失或错误成功状态的实体证据，本次不标 BLOCKED，
  保持 **DEFERRED**。Issue 04 仍 CLOSED。KeePass Remote 与 TASK-04G 不是依赖、验收项或 blocker。

## 8. TASK-05-SAF-LIVE-CONTINUE 续验（2026-09-28）

本节追加在历史第 1-7 节之后，不覆盖任何历史 `DEFERRED` 记录。本轮首次验收提交为
`f5e2abffff8e6bbf9f238b0d3cbb166976629866`（本轮构建源码 HEAD 为
`7d074175136cee845da1779ea52c53abc7dbb016`），分支为 `no-bitwarden`；原始需求基线仍为
`8850146f8684cfcafd108524a1e939a62b8d5998`。本轮最终状态仍为 **DEFERRED**：设备重启后
短暂从 ADB 消失、随后恢复；但 Monica 进入已有 master-password lock screen，唯一一次
已知合成凭据尝试失败。没有执行会永久清除应用数据的 Forgot Password/reset，因此未能进入
`LocalKeePassScreen`、启动正式 `OpenDocument` picker、选择 fixture URI 或执行
provider-backed 写事务。

### 8.1 Fixture 修正、UID 边界与部署记录

- `SafAcceptanceDocumentsProvider` 仍只位于 `app/src/androidTest`，不会进入 release APK。
  本轮修正 test manifest，使 provider 同时声明 `MANAGE_DOCUMENTS` 的 `permission`、
  `readPermission` 和 `writePermission`；这解决了 Android 16 上 provider attach 时的
  `Provider must be protected by MANAGE_DOCUMENTS` 错误。此前失败和修正后可 attach 但
  `filesDir` 不存在的原始日志仍保留在 `raw/provider-fixture-first-failure.log`、
  `raw/live-androidruntime-provider.log` 和 `raw/live-provider-instrumentation.txt`。
- 新增 `app/src/androidTest/java/takagi/ru/monica/keepass/saf/SafAcceptanceFixtureControlActivity.java`。
  它和 provider 在 test APK UID 中运行，通过 `ContentResolver.call` 执行 seed/configure，
  解决目标 APK 与 test APK 私有 `filesDir` 隔离问题；它不授予 Monica URI 权限，也不替代
  DocumentsUI。目标 app 仍必须从正式 picker 获得 grant。activity 支持的启动参数为
  `safMode`（`seed`、故障模式、`read` 等）和 `sourcePath`；seed 前需把合成样本放在
  test APK 进程可读的设备路径。
- 本轮使用的合成 KDBX4 仅含测试数据：主机临时样本
  `/tmp/task05-saf-fixture.kdbx`，1663 bytes，SHA-256
  `6ee76367d3c92265ae270351db225bf27796e7780cba81325706d973df2b091c`。通过 control
  activity 写入 provider 时观察到 `SOURCE_REPLACED bytes=1663` 和该 URI 的相同 hash；
  这是 provider-UID seed 证据，不是 Monica picker/import/write-back 证据。观察记录见
  `raw/continue-fixture-control-observed.txt`。
- 未经 picker 的 out-of-band 直接 provider 查询被系统拒绝，并提示必须通过
  `ACTION_OPEN_DOCUMENT` 或相关 API 获取访问权。该结果只证明 grant enforcement，不能
  证明 Monica 已持有持久化 READ/WRITE grant；记录见
  `raw/continue-direct-access-denial-observed.txt`。
- 部署/清理边界保持 test-only：构建 `assembleDebug` 与 `assembleDebugAndroidTest`，再
  安装当前 app/test APK；fixture seed/configure 只能由上述 control activity 完成；会话结束
  后应卸载 `takagi.ru.monica.test` 并清理其 test UID 私有数据。设备重启后已无 ADB 连接，
  因而本轮没有在设备上执行新的卸载或伪造清理成功。

### 8.2 构建产物与设备状态

本轮指定的五组构建/测试均通过，原始输出为：

- `./gradlew :kotpass:test --console=plain`：PASS，`raw/continue-kotpass-test.txt`；
- focused KeePass unit tests：PASS，`raw/continue-focused-unit-tests.txt`；
- `./gradlew compileDebugKotlin --console=plain`：PASS（既有弃用 warning），
  `raw/continue-compile-debug-kotlin.txt`；
- `./gradlew assembleDebug --console=plain`：PASS，`raw/continue-assemble-debug.txt`；
- `./gradlew assembleDebugAndroidTest --console=plain`：PASS，
  `raw/continue-assemble-debug-android-test.txt`。

本轮源码产物为：

| 产物 | 路径 | SHA-256 |
| --- | --- | --- |
| Debug app | `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092812-02.APK` | `ef5e76e9ad67462febf0258214d1dd808084557c0fc94d01a71004ba44f01ea9` |
| Debug androidTest | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `e0bdc0c30da781021651366fa0600f7cc18667d78bb4fb7c11373fe5ba6d2098` |

设备 serial `R52N80SAVVT`、Samsung `SM-X810`、`arm64-v8a`、Android 16/API 36、
`ro.kernel.qemu=0`，Android CLI `1.0.16406183`。重启后先观察到 `adb devices -l` 为空及
`adb get-state: no devices/emulators found`，当时 `android info` 仅返回 SDK/CLI 信息，原始
记录见 `raw/continue-adb-after-reboot.txt` 和 `raw/continue-android-info-after-reboot.txt`。
在后续复核时设备已恢复为 `device` 状态，test APK 仍安装，resolver table 能发现
`SafAcceptanceDocumentsProvider`，详见 `raw/continue-device-reconnected.txt`。Monica 启动
后最初观察到黑色 frame；等待后屏幕显示 master-password lock screen，UI hierarchy 正常。
曾尝试报告中已有的合成凭据 `task04c-password` 一次，UI 返回 master password invalid；未继续
猜测其他密码，也未触发有不可逆数据删除影响的应用 reset。过滤的 AndroidRuntime 输出没有
FATAL EXCEPTION。故设备现可用，但受现有 app lock state 阻塞；锁屏观察详见
`raw/continue-lockscreen-observed.txt`。最初自动化异常观察仍记录于
`raw/continue-ui-automation-observed.txt`。

### 8.3 正式 SAF gate 与失败矩阵

本轮没有从 Monica 正式 `LocalKeePassScreen` 启动 picker 并选择受控文档，因为应用停留在
lock screen 且未使用不可逆 reset 清除现有数据。因此以下 gate
全部保持 **未验收**：持久化 READ/WRITE URI grant；Room `filePath=content://...`、
`storageLocation=EXTERNAL`、`sourceType=LOCAL_DOCUMENT_URI`；完整 composite credential
读取与 HMAC 错误；candidate 单次编码、app-private candidate/recovery 暂存和 candidate
reopen；KDF/cipher、语义内容、history、unknown/custom fields、meta custom data、binary
保留；写前 source revision/hash；provider 写入后的 re-read、candidate revision/hash、
reopen/semantic verify；Room projection/ledger/outbox 收敛；recovery copy 成功删除或
失败留存；取消和 process death/restart recovery。

对应失败矩阵也没有执行：错误凭据/HMAC、stale source、写入前失败、部分/截断写、写后
损坏、写后验证失败、recovery restore 成功/失败、cancellation、process death/restart。
没有 provider-backed transaction，就没有 source/candidate/recovery revision/hash 可以报告，
也没有“UI 成功但文件未保存”、错误 Room projection 或错误 commit/projection/remote success
的正向观察；这些负向属性不能被未运行事务证明。

### 8.4 Writer 复核与并发边界

- 普通 writer 的 `ENABLE_POST_WRITE_DECODE_VERIFICATION=false` 仍保持关闭；hash/revision
  相等不能代替 candidate reopen/semantic verification。
- 代码路径已为 `LOCAL_DOCUMENT_URI` 在 provider mutation 前执行完整 composite credential
  candidate verification，focused contract test 通过；但本轮没有真实 provider grant，因此
  没有声称该 candidate verifier 在 live transaction 中运行。
- provider TOCTOU、无 provider-level CAS、writer lock 仅 process-local 仍存在。fixture
  的普通 `wt`/`rwt` 写为原位 truncate，不提供 provider-level atomic replace；第三方 provider
  的原子替换和中断语义仍未知。写入失败后的恢复实现、recovery copy 路径/hash 和保留策略
  均未在本轮 live transaction 中验证。

### 8.5 结论

正式 picker、URI grant、provider transaction 和完整恢复证据仍缺失，且没有用户确认清除现有
应用数据所需的不可逆 reset，故保持 **DEFERRED**。
本轮没有 SAF correctness failure、数据丢失或错误成功状态的实体证据，不标 `BLOCKED`。
Issue 04 保持 CLOSED；KeePass Remote、TASK-04G、KDBX3、key-file-only、桌面 KeePass/
KeePassXC 与 KDBX4 reverse creator 均未进入本轮范围。没有修改生产 KDF/cipher 默认值、
Bitwarden/MDBX FeatureFlags/DAO/Worker/JNI/UI 隔离规则，也没有把用户真实凭据或 KDBX 内容
写入报告。

## 9. 设备重连后的续验（2026-09-28 21:27-21:36）

第 8 节记录设备重启后的短暂 ADB 断开；随后同一 serial `R52N80SAVVT` 恢复为 `device`。
恢复后的 `dumpsys package` 显示 test APK 仍安装，Resolver table 注册了
`takagi.ru.monica.keepass.saf.SafAcceptanceDocumentsProvider`。这证明 fixture 的系统发现
状态仍在，但不是 Monica 正式 picker grant。设备与 resolver 原始输出见
`raw/continue-device-reconnected.txt`。

在 provider UID 内启动 test-only control activity 的 `read` 模式成功读回当前 seed：
1663 bytes，SHA-256 为
`6ee76367d3c92265ae270351db225bf27796e7780cba81325706d973df2b091c`，URI 为
`content://takagi.ru.monica.test.saf-documents/document/task05-saf-root/acceptance.kdbx`。
原始 logcat 见 `raw/continue-fixture-readback.txt`。该 readback 没有调用 Monica、没有授予
target app URI 权限，也没有涉及 Room 或 provider write。

重新启动 Monica 后，UI 显示已有 master-password lock screen；无 idle layout 和截图均能
观察到 password field、Unlock 与 Forgot Password 控件。一次已记录的合成凭据尝试返回
`主密码无效`，过滤的 `AndroidRuntime` 没有 FATAL EXCEPTION。为避免永久删除设备上的
应用数据，没有点击 Forgot Password，也没有执行 `pm clear` 或其它 reset；因此仍无法到达
`LocalKeePassScreen`/DocumentsUI。该阻塞观察见 `raw/continue-lockscreen-observed.txt`。

本节不改变正式 gate 结论：没有 URI grant、Room projection、candidate/recovery transaction、
write-back 或 failure matrix 证据，最终状态继续为 **DEFERRED**。

## 10. 正式 picker 续验与完整 live 场景（2026-09-29 08:24-08:54）

本节只追加本轮设备证据，不覆盖第 1-9 节。设备为 `R52N80SAVVT`（Samsung `SM-X810`，
Android 16/API 36），`android layout` 和 `android screen capture` 均获得可见 UI；本轮没有
出现“layout 失败且截图黑屏”的可观测性阻塞，因此没有把黑屏解释为空白页或崩溃。Monica
已从本地数据库页进入正式 picker，URI 为
`content://takagi.ru.monica.test.saf-documents/document/task05-saf-root/acceptance.kdbx`。

### 10.1 URI grant 与 Room projection

`dumpsys activity` 显示 UID `10345` 持有上述 URI grant，原始输出和精简定位见
`raw/live-uri-grant-dumpsys.txt`、`raw/live-uri-grant-summary.txt`。Room database `29`
保持 `filePath=content://...acceptance.kdbx`、`storage_location=EXTERNAL`、
`source_type=LOCAL_DOCUMENT_URI`，没有因错误凭据产生新数据库行。对应数据库行见
`raw/live-wrong-credential-room-ledger.txt` 和 `raw/live-final-room-ledger.txt`。

### 10.2 错误凭据/HMAC failure matrix

从正式 DocumentsUI 选择 `acceptance.kdbx` 后输入了仅用于本次测试的错误凭据。导入没有
成功，日志明确记录 `KDBX stream decode failed code=INVALID_CREDENTIAL`、`Wrong key used
for decryption` 以及数据库密码/密钥文件不正确；UI 返回本地数据库列表并仍显示 29 个数据库。
没有新增 Room database，也没有新增 write intent。证据为
`raw/live-wrong-credential-picker-before.png`、`raw/live-wrong-credential-entry-screen.png`、
`raw/live-wrong-credential-logcat.txt`、`raw/live-wrong-credential-room-ledger.txt`。

### 10.3 stale source（写前 revision conflict）

已打开 database `29` 的原有条目 `TASK-05 fail-before-once`，在编辑器中改为
`TASK-05 stale-source` 但未保存。随后通过 test-only control activity 将 provider 源替换为
另一份有效 KDBX4 revision（1663 bytes，SHA-256
`6ee76367d3c92265ae270351db225bf27796e7780cba81325706d973df2b091c`）。点击保存时，
Monica 没有打开 provider 写管道，编辑器显示红色错误
`Database changed after the native editor was opened`；logcat 为
`KeePassChangeConflictException`，且 Room 没有生成新的 write intent。原始 UI、logcat、Room
快照见 `raw/live-stale-after-source-replace-screen.png`、`raw/live-stale-after-save-screen.png`、
`raw/live-stale-source-logcat.txt`、`raw/live-stale-source-room-ledger.txt`。

stale 场景结束后，使用此前 `restore-fail` 留存的 recovery copy 重新 seed provider，并恢复
`normal` 模式；该 copy 为 1871 bytes，SHA-256
`c92f092bede837a4250a2aca14e7c289daa44a330e5d387f5daa7fe66c30ee2e`，seed 记录见
`raw/live-stale-restore-logcat.txt`。

### 10.4 最终正常 UI write-back 与 reopen

provider 恢复为 `normal` 后，从同一正式数据库编辑标题为 `TASK-05 norm-final` 并保存。
logcat 记录单次 KDBX encode（1951 bytes）和 provider `OPEN_WRITE mode=normal attempt=1
pfdMode=wt`。provider control activity read-back 为 1951 bytes、SHA-256
`2add3b8b9638b85499d35ad5f99d686c2c1f754d3894f93d1a3b4264c51fe3b0`，见
`raw/live-final-normal-write-logcat.txt`、`raw/live-final-filtered-logcat.txt`、
`raw/live-final-provider-readback.txt`。

最新 Room intent 为 database `29`、base revision `c92f...ee2e`、candidate revision
`2add...fe3b0`、candidate size 1951、`commit_state=DURABLE`；本地 URI 的
`projection_kind/projection_state/remote_state` 仍为 `NONE`，完整行见
`raw/live-final-room-ledger.txt`。UI 返回详情页后重新回到条目列表并再次打开该条目，
`TASK-05 norm-final`、`External Unknown Field`、`Protected Custom Field` 和备注仍可见；
重开证据为 `raw/live-final-content-after-save-screen.png`、
`raw/live-final-reopened-screen.png`、`raw/live-final-reopened-layout.json`。

最终写回前后仍可见此前 `restore-fail` 的 recovery copy
`files/keepass_recovery/29/recovery-1790640164697-c92f092bede8.kdbx`（1871 bytes，
SHA-256 与 base 相同），没有留下新的最终写回 recovery copy；列表见
`raw/live-final-recovery-list.txt`。该保留文件属于恢复失败场景，不能被误报为最终正常写回
失败。

### 10.5 failure matrix 汇总与正式结论

结合本轮新增证据和前述 raw 文件，已观察到：错误凭据/HMAC、写前 source revision conflict、
首次写入失败后的 fallback、部分/截断写、写后首字节损坏及验证失败、恢复成功、恢复失败并
留存 recovery copy、picker cancellation，以及 block-write 下 process death/restart。既有
场景原始证据仍分别保留在 `raw/live-fail-before-once-*`、`raw/live-partial-once-*`、
`raw/live-corrupt-once-*`、`raw/live-restore-fail-*`、`raw/live-block-write-process-death-*`
和 `raw/live-picker-cancel-*`。

本轮仍不把正式 SAF gate 标为 PASS：Room durable intent、provider read-back 和关键 UI
保留已取得，但 projection/outbox 的完整收敛、candidate reopen 的逐字段语义/历史/二进制
全量证据以及跨进程 provider CAS/原子替换语义尚未形成完整正式证据。故 TASK-05-SAF 正式
结论继续为 **DEFERRED**，没有伪造 PASS，也没有把用户提供的解锁密码写入报告、日志或提交。

### 10.6 test-only 收尾

验收 raw 证据保存后已卸载 `takagi.ru.monica.test`，并删除设备 `/data/local/tmp` 下本轮
使用的两个 fixture 临时文件；`takagi.ru.monica` 目标包仍安装。清理命令和结果见
`raw/live-test-fixture-cleanup.txt`。未执行 `pm clear`、Forgot Password 或其它 Monica 数据
重置操作。

## 11. TASK-05-SAF-LIVE-CONTINUE preflight（2026-09-29 21:23-21:30）

本节追加本次基于提交 `2bd1e799c434a083222d7c382cc04b1831966f18` 的继续执行记录，不覆盖前述正式结论。
当前 HEAD 为 `362b5b38`，分支为 `no-bitwarden`；本轮只涉及设备部署与可观测性前置，没有修改生产源码。

### 11.1 设备、安装和可观测性

- 设备 `R52N80SAVVT`（Samsung `SM-X810`，`arm64-v8a`，Android 16/API 36，`ro.kernel.qemu=0`）在线，Android CLI 版本为 `1.0.16406183`。
- 当前 debug app 和 androidTest APK 均已安装。安装路径、APK 哈希、签名和构建输出分别见 `raw/continue2-pm-path-app.txt`、`raw/continue2-pm-path-test.txt`、`raw/continue2-apk-sha256.txt`、`raw/continue2-apksigner-app.txt`、`raw/continue2-apksigner-test.txt`、`raw/continue2-assemble-debug-and-test.txt`。
- `android layout` 的 idle 等待因系统时钟持续变化而失败，原始输出见 `raw/continue2-layout-idle-attempt.txt`；按技能要求改用 `--no-idle` 后取得完整 UI 层级，见 `raw/continue2-layout-current.json`。
- 截图可见 Monica 主密码锁屏而非黑屏，见 `raw/continue2-screen-current.png`。层级包含密码输入框、解锁和忘记密码控件；没有触发“layout 失败且 screen capture 黑屏”的安全窗口阻塞条件。

### 11.2 正式入口前置与阻塞

本轮没有从 `LocalKeePassScreen` 启动 `ACTION_OPEN_DOCUMENT`，也没有在锁屏上猜测或重复尝试凭据。未点击 Forgot Password，未执行 `pm clear`、数据重置或其它不可逆操作。因当前会话没有可确认的有效设备解锁凭据，无法进入正式 picker，因此没有新增 URI grant、Room projection/outbox、candidate reopen、provider CAS/原子替换、跨进程竞争写入或 failure-matrix 事务证据。

正式 SAF 验收继续保持 **DEFERRED**；前述缺口仍未验收，不能据此宣称 PASS。当前 preflight 的过滤运行期日志见 `raw/continue2-filtered-logcat.txt`，且未观察到新的 `FATAL EXCEPTION`。

## 12. TASK-05-SAF-LIVE-CONTINUE 竞争写入续验（2026-09-30 02:07-02:17 +08:00）

本节追加基于提交 `2bd1e799c434a083222d7c382cc04b1831966f18` 的 live 竞争写入证据，不覆盖
前述历史结论。当前 HEAD 为 `362b5b38d78ba0bc32b52030e9758c927740f20d`，分支为
`no-bitwarden`。正式 SAF 状态仍为 **DEFERRED**。

### 12.1 设备、APK 与恢复基线

- 设备仍为 `R52N80SAVVT`（Samsung `SM-X810`，Android 16/API 36，`arm64-v8a`），
  Android CLI 为 `1.0.16406183`。本轮 UI layout 和截图均取得可见内容，没有触发“layout 失败且
  screen capture 黑屏”的安全窗口暂停条件。
- 使用已安装的 debug app/test APK；路径、哈希和签名沿用 `raw/continue2-pm-path-app.txt`、
  `raw/continue2-pm-path-test.txt`、`raw/continue2-apk-sha256.txt`、
  `raw/continue2-apksigner-app.txt` 和 `raw/continue2-apksigner-test.txt`。
- 竞争前 provider 内容为本轮已取得的 candidate：1775 bytes，SHA-256
  `4dbd39476547414e23d64c77f3d55e1aa20d9b70c54cf65b7312f5713eb4c146`。主机受控副本及
  恢复后校验见 `raw/continue4-provider-before-race-sha256.txt` 和
  `raw/continue4-provider-after-race-restore-sha256.txt`；未记录任何解锁凭据或合成 fixture 密码。

### 12.2 跨 UID 竞争顺序与可见结果

1. 通过 test-only control activity 将 provider 配置为 `block-write`，然后从 Monica 正式条目
   编辑器把标题改为 `TASK-05 SAF race-write` 并点击保存。
2. Monica 完成一次候选编码：1871 bytes，`KDBX encode complete`；provider 随后报告两次
   `OPEN_WRITE mode=block-write`（`pfdMode=wt`），写管道保持阻塞。
3. 在管道阻塞期间，由 test APK UID `10352` 的 control activity 从 Monica UID `10345` 之外
   执行 `replace-source`，将 provider 源替换为另一份有效 KDBX4 fixture：1663 bytes，SHA-256
   `6ee76367d3c92265ae270351db225bf27796e7780cba81325706d973df2b091c`。日志中的顺序为
   `OPEN_WRITE` -> `SOURCE_REPLACED`；原始顺序见
   `raw/continue4-race-filtered-logcat.txt` 和 `raw/continue4-race-metadata.txt`。
4. 释放阻塞管道后，Monica 编辑器显示红色 `无法读取或写入 KeePass 文件`，没有显示成功返回；
   provider read-back 仍为替代源 1663 bytes/上述 hash。UI layout/screenshot 见
   `raw/continue4-race-after-release-layout.json`、`raw/continue4-race-after-release-screen.png`；
   阻塞期间可见错误状态见 `raw/continue4-race-during-block-layout.json` 和
   `raw/continue4-race-during-block-screen.png`。

这证明在 provider 写管道保持打开时，外部 UID 可以独立替换源；本次 provider 未提供
provider-level CAS，也未表现出可由本测试确认的原子替换边界。它是 Monica 进程与 test provider
进程之间的跨 UID 竞争证据，不等同于第三方 DocumentsProvider 的 CAS/atomic-replace PASS；
control activity 与 provider 同属 test APK，独立第三进程竞争仍是后续缺口。

### 12.3 Room intent、outbox 与恢复

- 最新 Room intent 为 transaction `f031e750-de98-4a5b-91bd-19c5e6ef1b39`、database `29`，
  base 为 `4dbd...c146`/1775 bytes，candidate 为
  `3a7d14da4f6a946ffeada89c560135adb1420113d66f86baea0dfaf649034d78`/1871 bytes，
  `commit_state=ABORTED`，`projection_kind=NONE`，`projection_state=NONE`，
  `remote_state=NONE`。原始查询见 `raw/continue4-race-room-intents.txt`。
- `keepass_remote_upload_outbox` 计数为 0；本轮竞争没有产生 pending projection/remote 成功状态，
  见 `raw/continue4-race-outbox-count.txt`。结合 `raw/continue3-projection-outbox-convergence.txt`，
  目前已有成功 candidate 场景的无待处理项收敛证据，但 `NONE` 是本地 URI 的预期状态，不能替代
  正式 projection 语义 PASS。
- 竞争结束后用保存的 1775-byte candidate 重新 seed provider 并恢复 `normal`；provider read-back
  再次为 1775 bytes、hash `4dbd...c146`。恢复日志和校验见
  `raw/continue4-race-provider-restore-logcat.txt`、`raw/continue4-provider-after-race-restore-sha256.txt`。
  `/data/local/tmp/task05-saf-race-source.kdbx` 与
  `/data/local/tmp/task05-saf-provider-restore.kdbx` 已明确删除，结果见
  `raw/continue4-device-temp-cleanup.txt`。

### 12.4 缺口与正式状态

本轮补齐了 provider 外部竞争的实际边界和失败后的 Room `ABORTED` 记录，但没有把竞争结果误报为
atomic replace 或 CAS 通过。正式 gate 仍缺：

- provider-level CAS、原子替换及独立第三进程竞争写入语义；
- candidate reopen 对 binary/附件和 KDBX4 meta custom data 的完整独立证据；
- 第 10 节之外仍需逐项复核的正式 failure-matrix 覆盖与第三方 provider 行为。

projection/outbox 无待处理项和 candidate 的标题/字段/history reopen 证据已保存，但不足以关闭上述
缺口。因此 TASK-05-SAF 正式结论继续保持 **DEFERRED**，没有伪造 PASS；未执行 `pm clear`、
Forgot Password、数据重置或猜测凭据。
