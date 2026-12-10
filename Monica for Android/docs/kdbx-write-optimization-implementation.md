完全接受评估结论中的所有修正意见，并将此前未证实的耗时推演（如“候选校验 15 ms”、“NEON 提升 40%–55%”、“端到端 200–350 ms 落盘”）全部撤回为待实测验证的实验假设。

在进入具体工程设计前，先明确对齐以下五项核心认知修正：

* **二次 KDF 仅作为 P0 优先验证假设**：源码确认 `LOCAL_DOCUMENT_URI` 分支会调用标准解码器并再次执行 KDF，但现有日志缺乏 `sourceType` 与逐次 KDF 计时，不能排除慢速 SAF Provider、存储写回或锁等待，必须先通过 P0 打点闭环证据。


* **修正内存工作量表述**：$41 \times 64\text{ MiB} = 2624\text{ MiB} = 2.5625\text{ GiB}$ 仅是 Argon2d 的参数乘积（Pass 工作量量级），不等于实际总内存读写字节流量（实际流量还包含引用块读取、写入与具体实现开销）。


* **承认同密钥重开（Receipt/Lease）的保证边界变化**：复用编码阶段派生的密钥做候选重开，虽然保留了文件头/块 HMAC 校验、流解密与 XML 语义比对，但丧失了“独立验证输入凭据经文件头 KDF 参数可派生出正确密钥并打开文件”的保证（存在编码端算错密钥的共模失效风险 Common-Mode Failure）。因此必须将其定义为显式的安全策略门（`FULL_CREDENTIAL_REOPEN` vs `SAME_ARTIFACT_REOPEN`），而非“无损等价优化”。


* **废弃裸 `ByteArray` 与仅匹配 Salt 的脆弱设计**：跨 Gradle 模块边界不能使用 `internal` 构造器传递裸密钥，必须改为库内私有的不透明 `CandidateEncodingLease`，强制绑定完整序列化外层文件头、凭据会话代际与候选流字节摘要/长度，并用状态锁解决并发校验与 `close()` 清零的竞态。


* **重构 Fresh KDF 预计算的并发与生命周期模型**：单一 `AtomicBoolean` 无法防止“写事务刚借出密钥、锁库/超时操作立即将其 `fill(0)` 清零”的致命竞态（Use-After-Clear 或全零密钥加密），也无法中止正在执行的同步 JNI/C `argon2_ctx` 计算。必须引入代际状态机、借用方独占清理权以及锁库屏障协议。



以下严格按照《方案评估与代码级设计》 的要求，逐一给出解决上述评估问题的具体代码级实现方案。

---

## 一、 解决 P0 可观测性问题：无秘密跨层诊断桥与并发区间归并

### 1.1 待解决的评估问题

* `kotpass` 是纯 Kotlin 模块，不依赖 Android 或协程，不能在同步的 `KeyTransform` 内直接调用 `currentCoroutineContext()`。


* 同一 `actionId` 下可能存在多个串行或并发的子事务，不能使用单个可变 `kdfCount` 或绑定单一 `txId` 的全局 Observer，否则会导致跨库/跨事务串号。


* `encodeTotal - encodeKdf` 包含线程调度、内存分配、候选文件写入和哈希计算，必须命名为 `nonKdfResidualNanos` 而非纯加密时间。



### 1.2 `kotpass` 侧无秘密诊断接口（显式传参 + 源兼容重载）

在 `kotpass` 中定义零秘密字段的 `CodecDiagnostics` 接口，通过调用栈显式向下传递（同时保留原函数签名以维持源兼容）：

```kotlin
// 位于 kotpass 模块：不依赖协程或 Android，绝不传递密码、私钥、Salt、Key 或 URI
package app.keemobile.kotpass.diagnostics

public enum class CodecPhase {
    COLD_DECODE,
    MUTATION_ENCODE,
    CANDIDATE_VERIFY_DECODE,
    PRECOMPUTE_KDF
}

public enum class KdfBackendOutcome {
    NATIVE_ATTEMPT,
    NATIVE_SUCCESS,
    KOTLIN_FALLBACK,
    AES_KDF_COMPLETED,
    FAILED
}

public data class KdfTraceEvent(
    val phase: CodecPhase,
    val kdfUuid: String,
    val variant: Int,
    val version: Int,
    val iterations: Long,
    val parallelism: Int,
    val memoryBytes: Long,
    val outcome: KdfBackendOutcome,
    val startedNanos: Long,
    val durationNanos: Long
)

public interface CodecDiagnostics {
    public val phase: CodecPhase
    public fun onKdfEvent(event: KdfTraceEvent)

    public companion object NoOp : CodecDiagnostics {
        override val phase: CodecPhase = CodecPhase.COLD_DECODE
        override fun onKdfEvent(event: KdfTraceEvent) = Unit
    }
}

```

在 `KeyTransform.kt` 与 `Argon2Kdf.kt` 中记录单次调用的真实后端命中情况（`NATIVE_SUCCESS` 仅当 JNI 返回有效 32 字节结果时记录，并在 `finally` 中安全包裹回调，确保诊断异常绝不影响保存主流程）：

```kotlin
// Argon2Kdf.kt 内部单次调用打点（不重装全局 provider）
internal fun transformKey(
    /* 原有参数 */,
    diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
): ByteArray {
    val startNanos = System.nanoTime()
    val provider = installedProvider
    if (provider != null) {
        diagnostics.SafeEmit(
            KdfTraceEvent(diagnostics.phase, kdfUuid, variant, version, iterations, parallelism, memory,
                KdfBackendOutcome.NATIVE_ATTEMPT, startNanos, 0L)
        )
        val nativeResult = provider.derive(/* ... */)
        if (nativeResult != null && nativeResult.size == 32) {
            val elapsed = System.nanoTime() - startNanos
            diagnostics.SafeEmit(
                KdfTraceEvent(diagnostics.phase, kdfUuid, variant, version, iterations, parallelism, memory,
                    KdfBackendOutcome.NATIVE_SUCCESS, startNanos, elapsed)
            )
            return nativeResult
        }
    }
    // Fallback 路径独立计时
    val fallbackStart = System.nanoTime()
    val result = KotlinArgon2Engine.compute(/* ... */)
    val fallbackElapsed = System.nanoTime() - fallbackStart
    diagnostics.SafeEmit(
        KdfTraceEvent(diagnostics.phase, kdfUuid, variant, version, iterations, parallelism, memory,
            KdfBackendOutcome.KOTLIN_FALLBACK, fallbackStart, fallbackElapsed)
    )
    return result
}

private inline fun CodecDiagnostics.SafeEmit(event: KdfTraceEvent) {
    runCatching { onKdfEvent(event) }
}

```

### 1.3 `app` 侧线程安全 Span 收集与并发区间并集计算

在 `app` 侧，每个 `executeWriteSession` 构造自己独立的 `TransactionSpanCollector` 实例并显式传入 `encode` / `decode`；同一 `actionId` 下的多个事务通过无锁队列汇总，并在计算端到端活跃耗时时**对并发时间区间求并集（Interval Union）**，杜绝机械累加重叠耗时：

```kotlin
internal class ActionTraceAggregator(
    val actionId: String,
    val intent: WriteIntentKind,
    val actionStartedNanos: Long = System.nanoTime()
) {
    private val spans = java.util.concurrent.ConcurrentLinkedQueue<WriteSpan>()
    private val kdfEvents = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, KdfTraceEvent>>()

    fun recordSpan(span: WriteSpan) { spans.add(span) }
    fun recordKdf(txId: String, event: KdfTraceEvent) { kdfEvents.add(txId to event) }

    /**
     * 计算同一 action 下多个可能并发/重叠区间的真实并集耗时（避免并发区间简单相加）
     */
    fun computeUnionDurationNanos(filterPhase: WritePhase? = null): Long {
        val intervals = spans.asSequence()
            .filter { filterPhase == null || it.phase == filterPhase }
            .map { it.startedNanos to (it.startedNanos + it.durationNanos) }
            .sortedBy { it.first }
            .toList()
        if (intervals.isEmpty()) return 0L

        var totalNanos = 0L
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (i in 1 until intervals.size) {
            val (nextStart, nextEnd) = intervals[i]
            if (nextStart <= curEnd) {
                curEnd = maxOf(curEnd, nextEnd)
            } else {
                totalNanos += (curEnd - curStart)
                curStart = nextStart
                curEnd = nextEnd
            }
        }
        totalNanos += (curEnd - curStart)
        return totalNanos
    }

    /**
     * 针对单个 transaction 计算 non-KDF residual
     */
    fun computeTxNonKdfResidualNanos(txId: String): Long {
        val encodeNanos = spans.filter { it.context.transactionId == txId && it.phase == WritePhase.ENCODE }
            .sumOf { it.durationNanos }
        val encodeKdfNanos = kdfEvents.filter {
            it.first == txId &&
            it.second.phase == CodecPhase.MUTATION_ENCODE &&
            (it.second.outcome == KdfBackendOutcome.NATIVE_SUCCESS ||
             it.second.outcome == KdfBackendOutcome.KOTLIN_FALLBACK ||
             it.second.outcome == KdfBackendOutcome.AES_KDF_COMPLETED)
        }.sumOf { it.second.durationNanos }
        return (encodeNanos - encodeKdfNanos).coerceAtLeast(0L)
    }
}

```

---

## 二、 解决 P1b 候选校验问题：不透明 `CandidateEncodingLease` 与双模式安全门

### 2.1 待解决的评估问题

* **共模失效（Common-Mode Failure）风险**：若编码时派生的密钥本身出错，复用该密钥的解码器仍能通过校验，导致落盘后的文件无法被冷解锁打开。


* **绑定不全与密钥裸露**：只比对 `kdfSalt` 无法防范外层 Header 参数篡改、凭据对象切换或候选文件被替换；向 `app` 模块暴露 `ByteArray` 会失去生命周期与拷贝控制。


* **并发关闭与校验竞争**：`close()` 与 `reopenSameArtifact()` 若并发执行，可能在解码中途将密钥清零，或漏清零。



### 2.2 显式定义双模式校验策略门

在 `KeePassKdbxService` 中明确区分两种校验策略，不将 `SAME_ARTIFACT_REOPEN` 包装成无条件等价：

```kotlin
internal enum class CandidateVerificationMode {
    /**
     * 严格独立重开：从 Credentials + 磁盘 Header 独立重跑 KDF。
     * 强制用于：主密码/Keyfile 变更、KDF 参数重调 (Retune)、外部导入恢复、KDBX 3.x、
     * 或安全策略未批准省略二次 KDF 的场景。
     */
    FULL_CREDENTIAL_REOPEN,

    /**
     * 同候选产物租约重开：仅在获批的 KDBX 4 普通内容编辑中使用。
     * 验证磁盘 Header 字节一致性、Header/Block HMAC、流解密、GZip 与 XML 语义等价，
     * 但不提供“凭据经独立 KDF 可再次派生出该密钥”的证明。
     */
    SAME_ARTIFACT_REOPEN
}

```

### 2.3 `kotpass` 内不透明 `CandidateEncodingLease` 的实现

为了保证跨 Gradle 模块边界的封装安全性，`CandidateEncodingLease` 采用 `private constructor`，秘密字段完全私有，不使能 `data class` 的 `copy/toString`，并通过内部状态机锁严格串行化 `ENCODED -> VERIFYING -> VERIFIED/CLOSED` 转换：

```kotlin
// 位于 kotpass 模块
package app.keemobile.kotpass.database

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom

public class CandidateEncodingLease private constructor(
    private val expectedHeaderBytes: ByteArray,      // 完整序列化的外层 Header 字节（含格式、Cipher、压缩与全量 KDF 参数）
    private val credentialIdentityHash: ByteArray,   // 本次编码时 Credentials 材料的不可变指纹
    private val expectedArtifactSha256: ByteArray,   // 写出候选流时流式计算的完整文件 SHA-256
    private val expectedArtifactLength: Long,        // 写出候选流时的精确字节长度
    private val transformedKey: ByteArray            // 私有持有的 32B 派生密钥，外部不可见
) : AutoCloseable {

    private enum class State { ENCODED, VERIFYING, VERIFIED, CLOSED }

    private val lock = Any()
    private var state: State = State.ENCODED

    /**
     * 仅允许单次调用；任何不匹配或异常均立即驱动状态进入 CLOSED 并抹除密钥。
     */
    public fun reopenSameArtifact(
        input: InputStream,
        credentials: Credentials,
        contentParser: XmlContentParser = DefaultXmlContentParser,
        cipherProviders: List<CipherProvider> = BaseCiphers.entries,
        diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
    ): KeePassDatabase {
        val localKeyCopy: ByteArray
        synchronized(lock) {
            check(state == State.ENCODED) {
                "CandidateEncodingLease cannot verify in state $state (single-use only)"
            }
            state = State.VERIFYING
            // 拷贝一份局部工作密钥供本次校验使用，避免校验耗时期间阻塞或被外部干扰
            localKeyCopy = transformedKey.copyOf()
        }

        try {
            // 1. 校验仅针对 KDBX 4.x 开放，且核对凭据会话身份未发生改变
            val currentCredHash = credentials.computeIdentityFingerprint()
            if (!MessageDigest.isEqual(credentialIdentityHash, currentCredHash)) {
                throw SecurityException("Credentials identity changed between encode and verify")
            }

            // 2. 通过统计流包装单一输入流，流式计量实际读入的完整候选字节数与 SHA-256
            val digest = MessageDigest.getInstance("SHA-256")
            val countingDigestStream = CountingDigestInputStream(input, digest)

            // 3. 调用与标准 Decoder 共用主体的内部解码器（强制校验 Header SHA-256、Header HMAC、Block Stream HMAC）
            val reopened = decodeWithPreverifiedKeyInternal(
                input = countingDigestStream,
                credentials = credentials,
                expectedRawHeaderBytes = expectedHeaderBytes,
                preverifiedTransformedKey = localKeyCopy,
                contentParser = contentParser,
                cipherProviders = cipherProviders,
                diagnostics = diagnostics
            )

            // 4. 确保流已读尽并严格比对候选文件完整长度与 SHA-256 身份，防止文件掉包或尾随脏字节
            countingDigestStream.consumeRemainingToEof()
            if (countingDigestStream.bytesRead != expectedArtifactLength ||
                !MessageDigest.isEqual(expectedArtifactSha256, digest.digest())
            ) {
                throw SecurityException("Candidate artifact byte identity or length mismatch")
            }

            synchronized(lock) {
                state = State.VERIFIED
                zeroizeInternal()
            }
            return reopened
        } catch (t: Throwable) {
            synchronized(lock) {
                state = State.CLOSED
                zeroizeInternal()
            }
            throw t
        } finally {
            localKeyCopy.fill(0)
        }
    }

    override fun close() {
        synchronized(lock) {
            state = State.CLOSED
            zeroizeInternal()
        }
    }

    private fun zeroizeInternal() {
        transformedKey.fill(0)
        credentialIdentityHash.fill(0)
    }

    internal companion object {
        internal fun create(
            headerBytes: ByteArray,
            credentialHash: ByteArray,
            artifactSha256: ByteArray,
            artifactLength: Long,
            transformedKey: ByteArray
        ): CandidateEncodingLease = CandidateEncodingLease(
            expectedHeaderBytes = headerBytes.copyOf(),
            credentialIdentityHash = credentialHash.copyOf(),
            expectedArtifactSha256 = artifactSha256.copyOf(),
            expectedArtifactLength = artifactLength,
            transformedKey = transformedKey.copyOf()
        )
    }
}

```

**关键防线说明**：

1. **先生成最终 Header，再派生一次 Key**：`encodeCandidate` 先调用一次 `regenerateVectors(random, cipherProviders)` 得到最终写入磁盘的 Header，基于该最终 Header 派生一次 `transformedKey` 并序列化写出，绝不在返回前二次重置向量。


2. **零删减的共用解码主体**：`decodeWithPreverifiedKeyInternal` 与标准 `Decoder.decode` 共用同一个内部函数，区别仅在于：标准路径调用 `KeyTransform.transformedKey(header, credentials)`，而租约路径先用 `MessageDigest.isEqual(rawHeaderBytes, expectedRawHeaderBytes)` 校验磁盘读回的原始 Header 字节完全一致，随后直接使用 `preverifiedTransformedKey` 计算 `MasterKey` 与 `HmacKey`，**所有 Header SHA-256、Header HMAC-SHA256、HmacBlockStream 完整性检查 100% 强制执行**。


3. **无秘密 Receipt 绑定**：在 `app` 侧校验通过后生成无秘密的 `CandidateVerificationReceipt(transactionId, baseRevision, candidateRevision, mode)`，并在 `beginIntent` 之前完成校验；进入 `NonCancellable` 替换前再次核对 `candidateRevision`，确保提交落盘的文件与通过校验的候选字节完全同一。



---

## 三、 解决 P1a 同库 Passkey 创建并绑定：单事务编排、恢复投影与 Activity 状态机

### 3.1 待解决的评估问题

* 现有流程先写一次 KDBX 创建 Passkey，再调 `bindPasskey` 写第二次 KDBX，且在 `PasskeyCreateActivity.kt:843` 使用 `runBlocking` 阻塞调用线程。


* `applyWriteProjection` 仅处理 `NONE / ENTRY_COUNT / DATABASE_METADATA`，若进程在 KDBX candidate durable 之后、Room 绑定关系更新之前死亡，缺乏专门的恢复元数据会导致关联断裂或诱导用户重复创建第二枚凭据。


* 修改密码条目时不能用 UI 层的旧 `PasswordEntry` 整行覆盖 KDBX 原生树，否则会冲掉未知字段、历史记录、OTP 或清空 `boundNoteId`。



### 3.2 结构化提交结果与原位字段级 Patch

在 `KeePassPasskeyCreateExecutor` 中实现 `createAndBindInSameDatabase`，在同一个 `executeWriteSession` 内基于最新加载的原生树做字段级 Patch：

```kotlin
internal suspend fun createAndBindInSameDatabase(
    request: PasskeyCreateAndBindRequest
): PasskeyCreationOutcome {
    // 1. 持锁前预检：验证目标库已解锁、可写、私钥材料就绪
    val precheckError = validateTargetAndKeyMaterial(request)
    if (precheckError != null) return PasskeyCreationOutcome.NotCommitted(precheckError)

    // 2. 先在受保护存储登记待提交密钥材料（若最终 NotCommitted 则安全回滚，若已 Durable 则绝不删除）
    registerPendingPasskeyMaterial(request.passkey)

    return try {
        val writeResult = keePassKdbxService.executeWriteSession(
            databaseId = request.databaseId,
            actionId = request.actionId,
            intentKind = WriteIntentKind.PASSKEY_CREATE_AND_BIND,
            recoveryDescriptor = WriteRecoveryDescriptor.PasskeyCreateBind(
                databaseId = request.databaseId,
                passkeyCredentialId = request.passkey.credentialId,
                passkeyNativeUuid = request.passkey.nativeUuid,
                targetPasswordRecordId = request.passwordRecordId,
                targetPasswordNativeUuid = request.expectedPasswordUuid
            )
        ) { sessionContext ->
            // 3. 在 writer session 锁内：从当前最新 KDBX 原生树查找目标密码 UUID 并检查 credentialId 冲突
            val currentDb = sessionContext.keePassDatabase
            ensureNoCredentialIdConflict(currentDb, request.passkey.credentialId)

            // 4. 仅 Patch 目标密码条目的 Passkey 绑定关联字段，完整保留未知字段、自定义字段、history、OTP、boundNoteId
            val mutatedDb = currentDb.insertPasskeyAndPatchPasswordBinding(
                newPasskey = request.passkey,
                targetPasswordUuid = request.expectedPasswordUuid
            )
            MutationPlan(updatedDatabase = mutatedDb)
        }

        when (writeResult) {
            is WriteSessionResult.Committed -> {
                // 5. KDBX 候选已 Durable，幂等应用 Room 关联投影并清理恢复账本
                val projectionApplied = runCatching {
                    applyPasskeyCreateBindProjectionIdempotent(request, writeResult.revision)
                }.isSuccess

                if (projectionApplied) {
                    PasskeyCreationOutcome.Ready(writeResult.transactionId, writeResult.revision)
                } else {
                    // KDBX 已持久化但投影未完成：绝不回滚私钥，交由恢复流程幂等重建投影
                    PasskeyCreationOutcome.CommittedNeedsRecovery(writeResult.transactionId)
                }
            }
            is WriteSessionResult.AbortedBeforeDurable -> {
                rollbackPendingPasskeyMaterial(request.passkey.credentialId)
                PasskeyCreationOutcome.NotCommitted(writeResult.cause)
            }
        }
    } catch (t: Throwable) {
        // 核对恢复账本：若底层已进入 durable 状态，按 CommittedNeedsRecovery 处理，严禁误删私钥
        if (writeRecoveryRepository.isTransactionCandidateDurable(request.actionId)) {
            PasskeyCreationOutcome.CommittedNeedsRecovery(request.actionId)
        } else {
            rollbackPendingPasskeyMaterial(request.passkey.credentialId)
            PasskeyCreationOutcome.NotCommitted(t)
        }
    }
}

```

### 3.3 崩溃恢复账本扩展与数据库递增迁移

* **不存秘密的恢复描述符**：在 `KeePassWriteRecovery` 中新增 `PASSKEY_CREATE_BIND` 恢复类型，仅在恢复表记录 `(transactionId, databaseId, passkeyCredentialId, passkeyNativeUuid, targetPasswordRecordId, targetPasswordNativeUuid)`，不写入私钥、密码或明文草稿。


* **合规的 Room Migration**：新增恢复列或表时，递增 Room `@Database(version = N + 1)` 并注册一段全新的幂等 `Migration(N, N + 1)`，绝不篡改已发布的旧 Migration，且完整保留既有实体与列。


* **恢复重放逻辑**：当应用重启或进入 `CommittedNeedsRecovery` 状态时，恢复协调器从已持久化的 KDBX candidate 中读取对应的 Passkey 原生条目与密码条目 UUID，幂等补齐 Room 中的 Passkey 记录与 `passwordRecordId` 绑定关系，随后将账本标记为已完成。



### 3.4 替代 `runBlocking` 的 `PasskeyCreateActivity` 状态机

移除 `PasskeyCreateActivity.kt:843` 的 `runBlocking`，使用与 Activity 重建解耦的状态机驱动 UI 与 Credential Provider 响应：

```kotlin
internal sealed interface PasskeyCreateUiState {
    object Editing : PasskeyCreateUiState
    object Authenticating : PasskeyCreateUiState
    object Preparing : PasskeyCreateUiState
    data class Saving(val actionId: String, val txId: String?) : PasskeyCreateUiState
    data class Persisted(val txId: String, val revision: KeePassSourceRevision) : PasskeyCreateUiState
    data class ProjectionReady(val txId: String) : PasskeyCreateUiState
    data class Responding(val txId: String) : PasskeyCreateUiState
    object Finished : PasskeyCreateUiState
    data class RecoveryRequired(val txId: String) : PasskeyCreateUiState
    data class FailedBeforeCommit(val error: Throwable) : PasskeyCreateUiState
    object CancelledBeforeCommit : PasskeyCreateUiState
}

```

* **防重放与取消边界**：进入 `Saving` 后立即锁定确认按钮（防止重复点击产生双份凭据）；用户在 `beginIntent` 之前取消可安全回退到 `CancelledBeforeCommit`；一旦进入 `NonCancellable` 提交临界区或返回 `CommittedNeedsRecovery`，即使 Activity 因旋转重建或 RP 响应失败，也不会重新生成第二枚密钥，而是通过 `actionId` 关联在途事务或直接触发幂等投影恢复。



---

## 四、 解决 P2 Fresh KDF 预计算问题：代际所有权状态机与锁库屏障协议

### 4.1 待解决的评估问题

* **借用与清零竞争**：若仅用 `AtomicBoolean`，写事务 `claim()` 拿到票据后，若恰逢锁库或 TTL 过期调用 `zeroize()`，写事务会读到被清零的密钥数组。


* **同步 JNI 不可中断**：协程取消无法中止正在 C 层运行的 `argon2_ctx`，迟到完成的结果若直接发布或引发并发释放会导致内存污染。


* **锁库越界风险**：不能仅靠递增 epoch 让正在运行的写事务偷偷越过锁库状态继续提交。



### 4.2 严格区分所有权的预计算管理器与状态机

通过同一个轻量级 `Mutex` 管理状态流转与密钥所有权转移，确保**一旦票据进入 `Claimed` 状态，只有借用该票据的写事务拥有清零权**；而 `invalidate()` 负责递增代际、撤销准入，写事务在提交前必须复核代际与未锁库状态：

```kotlin
internal class PreparedKeyLease internal constructor(
    val identity: PreparationIdentity,
    val generation: Long,
    private val freshSalt: ByteArray,
    private val transformedKey: ByteArray
) : AutoCloseable {
    private val lock = Any()
    private var consumedOrClosed = false

    /**
     * 仅由 Kotpass 内部 prepared 编码模块调用一次，取出 (freshSalt, transformedKey) 副本
     */
    internal fun consumeOnce(expectedIdentity: PreparationIdentity): Pair<ByteArray, ByteArray> {
        synchronized(lock) {
            check(!consumedOrClosed) { "PreparedKeyLease already consumed or closed" }
            check(identity == expectedIdentity) { "PreparationIdentity mismatch on consume" }
            consumedOrClosed = true
            val saltCopy = freshSalt.copyOf()
            val keyCopy = transformedKey.copyOf()
            zeroizeInternal()
            return saltCopy to keyCopy
        }
    }

    override fun close() {
        synchronized(lock) {
            consumedOrClosed = true
            zeroizeInternal()
        }
    }

    private fun zeroizeInternal() {
        freshSalt.fill(0)
        transformedKey.fill(0)
    }
}

internal class KeePassKdfPreparationManager(
    private val computeDispatcher: CoroutineDispatcher // 限制全局单并发预热，避免抢占前台带宽
) {
    private sealed interface SlotState {
        object Empty : SlotState
        data class Computing(val identity: PreparationIdentity, val generation: Long, val job: Job) : SlotState
        data class Discarding(val generation: Long, val job: Job) : SlotState
        data class Ready(
            val identity: PreparationIdentity,
            val generation: Long,
            val freshSalt: ByteArray,
            val transformedKey: ByteArray
        ) : SlotState
        data class Claimed(val identity: PreparationIdentity, val generation: Long) : SlotState
    }

    private val stateMutex = Mutex()
    private var currentGeneration: Long = 0L
    private var slot: SlotState = SlotState.Empty

    /**
     * 写事务非阻塞借用：若未就绪、正在计算或代际不匹配，立即返回 null，由写事务走原始现场派生路径
     */
    suspend fun claim(expectedIdentity: PreparationIdentity): PreparedKeyLease? = stateMutex.withLock {
        val current = slot
        if (current is SlotState.Ready && current.identity == expectedIdentity) {
            // 将密钥所有权转移给 PreparedKeyLease，槽位状态转为 Claimed（不再持有底层数组引用）
            val lease = PreparedKeyLease(
                identity = current.identity,
                generation = current.generation,
                freshSalt = current.freshSalt,
                transformedKey = current.transformedKey
            )
            slot = SlotState.Claimed(current.identity, current.generation)
            return lease
        }
        return null
    }

    /**
     * 锁库、凭据变更、缓存驱逐或低内存时调用：
     * 1. 若处于 Ready：立即在锁内清零并置为 Empty。
     * 2. 若处于 Computing：递增代际并转为 Discarding，等 JNI 自然返回后由计算协程自行清零丢弃。
     * 3. 若处于 Claimed：不跨线程擦除借用者正在使用的数组，而是递增代际；借用者在 finally 中自毁密钥，且提交前因代际失效被拦截。
     */
    suspend fun invalidate(databaseId: Long? = null) = stateMutex.withLock {
        val current = slot
        val matchesDb = databaseId == null || when (current) {
            is SlotState.Computing -> current.identity.databaseId == databaseId
            is SlotState.Ready -> current.identity.databaseId == databaseId
            is SlotState.Claimed -> current.identity.databaseId == databaseId
            else -> true
        }
        if (!matchesDb) return@withLock

        currentGeneration++
        when (current) {
            is SlotState.Ready -> {
                current.freshSalt.fill(0)
                current.transformedKey.fill(0)
                slot = SlotState.Empty
            }
            is SlotState.Computing -> {
                current.job.cancel() // 仅标记协程取消，不强杀 native 线程
                slot = SlotState.Discarding(current.generation, current.job)
            }
            is SlotState.Claimed -> {
                slot = SlotState.Empty
            }
            is SlotState.Discarding, SlotState.Empty -> Unit
        }
    }

    /**
     * JNI 计算完成后的安全归档：严格校验 generation，迟到结果立即清零丢弃
     */
    private suspend fun onComputationFinished(
        identity: PreparationIdentity,
        gen: Long,
        freshSalt: ByteArray,
        derivedKey: ByteArray?
    ) = stateMutex.withLock {
        val current = slot
        val isValidCompletion = derivedKey != null &&
            derivedKey.size == 32 &&
            gen == currentGeneration &&
            current is SlotState.Computing &&
            current.generation == gen &&
            current.identity == identity

        if (isValidCompletion) {
            slot = SlotState.Ready(identity, gen, freshSalt, derivedKey!!)
        } else {
            // 迟到结果（处于 Discarding 或代际已变）：立即 best-effort 清零，绝不发布
            freshSalt.fill(0)
            derivedKey?.fill(0)
            if (current is SlotState.Discarding && current.generation == gen) {
                slot = SlotState.Empty
            }
        }
    }
}

```

### 4.3 锁库（Lock Database）与在途写事务的生命周期协同协议

为了遵循设计文档第 7.2 节的锁顺序与锁库约束：

1. **固定锁序**：始终遵守 `writerMutationMutex -> preparationStateMutex` 的单向获取顺序，严禁在持有 `preparationStateMutex` 期间反向等待 `writerMutationMutex`。


2. **锁库屏障**：当触发数据库锁定（用户手动锁库或超时自动锁库）时：
* 第一步：立即将数据库会话状态置为 `LOCKING`（拒绝任何新的 `executeWriteSession` 准入，并调用 `kdfPreparationManager.invalidate(databaseId)` 撤销预热）。


* 第二步：对于尚未进入 `beginIntent`（`NonCancellable` 临界区）的在途写事务，在 `ensureActive` / 会话准入复核点检测到 `LOCKING` 后立即中止（并在 `finally` 中调用 `lease.close()` 清零借用的预计算密钥）。


* 第三步：对于已经进入 `NonCancellable` 替换临界区的写事务，等待其完成磁盘替换与恢复账本闭环，随后立即清除 `LoadedDatabase` 缓存及凭据材料，最终切换为 `LOCKED` 状态。





---

## 五、 实施与推进对齐

以上设计完全对齐评估文档确立的 **P0 → P1a → P1b → P2 → P3** 推进节奏与验收矩阵：

1. **当前第一步只落地 P0（可观测性 Span 与 `CodecDiagnostics`）与 P1a（同库 Passkey 创建并绑定单事务 + 恢复投影）**，这两项无需改变任何 KDF 校验安全保证即可消除冗余事务并拿到真机分阶段 P50/P95 实测证据。


2. **P1b（`CandidateEncodingLease`）** 包含完整的共模失效对比测试（注入错误 KDF 输出验证标准 Decoder 拒绝而同密钥 Reopen 通过的边界）与防篡改单测，待 P0 证实 `LOCAL_DOCUMENT_URI` 候选解码 KDF 确实是主要瓶颈且通过安全评审后再行启用。



请确认是否按照上述修正后的 **P0（`CodecDiagnostics` + `WriteSpan`）** 与 **P1a（`createAndBindInSameDatabase` + 恢复账本扩展）** 顺序开始第一批落地。
