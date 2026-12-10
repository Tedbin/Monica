package takagi.ru.monica.steam.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.steam.importer.SteamMaFilePayload

class SteamAccountRepository(
    private val dao: SteamAccountDao,
    private val securityManager: SecurityManager
) {
    fun observeAccounts(): Flow<List<SteamAccount>> {
        return dao.observeAccounts()
            .map { accounts -> accounts.map(::decryptEntity) }
            .flowOn(Dispatchers.Default)
    }

    suspend fun getAccounts(): List<SteamAccount> = dao.getAccounts().map(::decryptEntity)

    suspend fun getAccount(id: Long): SteamAccount? = dao.getById(id)?.let(::decryptEntity)

    suspend fun getSelectedAccount(): SteamAccount? {
        return dao.getSelected()?.let(::decryptEntity)
            ?: dao.getAccounts().firstOrNull()?.let(::decryptEntity)
    }

    suspend fun upsertFromMaFile(payload: SteamMaFilePayload): Long {
        val now = System.currentTimeMillis()
        val existing = findExistingBySteamId(payload.steamId)
        val shouldSelect = existing?.selected ?: (dao.count() == 0)
        val entity = SteamAccountEntity(
            id = existing?.id ?: 0L,
            steamId = encrypt(payload.steamId),
            accountName = encrypt(payload.accountName),
            displayName = encrypt(payload.displayName),
            deviceId = encrypt(payload.deviceId),
            sharedSecret = encrypt(payload.sharedSecret),
            identitySecret = payload.identitySecret?.let(::encrypt),
            revocationCode = payload.revocationCode?.let(::encrypt),
            tokenGid = payload.tokenGid?.let(::encrypt),
            accessToken = payload.accessToken?.let(::encrypt),
            refreshToken = payload.refreshToken?.let(::encrypt),
            steamLoginSecure = payload.steamLoginSecure?.let(::encrypt),
            rawSteamGuardJson = encrypt(payload.rawJson),
            selected = shouldSelect,
            sortOrder = existing?.sortOrder ?: dao.nextSortOrder(),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            categoryId = existing?.categoryId
        )

        val id = if (existing == null) {
            dao.insert(entity)
        } else {
            dao.update(entity)
            existing.id
        }
        if (shouldSelect) dao.selectAccount(id)
        return id
    }

    suspend fun updateDisplayName(id: Long, displayName: String) {
        val existing = dao.getById(id) ?: return
        val existingPlain = decryptEntity(existing)
        dao.update(
            existing.copy(
                displayName = encrypt(displayName.trim().ifBlank { existingPlain.accountName }),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun replaceAccount(account: SteamAccount): Long {
        val existing = dao.getById(account.id) ?: return 0L
        val duplicate = findExistingBySteamId(account.steamId)
            ?.takeIf { it.id != account.id }
        require(duplicate == null) { "Steam account already exists" }
        dao.update(
            SteamAccountEntity(
                id = existing.id,
                steamId = encrypt(account.steamId),
                accountName = encrypt(account.accountName),
                displayName = encrypt(account.displayName),
                deviceId = encrypt(account.deviceId),
                sharedSecret = encrypt(account.sharedSecret),
                identitySecret = account.identitySecret?.let(::encrypt),
                revocationCode = account.revocationCode?.let(::encrypt),
                tokenGid = account.tokenGid?.let(::encrypt),
                accessToken = account.accessToken?.let(::encrypt),
                refreshToken = account.refreshToken?.let(::encrypt),
                steamLoginSecure = account.steamLoginSecure?.let(::encrypt),
                rawSteamGuardJson = encrypt(account.rawSteamGuardJson),
                selected = existing.selected,
                sortOrder = existing.sortOrder,
                createdAt = existing.createdAt,
                categoryId = existing.categoryId,
                updatedAt = System.currentTimeMillis()
            )
        )
        return existing.id
    }

    suspend fun moveToCategory(id: Long, categoryId: Long?) = dao.moveToCategory(id, categoryId)

    suspend fun insertCopy(account: SteamAccount, categoryId: Long?): Long = dao.insertCopy(
        SteamAccountEntity(
            steamId = encrypt(account.steamId), accountName = encrypt(account.accountName),
            displayName = encrypt(account.displayName), deviceId = encrypt(account.deviceId),
            sharedSecret = encrypt(account.sharedSecret), identitySecret = account.identitySecret?.let(::encrypt),
            revocationCode = account.revocationCode?.let(::encrypt), tokenGid = account.tokenGid?.let(::encrypt),
            accessToken = account.accessToken?.let(::encrypt), refreshToken = account.refreshToken?.let(::encrypt),
            steamLoginSecure = account.steamLoginSecure?.let(::encrypt),
            rawSteamGuardJson = encrypt(account.rawSteamGuardJson), categoryId = categoryId,
            sortOrder = dao.nextSortOrder(), selected = false
        )
    )

    suspend fun delete(id: Long) {
        val wasSelected = dao.getById(id)?.selected == true
        dao.deleteById(id)
        if (wasSelected) {
            dao.getAccounts().firstOrNull()?.let { dao.selectAccount(it.id) }
        }
    }

    suspend fun select(id: Long) {
        dao.selectAccount(id)
    }

    suspend fun updateSortOrders(items: List<Pair<Long, Int>>) {
        dao.updateSortOrders(items)
    }

    suspend fun updateSessionTokens(
        id: Long,
        accessToken: String,
        refreshToken: String?,
        steamLoginSecure: String?
    ) {
        val existing = dao.getById(id) ?: return
        dao.update(
            existing.copy(
                accessToken = encrypt(accessToken),
                refreshToken = refreshToken?.let(::encrypt) ?: existing.refreshToken,
                steamLoginSecure = steamLoginSecure?.let(::encrypt) ?: existing.steamLoginSecure,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun encrypt(value: String): String {
        return securityManager.encryptDataLegacyCompat(value)
    }

    private fun decrypt(value: String?): String? {
        return value?.let { securityManager.decryptDataIfMonicaCiphertext(it) }
    }

    private suspend fun findExistingBySteamId(steamId: String): SteamAccountEntity? {
        return dao.getAccounts().firstOrNull { entity ->
            decrypt(entity.steamId) == steamId
        }
    }

    suspend fun getKeePassAccounts(databaseId: Long): List<SteamAccount> {
        return dao.getAccountsByKeePass(databaseId).map(::decryptEntity)
    }

    suspend fun getKeePassAccountRecords(databaseId: Long): List<SteamKeePassAccountRecord> {
        return dao.getAccountsByKeePass(databaseId).mapNotNull { entity ->
            val entryUuid = entity.keepassEntryUuid ?: return@mapNotNull null
            runCatching {
                SteamKeePassAccountRecord(
                    account = decryptEntity(entity),
                    entryUuid = entryUuid,
                    groupPath = null
                )
            }.getOrNull()
        }
    }

    suspend fun syncKeePassAccountsCache(
        databaseId: Long,
        records: List<SteamKeePassAccountRecord>
    ) {
        val existingEntities = dao.getAccountsByKeePass(databaseId)
        val existingByUuid = existingEntities.associateBy { it.keepassEntryUuid }
        val newRecordUuids = records.map { it.entryUuid }.toSet()

        existingEntities.filter { it.keepassEntryUuid !in newRecordUuids }.forEach {
            dao.deleteById(it.id)
        }

        records.forEachIndexed { index, record ->
            val existing = existingByUuid[record.entryUuid]
            val now = System.currentTimeMillis()
            val entity = SteamAccountEntity(
                id = existing?.id ?: 0L,
                steamId = encrypt(record.account.steamId),
                accountName = encrypt(record.account.accountName),
                displayName = encrypt(record.account.displayName),
                deviceId = encrypt(record.account.deviceId),
                sharedSecret = encrypt(record.account.sharedSecret),
                identitySecret = record.account.identitySecret?.let(::encrypt),
                revocationCode = record.account.revocationCode?.let(::encrypt),
                tokenGid = record.account.tokenGid?.let(::encrypt),
                accessToken = record.account.accessToken?.let(::encrypt),
                refreshToken = record.account.refreshToken?.let(::encrypt),
                steamLoginSecure = record.account.steamLoginSecure?.let(::encrypt),
                rawSteamGuardJson = encrypt(record.account.rawSteamGuardJson),
                selected = record.account.selected,
                sortOrder = record.account.sortOrder.takeIf { it >= 0 } ?: index,
                createdAt = existing?.createdAt ?: record.account.createdAt.takeIf { it > 0L } ?: now,
                updatedAt = now,
                keepassDatabaseId = databaseId,
                keepassEntryUuid = record.entryUuid
            )
            if (existing == null) {
                dao.insert(entity)
            } else {
                dao.update(entity)
            }
        }
    }

    suspend fun deleteKeePassAccountCache(databaseId: Long, entryUuid: String) {
        dao.deleteAccountByKeePassEntry(databaseId, entryUuid)
    }

    internal fun encryptEntity(account: SteamAccount): SteamAccountEntity = SteamAccountEntity(
        id = account.id, steamId = encrypt(account.steamId), accountName = encrypt(account.accountName),
        displayName = encrypt(account.displayName), deviceId = encrypt(account.deviceId),
        sharedSecret = encrypt(account.sharedSecret), identitySecret = account.identitySecret?.let(::encrypt),
        revocationCode = account.revocationCode?.let(::encrypt), tokenGid = account.tokenGid?.let(::encrypt),
        accessToken = account.accessToken?.let(::encrypt), refreshToken = account.refreshToken?.let(::encrypt),
        steamLoginSecure = account.steamLoginSecure?.let(::encrypt), rawSteamGuardJson = encrypt(account.rawSteamGuardJson),
        selected = account.selected, sortOrder = account.sortOrder, createdAt = account.createdAt,
        updatedAt = account.updatedAt, categoryId = account.categoryId
    )

    internal fun decryptEntity(entity: SteamAccountEntity): SteamAccount {
        val resolvedId = if (entity.keepassDatabaseId != null && entity.keepassEntryUuid != null) {
            SteamKeePassAccountStore.runtimeAccountId(entity.keepassDatabaseId, entity.keepassEntryUuid)
        } else {
            entity.id
        }
        return SteamAccount(
            id = resolvedId,
            steamId = decrypt(entity.steamId).orEmpty(),
            accountName = decrypt(entity.accountName).orEmpty(),
            displayName = decrypt(entity.displayName).orEmpty(),
            deviceId = decrypt(entity.deviceId).orEmpty(),
            sharedSecret = decrypt(entity.sharedSecret).orEmpty(),
            identitySecret = decrypt(entity.identitySecret),
            revocationCode = decrypt(entity.revocationCode),
            tokenGid = decrypt(entity.tokenGid),
            accessToken = decrypt(entity.accessToken),
            refreshToken = decrypt(entity.refreshToken),
            steamLoginSecure = decrypt(entity.steamLoginSecure),
            rawSteamGuardJson = decrypt(entity.rawSteamGuardJson).orEmpty(),
            selected = entity.selected,
            sortOrder = entity.sortOrder,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
            categoryId = entity.categoryId
        )
    }
}
