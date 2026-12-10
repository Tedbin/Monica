package takagi.ru.monica.ui.settings.kdx15

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import takagi.ru.monica.R
import takagi.ru.monica.ui.screens.DatabaseManagementFieldShape
import takagi.ru.monica.ui.screens.DatabaseManagementPanelShape
import takagi.ru.monica.ui.screens.keepassCredentialKeyboardOptions
import takagi.ru.monica.ui.theme.MonicaTheme

// ============================================================================
// 1. 状态契约模型 (UI State Models for KDX-15)
// ============================================================================

/**
 * 手动备份状态密封接口 (Manual Backup UI State)
 */
sealed interface ManualBackupUiState {
    data class Idle(
        val vaultName: String = "Personal_Vault.kdbx",
        val hasExternalKeyFile: Boolean = true,
        val keyFileName: String? = "monica.key",
        val entryCount: Int = 142
    ) : ManualBackupUiState

    data class KeyFileNotice(
        val vaultName: String = "Personal_Vault.kdbx",
        val keyFileName: String = "monica.key"
    ) : ManualBackupUiState

    object SelectingTarget : ManualBackupUiState

    data class PreparingSnapshot(
        val phaseText: String = "正在校验活动库事务锁并生成一致性加密快照…"
    ) : ManualBackupUiState

    data class ExportingSnapshot(
        val targetFileName: String = "Monica_Backup_20261024.monicabackup",
        val progressPercent: Float = 0.65f,
        val bytesWritten: Long = 85_240L,
        val totalBytes: Long = 131_072L
    ) : ManualBackupUiState

    data class Success(
        val targetFileName: String = "Monica_Backup_20261024.monicabackup",
        val fileSizeFormatted: String = "128 KB",
        val sha256Checksum: String = "7f83b1657ff1fc53b92dc18148a1d65dfc2d4b1fa3d677284addd200126d9069",
        val requiresKeyFileOnRestore: Boolean = true,
        val keyFileName: String? = "monica.key"
    ) : ManualBackupUiState

    data class Failed(
        val errorMessage: String,
        val isUserCancelled: Boolean = false,
        val canRetry: Boolean = true
    ) : ManualBackupUiState
}

/**
 * 手动恢复状态密封接口 (Manual Restore UI State)
 */
sealed interface ManualRestoreUiState {
    object Idle : ManualRestoreUiState

    object SelectingBackupFile : ManualRestoreUiState

    data class InputCredentials(
        val backupFileName: String = "External_Backup.monicabackup",
        val backupFileSizeFormatted: String = "256 KB",
        val detectedRequiresKeyFile: Boolean = false,
        val passwordInput: String = "",
        val isPasswordVisible: Boolean = false,
        val selectedKeyFileName: String? = null,
        val errorMessage: String? = null
    ) : ManualRestoreUiState

    data class VerifyingCredentials(
        val backupFileName: String = "External_Backup.monicabackup"
    ) : ManualRestoreUiState

    data class LegacyEntriesIsolatedNotice(
        val backupFileName: String = "Legacy_Monica_v1.monicabackup",
        val legacyEntryCount: Int = 38,
        val isAcknowledged: Boolean = false
    ) : ManualRestoreUiState

    data class ConfirmRestore(
        val backupFileName: String = "External_Backup.monicabackup",
        val entryCount: Int = 186,
        val containsLegacyIsolatedEntries: Boolean = true,
        val legacyCount: Int = 38,
        val willReplaceActiveVault: Boolean = true
    ) : ManualRestoreUiState

    data class Restoring(
        val progressText: String = "正在原子写入新活动库并回放索引…"
    ) : ManualRestoreUiState

    data class Success(
        val restoredVaultName: String = "Restored_Vault.kdbx",
        val totalEntries: Int = 186,
        val isolatedLegacyEntriesCount: Int = 38
    ) : ManualRestoreUiState

    data class Failed(
        val errorTitle: String,
        val errorDescription: String,
        val isReadOnlyFailure: Boolean = false,
        val canRetry: Boolean = true
    ) : ManualRestoreUiState
}

/**
 * 明文导出范围与格式枚举
 */
enum class ExportScope {
    FULL_VAULT,
    BY_CATEGORY,
    SELECTED_ENTRIES
}

enum class PlaintextExportFormat {
    CSV,
    JSON,
    KEEPASS_XML
}

/**
 * 逐次授权明文导出状态密封接口 (Plaintext Export UI State)
 */
sealed interface PlaintextExportUiState {
    data class Idle(
        val vaultName: String = "Personal_Vault.kdbx",
        val totalEntries: Int = 142
    ) : PlaintextExportUiState

    data class ConfigureScope(
        val selectedScope: ExportScope = ExportScope.FULL_VAULT,
        val selectedFormat: PlaintextExportFormat = PlaintextExportFormat.CSV,
        val availableCategories: List<String> = listOf("登录密码", "安全笔记", "信用卡", "服务器凭据"),
        val selectedCategories: Set<String> = setOf("登录密码"),
        val selectedItemCount: Int = 96
    ) : PlaintextExportUiState

    data class HighRiskWarningReview(
        val selectedFormat: PlaintextExportFormat = PlaintextExportFormat.CSV,
        val entryCount: Int = 96,
        val isExposureAcknowledged: Boolean = false,
        val isNoRetractionAcknowledged: Boolean = false
    ) : PlaintextExportUiState

    data class PerActionIdentityGate(
        val promptTitle: String = "身份二次复核",
        val isBiometricAvailable: Boolean = true,
        val passwordInput: String = "",
        val isPasswordVisible: Boolean = false,
        val errorMessage: String? = null
    ) : PlaintextExportUiState

    object SelectingTargetFile : PlaintextExportUiState

    data class Streaming(
        val targetFileName: String = "passwords_plaintext.csv",
        val currentCount: Int = 45,
        val totalCount: Int = 96,
        val progressPercent: Float = 0.47f
    ) : PlaintextExportUiState

    data class Success(
        val targetFileName: String = "passwords_plaintext.csv",
        val exportedCount: Int = 96,
        val format: PlaintextExportFormat = PlaintextExportFormat.CSV
    ) : PlaintextExportUiState

    data class AbortedOrLockTerminated(
        val wasCausedByLock: Boolean = false,
        val partialWrittenCount: Int = 45,
        val guidanceMessage: String = "为防止敏感数据继续泄漏，写入流已立即关闭。已写入外部文件的 45 条记录物理上无法撤回，请立即在文件管理器中手动删除该外部文件！"
    ) : PlaintextExportUiState

    data class Failed(
        val errorMessage: String,
        val canRetry: Boolean = true
    ) : PlaintextExportUiState
}

// ============================================================================
// 2. 表单内存草稿模型 (Validation Drafts)
// ============================================================================

/**
 * 手动恢复凭据输入草稿
 */
data class RestoreCredentialsDraft(
    val passwordInput: String = "",
    val isPasswordVisible: Boolean = false,
    val selectedKeyFileName: String? = null
) {
    /** 恢复凭据合法性校验：至少具备非空密码或选定了外部密钥文件之一 */
    val isValid: Boolean
        get() = passwordInput.isNotBlank() || !selectedKeyFileName.isNullOrBlank()

    /** 凭据类型预测 */
    val isComposite: Boolean
        get() = passwordInput.isNotBlank() && !selectedKeyFileName.isNullOrBlank()
}

/**
 * 明文导出草稿与高危确认校验
 */
data class PlaintextExportDraft(
    val scope: ExportScope = ExportScope.FULL_VAULT,
    val format: PlaintextExportFormat = PlaintextExportFormat.CSV,
    val selectedCategories: Set<String> = emptySet(),
    val selectedItemCount: Int = 0,
    val isExposureAcknowledged: Boolean = false,
    val isNoRetractionAcknowledged: Boolean = false
) {
    val isScopeValid: Boolean
        get() = when (scope) {
            ExportScope.FULL_VAULT -> true
            ExportScope.BY_CATEGORY -> selectedCategories.isNotEmpty()
            ExportScope.SELECTED_ENTRIES -> selectedItemCount > 0
        }

    val isRiskAcknowledged: Boolean
        get() = isExposureAcknowledged && isNoRetractionAcknowledged

    val canProceedToIdentityGate: Boolean
        get() = isScopeValid && isRiskAcknowledged
}

// ============================================================================
// 3. 通用辅助组件 (Common Building Blocks)
// ============================================================================

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = if (icon != null) 32.dp else 0.dp)
            )
        }
    }
}

// ============================================================================
// 4. 工作流 A：手动备份界面组件 (Manual Backup Composables)
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveVaultBackupScreen(
    state: ManualBackupUiState,
    onNavigateBack: () -> Unit = {},
    onTriggerBackup: () -> Unit = {},
    onDismissKeyFileNotice: () -> Unit = {},
    onCancelExport: () -> Unit = {},
    onRetryBackup: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isCriticalSection = state is ManualBackupUiState.ExportingSnapshot
    BackHandler(enabled = isCriticalSection) {
        // 临界区拦截系统返回键与手势
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("手动加密备份 (一致性快照)") },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        enabled = !isCriticalSection
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier.imePadding()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state) {
                is ManualBackupUiState.Idle -> {
                    BackupIdleSection(
                        vaultName = state.vaultName,
                        entryCount = state.entryCount,
                        hasExternalKeyFile = state.hasExternalKeyFile,
                        keyFileName = state.keyFileName,
                        onTriggerBackup = onTriggerBackup
                    )
                }
                is ManualBackupUiState.KeyFileNotice -> {
                    BackupKeyFileNoticeSection(
                        vaultName = state.vaultName,
                        keyFileName = state.keyFileName,
                        onProceed = onDismissKeyFileNotice,
                        onCancel = onNavigateBack
                    )
                }
                is ManualBackupUiState.SelectingTarget -> {
                    BackupSelectingTargetSection()
                }
                is ManualBackupUiState.PreparingSnapshot -> {
                    BackupPreparingSection(phaseText = state.phaseText)
                }
                is ManualBackupUiState.ExportingSnapshot -> {
                    BackupExportingSection(
                        targetFileName = state.targetFileName,
                        progressPercent = state.progressPercent,
                        bytesWritten = state.bytesWritten,
                        totalBytes = state.totalBytes,
                        onCancelExport = onCancelExport
                    )
                }
                is ManualBackupUiState.Success -> {
                    BackupSuccessSection(
                        targetFileName = state.targetFileName,
                        fileSizeFormatted = state.fileSizeFormatted,
                        sha256Checksum = state.sha256Checksum,
                        requiresKeyFileOnRestore = state.requiresKeyFileOnRestore,
                        keyFileName = state.keyFileName,
                        onDone = onNavigateBack
                    )
                }
                is ManualBackupUiState.Failed -> {
                    BackupFailedSection(
                        errorMessage = state.errorMessage,
                        isUserCancelled = state.isUserCancelled,
                        canRetry = state.canRetry,
                        onRetry = onRetryBackup,
                        onBack = onNavigateBack
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupIdleSection(
    vaultName: String,
    entryCount: Int,
    hasExternalKeyFile: Boolean,
    keyFileName: String?,
    onTriggerBackup: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader(
                title = "活动保险库快照",
                subtitle = "导出当前数据库一致性 KDBX 快照及非机密应用偏好",
                icon = Icons.Default.Archive
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "保险库文件：$vaultName",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "有效业务条目：$entryCount 项",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (hasExternalKeyFile && keyFileName != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "绑定外部密钥文件：$keyFileName",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }

            // T22 边界警示卡片：备份不包含开库凭据
            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "T22 安全架构保障",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "备份仅包含当前加密的 KDBX 快照与非秘密显示设置。绝不打包主密码、密钥文件明文/二进制副本或开库会话缓存。从备份恢复时必须显式提供原主凭据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = onTriggerBackup,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Save, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("选择存储目标并开始备份")
            }
        }
    }
}

@Composable
private fun BackupKeyFileNoticeSection(
    vaultName: String,
    keyFileName: String,
    onProceed: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = "外部密钥文件独立备份提醒",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                text = "当前保险库 [$vaultName] 绑定了外部密钥文件 [$keyFileName]。\n\n为确保最高安全隔离，生成的备份文件绝对不包含密钥文件的副本。未来从该备份恢复时，您必须自行提供原外部密钥文件。\n\n请务必确保该密钥文件已单独妥善备份！",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("取消")
                }
                Button(
                    onClick = onProceed,
                    shape = DatabaseManagementFieldShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.onErrorContainer,
                        contentColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("我已备份，继续")
                }
            }
        }
    }
}

@Composable
private fun BackupSelectingTargetSection() {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Text(
                text = "正在调起系统存储框架 (SAF)…",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "请在系统文件选择器中指定备份文件的保存位置与文件名。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun BackupPreparingSection(phaseText: String) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(40.dp))
            Text(
                text = "备份准备中",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = phaseText,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BackupExportingSection(
    targetFileName: String,
    progressPercent: Float,
    bytesWritten: Long,
    totalBytes: Long,
    onCancelExport: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SectionHeader(
                title = "正在流式导出快照…",
                subtitle = "目标文件：$targetFileName",
                icon = Icons.Default.Save
            )

            LinearProgressIndicator(
                progress = { progressPercent },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${(progressPercent * 100).toInt()}%",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${bytesWritten / 1024} KB / ${totalBytes / 1024} KB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = "临界区保护中：请勿关闭应用或锁屏。直接流式写入目标 SAF URI，无应用侧明文临时文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )

            OutlinedButton(
                onClick = onCancelExport,
                shape = DatabaseManagementFieldShape,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("中止备份")
            }
        }
    }
}

@Composable
private fun BackupSuccessSection(
    targetFileName: String,
    fileSizeFormatted: String,
    sha256Checksum: String,
    requiresKeyFileOnRestore: Boolean,
    keyFileName: String?,
    onDone: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "备份成功",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )

            Text(
                text = "手动备份成功",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "文件：$targetFileName ($fileSizeFormatted)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "SHA-256 校验和：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = sha256Checksum,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (requiresKeyFileOnRestore) {
                OutlinedCard(
                    shape = DatabaseManagementFieldShape,
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "恢复提示：此备份恢复时需显式提供原外部密钥文件 [${keyFileName ?: "外部密钥文件"}]。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            Button(
                onClick = onDone,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("完成并返回")
            }
        }
    }
}

@Composable
private fun BackupFailedSection(
    errorMessage: String,
    isUserCancelled: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = if (isUserCancelled) Icons.Default.Info else Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = if (isUserCancelled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )

            Text(
                text = if (isUserCancelled) "备份已取消" else "备份失败",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = if (isUserCancelled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
            )

            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "原保险库状态未发生任何改变。未保留悬挂的未完成备份材料。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("返回")
                }
                if (canRetry && !isUserCancelled) {
                    Button(
                        onClick = onRetry,
                        shape = DatabaseManagementFieldShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重试备份")
                    }
                }
            }
        }
    }
}

// ============================================================================
// 5. 工作流 B：手动恢复界面组件 (Manual Restore Composables)
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveVaultRestoreScreen(
    state: ManualRestoreUiState,
    onNavigateBack: () -> Unit = {},
    onSelectBackupFile: () -> Unit = {},
    onConfirmCredentials: (password: String, keyFile: String?) -> Unit = { _, _ -> },
    onSelectKeyFile: () -> Unit = {},
    onAcknowledgeLegacyIsolation: () -> Unit = {},
    onConfirmRestoreSwitch: () -> Unit = {},
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isRestoring = state is ManualRestoreUiState.Restoring
    BackHandler(enabled = isRestoring) {
        // 临界区拦截返回键
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("从外部备份恢复") },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        enabled = !isRestoring
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier.imePadding()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state) {
                is ManualRestoreUiState.Idle -> {
                    RestoreIdleSection(onSelectBackupFile = onSelectBackupFile)
                }
                is ManualRestoreUiState.SelectingBackupFile -> {
                    RestoreSelectingFileSection()
                }
                is ManualRestoreUiState.InputCredentials -> {
                    RestoreInputCredentialsSection(
                        backupFileName = state.backupFileName,
                        backupFileSize = state.backupFileSizeFormatted,
                        detectedRequiresKeyFile = state.detectedRequiresKeyFile,
                        initialPassword = state.passwordInput,
                        initialKeyFile = state.selectedKeyFileName,
                        errorMessage = state.errorMessage,
                        onSelectKeyFile = onSelectKeyFile,
                        onSubmitCredentials = onConfirmCredentials
                    )
                }
                is ManualRestoreUiState.VerifyingCredentials -> {
                    RestoreVerifyingSection(backupFileName = state.backupFileName)
                }
                is ManualRestoreUiState.LegacyEntriesIsolatedNotice -> {
                    RestoreLegacyNoticeSection(
                        backupFileName = state.backupFileName,
                        legacyCount = state.legacyEntryCount,
                        onAcknowledge = onAcknowledgeLegacyIsolation
                    )
                }
                is ManualRestoreUiState.ConfirmRestore -> {
                    RestoreConfirmSection(
                        backupFileName = state.backupFileName,
                        entryCount = state.entryCount,
                        containsLegacy = state.containsLegacyIsolatedEntries,
                        legacyCount = state.legacyCount,
                        onConfirmSwitch = onConfirmRestoreSwitch,
                        onCancel = onNavigateBack
                    )
                }
                is ManualRestoreUiState.Restoring -> {
                    RestoreProgressSection(progressText = state.progressText)
                }
                is ManualRestoreUiState.Success -> {
                    RestoreSuccessSection(
                        restoredVaultName = state.restoredVaultName,
                        totalEntries = state.totalEntries,
                        isolatedLegacyCount = state.isolatedLegacyEntriesCount,
                        onDone = onNavigateBack
                    )
                }
                is ManualRestoreUiState.Failed -> {
                    RestoreFailedSection(
                        errorTitle = state.errorTitle,
                        errorDescription = state.errorDescription,
                        isReadOnly = state.isReadOnlyFailure,
                        canRetry = state.canRetry,
                        onRetry = onRetry,
                        onBack = onNavigateBack
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoreIdleSection(onSelectBackupFile: () -> Unit) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = "选择恢复文件",
                subtitle = "支持由 Monica 导出的加密备份 (.monicabackup) 或标准 KeePass KDBX 文件",
                icon = Icons.Default.FileOpen
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "恢复规范说明 (T22 对齐)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "1. 必须重新显式输入备份的原主密码或提供原外部密钥文件；\n2. 备份中的旧 Monica 本地数据库业务行将进入隔离预览，不直接恢复为可编辑本地库；\n3. 恢复成功后将安全切换当前活动库。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onSelectBackupFile,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.FileOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("在外部存储中挑选备份文件")
            }
        }
    }
}

@Composable
private fun RestoreSelectingFileSection() {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Text("等待选择外部备份文件…", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun RestoreInputCredentialsSection(
    backupFileName: String,
    backupFileSize: String,
    detectedRequiresKeyFile: Boolean,
    initialPassword: String,
    initialKeyFile: String?,
    errorMessage: String?,
    onSelectKeyFile: () -> Unit,
    onSubmitCredentials: (password: String, keyFile: String?) -> Unit
) {
    var password by remember { mutableStateOf(initialPassword) }
    var passwordVisible by remember { mutableStateOf(false) }
    var selectedKeyFile by remember { mutableStateOf(initialKeyFile) }

    val draft = remember(password, selectedKeyFile) {
        RestoreCredentialsDraft(
            passwordInput = password,
            selectedKeyFileName = selectedKeyFile
        )
    }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = "提供原解密凭据",
                subtitle = "文件：$backupFileName ($backupFileSize)",
                icon = Icons.Default.Lock
            )

            if (errorMessage != null) {
                OutlinedCard(
                    shape = DatabaseManagementFieldShape,
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("原主密码 (若原库设有密码)") },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
                        )
                    }
                },
                keyboardOptions = keepassCredentialKeyboardOptions(imeAction = ImeAction.Done),
                shape = DatabaseManagementFieldShape,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // 外部密钥文件选择卡片
            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "外部密钥文件：",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        FilledTonalButton(
                            onClick = onSelectKeyFile,
                            shape = DatabaseManagementFieldShape
                        ) {
                            Icon(imageVector = Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (selectedKeyFile == null) "选择密钥文件" else "更换文件")
                        }
                    }

                    if (selectedKeyFile != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(imageVector = Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                            Text(text = selectedKeyFile ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        Text(
                            text = if (detectedRequiresKeyFile) "提示：检测到该备份可能需要外部密钥文件。" else "若原库未使用密钥文件，可留空。",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (detectedRequiresKeyFile) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = { onSubmitCredentials(password, selectedKeyFile) },
                enabled = draft.isValid,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("校验凭据并解析备份")
            }
        }
    }
}

@Composable
private fun RestoreVerifyingSection(backupFileName: String) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(40.dp))
            Text("正在验证凭据与备份完整性…", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = "正在尝试使用提供的主凭据解密 $backupFileName 并读取条目索引…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun RestoreLegacyNoticeSection(
    backupFileName: String,
    legacyCount: Int,
    onAcknowledge: () -> Unit
) {
    var acknowledged by remember { mutableStateOf(false) }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = "检测到旧版 Monica 本地条目",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "已隔离旧本地业务条目：$legacyCount 条",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "根据 KeePass-Only 单 KDBX 架构规范（ADR 0004），旧版本本地库业务数据不再直接恢复为可编辑本地库，亦不会自动混入当前活动 KDBX。\n\n恢复完成后，这些条目将在受限的“历史数据迁移预览”中可见，供您按需挑选转存至活动库。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { acknowledged = !acknowledged }
                    .padding(vertical = 4.dp)
            ) {
                Checkbox(
                    checked = acknowledged,
                    onCheckedChange = { acknowledged = it }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "我已了解旧业务条目将被隔离保护，仅供受限迁移预览",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Button(
                onClick = onAcknowledge,
                enabled = acknowledged,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("继续下一步：确认恢复")
            }
        }
    }
}

@Composable
private fun RestoreConfirmSection(
    backupFileName: String,
    entryCount: Int,
    containsLegacy: Boolean,
    legacyCount: Int,
    onConfirmSwitch: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = "确认恢复并切换活动库",
                subtitle = "准备从备份创建新活动库",
                icon = Icons.Default.Security
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "来源文件：$backupFileName", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(text = "KDBX 业务条目：$entryCount 项", style = MaterialTheme.typography.bodySmall)
                    if (containsLegacy) {
                        Text(
                            text = "隔离旧本地条目：$legacyCount 项 (不进入活动库)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            Text(
                text = "重要说明：恢复成功后，应用将立即切换至该库作为当前单活动库。原活动库文件在原位置保持不变，不会被删除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("取消")
                }
                Button(
                    onClick = onConfirmSwitch,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("确认恢复")
                }
            }
        }
    }
}

@Composable
private fun RestoreProgressSection(progressText: String) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(40.dp))
            Text("正在恢复保险库…", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = progressText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun RestoreSuccessSection(
    restoredVaultName: String,
    totalEntries: Int,
    isolatedLegacyCount: Int,
    onDone: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )

            Text(
                text = "保险库恢复成功",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "当前活动库：$restoredVaultName", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(text = "已加载条目：$totalEntries 项", style = MaterialTheme.typography.bodySmall)
                    if (isolatedLegacyCount > 0) {
                        Text(
                            text = "已隔离旧本地数据：$isolatedLegacyCount 项 (可随时进入设置-数据迁移中查阅)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            Button(
                onClick = onDone,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("进入活动保险库")
            }
        }
    }
}

@Composable
private fun RestoreFailedSection(
    errorTitle: String,
    errorDescription: String,
    isReadOnly: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )

            Text(
                text = errorTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )

            Text(
                text = errorDescription,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isReadOnly) {
                OutlinedCard(
                    shape = DatabaseManagementFieldShape,
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "目标存储为只读模式。单 KDBX 架构拒绝将只读备份恢复为可写活动库。请先将文件复制到具备写入权限的存储位置后再重试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("返回")
                }
                if (canRetry) {
                    Button(
                        onClick = onRetry,
                        shape = DatabaseManagementFieldShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重新输入凭据")
                    }
                }
            }
        }
    }
}

// ============================================================================
// 6. 工作流 C：逐次授权明文导出组件 (Plaintext Export Composables)
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveVaultPlaintextExportScreen(
    state: PlaintextExportUiState,
    onNavigateBack: () -> Unit = {},
    onUpdateScope: (ExportScope, PlaintextExportFormat, Set<String>) -> Unit = { _, _, _ -> },
    onProceedToRiskReview: () -> Unit = {},
    onProceedToIdentityGate: () -> Unit = {},
    onIdentityVerified: (password: String) -> Unit = {},
    onRequestBiometric: () -> Unit = {},
    onSelectTargetFile: () -> Unit = {},
    onAbortExport: () -> Unit = {},
    onDone: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isStreaming = state is PlaintextExportUiState.Streaming
    BackHandler(enabled = isStreaming) {
        // 临界区拦截返回键
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("明文数据导出 (高风险)") },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        enabled = !isStreaming
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier.imePadding()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state) {
                is PlaintextExportUiState.Idle -> {
                    ExportIdleSection(
                        vaultName = state.vaultName,
                        totalEntries = state.totalEntries,
                        onStartConfig = onProceedToRiskReview
                    )
                }
                is PlaintextExportUiState.ConfigureScope -> {
                    ExportConfigureScopeSection(
                        initialScope = state.selectedScope,
                        initialFormat = state.selectedFormat,
                        availableCategories = state.availableCategories,
                        initialCategories = state.selectedCategories,
                        totalItemCount = state.selectedItemCount,
                        onUpdate = onUpdateScope,
                        onNext = onProceedToRiskReview
                    )
                }
                is PlaintextExportUiState.HighRiskWarningReview -> {
                    ExportHighRiskReviewSection(
                        format = state.selectedFormat,
                        itemCount = state.entryCount,
                        onProceed = onProceedToIdentityGate,
                        onCancel = onNavigateBack
                    )
                }
                is PlaintextExportUiState.PerActionIdentityGate -> {
                    ExportIdentityGateSection(
                        promptTitle = state.promptTitle,
                        isBiometricAvailable = state.isBiometricAvailable,
                        errorMessage = state.errorMessage,
                        onVerify = onIdentityVerified,
                        onRequestBiometric = onRequestBiometric,
                        onCancel = onNavigateBack
                    )
                }
                is PlaintextExportUiState.SelectingTargetFile -> {
                    ExportSelectingTargetSection()
                }
                is PlaintextExportUiState.Streaming -> {
                    ExportStreamingSection(
                        targetFileName = state.targetFileName,
                        currentCount = state.currentCount,
                        totalCount = state.totalCount,
                        progressPercent = state.progressPercent,
                        onAbort = onAbortExport
                    )
                }
                is PlaintextExportUiState.Success -> {
                    ExportSuccessSection(
                        targetFileName = state.targetFileName,
                        exportedCount = state.exportedCount,
                        format = state.format,
                        onDone = onDone
                    )
                }
                is PlaintextExportUiState.AbortedOrLockTerminated -> {
                    ExportAbortedSection(
                        wasCausedByLock = state.wasCausedByLock,
                        partialWrittenCount = state.partialWrittenCount,
                        guidanceMessage = state.guidanceMessage,
                        onBack = onNavigateBack
                    )
                }
                is PlaintextExportUiState.Failed -> {
                    ExportFailedSection(
                        errorMessage = state.errorMessage,
                        canRetry = state.canRetry,
                        onRetry = onProceedToIdentityGate,
                        onBack = onNavigateBack
                    )
                }
            }
        }
    }
}

@Composable
private fun ExportIdleSection(
    vaultName: String,
    totalEntries: Int,
    onStartConfig: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = "逐次授权明文导出",
                subtitle = "将指定条目解密导出为 CSV、JSON 或未加密 XML 文件",
                icon = Icons.Default.Upload
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "高危敏感操作声明：明文导出的文件不具备任何密码加密保护，任何能访问该文件的人员或程序均可直接读取密码明文。每次导出均需重新复核身份权限！",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            Text(
                text = "当前库 [$vaultName] 共包含 $totalEntries 项业务条目。您可以按需选择仅导出指定分类或全部条目。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onStartConfig,
                shape = DatabaseManagementFieldShape,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("配置导出范围与格式")
            }
        }
    }
}

@Composable
private fun ExportConfigureScopeSection(
    initialScope: ExportScope,
    initialFormat: PlaintextExportFormat,
    availableCategories: List<String>,
    initialCategories: Set<String>,
    totalItemCount: Int,
    onUpdate: (ExportScope, PlaintextExportFormat, Set<String>) -> Unit,
    onNext: () -> Unit
) {
    var scope by remember { mutableStateOf(initialScope) }
    var format by remember { mutableStateOf(initialFormat) }
    var selectedCategories by remember { mutableStateOf(initialCategories) }

    val draft = remember(scope, format, selectedCategories) {
        PlaintextExportDraft(
            scope = scope,
            format = format,
            selectedCategories = selectedCategories,
            selectedItemCount = totalItemCount
        )
    }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = "选择导出范围与格式",
                subtitle = "严格限定导出内容边界",
                icon = Icons.Default.Storage
            )

            Text("导出范围：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { scope = ExportScope.FULL_VAULT }
                ) {
                    RadioButton(
                        selected = scope == ExportScope.FULL_VAULT,
                        onClick = { scope = ExportScope.FULL_VAULT }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("全库导出 (全部 $totalItemCount 条记录)", style = MaterialTheme.typography.bodyMedium)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { scope = ExportScope.BY_CATEGORY }
                ) {
                    RadioButton(
                        selected = scope == ExportScope.BY_CATEGORY,
                        onClick = { scope = ExportScope.BY_CATEGORY }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("按分类筛选导出", style = MaterialTheme.typography.bodyMedium)
                }
            }

            AnimatedVisibility(visible = scope == ExportScope.BY_CATEGORY) {
                OutlinedCard(
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("勾选要导出的分类：", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        availableCategories.forEach { category ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedCategories = if (category in selectedCategories) {
                                            selectedCategories - category
                                        } else {
                                            selectedCategories + category
                                        }
                                    }
                            ) {
                                Checkbox(
                                    checked = category in selectedCategories,
                                    onCheckedChange = { checked ->
                                        selectedCategories = if (checked) {
                                            selectedCategories + category
                                        } else {
                                            selectedCategories - category
                                        }
                                    }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(category, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }

            Text("文件格式：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaintextExportFormat.values().forEach { fmt ->
                    FilterChip(
                        selected = format == fmt,
                        onClick = { format = fmt },
                        label = { Text(fmt.name) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Button(
                onClick = {
                    onUpdate(scope, format, selectedCategories)
                    onNext()
                },
                enabled = draft.isScopeValid,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("下一步：高危风险审查")
            }
        }
    }
}

@Composable
private fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    if (selected) {
        Button(
            onClick = onClick,
            shape = DatabaseManagementFieldShape,
            modifier = modifier
        ) {
            label()
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            shape = DatabaseManagementFieldShape,
            modifier = modifier
        ) {
            label()
        }
    }
}

@Composable
private fun ExportHighRiskReviewSection(
    format: PlaintextExportFormat,
    itemCount: Int,
    onProceed: () -> Unit,
    onCancel: () -> Unit
) {
    var exposureChecked by remember { mutableStateOf(false) }
    var noRetractionChecked by remember { mutableStateOf(false) }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = "不可逆明文导出高危警告",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                text = "您正在请求将 $itemCount 条记录解密并以 [${format.name}] 明文格式输出到外部存储。\n\n" +
                    "请逐条审查并确认以下安全责任约定：",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            // 责任条款 1：明文完全暴露
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { exposureChecked = !exposureChecked }
            ) {
                Checkbox(
                    checked = exposureChecked,
                    onCheckedChange = { exposureChecked = it }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "【明文暴露风险】导出的文件不包含任何加密或访问保护，任何读取该文件的人员均可直接查阅密码。Monica 将通过 SAF 直接流式写入，不产生本地私有临时明文文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            // 责任条款 2：无撤回承诺
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { noRetractionChecked = !noRetractionChecked }
            ) {
                Checkbox(
                    checked = noRetractionChecked,
                    onCheckedChange = { noRetractionChecked = it }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "【无撤回承诺】内容一旦写入外部存储，其物理访问权即脱离 Monica 控制。即便中途取消导出或设备锁定，已流式落盘的外部文件部分在物理上无法撤回，需您自行前往外部存储手动清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("放弃导出")
                }
                Button(
                    onClick = onProceed,
                    enabled = exposureChecked && noRetractionChecked,
                    shape = DatabaseManagementFieldShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.onErrorContainer,
                        contentColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("进入身份复核")
                }
            }
        }
    }
}

@Composable
private fun ExportIdentityGateSection(
    promptTitle: String,
    isBiometricAvailable: Boolean,
    errorMessage: String?,
    onVerify: (password: String) -> Unit,
    onRequestBiometric: () -> Unit,
    onCancel: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader(
                title = promptTitle,
                subtitle = "T23 规定：即使当前库处于解锁状态，明文导出也必须逐次复核身份",
                icon = Icons.Default.Fingerprint
            )

            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (isBiometricAvailable) {
                FilledTonalButton(
                    onClick = onRequestBiometric,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(imageVector = Icons.Default.Fingerprint, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("使用指纹 / 人脸快捷核验")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f))
                    Text(
                        text = "或输入主密码核验",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f))
                }
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("输入主密码") },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null
                        )
                    }
                },
                keyboardOptions = keepassCredentialKeyboardOptions(imeAction = ImeAction.Done),
                shape = DatabaseManagementFieldShape,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("取消")
                }
                Button(
                    onClick = { onVerify(password) },
                    enabled = password.isNotBlank(),
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("核验并授权")
                }
            }
        }
    }
}

@Composable
private fun HorizontalDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}

@Composable
private fun ExportSelectingTargetSection() {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Text("请在系统文件选择器中指定导出位置…", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ExportStreamingSection(
    targetFileName: String,
    currentCount: Int,
    totalCount: Int,
    progressPercent: Float,
    onAbort: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SectionHeader(
                title = "正在流式解密并导出…",
                subtitle = "目标文件：$targetFileName",
                icon = Icons.Default.Upload
            )

            LinearProgressIndicator(
                progress = { progressPercent },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "已流式写入：$currentCount / $totalCount 项",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${(progressPercent * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = "直接写入用户 SAF OutputStream，未在应用内部私有目录/缓存生成任何明文中间文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedButton(
                onClick = onAbort,
                shape = DatabaseManagementFieldShape,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("立即中止导出并截断写入流")
            }
        }
    }
}

@Composable
private fun ExportSuccessSection(
    targetFileName: String,
    exportedCount: Int,
    format: PlaintextExportFormat,
    onDone: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )

            Text(
                text = "明文数据已导出",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "目标文件：$targetFileName", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(text = "导出记录：$exportedCount 项 (${format.name} 格式)", style = MaterialTheme.typography.bodySmall)
                }
            }

            // 事后清理强调卡片
            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "安全清理特别警示",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "该文件包含未经保护的明文凭据。在您完成目标传输或打印后，请立即永久删除该文件，切勿将其长期存留在公用目录或未加密云盘中！",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            Button(
                onClick = onDone,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("完成并关闭")
            }
        }
    }
}

@Composable
private fun ExportAbortedSection(
    wasCausedByLock: Boolean,
    partialWrittenCount: Int,
    guidanceMessage: String,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(48.dp)
            )

            Text(
                text = if (wasCausedByLock) "检测到会话锁定：导出已终止" else "导出已主动中止",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            Text(
                text = guidanceMessage,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            OutlinedCard(
                shape = DatabaseManagementFieldShape,
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "已流式写入的 $partialWrittenCount 条记录已存在于目标文件中，应用端写入流已彻底销毁，不再产生后续写入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }

            Button(
                onClick = onBack,
                shape = DatabaseManagementFieldShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.onErrorContainer,
                    contentColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("返回安全中心")
            }
        }
    }
}

@Composable
private fun ExportFailedSection(
    errorMessage: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )

            Text(
                text = "明文导出失败",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )

            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("返回")
                }
                if (canRetry) {
                    Button(
                        onClick = onRetry,
                        shape = DatabaseManagementFieldShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("重试核验")
                    }
                }
            }
        }
    }
}

// ============================================================================
// 7. Compose 静态预览 (Previews)
// ============================================================================

@Preview(name = "Backup Idle Light", showBackground = true)
@Composable
fun PreviewBackupIdleLight() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultBackupScreen(
            state = ManualBackupUiState.Idle(
                vaultName = "Work_Vault.kdbx",
                hasExternalKeyFile = true,
                keyFileName = "work_token.key",
                entryCount = 89
            )
        )
    }
}

@Preview(name = "Backup Idle Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun PreviewBackupIdleDark() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultBackupScreen(
            state = ManualBackupUiState.Idle(
                vaultName = "Personal_Vault.kdbx",
                hasExternalKeyFile = false,
                keyFileName = null,
                entryCount = 142
            )
        )
    }
}

@Preview(name = "Backup KeyFile Notice Warning", showBackground = true)
@Composable
fun PreviewBackupKeyFileNotice() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultBackupScreen(
            state = ManualBackupUiState.KeyFileNotice(
                vaultName = "Finance_Vault.kdbx",
                keyFileName = "hardware_key.key"
            )
        )
    }
}

@Preview(name = "Backup Exporting Snapshot", showBackground = true)
@Composable
fun PreviewBackupExporting() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultBackupScreen(
            state = ManualBackupUiState.ExportingSnapshot(
                targetFileName = "Backup_20261024.monicabackup",
                progressPercent = 0.72f,
                bytesWritten = 94_000L,
                totalBytes = 131_072L
            )
        )
    }
}

@Preview(name = "Backup Success Checksum", showBackground = true)
@Composable
fun PreviewBackupSuccess() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultBackupScreen(
            state = ManualBackupUiState.Success(
                targetFileName = "Monica_Backup_20261024_1530.monicabackup",
                fileSizeFormatted = "136 KB",
                sha256Checksum = "9e5c4a317bf0ef98a41288cba012fa619f7b189280d908e7acde18920141f021",
                requiresKeyFileOnRestore = true,
                keyFileName = "hardware_key.key"
            )
        )
    }
}

@Preview(name = "Restore Input Credentials", showBackground = true)
@Composable
fun PreviewRestoreInputCredentials() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultRestoreScreen(
            state = ManualRestoreUiState.InputCredentials(
                backupFileName = "Legacy_Backup.monicabackup",
                backupFileSizeFormatted = "240 KB",
                detectedRequiresKeyFile = true,
                passwordInput = "MySecretPass",
                selectedKeyFileName = "yubikey.key"
            )
        )
    }
}

@Preview(name = "Restore Legacy Isolated Notice", showBackground = true)
@Composable
fun PreviewRestoreLegacyNotice() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultRestoreScreen(
            state = ManualRestoreUiState.LegacyEntriesIsolatedNotice(
                backupFileName = "Monica_v1_Backup.monicabackup",
                legacyEntryCount = 42
            )
        )
    }
}

@Preview(name = "Restore Confirm Switch", showBackground = true)
@Composable
fun PreviewRestoreConfirmSwitch() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultRestoreScreen(
            state = ManualRestoreUiState.ConfirmRestore(
                backupFileName = "Cloud_Snapshot.kdbx",
                entryCount = 198,
                containsLegacyIsolatedEntries = true,
                legacyCount = 14,
                willReplaceActiveVault = true
            )
        )
    }
}

@Preview(name = "Plaintext High Risk Warning", showBackground = true)
@Composable
fun PreviewPlaintextHighRiskWarning() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultPlaintextExportScreen(
            state = PlaintextExportUiState.HighRiskWarningReview(
                selectedFormat = PlaintextExportFormat.CSV,
                entryCount = 120
            )
        )
    }
}

@Preview(name = "Plaintext Identity Gate", showBackground = true)
@Composable
fun PreviewPlaintextIdentityGate() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultPlaintextExportScreen(
            state = PlaintextExportUiState.PerActionIdentityGate(
                promptTitle = "明文导出二次身份复核",
                isBiometricAvailable = true
            )
        )
    }
}

@Preview(name = "Plaintext Streaming", showBackground = true)
@Composable
fun PreviewPlaintextStreaming() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultPlaintextExportScreen(
            state = PlaintextExportUiState.Streaming(
                targetFileName = "passwords_all.csv",
                currentCount = 58,
                totalCount = 120,
                progressPercent = 0.48f
            )
        )
    }
}

@Preview(name = "Plaintext Aborted Due To Lock", showBackground = true)
@Composable
fun PreviewPlaintextAbortedDueToLock() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultPlaintextExportScreen(
            state = PlaintextExportUiState.AbortedOrLockTerminated(
                wasCausedByLock = true,
                partialWrittenCount = 58,
                guidanceMessage = "检测到设备发生锁屏或会话超时。为防止敏感信息继续暴露，明文导出流已被强制销毁。中止前已写入目标文件的 58 条记录无法撤回，请立即在文件管理器中手动删除该外部文件！"
            )
        )
    }
}

@Preview(
    name = "Landscape Large Font Overflow Test",
    widthDp = 720,
    heightDp = 360,
    fontScale = 1.4f,
    showBackground = true
)
@Composable
fun PreviewLandscapeLargeFont() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultPlaintextExportScreen(
            state = PlaintextExportUiState.HighRiskWarningReview(
                selectedFormat = PlaintextExportFormat.JSON,
                entryCount = 96
            )
        )
    }
}
