# 单 KDBX：KDX-06-A 密码读取与详情只读纵向切片

状态：**KDX-06-A 已完成（生产读桥接 + 现有密码页只读接入 + 15 个 JVM 用例 + 1 个模拟器仪器用例）**。KDX-06 父任务改为 `进行中`；KDX-06-B（新增/编辑/删除/保存、失败结果与重试）未开始；T14–T16 未被本切片覆盖，不能据此宣称通过。G1 仍**不可判定通过**。

日期：2026-10-22。分支：`no-bitwarden`。基线：`090ab213`（KDX-05-B 已完成并提交）。开始与结束前 `git status --short` 均无输出（提交前仅有本次新增/修改文件）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、API 37、Android 17、x86_64）。所有设备结论仅代表模拟器验证，不代表真机通过。

## 1. 范围与决策

### 1.1 本切片做什么

- 把密码页的列表与详情读取接到活动 KDBX 的 KDX-05-A 读模型：
  - 列表只消费 `ActiveVaultContentIndexRow` 元数据；
  - 详情只在当前有效 `ActiveVaultLease` 下经 `ActiveVaultContentReader.detail` 读取；
  - 页面不持有、不持久化秘密。
- 在主进程复用 KDX-04 的显式凭据开库/解锁链路建立活动会话；本切片不新增默认放行、设备密钥 fallback、已解锁布尔旁路或新的凭据输入。
- 锁定、过期、进程重启、换库/重新开库、源修订变化后失败关闭并清空列表/详情，不回退 Room。
- 旧 Room 身份（正数 id、`room:`/`local:`）、跨库身份、缺失条目被拒绝；旧 Room 行不删除、不清空、不迁移、不覆盖。
- 只读：没有新增/编辑/删除/保存入口；现有密码页的新增 FAB 在活动库模式下隐藏。

### 1.2 明确不做什么

- KDX-06-B 的新增、编辑、删除、保存、写失败与重试。
- KDX-07 的正式首次开库、启动导航、单库首页重做与换库 UI。
- Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、锁定/租约/授权语义。
- OTP、独立笔记、卡包、证件、Passkey、Steam、附件、历史、嵌入式内容的读取投影（KDX-08/11/12/13 的范围）。
- Bitwarden/MDBX/附近同步/KeePass 远程同步。
- 新的密码学依赖或 KDBX 内容格式变化。

## 2. 数据源与身份

| 项目 | 实现 |
| --- | --- |
| 唯一内容来源 | 活动 KDBX 在 `ActiveVaultAccessAuthority` 会话中的内存解码，经 `ActiveVaultContentReader` 读取。 |
| 列表 | `ActiveVaultContentIndexRow`：标题、用户名（`subtitle`）、分组路径、类型、收藏位、字段名、`otpAvailable`；**无密码、备注正文、OTP seed、卡包值**。 |
| 详情 | `ActiveVaultContentReader.detail(index, lease, uiKey)`；每次读取都经 authority 重新校验租约、锁世代、会话、数据库与源修订。 |
| 界面列表身份 | KDX-05-A `uiKey = kdbx:<databaseId>:<nativeUuid>`；密码页调用使用确定性负数 presentation handle（`UUID.nameUUIDFromBytes(uiKey).mostSignificantBits` 置负号）。该 handle 不是 Room 主键、不持久化。 |
| 旧身份拒绝 | `detailByHandle` 对 `handle >= 0`（Room 数字 id）直接返回 `EntryNotFound`；`kdbx:` 解析与跨库校验仍由 KDX-05-A 负责。 |
| 重复 handle | 索引构建时检测 handle 冲突，冲突则 `CorruptedSource` 失败关闭，不静默合并。 |
| Room 的作用 | 仅 `ActiveVaultRuntime.registeredDatabase` 读取 `LocalKeePassDatabase` 登记行以定位源文件/名称；不读条目内容、不写业务行。 |

## 3. 最小实现

新增生产文件：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultHomeRead.kt`
  - `ActiveVaultHomeReadState`：`Inactive` / `Active(metadata rows)` / `Locked(failure)`。
  - `ActiveVaultPresentationIdentity`：负数确定性 handle 与旧身份拒绝。
  - `ActiveVaultHomeContentSession`：绑定 KDX-05-A 索引与租约；`passwordRows`、`detailByHandle`、`revalidate`。
  - `ActiveVaultHomeReadCoordinator`：会话获取、失败关闭、锁定、退出与状态发布；失败时撤销运行时授权。
  - `ActiveVaultHomeReadBridge`：主进程生产桥接；`openForHome` 复用 `ActiveVaultRuntime.openRegisteredDatabase`。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordProjection.kt`
  - 把元数据行转换为现有 `PasswordEntryCard` 使用的元数据 `PasswordEntry`（password/notes/authenticator 为空，id 为负 handle）。
  - 详情自定义字段过滤 Monica/KPEX/`_etm_`/OTP 内部字段。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordReadViewModel.kt`
  - 仅暴露 list/detail/query/lock/exit；无写方法。
  - 2 秒一次的 `sync()` 复核；锁定/失败时清空 rows 与 detail，迟到详情结果不发布。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordPane.kt`
  - 复用现有 `PasswordEntryCard`、`InfoField`、`DetailCardSurface`、`DetailSectionLayout` 与主题。
  - 密码默认掩码、显式显示；无收藏/编辑/归档/删除/保存操作；无复制动作。
  - 锁定页只显示“数据库已锁定 / 内容已清除”、失败枚举与显式“返回”；不显示旧标题或秘密。

修改：

- `ActiveVaultRuntime.kt`：新增 `requestHomeLease()`（复用 authority 现有 MAIN 租约规则）与 `contentReader()`；未修改锁定/租约/授权语义。
- `SimpleMainScreen.kt`：VaultV2 密码页在活动库状态非 `Inactive` 时渲染只读面板；活动库模式下隐藏新增 FAB。
- `PasswordTabPane.kt`：v1 密码页同样在活动库状态下提前渲染只读面板。
- `values/strings.xml`、`values-zh-rCN/strings.xml`：只读/锁定/空列表/搜索等文案。
- `app/src/debug/AndroidManifest.xml`：登记仅 Debug 的 `Kdx06aHostActivity`（`exported=false`，无启动器/导航入口）。

新增 Debug 宿主：

- `app/src/debug/java/takagi/ru/monica/keepass/kdx06a/Kdx06aHostActivity.kt`
  - 仅用于本切片设备验证，渲染生产 `ActiveVaultPasswordPane` 与生产 ViewModel/桥接；不进入 Release。

未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、Manifest 主入口、Gradle、锁定/租约/授权语义、既有测试断言、Bitwarden/MDBX/附近同步/KeePass 远程同步代码。

## 4. 目标 JVM 测试与证据

新增测试：

- `app/src/test/java/takagi/ru/monica/keepass/kdx06a/Kdx06aSupport.kt`
  - 复用 KDX-05-A 运行时虚构 KDBX；无真实用户秘密、无提交二进制 KDBX。
- `ActiveVaultHomeReadCoreTest.kt`：6 个用例。
- `ActiveVaultHomeReadCoordinatorTest.kt`：5 个用例。
- `ActiveVaultHomeReadIsolationTest.kt`：4 个用例。

覆盖：

1. 密码列表只来自活动 KDBX，仅含 `PASSWORD` 行；列表不出现密码、备注正文、笔记标题或 OTP seed；详情返回正确密码/用户名/备注/自定义字段。
2. 锁库后 `revalidate/passwordRows/detailByHandle` 全部失败关闭（`Locked`）。
3. 会话过期后失败关闭（`Expired`）。
4. 源修订变化后失败关闭（`SourceChanged`），不返回旧快照。
5. 正数 Room id、`0`、`-1`、跨库 handle、缺失条目被拒绝（`EntryNotFound`）；另一个活动库的 session 不能寻址当前会话。
6. 协调器：有效会话发布元数据与详情；`lock()` 清空并由测试观察 lockRuntime 调用；`failOpen` 记录失败且不提供内容；`exit()` 撤销运行时并回到 `Inactive`；锁定后新会话只从运行时重新采纳。
7. 进程重启模拟：新协调器无 live session，`sync()` 保持 `Inactive`，`passwordRows/detail` 返回失败，不产生 Room 内容。
8. 列表投影 password/notes/authenticator 为空、id 为负；详情自定义字段过滤内部标记与 OTP 字段。
9. 落盘探针：临时目录预置 Room 风格数据库文件与 SharedPreferences 风格文件；读取前后文件集合与 SHA-256 不变，列表/详情不包含探针哨兵。
10. 源码守卫：生产读路径不含 Room/DAO/Repository/Context/SharedPreferences/DataStore/ContentResolver 依赖，不含 `insertPasswordEntry/updatePasswordEntry/deletePasswordEntry/insertDatabase/updateDatabase/deleteDatabaseById/encryptedPassword` 等写路径。

验证命令与结果：

```bash
./gradlew :app:compileDebugKotlin --console=plain
# BUILD SUCCESSFUL；退出 0

./gradlew :app:compileDebugUnitTestKotlin --console=plain
# BUILD SUCCESSFUL；退出 0

./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx06a.*' --console=plain
# BUILD SUCCESSFUL；退出 0
# ActiveVaultHomeReadCoreTest tests=6 failures=0 errors=0
# ActiveVaultHomeReadCoordinatorTest tests=5 failures=0 errors=0
# ActiveVaultHomeReadIsolationTest tests=4 failures=0 errors=0

./gradlew :app:testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx05b.*' \
  --tests 'takagi.ru.monica.keepass.kdx06a.*' --console=plain
# BUILD SUCCESSFUL；退出 0
# KDX-05-A 9 + KDX-05-B 21 + KDX-06-A 15 = 45 个用例，failures=0 errors=0 skipped=0

./gradlew :app:assembleDebug --console=plain
# BUILD SUCCESSFUL；退出 0

./gradlew :app:assembleDebugAndroidTest --console=plain
# BUILD SUCCESSFUL；退出 0
```

测试 XML：

- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadCoreTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadCoordinatorTest.xml`
- `app/build/test-results/testDebugUnitTest/TEST-takagi.ru.monica.keepass.kdx06a.ActiveVaultHomeReadIsolationTest.xml`
- KDX-05-A/B 的 4 个 XML 同步复跑通过。

首次测试失败：跨库用例误用了活动库口令打开 `writeOther` 夹具，返回 `InvalidCredential`。改为 `OTHER_PASSWORD` 后通过；未放宽断言。

## 5. 模拟器设备验证

设备：`emulator-5556`，`sdk_gphone16k_x86_64`，API 37，Android 17，x86_64。所有结论仅为模拟器验证。

安装：

```bash
adb -s emulator-5556 install -r \
  app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-12.APK
adb -s emulator-5556 install -r \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5556 logcat -c
adb -s emulator-5556 shell am instrument -w \
  -e class takagi.ru.monica.keepass.kdx06a.Kdx06aDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
# Time: 8.852
# OK (1 test)
# 退出 0
```

验证内容：

1. 使用测试资产 `app/src/androidTest/assets/kdx04/password.kdbx`（虚构口令 `kdx02-password-fixture`、条目 `KDX02_ACTIVE_ALPHA/BETA`）经 `ActiveVaultHomeReadBridge.openForHome` / `ActiveVaultRuntime.openRegisteredDatabase` 显式开库。
2. 启动 Debug-only `Kdx06aHostActivity`，驱动生产列表/详情面板：
   - 列表显示 ALPHA/BETA 与用户名；语义树中不含 `kdx02-entry-secret-alpha`、`KDX02_ACTIVE_NOTE_ALPHA`；截图 `list.png`。
   - 点击 ALPHA，详情默认掩码；点击显示后出现虚构密码；详情含虚构备注；截图 `detail.png`。
   - 返回列表后向 KDBX 文件追加字节，2 秒复核窗口内进入锁定页；列表标题与秘密均消失；截图 `revision-locked.png`。
   - 恢复夹具并经同一显式链路重新开库，列表恢复；调用 `ActiveVaultRuntime.lock()` 后进入锁定页，标题消失；截图 `lock.png`。
3. force-stop 重启：`am force-stop` 后重新启动应用，停在 “Enter your master password” 登录页；`uiautomator dump` 与截图均不含 `KDX02_ACTIVE_ALPHA` 或虚构秘密；无 FATAL。说明进程重启后不会恢复旧活动内容。

首次设备运行失败为 **APK 陈旧**：测试 APK 已包含 `Kdx06aHostActivity`，但设备上的 app APK 仍是加入宿主前的构建，抛出 `NoClassDefFoundError`。重新 `assembleDebug`、重装后通过；不是代码缺陷，也未修改断言。

证据路径（文本语义树、uiautomator dump 与 logcat 已提交；PNG 截图因仓库 `docs/**/*.png` 忽略策略保留在工作区与设备目录，未作为提交内容）：

- `docs/verification/kdx06a-20261022/list.png`
- `docs/verification/kdx06a-20261022/list-semantics.txt`
- `docs/verification/kdx06a-20261022/detail.png`
- `docs/verification/kdx06a-20261022/detail-semantics.txt`
- `docs/verification/kdx06a-20261022/revision-locked.png`
- `docs/verification/kdx06a-20261022/revision-locked-semantics.txt`
- `docs/verification/kdx06a-20261022/lock.png`
- `docs/verification/kdx06a-20261022/lock-semantics.txt`
- `docs/verification/kdx06a-20261022/restart-screen.png`
- `docs/verification/kdx06a-20261022/restart-ui.xml`
- `docs/verification/kdx06a-20261022/logcat.txt`
- `docs/verification/kdx06a-20261022/androidruntime.txt`
- `docs/verification/kdx06a-20261022/restart-androidruntime.txt`

计数核对：

- 列表语义中虚构密码/备注出现次数均为 0；详情语义中虚构密码出现 1 次（仅详情）。
- 锁定/修订锁定语义中 ALPHA 标题出现次数为 0。
- 重启 UI 中 ALPHA 与虚构密码出现次数为 0。
- `logcat` / `AndroidRuntime` 中 `FATAL EXCEPTION` 为 0。

APK：

- `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-12.APK`
- SHA-256 `7523726cffe94a68618f05dc5f9ec225ade8e59b558238907a2b9349def1df6d`
- 设备为 x86_64 模拟器；该 Debug APK 已验证安装、测试驱动与截图。未做 Release/R8。

## 6. 首页接入状态与未覆盖项

### 6.1 已接线

- VaultV2 密码页（`SimpleMainScreen.RenderVaultV2Tab`）与 v1 密码页（`PasswordTabPane`）在活动库状态非 `Inactive` 时渲染生产只读面板；活动库模式下隐藏新增 FAB。
- 活动库面板不依赖 Room 条目内容，不在锁定时回退旧列表；显式锁定/退出后才回到原首页（`exit()` 会撤销运行时会话）。

### 6.2 未设备驱动

`emulator-5556` 上现有应用数据已有未知主密码；按任务要求未猜测、未 `pm clear`、未绕过。用户选择跳过首页驱动。因此：

- 生产桥接、生产只读面板、锁定/修订失败关闭已由 Debug-only 宿主在真实主进程驱动并截图。
- `SimpleMainScreen` / `PasswordTabPane` 的首页分支已编译并接线，但**未在本次设备上驱动**；该分支的正式设备验收留给 KDX-07/后续。

### 6.3 本切片未覆盖

- KDX-06-B：新增/编辑/删除/保存、写失败分类、重试、只读拒绝结果。
- OTP、独立笔记、卡包、证件、Passkey、Steam、附件、历史、嵌入式子项与自定义字段类型/保护位。
- 分类同构、收藏/归档保留操作、批量操作、搜索字段与现有首页完全对齐；当前只读面板仅投影 `PASSWORD` 类型与元数据搜索。
- 正式首页开库入口、启动导航、换库确认（KDX-07）。
- 屏幕锁定/后台超时/主任务移除的独立设备驱动；本切片依赖 KDX-04 既有语义与 JVM 锁定/过期测试。
- 进程内真实 LMK、Release/R8、真实设备。

## 7. 剩余风险

- 2 秒一次的完整 `sync()` 会重新校验源修订（可能读取整个 KDBX），大库与低端设备存在 CPU/I/O 成本；KDX-06-B/07 应改为更轻的修订探针或前台节流。
- 活动库状态为内存态：进程重启后不会恢复活动面板，而是回到原应用登录/首页；已验证不会显示旧活动内容，但“重启后显示锁定面板”不是本切片的行为。
- 详情秘密仅存在于 ViewModel/Compose 内存；锁定后清空引用，但不承诺物理清零。
- `openForHome` 是测试/未来 KDX-07 的显式入口；本切片没有生产 UI 调用点。任何新调用必须继续使用显式凭据与现有锁定语义。
- 密码页会采纳主进程中**任何**已发布的活动会话，包括 IME 解锁产生的会话；该会话在密码页显示期间保持只读，直到锁定、超时或显式退出。正式首页开库/换库入口仍归 KDX-07。
- Debug 宿主不进入 Release；Release 未验证。
- 其他底部标签页仍使用既有本地/投影行为；活动库模式下跨标签一致性属于 KDX-07/08。

## 8. G1 条件证据状态

G1 条件“活动内容不经原持久化投影泄露”：

- **新增模块级与模拟器证据**：列表仅元数据、无秘密；详情只在有效租约下读取；锁定/过期/源修订变化/进程重启失败关闭；旧 Room 身份拒绝；落盘探针不改旧文件；源码守卫无 Room/DAO/写路径；模拟器列表语义无秘密、锁定/重启后无旧内容。
- **仍不足以判定通过**：未覆盖全部内容类型、正式首页开库/导航、KDX-16 恢复/凭据变更、Release/R8、真实设备；真实应用数据库/WAL/SHM、偏好、日志、缓存、附件的完整审计未完成；活动库读路径仍依赖主进程内存态。
- 因此 **G1 仍不可判定通过**，不得以本切片结果标记 G1、KDX-05 或 KDX-06 通过。

## 9. 工作区与提交

- 新增：`ActiveVaultHomeRead.kt`、`ActiveVaultPasswordProjection.kt`、`ActiveVaultPasswordReadViewModel.kt`、`ActiveVaultPasswordPane.kt`；Debug 宿主；KDX-06-A 的 4 个 JVM 测试文件与 1 个仪器测试文件；本文件与设备证据目录。
- 修改：`ActiveVaultRuntime.kt`、`SimpleMainScreen.kt`、`PasswordTabPane.kt`、Debug Manifest、中英文字符串、tracker。
- 未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、锁定/租约/授权语义、主 Manifest 入口、Gradle、既有测试断言。
- 提交：`e73cfdcf` `feat(keepass): 接入活动库密码只读列表与详情切片`；本文件与 tracker 使用 `docs(keepass): ...` 本地提交；未推送。
- 未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容；全部为虚构测试夹具。
