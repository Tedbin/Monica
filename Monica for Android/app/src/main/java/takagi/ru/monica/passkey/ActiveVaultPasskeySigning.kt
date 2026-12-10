package takagi.ru.monica.passkey

import java.net.URI
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseKind
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult

/**
 * KDX-11-B active-vault passkey signing.
 *
 * The signature is bound to the request-scoped PASSKEY lease, the live session,
 * the source revision and the lock generation recorded by the authority. RP ID,
 * origin and user verification are checked independently of the unlocked state.
 * Nothing here writes Room, preferences, the source KDBX or a private-key copy.
 */

internal enum class ActiveVaultPasskeySignFailure {
    InvalidRequest,
    WrongPurpose,
    Locked,
    Expired,
    UnknownLease,
    RequestCompleted,
    RequestCancelled,
    SourceChanged,
    CrossVaultRejected,
    EntryNotFound,
    CorruptedSource,
    LifecycleUnavailable,
    CredentialMismatch,
    RpIdMismatch,
    OriginRejected,
    UserVerificationRequired,
    UnsupportedAlgorithm,
    SigningFailed,
}

/**
 * The verified request material used to build one assertion.
 *
 * [clientDataHash] is set only for browser flows where the platform supplies
 * the exact hash the browser will compare. For native callers this provider
 * builds the clientDataJSON and hashes it.
 */
internal data class ActiveVaultPasskeySignRequest(
    val rpId: String,
    val challenge: String,
    val origin: String,
    val requestOrigin: String?,
    val callingOrigin: String?,
    val clientDataHash: ByteArray?,
    val androidPackageName: String?,
    val userVerification: String?,
    val userVerified: Boolean,
)

/**
 * One WebAuthn assertion. The private key and user handle are not logged or
 * persisted; only the credential id and RP are safe to include in toString().
 */
internal class ActiveVaultPasskeyAssertion(
    val credentialId: String,
    val rpId: String,
    val userId: String,
    val authenticatorData: ByteArray,
    val clientDataJson: String,
    val clientDataHash: ByteArray,
    val signature: ByteArray,
    val sourceRevision: String,
) {
    override fun toString(): String =
        "ActiveVaultPasskeyAssertion(credentialId=$credentialId, rpId=$rpId)"

    fun toWebAuthnResponseJson(): String = buildJsonObject {
        put("id", credentialId)
        put("rawId", credentialId)
        put("type", "public-key")
        put("authenticatorAttachment", "platform")
        putJsonObject("response") {
            put("clientDataJSON", base64Url(clientDataJson.toByteArray(Charsets.UTF_8)))
            put("authenticatorData", base64Url(authenticatorData))
            put("signature", base64Url(signature))
            put("userHandle", userId)
        }
        putJsonObject("clientExtensionResults") {}
    }.toString()

    private companion object {
        fun base64Url(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

/** Metadata-only signing context returned before user verification. */
internal class ActiveVaultPasskeySignContext(
    val lease: ActiveVaultLease,
    val descriptor: ActiveVaultPasskeyDescriptor,
) {
    override fun toString(): String =
        "ActiveVaultPasskeySignContext(uiKey=${descriptor.uiKey}, rpId=${descriptor.rpId})"
}

internal sealed interface ActiveVaultPasskeySignResult {
    data class Signed(val assertion: ActiveVaultPasskeyAssertion) :
        ActiveVaultPasskeySignResult

    data class Rejected(
        val failure: ActiveVaultPasskeySignFailure,
        val detail: String? = null,
    ) : ActiveVaultPasskeySignResult
}

/**
 * RP/origin/UV checks for one assertion.
 *
 * The vault being unlocked never substitutes for these checks. A request with
 * an unparsable web origin, an origin outside the RP ID, or no completed user
 * verification is rejected even when the active session is valid.
 */
internal object ActiveVaultPasskeySignPolicy {

    fun validate(
        request: ActiveVaultPasskeySignRequest,
        credentialRpId: String,
        credentialRequiresUserVerification: Boolean,
    ): ActiveVaultPasskeySignFailure? {
        if (request.rpId.isBlank() || request.challenge.isBlank()) {
            return ActiveVaultPasskeySignFailure.InvalidRequest
        }
        if (!PasskeyRpIdNormalizer.isEquivalent(request.rpId, credentialRpId)) {
            return ActiveVaultPasskeySignFailure.RpIdMismatch
        }
        if (!originAllowed(request, request.rpId)) {
            return ActiveVaultPasskeySignFailure.OriginRejected
        }
        if (!userVerificationSatisfied(request, credentialRequiresUserVerification)) {
            return ActiveVaultPasskeySignFailure.UserVerificationRequired
        }
        return null
    }

    private fun originAllowed(
        request: ActiveVaultPasskeySignRequest,
        rpId: String,
    ): Boolean {
        val normalizedRp = PasskeyRpIdNormalizer.normalize(rpId)
            ?: return false
        val requestOrigin = parseOrigin(request.requestOrigin)
        val callingOrigin = parseOrigin(request.callingOrigin)
        val resolvedOrigin = parseOrigin(request.origin)
            ?: return false

        if (requestOrigin is ParsedOrigin.Invalid ||
            callingOrigin is ParsedOrigin.Invalid ||
            resolvedOrigin is ParsedOrigin.Invalid
        ) {
            return false
        }

        val requestHost = (requestOrigin as? ParsedOrigin.Web)?.host
        val callingHost = (callingOrigin as? ParsedOrigin.Web)?.host
        val resolvedHost = (resolvedOrigin as? ParsedOrigin.Web)?.host

        if (requestHost != null && !isHostAllowedForRpId(requestHost, normalizedRp)) {
            return false
        }
        if (callingHost != null && !isHostAllowedForRpId(callingHost, normalizedRp)) {
            return false
        }
        if (resolvedHost != null && !isHostAllowedForRpId(resolvedHost, normalizedRp)) {
            return false
        }
        if (requestHost != null && callingHost != null && requestHost != callingHost) {
            return false
        }
        return true
    }

    private fun userVerificationSatisfied(
        request: ActiveVaultPasskeySignRequest,
        credentialRequiresUserVerification: Boolean,
    ): Boolean {
        // This provider only signs after a local biometric/master-password
        // check, so an unfinished verification can never satisfy a request.
        val verificationCompleted = request.userVerified
        if (!verificationCompleted) return false
        val mode = request.userVerification?.trim()?.lowercase(Locale.ROOT)
        val policyRequiresUv = mode == "required" || credentialRequiresUserVerification
        return !policyRequiresUv || verificationCompleted
    }

    private fun parseOrigin(value: String?): ParsedOrigin? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("android:")) return ParsedOrigin.Android
        val host = webOriginHost(trimmed) ?: return ParsedOrigin.Invalid
        return ParsedOrigin.Web(host)
    }

    private fun webOriginHost(origin: String): String? = runCatching {
        val uri = URI(origin)
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return null
        val host = uri.host ?: return null
        PasskeyRpIdNormalizer.normalize(host)
    }.getOrNull()

    private fun isHostAllowedForRpId(host: String, rpId: String): Boolean =
        host == rpId || host.endsWith(".$rpId")

    private sealed interface ParsedOrigin {
        data class Web(val host: String) : ParsedOrigin
        data object Android : ParsedOrigin
        data object Invalid : ParsedOrigin
    }
}

/** Builds and self-verifies one assertion from exportable KDBX material. */
internal object ActiveVaultPasskeySigner {

    fun sign(
        material: ActiveVaultPasskeyMaterial,
        request: ActiveVaultPasskeySignRequest,
    ): ActiveVaultPasskeyAssertion? {
        val rpId = PasskeyRpIdNormalizer.normalize(request.rpId) ?: return null
        val clientDataJson = buildClientDataJson(request)
        val clientDataHash = request.clientDataHash
            ?: sha256(clientDataJson.toByteArray(Charsets.UTF_8))

        // WebAuthn allows an authenticator to always report a zero signature
        // counter. This provider does not persist or increment one.
        val flags = PasskeyBackupFlags.authenticatorFlags(
            backupEligible = material.backupEligible,
            backupState = material.backupState,
        )
        val authenticatorData = sha256(rpId.toByteArray(Charsets.UTF_8)) +
            byteArrayOf(flags.toByte()) +
            byteArrayOf(0, 0, 0, 0)
        val signedData = authenticatorData + clientDataHash

        val decodedKey = PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(material.privateKeyPem)
            ?: return null
        val signature = runCatching {
            PasskeyPrivateKeySupport.createSignature(
                privateKey = decodedKey.privateKey,
                publicKeyAlgorithm = material.publicKeyAlgorithm,
            ).run {
                update(signedData)
                sign()
            }
        }.getOrNull() ?: return null

        when (verifyWithStoredPublicKey(material, signedData, signature)) {
            false -> return null
            true, null -> Unit
        }

        val responseCredentialId = PasskeyCredentialIdCodec.toWebAuthnId(material.credentialId)
            ?: material.credentialId
        return ActiveVaultPasskeyAssertion(
            credentialId = responseCredentialId,
            rpId = rpId,
            userId = material.userId,
            authenticatorData = authenticatorData,
            clientDataJson = clientDataJson,
            clientDataHash = clientDataHash,
            signature = signature,
            sourceRevision = material.sourceRevision,
        )
    }

    private fun buildClientDataJson(request: ActiveVaultPasskeySignRequest): String =
        buildJsonObject {
            put("type", "webauthn.get")
            put("challenge", request.challenge)
            put("origin", request.origin)
            // A platform-supplied clientDataHash already belongs to the browser's
            // own clientDataJSON; adding androidPackageName would change its hash.
            if (request.clientDataHash == null && !request.androidPackageName.isNullOrBlank()) {
                put("androidPackageName", request.androidPackageName)
            }
            if (request.clientDataHash == null) {
                put("crossOrigin", false)
            }
        }.toString()

    /**
     * Verifies with the stored public key when one is present and parseable.
     * KeePassDX entries only carry the private key, and imported payloads may
     * use a non-X.509 public-key encoding, so an unverifiable key is not a
     * signing failure. A parseable key with a mismatching signature is.
     */
    private fun verifyWithStoredPublicKey(
        material: ActiveVaultPasskeyMaterial,
        signedData: ByteArray,
        signature: ByteArray,
    ): Boolean? {
        if (material.publicKey.isBlank()) return null
        val encoded = decodeBase64(material.publicKey) ?: return null
        val keyAlgorithm = when (material.publicKeyAlgorithm) {
            takagi.ru.monica.data.PasskeyEntry.ALGORITHM_ES256 -> "EC"
            takagi.ru.monica.data.PasskeyEntry.ALGORITHM_RS256,
            takagi.ru.monica.data.PasskeyEntry.ALGORITHM_PS256 -> "RSA"
            takagi.ru.monica.data.PasskeyEntry.ALGORITHM_EDDSA -> "Ed25519"
            else -> return null
        }
        val publicKey = runCatching {
            KeyFactory.getInstance(keyAlgorithm)
                .generatePublic(X509EncodedKeySpec(encoded))
        }.getOrNull() ?: return null
        return runCatching {
            PasskeyPrivateKeySupport.createVerifier(
                publicKey = publicKey,
                publicKeyAlgorithm = material.publicKeyAlgorithm,
            ).run {
                update(signedData)
                verify(signature)
            }
        }.getOrDefault(false)
    }

    private fun decodeBase64(value: String): ByteArray? {
        val compact = value.trim().replace(Regex("\\s"), "")
        if (compact.isEmpty()) return null
        val padded = compact.padEnd(compact.length + (4 - compact.length % 4) % 4, '=')
        val decoders = if (compact.any { it == '-' || it == '_' }) {
            listOf(Base64.getUrlDecoder(), Base64.getDecoder())
        } else {
            listOf(Base64.getDecoder(), Base64.getUrlDecoder())
        }
        return decoders.firstNotNullOfOrNull { decoder ->
            runCatching { decoder.decode(padded) }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)
}

/**
 * One signing attempt over a request-scoped PASSKEY lease.
 *
 * Every operation asks the authority again, so lock, vault switch, request end
 * or an external revision change after the confirmation screen appeared makes
 * the late signature and its publication fail closed.
 */
internal class ActiveVaultPasskeySigningService(
    private val authority: ActiveVaultAccessAuthority,
) {
    private val reader = ActiveVaultPasskeyReader(authority)

    fun begin(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<ActiveVaultPasskeySignContext> {
        if (lease.purpose != ActiveVaultPurpose.PASSKEY ||
            lease.kind != ActiveVaultLeaseKind.SCOPED_REQUEST
        ) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.WrongPurpose)
        }
        return when (val described = reader.describe(lease, uiKey)) {
            is ActiveVaultReadResult.Failure -> described
            is ActiveVaultReadResult.Success ->
                ActiveVaultReadResult.Success(
                    ActiveVaultPasskeySignContext(
                        lease = lease,
                        descriptor = described.value,
                    )
                )
        }
    }

    fun sign(
        context: ActiveVaultPasskeySignContext,
        request: ActiveVaultPasskeySignRequest,
    ): ActiveVaultPasskeySignResult {
        if (context.lease.purpose != ActiveVaultPurpose.PASSKEY ||
            context.lease.kind != ActiveVaultLeaseKind.SCOPED_REQUEST
        ) {
            return ActiveVaultPasskeySignResult.Rejected(
                ActiveVaultPasskeySignFailure.WrongPurpose
            )
        }

        val material = when (val read = reader.material(context.lease, context.descriptor.uiKey)) {
            is ActiveVaultReadResult.Failure ->
                return ActiveVaultPasskeySignResult.Rejected(mapFailure(read.failure))
            is ActiveVaultReadResult.Success -> read.value
        }

        if (!matchesDescriptor(context.descriptor, material)) {
            return ActiveVaultPasskeySignResult.Rejected(
                ActiveVaultPasskeySignFailure.CredentialMismatch
            )
        }

        ActiveVaultPasskeySignPolicy.validate(
            request = request,
            credentialRpId = material.rpId,
            credentialRequiresUserVerification = material.isUserVerificationRequired,
        )?.let { failure ->
            return ActiveVaultPasskeySignResult.Rejected(failure)
        }

        val assertion = runCatching {
            ActiveVaultPasskeySigner.sign(material, request)
        }.getOrNull() ?: return ActiveVaultPasskeySignResult.Rejected(
            ActiveVaultPasskeySignFailure.SigningFailed
        )

        // A lock or switch that happened while the signature was being built
        // must not hand the assertion back at all.
        when (val status = authority.leaseStatus(context.lease)) {
            is ActiveVaultReadResult.Failure ->
                return ActiveVaultPasskeySignResult.Rejected(mapFailure(status.failure))
            is ActiveVaultReadResult.Success -> Unit
        }

        return ActiveVaultPasskeySignResult.Signed(assertion)
    }

    /**
     * Final gate before a system result is published. It rechecks the lease, the
     * active vault, the credential identity and the source revision.
     */
    fun revalidateBeforePublish(
        context: ActiveVaultPasskeySignContext,
        expectedCredentialId: String,
    ): ActiveVaultPasskeySignFailure? {
        if (context.lease.purpose != ActiveVaultPurpose.PASSKEY ||
            context.lease.kind != ActiveVaultLeaseKind.SCOPED_REQUEST
        ) {
            return ActiveVaultPasskeySignFailure.WrongPurpose
        }
        val expected = PasskeyCredentialIdCodec.normalize(expectedCredentialId)
            ?: return ActiveVaultPasskeySignFailure.CredentialMismatch
        val descriptorId = PasskeyCredentialIdCodec.normalize(context.descriptor.credentialId)
            ?: return ActiveVaultPasskeySignFailure.CredentialMismatch
        if (expected != descriptorId) {
            return ActiveVaultPasskeySignFailure.CredentialMismatch
        }

        when (val status = authority.leaseStatus(context.lease)) {
            is ActiveVaultReadResult.Failure -> return mapFailure(status.failure)
            is ActiveVaultReadResult.Success -> Unit
        }

        val material = when (val read = reader.material(context.lease, context.descriptor.uiKey)) {
            is ActiveVaultReadResult.Failure -> return mapFailure(read.failure)
            is ActiveVaultReadResult.Success -> read.value
        }
        return if (matchesDescriptor(context.descriptor, material)) {
            null
        } else {
            ActiveVaultPasskeySignFailure.CredentialMismatch
        }
    }

    /** Runs [deliver] only when the final revalidation still authorizes it. */
    fun publish(
        context: ActiveVaultPasskeySignContext,
        expectedCredentialId: String,
        deliver: () -> Unit,
    ): ActiveVaultPasskeySignFailure? {
        revalidateBeforePublish(context, expectedCredentialId)?.let { return it }
        deliver()
        return null
    }

    private fun matchesDescriptor(
        descriptor: ActiveVaultPasskeyDescriptor,
        material: ActiveVaultPasskeyMaterial,
    ): Boolean {
        if (!material.nativeUuid.equals(descriptor.nativeUuid, ignoreCase = true)) return false
        if (material.sourceRevision != descriptor.sourceRevision) return false
        val materialId = PasskeyCredentialIdCodec.normalize(material.credentialId) ?: return false
        val descriptorId = PasskeyCredentialIdCodec.normalize(descriptor.credentialId) ?: return false
        if (materialId != descriptorId) return false
        return PasskeyRpIdNormalizer.isEquivalent(material.rpId, descriptor.rpId)
    }

    private fun mapFailure(failure: ActiveVaultFailure): ActiveVaultPasskeySignFailure =
        when (failure) {
            ActiveVaultFailure.Locked -> ActiveVaultPasskeySignFailure.Locked
            ActiveVaultFailure.Expired -> ActiveVaultPasskeySignFailure.Expired
            ActiveVaultFailure.UnknownLease -> ActiveVaultPasskeySignFailure.UnknownLease
            ActiveVaultFailure.RequestCompleted ->
                ActiveVaultPasskeySignFailure.RequestCompleted
            ActiveVaultFailure.RequestCancelled ->
                ActiveVaultPasskeySignFailure.RequestCancelled
            ActiveVaultFailure.SourceChanged -> ActiveVaultPasskeySignFailure.SourceChanged
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultPasskeySignFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultPasskeySignFailure.EntryNotFound
            ActiveVaultFailure.CorruptedSource ->
                ActiveVaultPasskeySignFailure.CorruptedSource
            ActiveVaultFailure.WrongPurpose -> ActiveVaultPasskeySignFailure.WrongPurpose
            ActiveVaultFailure.LifecycleUnavailable ->
                ActiveVaultPasskeySignFailure.LifecycleUnavailable
            else -> ActiveVaultPasskeySignFailure.Locked
        }
}
