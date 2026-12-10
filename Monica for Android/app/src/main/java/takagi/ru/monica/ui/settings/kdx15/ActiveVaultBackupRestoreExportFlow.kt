package takagi.ru.monica.ui.settings.kdx15

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.backup.InMemoryLegacyMigrationIsolationChannel
import takagi.ru.monica.backup.ManualBackupFailureReason
import takagi.ru.monica.backup.ManualBackupOutcome
import takagi.ru.monica.backup.ManualBackupService
import takagi.ru.monica.backup.ManualRestoreFailureReason
import takagi.ru.monica.backup.ManualRestoreInspection
import takagi.ru.monica.backup.ManualRestoreOutcome
import takagi.ru.monica.backup.ManualRestoreService
import takagi.ru.monica.backup.ManualRestoreTarget
import takagi.ru.monica.backup.PlaintextExportAuthorization
import takagi.ru.monica.backup.PlaintextExportChallenge
import takagi.ru.monica.backup.PlaintextExportControl
import takagi.ru.monica.backup.PlaintextExportControlState
import takagi.ru.monica.backup.PlaintextExportFileFormat
import takagi.ru.monica.backup.PlaintextExportIdentityGate
import takagi.ru.monica.backup.PlaintextExportIdentityMethod
import takagi.ru.monica.backup.PlaintextExportIdentityProof
import takagi.ru.monica.backup.PlaintextExportPlan
import takagi.ru.monica.backup.PlaintextExportPlanner
import takagi.ru.monica.backup.PlaintextExportScope
import takagi.ru.monica.backup.PlaintextExportService
import takagi.ru.monica.backup.RestoreCredentialMaterial
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.keepass.ActiveVaultBackupBridge
import takagi.ru.monica.keepass.ActiveVaultFileRestoreTarget
import takagi.ru.monica.keepass.KotpassKdbxCredentialVerifier
import takagi.ru.monica.utils.BiometricAuthHelper

/**
 * Production KDX-15 workflows.
 *
 * SAF output streams are passed straight to the core services; no plaintext
 * temporary file is created. Restore credentials are only re-read from the
 * user's explicit inputs and are wiped after the attempt.
 */
enum class Kdx15Page {
    BACKUP,
    RESTORE,
    EXPORT,
}

@Composable
fun Kdx15BackupRestoreExportFlow(
    database: LocalKeePassDatabase,
    targetReadOnly: Boolean,
    initialPage: Kdx15Page,
    onBack: () -> Unit,
    onDatabaseChanged: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    when (initialPage) {
        Kdx15Page.BACKUP -> ActiveVaultBackupFlow(
            databaseId = database.id,
            onBack = onBack,
            modifier = modifier,
        )
        Kdx15Page.RESTORE -> ActiveVaultRestoreFlow(
            database = database,
            targetReadOnly = targetReadOnly,
            onBack = onBack,
            onDatabaseChanged = onDatabaseChanged,
            modifier = modifier,
        )
        Kdx15Page.EXPORT -> ActiveVaultPlaintextExportFlow(
            onBack = onBack,
            modifier = modifier,
        )
    }
}

@Composable
private fun ActiveVaultBackupFlow(
    databaseId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backupService = remember {
        ManualBackupService(
            snapshotSource = { id -> ActiveVaultBackupBridge.openBackupSnapshot(id) },
        )
    }
    var summary by remember { mutableStateOf<ActiveVaultBackupBridge.ActiveVaultDescription?>(null) }
    var state by remember { mutableStateOf<ManualBackupUiState>(ManualBackupUiState.PreparingSnapshot()) }
    var pendingKeyFile by remember { mutableStateOf(false) }

    LaunchedEffect(databaseId) {
        val active = withContext(Dispatchers.IO) { ActiveVaultBackupBridge.describeActiveVault() }
        summary = active
        state = if (active != null && active.databaseId == databaseId) {
            ManualBackupUiState.Idle(
                vaultName = active.displayName,
                hasExternalKeyFile = active.usesKeyFile,
                keyFileName = active.keyFileName,
                entryCount = active.entryCount,
            )
        } else {
            ManualBackupUiState.Failed(
                errorMessage = "请先在首页解锁并打开当前数据库，再执行加密备份。",
                canRetry = true,
            )
        }
    }

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BACKUP_MIME),
    ) { uri ->
        if (uri == null) {
            state = ManualBackupUiState.Failed(
                errorMessage = "已取消选择备份目标，原活动库未发生任何改变。",
                isUserCancelled = true,
                canRetry = true,
            )
            return@rememberLauncherForActivityResult
        }
        val active = summary ?: return@rememberLauncherForActivityResult
        state = ManualBackupUiState.ExportingSnapshot(
            targetFileName = displayNameOf(context, uri),
            progressPercent = 0f,
            bytesWritten = 0L,
            totalBytes = 0L,
        )
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val output = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")
                }.getOrNull()
                    ?: return@withContext ManualBackupOutcome.Failed(
                        ManualBackupFailureReason.WRITE_FAILED,
                        "无法打开所选备份目标。",
                    )
                output.use { backupService.backup(active.databaseId, it) }
            }
            state = when (outcome) {
                is ManualBackupOutcome.Success -> ManualBackupUiState.Success(
                    targetFileName = displayNameOf(context, uri),
                    fileSizeFormatted = formatBytes(outcome.archiveBytesWritten),
                    sha256Checksum = outcome.snapshotSha256,
                    requiresKeyFileOnRestore = outcome.keyFileHint?.required == true,
                    keyFileName = outcome.keyFileHint?.displayName,
                )
                is ManualBackupOutcome.Failed -> ManualBackupUiState.Failed(
                    errorMessage = backupFailureMessage(outcome.reason),
                    isUserCancelled = false,
                    canRetry = true,
                )
            }
        }
    }

    fun startTargetSelection() {
        createDocument.launch(defaultBackupName())
    }

    ActiveVaultBackupScreen(
        state = state,
        onNavigateBack = onBack,
        onTriggerBackup = {
            val active = summary
            if (active == null || active.databaseId != databaseId) {
                state = ManualBackupUiState.Failed(
                    errorMessage = "活动库未解锁或与当前数据库不一致。",
                    canRetry = true,
                )
            } else if (active.usesKeyFile) {
                pendingKeyFile = true
                state = ManualBackupUiState.KeyFileNotice(
                    vaultName = active.displayName,
                    keyFileName = active.keyFileName ?: "外部密钥文件",
                )
            } else {
                startTargetSelection()
            }
        },
        onDismissKeyFileNotice = {
            pendingKeyFile = false
            startTargetSelection()
        },
        onCancelExport = {
            state = ManualBackupUiState.Failed(
                errorMessage = "备份写入已中止，原活动库未被修改。目标端可能留下不完整文件，请手动清理。",
                isUserCancelled = true,
                canRetry = true,
            )
        },
        onRetryBackup = {
            if (pendingKeyFile) {
                state = ManualBackupUiState.KeyFileNotice(
                    vaultName = summary?.displayName ?: "活动库",
                    keyFileName = summary?.keyFileName ?: "外部密钥文件",
                )
            } else {
                startTargetSelection()
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun ActiveVaultRestoreFlow(
    database: LocalKeePassDatabase,
    targetReadOnly: Boolean,
    onBack: () -> Unit,
    onDatabaseChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val scope = rememberCoroutineScope()
    val restoreService = remember(database.id) {
        ManualRestoreService(
            verifier = KotpassKdbxCredentialVerifier(),
            activeVaultTarget = ActiveVaultFileRestoreTarget(
                application = application,
                databaseId = database.id,
            ),
            isolationChannel = InMemoryLegacyMigrationIsolationChannel(),
        )
    }
    var state by remember { mutableStateOf<ManualRestoreUiState>(ManualRestoreUiState.Idle) }
    var backupUri by remember { mutableStateOf<Uri?>(null) }
    var keyFileUri by remember { mutableStateOf<Uri?>(null) }
    var pendingPassword by remember { mutableStateOf<String?>(null) }

    fun clearPendingCredentials() {
        pendingPassword = null
        keyFileUri = null
    }

    val openBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            state = ManualRestoreUiState.Idle
            return@rememberLauncherForActivityResult
        }
        backupUri = uri
        state = ManualRestoreUiState.InputCredentials(
            backupFileName = displayNameOf(context, uri),
            backupFileSizeFormatted = formatBytes(sizeOf(context, uri)),
        )
    }

    val openKeyFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        keyFileUri = uri
        val current = state
        if (current is ManualRestoreUiState.InputCredentials) {
            state = current.copy(
                selectedKeyFileName = uri?.let { displayNameOf(context, it) },
                errorMessage = null,
            )
        }
    }

    fun runRestore() {
        val uri = backupUri ?: run {
            state = ManualRestoreUiState.Failed(
                errorTitle = "未选择备份文件",
                errorDescription = "请先选择外部备份文件。",
                canRetry = true,
            )
            return
        }
        val password = pendingPassword
        if (password.isNullOrEmpty() && keyFileUri == null) {
            state = ManualRestoreUiState.Failed(
                errorTitle = "需要原凭据",
                errorDescription = "恢复必须重新输入原主密码或指定原外部密钥文件。",
                canRetry = true,
            )
            return
        }
        state = ManualRestoreUiState.Restoring()
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val keyBytes = readKeyFileBytes(context, keyFileUri)
                val material = if (keyBytes != null) {
                    RestoreCredentialMaterial.fromPasswordAndKeyFile(password, keyBytes)
                } else {
                    RestoreCredentialMaterial.fromPassword(password.orEmpty())
                }
                try {
                    val input = runCatching {
                        context.contentResolver.openInputStream(uri)
                    }.getOrNull()
                        ?: return@withContext ManualRestoreOutcome.Failed(
                            ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE,
                            "无法读取备份文件。",
                        )
                    input.use {
                        restoreService.restore(
                            input = it,
                            credentials = material,
                            target = ManualRestoreTarget(readOnly = targetReadOnly),
                        )
                    }
                } finally {
                    material.close()
                    keyBytes?.fill(0)
                }
            }
            clearPendingCredentials()
            state = when (outcome) {
                is ManualRestoreOutcome.Restored -> {
                    onDatabaseChanged()
                    ManualRestoreUiState.Success(
                        restoredVaultName = outcome.displayName,
                        totalEntries = outcome.verifiedEntryCount,
                        isolatedLegacyEntriesCount = 0,
                    )
                }
                is ManualRestoreOutcome.LegacyEntriesIsolated -> ManualRestoreUiState.Success(
                    restoredVaultName = "未切换活动库",
                    totalEntries = 0,
                    isolatedLegacyEntriesCount = outcome.receipt.totalEntries,
                )
                is ManualRestoreOutcome.Failed -> restoreFailureState(outcome.reason)
            }
        }
    }

    ActiveVaultRestoreScreen(
        state = state,
        onNavigateBack = {
            clearPendingCredentials()
            onBack()
        },
        onSelectBackupFile = {
            state = ManualRestoreUiState.SelectingBackupFile
            openBackup.launch(arrayOf("*/*"))
        },
        onConfirmCredentials = { password, _ ->
            val uri = backupUri
            if (uri == null) {
                state = ManualRestoreUiState.Failed(
                    errorTitle = "未选择备份文件",
                    errorDescription = "请先选择外部备份文件。",
                    canRetry = true,
                )
                return@ActiveVaultRestoreScreen
            }
            if (password.isBlank() && keyFileUri == null) {
                val current = state
                if (current is ManualRestoreUiState.InputCredentials) {
                    state = current.copy(errorMessage = "请输入原主密码或选择原外部密钥文件。")
                }
                return@ActiveVaultRestoreScreen
            }
            state = ManualRestoreUiState.VerifyingCredentials(
                backupFileName = displayNameOf(context, uri),
            )
            scope.launch {
                val inspection = withContext(Dispatchers.IO) {
                    val keyBytes = readKeyFileBytes(context, keyFileUri)
                    val material = if (keyBytes != null) {
                        RestoreCredentialMaterial.fromPasswordAndKeyFile(password, keyBytes)
                    } else {
                        RestoreCredentialMaterial.fromPassword(password)
                    }
                    try {
                        val input = runCatching {
                            context.contentResolver.openInputStream(uri)
                        }.getOrNull()
                            ?: return@withContext ManualRestoreInspection.Failed(
                                ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE,
                            )
                        input.use {
                            restoreService.inspect(
                                input = it,
                                credentials = material,
                                target = ManualRestoreTarget(readOnly = targetReadOnly),
                            )
                        }
                    } finally {
                        material.close()
                        keyBytes?.fill(0)
                    }
                }
                when (inspection) {
                    is ManualRestoreInspection.SingleKdbx -> {
                        pendingPassword = password
                        state = ManualRestoreUiState.ConfirmRestore(
                            backupFileName = displayNameOf(context, uri),
                            entryCount = inspection.verifiedEntryCount,
                            containsLegacyIsolatedEntries = false,
                            legacyCount = 0,
                            willReplaceActiveVault = true,
                        )
                    }
                    is ManualRestoreInspection.Legacy -> {
                        pendingPassword = password
                        state = ManualRestoreUiState.LegacyEntriesIsolatedNotice(
                            backupFileName = displayNameOf(context, uri),
                            legacyEntryCount = inspection.legacyEntryCount,
                            isAcknowledged = false,
                        )
                    }
                    is ManualRestoreInspection.Failed -> {
                        clearPendingCredentials()
                        state = restoreFailureState(inspection.reason)
                    }
                }
            }
        },
        onSelectKeyFile = { openKeyFile.launch(arrayOf("*/*")) },
        onAcknowledgeLegacyIsolation = {
            runRestore()
        },
        onConfirmRestoreSwitch = {
            runRestore()
        },
        onRetry = {
            val uri = backupUri
            if (uri == null) {
                state = ManualRestoreUiState.Idle
            } else {
                state = ManualRestoreUiState.InputCredentials(
                    backupFileName = displayNameOf(context, uri),
                    backupFileSizeFormatted = formatBytes(sizeOf(context, uri)),
                    selectedKeyFileName = keyFileUri?.let { displayNameOf(context, it) },
                )
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun ActiveVaultPlaintextExportFlow(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val scope = rememberCoroutineScope()
    val biometricHelper = remember(activity) { activity?.let { BiometricAuthHelper(it) } }
    val gate = remember { PlaintextExportIdentityGate() }
    var state by remember { mutableStateOf<PlaintextExportUiState>(PlaintextExportUiState.Idle()) }
    var format by remember { mutableStateOf(PlaintextExportFormat.CSV) }
    var exportScope by remember { mutableStateOf(ExportScope.FULL_VAULT) }
    var selectedCategories by remember { mutableStateOf<Set<String>>(emptySet()) }
    var plan by remember { mutableStateOf<PlaintextExportPlan?>(null) }
    var challenge by remember { mutableStateOf<PlaintextExportChallenge?>(null) }
    var authorization by remember { mutableStateOf<PlaintextExportAuthorization?>(null) }
    var categories by remember { mutableStateOf<List<String>>(emptyList()) }
    val abortFlag = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        val summary = withContext(Dispatchers.IO) { ActiveVaultBackupBridge.describeForExport() }
        if (summary == null) {
            state = PlaintextExportUiState.Failed(
                errorMessage = "活动库未解锁。明文导出只能读取当前已解锁的活动 KDBX。",
                canRetry = false,
            )
        } else {
            categories = summary.categories
            state = PlaintextExportUiState.Idle(
                vaultName = summary.description.displayName,
                totalEntries = summary.description.entryCount,
            )
        }
    }

    fun buildPlanOrNull(): PlaintextExportPlan? {
        val session = ActiveVaultBackupBridge.openPlaintextExportSession() ?: return null
        return try {
            PlaintextExportPlanner.plan(
                source = session,
                format = format.toCoreFormat(),
                scope = exportScope.toCoreScope(selectedCategories),
            )
        } catch (_: Exception) {
            null
        } finally {
            session.close()
        }
    }

    fun newChallengeForCurrentPlan(): PlaintextExportPlan? {
        val newPlan = buildPlanOrNull() ?: return null
        plan = newPlan
        challenge = gate.begin(newPlan)
        authorization = null
        return newPlan
    }

    fun showIdentityGate(errorMessage: String? = null) {
        state = PlaintextExportUiState.PerActionIdentityGate(
            promptTitle = "明文导出二次身份复核",
            isBiometricAvailable = biometricHelper?.isBiometricAvailable() == true,
            errorMessage = errorMessage,
        )
    }

    fun handleTargetSelected(uri: Uri?) {
        val currentPlan = plan
        val currentAuthorization = authorization
        if (uri == null) {
            state = PlaintextExportUiState.Failed(
                errorMessage = "已取消选择明文导出目标。未写入任何内容。",
                canRetry = true,
            )
            return
        }
        if (currentPlan == null || currentAuthorization == null) {
            state = PlaintextExportUiState.Failed(
                errorMessage = "身份授权已失效，请重新核验身份。",
                canRetry = true,
            )
            return
        }
        val targetName = displayNameOf(context, uri)
        abortFlag.set(false)
        state = PlaintextExportUiState.Streaming(
            targetFileName = targetName,
            currentCount = 0,
            totalCount = currentPlan.expectedEntryCount,
            progressPercent = 0f,
        )
        scope.launch {
            val session = withContext(Dispatchers.IO) {
                ActiveVaultBackupBridge.openPlaintextExportSession()
            }
            if (session == null) {
                state = PlaintextExportUiState.Failed(
                    errorMessage = "活动库已锁定或内容已变化，导出未开始。",
                    canRetry = true,
                )
                return@launch
            }
            val control = PlaintextExportControl {
                if (abortFlag.get()) {
                    PlaintextExportControlState.CANCELLED
                } else {
                    session.state()
                }
            }
            val outcome = withContext(Dispatchers.IO) {
                val output = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")
                }.getOrNull()
                if (output == null) {
                    session.close()
                    return@withContext null
                }
                try {
                    PlaintextExportService(session, gate).export(
                        plan = currentPlan,
                        authorization = currentAuthorization,
                        output = output,
                        control = control,
                        onProgress = { current, total ->
                            state = PlaintextExportUiState.Streaming(
                                targetFileName = targetName,
                                currentCount = current,
                                totalCount = total,
                                progressPercent = if (total <= 0) 0f else current.toFloat() / total,
                            )
                        },
                    )
                } finally {
                    session.close()
                    runCatching { output.close() }
                }
            }
            state = if (outcome == null) {
                PlaintextExportUiState.Failed(
                    errorMessage = "无法打开所选外部明文目标，未写入任何内容。",
                    canRetry = true,
                )
            } else {
                when (outcome) {
                    is takagi.ru.monica.backup.PlaintextExportOutcome.Success ->
                        PlaintextExportUiState.Success(
                            targetFileName = targetName,
                            exportedCount = outcome.exportedCount,
                            format = format,
                        )
                    is takagi.ru.monica.backup.PlaintextExportOutcome.Aborted ->
                        PlaintextExportUiState.AbortedOrLockTerminated(
                            wasCausedByLock =
                                outcome.reason == takagi.ru.monica.backup.AbortedReason.SESSION_LOCKED,
                            partialWrittenCount = outcome.partialWrittenCount,
                            guidanceMessage = "写入流已立即关闭。已写入外部文件的 " +
                                "${outcome.partialWrittenCount} 条记录物理上无法撤回，" +
                                "请立即在文件管理器中手动删除该外部文件！",
                        )
                    is takagi.ru.monica.backup.PlaintextExportOutcome.Failed ->
                        PlaintextExportUiState.Failed(
                            errorMessage = exportFailureMessage(outcome.reason),
                            canRetry = true,
                        )
                }
            }
        }
    }

    val createCsv = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { handleTargetSelected(it) }
    val createJson = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { handleTargetSelected(it) }
    val createXml = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/xml"),
    ) { handleTargetSelected(it) }

    fun launchTargetForFormat() {
        state = PlaintextExportUiState.SelectingTargetFile
        val name = "Monica_Plaintext_${timestamp()}.${format.extension()}"
        when (format) {
            PlaintextExportFormat.CSV -> createCsv.launch(name)
            PlaintextExportFormat.JSON -> createJson.launch(name)
            PlaintextExportFormat.KEEPASS_XML -> createXml.launch(name)
        }
    }

    fun completeIdentity(method: PlaintextExportIdentityMethod) {
        val currentPlan = plan
        val currentChallenge = challenge
        if (currentPlan == null || currentChallenge == null) {
            showIdentityGate("导出范围已变化，请重新开始。")
            return
        }
        val issued = gate.authorize(
            challenge = currentChallenge,
            plan = currentPlan,
            proof = PlaintextExportIdentityProof(
                challengeId = currentChallenge.challengeId,
                method = method,
            ),
        )
        if (issued == null) {
            newChallengeForCurrentPlan()
            showIdentityGate("身份核验超时或已使用，请重新核验。")
            return
        }
        authorization = issued
        launchTargetForFormat()
    }

    ActiveVaultPlaintextExportScreen(
        state = state,
        onNavigateBack = onBack,
        onUpdateScope = { newScope, newFormat, newCategories ->
            exportScope = newScope
            format = newFormat
            selectedCategories = newCategories
        },
        onProceedToRiskReview = {
            if (state is PlaintextExportUiState.Idle) {
                state = PlaintextExportUiState.ConfigureScope(
                    selectedScope = exportScope,
                    selectedFormat = format,
                    availableCategories = categories,
                    selectedCategories = selectedCategories,
                    selectedItemCount = (state as? PlaintextExportUiState.Idle)?.totalEntries ?: 0,
                )
            } else {
                val newPlan = newChallengeForCurrentPlan()
                state = if (newPlan == null) {
                    PlaintextExportUiState.Failed(
                        errorMessage = "无法读取活动库或所选范围为空。",
                        canRetry = true,
                    )
                } else {
                    PlaintextExportUiState.HighRiskWarningReview(
                        selectedFormat = format,
                        entryCount = newPlan.expectedEntryCount,
                    )
                }
            }
        },
        onProceedToIdentityGate = {
            if (plan == null || challenge == null) {
                newChallengeForCurrentPlan()
            }
            showIdentityGate()
        },
        onIdentityVerified = { password ->
            scope.launch {
                val verified = withContext(Dispatchers.IO) {
                    ActiveVaultBackupBridge.verifyMasterPassword(password)
                }
                if (verified) {
                    completeIdentity(PlaintextExportIdentityMethod.MASTER_PASSWORD)
                } else {
                    showIdentityGate(
                        "主密码核验失败或本机内存不足以复核超大库。请点击“显示密码”核对后重试。",
                    )
                }
            }
        },
        onRequestBiometric = {
            val currentPlaceholder = state
            if (currentPlaceholder !is PlaintextExportUiState.PerActionIdentityGate) {
                return@ActiveVaultPlaintextExportScreen
            }
            val helper = biometricHelper
            if (helper == null || activity == null || !helper.isBiometricAvailable()) {
                showIdentityGate("当前设备未配置强生物识别，请改用主密码复核。")
            } else {
                helper.authenticate(
                    activity = activity,
                    title = "明文导出二次身份复核",
                    subtitle = "本次导出需要逐次重新核验身份",
                    description = "即使活动库已解锁，明文导出也必须再次确认是您本人。",
                    negativeButtonText = "使用主密码",
                    onSuccess = { completeIdentity(PlaintextExportIdentityMethod.BIOMETRIC) },
                    onError = { _, message ->
                        showIdentityGate("生物识别失败：$message")
                    },
                    onCancel = { showIdentityGate("已取消身份复核，未导出任何内容。") },
                    onNegativeButton = { showIdentityGate() },
                )
            }
        },
        onSelectTargetFile = { launchTargetForFormat() },
        onAbortExport = { abortFlag.set(true) },
        onDone = onBack,
        modifier = modifier,
    )
}

private fun ExportScope.toCoreScope(categories: Set<String>): PlaintextExportScope =
    when (this) {
        ExportScope.FULL_VAULT -> PlaintextExportScope.FullVault
        ExportScope.BY_CATEGORY -> PlaintextExportScope.Categories(categories)
        ExportScope.SELECTED_ENTRIES -> PlaintextExportScope.Entries(emptySet())
    }

private fun PlaintextExportFormat.toCoreFormat(): PlaintextExportFileFormat =
    when (this) {
        PlaintextExportFormat.CSV -> PlaintextExportFileFormat.CSV
        PlaintextExportFormat.JSON -> PlaintextExportFileFormat.JSON
        PlaintextExportFormat.KEEPASS_XML -> PlaintextExportFileFormat.KEEPASS_XML
    }

private fun PlaintextExportFormat.extension(): String =
    when (this) {
        PlaintextExportFormat.CSV -> "csv"
        PlaintextExportFormat.JSON -> "json"
        PlaintextExportFormat.KEEPASS_XML -> "xml"
    }

private fun backupFailureMessage(reason: ManualBackupFailureReason): String =
    when (reason) {
        ManualBackupFailureReason.INVALID_REQUEST -> "备份请求无效。"
        ManualBackupFailureReason.SNAPSHOT_UNAVAILABLE ->
            "无法读取当前活动库快照，请确认库已解锁且未被锁定。"
        ManualBackupFailureReason.NOT_AN_ENCRYPTED_KDBX ->
            "活动库不是有效的加密 KDBX，备份已中止。"
        ManualBackupFailureReason.SECRET_MATERIAL_REJECTED ->
            "检测到疑似机密设置，已拒绝写入备份。"
        ManualBackupFailureReason.INVALID_KEY_FILE_HINT -> "密钥文件提示不合法，备份已中止。"
        ManualBackupFailureReason.ARCHIVE_TOO_LARGE -> "活动库超过备份大小上限。"
        ManualBackupFailureReason.WRITE_FAILED ->
            "写入备份目标失败。原活动库未改变；目标端可能留下不完整文件，请手动清理。"
    }

private fun restoreFailureState(reason: ManualRestoreFailureReason): ManualRestoreUiState.Failed =
    when (reason) {
        ManualRestoreFailureReason.CREDENTIALS_REQUIRED -> ManualRestoreUiState.Failed(
            errorTitle = "需要原凭据",
            errorDescription = "恢复必须显式提供原主密码或原外部密钥文件。",
            canRetry = true,
        )
        ManualRestoreFailureReason.KEY_FILE_REQUIRED -> ManualRestoreUiState.Failed(
            errorTitle = "需要原外部密钥文件",
            errorDescription = "该备份由主密码与密钥文件共同保护，请选择原密钥文件后重试。",
            canRetry = true,
        )
        ManualRestoreFailureReason.CREDENTIAL_REJECTED -> ManualRestoreUiState.Failed(
            errorTitle = "凭据校验失败",
            errorDescription = "原主密码或密钥文件不正确。请点击“显示密码”核对后重试；原活动库未改变。",
            canRetry = true,
        )
        ManualRestoreFailureReason.INTEGRITY_FAILURE -> ManualRestoreUiState.Failed(
            errorTitle = "备份完整性校验失败",
            errorDescription = "备份可能被篡改或损坏，已拒绝恢复；原活动库未改变。",
            canRetry = false,
        )
        ManualRestoreFailureReason.READ_ONLY_DESTINATION -> ManualRestoreUiState.Failed(
            errorTitle = "目标存储为只读",
            errorDescription = "单 KDBX 架构拒绝将只读目标恢复为可写活动库。请先将库放到可写位置后重试。",
            isReadOnlyFailure = true,
            canRetry = true,
        )
        ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE -> ManualRestoreUiState.Failed(
            errorTitle = "无法识别的备份",
            errorDescription = "所选文件不是 Monica 加密备份、旧版备份或有效 KDBX。",
            canRetry = true,
        )
        ManualRestoreFailureReason.UNSUPPORTED_ARCHIVE -> ManualRestoreUiState.Failed(
            errorTitle = "不支持的备份格式",
            errorDescription = "该备份格式当前不受支持。",
            canRetry = false,
        )
        ManualRestoreFailureReason.ARCHIVE_TOO_LARGE -> ManualRestoreUiState.Failed(
            errorTitle = "备份过大",
            errorDescription = "备份超过支持的大小上限。",
            canRetry = false,
        )
        ManualRestoreFailureReason.VERIFIER_UNAVAILABLE -> ManualRestoreUiState.Failed(
            errorTitle = "无法校验凭据",
            errorDescription = "本机暂时无法重新打开待恢复的 KDBX。",
            canRetry = true,
        )
        ManualRestoreFailureReason.COMMIT_FAILED -> ManualRestoreUiState.Failed(
            errorTitle = "活动库切换失败",
            errorDescription = "原子替换或重新打开失败，原活动库保持不变。",
            canRetry = true,
        )
        ManualRestoreFailureReason.LEGACY_DECRYPTION_REQUIRED -> ManualRestoreUiState.Failed(
            errorTitle = "旧备份需要密码",
            errorDescription = "该旧版 Monica 加密备份需要输入原备份密码。",
            canRetry = true,
        )
        ManualRestoreFailureReason.LEGACY_DECRYPTION_FAILED -> ManualRestoreUiState.Failed(
            errorTitle = "旧备份解密失败",
            errorDescription = "旧备份无法解密，未隔离任何条目。",
            canRetry = true,
        )
        ManualRestoreFailureReason.LEGACY_ISOLATION_FAILED -> ManualRestoreUiState.Failed(
            errorTitle = "旧条目隔离失败",
            errorDescription = "旧业务条目未能进入内存隔离区，未写入本地库。",
            canRetry = true,
        )
        ManualRestoreFailureReason.NOTHING_TO_ISOLATE -> ManualRestoreUiState.Failed(
            errorTitle = "没有可隔离的旧条目",
            errorDescription = "该旧备份中没有可识别的旧 Monica 业务条目。",
            canRetry = false,
        )
    }

private fun exportFailureMessage(
    reason: takagi.ru.monica.backup.PlaintextExportFailureReason,
): String =
    when (reason) {
        takagi.ru.monica.backup.PlaintextExportFailureReason.AUTHORIZATION_REQUIRED,
        takagi.ru.monica.backup.PlaintextExportFailureReason.AUTHORIZATION_REJECTED ->
            "逐次身份授权无效或已使用，请重新核验身份。"
        takagi.ru.monica.backup.PlaintextExportFailureReason.SOURCE_UNAVAILABLE ->
            "活动库已锁定或不可读，导出未完成。"
        takagi.ru.monica.backup.PlaintextExportFailureReason.SOURCE_CHANGED ->
            "活动库内容在导出期间发生变化，已停止并拒绝继续输出。"
        takagi.ru.monica.backup.PlaintextExportFailureReason.EMPTY_SCOPE ->
            "所选范围没有可导出的条目。"
        takagi.ru.monica.backup.PlaintextExportFailureReason.WRITE_FAILED ->
            "写入外部明文目标失败。已写入的部分无法撤回，请手动删除目标文件。"
    }

private fun readKeyFileBytes(context: Context, uri: Uri?): ByteArray? {
    if (uri == null) return null
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(MAX_KEY_FILE_BYTES + 1)
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset > MAX_KEY_FILE_BYTES) {
                buffer.fill(0)
                null
            } else {
                buffer.copyOf(offset)
            }
        }
    }.getOrNull()
}

private fun displayNameOf(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }
    return queried
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "backup.monicabackup"
}

private fun sizeOf(context: Context, uri: Uri): Long = runCatching {
    context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
}.getOrDefault(0L)

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.1f GB", mb / 1024.0)
}

private fun defaultBackupName(): String =
    "Monica_Backup_${timestamp()}.monicabackup"

private fun timestamp(): String =
    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

private const val BACKUP_MIME = "application/octet-stream"
private const val MAX_KEY_FILE_BYTES = 4 * 1024 * 1024
