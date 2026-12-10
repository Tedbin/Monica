package takagi.ru.monica.data

import androidx.room.ColumnInfo

/** Keyboard projection: omit notes, histories, attachments and other editor-only payloads. */
data class ImePasswordRow(
    val id: Long,
    val title: String,
    val username: String,
    val website: String,
    val password: String,
    val appName: String,
    val appPackageName: String,
    val isFavorite: Boolean,
    val authenticatorKey: String,
    val keepassDatabaseId: Long?,
    @ColumnInfo(name = "mdbx_database_id") val mdbxDatabaseId: Long?,
    @ColumnInfo(name = "bitwarden_vault_id") val bitwardenVaultId: Long?,
    val hasCustomFields: Boolean = false,
    @ColumnInfo(name = "keepass_entry_uuid") val keepassEntryUuid: String? = null,
)

/**
 * Narrow owner projection used to suppress stale authenticator projections
 * without loading archived/deleted password payloads into the keyboard.
 */
data class ImeAuthenticatorOwnerRow(
    val id: Long,
    val keepassDatabaseId: Long?,
    @ColumnInfo(name = "keepass_entry_uuid") val keepassEntryUuid: String?,
    val keepassGroupPath: String?,
    @ColumnInfo(name = "keepass_group_uuid") val keepassGroupUuid: String?,
    val categoryId: Long?,
    val isFavorite: Boolean,
    val isDeleted: Boolean,
    val isArchived: Boolean,
    val hasOtp: Boolean,
)
