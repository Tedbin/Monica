# KDBX 编辑写入优化：项目上下文与调查结论

日期：2026-10-15。源码基线：`no-bitwarden`，`7e1345fa`。本文只记录调查与待验证设计，不修改业务代码、不宣称完成设备测量。行号以本次源码为准；链接相对本文目录。

## 0. 结论与证据边界

1. 普通写入确实全量编码 KDBX，并重新生成 KDF salt 后派生密钥。现有解锁缓存消除了部分重复读取/解锁，但没有跳过写入 KDF。
2. **优先验证的额外成本：`LOCAL_DOCUMENT_URI` 来源在编码完成后，仍会重新 decode 候选 KDBX 并校验语义。这会再次进入 KDF。** `ENABLE_POST_WRITE_DECODE_VERIFICATION = false` 并不能关闭这个单独分支。见 [writeDatabaseArtifact](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8932)。因此“编码花约 2.8 秒，后续又花约 2.4 秒”有明确的二次 KDF 候选解释，不应先归因于 fsync。用户数据库的 `sourceType` 尚未确认，不能断言已命中。
3. 已有同库 Passkey 绑定合并写，不能再把“每个字段各写一次”当作现状；但“创建 Passkey 后再绑定密码”仍是两个顺序阶段，值得统计一次用户操作产生的编码次数。
4. “立即 UI 反馈”“KDBX 已持久化”“外部 SAF 文件已更新”是三个不同时间点。不可通过后台写队列或 Room-only 成功把它们混为一谈。不存在已验证的“零延迟持久化”方案。
5. 日志没有独立 KDF、候选解码、SAF 或 fsync 耗时，也没有设备身份和 native 命中证据。以下拆分均保留这个边界。

约束词汇遵循 [CONTEXT](../CONTEXT.md#L1)；存储红线遵循 [ADR 0004](adr/0004-keepass-only-business-storage.md)、[KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md) 与 [AGENTS](../AGENTS.md)。

## 1. 调用链路与核心文件映射

### 1.1 密码编辑保存

| 层 | 文件、入口与职责 |
| --- | --- |
| Compose UI | [AddEditPasswordScreen.kt:2593](../app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt#L2593)：保存前校验，`isSaving` 防重复点击；后续调用 `savePasswordsAcrossTargets`。 |
| ViewModel | [PasswordViewModel.kt:5068](../app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt#L5068)：`fun savePasswordsAcrossTargets(originalIds: List<Long>, commonEntry: PasswordEntry, passwords: List<String>, targets: List<StorageTarget>, ..., onComplete: (Long?) -> Unit)`，`viewModelScope.launch`，在 `withContext(Dispatchers.IO)` 执行实际目标写入，完成后回调。 |
| 更新执行器 | [KeePassPasswordUpdateExecutor.kt:80](../app/src/main/java/takagi/ru/monica/keepass/KeePassPasswordUpdateExecutor.kt#L80)：`suspend fun syncUpdatedEntry(existingEntry: PasswordEntry?, updatedEntry: PasswordEntry, resolvePassword: (PasswordEntry) -> String, customFields: List<KeePassCustomFieldData>, otpIntent: KeePassOtpMutationIntent, persistUpdate: (suspend (PasswordEntry) -> Unit)?): Result<Unit>`。先写 KDBX，再执行投影更新回调。 |
| 兼容桥 | [KeePassCompatibilityBridge.kt:260](../app/src/main/java/takagi/ru/monica/repository/KeePassCompatibilityBridge.kt#L260)：将 legacy Room 条目转换为 workspace 原生写入，维持接口兼容；不是另一个持久化后端。 |
| 统一写事务 | [KeePassKdbxService.kt:8072](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8072)：`executeWriteSession<T>` 负责串行化、revision、编码、commit intent、替换和恢复。 |
| 编码与 I/O | [Encoder.kt:24](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Encoder.kt#L24)、[writeDatabaseArtifact:8932](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8932)、[writeInternalStaged:9947](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9947)、[writeExternal:10004](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L10004)。 |

关键主流程（按源码压缩的伪代码，不是可粘贴编译的实现）：

```kotlin
// PasswordViewModel.savePasswordsAcrossTargets
viewModelScope.launch {
    val result = withContext(Dispatchers.IO) {
        validateTargets()
        saveOrUpdateEachTarget() // await KeePass bridge
    }
    onComplete(result.firstPasswordId)
}
// KeePassKdbxService.executeWriteSession<T>
withDatabaseMutationLocks(listOf(databaseId)) {
    val loaded = getCachedLoadedDatabase(databaseId) ?: loadDatabase(databaseId)
    checkSourceRevisionAndRecover(loaded)
    val plan = mutation(sessionContext)
    if (plan.updatedDatabase == loaded.keePassDatabase) return NoChange
    recheckBaseRevision()
    val artifact = withContext(Dispatchers.IO) { encodeDatabaseArtifact(plan.updatedDatabase) }
    plan.candidateVerifier?.invoke(plan.updatedDatabase, artifact)
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) {
        writeRecoveryRepository.beginIntent(/* base + candidate revision */)
        writeDatabaseArtifact(/* checks + optional SAF decode + replace */)
    }
    withContext(NonCancellable) { markCandidateDurable() }
    withContext(NonCancellable) { applyWriteProjection(/* metadata/count + ledger */) }
    return Committed(/* revision, projectionPending, remotePending */)
}
// UI finishSave: further OTP / embedded wallet / attachments may still be awaited
hasSavedSuccessfully = true
onSaveCompleted?.invoke(primaryPasswordId)
onNavigateBack()
```

导航不是保存点击后立即发生：[AddEditPasswordScreen.kt:2817](../app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt#L2817) 的 `persistContent` 会继续等待 OTP、嵌入内容和附件，再调用 `onNavigateBack()`。因此 trace 必须包含整个用户保存事务，而不只一个 `encode()`。

### 1.2 Passkey 创建、绑定和解绑

- 创建入口：[PasskeyCreateActivity.kt:698](../app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt#L698) 的 `private fun createPasskey(requestJson: String, rpId: String, userName: String, userDisplayName: String)`；由主密码确认或生物识别成功回调调用。该函数使用 `runBlocking` 等待保存，见 [843 行](../app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt#L843)。应独立检查实际回调线程，避免阻塞调用线程；不能靠 coordinator 最终日志线程推导整条链的线程。
- 创建执行器：[KeePassPasskeyCreateExecutor.kt:10](../app/src/main/java/takagi/ru/monica/keepass/KeePassPasskeyCreateExecutor.kt#L10)：`suspend fun create(passkey: PasskeyEntry, insertPasskey: suspend (PasskeyEntry) -> Unit, rollbackPasskey: suspend (String) -> Unit): Boolean`。先登记受保护 Room 数据，再 `bridge.upsertLegacyPasskeys(...)`；KDBX 失败执行回滚，不能把提前登记当成功提交。
- 如果 `pendingBoundPasswordId != null`，创建完成后继续 `bindingCoordinator.bindPasskey(...)`，成功后才构建返回给凭据请求方的响应；这是潜在的两次物理写入，不是每次创建都必然发生两次有效变化。
- 绑定：[PasskeyBindingCoordinator.kt:55](../app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt#L55)：`suspend fun bindPasskey(passkey: PasskeyEntry, targetPassword: PasswordEntry): Result<PasskeyEntry>`。同库时把旧密码解绑、新密码绑定和 Passkey 更新组合后调用 `syncUpdatedEntriesAndPasskey(...)`，先写 KDBX，再更新 Room 关联。
- 合并入口：[KeePassPasswordUpdateExecutor.kt:41](../app/src/main/java/takagi/ru/monica/keepass/KeePassPasswordUpdateExecutor.kt#L41) → [KeePassCompatibilityBridge.kt:38](../app/src/main/java/takagi/ru/monica/repository/KeePassCompatibilityBridge.kt#L38) → workspace → [KeePassKdbxService.addOrUpdatePasswordEntriesAndPasskeys:1809](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1809) → `mutateDatabase` → `executeWriteSession`。
- 解绑：[PasskeyBindingCoordinator.kt:181](../app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt#L181)：`suspend fun unbindPasskey(...)` 同样具备同库组合写分支。跨库不是跨文件原子事务，不能用单库队列掩盖部分完成。

### 1.3 隐式修改不能一概归为 KDBX 写入

- Passkey 认证的签名计数/使用时间：[PasskeyAuthActivity.kt:608](../app/src/main/java/takagi/ru/monica/passkey/PasskeyAuthActivity.kt#L608) 直接 `passkeyDao.updateUsageByRecordId/updateUsage`；[PasskeyRepository.kt:358](../app/src/main/java/takagi/ru/monica/repository/PasskeyRepository.kt#L358) 同样是 DAO 更新。**这个计数入口本身没有调用 KDBX encode**，不能假设每次签名都重新加密整个库。是否需要把计数最终写回 KDBX，是单独的业务一致性问题。
- 密码保存包含 `savePasswordBoundTotpsAwait(...)`、嵌入钱包/附件写入，见 [AddEditPasswordScreen.kt:2781](../app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt#L2781) 与 [2817 行](../app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt#L2817)。它们应按事务 ID 统计有效写次数，避免一次确认产生多次全量编码。
- 普通自动填充使用统计不应仅凭函数名推定为 KDBX 写入；本次未做所有自动填充/所有隐式入口的穷举审计。后续 trace 分别覆盖“填充”“填充后修改”“Passkey 签名”“OTP 配置修改”。

## 2. KDBX 引擎、KDF 与密码学接口

### 2.1 引擎来源与支持

使用仓库内 Kotpass fork，版本声明 `0.10.0-monica`，见 [kotpass/build.gradle:5](../kotpass/build.gradle#L5)，不是 keepass-rs 整库编码器。数据库有 `Ver3x`、`Ver4x` 两套数据类与编码路径，见 [KeePassDatabase.kt:23](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/KeePassDatabase.kt#L23)。[KeePassNativeSession](../app/src/main/java/takagi/ru/monica/keepass/KeePassNativeSession.kt#L35) 是 Kotlin 侧原生 KDBX 条目/浏览/投影模型；这里的 `native` 不证明使用了 Rust codec，更不等于已用 Rust 重写整个 KDBX 编码器。

### 2.2 当前 Argon2 调用链与编译配置

```text
KeyTransform.transformedKey(header, credentials)
  -> Argon2Kdf.transformKey(variant, version, compositeKey, salt,
                          secretKey, associatedData, iterations, parallelism, memory)
  -> installed Argon2Provider? -> RustKeePassArgon2Core.derive(...)
  -> RustNativeRuntime.call -> JNI nativeDeriveArgon2
  -> vendored C argon2_ctx(ARGON2_D), lanes = threads = parallelism
  -> null / 不支持 / native不可用：Kotpass Kotlin Argon2Engine fallback
```

依据：[KeyTransform.kt:31](../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/KeyTransform.kt#L31)、[Argon2Kdf.kt:12](../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt#L12)、[KeePassCodecSupport.kt:17](../app/src/main/java/takagi/ru/monica/utils/KeePassCodecSupport.kt#L17)、[RustKeePassArgon2Core.kt:8](../app/src/main/java/takagi/ru/monica/rustcore/RustKeePassArgon2Core.kt#L8)、[rust-jni/src/lib.rs:477](../rust-jni/src/lib.rs#L477)。

- provider 接口接收完整 KDF 参数，返回 `ByteArray?`；长度错误或 `null` 才回退。`memoryBytes` 单位是字节；Kotlin engine 参数转换为 KiB。输出长度 32 字节。
- 当前 KeePass native 桥只接受 `variant == 0`（Argon2d）；不能把 Argon2id 默认认为已获得此 native 加速。
- [rust-jni/build.rs:5](../rust-jni/build.rs#L5) 编译 vendored `argon2.c/core.c/encoding.c/ref.c/thread.c/blake2b.c`，显式 `-O3`、`-pthread`。这是 **Rust JNI 调用 C Argon2 reference implementation**，不是 KeePass 写入直接调用 RustCrypto `argon2` crate。
- [rust-crypto/Cargo.toml:15](../rust-crypto/Cargo.toml#L15) 虽有 `argon2 = 0.5.3`，它不能证明这条 KeePass Argon2d 路径采用该实现。
- [gradle/monica-rust-jni.gradle:21](../gradle/monica-rust-jni.gradle#L21) 使用 `cargo ndk ... build --release --locked`；即 Debug APK 的该 native 任务也是 release 编译。ABI 通常 arm64-v8a/armeabi-v7a，测试配置可含 x86_64。
- 已检查配置没有显式 `target-feature=+neon`，且编译的是 `ref.c`，不能宣称已启用特定 NEON Argon2 优化，也不能反过来宣称所有目标绝无编译器自动向量化。

### 2.3 会话密钥实际保存什么

[LoadedDatabase:852](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L852) 持有 `Credentials`、Kotpass 数据库树、lazy native session/browser/projection 和 source revision。没有持久缓存 `TransformedKey` 的字段。

[Credentials.kt:24](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Credentials.kt#L24) 保存 `EncryptedValue` 包装的密码哈希/解析后的 keyfile 密钥材料；不是直接以明文密码字符串作 session 字段，也不是已经派生好的最终 transformed key。[KeyTransform.compositeKey:16](../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/KeyTransform.kt#L16) 在需要时组合这些因子并 SHA-256；随后按 header 执行 KDF。

### 2.4 每次 encode 的轮换与限制

真实编码入口：

```kotlin
fun KeePassDatabase.encode(
    outputStream: OutputStream,
    contentParser: XmlContentParser = DefaultXmlContentParser,
    cipherProviders: List<CipherProvider> = BaseCiphers.entries,
    random: SecureRandom = SecureRandom()
) = regenerateVectors(random, cipherProviders)
    .encodeAsBinary(outputStream, contentParser, cipherProviders)
// encodeAsBinary 内部：
val transformedKey = KeyTransform.transformedKey(header, credentials)
```

[regenerateVectors:10](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/modifiers/DatabaseHeader.kt#L10) 为 4.x 重新生成 `MasterSeed`、IV、KDF AES seed 或 Argon2 salt，以及 inner stream key；3.x 还轮换 transform seed / stream start bytes。`encodeAsBinary` 是 private；公开 `encode` 无预计算 `(salt, transformedKey)` 注入参数。

因此单纯缓存上次 transformed key 无效：新 salt 对应新 transformed key。若要支持预计算，须改 fork 接口，把已准备的完整 header/KDF work profile/credential epoch 与 transformed key 绑定，校验后单次消费；不能只塞入任意 32B 密钥。此为设计探索，尚未实现或验证。

**SAF 二次 KDF 分支：**

```kotlin
if (database.sourceType == KeePassDatabaseSourceType.LOCAL_DOCUMENT_URI) {
    val reopenedCandidate = decodeDatabase(
        input = artifact.file.inputStream(),
        credentials = credentials,
        header = readFileHeader(artifact.file),
        sourceName = "databaseId=${database.id}:saf-candidate-verification",
    )
    KeePassDatabaseSettingsEditor.verifyEquivalentCandidate(
        expected = keePassDatabase, candidate = reopenedCandidate,
    )
}
```

[Decoder.kt:50](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Decoder.kt#L50) 明确在 decode 时调用 `KeyTransform.transformedKey(header, credentials)`，因此这不是仅检查文件头/hash，而是再次派生密钥并解码内容。

该检查基于 **sourceType**，不是“最终写入位置是不是 internal”。不可只看用户说“本地库”就排除。它校验的是私有目录中的编码候选，不是 SAF 写入后的重新解码；后面的外部字节 revision 校验是另一件事。删除它、缩小其适用范围或用预计算 key 验证，都需首先定义被保留的安全保证与回归测试，不能把去掉验证当作无条件等价优化。

## 3. 内存状态模型与并发

- Kotpass `Ver3x/Ver4x` 是 data class；常规修改通过 `.copy()` 产生新树/快照，见 [KeePassDatabase.kt:27](../kotpass/src/main/kotlin/app/keemobile/kotpass/database/KeePassDatabase.kt#L27) 和 [组合更新:1817](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1817)。这不意味着内部 ByteArray、lazy native handle 都具有深层不可变/可随意跨线程共享保证。
- 进程缓存保留活跃库和小型 LRU warm set，未知外部来源 TTL 60 秒，内部文件通过 size/mtime 签名维持缓存。见 [常量:607](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L607)、[getCachedLoadedDatabase:9796](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9796)。写事务仍以 SHA-256 revision 检查真实字节，不能只依赖 TTL。
- UI 不是订阅唯一 `StateFlow<KdbxDatabase>`：密码列表通过 Room repository Flow 和 ViewModel 的 share/state 派生，见 [PasswordViewModel.kt:666](../app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt#L666)。存在 workspace/legacy 投影刷新路径，native session 本身不能替代 UI 投影成功。
- [锁:680](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L680) 包括全局 decode mutex、按库 mutation/load mutex；多库锁按 ID 排序。写事务持锁跨越编码、替换、恢复终结等阶段。连续两次修改同库默认排队，不是自动防抖取消上次或自动合并。
- [applyWriteProjection:9057](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9057) 只处理 `NONE / ENTRY_COUNT / DATABASE_METADATA` 与 ledger 标记；**它不等于全库 1901 条密码投影扫描**。其他入口的全量同步与 coordinator 的单条 DAO 修改须分别计时。

当前协程提交状态机（按源码语义）：

```text
等待 mutation mutex -> BASE_CHECK（加载/恢复/比对）
 -> MUTATION -> NoChange | Conflict | ENCODE
 -> candidateVerifier -> ensureActive
 -> NonCancellable { INTENT -> REPLACE -> candidate durable }
 -> OUTBOX_FINALIZATION -> ROOM_CALLBACK
 -> Committed(revision, projectionPending, remotePending)
失败：按 current/base/candidate revision 判定 aborted / replay candidate / conflict
取消：有可查询 terminal outcome；intent前可取消，关键替换阶段NonCancellable
```

它不是通用 applicationScope write-behind 队列。`NonCancellable` 不等于进程不会被杀；进程死亡后的可靠性来自候选 revision、commit intent、恢复副本和恢复协调，而不是协程本身。

## 4. I/O、外部冲突与生命周期

### 4.1 路径分类

- 所有编码先写 `context.cacheDir` 的 `keepass-encoded-*.kdbx` 候选文件，再计算 revision，见 [encodeDatabaseArtifact:9881](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9881) 与 [encodeKeePassDatabaseArtifactFile:303](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L303)。这不是“直接边 encode 边覆盖唯一 SAF 原件”。
- 内部正式路径使用 `context.filesDir`，采用 sibling `.tmp`/备份分步 promote；先写完整、flush、`fd.sync()`，旧文件 rename 到 backup，再 promote，新文件再次 `fd.sync()`；失败保留/恢复备份。见 [writeInternalStaged:9947](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L9947)。这是带恢复的多步替换，不能把两次 rename 描述成整个事务单指令原子提交；源码也没有在这里显式 fsync 父目录。
- SAF：先读取当前原件 revision，再把原件保存到 `filesDir/keepass_recovery`，校验恢复副本 revision，然后覆盖 SAF，重读外部文件核对 candidate revision，成功清理恢复副本。写未完成才尝试回滚；写完成但外部已不同/不可读时保留现场，不盲目覆盖可能来自别的应用的新版本。见 [writeExternal:10004](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L10004)。

真实 SAF 打开方式：[openExternalOutputStream:10076](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L10076)：

```kotlin
private fun openExternalOutputStream(uri: Uri) =
    try {
        context.contentResolver.openOutputStream(uri, "wt")
    } catch (e: FileNotFoundException) {
        Log.w(TAG, "openOutputStream wt failed, retry with rwt", e)
        context.contentResolver.openOutputStream(uri, "rwt")
    }
```

DocumentProvider 的同步持久性能力不同；流关闭成功和 revision 相等不等于已证明所有 provider 在断电条件下具有同样持久性。SAF 路径也不是已实现的“内部权威库成功后异步 export 到外部”。

### 4.2 外部变更与作用域

- 内部便宜签名用 size/mtime；提交前的 revision 用完整字节 SHA-256/size，并在编码前、替换前等位置复核，见 [executeWriteSession:8091](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8091)、[writeDatabaseArtifact:8964](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8964)。按库 mutex 只能挡住 Monica 本进程，挡不住其他编辑器/文件同步工具；SAF 一般没有跨进程 compare-and-swap，不能消除检查与写之间所有竞态。
- 密码入口主要 `viewModelScope`，UI 后处理使用 Compose `rememberCoroutineScope`。Passkey 创建当前是同步函数中的 `runBlocking`。服务另有 [MonicaCredentialProviderService.kt:74](../app/src/main/java/takagi/ru/monica/passkey/MonicaCredentialProviderService.kt#L74) 的 serviceScope，但不能因此把上述保存认为已经托管给该 scope。
- 切后台不等于立即取消 ViewModel，导航销毁/Activity 销毁/进程死亡不同；未来若异步返回，必须定义锁库、清理密钥、进程死亡、凭据响应取消、失败通知与恢复入口，不能只把 `launch` 换成全局作用域。
- KeePass 远程同步此分支禁用；不要为了优化本地写入启动现有 remote uploader 或 nearby service。见 [ADR 0002](adr/0002-disable-keepass-remote-database-sync.md)。

## 5. 耗时数据、目标与优化边界

### 5.1 用户日志能证明什么

用户提供：Argon2d，iterations=41，memory=67,108,864 bytes（64 MiB），parallelism=2；文件约 470 KB，扫描 summary 为 1901 条、1889 imported。设备型号、SoC、ABI、APK SHA、native provider 实际命中率未知。

| 日志时间 | encode elapsed | 输出大小 bytes | encode 日志至 coordinator 成功日志 |
| --- | ---: | ---: | ---: |
| 17:52:28.955 | 2344 ms | 469654 | 未提供 |
| 17:56:25.178 | 3089 ms | 472422 | 2646 ms（至 17:56:27.824） |
| 18:02:35.912 | 3417 ms | 476310 | 2699 ms（至 18:02:38.611） |
| 18:08:04.989 | 2823 ms | 478710 | 2435 ms（至 18:08:07.424） |

`encode elapsed` 包含调度到 IO、fresh KDF、XML/压缩/对称加密、候选文件写入和 revision hash 等，不是独立 Argon2 时间。后续 2.4–2.7 秒包含可能的 SAF 候选解码 KDF、替换/验证和调用方后处理，**不是独立 SAF/fsync 或 Room 时间**。

18:08 的 encode 起点估算为 `18:08:04.989 - 2823 ms = 18:08:02.166`；summary 是 18:08:02.330，时间重叠。不能把 summary→encode-end 的 2659 ms 再作为额外阶段加上。模板 `Skip` 第一行不是扫描函数入口，不能用它精确给出全扫描耗时。进程/协程可能并发，需 trace transaction/database/span ID 关联。

当前必须填写为“未知”的指标：单次 KDF、候选解码、XML、GZip、加密、候选写、source hash、recovery copy、内部 sync、SAF provider I/O、Room 事务、mutex 等待、主线程忙占比、端到端点击→完成。日志中的主线程成功行只证明该行在主线程输出。

### 5.2 优化优先级：待实测，不是承诺

| 候选 | 具体落点 | 预期作用与前置条件 |
| --- | --- | --- |
| 识别二次 KDF | `writeDatabaseArtifact` 的 `LOCAL_DOCUMENT_URI` decode | 首先 trace 确认命中；保持候选完整性/语义验证保证，评估复用本次 fresh 派生结果验证候选，而非无条件删验证。 |
| 合并完整用户意图 | `PasskeyCreateActivity.createPasskey` + `KeePassPasskeyCreateExecutor` + 既有组合 API | 把同库创建+绑定作为一个 writer session 的候选，避免两次 encode；需覆盖失败回滚、关联一致性、跨库与凭据返回时机。 |
| 消除调用线程阻塞 | `createPasskey` 中 `runBlocking` | 用明确的 suspend 链与生命周期状态管理改善响应，不减少 Argon2 实际工作量；成功仍等待持久提交。 |
| native 命中与实现比较 | `Argon2Kdf` provider / C build / 真机 benchmark | 当前已有 O3 C native，不是“还在纯 Kotlin所以上JNI即可”。先统计 fallback，再比较 reference/优化实现；固定全部 KDF 参数与向量测试。 |
| 空闲预计算 fresh KDF | Kotpass encode API + 会话管理器 | 预备下一组 fresh salt+transformed key，单次消费，绑定 credential epoch/profile；仍需设计安全验证、取消/清零、内存预算与池耗尽退化，未验证可行收益。 |
| 会话复用旧 salt/key | Kotpass regenerateVectors / crypto API | 与当前普通写入 fresh entropy 契约不同；不是现成开关或无损安全等价。只能经显式设计/安全评审后考虑，不作为默认建议。 |
| 写后防抖/乐观UI | Writer session + UI save状态 | 只能消除感知等待/合并工作，不能消除 durable latency。不得把内存/Room登记当成 KDBX已保存，也不能在Passkey私钥未持久化时向请求方返回成功。 |
| 内部权威库+异步SAF导出 | storage policy/revision/recovery | 属存储语义变更：用户选的外部文件不再与“保存完成”同时更新，须明确授权/冲突/恢复承诺；不是把现有 recovery cache 当权威源。 |

### 5.3 下一轮交付给实施者的数据

1. 记录 APK SHA/构建类型、设备/SoC/ABI、数据库 `sourceType` 与 `resolvedActiveStorageLocation`；只记录枚举/匿名 ID，不输出密码、私钥、完整 URI 或候选内容。
2. 分别测同库绑定、解绑、创建不绑定、创建并绑定、普通密码编辑、带 OTP/附件保存；每项区分冷/热，采样多次记录 P50/P95 与每次 encode/KDF 次数。
3. 捕获锁等待、base check、mutation、encode/KDF、SAF candidate decode/KDF、intent、replace/hash/recovery、Room callback、UI completion；最终按同一事务展示重叠/串行关系，不机械累加并发区间。
4. 固定 Argon2 完整 work profile（算法、版本、secret/associated data、iterations/memory/parallelism），不得为性能暗降成本。若用户确实选择 retune，按 CONTEXT 的独立认证重加密事务执行，不混入普通保存优化。
5. 目标分别定义：点击后首帧反馈、可取消边界、KDBX candidate durable、投影可见、外部文件已验证、凭据成功响应。设置具体预算前先拿到上述实测，避免把“零延迟”当作可验证持久化 SLA。
