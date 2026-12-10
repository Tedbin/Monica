package takagi.ru.monica.ui.start.kdx07

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.screens.DatabaseManagementFieldShape
import takagi.ru.monica.ui.screens.DatabaseManagementPanelShape
import takagi.ru.monica.ui.theme.MonicaTheme

/**
 * KDX-07-A: 单 KDBX 架构首次开库主流程 UI 状态模型契约与独立静态预览。
 *
 * 核心架构准则：
 * 1. Vault-First：冷启动直达首次开库页，不要求先预设应用主密码；
 * 2. 内存会话凭据：密码与密钥文件字节仅驻留于主进程内存活动会话中，锁屏/换库/重启即刻清空，严禁进入 SavedState 或日志；
 * 3. 独立权限修复：reauthorizeExternalSource 仅重新请求持久化 SAF 权限，绝不依赖已存密码；
 * 4. 单库软隔离：隐藏多库聚合、多存储目标以及 Bitwarden/MDBX/附近同步入口；
 * 5. 旧数据隔离：旧 Monica 本地数据不自动升级或恢复为活动库。
 */

enum class StartSourceAccess {
    AVAILABLE,
    PERMISSION_LOST,
    UNAVAILABLE
}

enum class StartFailureType {
    INVALID_CREDENTIAL,
    CORRUPTED_SOURCE,
    SOURCE_UNAVAILABLE,
    KEY_FILE_UNAVAILABLE,
    LIFECYCLE_UNAVAILABLE,
    LOCKED,
    CONCURRENT_LOCK,
    GENERIC
}

data class StartDatabaseItem(
    val databaseId: Long,
    val name: String,
    val readOnly: Boolean,
    val requiresKeyFile: Boolean,
    val sourceAccess: StartSourceAccess = StartSourceAccess.AVAILABLE,
    val uriDisplay: String? = null,
)

data class PickedKeyFileInfo(
    val displayName: String,
    val uri: String,
)

data class StartCredentialDraft(
    val password: String = "",
    val passwordVisible: Boolean = false,
    val pickedKeyFile: PickedKeyFileInfo? = null,
) {
    fun isUnlockEnabled(database: StartDatabaseItem): Boolean {
        if (database.sourceAccess != StartSourceAccess.AVAILABLE) return false
        return password.isNotEmpty() || pickedKeyFile != null || database.requiresKeyFile
    }

    fun clearSecret(): StartCredentialDraft = copy(password = "", passwordVisible = false)

    override fun toString(): String {
        return "StartCredentialDraft(password=[PROTECTED], pickedKeyFile=${pickedKeyFile?.displayName})"
    }
}

sealed interface ActiveVaultStartUiState {
    data object NoVault : ActiveVaultStartUiState

    data class Ready(
        val database: StartDatabaseItem,
        val databases: List<StartDatabaseItem>,
        val draft: StartCredentialDraft,
        val showSwitchDialog: Boolean = false,
        val switchConfirmTarget: StartDatabaseItem? = null,
    ) : ActiveVaultStartUiState

    data class Opening(
        val database: StartDatabaseItem,
        val phaseMessage: String = "正在校验凭据并解码 KDBX…",
    ) : ActiveVaultStartUiState

    data class OpenFailed(
        val database: StartDatabaseItem,
        val failureType: StartFailureType,
        val failureMessage: String,
        val databases: List<StartDatabaseItem>,
        val draft: StartCredentialDraft,
    ) : ActiveVaultStartUiState

    data class Unavailable(
        val database: StartDatabaseItem,
        val sourceAccess: StartSourceAccess,
        val databases: List<StartDatabaseItem>,
    ) : ActiveVaultStartUiState

    data class SwitchVaultConfirm(
        val currentDatabase: StartDatabaseItem,
        val targetDatabase: StartDatabaseItem,
        val databases: List<StartDatabaseItem>,
    ) : ActiveVaultStartUiState

    data class Opened(val database: StartDatabaseItem) : ActiveVaultStartUiState
}

@Composable
fun ActiveVaultStartContent(
    state: ActiveVaultStartUiState,
    onOpenExisting: () -> Unit = {},
    onCreateNew: () -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onPasswordVisibleToggle: () -> Unit = {},
    onPickKeyFile: () -> Unit = {},
    onClearKeyFile: () -> Unit = {},
    onUnlock: () -> Unit = {},
    onCancelOpen: () -> Unit = {},
    onDismissFailure: () -> Unit = {},
    onSwitchRequest: () -> Unit = {},
    onSelectSwitchTarget: (StartDatabaseItem) -> Unit = {},
    onConfirmSwitchVault: (StartDatabaseItem) -> Unit = {},
    onDismissSwitchDialog: () -> Unit = {},
    onReselectFile: () -> Unit = {},
    onUseAppPassword: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (state is ActiveVaultStartUiState.Opening) {
        BackHandler(enabled = true) { onCancelOpen() }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .widthIn(max = 440.dp)
                    .padding(vertical = 24.dp)
                    .wrapContentHeight(),
                shape = DatabaseManagementPanelShape,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BrandHeader()
                    Spacer(Modifier.height(18.dp))

                    when (state) {
                        ActiveVaultStartUiState.NoVault -> {
                            NoVaultCardBody(
                                onOpenExisting = onOpenExisting,
                                onCreateNew = onCreateNew,
                            )
                        }
                        is ActiveVaultStartUiState.Ready -> {
                            ReadyCardBody(
                                database = state.database,
                                databases = state.databases,
                                draft = state.draft,
                                onPasswordChange = onPasswordChange,
                                onPasswordVisibleToggle = onPasswordVisibleToggle,
                                onPickKeyFile = onPickKeyFile,
                                onClearKeyFile = onClearKeyFile,
                                onUnlock = onUnlock,
                                onSwitch = onSwitchRequest,
                                onOpenExisting = onOpenExisting,
                                onCreateNew = onCreateNew,
                            )
                        }
                        is ActiveVaultStartUiState.Opening -> {
                            OpeningCardBody(
                                database = state.database,
                                phaseMessage = state.phaseMessage,
                                onCancel = onCancelOpen,
                            )
                        }
                        is ActiveVaultStartUiState.OpenFailed -> {
                            OpenFailedCardBody(
                                database = state.database,
                                failureType = state.failureType,
                                failureMessage = state.failureMessage,
                                databases = state.databases,
                                draft = state.draft,
                                onPasswordChange = onPasswordChange,
                                onPasswordVisibleToggle = onPasswordVisibleToggle,
                                onPickKeyFile = onPickKeyFile,
                                onClearKeyFile = onClearKeyFile,
                                onUnlock = onUnlock,
                                onDismissFailure = onDismissFailure,
                                onSwitch = onSwitchRequest,
                                onOpenExisting = onOpenExisting,
                            )
                        }
                        is ActiveVaultStartUiState.Unavailable -> {
                            UnavailableCardBody(
                                database = state.database,
                                sourceAccess = state.sourceAccess,
                                databases = state.databases,
                                onReselectFile = onReselectFile,
                                onOpenExisting = onOpenExisting,
                                onSwitch = onSwitchRequest,
                            )
                        }
                        is ActiveVaultStartUiState.SwitchVaultConfirm -> {
                            ReadyCardBody(
                                database = state.currentDatabase,
                                databases = state.databases,
                                draft = StartCredentialDraft(),
                                onPasswordChange = {},
                                onPasswordVisibleToggle = {},
                                onPickKeyFile = {},
                                onClearKeyFile = {},
                                onUnlock = {},
                                onSwitch = onSwitchRequest,
                                onOpenExisting = onOpenExisting,
                                onCreateNew = onCreateNew,
                            )
                        }
                        is ActiveVaultStartUiState.Opened -> {
                            OpeningCardBody(
                                database = state.database,
                                phaseMessage = "正在进入保险库…",
                                onCancel = null,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    TextButton(
                        onClick = onUseAppPassword,
                        modifier = Modifier.semantics { role = Role.Button },
                    ) {
                        Text(
                            text = "使用应用主密码（旧数据恢复）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (state is ActiveVaultStartUiState.Ready && state.showSwitchDialog) {
        SwitchVaultSelectDialog(
            currentDatabaseId = state.database.databaseId,
            databases = state.databases,
            onDismiss = onDismissSwitchDialog,
            onSelect = onSelectSwitchTarget,
        )
    }

    if (state is ActiveVaultStartUiState.Ready && state.switchConfirmTarget != null) {
        SwitchVaultConfirmDialog(
            currentDatabase = state.database,
            targetDatabase = state.switchConfirmTarget,
            onConfirm = { onConfirmSwitchVault(state.switchConfirmTarget) },
            onDismiss = onDismissSwitchDialog,
        )
    }

    if (state is ActiveVaultStartUiState.SwitchVaultConfirm) {
        SwitchVaultConfirmDialog(
            currentDatabase = state.currentDatabase,
            targetDatabase = state.targetDatabase,
            onConfirm = { onConfirmSwitchVault(state.targetDatabase) },
            onDismiss = onDismissSwitchDialog,
        )
    }
}

@Composable
private fun BrandHeader() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics { heading() },
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Monica",
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "KeePass 保险库直连",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NoVaultCardBody(
    onOpenExisting: () -> Unit,
    onCreateNew: () -> Unit,
) {
    Text(
        text = "尚未打开任何 KDBX 数据库",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = "Monica 采用 Vault-First 架构，您的 KDBX 数据库即是唯一持久化保险库。无需预设应用主密码，随时打开现有文件或创建新数据库。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    Spacer(Modifier.height(24.dp))

    Button(
        onClick = onOpenExisting,
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
    ) {
        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("打开现有 KDBX 文件")
    }

    Spacer(Modifier.height(10.dp))

    OutlinedButton(
        onClick = onCreateNew,
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("创建新 KDBX 数据库")
    }
}

@Composable
private fun ReadyCardBody(
    database: StartDatabaseItem,
    databases: List<StartDatabaseItem>,
    draft: StartCredentialDraft,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleToggle: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onUnlock: () -> Unit,
    onSwitch: () -> Unit,
    onOpenExisting: () -> Unit,
    onCreateNew: () -> Unit,
) {
    DatabaseHeaderBadge(database = database)
    Spacer(Modifier.height(12.dp))

    if (database.readOnly) {
        ReadOnlyWarningBanner()
        Spacer(Modifier.height(12.dp))
    }

    CredentialInputFields(
        database = database,
        draft = draft,
        onPasswordChange = onPasswordChange,
        onPasswordVisibleToggle = onPasswordVisibleToggle,
        onPickKeyFile = onPickKeyFile,
        onClearKeyFile = onClearKeyFile,
        onUnlock = onUnlock,
    )

    Spacer(Modifier.height(16.dp))

    Button(
        onClick = onUnlock,
        enabled = draft.isUnlockEnabled(database),
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("解锁保险库")
    }

    Spacer(Modifier.height(8.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (databases.size > 1) {
            TextButton(onClick = onSwitch) {
                Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("切换数据库")
            }
        } else {
            TextButton(onClick = onOpenExisting) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("打开其他文件")
            }
        }

        TextButton(onClick = onCreateNew) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("新建数据库")
        }
    }
}

@Composable
private fun OpeningCardBody(
    database: StartDatabaseItem,
    phaseMessage: String,
    onCancel: (() -> Unit)?,
) {
    DatabaseHeaderBadge(database = database)
    Spacer(Modifier.height(28.dp))

    CircularProgressIndicator(
        modifier = Modifier
            .size(48.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        strokeWidth = 4.dp,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(16.dp))

    Text(
        text = phaseMessage,
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
    )
    Text(
        text = "正在安全校验密钥并建立内存会话，未写入任何持久密码",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 4.dp),
    )

    if (onCancel != null) {
        Spacer(Modifier.height(24.dp))
        OutlinedButton(
            onClick = onCancel,
            shape = DatabaseManagementFieldShape,
        ) {
            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("取消开库")
        }
    }
}

@Composable
private fun OpenFailedCardBody(
    database: StartDatabaseItem,
    failureType: StartFailureType,
    failureMessage: String,
    databases: List<StartDatabaseItem>,
    draft: StartCredentialDraft,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleToggle: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onUnlock: () -> Unit,
    onDismissFailure: () -> Unit,
    onSwitch: () -> Unit,
    onOpenExisting: () -> Unit,
) {
    DatabaseHeaderBadge(database = database)
    Spacer(Modifier.height(12.dp))

    FailureBanner(
        failureType = failureType,
        failureMessage = failureMessage,
    )
    Spacer(Modifier.height(12.dp))

    CredentialInputFields(
        database = database,
        draft = draft,
        onPasswordChange = onPasswordChange,
        onPasswordVisibleToggle = onPasswordVisibleToggle,
        onPickKeyFile = onPickKeyFile,
        onClearKeyFile = onClearKeyFile,
        onUnlock = onUnlock,
    )

    Spacer(Modifier.height(16.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onDismissFailure,
            modifier = Modifier.weight(1f),
            shape = DatabaseManagementFieldShape,
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("重试")
        }

        Button(
            onClick = onUnlock,
            enabled = draft.isUnlockEnabled(database),
            modifier = Modifier.weight(1f),
            shape = DatabaseManagementFieldShape,
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("重新解锁")
        }
    }

    Spacer(Modifier.height(8.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (databases.size > 1) {
            TextButton(onClick = onSwitch) {
                Text("切换其他库")
            }
        } else {
            TextButton(onClick = onOpenExisting) {
                Text("打开其他文件")
            }
        }
    }
}

@Composable
private fun UnavailableCardBody(
    database: StartDatabaseItem,
    sourceAccess: StartSourceAccess,
    databases: List<StartDatabaseItem>,
    onReselectFile: () -> Unit,
    onOpenExisting: () -> Unit,
    onSwitch: () -> Unit,
) {
    DatabaseHeaderBadge(database = database)
    Spacer(Modifier.height(14.dp))

    val isPermissionLost = sourceAccess == StartSourceAccess.PERMISSION_LOST
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isPermissionLost) "外部文件读取授权已失效" else "数据库文件不可用",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isPermissionLost) {
                    "Android 系统已收回对外部 SAF 文件的持久访问权限。点击下方按钮重新在系统文件选择器中选中此文件即可恢复读取权限，无需重新输入密码。"
                } else {
                    "物理文件可能已被移动、重命名或从存储中移除。请核实文件路径，或重新选择该文件。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }

    Spacer(Modifier.height(16.dp))

    if (isPermissionLost) {
        Button(
            onClick = onReselectFile,
            modifier = Modifier.fillMaxWidth(),
            shape = DatabaseManagementFieldShape,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("重新选择文件以恢复授权")
        }
        Spacer(Modifier.height(8.dp))
    }

    OutlinedButton(
        onClick = onOpenExisting,
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
    ) {
        Text("打开其他可用文件")
    }

    if (databases.size > 1) {
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = onSwitch) {
            Text("切换已登记的其他数据库")
        }
    }
}

@Composable
private fun DatabaseHeaderBadge(database: StartDatabaseItem) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = database.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    database.uriDisplay?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            StatusPill(
                isReadOnly = database.readOnly,
                sourceAccess = database.sourceAccess,
            )
        }
    }
}

@Composable
private fun StatusPill(
    isReadOnly: Boolean,
    sourceAccess: StartSourceAccess,
) {
    val (label, bg, fg) = when {
        sourceAccess == StartSourceAccess.PERMISSION_LOST ->
            Triple("权限失效", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        sourceAccess == StartSourceAccess.UNAVAILABLE ->
            Triple("文件不可用", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        isReadOnly ->
            Triple("只读来源", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        else ->
            Triple("可读写", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    }

    Surface(
        shape = CircleShape,
        color = bg,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ReadOnlyWarningBanner() {
    Surface(
        shape = DatabaseManagementFieldShape,
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .size(16.dp)
                    .padding(top = 2.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "外部只读来源保护：您可以正常查询、搜索与自动填充，但应用将严格禁用新增、编辑、删除与持久保存，杜绝制造假保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun FailureBanner(
    failureType: StartFailureType,
    failureMessage: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .size(20.dp)
                    .padding(top = 2.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = when (failureType) {
                        StartFailureType.INVALID_CREDENTIAL -> "凭据验证失败"
                        StartFailureType.CORRUPTED_SOURCE -> "数据库文件损坏"
                        StartFailureType.SOURCE_UNAVAILABLE -> "存储源无法访问"
                        StartFailureType.KEY_FILE_UNAVAILABLE -> "密钥文件无法读取"
                        StartFailureType.LIFECYCLE_UNAVAILABLE -> "安全运行时未就绪"
                        StartFailureType.LOCKED -> "保险库已锁定"
                        StartFailureType.CONCURRENT_LOCK -> "并发锁定冲突"
                        StartFailureType.GENERIC -> "开库失败"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = failureMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

@Composable
private fun CredentialInputFields(
    database: StartDatabaseItem,
    draft: StartCredentialDraft,
    onPasswordChange: (String) -> Unit,
    onPasswordVisibleToggle: () -> Unit,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
    onUnlock: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = draft.password,
            onValueChange = onPasswordChange,
            label = { Text("数据库密码") },
            placeholder = { Text("输入主密码") },
            modifier = Modifier.fillMaxWidth(),
            shape = DatabaseManagementFieldShape,
            singleLine = true,
            visualTransformation = if (draft.passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (draft.isUnlockEnabled(database)) onUnlock() }
            ),
            trailingIcon = {
                IconButton(
                    onClick = onPasswordVisibleToggle,
                    modifier = Modifier.semantics { role = Role.Button }
                ) {
                    Icon(
                        imageVector = if (draft.passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (draft.passwordVisible) "隐藏密码" else "显示密码",
                    )
                }
            },
        )

        Spacer(Modifier.height(10.dp))

        KeyFileSelectorCard(
            pickedKeyFile = draft.pickedKeyFile,
            requiresKeyFile = database.requiresKeyFile,
            onPickKeyFile = onPickKeyFile,
            onClearKeyFile = onClearKeyFile,
        )
    }
}

@Composable
private fun KeyFileSelectorCard(
    pickedKeyFile: PickedKeyFileInfo?,
    requiresKeyFile: Boolean,
    onPickKeyFile: () -> Unit,
    onClearKeyFile: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = DatabaseManagementFieldShape,
        border = BorderStroke(
            width = 1.dp,
            color = if (pickedKeyFile != null || requiresKeyFile) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (pickedKeyFile != null) Icons.Default.Key else Icons.Default.KeyOff,
                    contentDescription = null,
                    tint = if (pickedKeyFile != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = when {
                            pickedKeyFile != null -> pickedKeyFile.displayName
                            requiresKeyFile -> "使用已记住的外部密钥文件授权"
                            else -> "外部密钥文件（可选）"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (pickedKeyFile != null) "外部 SAF 实时流式读取，无私有副本" else "可与主密码复合使用",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row {
                TextButton(onClick = onPickKeyFile) {
                    Text(if (pickedKeyFile != null) "更改" else "选择")
                }
                if (pickedKeyFile != null) {
                    IconButton(onClick = onClearKeyFile) {
                        Icon(Icons.Default.Close, contentDescription = "清除密钥文件", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchVaultSelectDialog(
    currentDatabaseId: Long,
    databases: List<StartDatabaseItem>,
    onDismiss: () -> Unit,
    onSelect: (StartDatabaseItem) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "选择数据库",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "切换数据库将先锁定当前活动会话并清空已输入凭据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                databases.forEachIndexed { index, item ->
                    val isCurrent = item.databaseId == currentDatabaseId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = DatabaseManagementFieldShape,
                        color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        onClick = { onSelect(item) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    text = if (item.readOnly) "只读来源" else "可读写",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "当前选定",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun SwitchVaultConfirmDialog(
    currentDatabase: StartDatabaseItem,
    targetDatabase: StartDatabaseItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(28.dp),
            )
        },
        title = {
            Text(
                text = "确认切换数据库？",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
        },
        text = {
            Column {
                Text(
                    text = "切换至「${targetDatabase.name}」将立即执行以下安全操作：",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "1. 立即锁定当前库「${currentDatabase.name}」；\n" +
                        "2. 彻底清空内存中的当前活动会话与临时凭据；\n" +
                        "3. 任何未提交的临时草稿将被安全丢弃；\n" +
                        "4. 您需要为新库重新显式提供主密码或密钥文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text("确认切换并锁定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

// ======================== PREVIEWS ========================

private val MockDatabaseWritable = StartDatabaseItem(
    databaseId = 1L,
    name = "Personal.kdbx",
    readOnly = false,
    requiresKeyFile = false,
    sourceAccess = StartSourceAccess.AVAILABLE,
    uriDisplay = "content://.../Personal.kdbx",
)

private val MockDatabaseReadOnly = StartDatabaseItem(
    databaseId = 2L,
    name = "Archive-2026.kdbx",
    readOnly = true,
    requiresKeyFile = false,
    sourceAccess = StartSourceAccess.AVAILABLE,
    uriDisplay = "content://.../Archive-2026.kdbx",
)

private val MockDatabasePermissionLost = StartDatabaseItem(
    databaseId = 3L,
    name = "Work-Vault.kdbx",
    readOnly = false,
    requiresKeyFile = true,
    sourceAccess = StartSourceAccess.PERMISSION_LOST,
    uriDisplay = "content://.../Work-Vault.kdbx",
)

private val MockDatabasesList = listOf(MockDatabaseWritable, MockDatabaseReadOnly, MockDatabasePermissionLost)

@Preview(name = "01. 无库首次启动 - 浅色", showBackground = true)
@Composable
fun PreviewNoVaultLight() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.NoVault,
        )
    }
}

@Preview(name = "02. 无库首次启动 - 深色", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun PreviewNoVaultDark() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.NoVault,
        )
    }
}

@Preview(name = "03. 准备解锁 - 可写库", showBackground = true)
@Composable
fun PreviewReadyWritable() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Ready(
                database = MockDatabaseWritable,
                databases = MockDatabasesList,
                draft = StartCredentialDraft(password = "MasterPassword123"),
            ),
        )
    }
}

@Preview(name = "04. 准备解锁 - 只读库与外部密钥文件", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun PreviewReadyReadOnlyWithKeyFile() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Ready(
                database = MockDatabaseReadOnly,
                databases = MockDatabasesList,
                draft = StartCredentialDraft(
                    password = "",
                    pickedKeyFile = PickedKeyFileInfo("my-yubikey.key", "content://.../my-yubikey.key"),
                ),
            ),
        )
    }
}

@Preview(name = "05. 开库中 - 进度展示与取消按钮", showBackground = true)
@Composable
fun PreviewOpeningWithCancel() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Opening(
                database = MockDatabaseWritable,
                phaseMessage = "正在安全校验密钥并解码 KDBX…",
            ),
        )
    }
}

@Preview(name = "06. 开库失败 - 密码或密钥文件错误", showBackground = true)
@Composable
fun PreviewOpenFailedInvalidCredential() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.OpenFailed(
                database = MockDatabaseWritable,
                failureType = StartFailureType.INVALID_CREDENTIAL,
                failureMessage = "密码或密钥文件不正确。请仔细检查大写锁定或选择正确的密钥文件。",
                databases = MockDatabasesList,
                draft = StartCredentialDraft(),
            ),
        )
    }
}

@Preview(name = "07. 开库失败 - 文件损坏", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
fun PreviewOpenFailedCorrupted() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.OpenFailed(
                database = MockDatabaseWritable,
                failureType = StartFailureType.CORRUPTED_SOURCE,
                failureMessage = "该文件并非可识别的 KDBX 数据库格式，或文件头部签名损坏。",
                databases = MockDatabasesList,
                draft = StartCredentialDraft(),
            ),
        )
    }
}

@Preview(name = "08. 外部文件失权 - 独立权限修复", showBackground = true)
@Composable
fun PreviewUnavailablePermissionLost() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Unavailable(
                database = MockDatabasePermissionLost,
                sourceAccess = StartSourceAccess.PERMISSION_LOST,
                databases = MockDatabasesList,
            ),
        )
    }
}

@Preview(name = "09. 换库二次确认弹窗", showBackground = true)
@Composable
fun PreviewSwitchVaultConfirm() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.SwitchVaultConfirm(
                currentDatabase = MockDatabaseWritable,
                targetDatabase = MockDatabaseReadOnly,
                databases = MockDatabasesList,
            ),
        )
    }
}

@Preview(name = "10. 小屏横屏适配 (720x360dp)", widthDp = 720, heightDp = 360, showBackground = true)
@Composable
fun PreviewSmallLandscape() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Ready(
                database = MockDatabaseWritable,
                databases = MockDatabasesList,
                draft = StartCredentialDraft(password = "ComplexPassword!99"),
            ),
        )
    }
}

@Preview(name = "11. 大字体缩放适配 (FontScale 1.5x)", fontScale = 1.5f, showBackground = true)
@Composable
fun PreviewLargeFontScale() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultStartContent(
            state = ActiveVaultStartUiState.Ready(
                database = MockDatabaseReadOnly,
                databases = MockDatabasesList,
                draft = StartCredentialDraft(password = "P@ssw0rd"),
            ),
        )
    }
}
