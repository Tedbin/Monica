package takagi.ru.monica.keepass

import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * The KDBX verbs the legacy password editor needs.
 *
 * The editor keeps its own field mapping and Room projection, but it must not
 * reach the storage engine directly: tests drive this seam with a fake and the
 * production adapter is the compatibility bridge.
 */
internal interface LegacyKdbxEntryWritePort {
    suspend fun upsert(
        databaseId: Long,
        entries: List<PasswordEntry>,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>> = emptyMap(),
    ): Result<Int>

    suspend fun update(
        databaseId: Long,
        entry: PasswordEntry,
        resolvePassword: (PasswordEntry) -> String,
        customFields: List<KeePassCustomFieldData> = emptyList(),
        otpIntent: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Keep,
    ): Result<Unit>

    suspend fun upsertWithPasskeys(
        databaseId: Long,
        entries: List<PasswordEntry>,
        passkeys: List<PasskeyEntry>,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>> = emptyMap(),
    ): Result<Unit>

    suspend fun delete(
        databaseId: Long,
        entries: List<PasswordEntry>,
    ): Result<Int>
}

internal class KeePassCompatibilityEntryWritePort(
    private val bridge: KeePassCompatibilityBridge,
) : LegacyKdbxEntryWritePort {
    override suspend fun upsert(
        databaseId: Long,
        entries: List<PasswordEntry>,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>>,
    ): Result<Int> = bridge.upsertLegacyPasswordEntries(
        databaseId = databaseId,
        entries = entries,
        resolvePassword = resolvePassword,
        customFieldsByEntryId = customFieldsByEntryId,
    )

    override suspend fun update(
        databaseId: Long,
        entry: PasswordEntry,
        resolvePassword: (PasswordEntry) -> String,
        customFields: List<KeePassCustomFieldData>,
        otpIntent: KeePassOtpMutationIntent,
    ): Result<Unit> = bridge.updateLegacyPasswordEntry(
        databaseId = databaseId,
        entry = entry,
        resolvePassword = resolvePassword,
        customFields = customFields,
        otpIntent = otpIntent,
    )

    override suspend fun upsertWithPasskeys(
        databaseId: Long,
        entries: List<PasswordEntry>,
        passkeys: List<PasskeyEntry>,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>>,
    ): Result<Unit> = bridge.upsertLegacyPasswordEntriesAndPasskeys(
        databaseId = databaseId,
        entries = entries,
        passkeys = passkeys,
        resolvePassword = resolvePassword,
        customFieldsByEntryId = customFieldsByEntryId,
    )

    override suspend fun delete(
        databaseId: Long,
        entries: List<PasswordEntry>,
    ): Result<Int> = bridge.deleteLegacyPasswordEntries(databaseId, entries)
}
