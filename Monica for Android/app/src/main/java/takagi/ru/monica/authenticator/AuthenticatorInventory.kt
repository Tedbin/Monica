package takagi.ru.monica.authenticator

import java.util.Date
import java.util.Locale
import takagi.ru.monica.data.ImeAuthenticatorOwnerRow
import takagi.ru.monica.data.ImePasswordRow
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.util.TotpDataResolver

/**
 * The visible authenticator source for the currently enabled storage backends.
 *
 * This branch only exposes KeePass-backed authenticators. The type keeps the
 * scope decision explicit so callers do not pass nullable database ids around.
 */
internal sealed interface AuthenticatorScope {
    data object All : AuthenticatorScope

    data class KeePass(val databaseId: Long) : AuthenticatorScope
}

internal enum class AuthenticatorRecordKind {
    /** A login's authenticatorKey projected as an authenticator row. */
    VIRTUAL_LOGIN,

    /** A stored projection that already carries its native KeePass entry identity. */
    NATIVE_PROJECTION,

    /** A stored projection that only has the legacy bound password id. */
    LEGACY_PROJECTION,

    /** An authenticator that is not owned by a login. */
    STANDALONE,
}

internal data class AuthenticatorOwner(
    val id: Long,
    val keepassDatabaseId: Long?,
    val keepassEntryUuid: String?,
    val isDeleted: Boolean = false,
    val isArchived: Boolean = false,
    val hasOtp: Boolean = false,
    val categoryId: Long? = null,
    val keepassGroupPath: String? = null,
    val keepassGroupUuid: String? = null,
    val isFavorite: Boolean = false,
) {
    val isActive: Boolean get() = !isDeleted && !isArchived
}

internal data class AuthenticatorRecord(
    val id: Long,
    val kind: AuthenticatorRecordKind,
    val title: String,
    val notes: String = "",
    val isFavorite: Boolean = false,
    val itemData: String = "",
    val imagePaths: String = "",
    val categoryId: Long? = null,
    val keepassDatabaseId: Long? = null,
    val keepassGroupPath: String? = null,
    val keepassEntryUuid: String? = null,
    val keepassGroupUuid: String? = null,
    val boundPasswordId: Long? = null,
    val totpData: TotpData? = null,
    val isDeleted: Boolean = false,
    val sortOrder: Int = 0,
    val createdAt: Date? = null,
    val updatedAt: Date? = null,
    val replicaGroupId: String? = null,
)

internal data class VisibleAuthenticator(
    val record: AuthenticatorRecord,
    val owner: AuthenticatorOwner?,
    val hasConflict: Boolean = false,
    val conflictingRecordIds: Set<Long> = emptySet(),
)

/**
 * Identity, ownership, and duplicate selection for authenticator display.
 *
 * The inventory deliberately does not decrypt, persist, or know about UI
 * models. Callers pass parsed records and owner identities, then adapt the
 * returned domain records to their own presentation model.
 */
internal class AuthenticatorInventory private constructor(
    private val records: List<AuthenticatorRecord>,
    private val owners: List<AuthenticatorOwner>,
) {
    private val ownersByNativeIdentity = owners
        .filter { it.hasNativeIdentity() }
        .associateBy { it.nativeIdentityKey() }

    private val ownersByLegacyId = owners.associateBy { it.id }

    fun ownerOf(record: AuthenticatorRecord): AuthenticatorOwner? {
        if (record.hasNativeIdentity()) {
            return ownersByNativeIdentity[record.nativeIdentityKey()]
        }
        val boundId = record.boundPasswordId?.takeIf { it > 0 } ?: return null
        return ownersByLegacyId[boundId]
    }

    fun visible(scope: AuthenticatorScope = AuthenticatorScope.All): List<VisibleAuthenticator> {
        val grouped = linkedMapOf<String, MutableList<AuthenticatorRecord>>()

        records.forEach { record ->
            if (record.isDeleted) return@forEach
            val owner = ownerOf(record)
            if (owner != null) {
                grouped.getOrPut(owner.identityKey()) { mutableListOf() }.add(record)
            }
        }

        val visibleByOwner = linkedMapOf<String, VisibleAuthenticator>()
        grouped.forEach { (identity, candidates) ->
            val owner = ownerOf(candidates.first()) ?: return@forEach
            if (!owner.isActive) return@forEach

            val selected = selectVisible(candidates, owner)
            if (selected == null) return@forEach
            if (selected.kind != AuthenticatorRecordKind.VIRTUAL_LOGIN && !owner.hasOtp) {
                return@forEach
            }

            val effective = selected.withOwner(owner)
            if (!effective.matches(scope, owner)) return@forEach

            val conflictIds = conflictingRecordIds(candidates)
            visibleByOwner[identity] = VisibleAuthenticator(
                record = effective,
                owner = owner,
                hasConflict = conflictIds.isNotEmpty(),
                conflictingRecordIds = conflictIds,
            )
        }

        val result = mutableListOf<VisibleAuthenticator>()
        val emittedOwners = mutableSetOf<String>()
        records.forEach { record ->
            if (record.isDeleted) return@forEach
            val owner = ownerOf(record)
            if (owner == null) {
                if (record.kind != AuthenticatorRecordKind.VIRTUAL_LOGIN &&
                    record.matches(scope, owner = null)
                ) {
                    result += VisibleAuthenticator(record = record, owner = null)
                }
                return@forEach
            }

            val identity = owner.identityKey()
            if (emittedOwners.add(identity)) {
                visibleByOwner[identity]?.let(result::add)
            }
        }

        return result
    }

    private fun selectVisible(
        candidates: List<AuthenticatorRecord>,
        owner: AuthenticatorOwner,
    ): AuthenticatorRecord? {
        val virtual = candidates
            .filter { it.kind == AuthenticatorRecordKind.VIRTUAL_LOGIN }
            .minByOrNull { it.id }
        if (virtual != null) return virtual
        if (!owner.hasOtp) return null
        return candidates.minWithOrNull(
            compareBy<AuthenticatorRecord> { it.kind.priority() }
                .thenBy { it.id }
        )
    }

    private fun conflictingRecordIds(candidates: List<AuthenticatorRecord>): Set<Long> {
        val identities = candidates
            .mapNotNull { record -> record.otpIdentity()?.let { record.id to it } }
            .groupBy({ it.second }, { it.first })
        if (identities.size <= 1) return emptySet()
        return identities.values.flatten().toSet()
    }

    companion object {
        fun build(
            records: List<AuthenticatorRecord>,
            owners: List<AuthenticatorOwner>,
        ): AuthenticatorInventory = AuthenticatorInventory(records, owners)
    }
}

internal fun SecureItem.toAuthenticatorRecord(totpData: TotpData?): AuthenticatorRecord {
    val boundPasswordId = totpData?.boundPasswordId
    val kind = when {
        keepassDatabaseId != null && !keepassEntryUuid.isNullOrBlank() ->
            AuthenticatorRecordKind.NATIVE_PROJECTION
        boundPasswordId != null -> AuthenticatorRecordKind.LEGACY_PROJECTION
        else -> AuthenticatorRecordKind.STANDALONE
    }
    return AuthenticatorRecord(
        id = id,
        kind = kind,
        title = title,
        notes = notes,
        isFavorite = isFavorite,
        itemData = itemData,
        imagePaths = imagePaths,
        categoryId = categoryId,
        keepassDatabaseId = keepassDatabaseId,
        keepassGroupPath = keepassGroupPath,
        keepassEntryUuid = keepassEntryUuid,
        keepassGroupUuid = keepassGroupUuid,
        boundPasswordId = boundPasswordId,
        totpData = totpData,
        isDeleted = isDeleted,
        sortOrder = sortOrder,
        createdAt = createdAt,
        updatedAt = updatedAt,
        replicaGroupId = replicaGroupId,
    )
}

internal fun PasswordEntry.toAuthenticatorOwner(): AuthenticatorOwner = AuthenticatorOwner(
    id = id,
    keepassDatabaseId = keepassDatabaseId,
    keepassEntryUuid = keepassEntryUuid,
    isDeleted = isDeleted,
    isArchived = isArchived,
    hasOtp = authenticatorKey.isNotBlank(),
    categoryId = categoryId,
    keepassGroupPath = keepassGroupPath,
    keepassGroupUuid = keepassGroupUuid,
    isFavorite = isFavorite,
)

internal fun PasswordEntry.toVirtualAuthenticatorRecord(
    totpData: TotpData?,
    itemData: String = authenticatorKey,
): AuthenticatorRecord = AuthenticatorRecord(
    id = -id,
    kind = AuthenticatorRecordKind.VIRTUAL_LOGIN,
    title = title,
    notes = notes,
    isFavorite = isFavorite,
    itemData = itemData,
    imagePaths = "",
    categoryId = categoryId,
    keepassDatabaseId = keepassDatabaseId,
    keepassGroupPath = keepassGroupPath,
    keepassEntryUuid = keepassEntryUuid,
    keepassGroupUuid = keepassGroupUuid,
    boundPasswordId = id,
    totpData = totpData,
    sortOrder = sortOrder,
    createdAt = createdAt,
    updatedAt = updatedAt,
    replicaGroupId = replicaGroupId,
)

internal fun ImeAuthenticatorOwnerRow.toAuthenticatorOwner(): AuthenticatorOwner = AuthenticatorOwner(
    id = id,
    keepassDatabaseId = keepassDatabaseId,
    keepassEntryUuid = keepassEntryUuid,
    isDeleted = isDeleted,
    isArchived = isArchived,
    hasOtp = hasOtp,
    categoryId = categoryId,
    keepassGroupPath = keepassGroupPath,
    keepassGroupUuid = keepassGroupUuid,
    isFavorite = isFavorite,
)

internal fun ImePasswordRow.toVirtualAuthenticatorRecord(): AuthenticatorRecord = AuthenticatorRecord(
    id = -id,
    kind = AuthenticatorRecordKind.VIRTUAL_LOGIN,
    title = title,
    isFavorite = isFavorite,
    itemData = authenticatorKey,
    keepassDatabaseId = keepassDatabaseId,
    keepassEntryUuid = keepassEntryUuid,
    boundPasswordId = id,
)

internal fun AuthenticatorRecord.toSecureItem(): SecureItem = SecureItem(
    id = id,
    itemType = takagi.ru.monica.data.ItemType.TOTP,
    title = title,
    notes = notes,
    isFavorite = isFavorite,
    sortOrder = sortOrder,
    createdAt = createdAt ?: Date(),
    updatedAt = updatedAt ?: Date(),
    itemData = itemData,
    imagePaths = imagePaths,
    categoryId = categoryId,
    keepassDatabaseId = keepassDatabaseId,
    keepassGroupPath = keepassGroupPath,
    keepassEntryUuid = keepassEntryUuid,
    keepassGroupUuid = keepassGroupUuid,
    isDeleted = isDeleted,
    replicaGroupId = replicaGroupId,
)

private fun AuthenticatorRecord.hasNativeIdentity(): Boolean =
    keepassDatabaseId != null && !keepassEntryUuid.isNullOrBlank()

private fun AuthenticatorOwner.hasNativeIdentity(): Boolean =
    keepassDatabaseId != null && !keepassEntryUuid.isNullOrBlank()

private fun AuthenticatorRecord.nativeIdentityKey(): String =
    nativeIdentityKey(keepassDatabaseId, keepassEntryUuid)

private fun AuthenticatorOwner.nativeIdentityKey(): String =
    nativeIdentityKey(keepassDatabaseId, keepassEntryUuid)

private fun nativeIdentityKey(databaseId: Long?, entryUuid: String?): String =
    "${databaseId ?: "none"}|${entryUuid.orEmpty().lowercase(Locale.ROOT)}"

private fun AuthenticatorOwner.identityKey(): String =
    if (hasNativeIdentity()) nativeIdentityKey() else "legacy:$id"

private fun AuthenticatorRecordKind.priority(): Int = when (this) {
    AuthenticatorRecordKind.VIRTUAL_LOGIN -> 0
    AuthenticatorRecordKind.NATIVE_PROJECTION -> 1
    AuthenticatorRecordKind.LEGACY_PROJECTION -> 2
    AuthenticatorRecordKind.STANDALONE -> 3
}

private fun AuthenticatorRecord.withOwner(owner: AuthenticatorOwner): AuthenticatorRecord = copy(
    keepassDatabaseId = owner.keepassDatabaseId ?: keepassDatabaseId,
    keepassGroupPath = owner.keepassGroupPath ?: keepassGroupPath,
    keepassGroupUuid = owner.keepassGroupUuid ?: keepassGroupUuid,
    categoryId = owner.categoryId ?: categoryId,
    isFavorite = isFavorite || owner.isFavorite,
    boundPasswordId = owner.id,
)

private fun AuthenticatorRecord.matches(
    scope: AuthenticatorScope,
    owner: AuthenticatorOwner?,
): Boolean {
    return when (scope) {
        AuthenticatorScope.All -> true
        is AuthenticatorScope.KeePass -> {
            val databaseId = owner?.keepassDatabaseId ?: keepassDatabaseId ?: return false
            databaseId == scope.databaseId
        }
    }
}

private fun AuthenticatorRecord.otpIdentity(): String? {
    val data = totpData ?: return null
    if (data.secret.isBlank()) return null
    val normalized = TotpDataResolver.normalizeTotpData(data)
    return listOf(
        normalized.otpType.name,
        normalized.secret,
        normalized.algorithm.uppercase(Locale.ROOT),
        normalized.digits.toString(),
        normalized.period.toString(),
        normalized.counter.toString(),
        normalized.pin,
    ).joinToString("|")
}

