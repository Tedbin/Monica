package takagi.ru.monica.keepass

import android.content.Context
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.utils.KeePassGroupInfo
import takagi.ru.monica.utils.KeePassKdbxService
import takagi.ru.monica.utils.KeePassWorkspaceSnapshot

/**
 * Read-only workspace projection of one registered KDBX database.
 *
 * Export, credential-exchange and migration workflows need entries, groups and
 * passkeys, but never a write session, a credential or the storage engine
 * itself. Missing or locked sources surface as [Result.failure].
 */
internal interface KdbxWorkspaceReadPort {
    suspend fun workspace(
        databaseId: Long,
        includeRecycleBinGroups: Boolean = false,
        allowedSecureItemTypes: Set<ItemType>? = null,
    ): Result<KeePassWorkspaceSnapshot>

    suspend fun passkeys(databaseId: Long): Result<List<PasskeyEntry>>

    suspend fun groups(
        databaseId: Long,
        includeRecycleBin: Boolean = false,
    ): Result<List<KeePassGroupInfo>>
}

internal class KeePassServiceWorkspaceRead(
    private val service: KeePassKdbxService,
) : KdbxWorkspaceReadPort {
    override suspend fun workspace(
        databaseId: Long,
        includeRecycleBinGroups: Boolean,
        allowedSecureItemTypes: Set<ItemType>?,
    ): Result<KeePassWorkspaceSnapshot> = service.loadWorkspace(
        databaseId = databaseId,
        includeRecycleBinGroups = includeRecycleBinGroups,
        allowedSecureItemTypes = allowedSecureItemTypes,
    )

    override suspend fun passkeys(databaseId: Long): Result<List<PasskeyEntry>> =
        service.readPasskeyEntries(databaseId)

    override suspend fun groups(
        databaseId: Long,
        includeRecycleBin: Boolean,
    ): Result<List<KeePassGroupInfo>> = service.listGroups(databaseId, includeRecycleBin)
}

internal object KdbxAccessComponents {
    fun workspaceRead(context: Context): KdbxWorkspaceReadPort =
        KeePassServiceWorkspaceRead(KeePassKdbxService.create(context.applicationContext))
}
