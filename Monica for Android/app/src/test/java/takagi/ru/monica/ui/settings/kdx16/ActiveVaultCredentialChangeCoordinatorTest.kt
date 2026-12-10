package takagi.ru.monica.ui.settings.kdx16

import android.net.Uri
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.KdbxCredentialChangeResult
import takagi.ru.monica.keepass.KdbxCredentialFinalization
import takagi.ru.monica.keepass.KdbxCredentialStage
import takagi.ru.monica.keepass.KeePassCredentialChangeDurableException
import takagi.ru.monica.keepass.KeePassDatabaseSettingsEditor
import takagi.ru.monica.keepass.KeePassKeyFileChangeMode
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.kdx16.Kdx16Fixture

/**
 * 针对 [ActiveVaultCredentialChangeCoordinator] 的单元测试。
 * 验证表现层状态机流转与类型化结果映射：
 * 1. 读写状态判定（只读前置阻断）；
 * 2. 表单有效性门禁与双重风险审查流转；
 * 3. [KdbxCredentialChangeResult] 全部 8 种类型化状态的正确映射；
 * 4. 提交后中断呈现“修改已落盘，需新凭据开库；历史副本仍需旧凭据打开”耐久恢复指引；
 * 5. 异常情况捕获与重试支持。
 */
class ActiveVaultCredentialChangeCoordinatorTest {

    private val dummyRevision = KeePassSourceRevision(
        sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        sizeBytes = 4096L
    )

    private val dummySettings by lazy {
        KeePassDatabaseSettingsEditor.snapshot(
            databaseId = 1L,
            database = Kdx16Fixture.baseDatabase(),
            readOnly = false
        )
    }

    @Test
    fun `initial state for writable database is InputNewCredentials with correct keyfile defaults`() {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 1L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = true,
            currentKeyFileName = "my-key.key",
            service = { _, _, _, _ -> error("Not called") }
        )
        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.InputNewCredentials)
        val inputState = state as CredentialChangeUiState.InputNewCredentials
        assertEquals("MyVault.kdbx", inputState.vaultName)
        assertTrue(inputState.hasCurrentKeyFile)
        assertEquals("my-key.key", inputState.currentKeyFileName)
        assertEquals(KeyFileOption.KEEP_CURRENT, inputState.formDraft.keyFileOption)
    }

    @Test
    fun `initial state for database without keyfile does not offer keep-current`() {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 3L,
            vaultName = "PasswordOnly.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ -> error("Not called") }
        )
        val state = coordinator.uiState.value as CredentialChangeUiState.InputNewCredentials
        assertFalse(state.hasCurrentKeyFile)
        assertEquals(KeyFileOption.REMOVE, state.formDraft.keyFileOption)
        assertFalse(state.formDraft.hasCurrentKeyFile)
        assertFalse(state.formDraft.isKeyFileAvailable)
    }

    @Test
    fun `initial state for read-only database is ReadOnlyRejected`() {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 2L,
            vaultName = "ReadOnlyVault.kdbx",
            isReadOnly = true,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ -> error("Not called") }
        )
        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.ReadOnlyRejected)
        val readOnlyState = state as CredentialChangeUiState.ReadOnlyRejected
        assertEquals("ReadOnlyVault.kdbx", readOnlyState.vaultName)
    }

    @Test
    fun `proceedToRiskReview succeeds only when formDraft is valid`() {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 1L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ -> error("Not called") }
        )
        // 初始无效：无密码且移除密钥文件
        coordinator.onProceedToRiskReview()
        assertTrue(coordinator.uiState.value is CredentialChangeUiState.InputNewCredentials)

        // 密码不匹配：无效
        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "Pass1",
                confirmPassword = "Pass2",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        assertTrue(coordinator.uiState.value is CredentialChangeUiState.InputNewCredentials)

        // 匹配有效：进入 RiskReview
        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "ValidPassword123",
                confirmPassword = "ValidPassword123",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        val reviewState = coordinator.uiState.value
        assertTrue(reviewState is CredentialChangeUiState.RiskReview)
        assertEquals(false, (reviewState as CredentialChangeUiState.RiskReview).confirmedRisk)

        // 切换确认勾选
        coordinator.onConfirmRiskChange(true)
        assertTrue((coordinator.uiState.value as CredentialChangeUiState.RiskReview).confirmedRisk)

        // 从 RiskReview 返回
        coordinator.onBackFromRiskReview()
        assertTrue(coordinator.uiState.value is CredentialChangeUiState.InputNewCredentials)
    }

    @Test
    fun `commit execution maps Success result to Success UI state`() = runTest {
        var passedPassword = ""
        var passedMode = KeePassKeyFileChangeMode.REMOVE
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { dbId, pass, mode, _ ->
                passedPassword = pass
                passedMode = mode
                KdbxCredentialChangeResult.Success(
                    transactionId = "tx-100",
                    revision = dummyRevision,
                    finalization = KdbxCredentialFinalization(dummySettings, retainedInternalKeyFile = false)
                )
            }
        )

        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "NewSecretPassword99!",
                confirmPassword = "NewSecretPassword99!",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        coordinator.onConfirmRiskChange(true)
        coordinator.onCommitExecute(selectedKeyFileUri = null)

        assertEquals("NewSecretPassword99!", passedPassword)
        assertEquals(KeePassKeyFileChangeMode.REMOVE, passedMode)

        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.Success)
        val successState = state as CredentialChangeUiState.Success
        assertEquals(CompositeType.PASSWORD_ONLY, successState.newCompositeType)
        assertEquals("MyVault.kdbx", successState.vaultName)
    }

    @Test
    fun `commit execution maps PreCommitAborted to PreCommitFailed UI state`() = runTest {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ ->
                KdbxCredentialChangeResult.PreCommitAborted(
                    transactionId = "tx-101",
                    stage = KdbxCredentialStage.PREPARE,
                    reason = "candidate-encode-failed",
                    canRetry = true
                )
            }
        )

        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "PasswordA",
                confirmPassword = "PasswordA",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        coordinator.onCommitExecute(null)

        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.PreCommitFailed)
        val failedState = state as CredentialChangeUiState.PreCommitFailed
        assertEquals("candidate-encode-failed", failedState.reason)
        assertTrue(failedState.canRetry)

        // 重试重置回表单
        coordinator.onRetryClick()
        assertTrue(coordinator.uiState.value is CredentialChangeUiState.InputNewCredentials)
    }

    @Test
    fun `commit execution maps PostCommitDurableRecoveryNeeded with durable guidance and revision`() = runTest {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ ->
                KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded(
                    transactionId = "tx-102",
                    revision = dummyRevision,
                    stage = KdbxCredentialStage.PROJECTION,
                    reason = "room-registration-ipc-failed"
                )
            }
        )

        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "PasswordB",
                confirmPassword = "PasswordB",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        coordinator.onCommitExecute(null)

        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.PostCommitExternalFailed)
        val postCommitState = state as CredentialChangeUiState.PostCommitExternalFailed
        assertEquals(dummyRevision.sha256.take(8), postCommitState.durableRevision)
        assertTrue(
            "Must explicitly show durable guidance",
            postCommitState.recoveryGuidance.contains("修改已落盘，需新凭据开库；历史副本仍需旧凭据打开")
        )
    }

    @Test
    fun `commit execution maps ConcurrentConflict with disk revision`() = runTest {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ ->
                KdbxCredentialChangeResult.ConcurrentConflict(
                    transactionId = "tx-103",
                    expectedRevision = dummyRevision,
                    diskRevision = dummyRevision.copy(sha256 = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210")
                )
            }
        )

        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "PasswordC",
                confirmPassword = "PasswordC",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        coordinator.onCommitExecute(null)

        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.ConcurrentRevisionConflict)
        val conflictState = state as CredentialChangeUiState.ConcurrentRevisionConflict
        assertEquals("fedcba98", conflictState.currentDiskRevision)
    }

    @Test
    fun `commit execution maps ReadOnlyRejected, Locked, Canceled and ProcessTerminated`() = runTest {
        // 1. ReadOnlyRejected
        val readOnlyCoord = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L, vaultName = "ReadOnly.kdbx", isReadOnly = false, hasCurrentKeyFile = false,
            service = { _, _, _, _ -> KdbxCredentialChangeResult.ReadOnlyRejected("tx-104") }
        )
        readOnlyCoord.onFormDraftChange(CredentialFormDraft("P", "P", KeyFileOption.REMOVE))
        readOnlyCoord.onProceedToRiskReview()
        readOnlyCoord.onCommitExecute(null)
        assertTrue(readOnlyCoord.uiState.value is CredentialChangeUiState.ReadOnlyRejected)

        // 2. Locked
        val lockedCoord = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L, vaultName = "Vault.kdbx", isReadOnly = false, hasCurrentKeyFile = false,
            service = { _, _, _, _ -> KdbxCredentialChangeResult.Locked("tx-105", KdbxCredentialStage.CANDIDATE_VERIFY) }
        )
        lockedCoord.onFormDraftChange(CredentialFormDraft("P", "P", KeyFileOption.REMOVE))
        lockedCoord.onProceedToRiskReview()
        lockedCoord.onCommitExecute(null)
        val lockedState = lockedCoord.uiState.value as CredentialChangeUiState.PreCommitFailed
        assertFalse(lockedState.canRetry)
        assertTrue(lockedState.reason.contains("数据库已锁定"))

        // 3. Canceled
        val cancelCoord = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L, vaultName = "Vault.kdbx", isReadOnly = false, hasCurrentKeyFile = false,
            service = { _, _, _, _ -> KdbxCredentialChangeResult.Canceled("tx-106", KdbxCredentialStage.INTENT) }
        )
        cancelCoord.onFormDraftChange(CredentialFormDraft("P", "P", KeyFileOption.REMOVE))
        cancelCoord.onProceedToRiskReview()
        cancelCoord.onCommitExecute(null)
        val cancelState = cancelCoord.uiState.value as CredentialChangeUiState.PreCommitFailed
        assertTrue(cancelState.canRetry)
        assertTrue(cancelState.reason.contains("操作已取消"))

        // 4. ProcessTerminated
        val termCoord = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L, vaultName = "Vault.kdbx", isReadOnly = false, hasCurrentKeyFile = false,
            service = { _, _, _, _ -> KdbxCredentialChangeResult.ProcessTerminated("tx-107", KdbxCredentialStage.CANDIDATE_CREATE) }
        )
        termCoord.onFormDraftChange(CredentialFormDraft("P", "P", KeyFileOption.REMOVE))
        termCoord.onProceedToRiskReview()
        termCoord.onCommitExecute(null)
        val termState = termCoord.uiState.value as CredentialChangeUiState.PreCommitFailed
        assertFalse(termState.canRetry)
        assertTrue(termState.reason.contains("进程已终止"))
    }

    @Test
    fun `commit execution catches KeePassCredentialChangeDurableException and presents durable guidance`() = runTest {
        val coordinator = ActiveVaultCredentialChangeCoordinator(
            databaseId = 10L,
            vaultName = "MyVault.kdbx",
            isReadOnly = false,
            hasCurrentKeyFile = false,
            service = { _, _, _, _ ->
                throw KeePassCredentialChangeDurableException(
                    revision = dummyRevision,
                    stage = KdbxCredentialStage.PROJECTION,
                    reason = "simulated-durable-exception"
                )
            }
        )

        coordinator.onFormDraftChange(
            CredentialFormDraft(
                newPassword = "SecretPassword1",
                confirmPassword = "SecretPassword1",
                keyFileOption = KeyFileOption.REMOVE
            )
        )
        coordinator.onProceedToRiskReview()
        coordinator.onCommitExecute(null)

        val state = coordinator.uiState.value
        assertTrue(state is CredentialChangeUiState.PostCommitExternalFailed)
        val durableState = state as CredentialChangeUiState.PostCommitExternalFailed
        assertEquals(dummyRevision.sha256.take(8), durableState.durableRevision)
        assertTrue(durableState.recoveryGuidance.contains("修改已落盘，需新凭据开库；历史副本仍需旧凭据打开"))
    }
}
