package takagi.ru.monica.ui.settings.kdx16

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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SyncProblem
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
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

/**
 * 凭据变更与恢复告知界面的 UI 状态模型契约 (KDX-16-UI)。
 * 严格映射 KDX-03-B 验证的状态机与单 KDBX 架构规范：
 * - 涵盖 11 种核心/异常状态；
 * - 明确区分提交前可安全中止与提交后不可回滚；
 * - 严禁在状态中携带明文机密或持久草稿。
 */
sealed interface CredentialChangeUiState {
    /** 1. 初始未操作或闲置状态 */
    data class Idle(
        val vaultName: String,
        val currentCompositeType: CompositeType,
        val lastChangedTimestamp: Long? = null,
        val isReadOnly: Boolean = false
    ) : CredentialChangeUiState

    /** 2. 准备阶段：正在校验活动会话租约与文件可写性 */
    data class Preparing(val vaultName: String) : CredentialChangeUiState

    /** 3. 旧凭据身份复核：防范非本人操作的门禁 */
    data class VerifyOldCredentials(
        val vaultName: String,
        val errorMessage: String? = null
    ) : CredentialChangeUiState

    /** 4. 新凭据输入阶段 */
    data class InputNewCredentials(
        val vaultName: String,
        val hasCurrentKeyFile: Boolean,
        val currentKeyFileName: String? = null,
        val formDraft: CredentialFormDraft = CredentialFormDraft()
    ) : CredentialChangeUiState

    /** 5. 双重验证与风险告知审查阶段 */
    data class RiskReview(
        val vaultName: String,
        val formDraft: CredentialFormDraft,
        val confirmedRisk: Boolean = false
    ) : CredentialChangeUiState

    /** 6. 提交原子写入中：严格禁止取消以防破坏事务 */
    data class Committing(
        val vaultName: String,
        val phase: CommitPhase
    ) : CredentialChangeUiState

    /** 7. 落盘持久化成功 */
    data class Success(
        val vaultName: String,
        val newCompositeType: CompositeType
    ) : CredentialChangeUiState

    /** 8. 提交前失败或取消：原库完好无损 */
    data class PreCommitFailed(
        val vaultName: String,
        val reason: String,
        val canRetry: Boolean = true
    ) : CredentialChangeUiState

    /** 9. 提交后外部系统失败：源文件已变更，不可回滚，引导重构状态/重新解锁 */
    data class PostCommitExternalFailed(
        val vaultName: String,
        val durableRevision: String,
        val recoveryGuidance: String
    ) : CredentialChangeUiState

    /** 10. 只读外部库拒绝：明确禁止变更 */
    data class ReadOnlyRejected(
        val vaultName: String,
        val sourceUri: String
    ) : CredentialChangeUiState

    /** 11. 并发源修订冲突阻断：检测到外部变更，中止以防覆盖 */
    data class ConcurrentRevisionConflict(
        val vaultName: String,
        val currentDiskRevision: String
    ) : CredentialChangeUiState
}

/** 复合凭据类型 */
enum class CompositeType {
    PASSWORD_ONLY,
    KEYFILE_ONLY,
    PASSWORD_AND_KEYFILE
}

/** 密钥文件操作模式 */
enum class KeyFileOption {
    KEEP_CURRENT, // 保持当前密钥文件
    REMOVE,       // 不使用密钥文件
    REPLACE,      // 更换密钥文件
    ADD           // 绑定新密钥文件
}

/** 原子提交内部阶段 */
enum class CommitPhase {
    ENCODING_CANDIDATE,     // 正在编码候选 KDBX
    VERIFYING_CREDENTIALS,  // 正在使用新凭据重新校验解码候选文件
    ATOMIC_REPLACE_FSYNC,   // 正在将候选文件原子替换至源文件并执行 fsync
    FINALIZING_REGISTRATION // 正在更新活动会话登记与回放内存索引
}

/**
 * 纯内存临时表单草稿（不持久化，退出清空）
 */
data class CredentialFormDraft(
    val newPassword: String = "",
    val confirmPassword: String = "",
    val keyFileOption: KeyFileOption = KeyFileOption.KEEP_CURRENT,
    val selectedKeyFileName: String? = null,
    val isPasswordVisible: Boolean = false,
    /** Whether the live database currently has a key file attached. */
    val hasCurrentKeyFile: Boolean = true,
) {
    val isPasswordMatch: Boolean
        get() = newPassword == confirmPassword

    val isKeyFileAvailable: Boolean
        get() = when (keyFileOption) {
            KeyFileOption.KEEP_CURRENT -> hasCurrentKeyFile
            KeyFileOption.REMOVE -> false
            KeyFileOption.REPLACE, KeyFileOption.ADD -> !selectedKeyFileName.isNullOrBlank()
        }

    val isValid: Boolean
        get() = isPasswordMatch && (newPassword.isNotBlank() || isKeyFileAvailable)

    val effectiveCompositeType: CompositeType
        get() = when {
            newPassword.isNotBlank() && isKeyFileAvailable -> CompositeType.PASSWORD_AND_KEYFILE
            newPassword.isNotBlank() -> CompositeType.PASSWORD_ONLY
            isKeyFileAvailable -> CompositeType.KEYFILE_ONLY
            else -> CompositeType.PASSWORD_ONLY
        }
}

// -----------------------------------------------------------------------------
// 表现层容器组件 (Full Screen & Dialog)
// -----------------------------------------------------------------------------

/**
 * 全屏凭据变更与恢复告知页面 (推荐主形态，防小屏/横屏挤出与键盘遮挡)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveVaultCredentialChangeScreen(
    state: CredentialChangeUiState,
    onBackClick: () -> Unit = {},
    onVerifyOldPassword: (String) -> Unit = {},
    onFormDraftChange: (CredentialFormDraft) -> Unit = {},
    onPickKeyFileClick: () -> Unit = {},
    onProceedToRiskReview: () -> Unit = {},
    onConfirmRiskChange: (Boolean) -> Unit = {},
    onCommitExecute: () -> Unit = {},
    onRetryClick: () -> Unit = {},
    onRecoveryActionClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 正在原子写入时禁止任何形式的返回退出，严格保护写事务与状态一致性
    val isCommitting = state is CredentialChangeUiState.Committing
    BackHandler(enabled = isCommitting) {
        // 故意拦截：原子提交期间不可返回
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.keepass_database_change_master_key),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBackClick,
                        enabled = !isCommitting
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state) {
                is CredentialChangeUiState.Idle -> {
                    IdleSection(
                        state = state,
                        onStartChange = onProceedToRiskReview
                    )
                }

                is CredentialChangeUiState.Preparing -> {
                    PreparingSection(state = state)
                }

                is CredentialChangeUiState.VerifyOldCredentials -> {
                    VerifyOldCredentialsSection(
                        state = state,
                        onConfirm = onVerifyOldPassword,
                        onCancel = onBackClick
                    )
                }

                is CredentialChangeUiState.InputNewCredentials -> {
                    InputNewCredentialsSection(
                        state = state,
                        onDraftChange = onFormDraftChange,
                        onPickKeyFile = onPickKeyFileClick,
                        onNext = onProceedToRiskReview,
                        onCancel = onBackClick
                    )
                }

                is CredentialChangeUiState.RiskReview -> {
                    RiskReviewSection(
                        state = state,
                        onConfirmToggled = onConfirmRiskChange,
                        onCommit = onCommitExecute,
                        onBack = onBackClick
                    )
                }

                is CredentialChangeUiState.Committing -> {
                    CommittingSection(state = state)
                }

                is CredentialChangeUiState.Success -> {
                    SuccessSection(
                        state = state,
                        onFinish = onBackClick
                    )
                }

                is CredentialChangeUiState.PreCommitFailed -> {
                    PreCommitFailedSection(
                        state = state,
                        onRetry = onRetryClick,
                        onCancel = onBackClick
                    )
                }

                is CredentialChangeUiState.PostCommitExternalFailed -> {
                    PostCommitExternalFailedSection(
                        state = state,
                        onRecoveryAction = onRecoveryActionClick
                    )
                }

                is CredentialChangeUiState.ReadOnlyRejected -> {
                    ReadOnlyRejectedSection(
                        state = state,
                        onBack = onBackClick
                    )
                }

                is CredentialChangeUiState.ConcurrentRevisionConflict -> {
                    ConcurrentConflictSection(
                        state = state,
                        onReload = onRetryClick,
                        onBack = onBackClick
                    )
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 各状态独立子视图组件
// -----------------------------------------------------------------------------

/** 初始闲置状态卡片 */
@Composable
private fun IdleSection(
    state: CredentialChangeUiState.Idle,
    onStartChange: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = state.vaultName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "当前凭据类型：" + when (state.currentCompositeType) {
                    CompositeType.PASSWORD_ONLY -> "仅密码"
                    CompositeType.KEYFILE_ONLY -> "仅密钥文件"
                    CompositeType.PASSWORD_AND_KEYFILE -> "密码 + 密钥文件"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.isReadOnly) {
                Surface(
                    shape = DatabaseManagementFieldShape,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "当前保险库处于只读状态，不可更改主凭据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            Button(
                onClick = onStartChange,
                enabled = !state.isReadOnly,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Key, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.keepass_database_change_master_key))
            }
        }
    }
}

/** 准备与校验中 */
@Composable
private fun PreparingSection(state: CredentialChangeUiState.Preparing) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(strokeWidth = 3.dp)
            Text(
                text = "正在准备变更会话并校验库可写性…",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** 旧凭据身份复核门禁 */
@Composable
private fun VerifyOldCredentialsSection(
    state: CredentialChangeUiState.VerifyOldCredentials,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit
) {
    var oldPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "验证当前主密码",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "为保障安全，请先输入当前保险库主密码以核验身份。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            state.errorMessage?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            OutlinedTextField(
                value = oldPassword,
                onValueChange = { oldPassword = it },
                label = { Text("当前主密码") },
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
                        )
                    }
                },
                keyboardOptions = keepassCredentialKeyboardOptions(imeAction = ImeAction.Done)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = { onConfirm(oldPassword) },
                    enabled = oldPassword.isNotBlank(),
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("核验身份")
                }
            }
        }
    }
}

/** 输入新凭据核心表单 */
@Composable
private fun InputNewCredentialsSection(
    state: CredentialChangeUiState.InputNewCredentials,
    onDraftChange: (CredentialFormDraft) -> Unit,
    onPickKeyFile: () -> Unit,
    onNext: () -> Unit,
    onCancel: () -> Unit
) {
    val draft = state.formDraft

    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "设定新主凭据",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )

            // 1. 新密码输入
            OutlinedTextField(
                value = draft.newPassword,
                onValueChange = { onDraftChange(draft.copy(newPassword = it)) },
                label = { Text(stringResource(R.string.keepass_database_new_master_password)) },
                placeholder = { Text("留空表示不设置密码（仅密钥文件）") },
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (draft.isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { onDraftChange(draft.copy(isPasswordVisible = !draft.isPasswordVisible)) }) {
                        Icon(
                            if (draft.isPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (draft.isPasswordVisible) "隐藏密码" else "显示密码"
                        )
                    }
                },
                keyboardOptions = keepassCredentialKeyboardOptions(imeAction = ImeAction.Next)
            )

            // 2. 确认密码输入
            if (draft.newPassword.isNotEmpty()) {
                OutlinedTextField(
                    value = draft.confirmPassword,
                    onValueChange = { onDraftChange(draft.copy(confirmPassword = it)) },
                    label = { Text(stringResource(R.string.confirm_password)) },
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    isError = draft.confirmPassword.isNotEmpty() && !draft.isPasswordMatch,
                    supportingText = {
                        if (draft.confirmPassword.isNotEmpty() && !draft.isPasswordMatch) {
                            Text("两次输入的密码不一致", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    keyboardOptions = keepassCredentialKeyboardOptions(imeAction = ImeAction.Done)
                )
            }

            // 3. 密钥文件模式选项组
            Text(
                text = stringResource(R.string.keepass_database_key_file_mode),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.hasCurrentKeyFile) {
                    KeyFileOptionRow(
                        selected = draft.keyFileOption == KeyFileOption.KEEP_CURRENT,
                        title = stringResource(R.string.keepass_database_keep_current_key_file),
                        subtitle = "保留正在生效的密钥文件 (${state.currentKeyFileName ?: "已绑定"})",
                        onClick = { onDraftChange(draft.copy(keyFileOption = KeyFileOption.KEEP_CURRENT)) }
                    )
                }

                if (!state.hasCurrentKeyFile) {
                    Text(
                        text = "当前未绑定密钥文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    KeyFileOptionRow(
                        selected = draft.keyFileOption == KeyFileOption.REMOVE,
                        title = stringResource(R.string.keepass_database_no_key_file),
                        subtitle = "移除密钥文件绑定（仅使用主密码）",
                        enabled = draft.newPassword.isNotBlank(), // 移除密钥文件时必须有密码
                        onClick = { onDraftChange(draft.copy(keyFileOption = KeyFileOption.REMOVE)) }
                    )
                }

                KeyFileOptionRow(
                    selected = draft.keyFileOption == KeyFileOption.REPLACE || draft.keyFileOption == KeyFileOption.ADD,
                    title = if (state.hasCurrentKeyFile) "更换密钥文件…" else "绑定新密钥文件…",
                    subtitle = "通过系统文件选择器选择外部密钥文件",
                    onClick = {
                        val nextOption = if (state.hasCurrentKeyFile) KeyFileOption.REPLACE else KeyFileOption.ADD
                        onDraftChange(draft.copy(keyFileOption = nextOption))
                        onPickKeyFile()
                    }
                )
            }

            // 选中的外部密钥文件展示
            AnimatedVisibility(
                visible = draft.keyFileOption == KeyFileOption.REPLACE || draft.keyFileOption == KeyFileOption.ADD
            ) {
                OutlinedCard(
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = draft.selectedKeyFileName ?: "未选择密钥文件",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "通过系统 SAF 授权访问，应用不保存私有副本",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onPickKeyFile) {
                            Text("重新选择")
                        }
                    }
                }
            }

            // 组合凭据状态徽章提示
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "有效组合预测：" + when (draft.effectiveCompositeType) {
                        CompositeType.PASSWORD_ONLY -> "仅密码保护"
                        CompositeType.KEYFILE_ONLY -> "仅密钥文件保护 (空密码)"
                        CompositeType.PASSWORD_AND_KEYFILE -> "双因素复合保护 (密码 + 密钥文件)"
                    },
                    modifier = Modifier.padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }

            // 底部操作栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = onNext,
                    enabled = draft.isValid,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("下一步：审查风险")
                }
            }
        }
    }
}

/** 单选行组件 */
@Composable
private fun KeyFileOptionRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        shape = DatabaseManagementFieldShape,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(DatabaseManagementFieldShape)
            .clickable(enabled = enabled, onClick = onClick, role = Role.RadioButton)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
                enabled = enabled
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                )
            }
        }
    }
}

/** 5. 双重验证与风险告知审查卡片 */
@Composable
private fun RiskReviewSection(
    state: CredentialChangeUiState.RiskReview,
    onConfirmToggled: (Boolean) -> Unit,
    onCommit: () -> Unit,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "凭据变更核心风险提示",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { heading() }
                )
            }

            // 核心风险警告列表 (四项硬性边界)
            Surface(
                shape = DatabaseManagementFieldShape,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RiskBulletItem(
                        title = "1. 原子替换不可回滚",
                        description = "候选数据库文件原子覆盖原文件后即生效，没有任何应用内部备用密码或自动恢复后门。"
                    )
                    RiskBulletItem(
                        title = "2. 历史备份仍需旧凭据",
                        description = "此前导出的手动备份文件、历史副本或云端同步副本，仍必须使用原主凭据才能打开；本次变更不会也不可能追溯修改旧文件。"
                    )
                    RiskBulletItem(
                        title = "3. 应用绝不保存密钥文件副本",
                        description = "若您启用了密钥文件，请自行在多个安全介质中妥善保管该文件。一旦密钥文件丢失或损坏，数据库将永久无法解密！"
                    )
                    RiskBulletItem(
                        title = "4. 提交过程中禁止中止",
                        description = "一旦点击确认提交，写入流程将在后台以原子事务执行，期间请勿强制退出应用、锁屏或断电。"
                    )
                }
            }

            // 显式勾选确认
            Surface(
                shape = DatabaseManagementFieldShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DatabaseManagementFieldShape)
                    .clickable { onConfirmToggled(!state.confirmedRisk) }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = state.confirmedRisk,
                        onCheckedChange = onConfirmToggled
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "我已完整阅读并知晓上述不可逆风险，已妥善记录新凭据并备份了密钥文件。",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // 提交动作按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("返回修改")
                }
                Button(
                    onClick = onCommit,
                    enabled = state.confirmedRisk,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("确认原子提交")
                }
            }
        }
    }
}

@Composable
private fun RiskBulletItem(title: String, description: String) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}

/** 6. 提交原子写入中状态 */
@Composable
private fun CommittingSection(state: CredentialChangeUiState.Committing) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                strokeWidth = 3.dp,
                modifier = Modifier.size(48.dp)
            )

            Text(
                text = "正在原子提交主凭据变更…",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            val phaseText = when (state.phase) {
                CommitPhase.ENCODING_CANDIDATE -> "步骤 1/4：正在使用新凭据重新编码候选 KDBX…"
                CommitPhase.VERIFYING_CREDENTIALS -> "步骤 2/4：正在核验新凭据解码正确性并阻断旧凭据…"
                CommitPhase.ATOMIC_REPLACE_FSYNC -> "步骤 3/4：正在执行原子文件替换与磁盘刷写 (fsync)…"
                CommitPhase.FINALIZING_REGISTRATION -> "步骤 4/4：正在更新活动保险库注册表与内存会话…"
            }

            Text(
                text = phaseText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
            )

            Text(
                text = "请勿返回、退出应用或关闭设备电源",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** 7. 落盘持久化成功状态 */
@Composable
private fun SuccessSection(
    state: CredentialChangeUiState.Success,
    onFinish: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )

            Text(
                text = "主凭据变更成功",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = "新主凭据已写入数据库文件，当前会话已无缝更新。旧凭据已正式失效。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Surface(
                shape = DatabaseManagementFieldShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "温馨提醒：",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "• 历史备份文件仍只能由旧凭据打开；\n• 若使用了密钥文件，请务必妥善保管原文件；\n• 应用内部不保留任何形式的备用密码密码本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onFinish,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.confirm))
            }
        }
    }
}

/** 8. 提交前失败或取消 */
@Composable
private fun PreCommitFailedSection(
    state: CredentialChangeUiState.PreCommitFailed,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "凭据变更未完成 (提交前安全中止)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Text(
                text = "原因：" + state.reason,
                style = MaterialTheme.typography.bodyMedium
            )

            Surface(
                shape = DatabaseManagementFieldShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "安全保证：由于写入事务在提交前中止，原数据库文件完好无损，当前仍旧使用原凭据，临时文件已被清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.back))
                }
                if (state.canRetry) {
                    Button(
                        onClick = onRetry,
                        shape = DatabaseManagementFieldShape,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
        }
    }
}

/** 9. 提交后外部系统失败：持久化恢复引导 */
@Composable
private fun PostCommitExternalFailedSection(
    state: CredentialChangeUiState.PostCommitExternalFailed,
    onRecoveryAction: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f)),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive }
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.SyncProblem,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "数据库已落盘，但会话收尾中断",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                text = "重要提示：KDBX 数据库文件已经原子落盘生效（新修订版本号：${state.durableRevision}）。此变更不可回滚，请切勿使用旧凭据开库或重复覆盖！",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontWeight = FontWeight.SemiBold
            )

            Text(
                text = "恢复指导：" + state.recoveryGuidance,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            Button(
                onClick = onRecoveryAction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("使用新凭据重新加载保险库")
            }
        }
    }
}

/** 10. 只读外部库拒绝视图 */
@Composable
private fun ReadOnlyRejectedSection(
    state: CredentialChangeUiState.ReadOnlyRejected,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "只读数据库禁止修改凭据",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Text(
                text = "该数据库文件来源于只读存储或外部无写权限源：\n${state.sourceUri}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "若要修改密码或密钥文件，请先通过外部文件管理器将该数据库复制或另存为可写文件，再在 Monica 中打开该可写副本。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onBack,
                shape = DatabaseManagementFieldShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.back))
            }
        }
    }
}

/** 11. 并发源修订冲突阻断视图 */
@Composable
private fun ConcurrentConflictSection(
    state: CredentialChangeUiState.ConcurrentRevisionConflict,
    onReload: () -> Unit,
    onBack: () -> Unit
) {
    Card(
        shape = DatabaseManagementPanelShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "检测到外部修订冲突",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Text(
                text = "数据库文件已被其他进程或外部同步修改（磁盘当前修订：${state.currentDiskRevision}）。",
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                text = "为防止静默覆盖外部更新，本次凭据变更已安全阻断。原文件未作修改，临时材料已保留以备诊断。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.back))
                }
                Button(
                    onClick = onReload,
                    shape = DatabaseManagementFieldShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("重新加载最新库")
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 模态对话框形态 (Compact Dialog Alternative for Tablets/Multi-window)
// -----------------------------------------------------------------------------

@Composable
fun ActiveVaultCredentialChangeDialog(
    state: CredentialChangeUiState,
    onDismissRequest: () -> Unit,
    onVerifyOldPassword: (String) -> Unit = {},
    onFormDraftChange: (CredentialFormDraft) -> Unit = {},
    onPickKeyFileClick: () -> Unit = {},
    onProceedToRiskReview: () -> Unit = {},
    onConfirmRiskChange: (Boolean) -> Unit = {},
    onCommitExecute: () -> Unit = {},
    onRetryClick: () -> Unit = {},
    onRecoveryActionClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isCommitting = state is CredentialChangeUiState.Committing
    BackHandler(enabled = isCommitting) {
        // 原子提交期间禁止返回
    }

    AlertDialog(
        onDismissRequest = {
            if (!isCommitting) onDismissRequest()
        },
        title = {
            Text(stringResource(R.string.keepass_database_change_master_key))
        },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                when (state) {
                    is CredentialChangeUiState.Idle -> {
                        IdleSection(
                            state = state,
                            onStartChange = onProceedToRiskReview
                        )
                    }

                    is CredentialChangeUiState.Preparing -> {
                        PreparingSection(state = state)
                    }

                    is CredentialChangeUiState.VerifyOldCredentials -> {
                        VerifyOldCredentialsSection(
                            state = state,
                            onConfirm = onVerifyOldPassword,
                            onCancel = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.InputNewCredentials -> {
                        InputNewCredentialsSection(
                            state = state,
                            onDraftChange = onFormDraftChange,
                            onPickKeyFile = onPickKeyFileClick,
                            onNext = onProceedToRiskReview,
                            onCancel = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.RiskReview -> {
                        RiskReviewSection(
                            state = state,
                            onConfirmToggled = onConfirmRiskChange,
                            onCommit = onCommitExecute,
                            onBack = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.Committing -> {
                        CommittingSection(state = state)
                    }

                    is CredentialChangeUiState.Success -> {
                        SuccessSection(
                            state = state,
                            onFinish = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.PreCommitFailed -> {
                        PreCommitFailedSection(
                            state = state,
                            onRetry = onRetryClick,
                            onCancel = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.PostCommitExternalFailed -> {
                        PostCommitExternalFailedSection(
                            state = state,
                            onRecoveryAction = onRecoveryActionClick
                        )
                    }

                    is CredentialChangeUiState.ReadOnlyRejected -> {
                        ReadOnlyRejectedSection(
                            state = state,
                            onBack = onDismissRequest
                        )
                    }

                    is CredentialChangeUiState.ConcurrentRevisionConflict -> {
                        ConcurrentConflictSection(
                            state = state,
                            onReload = onRetryClick,
                            onBack = onDismissRequest
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {},
        modifier = modifier
    )
}

// -----------------------------------------------------------------------------
// Compose Previews (涵盖亮/暗色主题、风险审查、原子提交中、持久化恢复、横屏与冲突)
// -----------------------------------------------------------------------------

@Preview(name = "1. Input - Light", showBackground = true)
@Composable
private fun PreviewInputLight() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.InputNewCredentials(
                vaultName = "Personal.kdbx",
                hasCurrentKeyFile = true,
                currentKeyFileName = "backup-key.keyx",
                formDraft = CredentialFormDraft(
                    newPassword = "SamplePassword123",
                    confirmPassword = "SamplePassword123",
                    keyFileOption = KeyFileOption.KEEP_CURRENT
                )
            )
        )
    }
}

@Preview(name = "2. Input - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun PreviewInputDark() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.InputNewCredentials(
                vaultName = "WorkVault.kdbx",
                hasCurrentKeyFile = false,
                formDraft = CredentialFormDraft(
                    newPassword = "SecureNewPassword!456",
                    confirmPassword = "SecureNewPassword!456",
                    keyFileOption = KeyFileOption.REPLACE,
                    selectedKeyFileName = "monica-work-key.key"
                )
            )
        )
    }
}

@Preview(name = "3. Risk Review & Confirmation", showBackground = true)
@Composable
private fun PreviewRiskReview() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.RiskReview(
                vaultName = "Finance.kdbx",
                formDraft = CredentialFormDraft(
                    newPassword = "StrongKeyPass#2026",
                    confirmPassword = "StrongKeyPass#2026",
                    keyFileOption = KeyFileOption.KEEP_CURRENT
                ),
                confirmedRisk = true
            )
        )
    }
}

@Preview(name = "4. Committing Atomic Replace", showBackground = true)
@Composable
private fun PreviewCommitting() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.Committing(
                vaultName = "Finance.kdbx",
                phase = CommitPhase.ATOMIC_REPLACE_FSYNC
            )
        )
    }
}

@Preview(name = "5. Success", showBackground = true)
@Composable
private fun PreviewSuccess() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.Success(
                vaultName = "Finance.kdbx",
                newCompositeType = CompositeType.PASSWORD_AND_KEYFILE
            )
        )
    }
}

@Preview(name = "6. Post-Commit External Failure (Durable Recovery)", showBackground = true)
@Composable
private fun PreviewPostCommitDurableRecovery() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.PostCommitExternalFailed(
                vaultName = "Important.kdbx",
                durableRevision = "rev-98762-sha256e768",
                recoveryGuidance = "KDBX 物理文件已原子写入，但投影更新异常终止。请点击下方按钮，使用刚设置的新凭据重新输入以完成索引回放。"
            )
        )
    }
}

@Preview(name = "7. Read-Only Rejected", showBackground = true)
@Composable
private fun PreviewReadOnlyRejected() {
    MonicaTheme(darkTheme = true) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.ReadOnlyRejected(
                vaultName = "SharedArchive.kdbx",
                sourceUri = "content://com.android.externalstorage.documents/document/read-only-archive.kdbx"
            )
        )
    }
}

@Preview(name = "8. Concurrent Revision Conflict", showBackground = true)
@Composable
private fun PreviewConcurrentConflict() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.ConcurrentRevisionConflict(
                vaultName = "TeamSync.kdbx",
                currentDiskRevision = "disk-rev-88124-mismatch"
            )
        )
    }
}

@Preview(name = "9. Landscape - Font Scale 1.5x", widthDp = 720, heightDp = 360, fontScale = 1.5f, showBackground = true)
@Composable
private fun PreviewLandscapeLargeFont() {
    MonicaTheme(darkTheme = false) {
        ActiveVaultCredentialChangeScreen(
            state = CredentialChangeUiState.InputNewCredentials(
                vaultName = "Personal.kdbx",
                hasCurrentKeyFile = true,
                currentKeyFileName = "my-key.keyx",
                formDraft = CredentialFormDraft(
                    newPassword = "TestLandscapePassword",
                    confirmPassword = "TestLandscapePassword",
                    keyFileOption = KeyFileOption.KEEP_CURRENT
                )
            )
        )
    }
}
