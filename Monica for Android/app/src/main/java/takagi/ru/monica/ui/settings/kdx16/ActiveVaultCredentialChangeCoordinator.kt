package takagi.ru.monica.ui.settings.kdx16

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import takagi.ru.monica.keepass.KeePassKeyFileChangeMode
import takagi.ru.monica.keepass.KdbxCredentialChangeResult
import takagi.ru.monica.keepass.KeePassCredentialChangeDurableException
import takagi.ru.monica.utils.KeePassKdbxService

/**
 * 凭据变更服务适配接口。
 * 允许在单元测试中解耦真实的 [KeePassKdbxService]。
 */
internal fun interface CredentialChangeService {
    suspend fun changeActiveVaultCredentials(
        databaseId: Long,
        newPassword: String,
        keyFileMode: KeePassKeyFileChangeMode,
        replacementKeyFileUri: Uri?,
    ): KdbxCredentialChangeResult
}

/**
 * 将生产 [KeePassKdbxService] 适配为 [CredentialChangeService]。
 */
internal fun KeePassKdbxService.asCredentialChangeService(): CredentialChangeService =
    CredentialChangeService { databaseId, newPassword, keyFileMode, replacementKeyFileUri ->
        changeActiveVaultCredentials(
            databaseId = databaseId,
            newPassword = newPassword,
            keyFileMode = keyFileMode,
            replacementKeyFileUri = replacementKeyFileUri,
        )
    }

/**
 * 单 KDBX 活动库凭据变更协调器 (KDX-16-UI)。
 * 严格按照单 KDBX 架构设计（KDX-16-UI / KDX-16-B）：
 * 1. 负责管理 11 种 UI 交互状态；
 * 2. 将核心 [KdbxCredentialChangeResult] 类型化结果映射到表现层状态；
 * 3. 提交后中断时必须明确呈现“修改已落盘，需新凭据开库；历史副本仍需旧凭据打开”的耐久指引，绝不伪装 Room-only 成功；
 * 4. 零机密驻留：临时凭据草稿在退出/重置时清空，绝不持久化。
 */
internal class ActiveVaultCredentialChangeCoordinator(
    val databaseId: Long,
    val vaultName: String,
    val isReadOnly: Boolean,
    val hasCurrentKeyFile: Boolean,
    val currentKeyFileName: String? = null,
    private val service: CredentialChangeService,
    initialState: CredentialChangeUiState? = null
) {
    private val _uiState = MutableStateFlow<CredentialChangeUiState>(
        initialState ?: if (isReadOnly) {
            CredentialChangeUiState.ReadOnlyRejected(
                vaultName = vaultName,
                sourceUri = "只读外部来源"
            )
        } else {
            CredentialChangeUiState.InputNewCredentials(
                vaultName = vaultName,
                hasCurrentKeyFile = hasCurrentKeyFile,
                currentKeyFileName = currentKeyFileName,
                formDraft = CredentialFormDraft(
                    keyFileOption = if (hasCurrentKeyFile) KeyFileOption.KEEP_CURRENT else KeyFileOption.REMOVE,
                    hasCurrentKeyFile = hasCurrentKeyFile,
                )
            )
        }
    )
    val uiState: StateFlow<CredentialChangeUiState> = _uiState.asStateFlow()

    fun onFormDraftChange(draft: CredentialFormDraft) {
        val current = _uiState.value
        if (current is CredentialChangeUiState.InputNewCredentials) {
            _uiState.value = current.copy(formDraft = draft)
        }
    }

    fun onKeyFileSelected(fileName: String?) {
        val current = _uiState.value
        if (current is CredentialChangeUiState.InputNewCredentials) {
            _uiState.value = current.copy(
                formDraft = current.formDraft.copy(
                    selectedKeyFileName = fileName
                )
            )
        }
    }

    fun onProceedToRiskReview() {
        val current = _uiState.value
        if (isReadOnly) {
            _uiState.value = CredentialChangeUiState.ReadOnlyRejected(vaultName, "只读外部来源")
            return
        }
        if (current is CredentialChangeUiState.InputNewCredentials && current.formDraft.isValid) {
            _uiState.value = CredentialChangeUiState.RiskReview(
                vaultName = vaultName,
                formDraft = current.formDraft,
                confirmedRisk = false
            )
        }
    }

    fun onConfirmRiskChange(confirmed: Boolean) {
        val current = _uiState.value
        if (current is CredentialChangeUiState.RiskReview) {
            _uiState.value = current.copy(confirmedRisk = confirmed)
        }
    }

    fun onBackFromRiskReview() {
        val current = _uiState.value
        if (current is CredentialChangeUiState.RiskReview) {
            _uiState.value = CredentialChangeUiState.InputNewCredentials(
                vaultName = vaultName,
                hasCurrentKeyFile = hasCurrentKeyFile,
                currentKeyFileName = currentKeyFileName,
                formDraft = current.formDraft
            )
        }
    }

    suspend fun onCommitExecute(selectedKeyFileUri: Uri?) {
        val current = _uiState.value
        if (isReadOnly) {
            _uiState.value = CredentialChangeUiState.ReadOnlyRejected(vaultName, "只读外部来源")
            return
        }
        val draft = when (current) {
            is CredentialChangeUiState.RiskReview -> current.formDraft
            is CredentialChangeUiState.InputNewCredentials -> current.formDraft
            else -> return
        }
        if (!draft.isValid) return

        _uiState.value = CredentialChangeUiState.Committing(
            vaultName = vaultName,
            phase = CommitPhase.ENCODING_CANDIDATE
        )

        val keyFileMode = when (draft.keyFileOption) {
            KeyFileOption.KEEP_CURRENT -> KeePassKeyFileChangeMode.KEEP_CURRENT
            KeyFileOption.REMOVE -> KeePassKeyFileChangeMode.REMOVE
            KeyFileOption.REPLACE, KeyFileOption.ADD -> KeePassKeyFileChangeMode.REPLACE
        }

        try {
            val result = service.changeActiveVaultCredentials(
                databaseId = databaseId,
                newPassword = draft.newPassword,
                keyFileMode = keyFileMode,
                replacementKeyFileUri = if (keyFileMode == KeePassKeyFileChangeMode.REPLACE) selectedKeyFileUri else null
            )
            _uiState.value = mapResultToUiState(result, draft)
        } catch (e: KeePassCredentialChangeDurableException) {
            _uiState.value = CredentialChangeUiState.PostCommitExternalFailed(
                vaultName = vaultName,
                durableRevision = e.revision.sha256.take(8),
                recoveryGuidance = "修改已落盘，需新凭据开库；历史副本仍需旧凭据打开。(${e.reason})"
            )
        } catch (e: Throwable) {
            _uiState.value = CredentialChangeUiState.PreCommitFailed(
                vaultName = vaultName,
                reason = e.message ?: e.javaClass.simpleName,
                canRetry = true
            )
        }
    }

    fun onRetryClick() {
        val current = _uiState.value
        when (current) {
            is CredentialChangeUiState.PreCommitFailed -> {
                if (current.canRetry) {
                    _uiState.value = CredentialChangeUiState.InputNewCredentials(
                        vaultName = vaultName,
                        hasCurrentKeyFile = hasCurrentKeyFile,
                        currentKeyFileName = currentKeyFileName,
                        formDraft = CredentialFormDraft(
                            keyFileOption = if (hasCurrentKeyFile) KeyFileOption.KEEP_CURRENT else KeyFileOption.REMOVE,
                            hasCurrentKeyFile = hasCurrentKeyFile,
                        ),
                    )
                }
            }
            is CredentialChangeUiState.ConcurrentRevisionConflict -> {
                _uiState.value = CredentialChangeUiState.InputNewCredentials(
                    vaultName = vaultName,
                    hasCurrentKeyFile = hasCurrentKeyFile,
                    currentKeyFileName = currentKeyFileName,
                    formDraft = CredentialFormDraft(
                        keyFileOption = if (hasCurrentKeyFile) KeyFileOption.KEEP_CURRENT else KeyFileOption.REMOVE,
                        hasCurrentKeyFile = hasCurrentKeyFile,
                    ),
                )
            }
            else -> {}
        }
    }

    fun reset() {
        _uiState.value = if (isReadOnly) {
            CredentialChangeUiState.ReadOnlyRejected(vaultName, "只读外部来源")
        } else {
            CredentialChangeUiState.InputNewCredentials(
                vaultName = vaultName,
                hasCurrentKeyFile = hasCurrentKeyFile,
                currentKeyFileName = currentKeyFileName,
                formDraft = CredentialFormDraft(
                    keyFileOption = if (hasCurrentKeyFile) KeyFileOption.KEEP_CURRENT else KeyFileOption.REMOVE,
                    hasCurrentKeyFile = hasCurrentKeyFile,
                ),
            )
        }
    }

    private fun mapResultToUiState(
        result: KdbxCredentialChangeResult,
        draft: CredentialFormDraft
    ): CredentialChangeUiState = when (result) {
        is KdbxCredentialChangeResult.Success -> CredentialChangeUiState.Success(
            vaultName = vaultName,
            newCompositeType = draft.effectiveCompositeType
        )
        is KdbxCredentialChangeResult.PreCommitAborted -> CredentialChangeUiState.PreCommitFailed(
            vaultName = vaultName,
            reason = result.reason,
            canRetry = result.canRetry
        )
        is KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded -> CredentialChangeUiState.PostCommitExternalFailed(
            vaultName = vaultName,
            durableRevision = result.revision.sha256.take(8),
            recoveryGuidance = "修改已落盘，需新凭据开库；历史副本仍需旧凭据打开。(${result.reason})"
        )
        is KdbxCredentialChangeResult.ConcurrentConflict -> CredentialChangeUiState.ConcurrentRevisionConflict(
            vaultName = vaultName,
            currentDiskRevision = result.diskRevision?.sha256?.take(8) ?: "未知版本"
        )
        is KdbxCredentialChangeResult.ReadOnlyRejected -> CredentialChangeUiState.ReadOnlyRejected(
            vaultName = vaultName,
            sourceUri = "只读外部来源"
        )
        is KdbxCredentialChangeResult.Locked -> CredentialChangeUiState.PreCommitFailed(
            vaultName = vaultName,
            reason = "数据库已锁定（阶段：${result.stage}），变更已安全阻断，原库未受影响",
            canRetry = false
        )
        is KdbxCredentialChangeResult.Canceled -> CredentialChangeUiState.PreCommitFailed(
            vaultName = vaultName,
            reason = "操作已取消（阶段：${result.stage}），原库未作修改",
            canRetry = true
        )
        is KdbxCredentialChangeResult.ProcessTerminated -> CredentialChangeUiState.PreCommitFailed(
            vaultName = vaultName,
            reason = "操作进程已终止（阶段：${result.stage}）",
            canRetry = false
        )
    }
}
