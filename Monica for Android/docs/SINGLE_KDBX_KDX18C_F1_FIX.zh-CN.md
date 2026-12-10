# KDX-18-C：F1 自动填充默认验证修复记录

- **任务 ID**：`KDX-18-C`（F1 修复 + T10 设备复测）
- **角色**：Android 平台 / 安全工程 + QA
- **日期**：2026-10-24
- **基线**：分支 `no-bitwarden`，commit `45cd2e62`；启动前工作区干净
- **授权范围**：自动填充与活动库授权业务代码、字符串资源、对应测试；未修改 FeatureFlags、Room schema/版本、Bitwarden/MDBX `0=1` 守卫、KDBX 内容格式、ProGuard 或 Gradle
- **结论**：**F1 的代码缺陷已修复并通过 JVM 行为验证；设备复测未执行（用户明确要求暂不复测）。因此 F1 不能标记关闭，T10 不能关闭。**

---

## 1. 根因

单 KDBX 首版按 ADR 0005 不提供 Monica 应用主密码，也不提供强生物识别。

自动填充活动库请求的流程为：

1. `MonicaAutofillServiceNg` 从活动库会话生成仅含元数据的候选请求；
2. 用户选择候选后进入 `AutofillUnlockActivity`；
3. 当 `settings.autofillAuthRequired == true`（默认开启）且不存在 keep-unlocked 授权时，进入 `AutofillDeviceVerification`；
4. 原实现只支持两条验证路径：
   - `settings.biometricEnabled && helper.isStrongBiometricAvailable()` 的强生物识别；
   - `SecurityManager.isMasterPasswordSet()` 的 Monica 应用主密码。
5. 新配置下两者均为 false，最终走 `cancelOnce(autofill_device_auth_unavailable)` 或请求失效，表现为设备报告中的 `Request expired / superseded`，不发布数据集。

根因不是候选或填充逻辑，而是**请求级 UV 缺少“活动库自身 KDBX 复合凭据”这一合法验证路径**。

---

## 2. 实现方案

### 2.1 授权层：复用现有会话的凭据复核

`ActiveVaultAccessAuthority` 新增：

```kotlin
fun verifyCredential(
    session: ActiveVaultSession,
    credential: ActiveVaultCredential,
): ActiveVaultVerificationResult
```

行为：

- 要求目标会话就是当前活动会话（校验 `sessionId`、锁世代、库/来源、修订、有效期）；
- 读取并解码同一来源的当前修订，证明提交的复合凭据确实可以打开该 KDBX；
- 解码前后各做一次会话校验；解码期间发生锁定、换库或源修订变化时失败关闭；
- **不撤销租约、不替换会话、不创建新会话、不签发 grant、不改变主界面授权**；
- 失败返回既有的 `ActiveVaultFailure`（`InvalidCredential`、`CredentialSourceUnavailable`、`Locked`、`SourceChanged` 等）。

解码逻辑从 `open(...)` 提取为共享的 `decodeWithCredential(...)`，保证凭据构造、密钥文件读取、错误映射和字节清零行为与正式开库一致，未新增第二套密码学路径。

`ActiveVaultRuntime` 新增薄封装：

```kotlin
fun verifyRegisteredCredential(
    databaseId: Long,
    credential: ActiveVaultCredential,
): ActiveVaultVerificationResult
```

它只接受与当前运行时会话相同的 `databaseId`，并要求主进程与生命周期已就绪。

### 2.2 凭据构造：不读取持久密码，不创建密钥文件副本

`ActiveVaultRegisteredCredentials.forRequestVerification(...)`：

- 密码非空 + 有密钥文件 → `PasswordAndKeyFile`；
- 仅密码 → `Password`；
- 仅密钥文件（密码为空）→ `KeyFileOnly`，按 ADR 0005 每次读取注册行记住的原始密钥文件；
- 两者都没有 → `InvalidCredential`。

不使用 `encryptedPassword`、不使用内部密钥文件副本、不把 KDBX 密码写入任何持久存储。

### 2.3 验证路由：保留既有路径

新增纯策略 `AutofillVerificationRoutePolicy`：

| biometricEnabled | 强生物识别可用 | Monica 主密码已设置 | 活动库凭据可用 | 路由 |
| --- | --- | --- | --- | --- |
| true | true | 任意 | 任意 | `BIOMETRIC` |
| 否则 | 否则 | true | 任意 | `MASTER_PASSWORD` |
| 否则 | 否则 | false | true | `ACTIVE_VAULT_CREDENTIAL` |
| 否则 | 否则 | false | false | `UNAVAILABLE` |

因此：

- 已启用强生物识别的设备仍走原生物识别路径；
- 已存在 Monica 主密码的设备仍走原主密码路径；
- 只有两者都不可用的活动库自动填充请求才进入 KDBX 凭据输入。

### 2.4 表现层

`AutofillDeviceVerification` 新增可选的 `ActiveVaultRequestVerification`：

- 展示库名、数据库密码输入框和“使用已记住的密钥文件”提示；
- 密码只保存在 `remember`，**不使用 `rememberSaveable`**，失败后清空；
- 提交时在 `Dispatchers.IO` 调用 `verifyRegisteredCredential`，成功才回调请求级 `onSuccess`；
- 失败保留请求以便重试；取消/返回/锁屏仍走原有 `cancelAndFinish`；
- 不记录密码、密钥文件字节、条目内容或请求令牌；新增代码不写日志；
- 不增加独立 grant，验证结果仅用于当前请求的 `markAuthenticated`。

`AutofillUnlockActivity` 在候选解析出 `databaseId` 后解析注册库并构造上述验证器；解析在 IO 线程完成。填充仍由原有 `completeAuthentication` 执行，继续经过 `markAuthenticated` → `resolveCredential` → `finishCredentialPublication` 的锁定/换库/修订门禁。

### 2.5 明确未改变的边界

- 没有关闭 `Autofill Verification`，没有默认放行，没有仅隐藏 UI；
- `autofillKeepUnlocked` 仍是显式 opt-in 的作用域 grant，逻辑未变；
- 传统 Room/旧数据自动填充路径（`AutofillPickerActivityV2`、`AutofillCipherCallbackActivity`）未传活动库验证器，行为不变；
- FeatureFlags、Room schema/版本、Bitwarden/MDBX 守卫、KDBX 格式、ProGuard、Gradle 均未修改。

---

## 3. 变更文件

| 文件 | 变更 |
| --- | --- |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt` | 新增 `ActiveVaultVerificationResult` |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt` | 提取 `decodeWithCredential`；新增不替换会话的 `verifyCredential` |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt` | 新增 `verifyRegisteredCredential` |
| `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRegisteredSource.kt` | 新增 `forRequestVerification`（支持仅密钥文件） |
| `app/src/main/java/takagi/ru/monica/autofill_ng/auth/AutofillVerificationRoutePolicy.kt` | 新增验证路由策略 |
| `app/src/main/java/takagi/ru/monica/autofill_ng/auth/AutofillDeviceVerification.kt` | 新增活动库凭据输入 UI 与路由；保留生物识别/主密码路径 |
| `app/src/main/java/takagi/ru/monica/autofill_ng/AutofillUnlockActivity.kt` | 为当前请求绑定活动库凭据验证器 |
| `app/src/main/res/values/strings.xml` | 新增自动填充库凭据验证文案 |
| `app/src/main/res/values-zh/strings.xml` | 中文文案 |
| `app/src/main/res/values-zh-rCN/strings.xml` | 简体中文文案 |
| `app/src/test/java/takagi/ru/monica/keepass/kdx18c/ActiveVaultCredentialVerificationTest.kt` | 新增 9 个 JVM 用例 |
| `app/src/test/java/takagi/ru/monica/autofill_ng/kdx18c/AutofillRequestVerificationFlowTest.kt` | 新增 8 个 JVM 用例 |
| `app/src/test/java/takagi/ru/monica/autofill_ng/kdx18c/AutofillVerificationRoutePolicyTest.kt` | 新增 5 个 JVM 用例 |
| `app/src/test/java/takagi/ru/monica/autofill_ng/kdx18c/AutofillVaultVerificationGuardTest.kt` | 新增 3 个结构/隔离守卫用例 |

---

## 4. JVM 验证证据

新增 25 个用例，全部通过：

| 测试类 | 用例数 | 覆盖 |
| --- | ---: | --- |
| `ActiveVaultCredentialVerificationTest` | 9 | 正确/错误凭据、仅密钥文件、组合凭据、取消、重复校验、源修订变化、解码期间锁定、换库、会话过期；并断言校验不撤销既有租约、不替换会话 |
| `AutofillRequestVerificationFlowTest` | 8 | 错误凭据保持未认证且可重试、正确凭据复用同一会话并仅发布一次、取消、超时、锁定、换库、源修订变化、锁定后迟到结果丢弃 |
| `AutofillVerificationRoutePolicyTest` | 5 | 生物识别优先、主密码次之、新单 KDBX 使用库凭据、全部不可用时失败关闭 |
| `AutofillVaultVerificationGuardTest` | 3 | 活动库验证接线、密码不进入 SavedState/日志、校验路径不签发 grant/不替换会话 |

构建与回归：

| 命令 | 结果 |
| --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | `BUILD SUCCESSFUL`（首次增量约 4m 8s，仅既有弃用警告） |
| `./gradlew testDebugUnitTest --console=plain` | `BUILD SUCCESSFUL in 1m 18s`；541 个测试类 / 2939 个用例 / 0 failures / 0 errors / 1 skipped |
| `./gradlew assembleRelease --console=plain` | `BUILD SUCCESSFUL in 5m 32s`；85 tasks；仅既有 R8 Kotlin metadata 解析告警，无新增缺失类 |

Release 产物记录：

| 项目 | 值 |
| --- | --- |
| APK | `app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102412-24.APK` |
| APK 大小 | 38,917,001 字节 |
| APK SHA-256 | `6ad2cea3c7d7862bace2a4c34079913d38334a626697a67e006bc8936c8e0d2a` |
| mapping | `app/build/outputs/mapping/release/mapping.txt`，177,537,677 字节 |
| 新增类保留 | mapping 中保留 `AutofillDeviceVerification`、`AutofillVerificationRoutePolicy`、`AutofillUnlockActivity`、`ActiveVaultAccessAuthority` 等 |

> 本次 Release 构建沿用仓库既有 signing 配置；本轮未重新执行 `apksigner`，不把签名通过作为本次新增结论。

---

## 5. 设备复测状态（未完成）

用户在本轮设备准备阶段明确要求“暂不复测，修改文档内容后结束任务”，因此**没有执行 T10 的成功/失败路径复测，也没有据此宣称任何设备结论**。

已发生且可复核的设备事实：

- `emulator-5554`（API 37）安装了本次 Debug APK（`Monica-Android-arm64-v8a-1.0.320-26102412-25.APK`）；
- 通过应用 UI 创建了测试库 `KDX18C_Test_Vault`（测试口令未写入报告、文档或日志）；
- 未切换系统自动填充服务，未触发 Chrome 填充流程；
- 已删除本地临时口令文件，已把默认输入法恢复为 Gboard，已强制停止 Monica；
- 模拟器上保留了 `KDX18C_Test_Vault` 测试数据，供后续复测使用。

**因此本轮没有 T10 设备证据，也没有 F1 的设备关闭证据。**

---

## 6. 判定

| 项目 | 判定 |
| --- | --- |
| F1 根因 | 已定位：请求级 UV 缺少活动库 KDBX 复合凭据路径 |
| F1 代码修复 | **已完成**：复用现有会话与凭据解码，不新建认证体系、不持久化密码 |
| F1 JVM 验证 | **已完成**：25 个新增用例与全量回归通过 |
| F1 关闭 | **未关闭**：缺少默认配置下的设备成功/失败路径证据 |
| T10 | **不可关闭**：需要设备复测默认开启 Autofill Verification 时的成功填充、错误凭据、取消、锁定、换库、主界面不被顺带解锁与最终 logcat 证据 |
| 其他不变量 | FeatureFlags 全 false、Room schema/版本未变、Bitwarden/MDBX `0=1` 守卫未变、KDBX 格式/ProGuard/Gradle 未变 |

---

## 7. 剩余风险与已知边界

1. **设备证据缺失（阻塞关闭）**：本轮未复测，F1/T10 只能保持开放。
2. **需要有效主会话**：当前 KDX-09 自动填充请求在生成候选时要求活动库会话已打开；本次修复验证的是“该活动库会话的同一复合凭据”。主应用完全锁定、尚无候选可列的场景（T10 后半句“否则要求完整凭据”）不在本次修复范围内，仍是既有架构缺口，需另行立项。
3. **校验成本**：复核会完整解码一次 KDBX；大型库的请求级 UV 延迟和内存峰值高于生物识别/主密码路径。后续可评估 KDBX4 头部轻量凭据校验。
4. **密钥文件重选**：`AutofillUnlockActivity` 为 `noHistory`，本轮不在其中启动 SAF 选择器；仅密钥文件/组合库使用注册行记住的原始密钥文件，文件失权时提示重新修复库，符合 ADR 0005，但无法在该页面重新选取文件。
5. **keep-unlocked 行为不变**：显式启用 `autofillKeepUnlocked` 时仍会在成功后建立作用域 grant；这是既有 opt-in 行为，不属于本次无范围放行。
6. **未验证 F7**：本轮未扩大范围验证 IME 面板回显。

---

## 8. 后续复测清单（建议）

1. 默认开启 Autofill Verification，使用 `KDX18C_Test_Vault`（或新建库）解锁一次以建立活动库会话；
2. Chrome + `http://localhost` 登录页选择条目，输入 KDBX 凭据，确认用户名/密码正确填入；
3. 错误凭据：停留验证页、可重试、不填充、不产生 grant、不写 Room；
4. 取消/返回：请求被丢弃，下一次填充不受影响；
5. 锁定/换库/外部修改源修订后：选择条目或提交凭据均失败关闭；
6. 填充完成后确认顶层仍为 Chrome，Monica 主界面未被顺带解锁；
7. 最终 `logcat` 无 `FATAL EXCEPTION`、无测试口令/条目密码。

完成以上证据后，才能把 F1 标记关闭，并重新评估 T10 与项目级 G1。
