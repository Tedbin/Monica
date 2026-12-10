package takagi.ru.monica.viewmodel


import android.content.Context
import takagi.ru.monica.attachments.AttachmentContainer
import takagi.ru.monica.attachments.CardFaceAttachmentManager
import takagi.ru.monica.attachments.model.AttachmentOwner
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.asMonicaLocalCopy
import takagi.ru.monica.data.hasOwnershipConflict
import takagi.ru.monica.data.model.BillingAddressData
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.repository.SecureItemRepository
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.LocalKeePassDatabaseDao
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import takagi.ru.monica.repository.KeePassWorkspaceRepository
import takagi.ru.monica.keepass.KeePassSecureItemCreateExecutor
import takagi.ru.monica.keepass.KeePassSecureItemDeleteExecutor
import takagi.ru.monica.keepass.KeePassSecureItemUpdateExecutor
import takagi.ru.monica.keepass.KeePassCrossDatabaseTransfer
import android.util.Log
import java.util.Date

data class ParsedBillingAddressItem(
    val item: SecureItem,
    val addressData: BillingAddressData
)

class BillingAddressViewModel(
    private val repository: SecureItemRepository,
    private val securityManager: SecurityManager? = null,
    context: Context? = null,
    private val localKeePassDatabaseDao: LocalKeePassDatabaseDao? = null
) : ViewModel() {

    private data class KeePassMutationIdentity(
        val groupPath: String?,
        val entryUuid: String?,
        val groupUuid: String?
    )

    private val transferContext = context?.applicationContext
    private val attachmentFacade = context?.applicationContext?.let(AttachmentContainer::facade)
    private val cardFaceAttachmentManager = CardFaceAttachmentManager(repository, attachmentFacade, null)

    private val safeLogTitle = "账单地址"

    private val keepassBridge = if (context != null && localKeePassDatabaseDao != null && securityManager != null) {
        KeePassCompatibilityBridge(
            KeePassWorkspaceRepository(
                context = context.applicationContext,
                dao = localKeePassDatabaseDao,
                securityManager = securityManager
            )
        )
    } else {
        null
    }
    private val keepassSecureItemCreateExecutor = KeePassSecureItemCreateExecutor(keepassBridge)
    private val keepassSecureItemDeleteExecutor = KeePassSecureItemDeleteExecutor(keepassBridge)
    private val keepassSecureItemUpdateExecutor = KeePassSecureItemUpdateExecutor(keepassBridge)

    private fun resolveKeePassMutationIdentity(
        existingItem: SecureItem?,
        targetDatabaseId: Long?,
        requestedGroupPath: String?
    ): KeePassMutationIdentity {
        if (targetDatabaseId == null) {
            return KeePassMutationIdentity(
                groupPath = null,
                entryUuid = null,
                groupUuid = null
            )
        }

        val sameDatabase = existingItem?.keepassDatabaseId == targetDatabaseId
        val resolvedGroupPath = requestedGroupPath ?: if (sameDatabase) existingItem?.keepassGroupPath else null
        val groupUnchanged = sameDatabase && resolvedGroupPath == existingItem?.keepassGroupPath

        return KeePassMutationIdentity(
            groupPath = resolvedGroupPath,
            entryUuid = KeePassCrossDatabaseTransfer.secureItemTargetEntryUuid(
                item = existingItem,
                databaseId = targetDatabaseId,
                groupPath = resolvedGroupPath
            ),
            groupUuid = if (groupUnchanged) existingItem?.keepassGroupUuid else null
        )
    }

    private suspend fun hasKeePassDatabase(databaseId: Long): Boolean {
        return localKeePassDatabaseDao?.getDatabaseById(databaseId) != null
    }

    init {
        viewModelScope.launch(Dispatchers.Default) {
            repairLegacyDetachedKeePassItems()
        }
    }

    private suspend fun repairLegacyDetachedKeePassItems() {
        repository.repairLegacyDetachedKeePassItems(::hasKeePassDatabase)
    }

    private val addressListSharingStarted = SharingStarted.WhileSubscribed(5000)
    private val allBillingAddressesSource: SharedFlow<List<SecureItem>> =
        repository.getItemsByType(ItemType.BILLING_ADDRESS)
            .shareIn(
                scope = viewModelScope,
                started = addressListSharingStarted,
                replay = 1,
            )

    val allBillingAddresses: StateFlow<List<SecureItem>> =
        allBillingAddressesSource
            .stateIn(
                scope = viewModelScope,
                started = addressListSharingStarted,
                initialValue = emptyList()
            )

    private val listDataCache = ItemDataSnapshotCache<BillingAddressData>()

    private val parsedBillingAddressesStateSource: Flow<LoadedListState<ParsedBillingAddressItem>> =
        allBillingAddressesSource
        .map { items ->
            val parsed = listDataCache.parse(items) { parseAddressData(it) }
            LoadedListState(
                items = items.mapIndexed { index, item ->
                    ParsedBillingAddressItem(
                        item = item,
                        addressData = parsed[index] ?: BillingAddressData()
                    )
                },
                isReady = true,
            )
        }
        .flowOn(Dispatchers.Default)

    val parsedBillingAddressesState: StateFlow<LoadedListState<ParsedBillingAddressItem>> =
        parsedBillingAddressesStateSource.stateIn(
            scope = viewModelScope,
            started = addressListSharingStarted,
            initialValue = LoadedListState(),
        )

    val parsedBillingAddressesReady: StateFlow<Boolean> = parsedBillingAddressesState
        .map { state -> state.isReady }
        .stateIn(
            scope = viewModelScope,
            started = addressListSharingStarted,
            initialValue = false,
        )

    val isLoading: StateFlow<Boolean> = parsedBillingAddressesReady
        .map { ready -> !ready }
        .stateIn(
            scope = viewModelScope,
            started = addressListSharingStarted,
            initialValue = true,
        )

    val parsedBillingAddresses: StateFlow<List<ParsedBillingAddressItem>> =
        parsedBillingAddressesState
            .map { state -> state.items }
            .stateIn(
                scope = viewModelScope,
                started = addressListSharingStarted,
                initialValue = emptyList(),
            )

    suspend fun getAddressById(id: Long): SecureItem? {
        val item = repository.getItemById(id) ?: return null
        val normalized = repository.normalizeLegacyDetachedKeePassItem(item, ::hasKeePassDatabase)
        return if (takagi.ru.monica.data.BusinessStoragePolicy.isAllowedBusinessItem(normalized)) normalized else null
    }

    fun addAddress(
        title: String,
        addressData: BillingAddressData,
        notes: String = "",
        isFavorite: Boolean = false,
        imagePaths: String = "",
        categoryId: Long? = null,
        keepassDatabaseId: Long? = null,
        keepassGroupPath: String? = null,
        mdbxDatabaseId: Long? = null,
        mdbxFolderId: String? = null,
        replicaGroupId: String? = null,
        cardFaceImageBytes: ByteArray? = null,
        onCreated: suspend (Long) -> Unit = {}
    ): Deferred<Long> {
        val isLocal = keepassDatabaseId == null && mdbxDatabaseId == null
        if (isLocal && !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            throw IllegalStateException("Creating items in Monica local storage is disabled")
        }
        val ownedImageBytes = cardFaceImageBytes?.copyOf()
        return viewModelScope.async {
            try {
                val keepassIdentity = resolveKeePassMutationIdentity(
                    existingItem = null,
                    targetDatabaseId = keepassDatabaseId,
                    requestedGroupPath = keepassGroupPath
                )
                val item = SecureItem(
                    id = 0,
                    itemType = ItemType.BILLING_ADDRESS,
                    title = title,
                    itemData = encodeAddressDataForLocalStorage(addressData),
                    notes = notes,
                    isFavorite = isFavorite,
                    categoryId = if (isLocal) categoryId else null,
                    keepassDatabaseId = keepassDatabaseId,
                    keepassGroupPath = keepassIdentity.groupPath,
                    keepassEntryUuid = keepassIdentity.entryUuid,
                    keepassGroupUuid = keepassIdentity.groupUuid,
                    mdbxDatabaseId = mdbxDatabaseId,
                    mdbxFolderId = if (mdbxDatabaseId != null) mdbxFolderId else null,
                    replicaGroupId = replicaGroupId,
                    imagePaths = imagePaths,
                    createdAt = Date(),
                    updatedAt = Date()
                )
                val newId = keepassSecureItemCreateExecutor.create(
                    item = item,
                    insertItem = repository::insertItem,
                    rollbackItem = repository::deleteItemById
                ) ?: throw IllegalStateException("Secure item could not be saved")
                onCreated(newId)
                if (addressData.cardFace != null) {
                    cardFaceAttachmentManager.update(newId, addressData.cardFace, ownedImageBytes, null).getOrThrow()
                }

                newId
            } finally {
                ownedImageBytes?.fill(0)
            }
        }
    }

    fun updateAddress(
        id: Long,
        title: String,
        addressData: BillingAddressData,
        notes: String = "",
        isFavorite: Boolean = false,
        imagePaths: String = "",
        categoryId: Long? = null,
        keepassDatabaseId: Long? = null,
        keepassGroupPath: String? = null,
        mdbxDatabaseId: Long? = null,
        mdbxFolderId: String? = null,
        replicaGroupId: String? = null,
        expectedMdbxRef: String? = null,
        cardFaceImageBytes: ByteArray? = null
    ): Deferred<Long> {
        var ownedImageBytes = cardFaceImageBytes?.copyOf()
        return viewModelScope.async {
            try {
                val latest = repository.getItemById(id) ?: error("Billing address no longer exists")
                // no-bitwarden: without native MDBX there is no editor ref to reload, so the guard must not block local saves.
                require(!takagi.ru.monica.data.FeatureFlags.ENABLE_MDBX || latest.mdbxDatabaseId == null || expectedMdbxRef != null) {
                    "Reload the MDBX editor before saving"
                }
                val existingItem = if (latest.mdbxDatabaseId != null) latest.copy(mdbxNativeRef = expectedMdbxRef) else latest
                takagi.ru.monica.bitwarden.service.BitwardenTransferGuard.requirePortable(transferContext, existingItem)
                val oldData = parseAddressData(existingItem.itemData)
                val backendChanged = existingItem.mdbxDatabaseId != mdbxDatabaseId ||
                    existingItem.keepassDatabaseId != keepassDatabaseId
                if (ownedImageBytes == null && addressData.cardFace != null && backendChanged) {
                    ownedImageBytes = cardFaceAttachmentManager.readImage(id, addressData.cardFace.imageAttachmentName)
                }
                val keepassIdentity = resolveKeePassMutationIdentity(
                    existingItem = existingItem,
                    targetDatabaseId = keepassDatabaseId,
                    requestedGroupPath = keepassGroupPath
                )
                val updatedItem = existingItem.copy(
                    title = title,
                    itemData = encodeAddressDataForLocalStorage(addressData),
                    notes = notes,
                    isFavorite = isFavorite,
                    categoryId = if (keepassDatabaseId == null && mdbxDatabaseId == null) categoryId else null,
                    keepassDatabaseId = keepassDatabaseId,
                    keepassGroupPath = keepassIdentity.groupPath,
                    keepassEntryUuid = keepassIdentity.entryUuid,
                    keepassGroupUuid = keepassIdentity.groupUuid,
                    bitwardenVaultId = null,
                    bitwardenCipherId = null,
                    bitwardenFolderId = null,
                    bitwardenRevisionDate = null,
                    bitwardenLocalModified = false,
                    syncStatus = "NONE",
                    mdbxDatabaseId = mdbxDatabaseId,
                    mdbxFolderId = if (mdbxDatabaseId != null) mdbxFolderId else null,
                    replicaGroupId = replicaGroupId ?: existingItem.replicaGroupId,
                    updatedAt = Date(),
                    imagePaths = imagePaths
                )

                val keepassSync = keepassSecureItemUpdateExecutor.syncUpdatedItem(
                    existingItem = existingItem,
                    updatedItem = updatedItem,
                    persistUpdate = { persistedItem ->
                        repository.updateItem(persistedItem)
                        if (addressData.cardFace != null || oldData?.cardFace != null) {
                            cardFaceAttachmentManager.update(
                                id, addressData.cardFace, ownedImageBytes, oldData?.cardFace?.imageAttachmentName,
                                ownerBackendChanged = backendChanged
                            ).getOrThrow()
                        }
                    }
                )
                if (keepassSync.isFailure) {
                    Log.e(
                        "BillingAddressViewModel",
                        "KeePass billing address update failed before local update: ${keepassSync.exceptionOrNull()?.message}"
                    )
                    throw IllegalStateException("Secure item could not be saved")
                }


                id
            } finally {
                ownedImageBytes?.fill(0)
            }
        }
    }

    fun deleteAddress(id: Long, softDelete: Boolean = true) {
        viewModelScope.launch {
            val item = repository.getItemById(id) ?: return@launch
            if (!softDelete) {
                if (!keepassSecureItemDeleteExecutor.delete(item, useRecycleBin = false)) {
                    Log.e("BillingAddressViewModel", "KeePass delete failed for address id=${item.id}")
                    return@launch
                }
                repository.deleteItem(item)
            } else {
                repository.softDeleteItem(item)
                if (item.keepassDatabaseId != null) {
                    viewModelScope.launch keepassDeleteSync@{
                        if (keepassSecureItemDeleteExecutor.delete(item, useRecycleBin = true)) {
                            Log.i("BillingAddressViewModel", "KeePass trash delete synced for address id=${item.id}")
                            return@keepassDeleteSync
                        }
                        Log.e("BillingAddressViewModel", "KeePass trash delete failed, reverting local trash state for address id=${item.id}")
                        repository.updateItem(item.copy(updatedAt = Date()))
                    }
                }
            }
        }
    }

    fun toggleFavorite(id: Long) {
        viewModelScope.launch {
            val item = repository.getItemById(id) ?: return@launch
            repository.updateItem(
                item.copy(
                    isFavorite = !item.isFavorite,
                    updatedAt = Date()
                )
            )
        }
    }

    fun updateSortOrders(items: List<Pair<Long, Int>>) {
        viewModelScope.launch {
            repository.updateSortOrders(items)
        }
    }

    suspend fun copyAddressToMonicaLocal(
        item: SecureItem,
        categoryId: Long?
    ): Long? {
        if (!FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) return null
        if (item.itemType != ItemType.BILLING_ADDRESS || item.hasOwnershipConflict()) return null
        takagi.ru.monica.bitwarden.service.BitwardenTransferGuard.requirePortable(transferContext, item)
        val localCopy = item.asMonicaLocalCopy(categoryId).copy(
            createdAt = Date(),
            updatedAt = Date()
        )
        return cloneAddressAttachments(item.id, repository.insertItem(localCopy))
    }

    suspend fun copyAddressToStorage(
        item: SecureItem,
        categoryId: Long?,
        keepassDatabaseId: Long? = null,
        keepassGroupPath: String? = null,
        mdbxDatabaseId: Long? = null,
        mdbxFolderId: String? = null
    ): Long? {
        if (item.itemType != ItemType.BILLING_ADDRESS) return null
        takagi.ru.monica.bitwarden.service.BitwardenTransferGuard.requirePortable(transferContext, item)
        val addressData = parseAddressData(item.itemData) ?: return null
        val isLocal = keepassDatabaseId == null && mdbxDatabaseId == null
        if (isLocal && !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) return null
        val keepassIdentity = resolveKeePassMutationIdentity(
            existingItem = null,
            targetDatabaseId = keepassDatabaseId,
            requestedGroupPath = keepassGroupPath
        )
        val copy = SecureItem(
            id = 0,
            itemType = ItemType.BILLING_ADDRESS,
            title = item.title,
            notes = item.notes,
            isFavorite = item.isFavorite,
            itemData = encodeAddressDataForLocalStorage(addressData),
            imagePaths = item.imagePaths,
            categoryId = if (mdbxDatabaseId == null && keepassDatabaseId == null) categoryId else null,
            keepassDatabaseId = keepassDatabaseId,
            keepassGroupPath = keepassIdentity.groupPath,
            keepassEntryUuid = keepassIdentity.entryUuid,
            keepassGroupUuid = keepassIdentity.groupUuid,
            mdbxDatabaseId = mdbxDatabaseId,
            mdbxFolderId = if (mdbxDatabaseId != null) mdbxFolderId else null,
            createdAt = Date(),
            updatedAt = Date()
        )
        val newId = keepassSecureItemCreateExecutor.create(
            item = copy,
            insertItem = repository::insertItem,
            rollbackItem = repository::deleteItemById
        ) ?: return null
        return cloneAddressAttachments(item.id, newId)
    }

    private suspend fun cloneAddressAttachments(sourceId: Long, targetId: Long): Long? {
        return try {
            val source = requireNotNull(repository.getItemById(sourceId))
            if (parseAddressData(source.itemData)?.cardFace != null) requireNotNull(attachmentFacade)
            attachmentFacade?.cloneAttachmentsToNewOwner(
                sourceOwner = AttachmentOwner.secureItem(sourceId),
                targetOwner = AttachmentOwner.secureItem(targetId)
            )
            targetId
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            repository.deleteItemById(targetId)
            null
        }
    }

    suspend fun moveAddressToStorage(
        id: Long,
        categoryId: Long?,
        keepassDatabaseId: Long? = null,
        keepassGroupPath: String? = null,
        mdbxDatabaseId: Long? = null,
        mdbxFolderId: String? = null
    ): Boolean {
        val item = repository.getItemById(id) ?: return false
        if (item.itemType != ItemType.BILLING_ADDRESS) return false
        val data = parseAddressData(item.itemData) ?: return false
        val isLocal = keepassDatabaseId == null && mdbxDatabaseId == null
        if (isLocal && !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) return false
        return try {
            updateAddress(
                expectedMdbxRef = item.mdbxNativeRef,
                id = id, title = item.title, addressData = data,
                notes = item.notes, isFavorite = item.isFavorite, imagePaths = item.imagePaths,
                categoryId = if (mdbxDatabaseId == null && keepassDatabaseId == null) categoryId else null,
                keepassDatabaseId = keepassDatabaseId, keepassGroupPath = keepassGroupPath,
                mdbxDatabaseId = mdbxDatabaseId, mdbxFolderId = mdbxFolderId,
                replicaGroupId = item.replicaGroupId
            ).await()
            true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    fun parseAddressData(jsonData: String): BillingAddressData? {
        return CardWalletDataCodec.parseBillingAddressData(
            raw = jsonData,
            decryptIfNeeded = ::decryptStoredSensitiveValue
        )
    }

    private fun encodeAddressDataForLocalStorage(addressData: BillingAddressData): String {
        return encodeStoredSensitiveValueForNewWrite(
            CardWalletDataCodec.encodeBillingAddressData(addressData)
        )
    }

    private fun decryptStoredSensitiveValue(value: String): String {
        return securityManager
            ?.let { manager -> runCatching { manager.decryptDataIfMonicaCiphertext(value) }.getOrDefault(value) }
            ?: value
    }

    private fun encodeStoredSensitiveValueForNewWrite(plainValue: String): String {
        if (plainValue.isBlank()) return plainValue
        return securityManager?.encryptDataLegacyCompat(plainValue) ?: plainValue
    }

}
