# KDBX 写入优化：方案评估与代码级设计

状态：设计草案，未实施，未批准密码学保证变更。日期：2026-10-15。
源码基线：`7e1345fa`，`no-bitwarden`。本次只新增文档，不改变生产行为。

## 1. 评估结论

用户蓝图方向基本正确：先测量、复用本次派生结果减少重复工作、合并同库业务意图、探索 fresh KDF 预计算。但“根因已证实”“零安全折损”“风险极低”“200–350 ms 真正落盘”和“NEON 必降 40%–55%”均不能作为实施前提。

| 论断 | 裁决 | 原因 |
| --- | --- | --- |
| SAF 候选 decode 会再跑 KDF | 源码确认 | `LOCAL_DOCUMENT_URI` 分支调用标准 decoder，后者重新派生 transformed key。 |
| 用户这次保存必定两次 KDF | 尚待确认 | 缺 sourceType、逐次 provider/KDF 事件及事务关联；本地库也可能是内部文件。 |
| 尾部约 2.4 秒不可能是 I/O | 不成立 | 慢 Provider、存储写回、锁等待、调度都不能仅凭 478 KB 排除。二次 KDF 是优先验证假设。 |
| 41 × 64 MiB 是准确内存流量 | 不成立 | 乘积为 2624 MiB，即 2.5625 GiB；只是 pass 工作量量级，不是总内存读写字节数。还有引用块读取、写入和实现细节。 |
| encode 2823 ms 就是 KDF 2823 ms | 不成立 | 包含调度、XML、压缩、加密、候选 I/O 与 hash。 |
| 复用编码密钥做候选完整解码 | 可设计，需安全评审 | 保留字节完整性、解密与语义校验，但不再独立验证“凭据经 KDF 得到此 key”；不是所有保证原样保留。 |
| 只匹配 salt 即可接受 receipt | 不足 | 还需完整 KDF 输入、凭据实例代际、格式、候选与生命周期绑定。 |
| 创建并绑定合并为一次同库事务 | 优先推荐 | 有组合 mutation 可复用，但必须补齐提交后投影恢复与凭据响应语义。 |
| fresh KDF 预计算 | 条件可行 | 提前执行工作而非消除工作；只优化热命中，池耗尽/冷打开仍慢，JNI 取消不是即时。 |
| NEON 40%–55%、校验 15 ms | 无测量依据 | 平台、实现、热状态和文件语义均影响结果；须独立实验。 |
| 4–8 轮是本项目已批准推荐值 | 否 | 未批准新默认或自动降参；保持 64 MiB 不等于保持 41 轮的抗猜测成本。 |

背景与原始日志见 [上下文文档](kdbx-write-optimization-context.md)。本设计不把工期推测或性能推演表当验收证据。

## 2. 不变量与范围

遵守 [ADR 0004](adr/0004-keepass-only-business-storage.md)、[实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)、[CONTEXT](../CONTEXT.md)、[ADR 0002](adr/0002-disable-keepass-remote-database-sync.md)。

- 普通内容保存成功须绑定 durable KDBX candidate revision；不新增 Room-only 秘密草稿或 write-behind 成功路径。
- 保留 Room 全部实体、列和迁移；允许增加辅助恢复元数据，但必须递增数据库版本，不能修改已发布迁移冒充升级。
- 普通保存不更改 cipher/KDF work profile；每次编码仍生成 fresh salt/seed、master seed、IV 和 inner-stream key。
- 不启用 Bitwarden、MDBX、KeePass remote sync 或 Nearby Sync，不调用其 native/runtime 作为替代存储。
- 不清空旧 `boundNoteId`；密码备注、嵌入笔记、独立笔记与关闭的关联笔记功能分开处理。
- UI 忙碌反馈、KDBX durable、投影 applied、SAF 目标已验证、Credential Provider 成功响应分别定义，不混为“已保存”。

第一批范围：可观测性、同库创建绑定合并、普通 SAF 候选校验优化的受控试验。预计算和 SIMD 是后续独立验收项。KDBX3、AES-KDF、Argon2id、不支持的 header 先保持现有完整派生路径。

## 3. 源码修改地图

| 文件 | 当前职责 | 拟修改 |
| --- | --- | --- |
| `kotpass/.../database/Encoder.kt:24` | regenerateVectors 后派生、序列化 | 保持现有 encode；新增受控候选 artifact 编码入口，返回不透明 lease。 |
| `kotpass/.../database/Decoder.kt:50` | 解析 header 后强制 KDF | 将共享解码主体提取为内部函数，普通 decode 仍派生；专用候选校验只允许 lease 解码。 |
| `kotpass/.../cryptography/KeyTransform.kt:30` | KDF 分派 | 加无秘密的每次调用诊断；显式区分 AES/native/fallback 与 phase。 |
| `kotpass/.../cryptography/format/Argon2Kdf.kt` | 全局安装 provider | 不为每个事务重装 provider；在单次调用内部记录 provider 尝试与最终 fallback。 |
| `app/.../utils/KeePassKdbxService.kt:8072` | executeWriteSession | action/tx span、artifact 校验策略、commit 状态、异常清理；保留现有 revision/锁。 |
| `app/.../utils/KeePassKdbxService.kt:8932` | writeDatabaseArtifact | 保持 SAF 解码语义校验，按策略选择 full 或 receipt 路径。 |
| `app/.../keepass/KeePassPasskeyCreateExecutor.kt` | 先登记再写 KDBX | 增加同库 create+bind 编排，返回结构化提交结果。 |
| `app/.../passkey/PasskeyCreateActivity.kt:843` | runBlocking 创建后绑定 | 挂起调用 + busy 状态，不重复提交、不提前回应 RP。 |
| `app/.../keepass/KeePassWriteRecovery.kt` | 候选修订恢复 | 增加关联投影恢复能力；不能只依赖调用者提交后的 DAO 更新。 |
| `rust-jni/build.rs`、`rust-jni/src/lib.rs` | O3 C reference Argon2d | 后续独立 backend 实验；本批不改编译特性或 variant。 |

上表 `...` 是包路径缩写，不是待创建文件名。精确路径见文末证据索引。以下 Kotlin 均为拟议 Interface/伪代码，不代表已经存在或可直接编译。

## 4. 可观测性设计（P0，先落地）

### 4.1 Span 与关联模型

不要只维护一个可变 `kdfCount` 对象：同一 action 可有多个并发/串行事务，汇总必须线程安全且能区分重叠。

```kotlin
internal data class WriteTraceContext(
    val actionId: String,       // 一次点击/一次凭据请求
    val transactionId: String, // 一次单库 writer session
    val databaseId: Long,
    val intent: WriteIntentKind,
)
internal enum class WritePhase {
    MUTEX_WAIT, BASE_CHECK, MUTATION, ENCODE,
    CANDIDATE_VERIFY, INTENT, REPLACE, FINALIZE, PROJECTION, RESPONSE
}
internal data class WriteSpan(
    val context: WriteTraceContext,
    val phase: WritePhase,
    val startedNanos: Long,
    val durationNanos: Long,
    val outcome: SpanOutcome,
)
```

`actionId` 在用户确认业务意图时创建，传至所有子事务；`transactionId` 保留 `executeWriteSession` 现有标识。记录 sourceType/storageLocation、格式和完整 work profile 的非秘密数值、KDF 次数、backend、失败/取消状态，不记录秘密、URI、字段值或密钥指纹。profile 中 secret/AD 的内容及摘要也不进日志。

Kotpass 不依赖 Android/协程。拟新增库级无秘密 `CodecDiagnostics` callback，带单次调用的 phase 与 KDF 事件；app Adapter 转成 span/Perfetto slice。把可选诊断参数显式传入 codec 内部，原有公开函数保持源兼容重载。若用 ThreadLocal，则 app 必须通过 `ThreadContextElement` 桥接并正确恢复线程状态；不能在同步 `KeyTransform` 里直接读 suspend `currentCoroutineContext()`。不得只安装一个带 txId 的全局 observer，避免串库串事务。

KDF 事件分别记录 native attempt、native success、Kotlin fallback 与完整 KDF elapsed；native hit 是本次返回有效长度，不是“so 已加载”。同时覆盖 AES-KDF。一个 mutation encode、候选 decode、冷加载 decode 分属不同 phase。日志结束事件放 finally，诊断 callback 抛错不影响保存。

### 4.2 计时规则

- 单调时钟 `System.nanoTime()`；墙钟仅用于 logcat 关联。
- `encodeTotal - encodeKdf` 只能叫 non-KDF residual，含排队、分配、I/O；不能命名为纯 crypto 时间。
- mutex 等待在加锁前起计，持锁工作另计；source hash/recovery copy/target write/target readback分别计时。
- 对全库投影函数记录真实入口/出口，不以首条模板 skip 日志替代入口。
- 同一 action 的并发区间求并集，不能简单相加；明确点击到结果与单 writer session 的不同起点。

验收先采相同设备/构建/fixture 的冷热绑定、解绑、创建、创建并绑定、普通编辑；内部文件与 SAF 分开。多次样本报告原始分布、p50/p95、样本数、温度和后台负载。先确认 `candidateVerifyKdf` 是否存在且占主导，不预设 85% 门槛为事实。

## 5. 候选校验免重复派生（P1，安全决策门）

### 5.1 保证变化必须写清楚

标准 decoder 从凭据独立派生 key，既验证文件，也验证“输入凭据经 header 描述的 KDF 能打开文件”。如果 encoder 算错 key 后用同一个错误 key 编码，receipt decoder 仍可能成功；其他客户端从凭据重新派生却打不开。这是共享结果的 common-mode failure，header HMAC 与语义比较不能排除。

因此提供两种明确模式，不宣称无损等价：

1. `FULL_CREDENTIAL_REOPEN`：保留标准派生和重开，适用凭据变更、KDF retune、恢复导入与未批准格式/backend。
2. `SAME_ARTIFACT_REOPEN`：经安全评审后仅对普通内容编辑开放；省略同次 KDF 重算，保留认证/解密/反序列化/语义比较。其校验范围不包含独立 KDF 正确性证明。

如产品要求每次保存都独立验证 credential→KDF→file，不能用模式2替代；优先合并事务或改进 backend。known-answer、自测和定期完整重开能增加信心，但不等于每次独立验证。加速路径的错误必须显式报错，不能吞异常后把保存当成功。

### 5.2 不透明 lease，而不是公开 ByteArray receipt

库内控制 key 所有权与完整输入匹配；app 只负责关闭，不读取 key。`internal` 构造器对跨 Gradle 模块不可直接调用，拟提供 public、显式 opt-in 的库工厂/方法，构造器和秘密字段仍是库内私有。

```kotlin
// 位于 kotpass；新入口不替换旧 encode/decode。
public class CandidateEncodingLease private constructor(/* private state */) : AutoCloseable {
    public fun reopenSameArtifact(
        input: InputStream,
        contentParser: XmlContentParser,
        cipherProviders: List<CipherProvider>,
    ): KeePassDatabase
    override fun close()
}

public fun KeePassDatabase.encodeCandidate(
    output: OutputStream,
    contentParser: XmlContentParser,
    cipherProviders: List<CipherProvider>,
    random: SecureRandom,
): CandidateEncodingLease
```

Implementation 必须满足：

- 先生成本次最终 header，再派生一次 key；不得 encode 返回后重新 regenerateVectors，或用内存旧 header 的 salt 绑定候选。
- lease 私有保存完整序列化 outer header 身份（含 KDF 原始参数、格式、cipher、压缩等）、本次凭据/session身份与 transformed key；不使用数组默认 `equals`，不接受调用者传入任意 key。
- 写出时流式累计完整候选 digest/length；reopen 时从同一个打开流完整读取并比对候选身份，同时执行标准 header/hash/HMAC/block检查、解密、解压与 XML 解析。候选身份不符必须失败，不退化为静默接受新文件。
- 标准解码主体只把 key 获取抽出为内部 seam，不能复制一份删减 HMAC 的 decoder；验证默认强制开启，不能暴露 `validateHashes=false`。
- lease 只允许一次校验生命周期，失败即失效；关闭与解码不得并发清零。状态为 `ENCODED -> VERIFYING -> VERIFIED/CLOSED`，错误到 CLOSED。所有异常分支清理。
- 校验后仍调用 `verifyEquivalentCandidate(expected, reopened)`；重新计算 artifact revision 并确保提交的正是已验证候选，不信任旧 File 路径仍指向同样字节。
- 校验结束后 key 清零，返回树只保留现有 Credentials 模型，不把 transformed key 附着到缓存或 Room。

JVM/FFI 的数组拷贝、GC、编译器优化意味着 `fill(0)` 只可承诺 best-effort 清理；不承诺硬件级可证零化。不可用 data class 自动生成秘密 `toString/copy/componentN`。

### 5.3 app 接入

`EncodedDatabaseArtifact` 扩展可选 lease 与 verification receipt，AutoCloseable 同时释放文件和 lease。普通 SAF 写在 `beginIntent` 前完成候选校验，避免把失败的校验纳入持久替换临界区；进入 NonCancellable 后仍执行最终 source revision 和候选 identity 检查，不能为了提速拿掉原保护。

verification receipt 是无秘密结果，绑定 `transactionId + baseRevision + candidateRevision + verificationMode`，不能用一个 `verified=true` 绕过凭据变更的严格校验。retune/master credential change 保留指定 composite credential 的独立 full reopen。已完成的同一候选严格校验可由准确 receipt 避免重复执行相同策略；不能跨候选沿用。

先限定 KDBX4 已批准的 profile；KDBX3 完整路径不改，避免把4.x Header/Block HMAC保证错误套在3.x上。旧 encode/decode 的熵轮换、异常与调用契约保持不变。

## 6. 同库 Passkey 创建并绑定（P1，可与第五节分开交付）

拟新增 `KeePassPasskeyCreateExecutor.createAndBindInSameDatabase`，调用既有组合 mutation，但以最终 commit 而非 Boolean 表达结果：

```kotlin
internal data class PasskeyCreateAndBindRequest(
    val actionId: String,
    val passkey: PasskeyEntry,
    val passwordRecordId: Long,
    val expectedPasswordUuid: String,
)
internal sealed interface PasskeyCreationOutcome {
    data class Ready(val transactionId: String, val revision: KeePassSourceRevision) : PasskeyCreationOutcome
    data class CommittedNeedsRecovery(val transactionId: String) : PasskeyCreationOutcome
    data class NotCommitted(val cause: Throwable) : PasskeyCreationOutcome
}
internal suspend fun createAndBindInSameDatabase(
    request: PasskeyCreateAndBindRequest,
): PasskeyCreationOutcome
```

顺序：预检目标/解锁/可写/私钥可用 → 准备受保护密钥与稳定身份 → 获得 writer session → 重读目标与检查 credential ID 冲突 → 从当前 KDBX修订构造密码绑定与新Passkey → 一次 encode → intent → candidate durable → 幂等更新关联投影 → 构建 Credential Provider 响应。

- 业务内容以 writer session 内当前原生树为准，不能把 UI 的旧 PasswordEntry 整行覆盖回树；仅 patch 相关绑定字段，保留未知字段、自定义字段、history、OTP、`boundNoteId`。
- 不能只把现有两次调用塞进同一 `launch`；必须只有一次组合 mutation / 一份 candidate。
- 当前 writer-owned projection 只有计数/metadata，不能覆盖创建绑定所需恢复。须增加明确的 `PASSKEY_CREATE_BIND` 恢复类型或等价可恢复描述，引用 database/native UUID/稳定凭据身份，不把私钥、密码或业务草稿写入恢复表。由 durable candidate重建投影并幂等应用。
- 新恢复元数据如需 schema 变更，追加新版本幂等迁移并注册，不修改既有 migration。完成恢复设计前不宣称组合流程具备完整进程死亡保障。
- `NotCommitted` 才回滚尚未生效的密钥/登记；durable 后不能按普通异常删除私钥或原生条目。`CommittedNeedsRecovery` 不重建第二枚 credential，不返回虚假失败诱导重复创建；先尝试恢复/重新加载，无法完成则明确呈现已提交待恢复状态。
- 跨库保持单独预检和逐库结果；不承诺全局原子、不能盲目反向覆盖已经变化的源库。普通创建无绑定继续兼容旧入口。

Activity 状态机：

```text
Editing -> Authenticating -> Preparing -> Saving(actionId, txId)
  -> Persisted -> ProjectionReady -> Responding -> Finished
  -> RecoveryRequired（candidate已durable，不重新生成密钥）
  -> FailedBeforeCommit / CancelledBeforeCommit
```

用生命周期受控的 suspend 链代替 `runBlocking`，busy 状态串行化点击。`lifecycleScope.launch` 本身不是保活保证；取消只能在提交前取消业务，提交临界区仍 NonCancellable，进程死亡仍靠 ledger。Activity重建不能重播新建副作用，需关联在途/已提交 transaction。RP 响应是否送达无法与KDBX组成原子事务；响应失败/进程终止可能留下已创建凭据，必须定义查询和重试行为。

密码+OTP+附件也按“一个确认意图”规划，但不要求所有功能首批合并：URI读取/图片处理在持锁前准备，持锁后校验 base并一次构树；跨库与不可提前完成的外部副作用不能伪装成单事务。

## 7. Fresh KDF 预计算（P2，实验性）

### 7.1 Interface 与正确绑定

不把 overrideSalt 公共可选参数散落所有调用方。新增库内 prepared encryption module，统一生成 fresh salt、派生、验证身份、单次消费、清理。沿用现有 `KdfWorkProfile`，不用只覆盖Argon2的另一套近似profile。

```kotlin
internal data class PreparationIdentity(
    val databaseId: Long,
    val sessionId: String,       // 解锁会话身份，防跨会话/ABA
    val credentialEpoch: Long,
    val policyEpoch: Long,
    val workProfile: KdfWorkProfile,
)
internal class KeePassKdfPreparationManager {
    suspend fun prepare(identity: PreparationIdentity) // 合并重复预热请求
    suspend fun claim(identity: PreparationIdentity): PreparedKeyLease? // 不等待未完成预热
    suspend fun invalidate(databaseId: Long)
}
```

claim 返回不透明单次 lease；库内确认 format/KDF算法UUID/variant/version/全部参数/secret/AD字节一致、凭据身份一致。准备时复制不可变输入，不能异步读随后被更新的 Credentials引用。凭据/文件来源变化、锁库、reload、缓存驱逐、policy切换均递增代际或失效；普通同凭据内容修改可保留预计算，最终业务 base revision 仍在 writer 内检查。

prepared key 所用 fresh salt 只使用一次；master seed、IV、inner stream key 在正式编码时现场轮换。已 claim 的票据不归还池，即使 encode取消或文件冲突。encode 后普通候选校验通过同一artifact lease进行；若仍要求full credential reopen，预计算不消除验证KDF，不能承诺端到端亚秒。

### 7.2 并发和取消状态机

```text
Empty -> Computing(generation) -> Ready(generation) -> Claimed -> Consumed/Closed
                 |                   |
             invalidate          invalidate/TTL
                 v                   v
              Discarding           Closed
```

状态和key所有权在同一个短 mutex下转移。单个 AtomicBoolean不足以解决 claim与close竞争；claim之后只有借用者能清理key，invalidate不清零正在使用的字节，而是撤销准入并让writer在提交前复核授权/代际。锁库与正在提交的writer需要同一生命周期协议：锁库先禁止新写、撤销预热，关键提交完成/中止后再销毁借用材料并确认锁定。不得靠修改epoch让旧NonCancellable保存偷偷越过锁定。

同步JNI计算不因Job.cancel自动停止。invalidate发生于Computing时：撤销generation、取消排队，已运行C调用完成后不发布、立即best-effort清理；不能声称立刻释放64MiB。完成回调必须重新检查generation。没有native取消接口时不加interrupt强杀线程。

### 7.3 资源策略与退化

- 只为活动且可写、明确准备编辑的一个库保留最多一张Ready票据；全局最多一个预热KDF。避免每次解锁所有库都烧CPU。
- 预算同时考虑预热工作内存、前台KDF/decoder与完整XML树；单线程协程不等于Argon2内部只有一个线程，也不能保证不抢内存带宽。
- Ready未就绪/不匹配时保留原始fresh现场派生，不降低参数；前台优先，避免前后台双KDF争用。是否等待在途预热由实测决定，不能默默延长保存。
- 不在修改base事务持锁期间等待整个预热；预计算与writer的短状态锁遵守固定锁序，不形成manager-lock -> writer-lock -> manager-lock循环。
- 不落盘ticket，不经Bundle/SavedStateHandle/Room/日志传递。低内存trim、锁库和超时释放；后台预计算必须有电量/温度和命中率指标。
- 冷启动、快速确认、高频连续修改仍可能慢。性能报告分开命中/未命中/已过期，不能只报热命中200ms。

## 8. Native 与 KDF retune（独立项，不混入P1）

当前 `rust-jni/build.rs` 已 `-O3/-pthread`，实际C reference Argon2d通过Rust JNI调用。先量native命中和KDF占比；扩大Argon2id支持须同时修改Kotlin与C映射并验证v1.0/v1.3支持矩阵、secret/AD、KiB单位、错误输入与fallback，不能“放开一个if”就算完成。

优先比较维护良好且许可兼容的ARM64实现，而非直接自行重写BlaMka。ARM64基础NEON不等于所有CPU都支持额外crypto扩展；`-march=armv8-a+crypto+simd`不能无条件用于所有分发ABI或证明Argon2变快。按实际使用指令约束构建/运行时选择，保留reference兼容路径、known-answer与跨实现输出比较，报告真实速度和温度，拒绝先填40%–55%。

本设计不批准4–8轮推荐或自动retune。诊断只展示实测成本与现有配置，应用新参数必须走已有authenticated retuning transaction，完整独立reopen与语义/profile校验，且旧库成本不暗降。维持内存大小而降低迭代次数仍削弱计算硬度，提示中不能称为无损。

## 9. 测试与验收门

| 阶段 | 必需测试 | 通过标准 |
| --- | --- | --- |
| P0 spans | 同action多tx、并发库、fallback、取消、observer抛错 | 无串号/秘密日志，不影响原行为；事件数量与真实encode/KDF计数一致。 |
| P1 lease | 改salt/profile/version/cipher/credentials、换artifact、双用、并发close、截断/坏HMAC/坏XML | 校验拒绝，commit intent前失败不动原件；普通decoder仍可独立打开产物。 |
| P1完整性 | 注入错误KDF输出、标准decoder与receipt decoder差异 | 明确展示共享错误key可能通过receipt但full reopen失败；未获保证变更批准则不启用receipt。 |
| P1业务 | 同库创建绑定/旧新密码换绑、重复credential、失败重试、RP取消、Activity重建 | 一次同库意图一次encode，只有candidate durable后成功；不丢未知字段或清空boundNoteId。 |
| P1恢复 | 杀进程于intent前/后、replacement后、Room投影前/后 | base abort、candidate幂等恢复、unknown conflict；durable后不回滚秘密、重试不重复创建。 |
| P2 tickets | 代际变更、锁库并发claim、JNI迟到、池耗尽、内存trim、双写 | 旧代际不发布、不重复salt/key、不use-after-clear，miss与现有fresh路径等价。 |
| 存储 | internal、实际SAF Provider、外部并发编辑、权限失效/只读/低空间 | 保留source revision与恢复语义；不以缓存成功代替目标保存。 |
| 兼容 | KDBX4 AES/ChaCha20/Twofish、Argon2d/id、secret/AD、AES-KDF、keyfile | 固定已支持组合round-trip，独立凭据重开；未批准组合走旧路径。 |

性能门槛先比较相同fixture的配对结果：KDF/encode次数、各阶段p50/p95、峰值RSS、GC、热状态、电量、native命中和预计算命中率。目标是减少可证明冗余，不预先承诺SAF Provider 200ms完成，也不称500KB必定数十ms。

实施后运行 `./gradlew compileDebugKotlin --console=plain`、相关单测与设备instrumentation；涉及native打包/ABI/R8必须按AGENTS执行Release构建、签名与真机冷启动及核心流程验证。本次文档新增未执行这些构建/设备测试。

## 10. 推荐交付顺序与决策

1. **P0：先闭环证据**。确认用户sourceType、codec KDF次数与native命中，取得阶段基线；不改KDF、安全或保存语义。
2. **P1a：复合意图合并**。同库创建绑定+可恢复投影+异步UI状态机，独立保留严格候选重开也能减少一整笔事务。
3. **P1b：候选lease原型**。证明实现完整性测试与common-mode差异，安全批准后才普通保存灰度；保留full reopen开关，不宣称零风险。
4. **P2：fresh预计算实验**。P1稳定后验证生命周期/内存/热命中收益，再决定产品触发策略。
5. **P3：native实现比较与retune产品设计**。两者独立验收，不把调低成本与算法实现加速混为同一种优化。

未决问题：用户库是否为LOCAL_DOCUMENT_URI；是否接受普通保存不独立重算KDF的保证变化；锁库与已进入关键提交的用户可见语义；创建响应失败后的恢复入口；目标设备/Provider的实际p95预算。未回答前不批准“零延迟全面上线”。

## 11. 一手证据索引

- [encode向量轮换与KDF](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Encoder.kt#L24)、[decoder重新派生](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Decoder.kt#L50)、[完整KDF输入](../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/KeyTransform.kt#L30)。
- [向量生成](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/modifiers/DatabaseHeader.kt#L10)、[provider与fallback](../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt#L36)。
- [写session](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8072)、[SAF候选解码](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8951)、[有限投影类型](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9057)。
- [组合mutation](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1809)、[创建后绑定](../app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt#L843)、[绑定协调器](../app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt#L55)。
- [语义/profile校验](../app/src/main/java/takagi/ru/monica/keepass/KeePassDatabaseSettings.kt#L188)、[凭据变更独立校验](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L2114)。
- [C编译](../rust-jni/build.rs#L5)、[JNI Argon2d实现](../rust-jni/src/lib.rs#L407)、[native打包任务](../gradle/monica-rust-jni.gradle#L21)。
