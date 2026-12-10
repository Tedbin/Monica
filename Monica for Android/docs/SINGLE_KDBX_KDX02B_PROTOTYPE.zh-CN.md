# 单 KDBX 项目 KDX-02-B：独立进程受限读取与撤销最小原型

日期：2026-10-20

状态：**已完成（限定原型，含模拟器独立进程验证）**。父任务 KDX-02 保持 `进行中`。本文件不表示正式 IPC 协议、数据源选型、正式业务实现、正式 UI 接入或生产 IPC 已完成。

依据：

- [单 KDBX 直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)
- [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)
- [KDX-01 基线审计](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)，第 6–7.2 节
- [KDX-02-A 原型](SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md)
- [实施跟踪表](SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md)
- [技术审计](SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md)
- [ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)

## 1. 基线与边界

| 项目 | 结果 |
| --- | --- |
| 分支 | `no-bitwarden` |
| 基线 SHA | `d90ac63e1abd565cb2887fafd4fec4aa64d57580` |
| 开始前工作区 | 干净 |
| 本次改动范围 | 仅 `app/src/test/java/takagi/ru/monica/keepass/kdx02b/**`、`app/src/androidTest/java/takagi/ru/monica/keepass/kdx02b/**`、`app/src/androidTest/assets/kdx02b/**`、`app/src/androidTest/AndroidManifest.xml` 的测试专用组件、本文件、tracker 状态与接力记录 |
| 未改动 | `app/src/main/**`、生产 Manifest、Gradle、Room schema、共享 DAO、现有生产接口、应用数据 |
| 模拟器验证 | `emulator-5554`；`PHY110`；Android 15/API 35；ABI `x86_64,arm64-v8a,x86` |
| 未执行 | Release/R8、锁屏、真实 IME 面板、真实 Autofill/Passkey/附件链路 |
| Gradle connected 限制 | `:app:connectedDebugAndroidTest` 在 UTP 安装阶段失败，未执行测试；改用 ADB instrumentation，详见 7.5–7.6 |

新测试位于未被 `app/build.gradle` 排除的包 `takagi.ru.monica.keepass.kdx02b`。`app/build.gradle` 未增加或放宽任何测试排除规则。

## 2. 原型结构

### 2.1 JVM 请求代理原型

`Kdx02bRequestBrokerPrototype` 是测试包内的纯 Kotlin 状态机，用于可重复验证：

- 调用者 UID/PID/进程名与调用令牌；
- provider 进程身份/进程 nonce；
- 活动库 ID、请求 ID、用途、源修订、锁世代；
- 面板 ID、输入目标 ID、请求 TTL 与会话 TTL；
- 请求完成/取消、面板结束、目标切换、锁定与进程重启；
- 响应构建与最终发布之间的二次校验。

该状态机不代表正式 Android 生命周期或 IPC 实现。

### 2.2 测试专用独立进程 provider

`Kdx02bTestVaultProvider` 只存在于 `androidTest` APK，声明为 `android:process=":kdx02b_vault"`，不进入生产 Manifest。它：

- 仅接受同签名且属于 Monica 目标包或测试包的调用者；
- 在真实 `Binder.getCallingUid()`/`getCallingPid()` 边界上记录调用者身份并校验 `callerToken`、`processNonce`、预期 UID/PID、provider PID；
- 从测试 APK assets 中的虚构 KDBX 由仪器测试解码后，以 `Bundle` 传入 provider 进程，只保存在该进程内存；
- 不打开 Room，不读取应用数据目录，不写 KDBX 源，不复制密钥文件或持久凭据；
- 只向测试进程返回虚构条目字段；
- 支持测试专用锁定、完成、取消、面板结束、目标切换、源修订变化、存储探针和进程终止命令。

### 2.3 `exported` 偏离说明

KDX-01 的验收契约写“优先最小受控 provider”，派单允许在必要时声明测试专用 `exported=false` 组件。本次实际使用 `exported=true`，原因不是放宽正式实现边界，而是 Android 测试架构限制：

- `AndroidJUnitRunner` 以目标应用 UID 运行测试方法；
- `androidTest` APK 的 provider 运行在测试 APK UID（本次合并后为 `takagi.ru.monica.test`）；
- `exported=false` 时，目标应用 UID 无法通过 `ContentResolver.call` 访问测试 APK provider。

因此 provider 保持测试专用，并在代码入口执行同签名校验与目标包校验。该形态只用于原型：它证明了跨进程读取与撤销可以实现，但**不能**未经重新设计直接晋升为生产 IPC；正式实现仍需评估 `exported=false` 的生产进程/provider 布局、权限、signature 保护及调用者包/UUID 解析。

## 3. 数据源结论

**数据源选型仍未决定。** 本原型没有比较或批准内存 Room、受保护投影、SQLCipher、代理/内容提供器或其他持久化方案。

- JVM 与仪器原型均只在测试进程/provider 进程内存中持有从测试 KDBX 解码出的条目；
- 这不是共享明文持久库，也不构成正式数据源；
- 只读源允许受限读取，原型拒绝写操作，不将源复制成可写库；
- 选型仍需在后续检查点通过持久化、锁定后清理、进程死亡和设备探针比较。

## 4. 虚构材料

测试 KDBX 仅来自既有 KDX-02 虚构夹具，未读取真实用户秘密、密钥或数据库。

| 文件 | SHA-256 | 用途 |
| --- | --- | --- |
| `app/src/androidTest/assets/kdx02b/password.kdbx` | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` | 活动测试库，`KDX02_ACTIVE_ALPHA`、`KDX02_ACTIVE_BETA` |
| `app/src/androidTest/assets/kdx02b/other-registered.kdbx` | `feb1c8ed2554e10bc9984f6c152d5a6d1a47fef9877aee3ed1157497b2e7b386` | 其他登记库隔离对照，`KDX02_OTHER_DB_ENTRY` |

两个文件与 `app/src/test/resources/kdx02/` 的既有虚构夹具逐字节一致。随机源修订名 `rev-a`/`rev-b` 只用于测试。

## 5. 行为证据

### 5.1 JVM 原型：已执行

目标测试 `Kdx02bRequestBrokerPrototypeTest` 共 11 个用例，全部通过：

| 行为 | 覆盖 |
| --- | --- |
| 受限读取 | 正确请求读取 `KDX02_ACTIVE_ALPHA` |
| 跨库隔离 | 请求活动库时读取其他库条目返回 `CrossVaultRejected`；请求库 ID 不匹配返回 `VaultMismatch` |
| 调用者身份 | 错误令牌、错误预期 UID、错误预期 PID、错误 provider PID 分别可区分 |
| 用途 | 未允许用途在签发请求时返回 `PurposeNotAllowed`，篡改用途返回 `PurposeMismatch` |
| 请求 ID | 未知请求返回 `UnknownRequest`，完成后的复用返回 `RequestCompleted` |
| 锁定 | 锁定后旧请求与新请求均返回 `Locked`，锁世代递增 |
| 迟到结果 | 响应构建后锁定，发布返回 `Locked`，不返回条目内容 |
| 完成/取消/超时 | `RequestCompleted`、`RequestCancelled`、`Expired` 可区分 |
| 面板/输入目标 | 面板结束返回 `PanelEnded`；旧目标返回 `InputTargetChanged`；新面板/新目标可重新授权 |
| 源修订 | 旧请求返回 `SourceChanged`；旧修订签发被拒；新修订可签发 |
| 只读 | 只读源写操作返回 `ReadOnly`，源写计数为 0 |
| 进程重启 | 旧 nonce/请求返回 `ProcessRestarted`；新作用域需重新开库 |
| 测试 KDBX 存储探针 | 打开/读取/锁定前后测试临时目录文件集合不变；源 KDBX 哈希不变；虚构明文标记未落盘；单独写入的 `KDX02_DECOY_ONLY` 可被检出 |

### 5.2 Android 独立进程仪器测试：已执行

`Kdx02bIpcInstrumentedTest` 与测试专用 provider 已在 `emulator-5554` 的真实独立进程中执行。目标应用包 UID 为 `10066`，测试/provider 包 UID 为 `10067`；仪器测试进程 PID 为 `31666`，provider 进程 PID 从 `31692` 变为 `31707`，证明进程重启用例经过真实进程死亡与重建。provider 运行于 `takagi.ru.monica.test:kdx02b_vault`，authority 为 `takagi.ru.monica.test.kdx02b.vault`。

共 11 个用例（A–J、Z），全部通过，覆盖：

| 用例 | 已验证行为 |
| --- | --- |
| A | 真实 provider PID/UID 与测试进程不同；活动库读取成功；跨库、错误库、用途、请求 ID、调用令牌、UID、PID、provider PID、用途许可和源修订均被拒绝 |
| B | 响应构建后锁定，发布被拒；旧请求和新请求均拒绝；锁世代递增 |
| C | 请求完成后同 ID 复用被拒，新请求可签发 |
| D | 取消后旧请求被拒 |
| E | 超时返回 `Expired`，随后锁定返回 `Locked` |
| F | 面板结束后旧请求与新面板请求被拒，新面板可授权 |
| G | 输入目标切换后旧目标请求被拒，新目标可授权 |
| H | 源修订变化后旧请求与旧修订签发被拒，新修订可签发 |
| I | 只读源写操作返回 `ReadOnly`，源写计数为 0 |
| J | provider 的 `cacheDir/filesDir` 测试探针可检出诱饵标记，但未检出活动/其他库明文标记或可恢复材料；源 KDBX 哈希不变 |
| Z | 终止 provider 进程后旧 nonce/请求被拒；新进程未重新开库时返回 `Locked` |

本次模拟器执行结果为 `OK (11 tests)`、`INSTRUMENTATION_CODE: -1`（Android instrumentation 正常成功结果），命令退出状态为 0。因此 T10/T11/T12 可在**限定原型范围**内记录为通过；T09/T13/T14 仍只记录本次覆盖的子集，不能据此宣称对应 T 编号整体通过。真实 IME/Autofill/Passkey/SAF、系统生命周期、锁屏和生产 IPC 仍未覆盖。

## 6. 验收结果

| 规格 | 本检查点相关行为 | 结果 |
| --- | --- | --- |
| T10 | 主会话复用、请求用途与临时请求边界 | **限定原型通过**：JVM 与真实独立进程验证请求用途、调用者身份和临时请求边界；真实主应用会话复用与系统请求链路未覆盖，不宣称生产整体通过 |
| T11 | 完成、取消、超时、换库/源修订后旧请求拒绝 | **限定原型通过**：完成、取消、超时、面板结束、目标切换、源修订变化和锁定后旧请求均被拒绝；KDX-03 的提交/恢复未覆盖 |
| T12 | 独立 IME 进程、面板结束、输入目标切换 | **限定原型通过**：真实独立进程 provider 验证面板结束、输入目标切换和进程重启；真实 `:ime`、系统 `InputConnection` 与 IME 面板生命周期未覆盖 |
| T09 子集 | 响应构建后、发布前锁定，迟到结果不发布 | **限定原型子集通过**：JVM 与独立进程均验证构建后锁定使发布失败；不宣称 T09 整体通过 |
| T13 子集 | 只读源不复制可写库，不生成内部凭据副本 | **限定原型子集通过**：JVM 与 provider 探针验证只读拒绝和源写计数为 0；不覆盖附件/Steam/Passkey，不宣称 T13 整体通过 |
| T14 子集 | cache/files 测试目录中虚构标记与可恢复材料扫描 | **限定原型子集通过**：JVM 临时目录与 provider `cacheDir/filesDir` 探针通过；不覆盖 Room/WAL/SHM、preferences、日志或设备密钥恢复，不宣称 T14 整体通过 |

未覆盖：

- 真实 `:ime` 输入法进程、系统 `InputConnection`、IME 面板生命周期与真实输入目标包；
- 真实 Autofill、Credential Provider、Passkey、附件、Steam、SAF；
- 真实主应用会话复用的 Android 生命周期接入；
- 锁屏、设备解锁、主任务移除的设备行为；
- Room/WAL/SHM、真实 cacheDir/filesDir、preferences、日志、附件预览与恢复副本的全量落盘取证；
- 换库失败/取消、提交中锁定和进程死亡恢复（KDX-03 范围）；
- Release/R8、APK 签名、安装、冷启动和设备验收。

## 7. 验证命令与结果

### 7.1 JVM 目标原型

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.keepass.kdx02b.Kdx02bRequestBrokerPrototypeTest
```

结果：`BUILD SUCCESSFUL in 12s`；11 个测试，`skipped=0`、`failures=0`、`errors=0`。

### 7.2 KDX-02 全包 JVM 回归

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests 'takagi.ru.monica.keepass.kdx02.*' \
  --tests 'takagi.ru.monica.keepass.kdx02b.*'
```

结果：`BUILD SUCCESSFUL in 27s`；3 个测试套件、29 个测试，`skipped=0`、`failures=0`、`errors=0`。

### 7.3 非设备 AndroidTest 编译

```bash
./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain
```

结果：`BUILD SUCCESSFUL in 15s`。Manifest 合并产物中可确认测试 provider 具有：

```text
authorities="takagi.ru.monica.test.kdx02b.vault"
process=":kdx02b_vault"
```

该命令只证明测试源码与 Manifest 可编译/合并，不证明独立进程安全行为。

### 7.4 生产 Kotlin 编译

```bash
./gradlew compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL in 9s`。仅有既有 AGP `compileSdk 36` 提示和 `SettingsScreen` 弃用警告。

### 7.5 Gradle connected test 工具限制

以下 Gradle connected 命令已尝试，但在 UTP/设备安装阶段失败，未执行测试：

```bash
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest \
  --console=plain -Pandroid.injected.build.abi=arm64-v8a \
  -Pandroid.testInstrumentationRunnerArguments.class=takagi.ru.monica.keepass.kdx02b.Kdx02bIpcInstrumentedTest
```

结果：`BUILD FAILED`，`Finished 0 tests`，UTP 报告 `List of APKs is empty: the main APK must be specified.`。该模拟器为 x86_64 + ARM native bridge，而当前 Debug 产物是 `arm64-v8a` split；UTP 未正确处理该 split 安装。另一次 `./gradlew connectedDebugAndroidTest` 还误入了 `:mdbx-engine` 并因测试类加载失败而中止。两者均为环境/工具链限制，不是 `Kdx02bIpcInstrumentedTest` 的行为失败，也不能作为通过证据。

### 7.6 ADB 独立进程仪器测试

在 `emulator-5554` 上安装同一 Debug 主 APK 与 androidTest APK 后执行：

```bash
adb -s emulator-5554 install -r -t \
  'app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102012-01.APK'
adb -s emulator-5554 install -r -t \
  'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
adb -s emulator-5554 shell am instrument -w -r \
  -e class takagi.ru.monica.keepass.kdx02b.Kdx02bIpcInstrumentedTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

结果：命令退出状态 0，输出 `OK (11 tests)`、`INSTRUMENTATION_CODE: -1`。日志保存在 `/tmp/kdx02b-instrumentation-rerun.log`；设备状态为 `emulator-5554`、`PHY110`、Android 15/API 35、ABI `x86_64,arm64-v8a,x86`。

## 8. 保留/淘汰方案与理由

**建议保留为后续设计输入：**

- 调用令牌 + 进程 nonce + 调用者/提供者 UID/PID + 库/请求/用途/修订/锁世代/面板/目标的复合作用域；
- 读取前与发布前双重校验；
- 完成、取消、超时、面板结束、目标切换、锁定和进程重启的可区分失败；
- 测试专用独立进程 provider + 仪器测试形态；
- 虚构 KDBX、诱饵标记和存储扫描方法。

**建议淘汰或不得直接晋升：**

- 测试 APK 的 `exported=true` provider 形态；
- 通过 `Bundle` 传递解码后条目的测试 IPC；
- 内存 `LinkedHashMap` 数据源与测试进程内锁世代；
- `simulate-source-change`、`kill-process` 等测试钩子；
- 任何把本原型直接接入正式 IME、Autofill、Passkey、UI 或 Repository 的做法。

## 9. 残余风险

1. 独立进程路径已有模拟器证据，但测试 provider 为 `exported=true`，且依赖测试 APK 与目标应用的 UID 布局；正式实现必须在生产进程/provider 布局中重新设计 `exported`、权限、签名和调用者解析。
2. 未验证真实 IME 输入目标、面板生命周期与主应用锁定的跨进程撤销。
3. 未验证 Android 进程死亡后的恢复、系统请求取消和迟到 Binder 响应。
4. 未验证 Room/WAL/SHM、真实应用目录、preferences、日志和附件/恢复材料。
5. 未验证真实用户秘密、真实密钥文件、真实锁屏和 Release/R8。
6. 数据源选型仍未决定，不能以本原型的进程内内存条目作为正式方案。

## 10. 下一检查点建议

1. 本检查点已完成模拟器验证；下一检查点应由用户明确授权后评审 KDX-04 的生产 IPC `exported`/权限/调用者解析与生命周期契约，不能直接把测试 provider 晋升为生产组件。
2. 数据源仍由后续受权检查点比较内存 Room、受保护投影、代理等方案；KDX-03 仍不得因本原型自动开始。
