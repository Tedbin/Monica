# 单 KDBX 项目 KDX-03-B：凭据变更中断与恢复最小原型

日期：2026-10-20

状态：**已完成（限定 JVM 状态机原型与模拟器真实独立进程死亡验证均通过）**。父任务 KDX-03 已按 A/B 退出条件复核收口为 `已完成`；G1 仍不能判定通过。本文件不表示数据源选型、正式凭据变更实现、正式 IPC、正式业务代码或正式 UI 已完成。

依据：

- [单 KDBX 直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)，T19、T17、T20 及恢复分类
- [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)
- [KDX-01 基线审计](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)，第 8.2 节
- [KDX-03-A 原型记录](SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md)
- [实施跟踪表](SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md)
- [技术审计](SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md)，写入会话、恢复副本、投影回放和写失败回滚
- [ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)

## 1. 基线与边界

| 项目 | 结果 |
| --- | --- |
| 分支 | `no-bitwarden` |
| 基线 SHA | `f59c1a0ae3e6c2eb9b92b2853ce24db3736e63fd` |
| 开始前工作区 | 干净 |
| 本次改动范围 | `app/src/test/java/takagi/ru/monica/keepass/kdx03b/**`、`app/src/androidTest/java/takagi/ru/monica/keepass/kdx03b/**`、`app/src/androidTest/assets/kdx03b/**`、`app/src/androidTest/AndroidManifest.xml` 的测试专用 provider、本文件、tracker 的 KDX-03-B 状态与接力记录 |
| 未改动 | `app/src/main/**`、生产 Manifest、Gradle、Room schema、共享 DAO、现有生产接口、应用数据 |
| 设备验证 | `emulator-5554`（PHY110，Android 15/API 35，ABI `x86_64`）：`OK (8 tests)` |
| 真实进程死亡 | **通过**：测试专用 provider 在 `:kdx03b_credentials` 独立进程中使用 `Process.killProcess(Process.myPid())` 自毁；PID 变化见第 7.8 节 |

新测试位于未被 `app/build.gradle` 排除的包 `takagi.ru.monica.keepass.kdx03b`，未修改测试排除规则。

## 2. 原型说明

### 2.1 可保留为后续设计输入

- 凭据变更提交点：完整 fsync 的候选 KDBX 通过原子替换成为源 KDBX 的那一刻。
- 准备、候选创建、候选验证、源写入、登记更新、投影收尾六个阶段的故障注入形态。
- 提交前失败保持源和历史副本不变；提交后失败保留已持久化新修订，不用旧材料回写覆盖。
- 显式旧/新复合凭据模型：密码、仅密钥文件、密码+密钥文件；候选必须由新凭据重新打开，旧凭据必须被拒绝。
- 历史副本与事务恢复副本分离：历史副本只由旧凭据打开，不自动删除、不重新加密、不被新凭据覆盖。
- 恢复分类与副作用分离：只读加载、投影回放、显式事务恢复、写失败 durable 收尾分别验证。
- 锁定后拒绝新变更；锁定不删除已提交修订和恢复材料。
- 重试幂等：已提交标记再次请求返回 `AlreadyCommitted`，不产生重复条目或重复登记。
- 测试 KDBX、虚构标记、诱饵标记和存储探针形态。

### 2.2 仅用于验证，不得直接晋升为生产实现

- `Kdx03bCredentialChangePrototype` 是 JVM 测试包内的文件型状态机，不是生产凭据变更执行器。
- `Kdx03bCredentialTestProvider` 是 androidTest APK 内的 Java 文件协议替身，不是生产写入执行器。
- 测试 APK 独立进程 classpath 不包含目标 APK 的 Kotlin runtime，因此 provider 必须保持 Java/自包含。
- `ledger.properties`、`registration.properties`、`projection.properties` 和 `committed.properties` 是测试专用协调/投影替身，不是 Room、WAL、SQLCipher 或正式恢复表。
- `Kdx03bSimulatedProcessDeath` 只在同一 JVM 中停止状态机推进；它不能证明 Android 进程死亡、Binder 断开、文件系统断电或系统杀进程行为。
- 设备用例中的 `PROCESS_DEATH` 是真实独立进程死亡，但 provider 只执行文件协议；候选 KDBX 编码/解码仍由 instrumentation 进程完成。
- 测试 provider 的 `exported=true` 是同签名测试架构的偏离；代码内校验同签名及目标包，但该形态不得直接晋升生产。
- `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` 只在 Android 内部测试目录验证，未证明 SAF、跨 provider 和异常断电下等价。
- 本原型没有接入 `KdbxWriteTransaction`、`KeePassKdbxService`、`KeePassCredentialTransitionStore`、Room 或任何正式用户流程。

### 2.3 建议淘汰及理由

- 淘汰 `ledger.properties`、`registration.properties`、`projection.properties` 和 `committed.properties` 作为正式协调/登记/投影/幂等依据；它们只证明测试协议，不能代表 Room 事务、WAL/SHM 或受保护投影。
- 淘汰 `Kdx03bCredentialTestProvider` 的文件协议、`exported=true` 和同签名调用者校验作为正式 IPC 设计；正式 IPC 必须在 KDX-04 中重新评审权限、调用者身份、生命周期和撤销。
- 淘汰把 `ATOMIC_MOVE` 直接当作 SAF、跨 provider 或所有文件系统保证的做法；正式实现必须处理 rename/fsync 失败与异常断电。
- 淘汰 `Kdx03bSimulatedProcessDeath` 作为真实进程死亡证据；JVM 注入只用于状态机验证，真实进程死亡必须继续由独立进程设备测试证明。
- 淘汰把测试凭据指纹、测试历史副本路径或测试恢复文件布局直接写入正式数据模型的方案；正式所有权与清理边界仍须在 KDX-16 评审。
- 淘汰任何将本原型状态机、测试 provider 或测试文件协议直接接入 Repository、Room、正式 UI、Autofill/IME 或 Passkey 流程的做法。

## 3. 数据源结论

**数据源选型仍未决定。** 本原型只使用测试目录中的真实 KDBX 编解码、真实原子文件替换和测试属性文件，没有比较或批准内存 Room、受保护投影、SQLCipher、代理/内容提供器或其他持久化方案。测试登记/投影只用于观察副作用和幂等，不构成正式数据源证据。

## 4. 虚构测试材料与存储布局

复用既有 KDX-02/KDX-03-A 虚构密码库，不读取真实用户秘密。

| 文件 | SHA-256 | 用途 |
| --- | --- | --- |
| `app/src/test/resources/kdx02/password.kdbx` | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` | JVM 源库、候选和恢复副本 |
| `app/src/test/resources/kdx02/kdx02-keyfile.xml` | `c94accb2c20365e97d0277b4623833ff0bf98cf38901733de80cd27c5a6cd8b3` | 仅密钥文件与组合凭据测试 |
| `app/src/test/resources/kdx02/kdx02-wrong-keyfile.xml` | `2510efcd79cbdca757b9252206d4bfeba0dc25dac8a01f955d489cf13fcb6b1a` | 替换密钥文件测试 |
| `app/src/androidTest/assets/kdx03b/password.kdbx` | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` | 设备测试虚构 KDBX 副本 |

虚构标记包括 `KDX03B_COMMIT_OK`、`KDX03B_PRECOMMIT_*`、`KDX03B_DURABLE_*`、`KDX03B_POSTCOMMIT_*`、`KDX03B_FINALIZE_*`、`KDX03B_RETRY`、`KDX03B_CONFLICT_CANDIDATE`、`KDX03B_EXTERNAL_CONFLICT`、`KDX03B_STORAGE_PROBE`、`KDX03B_DECOY_ONLY` 及设备用例的 `KDX03B_DEVICE_*`。测试代码中的口令、条目密码和密钥文件均为既有虚构夹具材料，不是用户凭据。

每个测试临时目录的布局与所有权：

| 路径 | 所有者 | 生命周期与清理边界 |
| --- | --- | --- |
| `source.kdbx` | 源库 | 只在候选完整 fsync 后原子替换；提交前失败保持原修订 |
| `candidates/candidate-<tx>.kdbx` | 当前事务 | 成功收尾或提交前中止后删除；提交后中断/冲突时保留供恢复或诊断 |
| `candidates/source-<tx>.tmp` | 源替换 | 成功替换或中止后删除；进程中断遗留由恢复清理；绝不作为成功依据 |
| `recovery/recovery-<tx>-base.kdbx` | 当前事务恢复 | 源替换前创建并校验；提交后中断/冲突时保留；成功收尾且未锁定时删除 |
| `historical/historical-<n>.kdbx` | 历史凭据材料 | 初始化后不再改写；不由新凭据重新加密，不自动删除 |
| `ledger.properties` | 恢复协调 | 原子写入；只保存事务、标记摘要、修订和状态，不保存虚构标记明文 |
| `registration.properties` | 测试登记替身 | 提交后登记；恢复回放时幂等重写；不代表正式 Room |
| `projection.properties` | 测试投影替身 | 按标记幂等；只用于本原型，不代表正式投影 |

## 5. 凭据变更协议与提交点

### 5.1 阶段

| 阶段 | 观察点 |
| --- | --- |
| `PREPARE` | 读取源、识别当前旧/新凭据、确认基线修订、检查是否已有同标记 |
| `CANDIDATE_CREATE` | 用新复合凭据重新编码候选、写入并原子提升候选文件 |
| `CANDIDATE_VERIFY` | 新凭据重新解码候选、核对唯一标记、确认旧凭据不能打开 |
| `SOURCE_WRITE` | 写入基线恢复副本，再写入源临时文件并原子替换源 KDBX |
| `REGISTRATION_UPDATE` | 更新测试登记到新凭据与候选修订 |
| `PROJECTION_FINALIZE` | 从已持久化源回放测试投影并标记完成 |

### 5.2 提交点

提交点是 `SOURCE_WRITE` 阶段中，完整候选临时文件经原子替换成为 `source.kdbx` 的那一刻。`SOURCE_WRITE/BEFORE` 属于提交前，`SOURCE_WRITE/AFTER` 属于提交后。

- 提交前失败不得留下可被误认为成功的内容；源和历史副本不变。
- 提交后失败不得回滚已持久化修订，也不得用旧凭据材料覆盖新源。
- 登记和投影失败进入 durable recovery；恢复只回放登记/投影，不重写源。

### 5.3 故障模式

| 模式 | 行为 |
| --- | --- |
| `LOCK` | 递增锁世代并拒绝新的内容操作；提交前中止，提交后返回 durable（投影已完成后为已提交），不删除恢复材料 |
| `CANCEL` | 抛出取消信号；提交前源不变，提交后源修订保留并进入恢复分类 |
| `PROCESS_DEATH` | JVM 中抛出测试专用中断信号；设备测试中由 provider 调度真实 `Process.killProcess(Process.myPid())` |
| `FAIL` | 注入普通写入失败；提交前清理临时/候选/恢复材料，提交后进入 durable recovery |

## 6. 行为证据

### 6.1 成功变更

- 源修订变化，源库可由新凭据打开，旧凭据被拒绝。
- 源中恰好一个虚构标记条目。
- 登记和测试投影各完成一次。
- 历史副本修订不变，旧凭据仍可打开，新凭据不能打开。
- 成功收尾后无候选、临时或恢复残留。

### 6.2 提交前故障矩阵

对 `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`SOURCE_WRITE/BEFORE` 分别注入 `LOCK`、`CANCEL`、`PROCESS_DEATH`、`FAIL`：

- 源修订保持不变；
- 历史副本修订保持不变；
- 源仍由旧凭据打开，新凭据被拒绝；
- 测试投影为空；
- 恢复分类为 `aborted` 或无恢复；
- 候选、临时和恢复材料在恢复后清理；
- 没有把候选、临时文件或 ledger 当作成功内容。

### 6.3 源写入后故障

对 `SOURCE_WRITE/AFTER` 注入 `LOCK`、`CANCEL`、`PROCESS_DEATH`：

- 源修订已变为候选修订；
- 源由新凭据打开，旧凭据被拒绝；
- 投影尚未完成时为空；
- 恢复分类为 `durable`，随后登记/投影幂等回放；
- 再次恢复返回 `AlreadyApplied`，源条目和投影不重复；
- 锁定场景保留候选和恢复材料，不因锁定删除；
- 历史副本未被新凭据覆盖。

### 6.4 登记与投影阶段故障

- `REGISTRATION_UPDATE/BEFORE/FAIL`、`PROJECTION_FINALIZE/BEFORE/FAIL`：源已持久化，返回 durable；恢复只回放登记/投影，不重写源。
- `REGISTRATION_UPDATE/AFTER` 的锁定/取消/进程死亡：源和投影状态按实际进度保留，恢复为 durable 或已应用。
- `PROJECTION_FINALIZE/AFTER` 的锁定/取消/进程死亡：投影已完成，恢复为 `AlreadyApplied`，不会错误回滚或重复写入。
- 连续恢复两次仍只有一个源标记和一个投影条目。

### 6.5 复合凭据与历史边界

- 密码 → 仅密钥文件；
- 仅密钥文件 → 另一个仅密钥文件；
- 密码+密钥文件 → 新密码+新密钥文件；

三种变更均满足：源只由新凭据打开，旧凭据被拒绝，历史副本只由旧凭据打开且修订不变。该证据验证的是测试文件协议，不是正式 `KeePassCredentialTransitionStore` 的替代。

### 6.6 重试、冲突与显式恢复

- 同一已提交请求重试返回 `AlreadyCommitted`，源修订、标记数量和投影均不重复。
- durable 中断后恢复成功，再重试仍不重复。
- 提交后模拟外部源修订：恢复返回 `conflict`，不覆盖外部源，保留恢复材料，投影保持为空。
- 显式事务恢复需要 `authorized=true`；未授权返回 `PermissionDenied`；锁定状态返回 `Locked`。
- 显式恢复只使用当前事务恢复副本，恢复基线源；历史副本不变；投影不回放。
- 显式恢复与投影回放分离，不存在自动源回滚。

### 6.7 只读加载与存储探针

- 只读加载前后源和历史副本修订不变。
- 只读变更请求返回 `ReadOnlyRejected`，不写源、不产生投影。
- 锁定后只读加载返回 `Locked`。
- 诱饵标记可被探针检出；虚构标记只出现在测试投影中（以及测试专用的幂等提交登记摘要中），不出现在源、历史、候选、恢复 KDBX 的明文中。

## 7. 设备独立进程验证

### 7.1 测试表面

- provider authority：`takagi.ru.monica.test.kdx03b.credentials`
- 独立进程：`:kdx03b_credentials`
- 仅存在于 androidTest Manifest，不进入生产 Manifest。
- provider 校验同签名调用者和目标包；`exported=true` 仅为测试架构需要，不是生产设计。

### 7.2 设备用例

`Kdx03bCredentialDeviceTest` 共 8 个用例，覆盖：

- 成功凭据变更、源用新凭据重开、历史副本仍用旧凭据打开；
- `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`SOURCE_WRITE/BEFORE` 的真实进程死亡；
- `SOURCE_WRITE/AFTER` 的真实进程死亡与 durable 恢复；
- `REGISTRATION_UPDATE`、`PROJECTION_FINALIZE` 前后边界的真实进程死亡；
- 真实进程死亡后的重试幂等；
- 显式事务恢复的授权、锁定和历史边界；
- 锁定拒绝新变更但保留 durable 修订；
- 只读拒绝与存储探针。

### 7.3 真实进程死亡证据

`adb logcat` 记录 provider 进程连续死亡与重建，例如：

```text
Start proc 51779:...:kdx03b_credentials
Process ...:kdx03b_credentials (pid 51779) has died
Start proc 51793:...:kdx03b_credentials
Process ...:kdx03b_credentials (pid 51793) has died
Start proc 51810:...:kdx03b_credentials
...
Start proc 51964:...:kdx03b_credentials
```

instrumentation 在每次死亡后通过 Binder 重新取得新的 provider PID，证明不是同进程假对象。设备用例全部通过：`OK (8 tests)`。

父任务复核重跑时 PID 再次连续变化（`55828 → 55842 → 55856 → 55878 → 55892 → 55906 → 55921 → 55936 → 55950 → 55964 → 55978 → 55993`），设备结果仍为 `OK (8 tests)`。

## 8. T 编号与验收结果

| 规格 | 本次结果 |
| --- | --- |
| T19 | **限定原型通过**。密码/仅密钥文件/组合凭据变更的准备、源写入、登记更新和投影收尾均验证；提交点前后行为、源可重开、历史凭据边界、重试不重复、恢复分类和真实独立进程死亡通过。未验证正式 `KeePassCredentialTransitionStore`、真实 SAF/云端源、异常断电、Room/WAL/SHM 和正式写入执行器 |
| T17 子集 | **限定原型通过**。只读加载不写源；投影回放只写测试投影；显式事务恢复需授权且锁定拒绝；写失败 durable 收尾不重写源。正式 Room 投影、真实恢复副本和全部写入失败路径未覆盖 |
| T20 子集 | **限定原型通过（仅旧副本/恢复材料边界）**。历史恢复副本不被新凭据覆盖、不自动删除/重新加密；未完成恢复可分类并阻断覆盖。旧 MDK、旧本地投影、设备专属秘密和完整旧状态隔离未覆盖 |
| T09 子集 | **仅记录提交点锁定后迟到收尾子集**。锁定后新变更被拒绝，已提交修订不被删除；未验证 UI/系统入口的迟到结果发布，不能宣称 T09 整体通过 |
| T16 子集 | **仅记录凭据变更提交点相关子集**。提交前/后故障、durable/aborted/conflict 分类和真实进程死亡通过；不重写 KDX-03-A 结论，SAF、异常断电、Room/WAL/SHM 未覆盖 |
| G1 | **不能判定通过**。KDX-03-B 限定原型完成，但 G1 其余条件（正式数据源、正式授权/IPC、全内容保护等）未具备；数据源选型未决定 |

## 9. 验证命令与结果

### 9.1 生产 Kotlin 编译

```bash
./gradlew compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL in 7s`。仅有既有 AGP `compileSdk 36` 提示和 `SettingsScreen` 弃用警告。

### 9.2 目标 JVM 行为测试

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.keepass.kdx03b.Kdx03bCredentialChangePrototypeTest
```

结果：`BUILD SUCCESSFUL in 17s`；12 个测试，`skipped=0`、`failures=0`、`errors=0`。

### 9.3 androidTest 编译与打包

```bash
./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain
./gradlew assembleDebugAndroidTest --console=plain
```

结果：均 `BUILD SUCCESSFUL`。测试 provider 合并在 `takagi.ru.monica.test`，进程 `:kdx03b_credentials`。

### 9.4 设备安装与 instrumentation

```bash
./gradlew assembleDebug --console=plain
adb -s emulator-5554 install -r -t \
  'app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102012-02.APK'
adb -s emulator-5554 install -r -t \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r \
  -e class takagi.ru.monica.keepass.kdx03b.Kdx03bCredentialDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

结果：命令退出状态 0，`OK (8 tests)`、`INSTRUMENTATION_CODE: -1`，父任务复核重跑 `Time: 5.310`。设备为 `emulator-5554`、`PHY110`、Android 15/API 35、ABI `x86_64`；主 APK 与测试 APK 均安装成功，且设备 APK SHA-256 与本地产物一致。日志保存在 `/tmp/kdx03b-instrumentation-final.log`。

## 10. 未覆盖项、失败项与残余风险

- 未验证 SAF/跨 provider 的原子替换、fsync 目录项、异常断电、系统低内存杀进程和文件系统损坏。
- 未验证正式 `KeePassCredentialTransitionStore`、`KdbxWriteTransaction`、`KeePassKdbxService`、Room/WAL/SHM 和真实恢复记录。
- 未验证真实云端/远端来源、附件、Passkey、Steam、Autofill/IME 的凭据变更路径。
- 未验证正式 IPC 的 `exported`、权限、调用者身份和生命周期；测试 provider 的 `exported=true` 不得直接晋升。
- 历史副本仅验证测试目录中的单份副本；未验证用户外部备份、其他 provider 管理副本或物理擦除承诺。
- 未验证 UI 提示文案、用户确认流程、锁定/取消竞态在真实应用生命周期中的表现。
- 未验证 Release/R8、ABI split、真实设备厂商存储行为和长时间压力。
- 本轮没有失败用例；首轮设备调试中的 3 个测试辅助错误已修正，最终结果为 8/8。

## 11. 结论与下一检查点

KDX-03-B 的限定原型达到退出条件：源库可重开、凭据变更中断可分类、恢复不依赖持久化备用密码/内部密钥文件副本、旧材料不被覆盖、重试不重复，并有真实独立进程死亡证据。结合 KDX-03-A，父任务 KDX-03 已按退出条件复核收口为 `已完成`；本次不宣称 G1 通过，也不开始 KDX-04、正式业务实现或正式 UI 接入。

数据源选型仍未决定。下一检查点应由用户另行授权，优先评审正式写入执行器与凭据变更恢复的集成边界，或按 tracker 顺序进入 KDX-04；不得直接晋升本测试 provider 或原型状态机。
