package takagi.ru.monica.keepass

import kotlinx.coroutines.flow.first
import takagi.ru.monica.authenticator.AuthenticatorInventory
import takagi.ru.monica.authenticator.AuthenticatorRecordKind
import takagi.ru.monica.authenticator.toAuthenticatorOwner
import takagi.ru.monica.authenticator.toAuthenticatorRecord
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.repository.PasswordRepository
import takagi.ru.monica.repository.SecureItemRepository
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.util.TotpDataResolver

enum class ConsolidationConflictStatus {
    MATCHING,
    TARGET_EMPTY,
    CONFLICT
}

data class ConsolidationCandidate(
    val sourceItem: SecureItem,
    val sourceTotpData: TotpData,
    val targetPassword: PasswordEntry,
    val targetTotpData: TotpData?,
    val conflictStatus: ConsolidationConflictStatus,
    val isSameDatabase: Boolean,
    val hasExtraContent: Boolean,
    val sourceFingerprint: String? = null,
    val targetFingerprint: String? = null,
    val retainedNotes: String? = null
) {
    val recommendedUseSource: Boolean? get() = when (conflictStatus) {
        ConsolidationConflictStatus.TARGET_EMPTY,
        ConsolidationConflictStatus.MATCHING -> true
        ConsolidationConflictStatus.CONFLICT -> false
    }

    val recommendedRemoveSource: Boolean get() = !hasExtraContent && isSameDatabase
}

data class ConsolidationScanIssue(val sourceTitle: String, val targetTitle: String, val reason: String)

data class ConsolidationPlan(
    val candidates: List<ConsolidationCandidate>,
    val issues: List<ConsolidationScanIssue> = emptyList()
)

data class ConsolidationOutcome(val sourceRemoved: Boolean, val sourceRetained: Boolean)

data class NativeOtpInspection(val fingerprint: String, val hasExtraContent: Boolean, val totpData: TotpData? = null, val hasOtpFields: Boolean = false, val notes: String? = null)

class KeePassBoundOtpConsolidator(
    private val passwordRepository: PasswordRepository,
    private val secureItemRepository: SecureItemRepository,
    private val securityManager: SecurityManager?,
    private val inspectNative: (suspend (Long, String) -> NativeOtpInspection)? = null,
    private val consolidateNative: (suspend (ConsolidationCandidate, TotpData, SecureItem, Boolean) -> Boolean)? = null,
    private val finishNativeSource: (suspend (ConsolidationCandidate, SecureItem, Boolean) -> Boolean)? = null
) {
    suspend fun planConsolidation(databaseId: Long? = null): ConsolidationPlan {
        val storedItems = secureItemRepository.getItemsByType(ItemType.TOTP).first()
        val allPasswords = passwordRepository.getAllPasswordEntries().first()
        val authenticatorOwners = passwordRepository.getActiveAuthenticatorEntries().first()
            .map(PasswordEntry::toAuthenticatorOwner)
        val ownerIndex = AuthenticatorInventory.build(
            records = emptyList(),
            owners = authenticatorOwners,
        )
        val passwordsById = allPasswords.associateBy { it.id }
        val candidates = mutableListOf<ConsolidationCandidate>()
        val issues = mutableListOf<ConsolidationScanIssue>()
        for (item in storedItems) {
            if (item.isDeleted) continue
            val rawData = parseItemTotpData(item) ?: continue
            val target = rawData.boundPasswordId?.let(passwordsById::get) ?: continue
            if (target.keepassDatabaseId == null || target.isDeleted || target.isArchived) continue
            // A per-database action scans legacy sources stored in the selected database.
            if (databaseId != null && item.keepassDatabaseId != databaseId) continue
            // A native login projection is already consolidated; never offer to delete its login.
            val record = item.toAuthenticatorRecord(rawData)
            if (ownerIndex.ownerOf(record) != null) continue
            try {
                candidates += candidate(item, rawData, target, preferNativeSource = true)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { issues += ConsolidationScanIssue(item.title, target.title, error.message.orEmpty()) }
        }
        return ConsolidationPlan(candidates, issues)
    }

    suspend fun candidate(source: SecureItem, data: TotpData, target: PasswordEntry, preferNativeSource: Boolean = false): ConsolidationCandidate {
        require(target.keepassDatabaseId != null && !target.isDeleted && !target.isArchived)
        val sourceInspection = source.keepassDatabaseId?.let { db ->
            requireNotNull(inspectNative)(db, requireNotNull(source.keepassEntryUuid))
        }
        if (preferNativeSource) require(sourceInspection?.hasOtpFields != true || sourceInspection.totpData != null) { "Source OTP cannot be read safely" }
        val targetInspection = requireNotNull(inspectNative)(target.keepassDatabaseId, requireNotNull(target.keepassEntryUuid))
        require(!targetInspection.hasOtpFields || targetInspection.totpData != null) { "Cannot safely replace an unreadable login OTP" }
        val targetTotp = targetInspection.totpData
        val sourceData = if (preferNativeSource) sourceInspection?.totpData?.let {
            data.copy(secret = it.secret, period = it.period, digits = it.digits, algorithm = it.algorithm,
                otpType = it.otpType, counter = it.counter)
        } ?: data else data
        return ConsolidationCandidate(
            source, sourceData, target, targetTotp,
            when {
                targetTotp == null -> ConsolidationConflictStatus.TARGET_EMPTY
                KeePassOtpConsolidationPolicy.matching(sourceData, targetTotp) -> ConsolidationConflictStatus.MATCHING
                else -> ConsolidationConflictStatus.CONFLICT
            },
            source.keepassDatabaseId == target.keepassDatabaseId,
            (source.imagePaths.isNotBlank() && source.imagePaths != "[]") ||
                sourceInspection?.hasExtraContent == true || KeePassOtpConsolidationPolicy.hasUnmigratableContent(data),
            sourceInspection?.fingerprint, targetInspection.fingerprint, sourceInspection?.notes ?: source.notes
        )
    }

    suspend fun replaceLoginOtp(candidate: ConsolidationCandidate, data: TotpData): Result<Unit> = runCatching {
        check(passwordRepository.getPasswordEntryById(candidate.targetPassword.id) == candidate.targetPassword) { "Login changed since preview" }
        val target = candidate.targetPassword
        val targetOtp = candidate.targetTotpData
        val sourceOtp = candidate.sourceTotpData

        val targetHasIcon = target.customIconType != "NONE" && !target.customIconValue.isNullOrBlank()
        val sourceHasIcon = sourceOtp.customIconType != "NONE" && !sourceOtp.customIconValue.isNullOrBlank()
        val dataHasIcon = data.customIconType != "NONE" && !data.customIconValue.isNullOrBlank()

        val mergedApp = when {
            target.appPackageName.isNotBlank() -> target.appPackageName
            data.associatedApp.isNotBlank() -> data.associatedApp
            else -> sourceOtp.associatedApp
        }
        val mergedLink = when {
            target.website.isNotBlank() -> target.website
            data.link.isNotBlank() -> data.link
            else -> sourceOtp.link
        }
        val (mergedIconType, mergedIconValue, mergedIconUpdatedAt) = when {
            targetHasIcon -> Triple(target.customIconType, target.customIconValue, target.customIconUpdatedAt)
            dataHasIcon -> Triple(data.customIconType, data.customIconValue, data.customIconUpdatedAt)
            sourceHasIcon -> Triple(sourceOtp.customIconType, sourceOtp.customIconValue, sourceOtp.customIconUpdatedAt)
            else -> Triple("NONE", null, 0L)
        }
        val mergedData = data.copy(
            associatedApp = mergedApp,
            link = mergedLink,
            customIconType = mergedIconType,
            customIconValue = mergedIconValue,
            customIconUpdatedAt = mergedIconUpdatedAt
        )

        requireNotNull(consolidateNative)(candidate.copy(sourceItem = candidate.sourceItem.copy(keepassDatabaseId = null)), mergedData, candidate.sourceItem, false)

        val sourceNotes = candidate.retainedNotes ?: candidate.sourceItem.notes
        val mergedNotes = KeePassOtpConsolidationPolicy.mergeNotes(target.notes, sourceNotes)
        val shouldUpdateAppPackage = target.appPackageName.isBlank() && mergedApp.isNotBlank()
        val shouldUpdateWebsite = target.website.isBlank() && mergedLink.isNotBlank()
        val shouldUpdateIcon = !targetHasIcon && mergedIconValue != null
        val shouldUpdateNotes = mergedNotes != target.notes
        val updatedTarget = if (shouldUpdateAppPackage || shouldUpdateWebsite || shouldUpdateIcon || shouldUpdateNotes) {
            target.copy(
                appPackageName = if (shouldUpdateAppPackage) mergedApp else target.appPackageName,
                website = if (shouldUpdateWebsite) mergedLink else target.website,
                customIconType = if (shouldUpdateIcon) mergedIconType else target.customIconType,
                customIconValue = if (shouldUpdateIcon) mergedIconValue else target.customIconValue,
                customIconUpdatedAt = if (shouldUpdateIcon) mergedIconUpdatedAt else target.customIconUpdatedAt,
                notes = mergedNotes
            )
        } else {
            target
        }
        if (updatedTarget != target) {
            passwordRepository.updatePasswordEntry(updatedTarget)
        }
        passwordRepository.updateAuthenticatorKey(target.id,
            encode(TotpDataResolver.toBitwardenPayload(updatedTarget.title, mergedData)))
    }

    suspend fun applyCandidate(
        candidate: ConsolidationCandidate,
        useSourceOtp: Boolean = true,
        removeSourceIfPure: Boolean = true
    ): Result<ConsolidationOutcome> = runCatching {
        val currentSource = secureItemRepository.getItemById(candidate.sourceItem.id)
        val currentTarget = passwordRepository.getPasswordEntryById(candidate.targetPassword.id)
        require(currentSource == candidate.sourceItem && currentTarget == candidate.targetPassword) {
            "OTP migration preview is stale; scan again"
        }
        val target = candidate.targetPassword
        require(target.keepassDatabaseId != null && !target.isDeleted && !target.isArchived)
        val sourceRecord = candidate.sourceItem.toAuthenticatorRecord(candidate.sourceTotpData)
        val sourceOwner = AuthenticatorInventory.build(
            records = listOf(sourceRecord),
            owners = listOf(target.toAuthenticatorOwner()),
        ).ownerOf(sourceRecord)
        require(sourceOwner == null || sourceRecord.kind != AuthenticatorRecordKind.NATIVE_PROJECTION) {
            "A login OTP projection cannot be deleted as a standalone authenticator"
        }

        val baseOtp = if (useSourceOtp) candidate.sourceTotpData else requireNotNull(candidate.targetTotpData)
        val targetOtp = candidate.targetTotpData
        val sourceOtp = candidate.sourceTotpData

        val targetHasIcon = target.customIconType != "NONE" && !target.customIconValue.isNullOrBlank()
        val sourceHasIcon = sourceOtp.customIconType != "NONE" && !sourceOtp.customIconValue.isNullOrBlank()
        val targetOtpHadIcon = targetOtp != null && targetOtp.customIconType != "NONE" && !targetOtp.customIconValue.isNullOrBlank()

        val mergedApp = when {
            target.appPackageName.isNotBlank() -> target.appPackageName
            baseOtp.associatedApp.isNotBlank() -> baseOtp.associatedApp
            else -> sourceOtp.associatedApp
        }
        val mergedLink = when {
            target.website.isNotBlank() -> target.website
            baseOtp.link.isNotBlank() -> baseOtp.link
            else -> sourceOtp.link
        }
        val (mergedIconType, mergedIconValue, mergedIconUpdatedAt) = when {
            targetHasIcon -> Triple(target.customIconType, target.customIconValue, target.customIconUpdatedAt)
            !useSourceOtp && targetOtpHadIcon -> Triple(targetOtp!!.customIconType, targetOtp.customIconValue, targetOtp.customIconUpdatedAt)
            sourceHasIcon -> Triple(sourceOtp.customIconType, sourceOtp.customIconValue, sourceOtp.customIconUpdatedAt)
            else -> Triple("NONE", null, 0L)
        }

        val cannotPreserveSourceMetadata =
            (sourceOtp.associatedApp.isNotBlank() && mergedApp != sourceOtp.associatedApp) ||
            (sourceOtp.link.isNotBlank() && mergedLink != sourceOtp.link) ||
            (sourceHasIcon && mergedIconValue != sourceOtp.customIconValue)

        val chosen = baseOtp.copy(
            associatedApp = mergedApp,
            link = mergedLink,
            customIconType = mergedIconType,
            customIconValue = mergedIconValue,
            customIconUpdatedAt = mergedIconUpdatedAt
        )

        val sourceNotes = candidate.retainedNotes ?: candidate.sourceItem.notes
        val mergedNotes = KeePassOtpConsolidationPolicy.mergeNotes(target.notes, sourceNotes)
        val shouldUpdateAppPackage = target.appPackageName.isBlank() && mergedApp.isNotBlank()
        val shouldUpdateWebsite = target.website.isBlank() && mergedLink.isNotBlank()
        val shouldUpdateIcon = !targetHasIcon && mergedIconValue != null
        val shouldUpdateNotes = mergedNotes != target.notes
        val updatedTarget = if (shouldUpdateAppPackage || shouldUpdateWebsite || shouldUpdateIcon || shouldUpdateNotes) {
            target.copy(
                appPackageName = if (shouldUpdateAppPackage) mergedApp else target.appPackageName,
                website = if (shouldUpdateWebsite) mergedLink else target.website,
                customIconType = if (shouldUpdateIcon) mergedIconType else target.customIconType,
                customIconValue = if (shouldUpdateIcon) mergedIconValue else target.customIconValue,
                customIconUpdatedAt = if (shouldUpdateIcon) mergedIconUpdatedAt else target.customIconUpdatedAt,
                notes = mergedNotes
            )
        } else {
            target
        }

        val originalPayload = securityManager?.decryptDataIfMonicaCiphertext(candidate.sourceItem.itemData) ?: candidate.sourceItem.itemData
        val json = kotlinx.serialization.json.Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val originalObject = runCatching { json.parseToJsonElement(originalPayload) as? kotlinx.serialization.json.JsonObject }.getOrNull()
        val unlinkedObject = json.parseToJsonElement(json.encodeToString(TotpData.serializer(), candidate.sourceTotpData.copy(boundPasswordId = null))) as kotlinx.serialization.json.JsonObject
        val unlinked = candidate.sourceItem.copy(
            notes = candidate.retainedNotes ?: candidate.sourceItem.notes,
            itemData = encode(kotlinx.serialization.json.JsonObject(originalObject.orEmpty() + unlinkedObject).toString()),
            updatedAt = java.util.Date()
        )
        val payload = TotpDataResolver.toBitwardenPayload(updatedTarget.title, chosen)
        val remove = removeSourceIfPure && !candidate.hasExtraContent && !cannotPreserveSourceMetadata
        val removed = if (candidate.isSameDatabase) {
            val nativeRemoved = requireNotNull(consolidateNative)(candidate, chosen, unlinked, remove)
            if (updatedTarget != target) {
                passwordRepository.updatePasswordEntry(updatedTarget)
            }
            passwordRepository.updateAuthenticatorKey(target.id, encode(payload))
            nativeRemoved
        } else {
            // Cross-database writes are ordered: durable target first, then the explicitly selected source action.
            val nativeTargetOnly = candidate.copy(sourceItem = candidate.sourceItem.copy(keepassDatabaseId = null))
            requireNotNull(consolidateNative)(nativeTargetOnly, chosen, unlinked, false)
            if (updatedTarget != target) {
                passwordRepository.updatePasswordEntry(updatedTarget)
            }
            passwordRepository.updateAuthenticatorKey(target.id, encode(payload))
            if (candidate.sourceItem.keepassDatabaseId != null) {
                requireNotNull(finishNativeSource)(candidate, unlinked, remove)
            } else {
                remove
            }
        }
        if (removed) secureItemRepository.deleteItem(candidate.sourceItem)
        else secureItemRepository.updateItem(unlinked)
        ConsolidationOutcome(removed, !removed)
    }

    private fun encode(value: String): String = securityManager?.encryptDataLegacyCompat(value) ?: value

    private fun parseItemTotpData(item: SecureItem): TotpData? = TotpDataResolver.parseStoredItemData(
        itemData = item.itemData,
        fallbackIssuer = item.title,
        decryptIfNeeded = { securityManager?.decryptDataIfMonicaCiphertext(it) ?: it }
    )
}
