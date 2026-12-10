# 单 KDBX：KDX-16-B 凭据变更、外部修订冲突与阶段化故障注入实现记录

- **任务 ID**：`KDX-16-B`（活动库凭据变更、外部修订冲突与阶段化故障注入）
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`b76ebe48`（KDX-16-A 收口提交）
- **状态**：实现完成；JVM 专属/回归与 `emulator-5554` 设备用例通过；父任务 `KDX-16` 仍为 `进行中`，**风险关卡 G1 仍不可判定通过**。
- **授权范围**：`app/src/main/java/takagi/ru/monica/keepass/`、`KeePassKdbxService.kt` 的凭据变更执行/错误分类/故障注入钩子、`app/src/test/java/takagi/ru/monica/keepass/kdx16/`、`app/src/androidTest/java/takagi/ru/monica/keepass/kdx16/`、本文件与 tracker 的 KDX-16 进度记录。
- **未修改**：Room schema/数据库版本/共享 DAO、FeatureFlags、Bitwarden/MDBX/附近设备同步、网络同步入口、Gradle/Manifest。

---

## 1. 目标与硬性边界

本次检查点将活动库主密码、密钥文件及复合凭据变更接入 KDX-16-A 已验证的写入与恢复协议，满足：

1. 复用 `KdbxWriteTransaction`、`KdbxContentCommitProtocol` 与 `KdbxWriteRecoveryExecutor`，不另建写入器。
2. 凭据变更固定走：**候选编码 → 新凭据完整重开验证 → 旧凭据拒绝 → 耐久 intent → 原子替换 → 提交后复核 → 登记收尾**。
3. 提交点前失败保持原库与旧凭据；提交点后中断进入 `DurableNeedsRecovery`；已提交修订绝不回滚。
4. 外部源修订不匹配时中止提交并保留外部更新，绝不覆盖未知修订。
5. 不新增持久备用密码、内部密钥文件副本或设备兼容加密回退；不自动删除历史恢复副本、旧备份或用户密钥文件。
6. 故障注入按 `PREPARE / CANDIDATE_CREATE / CANDIDATE_VERIFY / INTENT / REPLACE / PROJECTION` 阶段化，覆盖 `LOCK / CANCEL / PROCESS_DEATH / FAIL`。
7. 没有可用写入目标、只读、锁定、冲突或收尾失败时，不产生 Room-only 成功。

---

## 2. 核心设计

### 2.1 正式凭据变更协议（`KdbxCredentialChangeProtocol.kt`）

新增模块内部类型：

| 类型 | 作用 |
| --- | --- |
| `KdbxCredentialMaterial` | 仅内存持有的复合凭据（密码 + 密钥文件字节）；构造要求至少一项；`wipe()` 清零密钥字节；`toString` 不输出秘密 |
| `KdbxCredentialChangeRequest` | 库 ID、期望基线修订、新凭据、密钥文件登记模式与事务 ID；不包含持久化路径 |
| `KdbxCredentialStage` | `PREPARE`、`CANDIDATE_CREATE`、`CANDIDATE_VERIFY`、`INTENT`、`REPLACE`、`PROJECTION` |
| `KdbxCredentialFaultMode` | `LOCK`、`CANCEL`、`PROCESS_DEATH`、`FAIL` |
| `KdbxCredentialFaultPlan` | 测试专用阶段故障注入器；生产默认 `None` |
| `KdbxCredentialChangeGateway` | 协议与生产服务之间的窄接口：prepare / commit / verifyDurable / finalize / currentRevision |
| `KdbxCredentialChangeResult` | `Success`、`PreCommitAborted`、`PostCommitDurableRecoveryNeeded`、`ConcurrentConflict`、`ReadOnlyRejected`、`Locked`、`Canceled`、`ProcessTerminated` |
| `KdbxCredentialBoundaryNotice` | 非秘密历史边界提示：历史副本仍由旧凭据打开、用户密钥文件保留、未创建内部副本、未持久化备用开库材料 |

协议编排：

1. `readOnly` 直接返回 `ReadOnlyRejected`。
2. `PREPARE` 校验基线修订并用当前凭据重新解码源文件；失败分类为冲突或拒绝。
3. `CANDIDATE_CREATE/VERIFY/INTENT/REPLACE/PROJECTION` 由共享写事务执行；阶段钩子只观察与注入故障，不改变正常写入路径。
4. 提交成功后重新从磁盘解码源库：必须能由新凭据打开、旧凭据被拒绝且条目数一致。
5. 重新验证通过后才更新登记；任一步失败返回 `PostCommitDurableRecoveryNeeded`，绝不返回 `Success`。
6. `finally` 清零密钥文件副本。

### 2.2 写事务阶段钩子

`KdbxWriteRequest` 新增：

- `boundaryHook: KdbxWriteBoundaryHook?`：在 `PREPARE / CANDIDATE_CREATE / CANDIDATE_VERIFY / INTENT / REPLACE / PROJECTION` 的 `BEFORE/AFTER` 边界回调；
- `artifactNamePrefix: String?`：候选文件命名前缀，凭据变更使用 `keepass-credential-<databaseId>-<compactTx>-`，便于崩溃后只清理本事务候选。

新增 `KdbxProcessTerminationSignal`（`Error` 子类）。事务在 `PROCESS_DEATH` 注入时必须跳过恢复与候选清理，保留磁盘状态供下一次恢复分类；正常 LOCK/CANCEL/FAIL 仍走既有恢复路径。

### 2.3 耐久恢复描述符

`WriteRecoveryDescriptor.CredentialChange` 仅保存非秘密标记：

- `databaseId`、`keyFileMode`、`passwordPresent`、`keyFilePresent`；
- `historicalCopiesRetained = true`、`newCredentialReentryRequired = true`。

不保存密码、密钥文件字节、URI、指纹或任何可独立开库的材料。`KdbxRecoveryRecord.descriptor` 保留完整描述符，便于恢复分类。

恢复分类严格复用 `KdbxWriteRecoveryExecutor`：

| 当前源修订 | 分类 | 副作用 |
| --- | --- | --- |
| `base` | `ABORTED` | 标记 aborted；清理本事务候选；不投影、不写源 |
| `candidate` | `DURABLE` / `PROJECTION_REPLAYED` / `ALREADY_APPLIED` | 只回放投影；不写源；提示重新输入新凭据 |
| 其他 | `CONFLICT` | 不写源、不投影；保留候选供排查 |

`KdbxCredentialChangeRecovery` 只处理 `CredentialChange` 描述符的 intent；`conflict` 不触发候选清理。

### 2.4 生产接线（`KeePassKdbxService`）

`changeMasterCredentials` 保留原签名（`keepInternalKeyFileCopy` 仅为源兼容参数，**不再创建内部副本**），改为：

1. 调用 `changeActiveVaultCredentials` 获取类型化结果；
2. 只读/锁定/冲突/提交前中止映射为失败，不冒充成功；
3. 提交后失败抛出 `KeePassCredentialChangeDurableException`，消息明确“源已用新凭据落盘、历史副本仍需旧凭据”。

`changeActiveVaultCredentials` 与 `CredentialChangeGateway`：

- `PREPARE`：重读磁盘修订并用当前凭据重新解码；
- `commit`：`KeePassDatabaseCredentialEditor.replace` + `FULL_CREDENTIAL_REOPEN` + 候选旧凭据拒绝校验 + `DATABASE_METADATA` 投影；
- `verifyDurable`：提交后重新解码源库，校验新凭据可开、旧凭据拒绝、条目数一致；
- `finalize`：更新登记（新密码仅在主登记字段加密保存）、密钥文件 URI/名称/指纹与 KDBX 元数据；
- 不调用 `credentialTransitionStore.prepare`、`keyFileStore.copyBytes`、`cleanupUnreferencedInternalKeyFile`；
- 成功清理旧版遗留 transition fallback（不触碰历史恢复副本或用户密钥文件）。

### 2.5 孤儿候选清理

- 候选文件命名绑定库与事务（事务 ID 去掉连字符）。
- 开库恢复循环对 aborted 的凭据 intent 只清理本事务候选。
- 启动清扫仅删除无 intent、aborted 或 durable+projection applied 的候选；`INTENT/PENDING` 与 `CONFLICT` 候选保留。
- 清扫范围严格限定 `cacheDir` 的 `keepass-credential-<databaseId>-` 前缀，不匹配 `keepass_recovery` 历史副本或用户密钥文件。

---

## 3. 修改文件

| 文件 | 变更 |
| --- | --- |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxCredentialChangeProtocol.kt` | 新增：复合凭据、阶段故障注入、正式协议、结果分类、恢复提示与清理端口 |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt` | 阶段边界钩子、候选命名前缀、突然终止信号透传 |
| `app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt` | `WriteRecoveryDescriptor.CredentialChange`、按库查询 intent |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxWriteRecoveryExecutor.kt` | `KdbxRecoveryRecord.descriptor` |
| `app/src/main/java/takagi/ru/monica/keepass/KdbxContentCommitProtocol.kt` | 识别并忽略凭据变更描述符 |
| `app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt` | 正式凭据变更执行、错误分类、故障钩子、候选清扫 |
| `app/src/test/java/takagi/ru/monica/keepass/kdx16/Kdx16CredentialChangeProtocolTest.kt` | 新增 13 个用例（含 24 个阶段故障组合） |
| `app/src/test/java/takagi/ru/monica/keepass/kdx16/Kdx16CredentialHarness.kt` | 新增真实 KDBX 文件 harness |
| `app/src/androidTest/java/takagi/ru/monica/keepass/kdx16/Kdx16bCredentialDeviceTest.kt` | 新增 3 个设备用例 |
| `app/src/test/java/takagi/ru/monica/keepass/KeePassDatabaseCredentialsTest.kt` | 更新旧源码守卫为正式协议断言 |
| `app/src/test/java/takagi/ru/monica/keepass/KeePassWriteCachePerformanceGuardTest.kt` | 更新凭据变更单次编码守卫 |
| `docs/SINGLE_KDBX_KDX16B_IMPLEMENTATION.zh-CN.md` | 本文件 |
| `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md` | KDX-16 进度与本次记录 |

---

## 4. 故障注入矩阵

矩阵对每个阶段使用有意义的边界（`PREPARE/CANDIDATE_CREATE/CANDIDATE_VERIFY` 为 `BEFORE`，`INTENT/REPLACE` 为 `AFTER`，`PROJECTION` 为 `BEFORE`），每种故障模式单独运行真实 KDBX 编码/替换/恢复：

| 阶段 | LOCK | CANCEL | PROCESS_DEATH | FAIL |
| --- | --- | --- | --- | --- |
| `PREPARE` | `Locked(PREPARE)`，源不变 | 取消，源不变 | 终止信号，源不变 | `PreCommitAborted`，源不变 |
| `CANDIDATE_CREATE` | `Locked` / 中止，源不变 | 取消，源不变 | 终止信号，源不变 | `PreCommitAborted`，源不变 |
| `CANDIDATE_VERIFY` | `Locked` / 中止，源不变 | 取消，源不变 | 终止信号，源不变 | `PreCommitAborted`，源不变 |
| `INTENT` | 中止；intent 标记 aborted | 取消并用旧凭据重开 | 终止；恢复为 `ABORTED` | 中止；intent 标记 aborted |
| `REPLACE` | `PostCommitDurableRecoveryNeeded` | 提交后取消仍 durable | 终止；恢复为 `DURABLE` | `PostCommitDurableRecoveryNeeded` |
| `PROJECTION` | durable；投影回放 | 提交后取消仍 durable | 终止；恢复为 `DURABLE` | durable；投影回放 |

每个组合均验证：

- 提交前：源修订不变、旧凭据可开、新凭据被拒绝、替换次数为 0；
- 提交后：源修订为新修订、新凭据可开、旧凭据被拒绝、替换次数保持 1、条目数与标题集合不重复；
- 恢复分类与副作用分离：`ABORTED` 不投影，`DURABLE` 只回放投影且不重写源，`CONFLICT` 不覆盖外部修订；
- 历史恢复副本 SHA-256 不变，仍只由旧凭据打开，新凭据不能打开；
- 无遗留 `keepass-credential-*` 候选（冲突场景按设计保留供排查）；
- 无 transition fallback 或内部密钥副本落盘。

---

## 5. 验证结果

### 5.1 编译与打包

```bash
./gradlew :app:compileDebugKotlin --console=plain
./gradlew :app:assembleDebug --console=plain
./gradlew :app:assembleDebugAndroidTest --console=plain
```

结果：均 `BUILD SUCCESSFUL`；仅有既有 `SettingsScreen` 弃用警告与 AGP `compileSdk 36` 提示。

### 5.2 KDX-16 专属 JVM 测试

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx16.*' --console=plain
```

结果：**4 个套件、38 个用例、0 失败、0 错误、0 跳过**。新增 `Kdx16CredentialChangeProtocolTest` 13 个用例，其中故障矩阵用例内部覆盖 6 阶段 × 4 模式共 24 个组合。

### 5.3 KeePass 全量回归

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' --console=plain
```

结果：**120 个套件、764 个用例、0 失败、0 错误、0 跳过**。

### 5.4 设备验证

- 设备：`emulator-5554`（`sdk_gphone16k_x86_64`，Android 模拟器，ABI 列表含 `x86_64,arm64-v8a`）。
- 安装主 APK 与 androidTest APK 成功。
- 执行：

```bash
adb -s emulator-5554 shell am instrument -w -r \
  -e class takagi.ru.monica.keepass.kdx16.Kdx16bCredentialDeviceTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
```

结果：`OK (3 tests)`、`INSTRUMENTATION_CODE: -1`。覆盖：

1. 真实 Android 文件系统上的凭据变更：新凭据重开、旧凭据拒绝、历史副本保持不变且只由旧凭据打开、无候选残留；
2. 外部修订冲突：外部源字节与修订保持不变、替换次数为 0；
3. 提交后失败：durable 分类、恢复只回放投影不重写源、条目不重复、无候选残留。

- 主应用冷启动：`am force-stop` 后 `monkey -p takagi.ru.monica 1`，`AndroidRuntime` 无 FATAL，`topResumedActivity=takagi.ru.monica/.ModernVisibleLauncherAlias`。

---

## 6. 规格映射与结论

| 规格 | 本次结果 |
| --- | --- |
| T16 | **限定通过（凭据变更子集）**：六阶段 LOCK/CANCEL/PROCESS_DEATH/FAIL 注入；提交前源不变，提交后源可重开、不重复、不悬挂候选；恢复可区分 aborted/durable/conflict；已提交修订不回滚 |
| T17 | **限定通过（凭据变更子集）**：投影回放不写源；提交前失败只清理本事务候选；恢复不删除历史副本/用户密钥；只读在协议入口拒绝 |
| T18 | **限定通过（凭据变更子集）**：prepare 与替换前后均检测源修订；外部更新保留；未知修订恢复为 conflict 且不覆盖 |
| T19 | **限定通过**：密码、仅密钥文件、复合凭据变更均验证；不持久化备用开库材料、不创建内部密钥副本；提交后中断提示重新输入新凭据；历史副本边界由结果显式携带 |
| T20 | **未改变旧状态**：未修改 Room schema/DAO/FeatureFlags；历史恢复副本、旧备份与用户密钥文件不自动删除；未迁移旧业务内容 |
| G1 | **仍不可判定通过**：未覆盖 SAF/远端提供方、真实异常断电、全系统落盘/日志审计、Release/R8 与真机 |

---

## 7. 残余风险

1. **旧 Result API 的 durable 表达**：`changeMasterCredentials` 返回 `Result`，提交后中断只能作为失败异常返回；类型化结果已由 `changeActiveVaultCredentials` 提供，正式 UI 接线需改用后者才能区分 durable 引导。
2. **旧 UI 的 `keepInternalKeyFileCopy`**：参数保留但被忽略；既有数据库设置页仍可能展示旧选项，需在 UI 接线或收口切片移除。
3. **真实进程死亡的候选清理**：设备/JVM 用例通过终止信号验证状态分类；Android 真实 kill 由开库清扫兜底，但未做真实 `kill -9`/断电矩阵；清扫只处理已知前缀。
4. **SAF/远端来源**：设备用例使用内部文件；SAF 提供方的原子替换、持久授权与跨 provider 语义未验证。KeePass 远端同步在本分支保持禁用。
5. **提交后 durable 的登记恢复**：进程在替换后、登记更新前死亡时，登记行仍可能保留旧凭据；用户必须用新凭据重新解锁。协议不持久化新凭据或备用材料，因此不提供自动登记恢复。
6. **历史副本清点**：仅验证本测试/设备夹具中的历史副本；未枚举用户外部备份、其他 provider 管理副本或旧版内部密钥副本。
7. **Release/R8/真机**：未执行干净 Release 构建、mapping 核对、冷启动真机矩阵。
8. **G1**：维持不可判定通过。

---

## 8. 下一检查点

1. 将 KDX-16-UI 的凭据变更页面接入 `changeActiveVaultCredentials` 的类型化结果，完成 durable/conflict/read-only 的正式表现层闭环。
2. 由用户另行授权 KDX-16 收口评审，复核 T16–T20 覆盖表与生产恢复循环接线。
3. KDX-17 全量落盘/日志审计与 KDX-18 Release/设备验收完成前，G1 不得判定通过。
