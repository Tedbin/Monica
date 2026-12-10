package takagi.ru.monica.passkey

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.EntryValue
import java.util.UUID
import kotlinx.coroutines.CancellationException
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.model.PasskeyBinding
import takagi.ru.monica.data.model.PasskeyBindingCodec
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLegacyStateInspector
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSource
import takagi.ru.monica.keepass.ActiveVaultMutation
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWriteResult
import takagi.ru.monica.keepass.KeePassDxPasskeyCodec
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.KeePassPasskeySyncCodec
import takagi.ru.monica.keepass.retryable

/**
 * KDX-11-A active-vault passkey surface.
 *
 * Discovery, creation and read are bound to the single live KDBX session and
 * the exact lease that produced them. Exportable private keys live only in
 * KDBX fields; this file never resolves a protected-preference reference or an
 * AndroidKeyStore alias, so a legacy device-bound credential cannot be used as
 * a fallback. It also has no Room, DAO, Context, preference or file-writer
 * dependency.
 */

/** Caller-supplied passkey material. It has no Room id and no native UUID. */
internal data class ActiveVaultPasskeyDraft(
    val credentialId: String,
    val rpId: String,
    val rpName: String,
    val userId: String,
    val userName: String,
    val userDisplayName: String,
    val publicKeyAlgorithm: Int,
    val publicKey: String,
    val privateKeyPkcs8Base64: String,
    val isDiscoverable: Boolean = true,
    val isUserVerificationRequired: Boolean = true,
    val backupEligible: Boolean = true,
    val backupState: Boolean = true,
    val notes: String = "",
    /** KDBX entry UUID of the password this credential is created for. */
    val boundPasswordEntryUuid: String? = null,
) {
    override fun toString(): String =
        "ActiveVaultPasskeyDraft(rpId=$rpId, userName=$userName, algorithm=$publicKeyAlgorithm)"
}

/** Metadata-only discovery candidate. Private key, user handle and counters are absent. */
internal data class ActiveVaultPasskeyDiscoveryCandidate(
    val uiKey: String,
    val credentialId: String,
    val rpId: String,
    val rpName: String,
    val userName: String,
    val userDisplayName: String,
    val isDiscoverable: Boolean,
    val algorithm: Int,
) {
    fun authenticationTitle(): String = userDisplayName.trim()
        .ifBlank { userName.trim() }
        .ifBlank { rpName.trim() }
        .ifBlank { rpId.trim() }

    fun displayName(): String = rpName.trim().ifBlank { rpId.trim() }
}

/**
 * Metadata-only identity of one credential in the active KDBX. It is used to
 * build the confirmation surface before user verification; it never carries
 * private key material, the user handle or counters.
 */
internal data class ActiveVaultPasskeyDescriptor(
    val uiKey: String,
    val nativeUuid: String,
    val databaseId: Long,
    val sourceRevision: String,
    val credentialId: String,
    val rpId: String,
    val rpName: String,
    val userName: String,
    val userDisplayName: String,
    val isDiscoverable: Boolean,
    val isUserVerificationRequired: Boolean,
) {
    fun authenticationTitle(): String = userDisplayName.trim()
        .ifBlank { userName.trim() }
        .ifBlank { rpName.trim() }
        .ifBlank { rpId.trim() }
}

/**
 * Full credential material for one explicit read.
 *
 * [privateKeyPem] is secret material. The instance is only handed to the
 * caller that already holds the lease; it is never persisted or logged.
 */
internal class ActiveVaultPasskeyMaterial(
    val uiKey: String,
    val nativeUuid: String,
    val databaseId: Long,
    val sourceRevision: String,
    val credentialId: String,
    val rpId: String,
    val rpName: String,
    val userId: String,
    val userName: String,
    val userDisplayName: String,
    val publicKeyAlgorithm: Int,
    val publicKey: String,
    val privateKeyPem: String,
    val isDiscoverable: Boolean,
    val isUserVerificationRequired: Boolean,
    val signCount: Long,
    val backupEligible: Boolean?,
    val backupState: Boolean?,
    val notes: String,
) {
    override fun toString(): String =
        "ActiveVaultPasskeyMaterial(uiKey=$uiKey, rpId=$rpId, credentialId=$credentialId)"
}

/** Where one credential's private key actually lives. */
internal enum class ActiveVaultPasskeyKeySource {
    /** Exportable PKCS#8 material decoded from the KDBX entry. */
    EXPORTABLE_IN_KDBX,

    /** Legacy protected-preference reference or AndroidKeyStore alias. */
    DEVICE_BOUND,

    MISSING,
}

internal object ActiveVaultPasskeyMaterialPolicy {
    /**
     * A protected-preference reference or a non-exportable alias is reported as
     * DEVICE_BOUND even when it is stored inside KDBX metadata. It must never be
     * resolved through the legacy device cache in the new mode.
     */
    fun sourceOf(passkey: PasskeyEntry): ActiveVaultPasskeyKeySource {
        val value = passkey.privateKeyAlias.trim()
        if (value.isEmpty()) return ActiveVaultPasskeyKeySource.MISSING
        if (PasskeyPrivateKeyStore.isProtectedReference(value)) {
            return ActiveVaultPasskeyKeySource.DEVICE_BOUND
        }
        return if (PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(value) != null) {
            ActiveVaultPasskeyKeySource.EXPORTABLE_IN_KDBX
        } else {
            // A raw value that is not decodable is an AndroidKeyStore alias or
            // corrupt material. Neither is usable without the legacy cache.
            ActiveVaultPasskeyKeySource.DEVICE_BOUND
        }
    }
}

/** Canonical KDBX shape for one passkey entry. */
internal object ActiveVaultPasskeyFields {
    const val FIELD_ITEM_TYPE = "MonicaItemType"
    const val ITEM_TYPE_VALUE = "PASSKEY"
    const val FIELD_MONICA_PASSKEY_CREDENTIAL_ID = "MonicaPasskeyCredentialId"
    const val FIELD_MONICA_PASSKEY_MODE = "MonicaPasskeyMode"
    const val FIELD_MONICA_PASSKEY_DATA = "MonicaPasskeyData"

    /** Must match the field the legacy KeePass-compat binding writer uses. */
    const val FIELD_MONICA_PASSKEY_BINDINGS = "MonicaPasskeyBindings"

    private val supportedAlgorithms = setOf(
        PasskeyEntry.ALGORITHM_ES256,
        PasskeyEntry.ALGORITHM_RS256,
        PasskeyEntry.ALGORITHM_PS256,
        PasskeyEntry.ALGORITHM_EDDSA,
    )

    fun validate(draft: ActiveVaultPasskeyDraft): String? {
        val credentialId = PasskeyCredentialIdCodec.normalize(draft.credentialId)
            ?: return "invalid-credential-id"
        if (PasskeyCredentialIdCodec.toWebAuthnId(credentialId).isNullOrBlank()) {
            return "invalid-credential-id"
        }
        if (PasskeyRpIdNormalizer.normalize(draft.rpId).isNullOrBlank()) return "invalid-rp-id"
        if (draft.userId.isBlank()) return "missing-user-handle"
        if (draft.userName.isBlank() && draft.userDisplayName.isBlank()) return "missing-user-name"
        if (draft.publicKeyAlgorithm !in supportedAlgorithms) return "unsupported-algorithm"
        val decoded = PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(draft.privateKeyPkcs8Base64)
            ?: return "invalid-private-key"
        if (!algorithmMatches(decoded.publicKeyAlgorithm, draft.publicKeyAlgorithm)) {
            return "algorithm-key-mismatch"
        }
        return null
    }

    fun create(draft: ActiveVaultPasskeyDraft): List<Pair<String, EntryValue>> {
        val passkey = draft.toPasskeyEntry()
        val normalizedCredentialId = PasskeyCredentialIdCodec.toWebAuthnId(draft.credentialId)
            ?: draft.credentialId
        val title = "${draft.rpName.trim().ifBlank { draft.rpId.trim() }} [Passkey]"
        val pairs = mutableListOf<Pair<String, EntryValue>>(
            "Title" to EntryValue.Plain(title),
            "UserName" to EntryValue.Plain(
                passkey.userName.ifBlank { passkey.userDisplayName }
            ),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString("")),
            "URL" to EntryValue.Plain(rpUrl(draft.rpId)),
            "Notes" to EntryValue.Plain(draft.notes),
            FIELD_ITEM_TYPE to EntryValue.Plain(ITEM_TYPE_VALUE),
            FIELD_MONICA_PASSKEY_CREDENTIAL_ID to EntryValue.Plain(normalizedCredentialId),
            FIELD_MONICA_PASSKEY_MODE to EntryValue.Plain(PasskeyEntry.MODE_KEEPASS_COMPAT),
            FIELD_MONICA_PASSKEY_DATA to EntryValue.Encrypted(
                EncryptedValue.fromString(KeePassPasskeySyncCodec.encode(passkey))
            ),
        )
        pairs += KeePassDxPasskeyCodec.buildCustomFieldPairs(
            passkey = passkey,
            exportPrivateKeyPem = { material -> PasskeyPrivateKeySupport.exportPem(material) },
        )
        return pairs
    }

    fun decode(entry: ActiveVaultEntry): PasskeyEntry? {
        val rawPayload = entry.customFields[FIELD_MONICA_PASSKEY_DATA].orEmpty()
        val rawCredentialId = entry.customFields[FIELD_MONICA_PASSKEY_CREDENTIAL_ID].orEmpty()
        if (rawPayload.isNotBlank()) {
            KeePassPasskeySyncCodec.decode(
                raw = rawPayload,
                databaseId = entry.databaseId,
                groupPath = entry.groupPath,
                groupUuid = null,
            )?.let { decoded ->
                return decoded.copy(
                    credentialId = rawCredentialId.ifBlank { decoded.credentialId },
                    userName = entry.userName.ifBlank { decoded.userName },
                    notes = entry.notes,
                    keepassDatabaseId = entry.databaseId,
                    keepassGroupPath = entry.groupPath,
                    passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT,
                )
            }
        }
        val decoded = KeePassDxPasskeyCodec.decode(
            getField = { name ->
                when (name) {
                    "Title" -> entry.title
                    "UserName" -> entry.userName
                    "Notes" -> entry.notes
                    else -> entry.customFields[name].orEmpty()
                }
            },
            title = entry.title,
            notes = entry.notes,
            databaseId = entry.databaseId,
            groupPath = entry.groupPath,
            groupUuid = null,
            createdAt = 0L,
            lastUsedAt = 0L,
            useCount = 0,
        ) ?: return null
        return decoded.copy(
            userName = entry.userName.ifBlank { decoded.userName },
            notes = entry.notes,
            keepassDatabaseId = entry.databaseId,
            keepassGroupPath = entry.groupPath,
            passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT,
        )
    }

    /**
     * The password-side binding record for [draft]. It mirrors the identity the
     * passkey entry itself is written with, so readers can match the two.
     */
    fun bindingFor(draft: ActiveVaultPasskeyDraft): PasskeyBinding = PasskeyBinding(
        credentialId = PasskeyCredentialIdCodec.toWebAuthnId(draft.credentialId) ?: draft.credentialId,
        rpId = PasskeyRpIdNormalizer.normalize(draft.rpId) ?: draft.rpId,
        rpName = draft.rpName.trim().ifBlank { draft.rpId.trim() },
        userName = draft.userName,
        userDisplayName = draft.userDisplayName.ifBlank { draft.userName },
    )

    /**
     * Adds the draft's binding to the target password entry inside one KDBX
     * mutation. The target must exist; a missing entry throws so the caller's
     * single commit aborts instead of persisting an unbound passkey.
     */
    fun bindToPasswordEntry(
        database: KeePassDatabase,
        draft: ActiveVaultPasskeyDraft,
    ): KeePassDatabase {
        val boundUuid = draft.boundPasswordEntryUuid ?: return database
        val targetUuid = runCatching { UUID.fromString(boundUuid) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid bind target UUID: $boundUuid")
        val currentBindings = KeePassNativeManagement.entryFieldValue(
            database = database,
            entryUuid = targetUuid,
            fieldName = FIELD_MONICA_PASSKEY_BINDINGS,
        ) ?: throw IllegalArgumentException("Bind target entry not found: $boundUuid")
        val merged = PasskeyBindingCodec.addBinding(currentBindings, bindingFor(draft))
        return KeePassNativeManagement.updateEntryFields(
            database = database,
            entryUuid = targetUuid,
            fields = mapOf(FIELD_MONICA_PASSKEY_BINDINGS to EntryValue.Plain(merged)),
        )
    }

    /** Verifies that the committed password entry carries this draft's binding. */
    fun verifyBinding(passwordEntry: ActiveVaultEntry, draft: ActiveVaultPasskeyDraft): Boolean {
        val raw = passwordEntry.customFields[FIELD_MONICA_PASSKEY_BINDINGS].orEmpty()
        if (raw.isBlank()) return false
        val expected = bindingFor(draft).credentialId
        return PasskeyBindingCodec.decodeList(raw).any { it.credentialId == expected }
    }

    fun verify(entry: ActiveVaultEntry, draft: ActiveVaultPasskeyDraft): Boolean {
        val decoded = decode(entry) ?: return false
        val expectedCredentialId = PasskeyCredentialIdCodec.normalize(draft.credentialId) ?: return false
        val actualCredentialId = PasskeyCredentialIdCodec.normalize(decoded.credentialId) ?: return false
        if (expectedCredentialId != actualCredentialId) return false
        if (!PasskeyRpIdNormalizer.isEquivalent(decoded.rpId, draft.rpId)) return false
        if (decoded.userId != draft.userId) return false
        if (!algorithmMatches(decoded.publicKeyAlgorithm, draft.publicKeyAlgorithm)) return false
        if (ActiveVaultPasskeyMaterialPolicy.sourceOf(decoded) !=
            ActiveVaultPasskeyKeySource.EXPORTABLE_IN_KDBX
        ) {
            return false
        }
        val expectedKey = PasskeyPrivateKeySupport.exportPkcs8Base64(draft.privateKeyPkcs8Base64)
            ?: return false
        val actualKey = PasskeyPrivateKeySupport.exportPkcs8Base64(decoded.privateKeyAlias)
            ?: return false
        return expectedKey == actualKey
    }

    fun rpUrl(rpId: String): String {
        val trimmed = rpId.trim()
        return when {
            trimmed.isBlank() -> ""
            "://" in trimmed -> trimmed
            else -> "https://$trimmed"
        }
    }

    private fun algorithmMatches(decoded: Int, requested: Int): Boolean =
        decoded == requested ||
            (decoded == PasskeyEntry.ALGORITHM_RS256 &&
                requested == PasskeyEntry.ALGORITHM_PS256)

    private fun ActiveVaultPasskeyDraft.toPasskeyEntry(): PasskeyEntry = PasskeyEntry(
        credentialId = PasskeyCredentialIdCodec.toWebAuthnId(credentialId) ?: credentialId,
        rpId = PasskeyRpIdNormalizer.normalize(rpId) ?: rpId,
        rpName = rpName.trim().ifBlank { rpId.trim() },
        userId = userId,
        userName = userName,
        userDisplayName = userDisplayName.ifBlank { userName },
        publicKeyAlgorithm = publicKeyAlgorithm,
        publicKey = publicKey,
        privateKeyAlias = privateKeyPkcs8Base64,
        createdAt = 0L,
        lastUsedAt = 0L,
        useCount = 0,
        isDiscoverable = isDiscoverable,
        isUserVerificationRequired = isUserVerificationRequired,
        signCount = 0L,
        backupEligible = backupEligible,
        backupState = backupState,
        notes = notes,
        passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT,
    )
}

/**
 * Lease-bound discovery and material reads over the live active KDBX decode.
 *
 * Every call revalidates through the authority, so lock, switch, expiry or a
 * source revision change after a candidate list was built cannot publish stale
 * credentials.
 */
internal class ActiveVaultPasskeyReader(
    private val authority: ActiveVaultAccessAuthority,
) {
    fun discover(
        lease: ActiveVaultLease,
        rpId: String,
        allowedCredentialIds: Set<String>,
    ): ActiveVaultReadResult<List<ActiveVaultPasskeyDiscoveryCandidate>> {
        val entries = when (val listed = authority.list(lease)) {
            is ActiveVaultReadResult.Failure -> return listed
            is ActiveVaultReadResult.Success -> listed.value
        }
        val rpCandidates = entries.mapNotNull { entry ->
            val passkey = ActiveVaultPasskeyFields.decode(entry) ?: return@mapNotNull null
            if (!PasskeyRpIdNormalizer.isEquivalent(passkey.rpId, rpId)) return@mapNotNull null
            if (ActiveVaultPasskeyMaterialPolicy.sourceOf(passkey) !=
                ActiveVaultPasskeyKeySource.EXPORTABLE_IN_KDBX
            ) {
                // A legacy device-bound credential is isolated, not migrated.
                return@mapNotNull null
            }
            entry to passkey
        }
        val filtered = if (allowedCredentialIds.isEmpty()) {
            rpCandidates.filter { (_, passkey) -> passkey.isDiscoverable }
        } else {
            rpCandidates.filter { (_, passkey) ->
                val normalized = PasskeyCredentialIdCodec.normalize(passkey.credentialId)
                normalized != null && normalized in allowedCredentialIds
            }
        }
        val candidates = ArrayList<ActiveVaultPasskeyDiscoveryCandidate>(filtered.size)
        val seenCredentialIds = HashSet<String>(filtered.size * 2)
        filtered.forEach { (entry, passkey) ->
            val normalizedCredentialId = PasskeyCredentialIdCodec.normalize(passkey.credentialId)
                ?: return@forEach
            if (!seenCredentialIds.add(normalizedCredentialId)) {
                // Two entries must never share one credential id; choosing one
                // would make discovery address the wrong credential.
                return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            }
            val id = ActiveVaultContentId.of(lease.databaseId, entry.uuid)
                ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            candidates += ActiveVaultPasskeyDiscoveryCandidate(
                uiKey = id.uiKey,
                credentialId = passkey.credentialId,
                rpId = passkey.rpId,
                rpName = passkey.rpName,
                userName = passkey.userName,
                userDisplayName = passkey.userDisplayName,
                isDiscoverable = passkey.isDiscoverable,
                algorithm = passkey.publicKeyAlgorithm,
            )
        }
        return when (val status = authority.leaseStatus(lease)) {
            is ActiveVaultReadResult.Failure -> status
            is ActiveVaultReadResult.Success -> ActiveVaultReadResult.Success(candidates)
        }
    }

    fun describe(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<ActiveVaultPasskeyDescriptor> {
        val (entry, passkey) = when (val resolved = resolveEntry(lease, uiKey)) {
            is ActiveVaultReadResult.Failure -> return resolved
            is ActiveVaultReadResult.Success -> resolved.value
        }
        return when (val status = authority.leaseStatus(lease)) {
            is ActiveVaultReadResult.Failure -> status
            is ActiveVaultReadResult.Success -> ActiveVaultReadResult.Success(
                ActiveVaultPasskeyDescriptor(
                    uiKey = uiKey,
                    nativeUuid = entry.uuid,
                    databaseId = entry.databaseId,
                    sourceRevision = lease.sourceRevision,
                    credentialId = passkey.credentialId,
                    rpId = passkey.rpId,
                    rpName = passkey.rpName,
                    userName = passkey.userName,
                    userDisplayName = passkey.userDisplayName,
                    isDiscoverable = passkey.isDiscoverable,
                    isUserVerificationRequired = passkey.isUserVerificationRequired,
                )
            )
        }
    }

    fun material(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<ActiveVaultPasskeyMaterial> {
        val (entry, passkey) = when (val resolved = resolveEntry(lease, uiKey)) {
            is ActiveVaultReadResult.Failure -> return resolved
            is ActiveVaultReadResult.Success -> resolved.value
        }
        val privateKeyPem = PasskeyPrivateKeySupport.exportPem(passkey.privateKeyAlias)
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        return when (val status = authority.leaseStatus(lease)) {
            is ActiveVaultReadResult.Failure -> status
            is ActiveVaultReadResult.Success -> ActiveVaultReadResult.Success(
                ActiveVaultPasskeyMaterial(
                    uiKey = uiKey,
                    nativeUuid = entry.uuid,
                    databaseId = entry.databaseId,
                    sourceRevision = lease.sourceRevision,
                    credentialId = passkey.credentialId,
                    rpId = passkey.rpId,
                    rpName = passkey.rpName,
                    userId = passkey.userId,
                    userName = passkey.userName,
                    userDisplayName = passkey.userDisplayName,
                    publicKeyAlgorithm = passkey.publicKeyAlgorithm,
                    publicKey = passkey.publicKey,
                    privateKeyPem = privateKeyPem,
                    isDiscoverable = passkey.isDiscoverable,
                    isUserVerificationRequired = passkey.isUserVerificationRequired,
                    signCount = passkey.signCount,
                    backupEligible = passkey.backupEligible,
                    backupState = passkey.backupState,
                    notes = passkey.notes,
                )
            )
        }
    }

    private fun resolveEntry(
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<Pair<ActiveVaultEntry, PasskeyEntry>> {
        val id = ActiveVaultContentId.parse(uiKey)
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        if (id.databaseId != lease.databaseId || id.subKey != null) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.CrossVaultRejected)
        }
        val entry = when (val detail = authority.detail(lease, id.nativeUuid)) {
            is ActiveVaultReadResult.Failure -> return detail
            is ActiveVaultReadResult.Success -> detail.value
        }
        val passkey = ActiveVaultPasskeyFields.decode(entry)
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        if (ActiveVaultPasskeyMaterialPolicy.sourceOf(passkey) !=
            ActiveVaultPasskeyKeySource.EXPORTABLE_IN_KDBX
        ) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        }
        return ActiveVaultReadResult.Success(entry to passkey)
    }
}

internal sealed interface ActiveVaultPasskeyCreateCommit {
    data class Committed(
        val databaseId: Long,
        val nativeUuid: String,
        val sourceRevision: String,
        val entries: List<ActiveVaultEntry>,
    ) : ActiveVaultPasskeyCreateCommit

    data class DurableNeedsRecovery(
        val databaseId: Long,
        val nativeUuid: String?,
        val sourceRevision: String?,
        val cause: String? = null,
    ) : ActiveVaultPasskeyCreateCommit

    data class NotCommitted(
        val failure: ActiveVaultFailure,
        val cause: String? = null,
    ) : ActiveVaultPasskeyCreateCommit
}

/** KDBX passkey create port; implementations must not write Room or preferences. */
internal interface ActiveVaultPasskeyCreatePort {
    suspend fun createPasskey(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
    ): ActiveVaultPasskeyCreateCommit
}

internal sealed interface ActiveVaultPasskeyWriteResult {
    data class Created(
        val identity: ActiveVaultContentId,
        val sourceRevision: String,
    ) : ActiveVaultPasskeyWriteResult

    data class Rejected(
        val failure: ActiveVaultWriteIdentityFailure,
        val retryable: Boolean,
        val cause: ActiveVaultFailure? = null,
        val detail: String? = null,
    ) : ActiveVaultPasskeyWriteResult
}

/**
 * Passkey creation over the active KDBX.
 *
 * Ordering mirrors the KDX-06-B writer: authority preflight (lock/expiry/read-only/
 * revision), blocking legacy state, one KDBX commit, read-back verification and a
 * post-commit lease check. No failure path produces an addressable identity.
 */
internal class ActiveVaultPasskeyWriteService(
    private val authority: ActiveVaultAccessAuthority,
    private val legacyStateSource: ActiveVaultLegacyStateSource,
    private val createPort: ActiveVaultPasskeyCreatePort,
) {
    suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
        onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
    ): ActiveVaultPasskeyWriteResult {
        val validation = ActiveVaultPasskeyFields.validate(draft)
        if (validation != null) {
            return rejected(ActiveVaultWriteIdentityFailure.InvalidRequest, detail = validation)
        }

        when (val preflight = authority.write(lease, ActiveVaultMutation.Add(draft.rpId))) {
            is ActiveVaultWriteResult.Committed -> return rejected(
                ActiveVaultWriteIdentityFailure.VerificationFailed,
                detail = "authority-faked-commit",
            )
            is ActiveVaultWriteResult.Aborted -> {
                if (preflight.failure != ActiveVaultFailure.WriteUnavailable) {
                    return rejected(
                        mapAuthorizationFailure(preflight.failure),
                        cause = preflight.failure,
                    )
                }
            }
        }

        val legacySnapshot = try {
            legacyStateSource.snapshot(lease.databaseId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                detail = error.javaClass.simpleName,
            )
        }
        if (legacySnapshot.databaseId != lease.databaseId) {
            return rejected(ActiveVaultWriteIdentityFailure.LegacyStateBlocked)
        }
        val legacyReport = ActiveVaultLegacyStateInspector.inspect(legacySnapshot)
        if (legacyReport.writeBlocked) {
            return rejected(
                ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                detail = "legacy-state-blocking",
            )
        }

        val commit = try {
            createPort.createPasskey(lease, draft)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                detail = error.javaClass.simpleName,
            )
        }

        return when (commit) {
            is ActiveVaultPasskeyCreateCommit.NotCommitted -> rejected(
                mapCommitFailure(commit.failure),
                cause = commit.failure,
                detail = commit.cause,
            )

            is ActiveVaultPasskeyCreateCommit.DurableNeedsRecovery -> rejected(
                ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
                detail = commit.cause,
            )

            is ActiveVaultPasskeyCreateCommit.Committed -> {
                if (commit.databaseId != lease.databaseId) {
                    return rejected(ActiveVaultWriteIdentityFailure.CrossVaultRejected)
                }
                if (commit.sourceRevision.isBlank() ||
                    commit.sourceRevision == lease.sourceRevision
                ) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.VerificationFailed,
                        detail = "revision-not-advanced",
                    )
                }
                val committed = commit.entries.filter { entry ->
                    entry.uuid.equals(commit.nativeUuid, ignoreCase = true)
                }
                if (committed.size != 1 ||
                    !ActiveVaultPasskeyFields.verify(committed.single(), draft)
                ) {
                    return rejected(
                        ActiveVaultWriteIdentityFailure.VerificationFailed,
                        detail = "committed-entry-mismatch",
                    )
                }
                if (draft.boundPasswordEntryUuid != null) {
                    val bound = commit.entries.firstOrNull { entry ->
                        entry.uuid.equals(draft.boundPasswordEntryUuid, ignoreCase = true)
                    }
                    if (bound == null || !ActiveVaultPasskeyFields.verifyBinding(bound, draft)) {
                        return rejected(
                            ActiveVaultWriteIdentityFailure.VerificationFailed,
                            detail = "committed-binding-mismatch",
                        )
                    }
                }
                val identity = ActiveVaultContentId.of(
                    databaseId = lease.databaseId,
                    nativeUuid = commit.nativeUuid,
                ) ?: return rejected(ActiveVaultWriteIdentityFailure.VerificationFailed)

                // A clean write changes the source revision, so SourceChanged is
                // expected. Lock/expiry/session replacement must still suppress
                // publication.
                val postCommit = authority.leaseStatus(lease)
                if (postCommit is ActiveVaultReadResult.Failure &&
                    postCommit.failure != ActiveVaultFailure.SourceChanged
                ) {
                    return rejected(
                        mapAuthorizationFailure(postCommit.failure),
                        cause = postCommit.failure,
                    )
                }

                val rebaseFailure = onCommitted(commit.sourceRevision, commit.entries)
                if (rebaseFailure != null) {
                    return ActiveVaultPasskeyWriteResult.Rejected(
                        failure = rebaseFailure,
                        retryable = false,
                        detail = "post-commit-rebase",
                    )
                }
                ActiveVaultPasskeyWriteResult.Created(
                    identity = identity,
                    sourceRevision = commit.sourceRevision,
                )
            }
        }
    }

    private fun rejected(
        failure: ActiveVaultWriteIdentityFailure,
        cause: ActiveVaultFailure? = null,
        detail: String? = null,
    ): ActiveVaultPasskeyWriteResult.Rejected =
        ActiveVaultPasskeyWriteResult.Rejected(
            failure = failure,
            retryable = failure.retryable,
            cause = cause,
            detail = detail,
        )

    private fun mapAuthorizationFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultWriteIdentityFailure = when (failure) {
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.UnknownLease,
        ActiveVaultFailure.RequestCompleted,
        ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

        ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        ActiveVaultFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultFailure.EntryNotFound -> ActiveVaultWriteIdentityFailure.EntryNotFound
        ActiveVaultFailure.InvalidRequest -> ActiveVaultWriteIdentityFailure.InvalidRequest
        else -> ActiveVaultWriteIdentityFailure.Denied
    }

    private fun mapCommitFailure(
        failure: ActiveVaultFailure,
    ): ActiveVaultWriteIdentityFailure = when (failure) {
        ActiveVaultFailure.Locked,
        ActiveVaultFailure.Expired,
        ActiveVaultFailure.UnknownLease,
        ActiveVaultFailure.RequestCompleted,
        ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked

        ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
        ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
        ActiveVaultFailure.CrossVaultRejected ->
            ActiveVaultWriteIdentityFailure.CrossVaultRejected
        ActiveVaultFailure.EntryNotFound -> ActiveVaultWriteIdentityFailure.EntryNotFound
        ActiveVaultFailure.InvalidRequest -> ActiveVaultWriteIdentityFailure.Denied
        else -> ActiveVaultWriteIdentityFailure.WriteFailed
    }
}
