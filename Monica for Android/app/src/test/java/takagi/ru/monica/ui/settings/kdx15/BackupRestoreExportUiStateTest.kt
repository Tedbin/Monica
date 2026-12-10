package takagi.ru.monica.ui.settings.kdx15

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 针对 KDX-15-UI 手动备份、恢复与明文导出 UI 状态与校验模型的单元测试。
 * 验证核心架构不变量与表单有效性约束：
 * 1. 恢复凭据要求至少具备密码或外部密钥文件之一；
 * 2. 复合凭据识别；
 * 3. 旧 Monica 业务条目隔离警告的显式知晓校验；
 * 4. 明文导出按分类范围的非空校验；
 * 5. 明文导出双重高危确认勾选（明文完全暴露风险 + 物理无撤回承诺）；
 * 6. 导出流式终止与无中间文件承诺。
 */
class BackupRestoreExportUiStateTest {

    @Test
    fun `restore draft without password and without keyfile is invalid`() {
        val draft = RestoreCredentialsDraft(
            passwordInput = "",
            isPasswordVisible = false,
            selectedKeyFileName = null
        )
        assertFalse("空密码且无密钥文件应被判定为无效", draft.isValid)
        assertFalse(draft.isComposite)
    }

    @Test
    fun `restore draft with password only is valid`() {
        val draft = RestoreCredentialsDraft(
            passwordInput = "CorrectPassword123",
            isPasswordVisible = false,
            selectedKeyFileName = null
        )
        assertTrue("有效密码输入应判定为有效", draft.isValid)
        assertFalse("仅密码不属于复合凭据", draft.isComposite)
    }

    @Test
    fun `restore draft with keyfile only is valid`() {
        val draft = RestoreCredentialsDraft(
            passwordInput = "",
            isPasswordVisible = false,
            selectedKeyFileName = "vault.key"
        )
        assertTrue("仅提供密钥文件应判定为有效", draft.isValid)
        assertFalse("仅密钥文件不属于复合凭据", draft.isComposite)
    }

    @Test
    fun `restore draft with password and keyfile is valid composite`() {
        val draft = RestoreCredentialsDraft(
            passwordInput = "CorrectPassword123",
            isPasswordVisible = false,
            selectedKeyFileName = "vault.key"
        )
        assertTrue("具备密码与密钥文件应判定为有效", draft.isValid)
        assertTrue("同时具备密码与密钥文件应判定为复合凭据", draft.isComposite)
    }

    @Test
    fun `restore with legacy entries requires explicit acknowledgement`() {
        val noticeStateUnacknowledged = ManualRestoreUiState.LegacyEntriesIsolatedNotice(
            backupFileName = "Legacy_v1.monicabackup",
            legacyEntryCount = 25,
            isAcknowledged = false
        )
        assertFalse(noticeStateUnacknowledged.isAcknowledged)

        val noticeStateAcknowledged = noticeStateUnacknowledged.copy(isAcknowledged = true)
        assertTrue(noticeStateAcknowledged.isAcknowledged)
        assertEquals(25, noticeStateAcknowledged.legacyEntryCount)
    }

    @Test
    fun `plaintext export by category requires non-empty categories`() {
        val invalidDraft = PlaintextExportDraft(
            scope = ExportScope.BY_CATEGORY,
            format = PlaintextExportFormat.CSV,
            selectedCategories = emptySet(),
            selectedItemCount = 0,
            isExposureAcknowledged = true,
            isNoRetractionAcknowledged = true
        )
        assertFalse("未选择分类时范围无效", invalidDraft.isScopeValid)
        assertFalse("未选择分类时不得进入身份复核门禁", invalidDraft.canProceedToIdentityGate)

        val validDraft = invalidDraft.copy(
            selectedCategories = setOf("登录凭据"),
            selectedItemCount = 30
        )
        assertTrue("已选择分类时范围有效", validDraft.isScopeValid)
        assertTrue("已选择分类且双重勾选后允许进入身份复核", validDraft.canProceedToIdentityGate)
    }

    @Test
    fun `plaintext export full vault is always valid in scope`() {
        val draft = PlaintextExportDraft(
            scope = ExportScope.FULL_VAULT,
            format = PlaintextExportFormat.JSON,
            selectedCategories = emptySet(),
            selectedItemCount = 100,
            isExposureAcknowledged = false,
            isNoRetractionAcknowledged = false
        )
        assertTrue("全库导出范围恒有效", draft.isScopeValid)
        assertFalse("未勾选高危确认时不得进入身份复核", draft.canProceedToIdentityGate)
    }

    @Test
    fun `plaintext export requires both exposure and no-retraction checkboxes acknowledged`() {
        val onlyExposure = PlaintextExportDraft(
            scope = ExportScope.FULL_VAULT,
            isExposureAcknowledged = true,
            isNoRetractionAcknowledged = false
        )
        assertFalse("仅勾选暴露风险无法放行", onlyExposure.isRiskAcknowledged)
        assertFalse(onlyExposure.canProceedToIdentityGate)

        val onlyNoRetraction = PlaintextExportDraft(
            scope = ExportScope.FULL_VAULT,
            isExposureAcknowledged = false,
            isNoRetractionAcknowledged = true
        )
        assertFalse("仅勾选无撤回承诺无法放行", onlyNoRetraction.isRiskAcknowledged)
        assertFalse(onlyNoRetraction.canProceedToIdentityGate)

        val bothAcknowledged = PlaintextExportDraft(
            scope = ExportScope.FULL_VAULT,
            isExposureAcknowledged = true,
            isNoRetractionAcknowledged = true
        )
        assertTrue("双重勾选通过", bothAcknowledged.isRiskAcknowledged)
        assertTrue(bothAcknowledged.canProceedToIdentityGate)
    }

    @Test
    fun `plaintext export lock interruption state preserves partial count and no-retraction message`() {
        val abortedState = PlaintextExportUiState.AbortedOrLockTerminated(
            wasCausedByLock = true,
            partialWrittenCount = 42,
            guidanceMessage = "锁定终止提示"
        )
        assertTrue(abortedState.wasCausedByLock)
        assertEquals(42, abortedState.partialWrittenCount)
        assertEquals("锁定终止提示", abortedState.guidanceMessage)
    }

    @Test
    fun `backup success retains sha256 checksum and keyfile restoration requirement`() {
        val successState = ManualBackupUiState.Success(
            targetFileName = "Backup_20261024.monicabackup",
            fileSizeFormatted = "128 KB",
            sha256Checksum = "abc123hash",
            requiresKeyFileOnRestore = true,
            keyFileName = "secret.key"
        )
        assertEquals("Backup_20261024.monicabackup", successState.targetFileName)
        assertEquals("abc123hash", successState.sha256Checksum)
        assertTrue(successState.requiresKeyFileOnRestore)
        assertEquals("secret.key", successState.keyFileName)
    }
}
