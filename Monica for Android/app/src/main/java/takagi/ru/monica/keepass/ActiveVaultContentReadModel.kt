package takagi.ru.monica.keepass

import java.util.Locale
import java.util.UUID

/**
 * Content kind of one active-vault index row.
 *
 * The value is derived from KDBX fields only. A Room row, a Room primary key or
 * a legacy local-storage marker can never choose or produce this value.
 */
internal enum class ActiveVaultContentKind {
    PASSWORD,
    TOTP,
    NOTE,
    BANK_CARD,
    DOCUMENT,
    BILLING_ADDRESS,
    PAYMENT_ACCOUNT,
    PASSKEY,
    UNKNOWN;

    companion object {
        fun fromMarker(raw: String): ActiveVaultContentKind? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/**
 * Stable identity for one active-vault content row.
 *
 * [nativeUuid] is the KDBX entry UUID and is the only canonical identity in the
 * new read path. [uiKey] is the presentation key handed to a future UI; it is
 * derived from the native UUID and the active database id, never from a Room
 * row id. [subKey] is reserved for content that is embedded in a parent entry
 * (for example an embedded wallet field); KDX-05-A does not project those rows
 * yet, but the identity format is fixed so they cannot later collide with the
 * parent entry.
 */
internal data class ActiveVaultContentId(
    val databaseId: Long,
    val nativeUuid: String,
    val subKey: String? = null,
) {
    val uiKey: String
        get() = buildString {
            append(PREFIX)
            append(':')
            append(databaseId)
            append(':')
            append(nativeUuid)
            if (subKey != null) {
                append('#')
                append(hex(subKey))
            }
        }

    companion object {
        private const val PREFIX = "kdbx"

        /** Returns null for blank ids, malformed UUIDs and non-positive database ids. */
        fun of(databaseId: Long, nativeUuid: String, subKey: String? = null): ActiveVaultContentId? {
            if (databaseId <= 0L) return null
            val canonical = runCatching { UUID.fromString(nativeUuid.trim()).toString() }.getOrNull()
                ?: return null
            if (subKey != null && subKey.isBlank()) return null
            return ActiveVaultContentId(
                databaseId = databaseId,
                nativeUuid = canonical,
                subKey = subKey,
            )
        }

        /**
         * Accepts only the active-vault key format. Legacy Room ids (`42`),
         * `room:` aliases and arbitrary strings are rejected, so a stale UI
         * identity cannot be silently resolved against the old projection.
         */
        fun parse(raw: String): ActiveVaultContentId? {
            if (!raw.startsWith("$PREFIX:")) return null
            val body = raw.removePrefix("$PREFIX:")
            val separator = body.indexOf('#')
            val base = if (separator >= 0) body.substring(0, separator) else body
            val subKey = if (separator >= 0) decodeHex(body.substring(separator + 1)) else null
            if (separator >= 0 && subKey == null) return null
            val parts = base.split(':')
            if (parts.size != 2) return null
            val databaseId = parts[0].toLongOrNull() ?: return null
            return of(databaseId, parts[1], subKey)
        }

        private fun hex(value: String): String =
            value.toByteArray(Charsets.UTF_8).joinToString(separator = "") { byte ->
                "%02x".format(byte.toInt() and 0xff)
            }

        private fun decodeHex(value: String): String? {
            if (value.isEmpty() || value.length % 2 != 0) return null
            val bytes = ByteArray(value.length / 2)
            for (index in bytes.indices) {
                val high = value[index * 2].digitToIntOrNull(16) ?: return null
                val low = value[index * 2 + 1].digitToIntOrNull(16) ?: return null
                bytes[index] = ((high shl 4) or low).toByte()
            }
            return runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }
}

/**
 * Metadata-only index row.
 *
 * Passwords, notes bodies, OTP secrets and wallet values are deliberately not
 * copied here. Detail reads stay behind [ActiveVaultContentReader] and a live
 * lease, so a retained index cannot recover a secret after the session ends.
 */
internal data class ActiveVaultContentIndexRow(
    val id: ActiveVaultContentId,
    val kind: ActiveVaultContentKind,
    val title: String,
    val subtitle: String,
    val groupPath: String,
    val isFavorite: Boolean,
    val fieldLabels: List<String>,
    val otpAvailable: Boolean = false,
    val url: String = "",
    val urls: List<String> = emptyList(),
    val searchableUrls: String = "",
    val hasAttachments: Boolean = false,
    val isGroupCover: Boolean = false,
    val appName: String = "",
    val appPackageName: String = "",
    /** Manual stack membership persisted as a KDBX custom-field marker. */
    val manualStackGroupId: String? = null,
    /** Entry opted out of stacking; it must always render as its own row. */
    val neverStack: Boolean = false,
    val creationTimeMillis: Long = 0L,
    val lastModificationTimeMillis: Long = 0L,
    val customIconUuid: String? = null,
    val groupUuid: String? = null,
    val isInRecycleBin: Boolean = false,
) {
    val uiKey: String get() = id.uiKey

    fun matches(query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return true
        return buildString {
            append(title)
            append('\n')
            append(subtitle)
            append('\n')
            append(kind.name)
            append('\n')
            append(groupPath)
            append('\n')
            append(searchableUrls)
            fieldLabels.forEach { label ->
                append('\n')
                append(label)
            }
        }.contains(needle, ignoreCase = true)
    }
}

internal fun ActiveVaultContentIndexRow.belongsToAuthenticatorList(): Boolean =
    kind == ActiveVaultContentKind.TOTP || otpAvailable

/**
 * One immutable snapshot of the active KDBX content index.
 *
 * The snapshot is bound to the exact session, lease, source revision and lock
 * generation that produced it. Reusing it with another lease is rejected; a
 * launcher cannot turn an old index into access to a later vault or session.
 */
internal data class ActiveVaultContentIndex(
    val leaseId: String,
    val sessionId: String,
    val databaseId: Long,
    val sourceId: String,
    val sourceRevision: String,
    val lockGeneration: Long,
    val rows: List<ActiveVaultContentIndexRow>,
) {
    fun row(uiKey: String): ActiveVaultContentIndexRow? = rows.firstOrNull { it.uiKey == uiKey }

    fun matches(lease: ActiveVaultLease): Boolean =
        leaseId == lease.leaseId &&
            sessionId == lease.sessionId &&
            databaseId == lease.databaseId &&
            sourceId == lease.sourceId &&
            sourceRevision == lease.sourceRevision &&
            lockGeneration == lease.lockGeneration

    fun filter(
        kind: ActiveVaultContentKind? = null,
        query: String = "",
        includeRecycleBin: Boolean = false,
    ): List<ActiveVaultContentIndexRow> = rows.filter { row ->
        (includeRecycleBin || !row.isInRecycleBin) &&
            (kind == null || row.kind == kind) &&
            row.matches(query)
    }

    fun filterAuthenticator(
        query: String = "",
        includeRecycleBin: Boolean = false,
    ): List<ActiveVaultContentIndexRow> = rows.filter { row ->
        (includeRecycleBin || !row.isInRecycleBin) &&
            row.belongsToAuthenticatorList() &&
            row.matches(query)
    }
}

internal object ActiveVaultContentIndexBuilder {
    fun build(
        lease: ActiveVaultLease,
        entries: List<ActiveVaultEntry>,
    ): ActiveVaultReadResult<ActiveVaultContentIndex> {
        val rows = ArrayList<ActiveVaultContentIndexRow>(entries.size)
        val seen = HashSet<String>(entries.size * 2)
        entries.forEach { entry ->
            if (entry.databaseId != lease.databaseId) {
                return ActiveVaultReadResult.Failure(ActiveVaultFailure.CrossVaultRejected)
            }
            val id = ActiveVaultContentId.of(lease.databaseId, entry.uuid)
                ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            if (!seen.add(id.uiKey)) {
                // Two entries with one native UUID cannot be addressed unambiguously.
                return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            }
            val classification = classify(entry)
            val urls = KeePassUrlCodec.extractUrls(entry.url, entry.customFields)
                .filter { it.isNotBlank() }
            rows += ActiveVaultContentIndexRow(
                id = id,
                kind = classification.kind,
                title = entry.title,
                subtitle = classification.subtitle,
                groupPath = entry.groupPath,
                isFavorite = entry.customFields["MonicaIsFavorite"]
                    ?.trim()
                    ?.equals("true", ignoreCase = true) == true,
                fieldLabels = classification.fieldLabels,
                otpAvailable = classification.otpAvailable,
                url = urls.firstOrNull() ?: entry.url,
                urls = urls,
                searchableUrls = urls.joinToString("\n"),
                hasAttachments = entry.attachments.isNotEmpty(),
                isGroupCover = entry.customFields["MonicaIsGroupCover"]
                    ?.trim()
                    ?.equals("true", ignoreCase = true) == true,
                appName = fieldValue(entry, "App Name", "AppName", "MonicaAppName"),
                appPackageName = fieldValue(
                    entry,
                    "App Package Name",
                    "AppPackageName",
                    "MonicaAppPackageName",
                    "AndroidAppPackageName",
                ),
                manualStackGroupId = fieldValue(
                    entry,
                    ActiveVaultContentFields.FIELD_MANUAL_STACK_GROUP,
                ).takeIf { it.isNotEmpty() },
                neverStack = fieldValue(
                    entry,
                    ActiveVaultContentFields.FIELD_NEVER_STACK,
                ).let { it.isNotEmpty() && it != "0" },
                creationTimeMillis = entry.creationTimeMillis,
                lastModificationTimeMillis = entry.lastModificationTimeMillis,
                customIconUuid = entry.customIconUuid,
                groupUuid = entry.groupUuid,
                isInRecycleBin = entry.isInRecycleBin,
            )
        }
        rows.sortWith(
            compareBy<ActiveVaultContentIndexRow> { !it.isFavorite }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.kind.name }
                .thenBy { it.uiKey }
        )
        return ActiveVaultReadResult.Success(
            ActiveVaultContentIndex(
                leaseId = lease.leaseId,
                sessionId = lease.sessionId,
                databaseId = lease.databaseId,
                sourceId = lease.sourceId,
                sourceRevision = lease.sourceRevision,
                lockGeneration = lease.lockGeneration,
                rows = rows,
            )
        )
    }

    private data class Classification(
        val kind: ActiveVaultContentKind,
        val subtitle: String,
        val fieldLabels: List<String>,
        val otpAvailable: Boolean,
    )

    private fun classify(entry: ActiveVaultEntry): Classification {
        val marker = entry.customFields["MonicaItemType"].orEmpty()
        val kind = when {
            marker.isBlank() -> fallbackKind(entry)
            else -> ActiveVaultContentKind.fromMarker(marker) ?: ActiveVaultContentKind.UNKNOWN
        }
        return Classification(
            kind = kind,
            subtitle = subtitleFor(entry, kind),
            fieldLabels = visibleFieldLabels(entry),
            otpAvailable = otpAvailable(entry, kind),
        )
    }

    private fun fallbackKind(entry: ActiveVaultEntry): ActiveVaultContentKind = when {
        looksLikePasskey(entry) -> ActiveVaultContentKind.PASSKEY
        // A real password/URL is a stronger signal than an accompanying OTP.
        entry.password.isNotBlank() || entry.url.isNotBlank() -> ActiveVaultContentKind.PASSWORD
        hasOtpMaterial(entry) -> ActiveVaultContentKind.TOTP
        entry.userName.isNotBlank() -> ActiveVaultContentKind.PASSWORD
        else -> ActiveVaultContentKind.UNKNOWN
    }

    private fun looksLikePasskey(entry: ActiveVaultEntry): Boolean =
        entry.customFields["MonicaPasskeyData"].orEmpty().isNotBlank() ||
            entry.customFields["MonicaPasskeyCredentialId"].orEmpty().isNotBlank() ||
            entry.customFields.keys.any { key -> key.startsWith("KPEX_PASSKEY_", ignoreCase = true) }

    private fun hasOtpMaterial(entry: ActiveVaultEntry): Boolean =
        entry.customFields["MonicaTotpData"].orEmpty().isNotBlank() ||
            entry.customFields.entries.any { (name, value) ->
                KeePassTotpCodec.isSecretField(name) && value.isNotBlank()
            }

    private fun otpAvailable(entry: ActiveVaultEntry, kind: ActiveVaultContentKind): Boolean {
        if (kind != ActiveVaultContentKind.PASSWORD && kind != ActiveVaultContentKind.TOTP) return false
        if (!hasOtpMaterial(entry)) return false
        return !entry.customFields["OTP Type"].orEmpty().trim().equals("HOTP", ignoreCase = true)
    }

    private fun subtitleFor(entry: ActiveVaultEntry, kind: ActiveVaultContentKind): String = when (kind) {
        ActiveVaultContentKind.PASSWORD -> entry.userName
        ActiveVaultContentKind.TOTP -> entry.userName
        ActiveVaultContentKind.NOTE -> ""
        ActiveVaultContentKind.BANK_CARD -> firstNonBlank(
            entry.customFields["Bank Name"],
            entry.customFields["Brand"],
            entry.customFields["Nickname"],
        )
        ActiveVaultContentKind.DOCUMENT -> firstNonBlank(
            entry.customFields["Document Type"],
            entry.customFields["Company"],
        ).ifBlank { documentMetadataSubtitle(entry) }
        ActiveVaultContentKind.BILLING_ADDRESS -> firstNonBlank(
            entry.customFields["Company"],
            entry.customFields["City"],
        ).ifBlank { addressMetadataSubtitle(entry) }
        ActiveVaultContentKind.PAYMENT_ACCOUNT -> firstNonBlank(
            entry.customFields["Provider"],
            entry.customFields["Company"],
        ).ifBlank { paymentMetadataSubtitle(entry) }
        ActiveVaultContentKind.PASSKEY -> entry.url
        ActiveVaultContentKind.UNKNOWN -> ""
    }

    /**
     * Type/provider/city are index metadata, not secrets. They are decoded from
     * the typed payload so a document/address/payment row has a usable subtitle
     * without projecting the raw MonicaItemData JSON into the index.
     */
    private fun documentMetadataSubtitle(entry: ActiveVaultEntry): String =
        ActiveVaultContentFields.documentData(entry)?.documentType?.name.orEmpty()

    private fun addressMetadataSubtitle(entry: ActiveVaultEntry): String =
        ActiveVaultContentFields.billingAddressData(entry)?.let { address ->
            firstNonBlank(address.city, address.country)
        }.orEmpty()

    private fun paymentMetadataSubtitle(entry: ActiveVaultEntry): String =
        ActiveVaultContentFields.paymentAccountData(entry)?.provider.orEmpty()

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }.orEmpty().trim()

    private fun fieldValue(entry: ActiveVaultEntry, vararg names: String): String =
        entry.customFields.entries
            .firstOrNull { (key, value) ->
                value.isNotBlank() && names.any { key.equals(it, ignoreCase = true) }
            }
            ?.value
            .orEmpty()
            .trim()

    /**
     * Labels only, never values. Monica/KeePass technical fields are hidden so
     * the index cannot be mistaken for a plaintext projection of the entry.
     */
    private fun visibleFieldLabels(entry: ActiveVaultEntry): List<String> =
        entry.customFields.keys
            .asSequence()
            .filter { name -> name.isNotBlank() }
            .filterNot { name ->
                INTERNAL_FIELD_PREFIXES.any { prefix -> name.startsWith(prefix, ignoreCase = true) }
            }
            .filterNot { name -> KeePassTotpCodec.isOtpField(name) }
            .sorted()
            .toList()

    private val INTERNAL_FIELD_PREFIXES = listOf("Monica", "KPEX_", "_etm_", "__monica_")
}

/**
 * The only KDX-05-A read entry for list/detail of active content.
 *
 * Every operation requires both the snapshot and its lease, and revalidates
 * through [ActiveVaultAccessAuthority]. Lock, process restart, source revision
 * change or a session replacement therefore makes an already-built index
 * unusable rather than serving stale content.
 *
 * This class intentionally has no DAO, Room, Context, preference or file writer
 * dependency: its only content source is the authority's in-memory KDBX decode.
 */
internal class ActiveVaultContentReader(
    private val authority: ActiveVaultAccessAuthority,
) {
    private val embeddedContent = ActiveVaultEmbeddedContentReader(authority)

    fun snapshot(lease: ActiveVaultLease): ActiveVaultReadResult<ActiveVaultContentIndex> =
        when (val listed = authority.list(lease)) {
            is ActiveVaultReadResult.Failure -> listed
            is ActiveVaultReadResult.Success ->
                ActiveVaultContentIndexBuilder.build(lease, listed.value)
        }

    fun list(
        index: ActiveVaultContentIndex,
        lease: ActiveVaultLease,
        kind: ActiveVaultContentKind? = null,
        query: String = "",
    ): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> {
        val bindFailure = validateBinding(index, lease)
        if (bindFailure != null) {
            return ActiveVaultReadResult.Failure(bindFailure)
        }
        // Re-list through the authority to keep the same lock/revision double
        // check as the KDX-04 read path before returning index metadata.
        when (val current = authority.list(lease)) {
            is ActiveVaultReadResult.Failure -> return current
            is ActiveVaultReadResult.Success -> Unit
        }
        return ActiveVaultReadResult.Success(index.filter(kind, query))
    }

    /** One lease-checked live entry list shared by a whole OTP card refresh tick. */
    fun entries(
        index: ActiveVaultContentIndex,
        lease: ActiveVaultLease,
    ): ActiveVaultReadResult<List<ActiveVaultEntry>> {
        val bindFailure = validateBinding(index, lease)
        if (bindFailure != null) {
            return ActiveVaultReadResult.Failure(bindFailure)
        }
        return authority.list(lease)
    }

    /** Live entry list for a scoped lease that has no retained index, such as autofill. */
    fun entries(lease: ActiveVaultLease): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        authority.list(lease)

    /** One lease-checked entry by native UUID for callers that do not hold a projection key. */
    fun detail(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultReadResult<ActiveVaultEntry> =
        authority.detail(lease, nativeUuid)

    fun listAuthenticator(
        index: ActiveVaultContentIndex,
        lease: ActiveVaultLease,
        query: String = "",
    ): ActiveVaultReadResult<List<ActiveVaultContentIndexRow>> {
        val bindFailure = validateBinding(index, lease)
        if (bindFailure != null) {
            return ActiveVaultReadResult.Failure(bindFailure)
        }
        when (val current = authority.list(lease)) {
            is ActiveVaultReadResult.Failure -> return current
            is ActiveVaultReadResult.Success -> Unit
        }
        return ActiveVaultReadResult.Success(index.filterAuthenticator(query))
    }

    fun detail(
        index: ActiveVaultContentIndex,
        lease: ActiveVaultLease,
        uiKey: String,
    ): ActiveVaultReadResult<ActiveVaultEntry> {
        val id = ActiveVaultContentId.parse(uiKey)
            ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        if (id.databaseId != index.databaseId || id.databaseId != lease.databaseId) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.CrossVaultRejected)
        }
        val bindFailure = validateBinding(index, lease)
        if (bindFailure != null) {
            return ActiveVaultReadResult.Failure(bindFailure)
        }
        val row = index.row(id.uiKey)
        if (row == null || id.subKey != null || row.isInRecycleBin) {
            // Embedded rows are not projected in KDX-05-A; never fall back to
            // the parent row or to a legacy row with the same-looking id.
            // Items in the recycle bin are also rejected for ordinary reads.
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.EntryNotFound)
        }
        return authority.detail(lease, id.nativeUuid)
    }

    /**
     * Read-only embedded note(s) for one parent entry.
     *
     * The child is addressed by the KDX-05-B identity (parent UUID plus
     * `#hex("embedded-note:note")`) and must still exist in the parent's KDBX
     * fields; a missing child never falls back to the parent body. This slice
     * does not write embedded notes.
     */
    fun embeddedNotes(
        lease: ActiveVaultLease,
        parent: ActiveVaultEntry,
    ): ActiveVaultReadResult<List<ActiveVaultEmbeddedNoteView>> =
        embeddedContent.embeddedNotes(lease, parent)

    /**
     * Read-only embedded bank-card/document/address content for one parent
     * entry, addressed by the KDX-05-B `embedded-wallet` child identities.
     * Embedded writes stay out of scope; this slice never patches the parent.
     */
    fun embeddedWallet(
        lease: ActiveVaultLease,
        parent: ActiveVaultEntry,
    ): ActiveVaultReadResult<List<ActiveVaultEmbeddedWalletView>> =
        embeddedContent.embeddedWallet(lease, parent)

    private fun validateBinding(
        index: ActiveVaultContentIndex,
        lease: ActiveVaultLease,
    ): ActiveVaultFailure? {        if (index.databaseId != lease.databaseId) {
            return ActiveVaultFailure.CrossVaultRejected
        }
        val status = authority.leaseStatus(lease)
        if (status is ActiveVaultReadResult.Failure) {
            return status.failure
        }
        if (!index.matches(lease)) {
            return ActiveVaultFailure.SourceChanged
        }
        return null
    }
}

/** Detail-only view model for one active-vault entry and its child content. */
internal data class ActiveVaultContentDetail(
    val entry: ActiveVaultEntry,
    val embeddedNotes: List<ActiveVaultEmbeddedNoteView> = emptyList(),
    val embeddedWallet: List<ActiveVaultEmbeddedWalletView> = emptyList(),
)

/**
 * Read-only embedded note. It is displayed from the parent detail and has no
 * write entry point in this slice.
 */
internal data class ActiveVaultEmbeddedNoteView(
    val uiKey: String,
    val title: String,
    val body: String,
)

/**
 * Read-only embedded wallet child (bank card, document or billing address).
 *
 * It is addressed by the KDX-05-B parent/child identity and displayed only in
 * the parent password detail. This slice does not offer an edit or delete
 * entry point for embedded children.
 */
internal data class ActiveVaultEmbeddedWalletView(
    val uiKey: String,
    val title: String,
    val kind: ActiveVaultContentKind,
    val fields: List<ActiveVaultWalletField>,
    val notes: String = "",
)
