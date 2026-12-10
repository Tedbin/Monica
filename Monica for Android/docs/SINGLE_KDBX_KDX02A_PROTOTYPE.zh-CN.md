# 单 KDBX 项目 KDX-02-A：显式复合凭据开库、解锁期查询与锁定最小原型

日期：2026-10-20

状态：**已完成（限定原型）**。本文件只记录 KDX-02-A 的测试专用原型与行为证据，不代表正式业务实现、正式 UI 接入、数据源选型或 KDX-02 父任务完成。

依据：

- [直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)
- [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)
- [KDX-01 基线审计](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)
- [实施跟踪表](SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md)
- [ADR 0004](adr/0004-keepass-only-business-storage.md)
- [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)

## 1. 基线与边界

| 项目 | 结果 |
| --- | --- |
| 分支 | `no-bitwarden` |
| 基线 SHA | `1f85097e159ef60f3f70ce72451facfb4746807a` |
| 工作区既有修改 | `CONTEXT.md` 与既有未跟踪 KDX 文档；本轮未回滚、未覆盖 |
| 本次改动范围 | 仅 `app/src/test/java/takagi/ru/monica/keepass/kdx02/**`、`app/src/test/resources/kdx02/**`、本文件、tracker 状态与接力记录 |
| 未改动 | 正式业务代码、Gradle、Room schema、共享 DAO、生产接口、应用数据 |
| 未执行 | 设备/模拟器、ADB、Autofill、IME、Credential Provider、FileProvider、Release/R8 验证 |

本原型位于未被 `app/build.gradle` 排除的包 `takagi.ru.monica.keepass.kdx02`，目标测试通过 `--tests takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototypeTest` 显式执行。

## 2. 原型说明

### 2.1 可保留部分

- 统一 seam 的外部行为：显式复合凭据开库、会话句柄、请求租约、库 ID/源修订/锁世代/用途/调用者绑定、统一失败分类。
- 读取前和发布前双重租约校验；锁定/换库/超时/进程重启/主任务移除会递增锁世代并使旧租约失效。
- 只读源允许列表、搜索和详情读取，拒绝新增、修改、删除、导入和自动保存；不生成可写副本。
- 测试夹具结构：密码库、仅密钥文件库、密码+密钥文件库、其他登记库、损坏文件、正确/错误密钥文件。
- 失败分类与行为测试形态，可作为 KDX-04/05 正式契约的输入。

### 2.2 仅用于验证、不得直接晋升为生产实现

- `Kdx02VaultAccessPrototype` 是测试包内的最小实现，数据只在单进程内存中持有，未处理 Android 生命周期、SAF URI、进程死亡、真实锁屏、IPC 或 Room。
- 租约、锁世代、超时和源修订检查采用最小内存模型；没有持久化协调、跨进程撤销、恢复协议或提交收尾。
- 写入路径故意只返回 `WriteUnavailable`，不实现 KDX-03 的提交、回滚和恢复；原型不宣称可写业务已可用。
- 存储探针只检查测试临时目录，不代表设备 `cacheDir`、`filesDir`、Room/WAL/SHM、preferences、日志或恢复副本的完整取证。

## 3. 数据源选型结论

**数据源选型仍未决定。** 本轮没有比较或批准内存 Room、受保护投影、SQLCipher、代理/内容提供器或其他方案；原型使用最小内存视图仅用于验证 seam 行为，不构成选型证据。KDX-02-B、KDX-03 及正式数据层实现不得以本原型为由直接定案。

## 4. 虚构测试材料与夹具

所有材料均为虚构测试数据，不对应真实用户秘密。

| 文件 | 用途 | SHA-256 |
| --- | --- | --- |
| `password.kdbx` | 密码库，含两个活动条目 | `e768cf62073af3616e97f641b0dfc0cee1e40e5d2f346a4df665e964f5c080a7` |
| `keyfile-only.kdbx` | 仅密钥文件库 | `85a9efd28a628c2c6d47a2f5cb0628d681e6fa66cbe50f05c803c8bbcf00848e` |
| `combined.kdbx` | 密码+密钥文件库 | `cf8f4010fb6bd3689941527ce9f234786ba669fd02c46600093617de61053f78` |
| `other-registered.kdbx` | 其他登记库隔离对照 | `feb1c8ed2554e10bc9984f6c152d5a6d1a47fef9877aee3ed1157497b2e7b386` |
| `corrupted.kdbx` | 损坏文件 | `3cde5882939458437bd28fe877f98cb4bdea0880f6b04dff18df29c2ebe6eeb7` |
| `kdx02-keyfile.xml` | 正确密钥文件 | `c94accb2c20365e97d0277b4623833ff0bf98cf38901733de80cd27c5a6cd8b3` |
| `kdx02-wrong-keyfile.xml` | 错误密钥文件 | `2510efcd79cbdca757b9252206d4bfeba0dc25dac8a01f955d489cf13fcb6b1a` |

虚构标记包括 `KDX02_ACTIVE_ALPHA`、`KDX02_ACTIVE_BETA`、`KDX02_KEYONLY_ENTRY`、`KDX02_COMBINED_ENTRY`、`KDX02_OTHER_DB_ENTRY` 及 `KDX02_DECOY_ONLY`。夹具由 `Kdx02FixtureGeneratorTest` 使用固定时间、固定 UUID 和测试专用确定性随机源生成；连续两次生成的 SHA-256 一致。

## 5. 行为证据

### 5.1 显式复合凭据开库

已验证：

- 密码库用本次提供的密码成功解码。
- 仅密钥文件库用本次提供的原密钥文件成功解码。
- 密码+密钥文件库用两者组合成功解码。
- 不要求设置应用主密码；原型没有任何应用主密码输入或检查。
- 错误密码、错误密钥文件、仅密码/仅密钥文件的不完整组合返回 `InvalidCredential`。
- 取消返回 `Cancelled`；缺失源文件返回 `SourceUnavailable`；缺失密钥文件返回 `CredentialSourceUnavailable`；损坏文件返回 `CorruptedSource`。
- 失败后旧会话与旧租约被撤销，列表、搜索、详情均返回 `Locked`。

### 5.2 无备用凭据与无默认放行

测试通过测试专用 `Kdx02LegacyFallbackProbe` 注入可识别的 `encryptedPassword`、内部密钥文件路径、pending transition、设备兼容加密材料和 developer bypass 诱饵；原型只保存该测试依赖，从未读取其字段或调用其默认放行方法。结果：

- 诱饵读取计数为 0；诱饵字段保持原值，未被原型读取或改写。
- 即使诱饵允许默认放行，错误显式凭据仍返回 `InvalidCredential`。
- 原型没有调用 `SecurityManager.unlockVaultWithPassword()` / `unlockVaultWithBiometric()`；诱饵探针的默认放行调用计数为 0。
- 该证据只证明本测试原型不读取旧凭据链，**不证明**正式应用中所有旁路已被封住；正式封堵仍属 KDX-04。

### 5.3 解锁期查询

已验证：

- 列表、搜索、详情均通过同一 `Kdx02Lease` 访问。
- 密码夹具只返回两个活动条目，其他登记库标记不出现。
- 切换到其他登记库后，旧租约读取返回 `Locked`，不会按碰巧相同的 ID 跨库读取。
- 伪造 `databaseId` 的租约返回 `CrossVaultRejected`。
- 测试不依赖 UI `if` 判断；授权在 seam 内校验。

### 5.4 锁定与迟到结果

已验证：

- 主动锁定、主任务移除、进程重启后列表、搜索、详情和新租约全部拒绝。
- 锁世代递增，旧会话句柄不能在新世代申请租约。
- 解码完成后、会话发布前锁定：开库结果不发布，返回 `Locked`。
- 列表/搜索/详情构建后、发布前锁定：迟到结果不发布，返回 `Locked`。
- 租约超时返回 `Expired`，与 `Locked` 可区分。
- 源修订变化返回 `SourceChanged`，与 `Locked`、`Expired` 可区分。

### 5.5 只读边界

已验证：

- 只读源允许列表、搜索和详情读取。
- 新增、修改、删除、导入、自动保存均返回 `ReadOnly`。
- 只读读取前后源文件 SHA-256 不变；未复制成可写库。
- 未覆盖全部只读入口：本检查点不覆盖附件写入、Passkey 统计/私钥迁移、Steam 缓存、自动填充保存、备份恢复、导入执行器及设备 SAF 写入边界。因此 **T05 不能宣称全部通过**。

### 5.6 存储探针

在 JUnit `TemporaryFolder` 内执行：

- 开库、列表、搜索、详情、切换另一登记库前后，临时目录文件集合不新增。
- 活动库与对照库的虚构明文标记未出现在任何测试临时文件中。
- 单独写入的 `KDX02_DECOY_ONLY` 文件仍可检出，证明扫描本身有效。
- 未发现新生成的可恢复凭据材料或可写副本。

该探针不是设备存储取证；不覆盖真实 Room/WAL/SHM、cacheDir、filesDir、preferences、日志、附件预览和恢复副本。

## 6. 验收结果

| 规格 | 本原型相关行为 | 结果 |
| --- | --- | --- |
| T01 | 密码、仅密钥文件、密码+密钥文件显式开库；不要求应用主密码 | 通过（JVM 原型） |
| T02 | 错误密码/密钥文件、取消、缺失、损坏可区分；失败不显示旧内容 | 通过（JVM 原型） |
| T03 | 列表、搜索、详情仅返回当前活动库 | 通过（JVM 原型） |
| T05 | 只读浏览/搜索/读取可用，业务变更拒绝，不复制可写库 | 部分通过；全部入口未覆盖 |
| T07 | 主动锁定、超时、进程重启、主任务移除后拒绝访问 | 通过（JVM 原型） |
| T09 | 解码完成后发布前、列表/搜索/详情构建后发布前锁定，迟到结果不发布 | 通过（JVM 原型） |

未覆盖或待后续验证：

- T04 换库完整流程与在途提交处理；
- T05 全部只读入口（附件、Passkey、Steam、Autofill 保存、导入、恢复、SAF）；
- T06 只读 Passkey 无副作用签名；
- T08 锁屏与设备解锁；
- T10–T12 请求复用、独立 IME 进程与 IPC 身份；
- T13–T14 设备落盘/设备密钥恢复探针；
- T15–T19 写入提交、恢复与凭据变更；
- 真实 Android 生命周期、SAF URI、进程死亡、Release/R8 与设备验收。

## 7. 验证命令与结果

### 7.1 生成测试夹具

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.keepass.kdx02.Kdx02FixtureGeneratorTest
```

结果：`BUILD SUCCESSFUL`（14s）；再次执行成功（10s），生成文件 SHA-256 保持不变。

### 7.2 目标行为测试

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototypeTest
```

结果：`BUILD SUCCESSFUL`（14s）；17 个测试，`skipped=0`、`failures=0`、`errors=0`。

测试套件：`takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototypeTest`

合并执行整个 KDX-02 测试包：

```bash
./gradlew testDebugUnitTest --console=plain \
  --tests 'takagi.ru.monica.keepass.kdx02.*'
```

结果：`BUILD SUCCESSFUL`（10–14s）；18 个测试（1 个夹具生成器 + 17 个行为测试），`skipped=0`、`failures=0`、`errors=0`。

### 7.3 生产 Kotlin 编译

```bash
./gradlew compileDebugKotlin --console=plain
```

结果：`BUILD SUCCESSFUL`（6s）。仅有既有 AGP `compileSdk 36` 提示与 `SettingsScreen` 弃用警告。

编译成功不作为安全验收证据；安全结论来自第 5 节行为测试。

## 8. 保留/淘汰方案与理由

**建议保留为后续设计输入：**

- 显式复合凭据输入模型与失败分类；
- 库/请求/锁世代/源修订绑定的租约形态；
- 读取前与发布前双重校验；
- 只读拒绝与迟到结果拒绝的测试模式；
- 虚构夹具与存储探针方法。

**建议淘汰或不直接复用：**

- 内存条目列表作为正式数据源；
- 单进程内存锁世代作为正式跨进程授权；
- 原型中的 `simulateExternalSourceRevisionChange`（仅测试钩子）；
- 任何将测试包代码直接接入 UI 或业务 Repository 的做法。

## 9. 残余风险

1. 数据源选型仍未决定，KDX-02-B/KDX-03 不得假定本原型已证明可用的持久化方案。
2. 未验证独立进程、IPC 身份、真实 Android 生命周期与锁屏。
3. 未做设备落盘、设备密钥恢复、Room/WAL/SHM、附件预览和日志取证。
4. 未验证写入提交、锁定收尾、进程死亡恢复和凭据变更恢复。
5. 只读边界仅覆盖最小读取/变更模型，T05 不能整体宣称通过。
6. 正式应用中旧 `SecurityManager`、`SessionManager`、`SecondarySessionManager`、grant 与缓存旁路仍需 KDX-04/05 封堵。

## 10. 下一检查点建议

- 若继续 KDX-02：另授权 KDX-02-B，验证独立进程受限读取、调用者身份、请求范围与锁定后撤销；不得顺带开始 KDX-03。
- 若进入正式实现：先由 KDX-04 基于本原型收敛授权/生命周期契约，再由 KDX-05 决定数据源；在数据源选型前不修改共享 DAO 或 UI。
- 在任何设备验收前，先补齐 SAF、进程死亡、锁屏和 Release/R8 验证计划。
