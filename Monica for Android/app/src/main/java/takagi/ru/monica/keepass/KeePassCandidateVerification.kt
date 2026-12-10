package takagi.ru.monica.keepass

/**
 * 候选校验策略模式。
 */
internal enum class CandidateVerificationMode {
    /**
     * 严格独立重开：从 Credentials + 磁盘 Header 独立重跑完整 KDF。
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

/**
 * 无秘密的候选校验凭证。
 * 绑定交易 ID、基础版本、候选版本以及校验模式。
 */
internal data class CandidateVerificationReceipt(
    val transactionId: String,
    val baseRevision: KeePassSourceRevision,
    val candidateRevision: KeePassSourceRevision,
    val mode: CandidateVerificationMode
)
