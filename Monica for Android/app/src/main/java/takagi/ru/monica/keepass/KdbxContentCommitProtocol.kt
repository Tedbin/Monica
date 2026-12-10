package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import java.util.Locale
import java.util.UUID

/**
 * Content-aware commit protocol for the single KDBX writer.
 *
 * The transaction itself only knows a [KdbxMutationPlan]. This protocol
 * classifies the persisted content change (password, OTP, note, card wallet,
 * passkey, attachment, Steam), binds it to the native KDBX entry UUID and
 * records a stable projection key in the durable recovery payload.
 *
 * Nothing here allocates or accepts a Room row id. Classification reads raw
 * KDBX metadata only: field names, plain values and attachment references.
 * Encrypted field values are never decrypted by the protocol.
 */
internal enum class KdbxContentKind {
    PASSWORD,
    OTP,
    NOTE,
    CARD_WALLET,
    PASSKEY,
    ATTACHMENT,
    STEAM,
    ;

    val requiresSpecialBinding: Boolean
        get() = this == PASSKEY || this == ATTACHMENT || this == STEAM

    companion object {
        fun fromWritableKind(kind: ActiveVaultWritableKind): KdbxContentKind = when (kind) {
            ActiveVaultWritableKind.PASSWORD -> PASSWORD
            ActiveVaultWritableKind.TOTP -> OTP
            ActiveVaultWritableKind.NOTE -> NOTE
            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> CARD_WALLET
        }

        fun fromContentKind(kind: ActiveVaultContentKind): KdbxContentKind? = when (kind) {
            ActiveVaultContentKind.PASSWORD -> PASSWORD
            ActiveVaultContentKind.TOTP -> OTP
            ActiveVaultContentKind.NOTE -> NOTE
            ActiveVaultContentKind.BANK_CARD,
            ActiveVaultContentKind.DOCUMENT,
            ActiveVaultContentKind.BILLING_ADDRESS,
            ActiveVaultContentKind.PAYMENT_ACCOUNT -> CARD_WALLET
            ActiveVaultContentKind.PASSKEY -> PASSKEY
            ActiveVaultContentKind.UNKNOWN -> null
        }
    }
}

internal enum class KdbxContentOperation {
    CREATE,
    UPDATE,
    DELETE,
}

internal fun ActiveVaultWritableKind.toKdbxContentKind(): KdbxContentKind =
    KdbxContentKind.fromWritableKind(this)

internal fun ActiveVaultContentKind.toKdbxContentKind(): KdbxContentKind? =
    KdbxContentKind.fromContentKind(this)

/**
 * The content-specific identity that must survive the commit and its recovery.
 *
 * [identity] is always a native KDBX UUID (optionally with a child sub-key).
 * A Room row id, `room:` alias or numeric key cannot be represented here.
 */
internal sealed interface KdbxContentBinding {
    data object None : KdbxContentBinding

    data class Passkey(
        /** Public credential id when the caller could supply it; never a secret. */
        val credentialId: String? = null,
        val targetPasswordNativeUuid: String? = null,
    ) : KdbxContentBinding

    data class Attachment(
        val attachmentIds: List<String>,
    ) : KdbxContentBinding

    data class Steam(
        val maFileAttachmentId: String? = null,
    ) : KdbxContentBinding
}

internal data class KdbxContentCommitDescriptor(
    val kind: KdbxContentKind,
    val identity: ActiveVaultContentId,
    val operation: KdbxContentOperation,
    val binding: KdbxContentBinding = KdbxContentBinding.None,
) {
    init {
        validate()
    }

    /**
     * Stable, non-secret key for idempotent projection replay. Restarting the
     * process must produce the same key for the same committed content.
     */
    val projectionKey: String
        get() = "${identity.uiKey}#${kind.name.lowercase(Locale.ROOT)}"

    fun toRecoveryDescriptor(): WriteRecoveryDescriptor.ContentCommit =
        WriteRecoveryDescriptor.ContentCommit(
            contentKind = kind.name,
            databaseId = identity.databaseId,
            nativeUuid = identity.nativeUuid,
            subKey = identity.subKey,
            operation = operation.name,
            projectionKey = projectionKey,
            credentialId = (binding as? KdbxContentBinding.Passkey)?.credentialId,
            targetPasswordNativeUuid =
                (binding as? KdbxContentBinding.Passkey)?.targetPasswordNativeUuid,
            attachmentIds = (binding as? KdbxContentBinding.Attachment)?.attachmentIds.orEmpty(),
            maFileAttachmentId = (binding as? KdbxContentBinding.Steam)?.maFileAttachmentId,
        )

    fun withBinding(binding: KdbxContentBinding): KdbxContentCommitDescriptor =
        copy(binding = binding)

    private fun validate() {
        if (identity.databaseId <= 0L) {
            throw KdbxContentProtocolViolation("identity-database-id")
        }
        if (runCatching { UUID.fromString(identity.nativeUuid) }.isFailure) {
            throw KdbxContentProtocolViolation("identity-native-uuid")
        }
        when (kind) {
            KdbxContentKind.PASSKEY -> if (binding !is KdbxContentBinding.Passkey) {
                throw KdbxContentProtocolViolation("passkey-binding-required")
            }
            KdbxContentKind.ATTACHMENT -> {
                val attachment = binding as? KdbxContentBinding.Attachment
                    ?: throw KdbxContentProtocolViolation("attachment-binding-required")
                if (attachment.attachmentIds.isEmpty()) {
                    throw KdbxContentProtocolViolation("attachment-id-required")
                }
            }
            KdbxContentKind.STEAM -> if (binding !is KdbxContentBinding.Steam) {
                throw KdbxContentProtocolViolation("steam-binding-required")
            }
            KdbxContentKind.PASSWORD,
            KdbxContentKind.OTP,
            KdbxContentKind.NOTE,
            KdbxContentKind.CARD_WALLET -> if (binding != KdbxContentBinding.None) {
                throw KdbxContentProtocolViolation("binding-not-allowed")
            }
        }
        val passkey = binding as? KdbxContentBinding.Passkey
        if (passkey?.credentialId != null && passkey.credentialId.isBlank()) {
            throw KdbxContentProtocolViolation("passkey-credential-id")
        }
        if (passkey?.targetPasswordNativeUuid != null &&
            runCatching { UUID.fromString(passkey.targetPasswordNativeUuid) }.isFailure
        ) {
            throw KdbxContentProtocolViolation("passkey-target-uuid")
        }
    }

    companion object {
        fun create(
            kind: KdbxContentKind,
            databaseId: Long,
            nativeUuid: String,
            binding: KdbxContentBinding = KdbxContentBinding.None,
        ): KdbxContentCommitDescriptor = build(
            kind = kind,
            databaseId = databaseId,
            nativeUuid = nativeUuid,
            operation = KdbxContentOperation.CREATE,
            binding = binding,
        )

        fun update(
            kind: KdbxContentKind,
            databaseId: Long,
            nativeUuid: String,
            binding: KdbxContentBinding = KdbxContentBinding.None,
        ): KdbxContentCommitDescriptor = build(
            kind = kind,
            databaseId = databaseId,
            nativeUuid = nativeUuid,
            operation = KdbxContentOperation.UPDATE,
            binding = binding,
        )

        fun delete(
            kind: KdbxContentKind,
            databaseId: Long,
            nativeUuid: String,
            binding: KdbxContentBinding = KdbxContentBinding.None,
        ): KdbxContentCommitDescriptor = build(
            kind = kind,
            databaseId = databaseId,
            nativeUuid = nativeUuid,
            operation = KdbxContentOperation.DELETE,
            binding = binding,
        )

        fun fromRecoveryDescriptor(
            descriptor: WriteRecoveryDescriptor,
        ): KdbxContentCommitDescriptor? = when (descriptor) {
            is WriteRecoveryDescriptor.ContentCommit -> runCatching {
                val identity = ActiveVaultContentId.of(
                    databaseId = descriptor.databaseId,
                    nativeUuid = descriptor.nativeUuid,
                    subKey = descriptor.subKey,
                ) ?: return null
                val kind = KdbxContentKind.valueOf(descriptor.contentKind)
                val operation = KdbxContentOperation.valueOf(descriptor.operation)
                val binding = when (kind) {
                    KdbxContentKind.PASSKEY -> KdbxContentBinding.Passkey(
                        credentialId = descriptor.credentialId,
                        targetPasswordNativeUuid = descriptor.targetPasswordNativeUuid,
                    )
                    KdbxContentKind.ATTACHMENT -> KdbxContentBinding.Attachment(
                        attachmentIds = descriptor.attachmentIds,
                    )
                    KdbxContentKind.STEAM -> KdbxContentBinding.Steam(
                        maFileAttachmentId = descriptor.maFileAttachmentId,
                    )
                    KdbxContentKind.PASSWORD,
                    KdbxContentKind.OTP,
                    KdbxContentKind.NOTE,
                    KdbxContentKind.CARD_WALLET -> KdbxContentBinding.None
                }
                KdbxContentCommitDescriptor(kind, identity, operation, binding)
            }.getOrNull()

            is WriteRecoveryDescriptor.PasskeyCreateBind -> {
                // The target password UUID is not the passkey entry identity.
                // Without the passkey's own native UUID the descriptor stays
                // revision-bound instead of binding to a foreign entry.
                val uuid = descriptor.passkeyNativeUuid ?: return null
                runCatching {
                    val identity = ActiveVaultContentId.of(descriptor.databaseId, uuid)
                        ?: return null
                    KdbxContentCommitDescriptor(
                        kind = KdbxContentKind.PASSKEY,
                        identity = identity,
                        operation = KdbxContentOperation.CREATE,
                        binding = KdbxContentBinding.Passkey(
                            credentialId = descriptor.passkeyCredentialId,
                            targetPasswordNativeUuid = descriptor.targetPasswordNativeUuid,
                        ),
                    )
                }.getOrNull()
            }

            is WriteRecoveryDescriptor.CredentialChange -> null
        }

        private fun build(
            kind: KdbxContentKind,
            databaseId: Long,
            nativeUuid: String,
            operation: KdbxContentOperation,
            binding: KdbxContentBinding,
        ): KdbxContentCommitDescriptor {
            val identity = ActiveVaultContentId.of(databaseId, nativeUuid)
                ?: throw KdbxContentProtocolViolation("identity-native-uuid")
            return KdbxContentCommitDescriptor(kind, identity, operation, binding)
        }
    }
}

internal class KdbxContentProtocolViolation(val code: String) : IllegalStateException(code)

internal data class KdbxContentClassification(
    val kind: KdbxContentKind,
    val operation: KdbxContentOperation,
    val identity: ActiveVaultContentId,
    val binding: KdbxContentBinding,
    val changedNativeUuids: List<String> = listOf(identity.nativeUuid),
    /** True when MonicaItemType/MonicaTotpData explicitly declares an OTP row. */
    val hasExplicitOtpMarker: Boolean = false,
) {
    fun toDescriptor(): KdbxContentCommitDescriptor = KdbxContentCommitDescriptor(
        kind = kind,
        identity = identity,
        operation = operation,
        binding = binding,
    )
}

/**
 * Derives the content kind from the actual base/candidate KDBX delta.
 *
 * The classifier intentionally reads only field names, plain values and
 * attachment references, so it never decrypts an entry secret. The plan result
 * is used as a hint for encrypted-only updates; without that hint a password
 * change is still classified through the durable content descriptor supplied
 * by the write bridge.
 */
internal object KdbxContentCommitClassifier {
    private val walletMarkers = setOf(
        "BANK_CARD",
        "DOCUMENT",
        "BILLING_ADDRESS",
        "PAYMENT_ACCOUNT",
    )
    private val passkeyFields = setOf(
        "kpex_passkey_username",
        "kpex_passkey_private_key_pem",
        "kpex_passkey_credential_id",
        "kpex_passkey_user_handle",
        "kpex_passkey_relying_party",
        "monicapasskeycredentialid",
        "monicapasskeydata",
        "monicapasskeymode",
    )
    private val steamMarkerField = "monica.type"
    private val steamMarkerValue = "steam_mafile_v1"
    private val steamPendingMarkerValue = "steam_mafile_pending_v1"

    fun classify(
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<*>,
    ): KdbxContentClassification? {
        val databaseId = session.database.id
        if (databaseId <= 0L) return null
        val base = snapshot(session.keePassDatabase)
        val updated = snapshot(plan.updatedDatabase)
        val changed = changedUuids(base, updated, resultUuid(plan.result))
        if (changed.isEmpty()) return null

        val classifications = changed.mapNotNull { uuid ->
            val before = base[uuid]
            val after = updated[uuid]
            if (before == null && after == null) return@mapNotNull null
            val identity = ActiveVaultContentId.of(databaseId, uuid) ?: return@mapNotNull null
            val operation = when {
                before == null -> KdbxContentOperation.CREATE
                after == null -> KdbxContentOperation.DELETE
                else -> KdbxContentOperation.UPDATE
            }
            val meta = after ?: before ?: return@mapNotNull null
            val addedAttachments = after?.attachmentIds.orEmpty() - before?.attachmentIds.orEmpty()
            val removedAttachments = before?.attachmentIds.orEmpty() -
                after?.attachmentIds.orEmpty()
            val attachmentChanged =
                before?.attachmentIds.orEmpty().toSet() != after?.attachmentIds.orEmpty().toSet()
            val kind = kindOf(meta, operation, attachmentChanged)
            val binding = bindingOf(kind, meta, addedAttachments + removedAttachments)
            val itemType = meta.plainValue("MonicaItemType")?.uppercase(Locale.ROOT)
            val explicitOtpMarker = itemType == "TOTP" || itemType == "OTP" ||
                meta.hasField("MonicaTotpData")
            KdbxContentClassification(
                kind = kind,
                operation = operation,
                identity = identity,
                binding = binding,
                changedNativeUuids = listOf(identity.nativeUuid),
                hasExplicitOtpMarker = explicitOtpMarker,
            )
        }
        if (classifications.isEmpty()) return null

        val ordered = classifications.sortedWith(
            compareBy<KdbxContentClassification> { priority(it.kind) }
                .thenBy { it.identity.nativeUuid },
        )
        val primary = ordered.first()
        return primary.copy(
            changedNativeUuids = ordered.map { it.identity.nativeUuid }.distinct(),
        )
    }

    /**
     * Detects a natural-key duplicate in the current base revision for a
     * special binding. It prevents a restarted Steam/Passkey import from
     * creating a second entry with a fresh UUID for the same account or
     * credential. Generic content is intentionally not deduplicated: users may
     * legitimately create two entries with the same title.
     */
    fun hasExistingSpecialBinding(
        database: KeePassDatabase,
        databaseId: Long,
        descriptor: KdbxContentCommitDescriptor,
    ): Boolean {
        if (descriptor.identity.databaseId != databaseId) return false
        if (descriptor.operation != KdbxContentOperation.CREATE) return false
        val binding = descriptor.binding
        val entries = snapshot(database).values
        return when (binding) {
            is KdbxContentBinding.Steam -> {
                val target = binding.maFileAttachmentId ?: return false
                entries.any { meta ->
                    meta.hasSteamMarker() && meta.maFileAttachmentId() == target
                }
            }
            is KdbxContentBinding.Passkey -> {
                val target = binding.credentialId ?: return false
                entries.any { meta ->
                    meta.hasPasskeyFields() &&
                        (meta.plainValue("MonicaPasskeyCredentialId")
                            ?: meta.plainValue(KeePassDxPasskeyCodec.FIELD_CREDENTIAL_ID)) == target
                }
            }
            is KdbxContentBinding.Attachment,
            KdbxContentBinding.None -> false
        }
    }

    private fun priority(kind: KdbxContentKind): Int = when (kind) {
        KdbxContentKind.STEAM -> 0
        KdbxContentKind.PASSKEY -> 1
        KdbxContentKind.ATTACHMENT -> 2
        KdbxContentKind.CARD_WALLET -> 3
        KdbxContentKind.NOTE -> 4
        KdbxContentKind.OTP -> 5
        KdbxContentKind.PASSWORD -> 6
    }

    private fun kindOf(
        meta: EntryMeta,
        operation: KdbxContentOperation,
        attachmentChanged: Boolean,
    ): KdbxContentKind {
        val marker = meta.plainValue(steamMarkerField)
        if (marker.equals(steamMarkerValue, ignoreCase = true) ||
            marker.equals(steamPendingMarkerValue, ignoreCase = true)
        ) {
            return KdbxContentKind.STEAM
        }
        if (meta.fieldNames.any { it in passkeyFields }) {
            return KdbxContentKind.PASSKEY
        }
        if (attachmentChanged && operation != KdbxContentOperation.DELETE) {
            return KdbxContentKind.ATTACHMENT
        }
        val itemType = meta.plainValue("MonicaItemType")?.uppercase(Locale.ROOT)
        if (itemType in walletMarkers) {
            return KdbxContentKind.CARD_WALLET
        }
        if (itemType == "NOTE" || meta.hasField("MonicaItemNotes")) {
            return KdbxContentKind.NOTE
        }
        if (itemType == "PASSWORD") {
            return KdbxContentKind.PASSWORD
        }
        if (itemType == "TOTP" || itemType == "OTP" || meta.hasField("MonicaTotpData")) {
            return KdbxContentKind.OTP
        }
        // A password entry may legitimately carry an accompanying OTP. Mirror
        // the row classifier: an explicit URL wins over supplementary OTP
        // fields, so the declared PASSWORD descriptor matches the observation.
        if (itemType.isNullOrBlank() && !meta.plainValue("URL").isNullOrBlank()) {
            return KdbxContentKind.PASSWORD
        }
        if (meta.fieldNames.any(KeePassTotpCodec::isOtpField)) {
            return KdbxContentKind.OTP
        }
        return KdbxContentKind.PASSWORD
    }

    private fun bindingOf(
        kind: KdbxContentKind,
        meta: EntryMeta,
        changedAttachments: List<String>,
    ): KdbxContentBinding = when (kind) {
        KdbxContentKind.PASSKEY -> KdbxContentBinding.Passkey(
            credentialId = meta.plainValue("MonicaPasskeyCredentialId")
                ?: meta.plainValue(KeePassDxPasskeyCodec.FIELD_CREDENTIAL_ID),
        )
        KdbxContentKind.ATTACHMENT -> KdbxContentBinding.Attachment(
            attachmentIds = (changedAttachments.takeIf { it.isNotEmpty() }
                ?: meta.attachmentIds).distinct(),
        )
        KdbxContentKind.STEAM -> KdbxContentBinding.Steam(
            maFileAttachmentId = meta.maFileAttachmentId(),
        )
        KdbxContentKind.PASSWORD,
        KdbxContentKind.OTP,
        KdbxContentKind.NOTE,
        KdbxContentKind.CARD_WALLET -> KdbxContentBinding.None
    }

    private fun resultUuid(result: Any?): String? {
        val raw = when (result) {
            is UUID -> result.toString()
            is String -> result
            else -> null
        } ?: return null
        return runCatching { UUID.fromString(raw.trim()).toString() }.getOrNull()
    }

    private fun changedUuids(
        base: Map<String, EntryMeta>,
        updated: Map<String, EntryMeta>,
        resultUuid: String?,
    ): Set<String> {
        val changed = linkedSetOf<String>()
        base.keys.filterNot { it in updated }.forEach(changed::add)
        updated.keys.filterNot { it in base }.forEach(changed::add)
        base.keys.filter { it in updated }.forEach { uuid ->
            val before = base.getValue(uuid)
            val after = updated.getValue(uuid)
            if (before.metadataSignature() != after.metadataSignature()) {
                changed += uuid
            }
        }
        // Password/OTP/Passkey/Steam edits may change only encrypted values.
        // The write bridge's committed identity is the authoritative hint.
        if (resultUuid != null &&
            resultUuid in updated &&
            resultUuid !in changed
        ) {
            changed += resultUuid
        }
        return changed
    }

    private fun snapshot(database: KeePassDatabase): Map<String, EntryMeta> {
        val entries = LinkedHashMap<String, EntryMeta>()
        fun visit(group: Group) {
            group.entries.forEach { entry ->
                val meta = entry.toMeta()
                entries[meta.uuid] = meta
            }
            group.groups.forEach(::visit)
        }
        visit(database.content.group)
        return entries
    }

    private fun Entry.toMeta(): EntryMeta {
        val plain = LinkedHashMap<String, String>()
        val names = LinkedHashSet<String>()
        fields.entries.forEach { (name, value) ->
            names += name.lowercase(Locale.ROOT)
            if (value is EntryValue.Plain) {
                plain[name] = value.content
            } else if (name.equals(KeePassDxPasskeyCodec.FIELD_CREDENTIAL_ID, true) ||
                name.equals("MonicaPasskeyCredentialId", true)
            ) {
                // The WebAuthn credential id is a public identifier, not key
                // material. Reading it keeps duplicate Passkey detection
                // exact without touching private-key or password fields.
                runCatching { value.content }.getOrNull()?.let { plain[name] = it }
            }
        }
        return EntryMeta(
            uuid = uuid.toString(),
            plain = plain,
            fieldNames = names,
            attachmentIds = binaries.map { reference ->
                ActiveVaultAttachmentIds.encode(reference.hash.hex(), reference.name)
            },
            attachmentNames = binaries.map { it.name },
        )
    }

    private data class EntryMeta(
        val uuid: String,
        val plain: Map<String, String>,
        val fieldNames: Set<String>,
        val attachmentIds: List<String>,
        val attachmentNames: List<String>,
    ) {
        fun plainValue(name: String): String? =
            plain.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        fun hasField(name: String): Boolean =
            name.lowercase(Locale.ROOT) in fieldNames

        fun hasSteamMarker(): Boolean {
            val marker = plainValue(steamMarkerField) ?: return false
            return marker.equals(steamMarkerValue, ignoreCase = true) ||
                marker.equals(steamPendingMarkerValue, ignoreCase = true)
        }

        fun hasPasskeyFields(): Boolean = fieldNames.any { it in passkeyFields }

        fun maFileAttachmentId(): String? {
            val index = attachmentNames.indexOfFirst { name ->
                name.trim().lowercase(Locale.ROOT).endsWith(".mafile")
            }
            return if (index >= 0) attachmentIds.getOrNull(index) else attachmentIds.firstOrNull()
        }

        fun metadataSignature(): ContentSignature =
            ContentSignature(
                plain = plain.mapKeys { it.key.lowercase(Locale.ROOT) }.toSortedMap(),
                fieldNames = fieldNames.toSortedSet(),
                attachmentIds = attachmentIds.sorted(),
            )
    }

    private data class ContentSignature(
        val plain: Map<String, String>,
        val fieldNames: Set<String>,
        val attachmentIds: List<String>,
    )
}

internal object KdbxContentCommitProtocol {
    /**
     * Classifies or validates the plan content and returns a plan carrying the
     * effective descriptor and a durable recovery payload.
     *
     * A plan that does not declare a descriptor and produces no visible content
     * delta (for example a database metadata write) is left untouched.
     */
    fun <T> coordinate(
        session: KdbxLoadedSession,
        plan: KdbxMutationPlan<T>,
    ): KdbxMutationPlan<T> {
        val declared = plan.contentCommit
        val classification = try {
            KdbxContentCommitClassifier.classify(session, plan)
        } catch (error: Throwable) {
            if (declared != null) {
                throw KdbxContentProtocolViolation("classification-unavailable")
            }
            null
        }
        if (declared == null && classification == null) return plan

        val effective = when {
            declared == null -> requireNotNull(classification).toDescriptor()
            classification == null -> declared
            else -> merge(declared, classification)
        }
        if (KdbxContentCommitClassifier.hasExistingSpecialBinding(
                database = session.keePassDatabase,
                databaseId = session.database.id,
                descriptor = effective,
            )
        ) {
            throw KdbxContentProtocolViolation("content-already-exists")
        }
        return plan.copy(
            contentCommit = effective,
            recoveryDescriptor = plan.recoveryDescriptor ?: effective.toRecoveryDescriptor(),
        )
    }

    private fun merge(
        declared: KdbxContentCommitDescriptor,
        classification: KdbxContentClassification,
    ): KdbxContentCommitDescriptor {
        if (declared.kind != classification.kind) {
            // A password may carry an accompanying OTP without an explicit OTP
            // marker. Both descriptors use binding None, so the caller's
            // declared kind remains authoritative in that ambiguous case.
            val ambiguousPasswordOtp = !classification.hasExplicitOtpMarker &&
                (
                    (declared.kind == KdbxContentKind.PASSWORD &&
                        classification.kind == KdbxContentKind.OTP) ||
                        (declared.kind == KdbxContentKind.OTP &&
                            classification.kind == KdbxContentKind.PASSWORD)
                    )
            if (!ambiguousPasswordOtp) {
                throw KdbxContentProtocolViolation("content-kind-mismatch")
            }
        }
        if (declared.identity != classification.identity) {
            throw KdbxContentProtocolViolation("content-identity-mismatch")
        }
        if (declared.operation != classification.operation) {
            throw KdbxContentProtocolViolation(
                if (declared.operation == KdbxContentOperation.CREATE) {
                    "content-already-exists"
                } else {
                    "content-operation-mismatch"
                },
            )
        }
        return declared.withBinding(mergeBindings(declared.binding, classification.binding))
    }

    private fun mergeBindings(
        declared: KdbxContentBinding,
        observed: KdbxContentBinding,
    ): KdbxContentBinding = when {
        declared is KdbxContentBinding.Passkey && observed is KdbxContentBinding.Passkey ->
            KdbxContentBinding.Passkey(
                credentialId = declared.credentialId ?: observed.credentialId,
                targetPasswordNativeUuid = declared.targetPasswordNativeUuid
                    ?: observed.targetPasswordNativeUuid,
            )
        declared is KdbxContentBinding.Attachment && observed is KdbxContentBinding.Attachment ->
            KdbxContentBinding.Attachment(
                attachmentIds = (declared.attachmentIds + observed.attachmentIds).distinct(),
            )
        declared is KdbxContentBinding.Steam && observed is KdbxContentBinding.Steam ->
            KdbxContentBinding.Steam(
                maFileAttachmentId = declared.maFileAttachmentId
                    ?: observed.maFileAttachmentId,
            )
        declared != KdbxContentBinding.None -> declared
        else -> observed
    }
}
