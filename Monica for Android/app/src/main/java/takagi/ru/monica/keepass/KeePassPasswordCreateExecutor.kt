package takagi.ru.monica.keepass

import android.util.Log
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import takagi.ru.monica.utils.KeePassCustomFieldData

/**
 * Legacy password create: Room row first, KDBX second, rollback on failure.
 *
 * The ordering is deliberate. The KDBX writer stores the Room row id as the
 * `MonicaLocalId` compatibility field, so the id must exist before the encode;
 * and a failed KDBX write must never leave a Room-only success behind.
 */
class KeePassPasswordCreateExecutor internal constructor(
    private val port: LegacyKdbxEntryWritePort?,
) {
    constructor(bridge: KeePassCompatibilityBridge?) : this(
        bridge?.let(::KeePassCompatibilityEntryWritePort),
    )

    suspend fun create(
        localEntry: PasswordEntry,
        syncEntry: PasswordEntry,
        insertEntry: suspend (PasswordEntry) -> Long,
        rollbackEntry: suspend (Long) -> Unit,
        resolvePassword: (PasswordEntry) -> String,
        customFields: List<KeePassCustomFieldData> = emptyList()
    ): Long? {
        val databaseId = syncEntry.keepassDatabaseId
        val writePort = port

        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            if (databaseId == null || writePort == null) {
                Log.e(TAG, "Create entry rejected: KeePass target and bridge required (databaseId=$databaseId, bridge=${writePort != null})")
                return null
            }
        }

        val id = insertEntry(localEntry)

        if (databaseId == null) {
            Log.w(TAG, "Create entry id=$id skipped KeePass sync because keepassDatabaseId is null")
            return id
        }

        if (writePort == null) {
            Log.w(TAG, "Create entry id=$id skipped KeePass sync because bridge is unavailable")
            return id
        }

        Log.d(
            TAG,
            "Create entry id=$id will sync to KeePass db=$databaseId group=${syncEntry.keepassGroupPath ?: "<root>"}"
        )
        val syncResult = writePort.upsert(
            databaseId = databaseId,
            entries = listOf(syncEntry.copy(id = id)),
            resolvePassword = resolvePassword,
            customFieldsByEntryId = mapOf(id to customFields)
        )
        if (syncResult.isFailure) {
            rollbackEntry(id)
            val error = syncResult.exceptionOrNull()
            Log.e(TAG, "KeePass write failed: ${error?.message}", error)
            return null
        }

        Log.d(TAG, "KeePass write success for entry id=$id db=$databaseId")
        return id
    }

    private companion object {
        const val TAG = "KeePassPasswordCreate"
    }
}
