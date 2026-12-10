package takagi.ru.monica.steam.data

import java.security.MessageDigest
import java.util.Date
import java.util.UUID
import takagi.ru.monica.attachments.executor.KeePassAttachmentRef
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.LOGIN_TYPE_STEAM_MAFILE
import takagi.ru.monica.steam.importer.SteamMaFileBackupCodec
import takagi.ru.monica.steam.importer.SteamMaFileParser
import takagi.ru.monica.steam.importer.SteamMaFilePayload
import takagi.ru.monica.utils.KeePassCustomFieldData
import takagi.ru.monica.utils.KeePassEntryData
import takagi.ru.monica.utils.KeePassKdbxService

data class SteamKeePassLoadReport(
    val records: List<SteamKeePassAccountRecord>,
    val markedEntryCount: Int,
    val attachmentCount: Int,
    val parsedCount: Int,
    val missingAttachmentCount: Int,
    val invalidMaFileCount: Int,
    val skippedRecycleBinCount: Int
)

data class SteamKeePassAccountRecord(
    val account: SteamAccount,
    val entryUuid: String,
    val groupPath: String?
)

data class SteamKeePassAccountUpdate(
    val entryUuid: String?,
    val groupPath: String?,
    val account: SteamAccount
)

class SteamKeePassAccountStore(
    private val service: KeePassKdbxService,
    private val parser: SteamMaFileParser = SteamMaFileParser()
) {
    suspend fun ensureDatabaseReady(databaseId: Long) {
        service.readPasswordEntries(databaseId).getOrThrow()
    }

    suspend fun moveToGroup(databaseId: Long, entryUuid: String, groupPath: String?) {
        service.moveNativeEntry(databaseId, entryUuid, databaseId, groupPath).getOrThrow()
    }

    suspend fun listGroups(databaseId: Long) = service.listGroups(databaseId).getOrThrow()

    suspend fun loadAccountsWithReport(databaseId: Long): SteamKeePassLoadReport {
        val entries = service.readPasswordEntries(databaseId).getOrThrow()
        var skippedRecycleBinCount = 0
        var markedEntryCount = 0
        var totalAttachmentCount = 0
        var missingAttachmentCount = 0
        var invalidMaFileCount = 0
        var parsedCount = 0

        val validMarkedEntries = entries.filter { entry ->
            if (entry.isInRecycleBin) {
                skippedRecycleBinCount++
                false
            } else {
                true
            }
        }.filter { entry ->
            val isMarked = SteamExternalMaFileContract.isMarked(
                entry.customFields.map { it.title to it.value }
            )
            if (isMarked) markedEntryCount++
            isMarked
        }

        val records = mutableListOf<SteamKeePassAccountRecord>()
        for (entry in validMarkedEntries) {
            val entryUuid = entry.entryUuid?.takeIf(String::isNotBlank) ?: continue
            val attachments = service.readEntryAttachments(databaseId, entryUuid).getOrNull().orEmpty()
            totalAttachmentCount += attachments.size
            val candidateNames = SteamExternalMaFileContract.candidateFileNames(
                attachments.map { it.fileName }
            )
            val candidates = candidateNames
                .flatMap { name -> attachments.filter { it.fileName == name } }
                .distinctBy { it.hashHex to it.fileName }
            if (candidates.isEmpty()) {
                missingAttachmentCount++
                continue
            }
            var loadedForEntry: SteamKeePassAccountRecord? = null
            for (candidate in candidates) {
                if (candidate.sizeBytes > SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
                    invalidMaFileCount++
                    continue
                }
                val bytes = service.readAttachmentBytes(
                    databaseId = databaseId,
                    entryUuid = entryUuid,
                    hashHex = KeePassAttachmentRef.from(candidate.hashHex, candidate.fileName).encode()
                ).getOrNull()
                if (bytes == null || bytes.isEmpty() || bytes.size > SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
                    bytes?.fill(0)
                    invalidMaFileCount++
                    continue
                }
                val parsed = try {
                    parser.parse(
                        maFileContent = bytes.toString(Charsets.UTF_8),
                        fileName = candidate.fileName
                    )
                } catch (_: Throwable) {
                    null
                } finally {
                    bytes.fill(0)
                }
                if (parsed != null) {
                    val displayName = entry.title.trim().takeIf { title ->
                        title.isNotBlank() && title != parsed.accountName && title != parsed.steamId
                    } ?: parsed.displayName
                    loadedForEntry = SteamKeePassAccountRecord(
                        account = parsed.copy(displayName = displayName).toSteamAccount(
                            id = runtimeAccountId(databaseId, entryUuid)
                        ).copy(storageFolderId = entry.groupPath),
                        entryUuid = entryUuid,
                        groupPath = entry.groupPath
                    )
                    parsedCount++
                    break
                } else {
                    invalidMaFileCount++
                }
            }
            if (loadedForEntry != null) {
                records.add(loadedForEntry)
            }
        }

        val indexed = records.mapIndexed { index, record ->
            record.copy(
                account = record.account.copy(
                    selected = index == 0,
                    sortOrder = index
                )
            )
        }

        return SteamKeePassLoadReport(
            records = indexed,
            markedEntryCount = markedEntryCount,
            attachmentCount = totalAttachmentCount,
            parsedCount = parsedCount,
            missingAttachmentCount = missingAttachmentCount,
            invalidMaFileCount = invalidMaFileCount,
            skippedRecycleBinCount = skippedRecycleBinCount
        )
    }

    suspend fun loadAccounts(databaseId: Long): List<SteamKeePassAccountRecord> {
        return loadAccountsWithReport(databaseId).records
    }

    suspend fun upsertPayload(
        databaseId: Long,
        payload: SteamMaFilePayload,
        existingEntryUuid: String? = null,
        groupPath: String? = null
    ): SteamKeePassAccountRecord {
        val existing = existingEntryUuid
            ?.let { uuid -> loadAccounts(databaseId).firstOrNull { it.entryUuid == uuid } }
            ?: payload.steamId.takeIf(String::isNotBlank)?.let { steamId ->
                loadAccounts(databaseId).firstOrNull { it.account.steamId == steamId }
            }
        return upsertAccount(
            databaseId = databaseId,
            entryUuid = existing?.entryUuid,
            groupPath = existing?.groupPath ?: groupPath,
            account = payload.toSteamAccount(
                id = existing?.account?.id ?: 0L
            )
        )
    }

    suspend fun upsertAccount(
        databaseId: Long,
        entryUuid: String?,
        groupPath: String?,
        account: SteamAccount
    ): SteamKeePassAccountRecord = upsertAccounts(
        databaseId = databaseId,
        updates = listOf(
            SteamKeePassAccountUpdate(
                entryUuid = entryUuid,
                groupPath = groupPath,
                account = account
            )
        )
    ).single()

    /**
     * Writes several Steam entries in one KDBX mutation. A maFile is an
     * attachment, so calling the single-account API in a loop would perform
     * a complete KDF/encode for every account.
     */
    suspend fun upsertAccounts(
        databaseId: Long,
        updates: List<SteamKeePassAccountUpdate>
    ): List<SteamKeePassAccountRecord> {
        if (updates.isEmpty()) return emptyList()
        val existingEntries = service.readPasswordEntries(databaseId).getOrThrow()
            .associateBy { it.entryUuid }
        val requests = updates.map { update ->
            val resolvedUuid = update.entryUuid?.takeIf(String::isNotBlank)
                ?: UUID.randomUUID().toString()
            val title = update.account.displayName
                .ifBlank { update.account.accountName }
                .ifBlank { update.account.visibleSteamId }
                .ifBlank { "Steam" }
            val entry = PasswordEntry(
                title = title,
                website = "https://steamcommunity.com",
                username = update.account.accountName,
                password = "",
                loginType = LOGIN_TYPE_STEAM_MAFILE,
                notes = "",
                createdAt = Date(
                    update.account.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                ),
                updatedAt = Date(),
                keepassDatabaseId = databaseId,
                keepassGroupPath = update.groupPath,
                keepassEntryUuid = resolvedUuid
            )
            val preservedFields = existingEntries[resolvedUuid]
                ?.customFields
                .orEmpty()
                .filterNot {
                    it.title.equals(
                        SteamExternalMaFileContract.MARKER_FIELD,
                        ignoreCase = true
                    )
                }
            val marker = preservedFields + KeePassCustomFieldData(
                title = SteamExternalMaFileContract.MARKER_FIELD,
                value = SteamExternalMaFileContract.MARKER_VALUE,
                isProtected = false,
                sortOrder = preservedFields.size
            )
            val maFileBytes = SteamMaFileBackupCodec.encode(update.account)
                .toByteArray(Charsets.UTF_8)
            check(maFileBytes.size in 1..SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
                "Steam maFile exceeds the 1 MiB attachment limit"
            }
            val request = KeePassKdbxService.KeePassAttachmentUpsertRequest(
                entry = entry,
                customFields = marker,
                attachmentFileName = SteamExternalMaFileContract.attachmentFileName(update.account),
                attachmentBytes = maFileBytes,
                memoryProtection = true,
                compressed = true,
                removeAttachmentPredicate = { SteamExternalMaFileContract.isMaFile(it) }
            )
            resolvedUuid to request
        }
        try {
            service.upsertPasswordEntriesWithAttachments(
                databaseId = databaseId,
                requests = requests.map { it.second }
            ).getOrThrow()
        } finally {
            requests.forEach { (_, request) -> request.attachmentBytes.fill(0) }
        }
        val now = System.currentTimeMillis()
        return updates.mapIndexed { index, update ->
            val resolvedUuid = requests[index].first
            SteamKeePassAccountRecord(
                account = update.account.copy(
                    id = runtimeAccountId(databaseId, resolvedUuid),
                    storageFolderId = update.groupPath,
                    updatedAt = now
                ),
                entryUuid = resolvedUuid,
                groupPath = update.groupPath
            )
        }
    }

    suspend fun deleteAccount(
        databaseId: Long,
        entryUuid: String,
        groupPath: String?
    ) {
        service.deletePasswordEntries(
            databaseId = databaseId,
            entries = listOf(
                PasswordEntry(
                    title = "Steam",
                    website = "",
                    username = "",
                    password = "",
                    keepassDatabaseId = databaseId,
                    keepassGroupPath = groupPath,
                    keepassEntryUuid = entryUuid
                )
            )
        ).getOrThrow()
    }

    private suspend fun loadEntry(
        databaseId: Long,
        entry: KeePassEntryData
    ): SteamKeePassAccountRecord? {
        val entryUuid = entry.entryUuid?.takeIf(String::isNotBlank) ?: return null
        val attachments = service.readEntryAttachments(databaseId, entryUuid).getOrNull() ?: return null
        val candidateNames = SteamExternalMaFileContract.candidateFileNames(
            attachments.map { it.fileName }
        )
        val candidates = candidateNames
            .flatMap { name -> attachments.filter { it.fileName == name } }
            .distinctBy { it.hashHex to it.fileName }
        for (candidate in candidates) {
            if (candidate.sizeBytes > SteamExternalMaFileContract.MAX_MAFILE_BYTES) continue
            val bytes = service.readAttachmentBytes(
                databaseId = databaseId,
                entryUuid = entryUuid,
                hashHex = KeePassAttachmentRef.from(candidate.hashHex, candidate.fileName).encode()
            ).getOrNull() ?: continue
            if (bytes.isEmpty() || bytes.size > SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
                bytes.fill(0)
                continue
            }
            val parsed = try {
                parser.parse(
                    maFileContent = bytes.toString(Charsets.UTF_8),
                    fileName = candidate.fileName
                )
            } catch (_: Throwable) {
                null
            } finally {
                bytes.fill(0)
            }
            if (parsed != null) {
                val displayName = entry.title.trim().takeIf { title ->
                    title.isNotBlank() && title != parsed.accountName && title != parsed.steamId
                } ?: parsed.displayName
                return SteamKeePassAccountRecord(
                    account = parsed.copy(displayName = displayName).toSteamAccount(
                        id = runtimeAccountId(databaseId, entryUuid)
                    ).copy(storageFolderId = entry.groupPath),
                    entryUuid = entryUuid,
                    groupPath = entry.groupPath
                )
            }
        }
        return null
    }

    private fun SteamMaFilePayload.toSteamAccount(id: Long): SteamAccount {
        val now = System.currentTimeMillis()
        return SteamAccount(
            id = id,
            steamId = steamId,
            accountName = accountName,
            displayName = displayName,
            deviceId = deviceId,
            sharedSecret = sharedSecret,
            identitySecret = identitySecret,
            revocationCode = revocationCode,
            tokenGid = tokenGid,
            accessToken = accessToken,
            refreshToken = refreshToken,
            steamLoginSecure = steamLoginSecure,
            rawSteamGuardJson = rawJson,
            selected = true,
            sortOrder = 0,
            createdAt = now,
            updatedAt = now
        )
    }

    companion object {
        fun runtimeAccountId(databaseId: Long, entryUuid: String): Long {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("keepass:$databaseId:$entryUuid".toByteArray(Charsets.UTF_8))
            var value = 0L
            repeat(7) { index ->
                value = (value shl 8) or (digest[index].toLong() and 0xff)
            }
            return -value.coerceAtLeast(1L)
        }
    }
}
