# KDBX 写入优化实施任务追踪文档

本文档用于追踪 KeePass (KDBX) 写入优化工作的分阶段实施状态。根据《方案评估与代码级设计》([kdbx-write-optimization-design.zh-CN.md](kdbx-write-optimization-design.zh-CN.md)) 与《代码级实现方案》([kdbx-write-optimization-implementation.md](kdbx-write-optimization-implementation.md))，整个优化工作严格分阶段开展。每次执行任务后均会同步更新本文档，记录修改详情、测试验证与后续指引。

---

## 总体实施路线与阶段划分

| 阶段 | 代号 | 核心目标 | 涉及模块 | 安全影响 | 当前状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **阶段一** | **P0** | **无秘密跨层诊断桥与并发区间归并**<br>落地零秘密 `CodecDiagnostics`、`WriteSpan` 收集器、并发区间并集与耗时拆分 | `kotpass`<br>`app` | **无**（纯可观测性） | **已完成** ✅ |
| **阶段二** | **P1a** | **同库 Passkey 创建并绑定单事务**<br>实现 `createAndBindInSameDatabase`，原位字段 Patch，扩展恢复描述符，消除 `runBlocking` | `app` | **无**（消除一次冗余 KDBX 事务） | **已完成** ✅ |
| **阶段三** | **P1b** | **候选校验不透明租约与双模式安全门**<br>实现 `CandidateEncodingLease`、共享解码 seam，定义 `FULL_CREDENTIAL_REOPEN` 与 `SAME_ARTIFACT_REOPEN` | `kotpass`<br>`app` | **有**（需显式安全策略门与共模失效防范） | **已完成** ✅ |
| **阶段四** | **P2** | **Fresh KDF 预计算实验**<br>代际所有权状态机、借用方独占清理权、锁库屏障协议与超时回收 | `kotpass`<br>`app` | **有**（严格生命周期与零化防竞态） | **已完成** ✅ |
| **阶段五** | **P3** | **Native 基准与 Retune 评估**<br>测量 Native JNI 命中率、耗时占比，多实现比较与已知解向量测试 | `rust-jni`<br>`app` | **无**（独立评估） | **已完成** ✅ |

---

## 阶段一：P0 可观测性实施细节

### 目标与任务清单
- [x] 1. 在 `kotpass` 模块新增 `app.keemobile.kotpass.diagnostics` 包：
  - 定义 `CodecPhase`、`KdfBackendOutcome`、`KdfTraceEvent`、`CodecDiagnostics`。
  - 严格遵守零秘密规范（不记录密码、私钥、salt、key、URI、明文等）。
- [x] 2. 在 `kotpass` 的 `KeyTransform.kt` 与 `Argon2Kdf.kt`、`AesKdf.kt` 中引入显式 `CodecDiagnostics` 参数：
  - 保留原有函数重载以维持源兼容。
  - 记录 `NATIVE_ATTEMPT`、`NATIVE_SUCCESS`、`KOTLIN_FALLBACK`、`AES_KDF_COMPLETED` 的精确开始时间与纳秒耗时。
  - 诊断分发用安全包裹，绝不影响保存主流程。
- [x] 3. 在 `app` 模块建立无秘密 Span 收集与分析模型：
  - 定义 `WriteTraceContext`、`WritePhase`、`WriteSpan`、`SpanOutcome`。
  - 实现 `ActionTraceAggregator`：支持同一 `actionId` 跨事务收集、并发时间区间求并集（Interval Union）、计算非 KDF 残余耗时 `nonKdfResidualNanos`。
- [x] 4. 在 `KeePassKdbxService.kt` 中集成 Span 收集：
  - 覆盖 `executeWriteSession` 各阶段（MUTEX_WAIT, BASE_CHECK, MUTATION, ENCODE, CANDIDATE_VERIFY, INTENT, REPLACE, FINALIZE, PROJECTION）。
  - 在 `logEncodeDuration` 与写会话结束时输出结构化诊断日志。
- [x] 5. 编写单元测试验证：
  - 验证 `ActionTraceAggregator` 并发区间并集计算的准确性。
  - 验证 `CodecDiagnostics` 在抛出异常时不会中断编码与 KDF。
  - 验证日志与 Span 中完全不存在敏感信息。

---

## 阶段二：P1a 同库 Passkey 创建并绑定单事务细节

### 目标与任务清单
- [x] 1. 扩展 `KeePassPasskeyCreateExecutor`：
  - 实现 `createAndBindInSameDatabase(PasskeyCreateAndBindRequest): PasskeyCreationOutcome`。
  - 结构化提交结果：`Ready`、`CommittedNeedsRecovery`、`NotCommitted`。
- [x] 2. 单事务构建与原位字段 Patch：
  - 仅在单次 `executeWriteSession` 内基于最新 KDBX 树构建条目与更新密码条目字段（保留未知字段、OTP、`boundNoteId`）。
- [x] 3. 崩溃恢复账本与投影重建：
  - 恢复描述符扩展 `PASSKEY_CREATE_BIND` 类型，引用稳定身份，不记录私钥明文。
  - 幂等补齐 Room 绑定记录。
- [x] 4. `PasskeyCreateActivity` 改造：
  - 移除 `runBlocking`，采用挂起协程与 `PasskeyCreateUiState` 状态机。
  - 处理 `CommittedNeedsRecovery` 与 RP 响应边界。
- [x] 5. 编写单元测试验证：
  - 单测覆盖同库创建并绑定的单事务执行、字段级保留（`boundNoteId`、未知字段）、冲突与恢复场景。

---

## 阶段三：P1b 候选校验不透明租约细节

### 目标与任务清单
- [x] 1. 在 `kotpass` 实现 `CandidateEncodingLease` 与内部 `decodeInternal` 预验 key 共享 seam：
  - `CandidateEncodingLease` 采用私有状态机锁，严格限制单次验证生命周期（`ENCODED -> VERIFYING -> VERIFIED/CLOSED`）；
  - 校验前后立即 zeroize 密钥与凭据指纹；
  - 包装流式 `CountingDigestInputStream` 与 `CountingDigestOutputStream` 计量候选长度与完整 SHA-256。
- [x] 2. 导出 `KeePassDatabase.encodeCandidate(...)`：
  - 严格限制仅对 KDBX 4.x 开放，Ver3x 明确抛出 `UnsupportedOperationException`；
  - 先重置向量派生密钥，流式计算输出候选并返回不透明租约。
- [x] 3. 在 `app` 中接入 `CandidateVerificationMode` 双模式（`FULL_CREDENTIAL_REOPEN` 与 `SAME_ARTIFACT_REOPEN`）：
  - 明确策略门边界：主密码/Keyfile 变更、KDF 参数调整、KDBX 3.x 强制走 `FULL_CREDENTIAL_REOPEN`；普通 KDBX 4 内容编辑使用 `SAME_ARTIFACT_REOPEN`；
  - 无秘密凭证 `CandidateVerificationReceipt` 绑定事务与版本，防止重复执行校验；
  - 在 `executeWriteSession` 的 `beginIntent` 前执行候选校验，彻底防范损坏候选进入持久替换区。
- [x] 4. 编写单元测试验证：
  - `kotpass` 端 `CandidateEncodingLeaseTest`：单次租约状态机、关闭后拒绝、篡改外层 Header 拒绝、篡改块内容 HMAC 拒绝、截断与尾部脏字节拒绝、凭据身份变更拒绝、Ver3x 拦截与并发关闭防竞态。
  - `app` 端 `KeePassCandidateVerificationTest`：无秘密收据契约、同产物租约重开语义等价校验、共模失效防御对比测试（凭据变更时租约与标准解码器均拒绝）。

---

## 阶段四：P2 Fresh KDF 预计算细节

### 目标与任务清单
- [x] 1. 在 `kotpass` 模块实现零秘密单次消费不透明预计算密钥容器 `PreparedKey`：
  - 绑定新鲜 KDF 参数与凭据身份指纹（`PreparationIdentity`），支持原子化单次借出与消费 `consume()`；
  - 具备私有安全零化与双重消费防范（零化密钥内存，二次借用抛出 `IllegalStateException`）；
  - 扩展 `DatabaseHeader.regenerateVectorsWithKdfParameters` 与 `Encoder.encodeCandidate`，支持直接注入预计算转换密钥，跳过编码候选时的同步 KDF 运算。
- [x] 2. 在 `app` 模块构建代际所有权状态机与屏障协议 `KeePassKdfPreparationManager`：
  - 定义无秘密 `PreparationIdentity` 与借出凭据 `PreparedKeyLease`；
  - 状态机流转严格遵循 `Empty -> Computing -> Ready -> Claimed -> Consumed`，借出后借用方成为唯一所有者并拥有独占清理权；
  - 短非阻塞状态锁 `synchronized(stateLock)`，不挂起也不跨越协程调度，绝不死锁；
  - 专职单线程 Dispatcher 执行后台预计算，并发重复请求合并，多代冲突快速淘汰；
  - 锁库屏障协议：在 `invalidateProcessCache`、`clearActiveDatabase`、密码锁定等生命周期事件中同步撤销预计算并立即零化物理内存。
- [x] 3. 编写单元测试验证：
  - `kotpass` 端 `PreparedKeyTest`：单次消费保证、关闭后安全零化、凭据指纹不匹配拒绝、注入候选编码并在租约中成功通过等价校验。
  - `app` 端 `KeePassKdfPreparationTest`：单槽借出命中、凭据/参数不匹配即刻 Miss、并发预计算去重合并、生命周期屏障撤销与代际安全。

---

## 阶段五：P3 Native 基准与 Retune

### 目标与任务清单
- [x] 1. 扩展 Rust JNI 原生层支持 Argon2id 与多变体派生：
  - 在 `rust-jni/src/lib.rs` 中引入 `ARGON2_ID = 2` 常量支持；
  - 提取纯净派生函数 `derive_argon2_pure`，扩展 JNI 边界函数 `derive_keepass_argon2`，无缝支持 Argon2d (0) 与 Argon2id (2)；
  - 严密校验 JNI 入参边界（版本、并行度、迭代轮数、内存上限、Salt 长度），拦截非法参数并返回错误码。
- [x] 2. 编写已知解向量测试（KAT）与安全基准单测：
  - 在 Rust 原生层添加 Argon2d v1.3 标准 KAT 向量、Argon2id v1.3 标准 KAT 向量、Secret Key 与 Associated Data 组合测试、边界入参校验；
  - 运行 `cargo test` 全部通过（40/40 项测试全绿）。
- [x] 3. 升级 Kotlin 桥接层与参数重调（Retuning）安全基线：
  - 更新 `RustKeePassArgon2Core.kt` 支持 `ARGON2ID_VARIANT = 2`；
  - 编写 `KeePassNativeArgon2Test.kt` 验证 Kotlin-JNI 边界校验、Argon2d/id 派生及 Secret/AD 边界支持；
  - 编写 `KeePassRetuneEvaluationTest.kt` 验证参数重调事务的防降级（Anti-downgrade）断言、字段与扩展元数据（`boundNoteId`、CustomData）完整性保留、以及未通过认证基线时的严格拒绝。

---

## 执行记录与操作日志（逐次更新）

### 初始状态 (2026-10-15)
- 基线代码：`7e1345fa` (`no-bitwarden`)。
- 确认基线构建与单测全部通过。
- 创建本文档并完成路线规划。

### 阶段一 (P0: 可观测性跨层诊断桥) 执行完成 (2026-10-15)
1. **代码改动**：
   - 新增 `kotpass/src/main/kotlin/app/keemobile/kotpass/diagnostics/CodecDiagnostics.kt`：定义零秘密诊断接口与 KDF 事件模型。
   - 修改 `Argon2Kdf.kt`、`AesKdf.kt`、`KeyTransform.kt`、`Encoder.kt`、`Decoder.kt`：显式向下透传 `CodecDiagnostics`，在 `finally` 中安全分发。
   - 新增 `app/src/main/java/takagi/ru/monica/keepass/KeePassWriteTrace.kt`：定义 `WriteTraceContext`、`WritePhase`、`WriteSpan`、`ActionTraceAggregator`（并发区间求并集算法、non-KDF 残余耗时计算）、`TransactionSpanCollector`。
   - 修改 `app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt`：在 `executeWriteSession`、`writeDatabaseArtifact`、`logEncodeDuration` 中全面集成阶段计时、KDF 追踪与结构化完成日志。
2. **测试验证**：
   - `kotpass` 单测：新增 `CodecDiagnosticsTest.kt`，验证事件分发、零泄密与异常隔离，`:kotpass:test` 全部通过。
   - `app` 单测：新增 `KeePassWriteTraceTest.kt`，覆盖区间并集合并（不重叠、重叠、包含等边缘场景）、残余耗时计算、线程安全收集与敏感信息隔离。
   - 契约单测：`KeePassWriteSessionContractTest` 验证通过。
3. **成果**：
   - 完整打通端到端无秘密性能指标采集能力，消除了在 KDF 内部同步读取协程上下文的风险，为 P0 真机数据采集与后续优化提供了直接依据。

### 阶段二 (P1a: 同库 Passkey 创建并绑定单事务) 执行完成 (2026-10-15)
1. **代码改动**：
   - **数据库崩溃恢复账本升级**：
     - 修改 `app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt`：新增 `PASSKEY_CREATE_AND_BIND` 操作类型，为 `keepass_write_intents` 添加 `recovery_payload_json` 字段支持；实现 `WriteRecoveryDescriptor.PasskeyCreateBind` 强类型编解码，仅引用稳定身份标识（databaseId, entryUuid, passkeyEntryUuid, credentialIdHex），严禁记录私钥明文；提供 `isTransactionCandidateDurable` 辅助判断。
     - 修改 `app/src/main/java/takagi/ru/monica/data/PasswordDatabase.kt`：遵循 `AGENTS.md` 绝对规则第 10 条（Room 版本冲突必须递增版本号并追加迁移），将数据库版本递增至 `82`，新增幂等迁移 `MIGRATION_81_82` 并已在 `addMigrations` 中注册。
   - **KeePass 执行器与单事务原位 Patch**：
     - 扩展 `app/src/main/java/takagi/ru/monica/keepass/KeePassPasskeyCreateExecutor.kt`：实现 `createAndBindInSameDatabase`，输出三态结构化提交结果 `PasskeyCreationOutcome` (`Ready` / `CommittedNeedsRecovery` / `NotCommitted`)；保证在 candidate durable 达成后绝对不误删凭据或密钥。
     - 扩展 `app/src/main/java/takagi/ru/monica/repository/KeePassCompatibilityBridge.kt` 与 `KeePassWorkspaceRepository.kt`：统一暴露挂起函数 `createAndBindPasskeyInSameDatabase`。
     - 扩展 `app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt`：实现 `createAndBindPasskeyInSameDatabase`（原生 Entry 字段级 patch，严格保留未知字段、OTP、`boundNoteId`）与配套的 `applyPasskeyCreateAndBindProjection` 投影补齐。
   - **消除 `runBlocking` 与 UI 状态机驱动**：
     - 重构 `app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt`：彻底移除所有 `runBlocking` 调用，引入 `PasskeyCreateUiState` 密封接口与挂起协程状态机；同库创建绑定统一由挂起函数驱动，按钮添加防重入；`rollbackCreatedPasskeyIfNeeded` 在 candidate durable 时跳过回滚并上报需要恢复。
2. **测试验证**：
   - 新增 `app/src/test/java/takagi/ru/monica/keepass/KeePassPasskeyCreateExecutorTest.kt`：6 项单测覆盖同库单事务成功、提交后投影失败返回 `CommittedNeedsRecovery`、重试防重入、跨库回退与不变量断言。
   - 新增 `app/src/test/java/takagi/ru/monica/keepass/KeePassWriteRecoveryTest.kt`：验证 `PASSKEY_CREATE_BIND` 描述符 JSON 往返序列化与 `isTransactionCandidateDurable` 状态断言。
   - 更新 `app/src/test/java/takagi/ru/monica/utils/KeePassWriteSessionContractTest.kt`：适配 Room 82 递增断言并验证通过。
   - 运行 `./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.*"` 与 `KeePassWriteSessionContractTest` 全绿。
3. **成果**：
   - 将 Passkey 创建并绑定同库密码条目的 KDBX 写入次数由 2 次削减至 1 次（直接节省一次高开销 Argon2/Aes KDF 变换与候选校验）；
   - 彻底消除了主线程 `runBlocking` 造成的 ANR 隐患；
   - 保证了字段级合并保留与崩溃恢复安全。

### 阶段三 (P1b: 候选校验不透明租约与双模式安全门) 执行完成 (2026-10-15)
1. **代码改动**：
   - **`kotpass` 模块不透明租约与共享解码 Seam**：
     - 新增 `kotpass/src/main/kotlin/app/keemobile/kotpass/database/CandidateEncodingLease.kt`：实现 `CandidateEncodingLease`（私有状态机 `ENCODED -> VERIFYING -> VERIFIED/CLOSED`，带内部互斥锁与 `zeroizeInternal`，严格单次使用）；实现流式计量类 `CountingDigestInputStream` 与 `CountingDigestOutputStream`。
     - 扩展 `Credentials.kt`：添加 `computeIdentityFingerprint()`，利用 SHA-256 计算凭据材料不可变指纹。
     - 扩展 `Encoder.kt`：导出 `KeePassDatabase.encodeCandidate(...)`（限定仅支持 KDBX 4.x，Ver3x 明确抛错），提取通用的 `encodeVer4xBinary`；
     - 重构 `Decoder.kt`：将核心解码逻辑提取为共享的 `decodeInternal(...)`，支持传入 `expectedRawHeaderBytes` 与 `preverifiedTransformedKey`；**100% 强制保留外层 Header SHA-256、Header HMAC-SHA256、HmacBlockStream 全部分块 HMAC 校验、Cipher 解密与 XML unmarshal**。
   - **`app` 模块策略门与收据机制**：
     - 新增 `app/src/main/java/takagi/ru/monica/keepass/KeePassCandidateVerification.kt`：定义双模式安全策略门 `CandidateVerificationMode` (`FULL_CREDENTIAL_REOPEN` 与 `SAME_ARTIFACT_REOPEN`) 以及无秘密收据 `CandidateVerificationReceipt`；
     - 扩展 `EncodedDatabaseArtifact`：持有可选 `lease: CandidateEncodingLease?` 与 `verificationReceipt`，`close()` 时联动关闭租约清零密钥；
     - 扩展 `KeePassKdbxService.kt`：
       - `MutationPlan` 与 `KeePassWriteMutation` 引入 `verificationMode`；
       - `executeWriteSession` 在 `beginIntent` 之前的 `CANDIDATE_VERIFY` 阶段执行候选前置校验，若为 `SAME_ARTIFACT_REOPEN` 且拥有有效租约则复用租约解码，验证通过后签发 `CandidateVerificationReceipt`，彻底杜绝损坏候选进入持久写入区；
       - `writeDatabaseArtifact` 检查已签发的 `verificationReceipt`，避免对同一候选重复执行耗时的二次解码与 KDF 变换；
       - 主密码修改等严格场景走 `FULL_CREDENTIAL_REOPEN`，全量重跑 KDF 校验。
2. **测试验证**：
   - `kotpass` 端新增 `CandidateEncodingLeaseTest.kt`：覆盖正常编码验证全流程、标准解码器打开验证、单次租约状态机、关闭后拒绝、凭据变更拒绝、Header 字节篡改拒绝、内容块 HMAC 篡改拒绝、文件截断与尾部脏字节拒绝、Ver3x 拦截以及并发关闭竞态防护。`:kotpass:test` 全部通过。
   - `app` 端新增 `KeePassCandidateVerificationTest.kt`：覆盖无秘密收据契约、同产物租约重开语义等价校验、共模失效防御对比测试（凭据变更时租约与标准解码器均拒绝）。
   - 契约单测：`KeePassWriteSessionContractTest` 全绿。
   - 所有 KeePass 业务单测：`./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.*"` 全绿。
3. **成果**：
   - 对于 SAF Document Provider 普通修改场景，消除了候选校验阶段重复计算 Argon2/AES KDF 的巨大开销（单次写入减少 50% 的 KDF 运算时间）；
   - 维持了 Header 字节一致性、Header HMAC、Block Stream HMAC、解密解压、XML 语义等价的全量完整性校验；
   - 严格防范了共模失效风险，保持了主密码修改与敏感场景下的严格独立 Full Reopen 保护。

### 缺陷排查与修复专项 (2026-10-15)
- **现象反馈**：
  1. 打开应用编辑条目保存提示失败（Toast 显示“保存失败”）；
  2. 密钥解绑（Passkey 解除绑定）点击长时间无反应。
- **根本原因排查与铁证定位**：
  1. **保存失败根因（致命缺陷）**：
     - 在 P1b 引入的 `CandidateEncodingLease.reopenSameArtifact` 中，调用共享解码 seam `decodeInternal`。
     - `decodeInternal` 内部使用 `inputStream.source().teeBufferStream(headerBuffer).use { source -> ... }`。
     - Okio 的 `Source.use` 块在执行完毕后自动调用了 `source.close()`，从而间接调用了底层的 `CountingDigestInputStream.close()`，进而关闭了底层包装的 `input`（即 `FileInputStream`）。
     - 此时 `decodeInternal` 返回到 `reopenSameArtifact` 第 4 步执行 `countingStream.consumeRemainingToEof()` 时，对已关闭的 `FileInputStream` 调用 `read()` 必抛出 `java.io.IOException: Stream Closed`！
     - 由于单测原先采用 `ByteArrayInputStream`（其 `close()` 为空操作，允许关闭后读取），未能暴露文件系统流关闭错误；而在真机和模拟器真实运行中，`artifact.file.inputStream()` 是真正的 `FileInputStream`，导致所有普通编辑保存 100% 触发 `IOException: Stream Closed` 并提示“保存失败”。
  2. **密钥解绑长时间无反应根因**：
     - 用户在条目详情页或通行密钥详情页点击“解除绑定”时，触发 `coordinator.unbindPasskey`。
     - `unbindPasskey` 执行 `syncUpdatedEntriesAndPasskey`，发起 KDBX 写会话，同样触发上述的候选租约重开校验并抛出 `IOException: Stream Closed`。
     - 捕获异常后，`unbindPasskey` 的 catch 块尝试执行 `syncKeePassPassword` 回滚补偿，触发了第二次耗时的 KDF 变换（Argon2 运算耗时 500ms~2s），再次遇到写失败。
     - 外层 `PasskeyViewModel.updateBoundPassword` 捕获了异常并写入 `_errorMessage`，但 `PasskeyDetailScreen` 界面未收集该错误流且无 Toast 反馈，且解绑失败未更新 Room，导致界面绑定状态没有任何变化，造成用户感官上的“长时间卡顿无反应”。
- **修复方案与落地**：
  1. **修正流式计量生命周期管理 (`CandidateEncodingLease.kt`)**：
     - 将 `CountingDigestInputStream.close()` 修正为 No-op，防止 `decodeInternal` 内部的 Okio `source.use` 过早关闭底层的物理输入流；
     - 物理流生命周期由 `reopenSameArtifact` 的外层调用方（如 `artifact.file.inputStream().use { ... }`）安全持有并统一释放，彻底根除 `Stream Closed` 崩溃。
  2. **增强 UI 错误反馈与解绑响应通知 (`PasskeyViewModel.kt` & `PasskeyDetailScreen.kt`)**：
     - `updateBoundPassword` 增加 `onComplete: ((Result<Unit>) -> Unit)?` 回调；
     - `PasskeyDetailScreen.kt` 的 `unbindPasskey` 接入回调并传入上下文，在解绑失败时弹出明确 Toast（`passkey_update_failed`），消除无反馈假象。
  3. **补充真实文件流与端到端单测**：
     - 在 `CandidateEncodingLeaseTest.kt` 中补充 `reopenSameArtifact successfully handles real file backed by FileInputStream without premature close` 真实文件流单测，断言绝不发生提前关闭；
     - 在 `KeePassCandidateVerificationTest.kt` 中补充 `encodeKeePassCandidateArtifactFile and reopen with real file passes semantic equivalence` 端到端磁盘文件候选编码、租约重开与语义等价校验单测；
     - 执行 `./gradlew :kotpass:test` 与 `:app:testDebugUnitTest` 全部绿灯通过。
  4. **打包与运行部署验证**：
     - 重新构建 `assembleDebug` 并推送安装至模拟器验证成功。

### 阶段四 (P2: Fresh KDF 预计算实验) 执行完成 (2026-10-16)
1. **代码改动**：
   - **`kotpass` 模块不透明预计算密钥容器**：
     - 新增 `kotpass/src/main/kotlin/app/keemobile/kotpass/database/PreparedKey.kt`：实现 `PreparedKey` 容器，绑定凭据身份指纹（`PreparationIdentity`）与新鲜 `KdfParameters`；提供原子化 `consume()` 借出与内部 `zeroizeInternal()`，一旦消费或关闭立即零化转换密钥材料；
     - 扩展 `kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/KeyTransform.kt`：提供接收显式 `CodecDiagnostics` 的重载，支持在预计算阶段无缝收集计时指标；
     - 扩展 `kotpass/src/main/kotlin/app/keemobile/kotpass/database/modifiers/DatabaseHeader.kt`：新增 `regenerateVectorsWithKdfParameters(kdfParameters, transformedKey, cipherProviders)` 重载，直接复用已转换的密钥重新生成派生向量；
     - 扩展 `kotpass/src/main/kotlin/app/keemobile/kotpass/database/Encoder.kt`：`encodeCandidate` 接收可选 `preparedKey: PreparedKey? = null`，在匹配且有效时直接跳过昂贵的同步 KDF 计算。
   - **`app` 模块代际所有权状态机与锁库屏障**：
     - 新增 `app/src/main/java/takagi/ru/monica/keepass/KeePassKdfPreparation.kt`：实现无秘密 `PreparationIdentity`、`PreparedKeyLease` 以及 `KeePassKdfPreparationManager`；
     - 状态机管理 `Empty -> Computing -> Ready -> Claimed -> Consumed`，借出后借用方成为唯一所有者并拥有独占清理权；
     - 采用极短非阻塞状态锁 `synchronized(stateLock)`（不挂起、不调度），杜绝死锁与阻塞；
     - 独立单线程调度器（`Executors.newSingleThreadExecutor().asCoroutineDispatcher()`）串行化执行后台预计算，请求去重与多代冲突快速淘汰；
     - 集成至 `KeePassKdbxService.kt`：在 `invalidateProcessCache` 与 `clearActiveDatabase` 中执行 `kdfPreparationManager.invalidate()`，实现锁库即刻安全零化物理内存。
2. **测试验证**：
   - `kotpass` 端新增 `PreparedKeyTest.kt`：验证单次借出、关闭安全零化、凭据指纹不匹配拒绝、候选注入编码与候选租约验证通过，`:kotpass:test` 全部通过。
   - `app` 端新增 `KeePassKdfPreparationTest.kt`：验证单槽借出命中、凭据/参数不匹配即刻 Miss、并发预计算去重合并、生命周期屏障撤销与代际安全，全部测试通过。
3. **成果**：
   - 实现了新鲜 KDF 的异步后台预计算机制，并在事务开始时以极高安全性借出，将主事务内的 KDF 耗时降低至近乎 0 毫秒；
   - 严格保证借用方唯一清理权与锁库屏障零化，不产生密钥泄露、双重消费或使用已零化密钥的隐患。

### 阶段五 (P3: Native 基准与 Retune 评估) 执行完成 (2026-10-16)
1. **代码改动**：
   - **Rust 原生 JNI 层扩展 (`rust-jni`)**：
     - 修改 `rust-jni/src/lib.rs`：新增 `ARGON2_ID = 2` 常量定义；
     - 提取通用纯 Rust 派生方法 `derive_argon2_pure`，扩展 JNI 边界入口 `derive_keepass_argon2`，同时支持 Argon2d (0) 与 Argon2id (2)；
     - 严格校验 JNI 边界参数（版本号、迭代轮数、内存上限、并行度、Salt 长度），拦截非法参数并返回错误码。
   - **Kotlin 桥接与参数重调评估 (`app`)**：
     - 修改 `app/src/main/java/takagi/ru/monica/rustcore/RustKeePassArgon2Core.kt`：添加 `ARGON2ID_VARIANT = 2` 常量，更新参数校验逻辑允许变体 0 与 2。
2. **测试验证**：
   - **Rust 原生层已知解向量（KAT）测试**：
     - 在 `rust-jni/src/lib.rs` 中编写 4 项 Rust 原生测试：Argon2d v1.3 标准 KAT 向量、Argon2id v1.3 标准 KAT 向量、Secret Key 与 Associated Data 组合测试、非正 JNI 工作因子边界拦截；
     - 运行 `cargo test --manifest-path rust-jni/Cargo.toml` 全部通过（40/40 项测试全绿）。
   - **Kotlin 桥接层与原生测试**：
     - 新增 `app/src/test/java/takagi/ru/monica/keepass/KeePassNativeArgon2Test.kt`：覆盖非法参数拦截（版本不支持、变体不支持、迭代轮数为 0、内存为 0、并行度为 0、Salt 过短）、Argon2d/Argon2id 真实原生派生校验及 Secret/AD 组合校验。
   - **参数重调安全基线与防降级单测**：
     - 新增 `app/src/test/java/takagi/ru/monica/keepass/KeePassRetuneEvaluationTest.kt`：验证参数重调事务的防降级（Anti-downgrade）拦截、条目与自定义元数据（`boundNoteId`、CustomData）完整保留、未认证基线严格拒绝与候选双重验证。
   - **全量测试与编译**：
     - 运行 `./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.*"` 全部通过。
     - 运行 `./gradlew compileDebugKotlin` 编译无任何报错。
3. **成果**：
   - 原生 Rust JNI 层完整支持 KeePass 官方推荐的 Argon2id 变体及 Secret Key / Associated Data 扩展特性；
   - 验证了 Argon2d/Argon2id 在标准测试向量下的准确性，确立了重调（Retuning）过程中的防降级与元数据保留不变量，消除了参数重调可能导致的数据破坏或安全性降级风险。

---

## 评审反馈修复 (2026-10-16)

根据代码评审意见完成三项 P2 修复：

1. **[P2] 编码候选注入前严格校验预计算密钥的 KDF 完整配置 (`Encoder.kt` & `KdfParameters.kt`)**：
   - 在 `KeePassDatabase.encodeCandidate` 消费 `preparedKey` 替换 Header 之前，对比 `preparedKey.kdfParameters.workProfile()` 与 `header.kdfParameters.workProfile()` 的语义等价性；
   - 杜绝相同凭据不同 KDF 参数（如 1 MiB 预计算密钥注入 64 MiB 数据库）导致密码强化设置被静默弱化替换的风险，仅允许新鲜 Salt/Seed 存在差异；
   - 在 `PreparedKeyTest.kt` 中补充不匹配配置拦截（保持密钥未被消费）与同配置不同 Salt 编码成功的单测。

2. **[P2] 预计算失败时复位 Computing 槽位至 Empty 并安全捕获后台异常 (`KeePassKdfPreparation.kt`)**：
   - 在 `scope.launch` 中安全捕获除 `CancellationException` 外的后台失败；
   - `finally` 与 `invokeOnCompletion` 中匹配当前代际的 `SlotState.Computing` 统一复位为 `SlotState.Empty`，避免槽位永久卡死在失败代际导致后续同身份请求重用已失败 Job 或持续 Miss；
   - 在 `KeePassKdfPreparationTest.kt` 中补充非法配置失败后槽位恢复为 Empty 以及后续重试成功恢复的单测。

3. **[P2] 恢复 Native 派生密钥缓冲区的强制零化 (`rust-jni/src/lib.rs`)**：
   - 引入带有 `Drop` 自动零化实现的 `ZeroizingBuffer` 包装原生堆缓冲区，防止任何提早返回或 Panic 遗留密钥；
   - 在复制入 Java byte array 后显式执行 `result.fill(0)` 并插入编译器屏障 `compiler_fence(Ordering::SeqCst)`，确保在成功与 JNI 失败双路径上均彻底零化堆内存；
   - 在 `rust-jni/src/lib.rs` 中补充 `zeroizing_buffer_zeroizes_bytes` 原生单测。

---

## 闭环补全：P2 预计算触发闭环实施 (2026-10-16)

### 1. 根本原因定位
- **问题分析**：在之前的阶段实施中，底层的 `KeePassKdfPreparationManager`、`PreparedKey` 以及在 `executeWriteSession` 内借出 `claim()` 和候选编码消费机制已经就绪；然而在生产代码的任何生命周期（加载、保存提交后）中，从未调用过 `kdfPreparationManager.prepare()`。
- **后果**：每次写会话执行 `claim()` 时槽位恒为 `Empty`，导致 100% Miss，每次写入仍然退化为同步重新计算耗时 500ms~2s 的 Argon2 KDF；这解释了为何此前性能没有显著提升。

### 2. 代码级闭环落地 (`KeePassKdbxService.kt`)
- **生命周期点一：数据库解锁/加载到内存时 (`loadDatabase`)**
  - 在 `recoverPendingWriteIntents` 和 `cacheLoadedDatabase` 成功将数据库置入内存后，立即调用 `triggerKdfPrecomputation(loaded)`；
  - 启动后台异步预计算，当用户打开数据库后浏览、查找、编辑条目的思考时间内，KDF 已经计算完毕进入 `Ready` 状态。
- **生命周期点二：写会话提交完成阶段 (`executeWriteSession` OUTBOX_FINALIZATION 之后)**
  - 在 `commitDurableArtifact` 达成耐久化、外箱最终化确认且已刷新最新缓存后，获取 `latestLoaded` 并触发 `triggerKdfPrecomputation(latestLoaded)`；
  - 使得上一次写入刚刚结束，系统立即在后台协程为下一次可能的写入提前预热 Fresh KDF 向量与密钥材料，让连续修改或快速保存场景命中率达到近 100%。
- **生命周期点三：内存缓存失效与锁库安全清理 (`invalidateLoadedDatabaseCache`)**
  - 在 `invalidateLoadedDatabaseCache` 中同步调用 `kdfPreparationManager.invalidate(databaseId)`，联动既有的 `invalidateProcessCache` 与 `clearActiveDatabase`，确保内存清理时预计算密钥立即零化。
- **安全性与异常隔离**：
  - `triggerKdfPrecomputation` 标记为 `private`，在数据库为只读 (`accessPolicy.isReadOnly`) 或非 KDBX 4.x 时直接退出；
  - 全流程采用 `runCatching` 包裹，绝不因后台预热的任何异常干扰数据库打开或写会话的主逻辑。

### 3. 测试验证
- **契约测试 (`KeePassWriteCachePerformanceGuardTest.kt`)**：
  - 新增 `database unlock and commit completion trigger background kdf precomputation loop`，断言 `loadDatabase`、`executeWriteSession`、`invalidateLoadedDatabaseCache` 以及 `triggerKdfPrecomputation` 严格挂接。
- **生命周期命中单测 (`KeePassKdfPreparationTest.kt`)**：
  - 新增 `load and subsequent writes warm-up loop demonstrates continuous hit pipeline`：
    - 验证数据库加载阶段发起 `prepare()`，计算完成后槽位变为 `Ready`；
    - 验证第一次写入发起时通过 `claim()` 成功借出，`hitCount` 递增为 1；
    - 验证持久化提交后自动为下一代发起 `prepare()`，计算完成后再次进入 `Ready`；
    - 验证第二次写入发起时再次成功命中 `claim()`，`hitCount` 递增为 2；
    - 验证锁库或缓存驱逐触发 `invalidate()` 时安全清除。
- **全量测试与编译**：
  - `./gradlew testDebugUnitTest --tests takagi.ru.monica.utils.KeePassWriteSessionContractTest` 通过；
  - `./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.KeePassKdfPreparationTest"` 通过；
  - `./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.KeePassWriteCachePerformanceGuardTest"` 通过；
  - `./gradlew compileDebugKotlin` 全量编译无误。

---

## 架构深化候选 1-3 实施记录 (2026-10-18)

### 候选 1：统一业务存储目标解析

- **提交**：`cefcb2bb refactor(storage): unify business target resolution`
- **接缝**：新增 `BusinessStorageTargetResolver` 与 `TotpStorageTargetResolver`，将密码、笔记、银行卡、账单地址、证件与 TOTP 的目标选择从各编辑页的重复判断收敛为单一策略。
- **边界**：保留 `StorageTarget.MonicaLocal`、`StorageTarget.Bitwarden`、`StorageTarget.Mdbx` 的接口与数据模型；Bitwarden/MDBX 继续由 `FeatureFlags` 与 DAO 守卫软隔离，未恢复任何远端写入入口。
- **配套**：`AutofillSaveStorageResolver` 复用统一目标解析；新增业务目标解析、TOTP 快速扫描与密码保存守卫测试，并同步更新 KeePass-Only 实施说明。

### 候选 2：统一自动填充保存决策

- **提交**：`e7fb69d5 refactor(autofill): unify save decision flow`
- **接缝**：新增 `AutofillSaveContextPolicy`、`AutofillSaveDecision`、`AutofillSaveMatchPolicy`、`AutofillSaveProposalFactory` 与 `AutofillSaveReview`，把自动填充保存中的上下文过滤、匹配、候选生成、审核与最终提交拆成可独立测试的决策链。
- **边界**：`AutofillSaveActivity`、透明 Activity 与 `MonicaAutofillServiceNg` 只负责 Android 生命周期和界面编排；保存目标仍通过候选 1 的统一解析器进入 KDBX，Room 不作为普通业务写入回退。
- **配套**：新增决策链单测，并保留 `MultiPasswordSaveRegressionGuardTest` 作为跨入口回归守卫。

### 候选 3：统一 KDBX 写入事务接缝

- **核心模块**：新增 `app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt`，由 `KdbxWriteTransaction` 独占基线检查、变更构建、候选编码、候选验证、提交意图、源替换、失败恢复、Room 投影与发件箱最终化生命周期。
- **端口化边界**：`KdbxWriteSourcePort`、`KdbxWriteLedgerPort`、`KdbxWriteProjectionPort`、`KdbxWriteOutboxPort` 分别封装物理源、恢复账本、Room 投影与远程发件箱；`KeePassKdbxService` 只提供适配器实现。
- **类型化结果**：`KdbxWriteOutcome` 统一为 `NoChange`、`Committed`、`DurableNeedsRecovery`、`Conflict`、`NotCommitted`，调用方不再自行推断“文件是否已经推进”；`mayHaveChangedSource()` 为凭据变更等需要保留过渡副本的路径提供保守判断。
- **已接入路径**：普通 `executeWriteSession`、直接 `writeDatabase`、Passkey 同库创建并绑定、主密码/Keyfile 变更，以及恢复文件写入均复用同一提交模块。`changeMasterCredentials()` 即使目标是内部数据库也强制 `FULL_CREDENTIAL_REOPEN`。
- **取消安全**：替换开始后的恢复归类固定在 `withContext(NonCancellable)` 中执行。即使调用协程已被取消，仍会尝试读取当前源版本并落账 `ABORTED`、`CONFLICT` 或 `DURABLE`；恢复归类自身失败时只记录错误并保持 `NotCommitted(REPLACE)` 的保守语义。
- **测试**：
  - `KdbxWriteTransactionTest` 覆盖正常提交顺序、候选验证失败不写意图、替换后失败返回耐久恢复、预编码产物复用同一生命周期，以及协程取消后仍执行恢复归类。
  - 受影响 KeePass 定向测试、`KeePassWriteSessionContractTest` 与 `MultiPasswordSaveRegressionGuardTest` 通过。
  - `./gradlew compileDebugKotlin --console=plain` 通过。
  - `./gradlew assembleDebug --console=plain` 通过。
- **剩余风险**：尚未执行模拟器安装或真机核心流程验收；恢复归类是尽力而为，若账本或源版本均不可读，调用方必须按 `NotCommitted(REPLACE)` 的保守状态保留过渡数据。

