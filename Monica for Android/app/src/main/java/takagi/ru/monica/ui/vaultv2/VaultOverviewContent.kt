package takagi.ru.monica.ui.vaultv2

import takagi.ru.monica.bitwarden.rememberBitwardenVaultRemarks
import takagi.ru.monica.bitwarden.displayLabel
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import takagi.ru.monica.R
import takagi.ru.monica.data.*
import takagi.ru.monica.data.bitwarden.BitwardenFolder
import takagi.ru.monica.data.bitwarden.BitwardenVault
import takagi.ru.monica.repository.MdbxStoredFolderEntry
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.viewmodel.LocalKeePassViewModel
import takagi.ru.monica.viewmodel.PasswordViewModel
import takagi.ru.monica.viewmodel.SettingsViewModel

@Composable
internal fun rememberVaultSearchSources(
    keepassDatabases: List<LocalKeePassDatabase>, mdbxDatabases: List<LocalMdbxDatabase>,
    bitwardenVaults: List<BitwardenVault>, localKeePassViewModel: LocalKeePassViewModel,
): List<VaultOverviewSource> {
    val vaultRemarks = rememberBitwardenVaultRemarks()
    val verificationStates by localKeePassViewModel.verificationStates.collectAsState()
    val localLabel = stringResource(R.string.vault_overview_local)
    return remember(vaultRemarks, keepassDatabases, mdbxDatabases, bitwardenVaults, verificationStates, localLabel) {
        buildList {
            if (takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
                add(VaultOverviewSource("local", localLabel, "Monica"))
            }
            keepassDatabases.forEach {
                add(VaultOverviewSource("keepass:${it.id}", it.name, "KeePass",
                    locked = verificationStates[it.id] is LocalKeePassViewModel.VerificationState.Failed ||
                        (it.encryptedPassword.isNullOrBlank() && it.keyFileUri.isNullOrBlank() &&
                            it.keyFileInternalPath.isNullOrBlank() && verificationStates[it.id] !is LocalKeePassViewModel.VerificationState.Verified)))
            }
            if (takagi.ru.monica.data.FeatureFlags.ENABLE_BITWARDEN) {
                bitwardenVaults.forEach {
                    add(VaultOverviewSource("bitwarden:${it.id}", it.displayLabel(vaultRemarks), "Bitwarden", it.isLocked))
                }
            }
            if (takagi.ru.monica.data.FeatureFlags.ENABLE_MDBX) {
                mdbxDatabases.forEach { add(VaultOverviewSource("mdbx:${it.id}", it.name, "MDBX")) }
            }
        }
    }
}

/** The summary has its own projection, while all item operations stay in the existing vault. */
@Composable
internal fun VaultOverviewContent(
	itemsReady: Boolean,
    allItems: List<VaultV2Item>,
    archivedPasswords: List<PasswordEntry>,
    archivedSecureItems: List<SecureItem> = emptyList(),
    categories: List<Category>,
    keepassDatabases: List<LocalKeePassDatabase>,
    mdbxDatabases: List<LocalMdbxDatabase>,
    bitwardenVaults: List<BitwardenVault>,
    passwordViewModel: PasswordViewModel,
    localKeePassViewModel: LocalKeePassViewModel,
    settingsViewModel: SettingsViewModel,
    appSettings: AppSettings,
    securityManager: SecurityManager,
    currentScope: VaultOverviewScope,
    listState: LazyListState,
    selectedCardKey: String?,
    onSelectedCardChange: (String) -> Unit,
    cardStackState: VaultOverviewCardStackState,
    isDetailVisible: Boolean,
    retainedSnapshot: VaultOverviewSnapshot?,
    onSnapshotReady: (VaultOverviewSnapshot) -> Unit,
    onSelectScope: (VaultOverviewScope) -> Unit,
    onOpenSource: (VaultOverviewScope) -> Unit,
    onOpenItem: (VaultV2Item) -> Unit,
    onOpenType: (VaultV2ItemType) -> Unit,
    onOpenFolder: (VaultOverviewFolder) -> Unit,
    onFavorites: () -> Unit,
    onArchive: () -> Unit,
    onTrash: () -> Unit,
    onAllItems: () -> Unit,
    onSearch: () -> Unit,
    onScanFidoQr: () -> Unit,
    onUnlock: () -> Unit,
    selection: VaultOverviewSelectionState,
    onRequestDeleteItem: (VaultV2Item) -> Unit,
) {
    val context = LocalContext.current
    val database = remember(context) { PasswordDatabase.getDatabase(context) }
    val usageManager = remember(context) { VaultOverviewUsageManager(context) }
    val legacyUsageManager = remember(context) { PasswordQuickAccessManager(context) }
    val usage: Map<String, VaultOverviewUsage>? by usageManager.stats.collectAsState(initial = null)
    val passwordUsage: Map<Long, PasswordQuickAccessRecord>? by legacyUsageManager.statsFlow.collectAsState(initial = null)
    val trashFlow = remember(database) { database.passwordEntryDao().observeVaultOverviewTrashCounts() }
    val trashCounts by trashFlow.collectAsState(initial = emptyList())
    val bitwardenFolderFlow = remember(bitwardenVaults.map { it.id }, passwordViewModel) {
        if (bitwardenVaults.isEmpty()) flowOf(emptyList<BitwardenFolder>())
        else combine(bitwardenVaults.map { passwordViewModel.getBitwardenFolders(it.id) }) { it.toList().flatten() }
    }
    val folders by bitwardenFolderFlow.collectAsState(initial = emptyList())
    val mdbxFolderFlow = remember(mdbxDatabases.map { it.id }, passwordViewModel) {
        if (mdbxDatabases.isEmpty()) flowOf(emptyMap<Long, List<MdbxStoredFolderEntry>>())
        else combine(mdbxDatabases.map { passwordViewModel.getMdbxFolders(it.id) }) { lists ->
            mdbxDatabases.indices.associate { mdbxDatabases[it].id to lists[it] }
        }
    }
    val mdbxFolders by mdbxFolderFlow.collectAsState(initial = emptyMap())
    val cachedKeePassGroups by remember(localKeePassViewModel) { localKeePassViewModel.observeCachedGroups() }.collectAsState()
    val sources = rememberVaultSearchSources(keepassDatabases, mdbxDatabases, bitwardenVaults, localKeePassViewModel)
    val available = remember(sources) { sources.filterNot { it.locked }.mapTo(hashSetOf()) { it.key } }
    LaunchedEffect(currentScope, sources) {
        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE &&
            currentScope == VaultOverviewScope.Local) {
            onSelectScope(VaultOverviewScope.All)
            return@LaunchedEffect
        }
        val scopeKey = currentScope.sourceKey ?: return@LaunchedEffect
        if (sources.none { it.key == scopeKey }) {
            // Parent flows initially emit empty lists. Confirm deletion with Room before changing scope.
            val exists = withContext(Dispatchers.IO) {
                when (currentScope) {
                    is VaultOverviewScope.KeePass ->
                        database.localKeePassDatabaseDao().getDatabaseById(currentScope.databaseId) != null
                    is VaultOverviewScope.Bitwarden ->
                        database.bitwardenVaultDao().getVaultById(currentScope.vaultId) != null
                    is VaultOverviewScope.Mdbx ->
                        database.localMdbxDatabaseDao().getDatabaseById(currentScope.databaseId) != null
                    else -> false
                }
            }
            if (!exists) onSelectScope(
                if (takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
                    VaultOverviewScope.Local
                } else {
                    VaultOverviewScope.All
                },
            )
        } else if (scopeKey in available) {
            when (currentScope) {
                is VaultOverviewScope.KeePass -> localKeePassViewModel.refreshGroups(currentScope.databaseId)
                is VaultOverviewScope.Mdbx -> passwordViewModel.refreshMdbxFolders(currentScope.databaseId)
                else -> Unit
            }
        }
    }
    val config = appSettings.vaultOverviewConfig
    // Module visibility, expansion, ordering and card focus are intentionally absent from this key.
    val rankingConfig = remember(config.pinnedCards, config.pinnedItems, config.recommendCards, config.recommendItems, config.excludedFrequentItems) {
        VaultOverviewConfig(pinnedCards = config.pinnedCards, pinnedItems = config.pinnedItems,
            recommendCards = config.recommendCards, recommendItems = config.recommendItems,
            excludedFrequentItems = config.excludedFrequentItems)
    }
    val projection = remember { VaultOverviewProjection() }
    var prepared by remember { mutableStateOf<VaultOverviewProjection.PreparedVaultOverview?>(null) }
    LaunchedEffect(itemsReady, allItems, sources, rankingConfig, usage, passwordUsage,
        categories, folders, mdbxFolders, archivedPasswords, archivedSecureItems, cachedKeePassGroups) {
        if (!itemsReady) return@LaunchedEffect
        val usageRecords = usage ?: return@LaunchedEffect
        val passwordRecords = passwordUsage ?: return@LaunchedEffect
        prepared = withContext(Dispatchers.Default) {
            projection.prepare(VaultOverviewInput(
                items = allItems,
                sources = sources,
                config = rankingConfig,
                usage = usageRecords,
                passwordUsage = passwordRecords,
                categories = categories,
                bitwardenFolders = folders,
                mdbxFolders = mdbxFolders,
                archivedPasswords = archivedPasswords,
                archivedSecureItems = archivedSecureItems,
                keepassGroups = cachedKeePassGroups,
            ))
        }
    }
    // Scope changes reuse the numeric batch. Publishing a large list must not compare every row on the UI thread.
    var snapshot by remember { mutableStateOf(retainedSnapshot, referentialEqualityPolicy()) }
    LaunchedEffect(prepared, currentScope, itemsReady, sources) {
        val input = prepared ?: return@LaunchedEffect
        if (!itemsReady || !input.matchesSources(sources)) return@LaunchedEffect
        val projected = withContext(Dispatchers.Default) { projection.project(input, currentScope) }
        onSnapshotReady(projected)
        snapshot = projected
    }
    val trashCount = remember(trashCounts, currentScope, available) {
        // Native MDBX trash can include project objects outside the Room mirror.
        if (currentScope is VaultOverviewScope.Mdbx ||
            (currentScope == VaultOverviewScope.All && available.any { it.startsWith("mdbx:") })
        ) null
        else trashCounts.filter {
            val source = vaultOverviewSourceKey(it.bitwardenVaultId, it.keepassDatabaseId, it.mdbxDatabaseId)
            source in available && (currentScope == VaultOverviewScope.All || currentScope.sourceKey == source)
        }.sumOf { it.count }
    }
    VaultOverviewScreen(
        snapshot = snapshot?.takeIf { it.scope == currentScope && it.accessibleSources == available }, sources = sources,
        keepassDatabases = keepassDatabases, mdbxDatabases = mdbxDatabases, bitwardenVaults = bitwardenVaults,
        loadAccountRemarks = passwordViewModel::vaultAccountRemarks,
        currentScope = currentScope, config = config, listState = listState, securityManager = securityManager,
        selectedCardKey = selectedCardKey, onSelectedCardChange = onSelectedCardChange,
        cardStackState = cardStackState, isDetailVisible = isDetailVisible,
        reduceAnimations = appSettings.reduceAnimations, trashCount = trashCount,
        walletStackLoopEnabled = appSettings.walletStackLoopEnabled,
        sort = appSettings.vaultListSort, onSortChange = settingsViewModel::updateVaultListSort,
        onConfigChange = settingsViewModel::updateVaultOverviewConfig,
        onSelectScope = onSelectScope, onOpenSource = onOpenSource, onOpenItem = onOpenItem,
        onOpenType = onOpenType, onOpenFolder = onOpenFolder, onFavorites = onFavorites,
        onArchive = onArchive, onTrash = onTrash, onAllItems = onAllItems, onSearch = onSearch,
        onScanFidoQr = onScanFidoQr,
        onUnlock = onUnlock, modifier = Modifier.fillMaxSize(),
        selection = selection, onRequestDeleteItem = onRequestDeleteItem,
    )
}
