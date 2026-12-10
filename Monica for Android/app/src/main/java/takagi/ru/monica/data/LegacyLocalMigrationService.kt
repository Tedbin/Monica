package takagi.ru.monica.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import takagi.ru.monica.attachments.AttachmentContainer
import takagi.ru.monica.attachments.model.AttachmentOwner
import takagi.ru.monica.passkey.PasskeyPrivateKeyStore
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import takagi.ru.monica.repository.KeePassWorkspaceRepository
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.steam.data.SteamAccountRepository
import takagi.ru.monica.steam.data.SteamDatabase
import takagi.ru.monica.steam.data.SteamKeePassAccountStore
import takagi.ru.monica.steam.importer.SteamMaFileBackupCodec
import takagi.ru.monica.steam.importer.SteamMaFileParser
import takagi.ru.monica.steam.importer.SteamMaFilePayload
import takagi.ru.monica.util.ImageManager
import takagi.ru.monica.utils.KeePassCustomFieldData
import takagi.ru.monica.utils.KeePassKdbxService
import java.util.UUID

/**
 * 旧本地业务数据迁移预览。
 *
 * 汇总设备上的密码、OTP、笔记、卡包、证件、地址、Passkey 及 Steam 令牌数量，
 * 明确区分可迁移项与受限项（如硬件不可导出私钥的 Passkey），禁止在预览中记录或泄露秘密。
 */
data class LegacyMigrationPreview(
    val passwordCount: Int = 0,
    val totpCount: Int = 0,
    val noteCount: Int = 0,
    val bankCardCount: Int = 0,
    val documentCount: Int = 0,
    val addressCount: Int = 0,
    val passkeyCount: Int = 0,
    val steamAccountCount: Int = 0,
    val totalCount: Int = 0,
    val migratableCount: Int = 0,
    val unsupportedPasskeys: Int = 0,
    val hasBoundNotes: Boolean = false,
    val boundNoteCount: Int = 0,
    val details: List<String> = emptyList()
)

/**
 * 迁移执行结果。
 */
data class LegacyMigrationResult(
    val successCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val errors: List<String> = emptyList()
)

/**
 * 受限的旧本地数据迁移服务。
 *
 * 迁移原则：
 * 1. 显式目标选择：用户明确指定目标 KeePass 数据库与分组；
 * 2. 源数据完整性：默认完整保留源 Room 记录，不自动删除或悄悄覆盖；
 * 3. 关联安全：保留 `boundNoteId` 历史值，分别处理独立笔记与密码备注；
 * 4. 幂等与可恢复：支持重复执行，记录进度与错误。
 */
class LegacyLocalMigrationService(
    private val context: Context,
    private val database: PasswordDatabase = PasswordDatabase.getDatabase(context),
    securityManagerProvider: (() -> SecurityManager)? = null,
    keepassBridgeProvider: (() -> KeePassCompatibilityBridge)? = null
) {
    private val securityManager by lazy { securityManagerProvider?.invoke() ?: SecurityManager(context) }
    private val keepassService by lazy { KeePassKdbxService(context, database.localKeePassDatabaseDao(), securityManager) }
    private val workspaceRepo by lazy { KeePassWorkspaceRepository(keepassService) }
    private val keepassBridge by lazy { keepassBridgeProvider?.invoke() ?: KeePassCompatibilityBridge(workspaceRepo) }

    suspend fun preview(): LegacyMigrationPreview = withContext(Dispatchers.IO) {
        val passwords = database.passwordEntryDao().getLocalBackupEntries()
        val boundNotes = passwords.count { it.boundNoteId != null }

        val totps = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.TOTP)
        val notes = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.NOTE)
        val cards = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.BANK_CARD)
        val documents = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.DOCUMENT)
        val addresses = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.BILLING_ADDRESS)

        val passkeys = database.passkeyDao().getAllLocalPasskeysSync()
        val migratablePasskeys = passkeys.count {
            it.passkeyMode == PasskeyEntry.MODE_KEEPASS_COMPAT ||
                PasskeyPrivateKeyStore.hasUsablePrivateKey(context, it.privateKeyAlias)
        }
        val unsupportedPasskeys = passkeys.size - migratablePasskeys

        val steamAccounts = runCatching {
            SteamDatabase.getDatabase(context).steamAccountDao().getAccounts()
        }.getOrDefault(emptyList())

        val total = passwords.size + totps.size + notes.size + cards.size + documents.size + addresses.size + passkeys.size + steamAccounts.size
        val migratable = passwords.size + totps.size + notes.size + cards.size + documents.size + addresses.size + migratablePasskeys + steamAccounts.size

        val detailsList = mutableListOf<String>()
        if (passwords.isNotEmpty()) detailsList.add("密码: ${passwords.size}")
        if (totps.isNotEmpty()) detailsList.add("TOTP: ${totps.size}")
        if (notes.isNotEmpty()) detailsList.add("笔记: ${notes.size}")
        if (cards.isNotEmpty()) detailsList.add("卡包: ${cards.size}")
        if (documents.isNotEmpty()) detailsList.add("证件: ${documents.size}")
        if (addresses.isNotEmpty()) detailsList.add("地址: ${addresses.size}")
        if (passkeys.isNotEmpty()) {
            detailsList.add("Passkey: ${passkeys.size} (可迁移: $migratablePasskeys, 硬件不可导出/私钥缺失: $unsupportedPasskeys)")
        }
        if (steamAccounts.isNotEmpty()) detailsList.add("Steam 令牌账号: ${steamAccounts.size}")
        if (boundNotes > 0) detailsList.add("包含关联独立笔记的密码条目: $boundNotes (将保留 boundNoteId 字段)")

        LegacyMigrationPreview(
            passwordCount = passwords.size,
            totpCount = totps.size,
            noteCount = notes.size,
            bankCardCount = cards.size,
            documentCount = documents.size,
            addressCount = addresses.size,
            passkeyCount = passkeys.size,
            steamAccountCount = steamAccounts.size,
            totalCount = total,
            migratableCount = migratable,
            unsupportedPasskeys = unsupportedPasskeys,
            hasBoundNotes = boundNotes > 0,
            boundNoteCount = boundNotes,
            details = detailsList
        )
    }

    suspend fun migrateToKeePass(
        targetDatabaseId: Long,
        targetGroupPath: String? = null,
        onProgress: ((current: Int, total: Int, label: String) -> Unit)? = null
    ): LegacyMigrationResult = withContext(Dispatchers.IO) {
        val kpRecord = database.localKeePassDatabaseDao().getDatabaseById(targetDatabaseId)
            ?: return@withContext LegacyMigrationResult(
                failedCount = 1,
                errors = listOf("目标 KeePass 数据库不存在 (ID=$targetDatabaseId)")
            )

        if (keepassBridge.isDatabaseReadOnly(targetDatabaseId)) {
            return@withContext LegacyMigrationResult(
                failedCount = 1,
                errors = listOf("目标 KeePass 数据库为只读状态，无法写入")
            )
        }

        var successCount = 0
        var skippedCount = 0
        var failedCount = 0
        val errors = mutableListOf<String>()

        val existingPasswords = workspaceRepo.readPasswordEntries(targetDatabaseId).getOrDefault(emptyList())
        val existingSecureItems = workspaceRepo.readSecureItems(targetDatabaseId).getOrDefault(emptyList()).map { it.item }
        val existingPasskeys = workspaceRepo.readPasskeyEntries(targetDatabaseId).getOrDefault(emptyList())

        val passwords = database.passwordEntryDao().getLocalBackupEntries()
        val totps = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.TOTP)
        val notes = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.NOTE)
        val cards = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.BANK_CARD)
        val documents = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.DOCUMENT)
        val addresses = database.secureItemDao().getActiveLocalItemsByTypeSync(ItemType.BILLING_ADDRESS)
        val passkeys = database.passkeyDao().getAllLocalPasskeysSync()
        val steamRepo = SteamAccountRepository(SteamDatabase.getDatabase(context).steamAccountDao(), securityManager)
        val steamAccounts = runCatching {
            steamRepo.getAccounts()
        }.getOrDefault(emptyList())

        val totalItems = passwords.size + totps.size + notes.size + cards.size + documents.size + addresses.size + passkeys.size + steamAccounts.size
        var currentProgress = 0

        // 1. 迁移密码
        for (entry in passwords) {
            currentProgress++
            onProgress?.invoke(currentProgress, totalItems, "正在迁移密码: ${entry.title}")
            try {
                val plainPassword = securityManager.decryptData(entry.password).ifBlank { entry.password }
                val customFields = database.customFieldDao().getFieldsByEntryIdSync(entry.id)
                    .map { KeePassCustomFieldData(it.title, it.value, it.isProtected) }

                val matchingExisting = existingPasswords.firstOrNull { existing ->
                    existing.title.equals(entry.title, ignoreCase = true) &&
                        existing.username.equals(entry.username, ignoreCase = true)
                }
                val targetTitle = if (matchingExisting != null) {
                    if (matchingExisting.password == plainPassword && matchingExisting.notes == entry.notes) {
                        skippedCount++
                        continue
                    }
                    "${entry.title} (本地迁移)"
                } else {
                    entry.title
                }

                val targetUuid = entry.keepassEntryUuid ?: UUID.randomUUID().toString()
                val targetEntry = entry.copy(
                    title = targetTitle,
                    keepassDatabaseId = targetDatabaseId,
                    keepassEntryUuid = targetUuid,
                    keepassGroupPath = targetGroupPath ?: entry.keepassGroupPath
                )
                val res = keepassBridge.upsertLegacyPasswordEntries(
                    databaseId = targetDatabaseId,
                    entries = listOf(targetEntry),
                    resolvePassword = { plainPassword },
                    customFieldsByEntryId = mapOf(entry.id to customFields)
                )
                if (res.isSuccess) {
                    val attachmentFacade = AttachmentContainer.facade(context)
                    val sourceAttachments = runCatching { attachmentFacade.listByPassword(entry.id) }.getOrDefault(emptyList())
                    if (sourceAttachments.isNotEmpty()) {
                        val copied = runCatching {
                            attachmentFacade.copyAttachmentsToKeePassEntry(
                                sourcePasswordId = entry.id,
                                targetPasswordId = null,
                                targetDatabaseId = targetDatabaseId,
                                targetEntryUuid = targetUuid
                            )
                        }.getOrDefault(0)
                        if (copied < sourceAttachments.size) {
                            failedCount++
                            errors.add("密码 [${entry.title}] 附件迁移未完全完成: 期望 ${sourceAttachments.size}，实际 $copied")
                            continue
                        }
                    }
                    successCount++
                } else {
                    failedCount++
                    errors.add("密码 [${entry.title}] 迁移失败: ${res.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                failedCount++
                errors.add("密码 [${entry.title}] 迁移异常: ${e.message}")
            }
        }

        // 2. 迁移安全项 (TOTP, Note, BankCard, Document, Address)
        val allSecureItems = totps + notes + cards + documents + addresses
        for (item in allSecureItems) {
            currentProgress++
            onProgress?.invoke(currentProgress, totalItems, "正在迁移安全项: ${item.title}")
            try {
                val plainItemData = securityManager.decryptData(item.itemData).ifBlank { item.itemData }

                val matchingExisting = existingSecureItems.firstOrNull { existing ->
                    existing.itemType == item.itemType && existing.title.equals(item.title, ignoreCase = true)
                }
                val targetTitle = if (matchingExisting != null) {
                    val existingPlain = securityManager.decryptData(matchingExisting.itemData).ifBlank { matchingExisting.itemData }
                    if (existingPlain == plainItemData && matchingExisting.notes == item.notes) {
                        skippedCount++
                        continue
                    }
                    "${item.title} (本地迁移)"
                } else {
                    item.title
                }

                // Verify image attachments exist before reporting success
                val imagePaths = decodeSecureItemImagePaths(item.imagePaths)
                val hasMissingImages = imagePaths.any { path ->
                    path.isNotBlank() && ImageManager(context).readImageBytes(path) == null
                }
                if (hasMissingImages) {
                    failedCount++
                    errors.add("安全项 [${item.title}] 包含丢失或损坏的本地照片附件，无法完整迁移")
                    continue
                }

                val targetItemUuid = item.keepassEntryUuid ?: UUID.randomUUID().toString()
                val targetItem = item.copy(
                    title = targetTitle,
                    itemData = plainItemData,
                    keepassDatabaseId = targetDatabaseId,
                    keepassEntryUuid = targetItemUuid,
                    keepassGroupPath = targetGroupPath ?: item.keepassGroupPath
                )
                val res = keepassBridge.upsertLegacySecureItems(
                    databaseId = targetDatabaseId,
                    items = listOf(targetItem)
                )
                if (res.isSuccess) {
                    val attachmentFacade = AttachmentContainer.facade(context)
                    val sourceAttachments = runCatching {
                        attachmentFacade.list(AttachmentOwner.secureItem(item.id))
                    }.getOrDefault(emptyList())
                    if (sourceAttachments.isNotEmpty()) {
                        errors.add("安全项 [${item.title}] 包含 ${sourceAttachments.size} 个独立附件，KeePass 目标暂仅支持照片")
                    }
                    successCount++
                } else {
                    failedCount++
                    errors.add("安全项 [${item.title}] 迁移失败: ${res.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                failedCount++
                errors.add("安全项 [${item.title}] 迁移异常: ${e.message}")
            }
        }

        // 3. 迁移 Passkeys
        for (passkey in passkeys) {
            currentProgress++
            onProgress?.invoke(currentProgress, totalItems, "正在迁移 Passkey: ${passkey.rpId}")
            val hasUsableKey = passkey.passkeyMode == PasskeyEntry.MODE_KEEPASS_COMPAT ||
                PasskeyPrivateKeyStore.hasUsablePrivateKey(context, passkey.privateKeyAlias)
            if (!hasUsableKey) {
                skippedCount++
                errors.add("Passkey [${passkey.rpId} - ${passkey.userName}] 缺少可用私钥材料（依赖硬件 Keystore 或私钥损坏），已跳过")
                continue
            }

            val existingMatch = existingPasskeys.firstOrNull { it.credentialId == passkey.credentialId }
            if (existingMatch != null) {
                skippedCount++
                continue
            }

            try {
                val targetPasskey = passkey.copy(
                    passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT,
                    keepassDatabaseId = targetDatabaseId,
                    keepassGroupPath = targetGroupPath ?: passkey.keepassGroupPath
                )
                val res = keepassBridge.upsertLegacyPasskeys(
                    databaseId = targetDatabaseId,
                    passkeys = listOf(targetPasskey)
                )
                if (res.isSuccess) {
                    successCount++
                } else {
                    failedCount++
                    errors.add("Passkey [${passkey.rpId}] 迁移失败: ${res.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                failedCount++
                errors.add("Passkey [${passkey.rpId}] 迁移异常: ${e.message}")
            }
        }

        // 4. 迁移 Steam 账号
        val steamStore = SteamKeePassAccountStore(keepassService)
        val steamParser = SteamMaFileParser()
        for (account in steamAccounts) {
            currentProgress++
            onProgress?.invoke(currentProgress, totalItems, "正在迁移 Steam 账号: ${account.accountName}")
            try {
                val maFileJson = SteamMaFileBackupCodec.encode(account)
                val payload = steamParser.parse(
                    maFileContent = maFileJson,
                    fileName = SteamMaFileBackupCodec.fileName(account),
                    displayNameOverride = account.displayName.takeIf { it.isNotBlank() },
                    steamIdOverride = account.visibleSteamId.takeIf { it.isNotBlank() },
                    allowMissingSteamId = !account.hasRealSteamId
                )
                steamStore.upsertPayload(
                    databaseId = targetDatabaseId,
                    payload = payload,
                    groupPath = targetGroupPath
                )
                successCount++
            } catch (e: Exception) {
                failedCount++
                errors.add("Steam 账号 [${account.accountName}] 迁移失败: ${e.message}")
            }
        }

        LegacyMigrationResult(
            successCount = successCount,
            skippedCount = skippedCount,
            failedCount = failedCount,
            errors = errors
        )
    }

    private fun decodeSecureItemImagePaths(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching { Json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }
}
