package takagi.ru.monica.keepass

import android.util.Log
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import takagi.ru.monica.utils.KeePassCustomFieldData

class KeePassPasswordUpdateExecutor internal constructor(
    private val port: LegacyKdbxEntryWritePort?,
) {
    constructor(bridge: KeePassCompatibilityBridge?) : this(
        bridge?.let(::KeePassCompatibilityEntryWritePort),
    )

    /**
     * Applies related password-side metadata changes in one KDBX mutation.
     * Passkey rebinds commonly update the old and new password entries together;
     * sending them through the single-entry API would encrypt the whole database
     * once per entry.
     */
    suspend fun syncUpdatedEntries(
        updates: List<Pair<PasswordEntry?, PasswordEntry>>,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>> = emptyMap(),
    ): Result<Unit> {
        val writePort = port ?: return Result.success(Unit)
        val grouped = updates
            .map { (existing, updated) -> existing to updated }
            .filter { (_, updated) -> updated.keepassDatabaseId != null }
            .groupBy { (_, updated) -> updated.keepassDatabaseId!! }

        return runCatching {
            grouped.forEach { (databaseId, entries) ->
                writePort.upsert(
                    databaseId = databaseId,
                    entries = entries.map { it.second },
                    resolvePassword = resolvePassword,
                    customFieldsByEntryId = customFieldsByEntryId,
                ).getOrThrow()
            }
        }
    }

    suspend fun syncUpdatedEntriesAndPasskey(
        updates: List<Pair<PasswordEntry?, PasswordEntry>>,
        passkey: PasskeyEntry,
        resolvePassword: (PasswordEntry) -> String,
        customFieldsByEntryId: Map<Long, List<KeePassCustomFieldData>> = emptyMap(),
    ): Result<Unit> {
        val writePort = port ?: return Result.success(Unit)
        val databaseId = passkey.keepassDatabaseId ?: return syncUpdatedEntries(
            updates = updates,
            resolvePassword = resolvePassword,
            customFieldsByEntryId = customFieldsByEntryId,
        )
        val entries = updates.map { it.second }.filter { it.keepassDatabaseId == databaseId }
        return writePort.upsertWithPasskeys(
            databaseId = databaseId,
            entries = entries,
            passkeys = listOf(passkey),
            resolvePassword = resolvePassword,
            customFieldsByEntryId = customFieldsByEntryId,
        )
    }

    suspend fun syncUpdatedEntry(
        existingEntry: PasswordEntry?,
        updatedEntry: PasswordEntry,
        resolvePassword: (PasswordEntry) -> String,
        customFields: List<KeePassCustomFieldData> = emptyList(),
        otpIntent: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Keep
    ): Result<Unit> {
        return syncUpdatedEntry(
            existingEntry = existingEntry,
            updatedEntry = updatedEntry,
            resolvePassword = resolvePassword,
            customFields = customFields,
            otpIntent = otpIntent,
            persistUpdate = null
        )
    }

    suspend fun syncUpdatedEntry(
        existingEntry: PasswordEntry?,
        updatedEntry: PasswordEntry,
        resolvePassword: (PasswordEntry) -> String,
        customFields: List<KeePassCustomFieldData> = emptyList(),
        otpIntent: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Keep,
        persistUpdate: (suspend (PasswordEntry) -> Unit)?
    ): Result<Unit> {
        if (KeePassMonicaPasswordStore.isUiId(updatedEntry.id)) return runCatching {
            check(existingEntry?.keepassDatabaseId == updatedEntry.keepassDatabaseId) { "Use a copy to change original-vault ownership" }
            requireNotNull(persistUpdate).invoke(updatedEntry)
        }
        val writePort = port
        val oldKeepassId = existingEntry?.keepassDatabaseId
        val newKeepassId = updatedEntry.keepassDatabaseId

        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            if (newKeepassId == null || writePort == null) {
                return Result.failure(IllegalStateException("KeePass target and bridge required for update"))
            }
        }

        if (writePort == null) {
            persistUpdate?.invoke(updatedEntry)
            return Result.success(Unit)
        }

        if (newKeepassId != null) {
            val updateResult = writePort.update(
                databaseId = newKeepassId,
                entry = updatedEntry,
                resolvePassword = resolvePassword,
                customFields = customFields,
                otpIntent = otpIntent
            )
            if (updateResult.isFailure) {
                Log.e(TAG, "KeePass update failed: ${updateResult.exceptionOrNull()?.message}")
                return Result.failure(
                    updateResult.exceptionOrNull()
                        ?: IllegalStateException("KeePass update failed")
                )
            }
        }

        persistUpdate?.invoke(updatedEntry)

        if (oldKeepassId != null && oldKeepassId != newKeepassId) {
            val deleteResult = writePort.delete(
                databaseId = oldKeepassId,
                entries = listOf(existingEntry)
            )
            if (deleteResult.isFailure) {
                Log.e(TAG, "KeePass delete failed: ${deleteResult.exceptionOrNull()?.message}")
                return Result.failure(
                    deleteResult.exceptionOrNull()
                        ?: IllegalStateException("KeePass delete failed")
                )
            }
        }

        return Result.success(Unit)
    }

    private companion object {
        const val TAG = "KeePassPasswordUpdate"
    }
}
