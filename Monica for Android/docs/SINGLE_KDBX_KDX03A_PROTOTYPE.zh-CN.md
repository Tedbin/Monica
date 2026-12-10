# 单 KDBX 项目 KDX-03-A：提交点、故障注入与恢复分类最小原型

日期：2026-10-20

状态：**已完成（JVM 状态机原型与模拟器真实进程死亡验证均通过）**。父任务 KDX-03 已按 A/B 退出条件复核收口为 `已完成`；G1 仍不能判定通过。本文件不表示正式写入实现、数据源选型、正式 IPC、正式业务代码或正式 UI 已完成。

依据：

- [单 KDBX 直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)，T16、T17 与恢复分类
- [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)
- [KDX-01 基线审计](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)，第 8.1 节
- [KDX-02-B 独立进程原型](SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md)
- [实施跟踪表](SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md)
- [技术审计](SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md)，写入会话、恢复副本、投影回放和写失败回滚
- [ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)

## 1. 基线与边界

| 项目 | 结果 |
| --- | --- |
| 分支 | `no-bitwarden` |
| 基线 SHA | `de4c243a8a726a5b4a45edab2458d3e9f52d0259` |
| 开始前工作区 | 干净 |
| 本次改动范围 | `app/src/test/java/takagi/ru/monica/keepass/kdx03a/**`、`app/src/androidTest/java/takagi/ru/monica/keepass/kdx03a/**`、`app/src/androidTest/assets/kdx03a/**`、`app/src/androidTest/AndroidManifest.xml` 的测试专用组件、本文件、tracker 的 KDX-03-A 状态与接力记录 |
| 未改动 | `app/src/main/**`、生产 Manifest、Gradle、Room schema、共享 DAO、现有生产接口、应用数据 |
| 设备验证 | `emulator-5554`（PHY110，Android 15/API 35，ABI `x86_64`）：`OK (11 tests)` |
| 真实进程死亡 | **通过**：测试专用 provider 在 `:kdx03a_commit` 独立进程中使用 `Process.killProcess(Process.myPid())` 自杀，Binder 断开后由系统重建；PID 变化见第 6.8 节 |

新测试位于未被 `app/build.gradle` 排除的包 `takagi.ru.monica.keepass.kdx03a`，未修改测试排除规则。

## 2. 原型说明

### 2.1 可保留为后续设计输入

- 提交点定义：完整写入并 fsync 的候选临时文件，通过原子替换成为源 KDBX 的那一刻。
- 提交前失败与提交后失败的区分：提交前不得留下可被误认为成功的内容；提交后不得回滚已持久化修订。
- 阶段化故障注入：准备、候选创建、候选验证、提交意图、源持久化、投影完成。
- 恢复分类：`aborted`、`durable`、`conflict` 三类可区分结果。
- 投影回放按稳定条目 UUID 幂等，不按调用次数或 UI 状态判断成功。
- 锁定只拒绝新的内容操作；已提交修订、候选和恢复材料不被锁定删除。
- 投影回放、写失败回滚、显式源恢复分别有独立副作用和权限边界。
- 测试 KDBX、虚构标记、诱饵标记和存储探针形态。

### 2.2 仅用于验证，不得直接晋升为生产实现

- `Kdx03aCommitPrototype` 是 JVM 测试包内的文件型状态机，不是生产写入执行器。
- `Kdx03aCommitTestProvider` 是 androidTest APK 内的 Java 文件协议替身，不是生产写入执行器。
- 测试 APK 的独立进程 classpath 不包含目标 APK 的 Kotlin runtime；因此 provider 必须保持 Java/自包含，不能直接引用生产 Kotlin 类。
- `ledger.properties` 和 `projection.properties` 是测试专用协调/投影替身，不是 Room、WAL、SQLCipher 或正式恢复表。
- `Kdx03aSimulatedProcessDeath` 只在同一 JVM 中停止状态机推进；它不能证明 Android 进程死亡、Binder 断开、文件系统断电或系统杀进程行为。
- 设备用例中的 `PROCESS_DEATH` 是真实独立进程死亡，但 provider 只执行文件协议；KDBX 编码/解码仍由 instrumentation 进程完成。
- `simulateExternalSourceRevision` 是测试钩子，不是正式外部修订检测接口。
- 原型使用 `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`；设备用例只覆盖 Android 内部文件系统，未证明 SAF、不同 provider 和异常断电下的等价语义。
- 本原型没有接入 `KdbxWriteTransaction`、`KeePassKdbxService`、Room 或任何正式用户流程。

## 3. 数据源结论

**数据源选型仍未决定。** 本原型只使用测试临时目录中的真实 KDBX 编解码与文件替换，没有比较或批准内存 Room、受保护投影、SQLCipher、代理/内容提供器或其他持久化方案。测试投影只用于观察幂等回放和副作用，不构成正式数据源证据。

## 4. 虚构测试材料与存储布局

复用既有 KDX-02 虚构密码库，不读取真实用户秘密。

| 文件 | SHA-256 | 用途 |
| --- | --- | --- |
| `app/src/test/resources/kdx02/password.kdbx` | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` | 提交原型源库与候选编码 |
| `app/src/test/resources/kdx02/other-registered.kdbx` | `feb1c8ed2554e10bc9984f6c152d5a6d1a47fef9877aee3ed1157497b2e7b386` | 既有对照材料，本轮未读取真实内容 |
| `app/src/androidTest/assets/kdx03a/password.kdbx` | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` | 设备测试使用的同一虚构 KDBX 副本 |

虚构标记包括 `KDX03A_COMMIT_OK`、`KDX03A_PRECOMMIT_*`、`KDX03A_DURABLE_*`、`KDX03A_PROJECTION_*`、`KDX03A_CONFLICT_CANDIDATE`、`KDX03A_EXTERNAL_CONFLICT`、`KDX03A_DECOY_ONLY`，以及设备用例的 `KDX03A_DEVICE_*`。测试代码中的数据库口令与条目密码均为既有虚构夹具材料，不是用户凭据。

每个测试临时目录的布局：

| 路径 | 所有者 | 生命周期与清理边界 |
| --- | --- | --- |
| `source.kdbx` | 源库 | 只在候选完整 fsync 后原子替换；提交前失败保持原修订 |
| `candidates/candidate-<tx>.kdbx` | 当前事务 | 成功投影或提交前中止后删除；提交后中断/冲突时保留供恢复或诊断 |
| `candidates/source-<tx>.tmp` | 源替换 | 成功替换或中止后删除；进程中断遗留由恢复清理；绝不作为成功依据 |
| `recovery/recovery-<tx>-base.kdbx` | 恢复协调 | 源替换前创建并校验；提交后中断/冲突时保留；成功投影且未锁定时删除 |
| `ledger.properties` | 恢复协调 | 原子写入；只保存事务、UUID、修订和状态，不保存条目内容或虚构标记 |
| `projection.properties` | 测试投影替身 | 按条目 UUID 幂等；只用于本原型，不代表正式 Room |

## 5. 故障注入模型

### 5.1 阶段

| 阶段 | 观察点 |
| --- | --- |
| `PREPARE` | 读取源、解码、确认基线修订、检查是否已存在同 UUID/标记 |
| `CANDIDATE_CREATE` | 编码候选、写入候选临时文件、原子提升为候选文件 |
| `CANDIDATE_VERIFY` | 用完整凭据重新解码候选并核对唯一虚构标记 |
| `INTENT` | 持久化提交意图与基线恢复副本 |
| `SOURCE_PERSIST` | 写入并 fsync 源临时文件，原子替换源 KDBX |
| `PROJECTION` | 从已持久化源回放测试投影并标记完成 |

### 5.2 故障模式

| 模式 | 行为 |
| --- | --- |
| `LOCK` | 递增锁世代并拒绝新的内容操作；提交前中止，提交后返回 `DurableNeedsRecovery` 并保留恢复材料 |
| `CANCEL` | 抛出取消信号；提交前源不变，提交后源修订保留，由恢复分类接管 |
| `PROCESS_DEATH` | JVM 中抛出测试专用中断信号；设备测试中由 provider 调度真实 `Process.killProcess(Process.myPid())`，Binder 断开后由系统重建进程 |
| `FAIL` | 注入普通写入失败；提交前回滚临时/候选/恢复材料，提交后进入 durable recovery |

每个阶段都支持 `BEFORE` 与 `AFTER` 边界。主矩阵使用 `AFTER` 观察阶段完成后的提交点；投影写失败使用 `BEFORE` 验证 durable 源不会被回滚。

## 6. 行为证据

JVM 目标测试 `Kdx03aCommitPrototypeTest` 共 10 个用例，设备测试 `Kdx03aCommitDeviceTest` 共 11 个用例，全部通过。

### 6.1 提交前故障矩阵

对 `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`INTENT` 分别注入 `LOCK`、`CANCEL`、`PROCESS_DEATH`：

- 源修订保持不变；
- 源 KDBX 可重新打开且不含虚构标记；
- 测试投影为空；
- 恢复分类为 `aborted`；
- 候选、临时和恢复文件在恢复后清理；
- 没有把候选文件、临时文件或 ledger 当作成功内容。

### 6.2 源持久化故障矩阵

对 `SOURCE_PERSIST` 注入 `LOCK`、`CANCEL`、`PROCESS_DEATH`：

- 源修订已变为候选修订；
- 源 KDBX 可重新打开且恰好包含一个虚构标记；
- 投影尚未完成时保持为空；
- 恢复分类为 `durable`，随后投影回放成功；
- 再次恢复返回 `AlreadyApplied`，投影和源条目均不重复；
- 锁定后新的提交返回 `Locked`，已提交源修订不变；
- 锁定场景保留候选和基线恢复材料，不因锁定删除。

### 6.3 投影完成故障

对 `PROJECTION` 完成后的 `LOCK`、`CANCEL`、`PROCESS_DEATH`：

- 源修订不回滚；
- 投影已完成且只有一个条目；
- 再次恢复返回 `AlreadyApplied`；
- 取消/中断后的恢复不会重新写源。

### 6.4 投影写失败与重试

在 `PROJECTION` 前注入 `FAIL`：

- 返回 `DurableNeedsRecovery`；
- 源修订已持久化，投影为空；
- 恢复只回放投影，不写源；
- 连续恢复两次仍只有一个投影条目；
- 源 KDBX 中仍只有一个虚构标记。

### 6.5 重试与冲突

- 相同事务重试返回 `AlreadyCommitted`，源修订不变；
- 新事务复用相同 UUID/标记也返回 `AlreadyCommitted`，不产生重复条目；
- 在 `INTENT` 后中断并模拟外部源修订，恢复返回 `conflict`；
- 冲突恢复不覆盖外部源，保留候选和基线恢复材料，投影保持为空。

### 6.6 写失败回滚与显式源恢复

- `SOURCE_PERSIST/BEFORE/FAIL` 返回 `aborted`，源修订不变，不留下候选/临时/恢复材料；
- 投影回放只读取源并写测试投影，不替换源文件；
- 显式源恢复需要 `authorized=true`，未授权返回 `PermissionDenied`；
- 锁定状态返回 `Locked`，不执行源恢复；
- 解锁的新原型实例显式恢复基线副本后，源回到基线修订，投影仍为空；
- 显式恢复不会自动发生，也不与投影回放混为同一副作用。

### 6.7 存储探针

- 在测试目录写入 `KDX03A_DECOY_ONLY` 后，探针能检出该诱饵；
- 成功提交后，虚构标记只出现在测试投影文件中；
- 源、候选、恢复和临时 KDBX 文件不出现虚构明文标记；
- 冲突场景中源、候选和恢复材料均不出现虚构明文标记；
- 成功投影后不残留 `.tmp`、候选或恢复文件；锁定场景按设计保留恢复材料。

### 6.8 模拟器真实进程死亡

设备用例在测试 APK 的独立进程 `:kdx03a_commit` 中执行文件协议，并在故障点调度真实 `Process.killProcess(Process.myPid())`：

- `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`INTENT` 完成后死亡：源修订不变，恢复为 `aborted`，无候选/临时/恢复残留。
- `SOURCE_PERSIST` 前死亡：源修订不变，恢复为 `aborted`。
- `SOURCE_PERSIST` 后死亡：源 KDBX 已含一个虚构条目并可重新解码；恢复为 `durable`，投影幂等回放，源不重复写入。
- `PROJECTION` 前死亡：源已持久化，恢复只回放投影，不重写源。
- `PROJECTION` 后死亡：恢复为 `already_applied`，源与投影均只有一个条目。
- 重试、外部修订冲突、锁定拒绝新提交、显式源恢复权限与副作用均通过设备用例。
- 日志显示 provider PID 连续变化（`39703 → 39725 → 39741 → 39763 → 39778 → 39792 → 39807 → 39821 → 39838 → 39856`），证明不是同进程假对象。
- 父任务复核重跑时 PID 再次连续变化（`55605 → 55620 → 55634 → 55657 → 55671 → 55685 → 55700 → 55714 → 55729 → 55744 → 55758 → 55772`），设备结果仍为 `OK (11 tests)`。

## 7. T 编号与验收结果

| 规格 | 本次结果 |
| --- | --- |
| T16 | **限定原型通过**。提交点、提交前/后故障、源可重开、durable/aborted/conflict 分类、重试不重复及真实独立进程死亡已验证；SAF、异常断电、Room/WAL/SHM 和正式写入执行器未验证 |
| T17 | **限定原型通过**。投影回放不写源、写失败回滚、显式源恢复权限与副作用已区分；正式 Room 投影、真实恢复副本、只读加载和凭据变更未覆盖 |
| T09 | **未覆盖**。本轮没有验证锁定后迟到结果发布；仅 KDX-02-B 有独立进程迟到发布子集，不能合并为本检查点证据 |
| T19 | **本检查点未覆盖**；后续 KDX-03-B 已完成限定原型通过，正式凭据变更链路仍未验证 |
| G1 | **不能判定通过**。KDX-03-B 已完成限定原型，但数据源选型、正式授权/IPC 和全内容保护等条件仍未具备 |

## 8. 验证命令与结果

### 8.1 目标 JVM 行为测试

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.keepass.kdx03a.Kdx03aCommitPrototypeTest
```

结果：`BUILD SUCCESSFUL in 12s`；10 个测试，`skipped=0`、`failures=0`、`errors=0`。

### 8.2 生产 Kotlin 编译

```bash
./gradlew compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL in 6s`。仅有既有 AGP `compileSdk 36` 提示与 `SettingsScreen` 弃用警告。

### 8.3 设备构建与安装

```bash
./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain
./gradlew assembleDebugAndroidTest --console=plain
adb -s emulator-5554 install -r -t \
  'app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102012-01.APK'
adb -s emulator-5554 install -r -t \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

结果：编译与打包成功；两个 APK 安装成功。测试专用 provider 的 authority 为 `takagi.ru.monica.test.kdx03a.commit`，进程为 `:kdx03a_commit`，仅存在于 androidTest Manifest。

### 8.4 模拟器独立进程仪器测试

```bash
adb -s emulator-5554 shell am instrument -w -r \
  -e class takagi.ru.monica.keepass.kdx03a.Kdx03aCommitDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

结果：命令退出状态 0，`OK (11 tests)`、`INSTRUMENTATION_CODE: -1`，父任务复核重跑 `Time: 5.046`。设备为 `emulator-5554`、`PHY110`、Android 15/API 35、ABI `x86_64`。日志保存在 `/tmp/kdx03a-instrumentation-final.log`。

执行中曾发现测试 APK 独立进程无法加载 Kotlin runtime（`NoClassDefFoundError: kotlin/jvm/internal/Intrinsics`），因此 provider 改为自包含 Java 实现；该环境限制已记录，不构成产品代码问题。

### 8.5 未执行

- 未执行 `connectedDebugAndroidTest`；
- 未验证 SAF、不同 ContentProvider、异常断电、系统低内存杀进程、锁屏、Release/R8；
- 未验证 Room/WAL/SHM 与正式恢复表；
- 本检查点当时未执行 KDX-03-B；后续 KDX-03-B 已完成限定原型，见 [KDX-03-B 原型记录](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md)。

## 9. 保留/淘汰方案

**建议保留为后续设计输入：**

- 提交点与 durable 修订定义；
- 阶段化故障注入矩阵与恢复分类；
- UUID 幂等投影回放；
- 锁定不删除已提交修订/恢复材料的边界；
- 写失败回滚、投影回放、显式源恢复的权限分离；
- 虚构 KDBX、诱饵标记和存储探针方法。

**建议淘汰或不得直接晋升：**

- `ledger.properties` / `projection.properties` 测试替身；
- `Kdx03aCommitTestProvider` 的文件协议与授权模型作为正式 IPC 或正式写入执行器；
- `ATOMIC_MOVE` 作为 SAF 或所有 provider 的通用保证；
- `Kdx03aSimulatedProcessDeath` 作为真实进程死亡证据；
- `simulateExternalSourceRevision` 测试钩子；
- 任何把测试原型直接接入 Repository、Room、UI 或正式恢复流程的做法。

## 10. 残余风险

1. 已验证模拟器中的真实独立进程死亡与 Binder 断开；系统低内存杀进程、异常断电和真机行为仍未验证。
2. 已验证 Android 内部文件系统上的原子替换；SAF provider、rename/fsync 失败和跨 provider 文件可见性未验证。
3. 测试投影不是 Room；未验证 Room 登记、WAL/SHM、事务回滚和投影并发。
4. 原型没有接入生产 `KdbxWriteTransaction`，不能替代生产写入执行器验证。
5. 恢复副本保留/清理策略只是测试边界；正式策略仍需 KDX-16 评审。
6. 凭据变更、旧历史副本、只读加载和显式恢复已由 KDX-03-B 限定原型覆盖；正式权限和正式恢复链路仍属于 KDX-16 及后续正式实现。
7. 数据源选型仍未决定，不能以本原型的文件布局作为正式方案。

## 11. 下一检查点建议

1. KDX-03-B 的凭据变更中断与恢复已另行授权并完成限定原型，详见 [KDX-03-B 原型记录](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md)。
2. 父任务 KDX-03 已复核收口为 `已完成`；G1 仍不能判定通过。
3. 不自动开始 KDX-04、正式业务实现或正式 UI 接入。
