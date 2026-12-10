package takagi.ru.monica.ui.vaultv2

import takagi.ru.monica.data.Category
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.passwordProjectKey
import takagi.ru.monica.data.PasswordQuickAccessRecord
import takagi.ru.monica.data.VaultOverviewConfig
import takagi.ru.monica.data.VaultOverviewUsage
import takagi.ru.monica.data.bitwarden.BitwardenFolder
import takagi.ru.monica.data.vaultOverviewKey
import takagi.ru.monica.data.vaultOverviewSourceKey
import takagi.ru.monica.repository.MdbxStoredFolderEntry
import takagi.ru.monica.ui.components.UnifiedCategoryFilterSelection
import takagi.ru.monica.utils.KeePassGroupInfo
import takagi.ru.monica.utils.decodeKeePassPathForDisplay

internal data class VaultOverviewSource(
    val key: String,
    val name: String,
    val provider: String,
    val locked: Boolean = false,
)

internal data class VaultOverviewFolder(
    val key: String,
    val name: String,
    val sourceKey: String,
    val target: UnifiedCategoryFilterSelection,
    val count: Int = 0,
    val isTopLevel: Boolean = true,
)

/** The typed identity used by projection, search and picker code. Persistence remains string-based. */
internal sealed interface VaultOverviewScope {
    data object All : VaultOverviewScope
    data object Local : VaultOverviewScope
    data class KeePass(val databaseId: Long) : VaultOverviewScope
    data class Bitwarden(val vaultId: Long) : VaultOverviewScope
    data class Mdbx(val databaseId: Long) : VaultOverviewScope

    val sourceKey: String?
        get() = when (this) {
            All -> null
            Local -> "local"
            is KeePass -> "keepass:$databaseId"
            is Bitwarden -> "bitwarden:$vaultId"
            is Mdbx -> "mdbx:$databaseId"
        }

    val persistedKey: String get() = sourceKey ?: "all"

    /** Disabled backends collapse at the settings/UI boundary rather than leaking into projections. */
    fun normalized(): VaultOverviewScope = when {
        this == Local && !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE -> All
        this is Bitwarden && !FeatureFlags.ENABLE_BITWARDEN -> All
        this is Mdbx && !FeatureFlags.ENABLE_MDBX -> All
        else -> this
    }

    companion object {
        /** Parses only the persisted syntax. Feature-flag normalization is a separate boundary step. */
        fun fromPersisted(value: String?): VaultOverviewScope {
            val id = value?.substringAfter(':', "")?.toLongOrNull()
            return when {
                value == "all" -> All
                value == "local" -> Local
                value?.startsWith("keepass:") == true && id != null -> KeePass(id)
                value?.startsWith("bitwarden:") == true && id != null -> Bitwarden(id)
                value?.startsWith("mdbx:") == true && id != null -> Mdbx(id)
                else -> Local
            }
        }
    }
}

internal fun persistedVaultOverviewScope(value: String?): VaultOverviewScope =
    VaultOverviewScope.fromPersisted(value).normalized()

internal data class VaultOverviewInput(
    val items: List<VaultV2Item>,
    val sources: List<VaultOverviewSource>,
    val config: VaultOverviewConfig = VaultOverviewConfig(),
    val usage: Map<String, VaultOverviewUsage> = emptyMap(),
    val passwordUsage: Map<Long, PasswordQuickAccessRecord> = emptyMap(),
    val categories: List<Category> = emptyList(),
    val bitwardenFolders: List<BitwardenFolder> = emptyList(),
    val mdbxFolders: Map<Long, List<MdbxStoredFolderEntry>> = emptyMap(),
    val archivedPasswords: List<PasswordEntry> = emptyList(),
    val archivedSecureItems: List<takagi.ru.monica.data.SecureItem> = emptyList(),
    val keepassGroups: Map<Long, List<KeePassGroupInfo>> = emptyMap(),
)

internal data class VaultOverviewSnapshot(
    val scope: VaultOverviewScope,
    val accessibleSources: Set<String> = emptySet(),
    val items: List<VaultV2Item> = emptyList(),
    val cards: List<VaultV2Item> = emptyList(),
    val frequentItems: List<VaultV2Item> = emptyList(),
    val recentItems: List<VaultV2Item> = emptyList(),
    val favorites: List<VaultV2Item> = emptyList(),
    val typeCounts: Map<VaultV2ItemType, Int> = emptyMap(),
    val sourceCounts: Map<String, Int> = emptyMap(),
    val folders: List<VaultOverviewFolder> = emptyList(),
    val archiveCount: Int = 0,
    val searchItems: List<VaultV2Item> = items,
)

internal data class VaultOverviewProjectCounts(val sources: IntArray, val folders: IntArray)
internal val overviewCardTypes = setOf(VaultV2ItemType.BANK_CARD, VaultV2ItemType.DOCUMENT, VaultV2ItemType.BILLING_ADDRESS)

internal fun VaultV2Item.overviewIdentity(): String = passwordEntry?.vaultOverviewKey()
    ?: (secureItem ?: totpItem)?.vaultOverviewKey() ?: passkeyEntry?.vaultOverviewKey() ?: key

internal fun VaultV2Item.overviewSource(): String =
    vaultOverviewSourceKey(bitwardenVaultId(), keepassDatabaseId(), mdbxDatabaseId())

internal fun overviewScopeSelection(scope: VaultOverviewScope): UnifiedCategoryFilterSelection = when (scope) {
    VaultOverviewScope.All -> UnifiedCategoryFilterSelection.All
    VaultOverviewScope.Local -> UnifiedCategoryFilterSelection.Local
    is VaultOverviewScope.Bitwarden -> UnifiedCategoryFilterSelection.BitwardenVaultFilter(scope.vaultId)
    is VaultOverviewScope.KeePass -> UnifiedCategoryFilterSelection.KeePassDatabaseFilter(scope.databaseId)
    is VaultOverviewScope.Mdbx -> UnifiedCategoryFilterSelection.MdbxDatabaseFilter(scope.databaseId)
}

internal fun UnifiedCategoryFilterSelection.overviewScope(): VaultOverviewScope = when (this) {
    UnifiedCategoryFilterSelection.All -> VaultOverviewScope.All
    is UnifiedCategoryFilterSelection.BitwardenVaultFilter -> VaultOverviewScope.Bitwarden(vaultId)
    is UnifiedCategoryFilterSelection.BitwardenFolderFilter -> VaultOverviewScope.Bitwarden(vaultId)
    is UnifiedCategoryFilterSelection.BitwardenVaultStarredFilter -> VaultOverviewScope.Bitwarden(vaultId)
    is UnifiedCategoryFilterSelection.BitwardenVaultUncategorizedFilter -> VaultOverviewScope.Bitwarden(vaultId)
    is UnifiedCategoryFilterSelection.KeePassDatabaseFilter -> VaultOverviewScope.KeePass(databaseId)
    is UnifiedCategoryFilterSelection.KeePassGroupFilter -> VaultOverviewScope.KeePass(databaseId)
    is UnifiedCategoryFilterSelection.KeePassDatabaseStarredFilter -> VaultOverviewScope.KeePass(databaseId)
    is UnifiedCategoryFilterSelection.KeePassDatabaseUncategorizedFilter -> VaultOverviewScope.KeePass(databaseId)
    is UnifiedCategoryFilterSelection.MdbxDatabaseFilter -> VaultOverviewScope.Mdbx(databaseId)
    is UnifiedCategoryFilterSelection.MdbxFolderFilter -> VaultOverviewScope.Mdbx(databaseId)
    UnifiedCategoryFilterSelection.Local,
    UnifiedCategoryFilterSelection.LocalStarred,
    UnifiedCategoryFilterSelection.LocalUncategorized,
    is UnifiedCategoryFilterSelection.Custom -> VaultOverviewScope.Local
    else -> VaultOverviewScope.Local
}.normalized()

/**
 * Owns the overview's prepared batch and its projection rules.
 *
 * Callers can request a scope repeatedly but cannot inspect or mutate source indices, archive counts or metadata.
 */
internal class VaultOverviewProjection(
    private val nativeAggregator: VaultOverviewAggregator =
        VaultOverviewAggregator(::aggregateVaultOverviewNative),
    private val nativeThreshold: Int = OVERVIEW_NATIVE_THRESHOLD,
) {
    fun prepare(input: VaultOverviewInput): PreparedVaultOverview {
        val allItems = input.items.toList()
        val sources = input.sources.toList()
        val config = input.config.copy(
            order = input.config.order.toList(),
            hidden = input.config.hidden.toSet(),
            collapsed = input.config.collapsed.toSet(),
            pinnedCards = input.config.pinnedCards.toList(),
            pinnedItems = input.config.pinnedItems.toList(),
            excludedFrequentItems = input.config.excludedFrequentItems.toSet(),
        )
        val usage = input.usage.toMap()
        val passwordUsage = input.passwordUsage.toMap()
        val categories = input.categories.toList()
        val bitwardenFolders = input.bitwardenFolders.toList()
        val mdbxFolders = input.mdbxFolders.mapValues { it.value.toList() }
        val archivedPasswords = input.archivedPasswords.toList()
        val archivedSecureItems = input.archivedSecureItems.toList()
        val keepassGroups = input.keepassGroups.mapValues { it.value.toList() }

        val availableSources = sources.filterNot { it.locked }.mapTo(hashSetOf()) { it.key }
        val sourceIndices = sources.withIndex().associate { it.value.key to it.index }
        val folders = linkedMapOf<String, VaultOverviewFolder>()
        fun addFolder(folder: VaultOverviewFolder) {
            if (folder.sourceKey in availableSources) folders[folder.key] = folder
        }
        val localCategories = categories.filter { it.bitwardenVaultId == null && it.mdbxDatabaseId == null }
        val localPaths = localCategories.map { takagi.ru.monica.ui.normalizePasswordQuickFolderPath(it.name) }.toSet()
        localCategories.forEach {
            addFolder(
                VaultOverviewFolder(
                    key = "local/${it.id}",
                    name = it.name,
                    sourceKey = "local",
                    target = UnifiedCategoryFilterSelection.Custom(it.id),
                    isTopLevel = takagi.ru.monica.ui.passwordQuickFolderParentPath(it.name).let { parent -> parent == null || parent !in localPaths }
                )
            )
        }
        categories.filter { it.mdbxDatabaseId != null }.forEach {
            val source = "mdbx:${it.mdbxDatabaseId}"
            val folderId = "category:${it.id}"
            addFolder(
                VaultOverviewFolder(
                    key = "$source/$folderId",
                    name = it.name,
                    sourceKey = source,
                    target = UnifiedCategoryFilterSelection.MdbxFolderFilter(it.mdbxDatabaseId!!, folderId),
                    isTopLevel = true
                )
            )
        }
        bitwardenFolders.forEach {
            val source = "bitwarden:${it.vaultId}"
            addFolder(
                VaultOverviewFolder(
                    key = "$source/${it.bitwardenFolderId}",
                    name = it.name,
                    sourceKey = source,
                    target = UnifiedCategoryFilterSelection.BitwardenFolderFilter(it.vaultId, it.bitwardenFolderId),
                    isTopLevel = true
                )
            )
        }
        mdbxFolders.forEach { (databaseId, entries) ->
            entries.filter { it.folderId != "root" }.forEach {
                val source = "mdbx:$databaseId"
                addFolder(
                    VaultOverviewFolder(
                        key = "$source/${it.folderId}",
                        name = it.name,
                        sourceKey = source,
                        target = UnifiedCategoryFilterSelection.MdbxFolderFilter(databaseId, it.folderId),
                        isTopLevel = it.parentFolderId?.trim().let { parent -> parent.isNullOrBlank() || parent.equals("root", ignoreCase = true) }
                    )
                )
            }
        }
        // Passkeys carry a path but no group UUID. Resolve both representations to the
        // same folder identity before assigning numeric indices to Kotlin/Rust aggregation.
        val ambiguousKeePassPaths = keepassGroups.flatMap { (id, groups) ->
            groups.groupBy { it.path }.filterValues { it.size > 1 }.keys.map { id to it }
        }.toSet()
        val keepassFolderKeysByPath = mutableMapOf<Pair<Long, String>, String>()
        keepassGroups.forEach { (databaseId, groups) ->
            groups.filter { it.path.isNotBlank() }.forEach { group ->
                val source = "keepass:$databaseId"
                val key = "$source/${group.uuid?.takeIf(String::isNotBlank) ?: group.path}"
                if ((databaseId to group.path) !in ambiguousKeePassPaths) {
                    keepassFolderKeysByPath[databaseId to group.path] = key
                }
                addFolder(
                    VaultOverviewFolder(
                        key = key,
                        name = group.displayPath,
                        sourceKey = source,
                        target = UnifiedCategoryFilterSelection.KeePassGroupFilter(databaseId, group.path, group.uuid),
                        isTopLevel = !group.path.trim('/').contains('/')
                    )
                )
            }
        }
        // Also cover the initial snapshot before the group catalogue has loaded. A
        // two-pass lookup makes identity independent of password/passkey item order.
        allItems.forEach { item ->
            val databaseId = item.keepassDatabaseId() ?: return@forEach
            val path = item.keepassGroupPath()?.takeIf(String::isNotBlank) ?: return@forEach
            val uuid = item.keepassGroupUuid()?.takeIf(String::isNotBlank) ?: return@forEach
            keepassFolderKeysByPath.putIfAbsent(databaseId to path, "keepass:$databaseId/$uuid")
        }
        // Resolve paths and identities once in the background. Native code only sees numeric indices.
        val itemSources = Array(allItems.size) { allItems[it].overviewSource() }
        val itemFolderKeys = arrayOfNulls<String>(allItems.size)
        allItems.forEachIndexed { index, item ->
            val source = itemSources[index]
            if (source !in availableSources) return@forEachIndexed
            val folderKey = when {
                source == "local" -> item.categoryId()?.let { "local/$it" }
                source.startsWith("bitwarden:") -> item.bitwardenFolderId()?.let { "$source/$it" }
                source.startsWith("mdbx:") -> item.mdbxFolderId()?.takeIf(String::isNotBlank)?.let { "$source/$it" }
                    ?: item.categoryId()?.let { "$source/category:$it" }
                source.startsWith("keepass:") -> item.keepassGroupPath()?.takeIf(String::isNotBlank)?.let { path ->
                    val databaseId = item.keepassDatabaseId()!!
                    val uuid = item.keepassGroupUuid()?.takeIf(String::isNotBlank)
                    if (uuid == null && (databaseId to path) in ambiguousKeePassPaths) return@let null
                    val key = uuid?.let { "$source/$it" }
                        ?: keepassFolderKeysByPath[databaseId to path] ?: "$source/$path"
                    val resolvedUuid = uuid ?: key.removePrefix("$source/").takeIf { it != path }
                    folders.getOrPut(key) {
                        VaultOverviewFolder(
                            key = key,
                            name = decodeKeePassPathForDisplay(path),
                            sourceKey = source,
                            target = UnifiedCategoryFilterSelection.KeePassGroupFilter(databaseId, path, resolvedUuid),
                            isTopLevel = !path.trim('/').contains('/')
                        )
                    }
                    key
                }
                else -> null
            }
            itemFolderKeys[index] = folderKey
        }
        val folderList = folders.values.sortedWith(compareBy<VaultOverviewFolder> { it.sourceKey }.thenBy { it.name })
        val folderIndices = folderList.withIndex().associate { it.value.key to it.index }
        // Retain every row in the ranker so pins and usage attached to a sibling ID still work.
        // Only display counts and the resulting cards use project identity.
        val projectCounts = if (collapseVaultV2PasswordProjects(allItems).size == allItems.size) null else {
            val seenSources = Array(sources.size) { hashSetOf<String>() }
            val seenFolders = Array(folderList.size) { hashSetOf<String>() }
            allItems.forEachIndexed { index, item ->
                val source = itemSources[index]
                if (source in availableSources) {
                    val identity = item.projectDisplayIdentity()
                    sourceIndices[source]?.let { seenSources[it].add(identity) }
                    itemFolderKeys[index]?.let(folderIndices::get)?.let { seenFolders[it].add(identity) }
                }
            }
            VaultOverviewProjectCounts(
                IntArray(sources.size) { seenSources[it].size },
                IntArray(folderList.size) { seenFolders[it].size },
            )
        }
        val cardPins = config.pinnedCards.withIndex().associate { it.value to it.index }
        val itemPins = config.pinnedItems.withIndex().associate { it.value to it.index }
        val batch = LongArray(OVERVIEW_HEADER + allItems.size * OVERVIEW_ROW_WIDTH)
        batch[0] = 1
        batch[1] = sources.size.toLong()
        batch[2] = folderList.size.toLong()
        batch[3] = -1
        batch[4] = (if (config.recommendCards) 1L else 0L) or (if (config.recommendItems) 2L else 0L)
        batch[5] = VaultV2ItemType.entries.size.toLong()
        allItems.forEachIndexed { index, item ->
            val offset = OVERVIEW_HEADER + index * OVERVIEW_ROW_WIDTH
            val source = itemSources[index]
            val identity = item.overviewIdentity()
            val record = usage[identity]
            val legacy = item.passwordEntry?.id?.let(passwordUsage::get)
            val card = item.type in overviewCardTypes
            val excluded = !card && identity in config.excludedFrequentItems
            batch[offset] = if (source in availableSources) (sourceIndices[source] ?: -1).toLong() else -1
            batch[offset + 1] = item.type.ordinal.toLong()
            batch[offset + 2] = (itemFolderKeys[index]?.let(folderIndices::get) ?: -1).toLong()
            batch[offset + 3] = if (item.isFavorite) 1 else 0
            // Both aggregators skip unpinned rows with zero usage, without changing vault counts or favorites.
            batch[offset + 4] = if (excluded) -1 else ((if (card) cardPins else itemPins)[identity] ?: -1).toLong()
            batch[offset + 5] = if (excluded) 0 else maxOf(
                record?.count ?: 0,
                legacy?.openCount ?: 0,
                item.passkeyEntry?.useCount ?: 0,
            ).toLong().coerceAtLeast(0)
            batch[offset + 6] = maxOf(
                record?.lastOpenedAt ?: 0,
                legacy?.lastOpenedAt ?: 0,
                item.passkeyEntry?.takeIf { it.useCount > 0 }?.lastUsedAt ?: 0,
            ).coerceAtLeast(0)
            batch[offset + 7] = if (card) 1 else 0
        }
        val archiveCounts = IntArray(sources.size)
        archivedPasswords.distinctBy { it.passwordProjectKey() }.forEach {
            val source = vaultOverviewSourceKey(it.bitwardenVaultId, it.keepassDatabaseId, it.mdbxDatabaseId)
            if (source in availableSources) sourceIndices[source]?.let { index -> archiveCounts[index]++ }
        }
        archivedSecureItems.forEach {
            val source = vaultOverviewSourceKey(it.bitwardenVaultId, it.keepassDatabaseId, it.mdbxDatabaseId)
            if (source in availableSources) sourceIndices[source]?.let { index -> archiveCounts[index]++ }
        }
        return PreparedVaultOverview(
            items = allItems,
            sources = sources,
            accessibleSources = availableSources,
            sourceIndices = sourceIndices,
            folders = folderList,
            metadata = batch,
            archiveCounts = archiveCounts,
            projectCounts = projectCounts,
            nativeAggregator = nativeAggregator,
            nativeThreshold = nativeThreshold,
        )
    }

    fun project(prepared: PreparedVaultOverview, scope: VaultOverviewScope): VaultOverviewSnapshot =
        prepared.project(scope)

    /** The caller receives an opaque projection handle; all prepared fields remain private. */
    internal class PreparedVaultOverview internal constructor(
        private val items: List<VaultV2Item>,
        private val sources: List<VaultOverviewSource>,
        private val accessibleSources: Set<String>,
        private val sourceIndices: Map<String, Int>,
        private val folders: List<VaultOverviewFolder>,
        private val metadata: LongArray,
        private val archiveCounts: IntArray,
        private val projectCounts: VaultOverviewProjectCounts?,
        private val nativeAggregator: VaultOverviewAggregator,
        private val nativeThreshold: Int,
    ) {
        private val rowCount = (metadata.size - OVERVIEW_HEADER) / OVERVIEW_ROW_WIDTH
        private val kotlinAggregator = VaultOverviewAggregator(::aggregateVaultOverviewKotlin)

        internal fun matchesSources(value: List<VaultOverviewSource>): Boolean = sources == value

        internal fun project(scope: VaultOverviewScope): VaultOverviewSnapshot {
            val selected = when (scope) {
                VaultOverviewScope.All -> -1
                else -> scope.sourceKey?.let { sourceIndices[it] }
                    ?: return VaultOverviewSnapshot(scope, accessibleSources.toSet())
            }
            // A scoped projection copies only the header word; repeated scopes never mutate the prepared batch.
            val batch = if (selected == -1) metadata else metadata.copyOf().apply { this[3] = selected.toLong() }
            val result = (if (rowCount >= nativeThreshold) nativeAggregator.aggregate(batch) else null)
                ?: kotlinAggregator.aggregate(batch)
                ?: return VaultOverviewSnapshot(scope, accessibleSources.toSet())
            fun IntArray.rows(): List<VaultV2Item> = map(items::get)
            val visibleProjects = collapseVaultV2PasswordProjects(result.visible.rows())
            return VaultOverviewSnapshot(
                scope = scope,
                accessibleSources = accessibleSources.toSet(),
                items = visibleProjects,
                recentItems = recentVaultOverviewItems(result.visible.rows()),
                cards = result.cards.rows(),
                frequentItems = collapseVaultV2PasswordProjects(result.items.rows()),
                favorites = collapseVaultV2PasswordProjects(result.favorites.rows()),
                typeCounts = VaultV2ItemType.entries.associateWith { type -> visibleProjects.count { it.type == type } },
                sourceCounts = sources.mapIndexed { index, source ->
                    source.key to (projectCounts?.sources ?: result.sourceCounts)[index]
                }.toMap(),
                folders = folders.mapIndexedNotNull { index, folder ->
                    if (scope == VaultOverviewScope.All || folder.sourceKey == scope.sourceKey) {
                        folder.copy(count = (projectCounts?.folders ?: result.folderCounts)[index])
                    } else {
                        null
                    }
                },
                archiveCount = if (selected == -1) archiveCounts.sum() else archiveCounts[selected],
                searchItems = result.visible.rows(),
            )
        }
    }
}

/** Uses only already scoped, unlocked and non-archived rows. Does not mutate entry dates. */
internal fun recentVaultOverviewItems(items: List<VaultV2Item>): List<VaultV2Item> =
    collapseVaultV2PasswordProjects(sortVaultV2Items(
        items.filter { it.sortTimestamp(takagi.ru.monica.data.VaultListSort.RECENT_DESC) != null },
        takagi.ru.monica.data.VaultListSort.RECENT_DESC)).take(OVERVIEW_PREVIEW_LIMIT)

internal fun overviewScopeSelection(scope: String): UnifiedCategoryFilterSelection =
    overviewScopeSelection(VaultOverviewScope.fromPersisted(scope))

internal fun buildVaultOverviewSnapshot(
    allItems: List<VaultV2Item>,
    sources: List<VaultOverviewSource>,
    scope: String,
    config: VaultOverviewConfig = VaultOverviewConfig(),
    usage: Map<String, VaultOverviewUsage> = emptyMap(),
    passwordUsage: Map<Long, PasswordQuickAccessRecord> = emptyMap(),
    categories: List<Category> = emptyList(),
    bitwardenFolders: List<BitwardenFolder> = emptyList(),
    mdbxFolders: Map<Long, List<MdbxStoredFolderEntry>> = emptyMap(),
    archivedPasswords: List<PasswordEntry> = emptyList(),
    keepassGroups: Map<Long, List<KeePassGroupInfo>> = emptyMap(),
    archivedSecureItems: List<takagi.ru.monica.data.SecureItem> = emptyList(),
    aggregate: ((LongArray) -> VaultOverviewAggregation)? = null,
): VaultOverviewSnapshot {
    val projection = if (aggregate != null) {
        VaultOverviewProjection(VaultOverviewAggregator(aggregate))
    } else {
        VaultOverviewProjection(VaultOverviewAggregator(::aggregateVaultOverviewKotlin))
    }
    val prepared = projection.prepare(
        VaultOverviewInput(
            items = allItems,
            sources = sources,
            config = config,
            usage = usage,
            passwordUsage = passwordUsage,
            categories = categories,
            bitwardenFolders = bitwardenFolders,
            mdbxFolders = mdbxFolders,
            archivedPasswords = archivedPasswords,
            archivedSecureItems = archivedSecureItems,
            keepassGroups = keepassGroups,
        )
    )
    return projection.project(prepared, VaultOverviewScope.fromPersisted(scope))
}
