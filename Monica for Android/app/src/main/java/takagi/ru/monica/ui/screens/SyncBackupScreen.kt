package takagi.ru.monica.ui.screens

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.ui.platform.LocalContext
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.ui.components.SettingsContentRow
import takagi.ru.monica.ui.components.SettingsPanelGroup
import takagi.ru.monica.ui.components.SettingsPanelRow
import takagi.ru.monica.ui.settings.kdx15.Kdx15BackupRestoreExportFlow
import takagi.ru.monica.ui.settings.kdx15.Kdx15Page
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.data.LegacyLocalMigrationService
import takagi.ru.monica.data.LegacyMigrationPreview
import takagi.ru.monica.data.LegacyMigrationResult
import takagi.ru.monica.data.LocalKeePassDatabase
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import takagi.ru.monica.R

/**
 * 同步与备份页面 - 整合导入导出和云同步功能
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun SyncBackupScreen(
    onNavigateBack: () -> Unit,
    onNavigateToExportData: () -> Unit = {},
    onNavigateToImportData: () -> Unit = {},
    onNavigateToWebDav: () -> Unit = {},
    onNavigateToFolderBackup: () -> Unit = {},
    onNavigateToOneDrive: () -> Unit = {},
    onNavigateToDedupEngine: () -> Unit = {},
    onNavigateToLocalKeePass: () -> Unit = {},  // 本地 KeePass 数据库管理
    onNavigateToMdbx: () -> Unit = {},
    onNavigateToBitwarden: () -> Unit = {},  // Bitwarden 集成入口
    onNavigateToLanSync: () -> Unit = {},
    isPlusActivated: Boolean = false
) {
    val scrollState = rememberScrollState()
    var showMigrationDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val kdx15Scope = rememberCoroutineScope()
    var kdx15Database by remember { mutableStateOf<LocalKeePassDatabase?>(null) }
    var kdx15Page by remember { mutableStateOf<Kdx15Page?>(null) }
    var kdx15Message by remember { mutableStateOf<String?>(null) }

    fun openKdx15(page: Kdx15Page) {
        kdx15Scope.launch {
            val activeId = takagi.ru.monica.keepass.ActiveVaultRuntime
                .currentSessionSnapshot()
                ?.databaseId
            val database = withContext(Dispatchers.IO) {
                if (activeId == null) null
                else {
                    PasswordDatabase.getDatabase(context.applicationContext)
                        .localKeePassDatabaseDao()
                        .getAllDatabasesSync()
                        .firstOrNull { it.id == activeId }
                }
            }
            if (database == null) {
                kdx15Message = context.getString(R.string.kdx15_no_active_vault_message)
            } else {
                kdx15Database = database
                kdx15Page = page
            }
        }
    }

    val selectedKdx15Database = kdx15Database
    val selectedKdx15Page = kdx15Page
    if (selectedKdx15Database != null && selectedKdx15Page != null) {
        val targetReadOnly = takagi.ru.monica.keepass.ActiveVaultSourceAccessResolver
            .resolve(context, selectedKdx15Database).effectiveReadOnly
        Kdx15BackupRestoreExportFlow(
            database = selectedKdx15Database,
            targetReadOnly = targetReadOnly,
            initialPage = selectedKdx15Page,
            onBack = {
                kdx15Page = null
                kdx15Database = null
            },
            // The active KDBX was already re-opened by the restore target; keep
            // the flow visible so its success and legacy-isolation notice can be read.
            onDatabaseChanged = {},
        )
        return
    }

    kdx15Message?.let { message ->
        AlertDialog(
            onDismissRequest = { kdx15Message = null },
            title = { Text(stringResource(R.string.kdx15_tool_unavailable_title)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { kdx15Message = null }) {
                    Text(stringResource(R.string.kdx15_acknowledge))
                }
            }
        )
    }

    // 准备共享元素 Modifier
    val sharedTransitionScope = takagi.ru.monica.ui.LocalSharedTransitionScope.current
    val animatedVisibilityScope = takagi.ru.monica.ui.LocalAnimatedVisibilityScope.current
    
    var sharedModifier: Modifier = Modifier
    if (false && sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope!!) {
            sharedModifier = Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "sync_settings_card"),
                animatedVisibilityScope = animatedVisibilityScope!!,
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds
            )
        }
    }
    
    Scaffold(
        modifier = sharedModifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sync_backup_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.go_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
        ) {
            val activeSession = takagi.ru.monica.keepass.ActiveVaultRuntime.currentSessionSnapshot()

            SyncBackupSection(title = stringResource(R.string.kdx07_active_database_section)) {
                if (activeSession != null) {
                    val activeDatabase = remember(activeSession) {
                        takagi.ru.monica.keepass.ActiveVaultRuntime.registeredDatabase(activeSession.databaseId)
                    }
                    val databaseName = activeDatabase?.row?.name ?: "KDBX"
                    val isReadOnly = activeSession.readOnly
                    val statusText = if (isReadOnly) {
                        stringResource(R.string.kdx07_read_only_badge)
                    } else {
                        stringResource(R.string.kdx07_writable_badge)
                    }

                    SyncBackupItem(
                        icon = Icons.Default.Folder,
                        title = databaseName,
                        description = stringResource(R.string.kdx07_active_database_status, statusText),
                        onClick = {}
                    )
                    SyncBackupItem(
                        icon = Icons.Default.Lock,
                        title = stringResource(R.string.kdx07_active_database_lock),
                        description = stringResource(R.string.kdx07_active_database_lock_desc),
                        onClick = {
                            takagi.ru.monica.keepass.ActiveVaultRuntime.lockForUser()
                            onNavigateBack()
                        }
                    )
                } else {
                    SyncBackupItem(
                        icon = Icons.Default.Lock,
                        title = stringResource(R.string.kdx07_no_vault_title),
                        description = stringResource(R.string.kdx07_active_database_none_desc),
                        onClick = onNavigateBack
                    )
                }
                SyncBackupItem(Icons.Default.Key, Setting.LOCAL_KEEPASS_DATABASE,
                    Setting.LOCAL_KEEPASS_DATABASE.summary(), onNavigateToLocalKeePass)
                SyncBackupItem(Icons.Default.FilterList, stringResource(R.string.dedup_engine_title),
                    stringResource(R.string.dedup_engine_entry_desc), onNavigateToDedupEngine)
                if (takagi.ru.monica.data.FeatureFlags.ENABLE_MDBX) {
                    SyncBackupItem(Icons.Default.Storage, Setting.MDBX_UI_MANAGER_ENTRY_TITLE,
                        Setting.MDBX_UI_MANAGER_ENTRY_TITLE.summary(), onNavigateToMdbx)
                }
            }
            SyncBackupSection(title = stringResource(R.string.kdx15_section_title)) {
                SyncBackupItem(Icons.Default.Backup, stringResource(R.string.kdx15_snapshot_title),
                    stringResource(R.string.kdx15_snapshot_desc),
                    { openKdx15(Kdx15Page.BACKUP) })
                SyncBackupItem(Icons.Default.Restore, stringResource(R.string.kdx15_restore_title),
                    stringResource(R.string.kdx15_restore_desc),
                    { openKdx15(Kdx15Page.RESTORE) })
                SyncBackupItem(Icons.Default.Warning, stringResource(R.string.kdx15_export_title),
                    stringResource(R.string.kdx15_export_desc),
                    { openKdx15(Kdx15Page.EXPORT) })
            }
            if (takagi.ru.monica.data.FeatureFlags.ENABLE_NEARBY_SYNC ||
                takagi.ru.monica.data.FeatureFlags.ENABLE_BITWARDEN) {
                SyncBackupSection(title = stringResource(R.string.nav_v2_sync)) {
                    if (takagi.ru.monica.data.FeatureFlags.ENABLE_NEARBY_SYNC) {
                        SyncBackupItem(Icons.Default.Wifi, Setting.LAN_TITLE,
                            Setting.LAN_TITLE.summary(), onNavigateToLanSync)
                    }
                    if (takagi.ru.monica.data.FeatureFlags.ENABLE_BITWARDEN) {
                        SyncBackupItem(Icons.Default.CloudSync, Setting.SYNC_BACKUP_BITWARDEN_SYNC_TITLE,
                            Setting.SYNC_BACKUP_BITWARDEN_SYNC_TITLE.summary(), onNavigateToBitwarden,
                            enabled = isPlusActivated, badge = if (isPlusActivated) null else "Plus")
                    }
                }
            }
            SyncBackupSection(title = stringResource(R.string.quick_action_backup)) {
                if (takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
                    SyncBackupItem(Icons.Default.Folder, Setting.FOLDER_BACKUP,
                        Setting.FOLDER_BACKUP.summary(), onNavigateToFolderBackup)
                }
                SyncBackupItem(Icons.Default.Cloud, Setting.WEBDAV_BACKUP,
                    Setting.WEBDAV_BACKUP.summary(), onNavigateToWebDav)
                SyncBackupItem(Icons.Default.CloudSync, Setting.ONEDRIVE_BACKUP_TITLE,
                    Setting.ONEDRIVE_BACKUP_TITLE.summary(), onNavigateToOneDrive)
            }
            SyncBackupSection(title = stringResource(R.string.sync_backup_import_export_low_freq)) {
                SyncBackupItem(Icons.Default.Download, Setting.EXPORT_DATA,
                    Setting.EXPORT_DATA.summary(), onNavigateToExportData)
                SyncBackupItem(Icons.Default.Upload, Setting.IMPORT_DATA,
                    Setting.IMPORT_DATA.summary(), onNavigateToImportData)
                SyncBackupItem(
                    Icons.Default.SwapHoriz,
                    stringResource(R.string.kdx06b_legacy_migration_entry),
                    stringResource(R.string.kdx06b_legacy_migration_hint),
                    { showMigrationDialog = true },
                )
            }
            // 提示卡片
            if (!isPlusActivated) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            stringResource(R.string.sync_backup_plus_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
            
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    if (showMigrationDialog) {
        LegacyLocalMigrationDialog(onDismiss = { showMigrationDialog = false })
    }
}

@Composable
private fun LegacyLocalMigrationDialog(onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { PasswordDatabase.getDatabase(context) }
    val migrationService = remember { LegacyLocalMigrationService(context) }
    var preview by remember { mutableStateOf<LegacyMigrationPreview?>(null) }
    var keepassDatabases by remember { mutableStateOf<List<LocalKeePassDatabase>>(emptyList()) }
    var selectedDatabaseId by remember { mutableStateOf<Long?>(null) }
    var isMigrating by remember { mutableStateOf(false) }
    var migrationProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var migrationResult by remember { mutableStateOf<LegacyMigrationResult?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val p = migrationService.preview()
            val dbs = database.localKeePassDatabaseDao().getAllDatabasesSync()
            withContext(Dispatchers.Main) {
                preview = p
                keepassDatabases = dbs
                selectedDatabaseId = dbs.firstOrNull()?.id
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isMigrating) onDismiss() },
        title = {
            Text(
                stringResource(R.string.kdx06b_legacy_migration_title),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when {
                    errorMessage != null -> {
                        Text(
                            text = errorMessage ?: "",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    migrationResult != null -> {
                        val res = migrationResult!!
                        Text(
                            text = stringResource(
                                R.string.kdx06b_legacy_migration_done,
                                res.successCount,
                                res.skippedCount,
                                res.failedCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (res.errors.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.kdx06b_legacy_migration_errors,
                                    res.errors.take(5).joinToString("\n"),
                                ),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    isMigrating -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        val (cur, total) = migrationProgress ?: Pair(0, preview?.migratableCount ?: 0)
                        Text(
                            text = stringResource(
                                R.string.kdx06b_legacy_migration_writing,
                                cur,
                                total,
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    preview == null -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            Text(
                                stringResource(R.string.kdx06b_legacy_migration_scanning),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    preview!!.totalCount == 0 -> {
                        Text(
                            text = stringResource(R.string.kdx06b_legacy_migration_none),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    else -> {
                        val p = preview!!
                        Text(
                            text = stringResource(
                                R.string.kdx06b_legacy_migration_detected,
                                p.passwordCount,
                                p.noteCount,
                                p.bankCardCount + p.documentCount + p.addressCount,
                                p.passkeyCount,
                                p.steamAccountCount,
                                p.totalCount,
                                p.migratableCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )

                        if (keepassDatabases.isEmpty()) {
                            Text(
                                text = stringResource(R.string.kdx06b_legacy_migration_no_target),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.kdx06b_legacy_migration_target),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            keepassDatabases.forEach { db ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedDatabaseId = db.id }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selectedDatabaseId == db.id,
                                        onClick = { selectedDatabaseId = db.id }
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(db.name, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (migrationResult != null || (preview != null && preview!!.totalCount == 0)) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.kdx06b_legacy_migration_done_button))
                }
            } else if (preview != null && preview!!.totalCount > 0 && keepassDatabases.isNotEmpty() && !isMigrating) {
                TextButton(
                    onClick = {
                        val targetId = selectedDatabaseId ?: return@TextButton
                        isMigrating = true
                        coroutineScope.launch {
                            try {
                                val res = migrationService.migrateToKeePass(targetId) { cur, total, _ ->
                                    migrationProgress = Pair(cur, total)
                                }
                                migrationResult = res
                            } catch (e: Exception) {
                                errorMessage = e.message ?: context.getString(
                                    R.string.kdx06b_legacy_migration_unknown_error,
                                )
                            } finally {
                                isMigrating = false
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.kdx06b_legacy_migration_start))
                }
            }
        },
        dismissButton = {
            if (!isMigrating && migrationResult == null) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    )
}

/**
 * 功能分类区块
 */
@Composable
private fun SyncBackupSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    SettingsPanelGroup(title, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), content)
}

/**
 * 功能项
 */
@Composable
private fun SyncBackupItem(
    icon: ImageVector,
    setting: Setting,
    description: String = setting.summary(),
    onClick: () -> Unit,
    enabled: Boolean = true,
    badge: String? = null
) {
    SettingsPanelRow(icon, setting, description, onClick, enabled,
        trailing = if (badge != null) {{ Text(badge, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }} else null)
}

@Composable
private fun SyncBackupItem(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    badge: String? = null
) {
    SettingsContentRow(icon, title, description, onClick, enabled,
        trailing = if (badge != null) {{ Text(badge, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }} else null)
}
