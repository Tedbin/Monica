package takagi.ru.monica.ui.settings.kdx16

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch

/**
 * 活动库凭据变更对话框生产容器 (KDX-16-UI)。
 * 负责接入 [ActiveVaultCredentialChangeCoordinator] 与系统 SAF 文件选择器，
 * 将类型化执行结果完整桥接至 [ActiveVaultCredentialChangeDialog]。
 */
@Composable
internal fun ActiveVaultCredentialChangeDialogFlow(
    databaseId: Long,
    vaultName: String,
    isReadOnly: Boolean,
    hasCurrentKeyFile: Boolean,
    currentKeyFileName: String? = null,
    service: CredentialChangeService,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit = {},
    onRecoveryRequired: (durableRevision: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val coordinator = remember(databaseId, vaultName, isReadOnly, hasCurrentKeyFile) {
        ActiveVaultCredentialChangeCoordinator(
            databaseId = databaseId,
            vaultName = vaultName,
            isReadOnly = isReadOnly,
            hasCurrentKeyFile = hasCurrentKeyFile,
            currentKeyFileName = currentKeyFileName,
            service = service
        )
    }
    val state by coordinator.uiState.collectAsState()
    var selectedKeyFileUri by remember { mutableStateOf<Uri?>(null) }
    val scope = rememberCoroutineScope()

    val keyFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedKeyFileUri = uri
        val fileName = uri?.lastPathSegment?.substringAfterLast('/').orEmpty()
        coordinator.onKeyFileSelected(fileName.ifBlank { null })
    }

    ActiveVaultCredentialChangeDialog(
        state = state,
        onDismissRequest = {
            if (state is CredentialChangeUiState.Success) {
                onSuccess()
            }
            onDismiss()
        },
        onFormDraftChange = { coordinator.onFormDraftChange(it) },
        onPickKeyFileClick = { keyFilePicker.launch(arrayOf("*/*")) },
        onProceedToRiskReview = { coordinator.onProceedToRiskReview() },
        onConfirmRiskChange = { coordinator.onConfirmRiskChange(it) },
        onCommitExecute = {
            scope.launch {
                coordinator.onCommitExecute(selectedKeyFileUri)
            }
        },
        onRetryClick = { coordinator.onRetryClick() },
        onRecoveryActionClick = {
            val durableRev = (state as? CredentialChangeUiState.PostCommitExternalFailed)?.durableRevision.orEmpty()
            onRecoveryRequired(durableRev)
            onDismiss()
        },
        modifier = modifier
    )
}

/**
 * 活动库凭据变更全屏页面生产容器 (KDX-16-UI)。
 */
@Composable
internal fun ActiveVaultCredentialChangeScreenFlow(
    databaseId: Long,
    vaultName: String,
    isReadOnly: Boolean,
    hasCurrentKeyFile: Boolean,
    currentKeyFileName: String? = null,
    service: CredentialChangeService,
    onBack: () -> Unit,
    onSuccess: () -> Unit = {},
    onRecoveryRequired: (durableRevision: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val coordinator = remember(databaseId, vaultName, isReadOnly, hasCurrentKeyFile) {
        ActiveVaultCredentialChangeCoordinator(
            databaseId = databaseId,
            vaultName = vaultName,
            isReadOnly = isReadOnly,
            hasCurrentKeyFile = hasCurrentKeyFile,
            currentKeyFileName = currentKeyFileName,
            service = service
        )
    }
    val state by coordinator.uiState.collectAsState()
    var selectedKeyFileUri by remember { mutableStateOf<Uri?>(null) }
    val scope = rememberCoroutineScope()

    val keyFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedKeyFileUri = uri
        val fileName = uri?.lastPathSegment?.substringAfterLast('/').orEmpty()
        coordinator.onKeyFileSelected(fileName.ifBlank { null })
    }

    ActiveVaultCredentialChangeScreen(
        state = state,
        onBackClick = {
            if (state is CredentialChangeUiState.Success) {
                onSuccess()
            }
            onBack()
        },
        onFormDraftChange = { coordinator.onFormDraftChange(it) },
        onPickKeyFileClick = { keyFilePicker.launch(arrayOf("*/*")) },
        onProceedToRiskReview = { coordinator.onProceedToRiskReview() },
        onConfirmRiskChange = { coordinator.onConfirmRiskChange(it) },
        onCommitExecute = {
            scope.launch {
                coordinator.onCommitExecute(selectedKeyFileUri)
            }
        },
        onRetryClick = { coordinator.onRetryClick() },
        onRecoveryActionClick = {
            val durableRev = (state as? CredentialChangeUiState.PostCommitExternalFailed)?.durableRevision.orEmpty()
            onRecoveryRequired(durableRev)
            onBack()
        },
        modifier = modifier
    )
}
