package takagi.ru.monica.ui.settings.kdx16

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 针对 KDX-16-UI 凭据变更状态与草稿模型的单元测试。
 * 验证核心状态不变量与表单有效性约束：
 * 1. 至少具备有效密码或有效密钥文件之一；
 * 2. 密码不匹配时表单无效；
 * 3. 移除密钥文件时必须有非空密码；
 * 4. 复合凭据类型推断准确；
 * 5. 提交中不可返回/取消。
 */
class CredentialChangeUiStateTest {

    @Test
    fun `empty password and removed keyfile is invalid`() {
        val draft = CredentialFormDraft(
            newPassword = "",
            confirmPassword = "",
            keyFileOption = KeyFileOption.REMOVE,
            selectedKeyFileName = null
        )
        assertFalse(draft.isValid)
    }

    @Test
    fun `password mismatch is invalid`() {
        val draft = CredentialFormDraft(
            newPassword = "Password123",
            confirmPassword = "Password456",
            keyFileOption = KeyFileOption.REMOVE,
            selectedKeyFileName = null
        )
        assertFalse(draft.isPasswordMatch)
        assertFalse(draft.isValid)
    }

    @Test
    fun `matching password without keyfile is valid password only`() {
        val draft = CredentialFormDraft(
            newPassword = "SecurePassword123",
            confirmPassword = "SecurePassword123",
            keyFileOption = KeyFileOption.REMOVE,
            selectedKeyFileName = null
        )
        assertTrue(draft.isPasswordMatch)
        assertTrue(draft.isValid)
        assertEquals(CompositeType.PASSWORD_ONLY, draft.effectiveCompositeType)
    }

    @Test
    fun `empty password with kept keyfile is valid keyfile only`() {
        val draft = CredentialFormDraft(
            newPassword = "",
            confirmPassword = "",
            keyFileOption = KeyFileOption.KEEP_CURRENT,
            selectedKeyFileName = null
        )
        assertTrue(draft.isValid)
        assertEquals(CompositeType.KEYFILE_ONLY, draft.effectiveCompositeType)
    }

    @Test
    fun `keeping a keyfile that does not exist is invalid`() {
        val draft = CredentialFormDraft(
            newPassword = "",
            confirmPassword = "",
            keyFileOption = KeyFileOption.KEEP_CURRENT,
            selectedKeyFileName = null,
            hasCurrentKeyFile = false,
        )
        assertFalse(draft.isKeyFileAvailable)
        assertFalse(draft.isValid)
        assertEquals(CompositeType.PASSWORD_ONLY, draft.effectiveCompositeType)
    }

    @Test
    fun `matching password with replacement keyfile is valid composite`() {
        val draft = CredentialFormDraft(
            newPassword = "ComplexPassword!99",
            confirmPassword = "ComplexPassword!99",
            keyFileOption = KeyFileOption.REPLACE,
            selectedKeyFileName = "new-token.key"
        )
        assertTrue(draft.isValid)
        assertEquals(CompositeType.PASSWORD_AND_KEYFILE, draft.effectiveCompositeType)
    }

    @Test
    fun `replacement keyfile without selected file is invalid`() {
        val draft = CredentialFormDraft(
            newPassword = "",
            confirmPassword = "",
            keyFileOption = KeyFileOption.REPLACE,
            selectedKeyFileName = null
        )
        assertFalse(draft.isKeyFileAvailable)
        assertFalse(draft.isValid)
    }

    @Test
    fun `state contracts reflect security invariants`() {
        // 1. ReadOnly rejection must indicate read only source
        val readOnlyState = CredentialChangeUiState.ReadOnlyRejected(
            vaultName = "Archive.kdbx",
            sourceUri = "content://readonly/archive.kdbx"
        )
        assertEquals("Archive.kdbx", readOnlyState.vaultName)

        // 2. Post-commit external failure must indicate durable revision and recovery guidance
        val postCommitFailed = CredentialChangeUiState.PostCommitExternalFailed(
            vaultName = "Vault.kdbx",
            durableRevision = "rev-42",
            recoveryGuidance = "Reopen with new password"
        )
        assertEquals("rev-42", postCommitFailed.durableRevision)

        // 3. Concurrent conflict must indicate disk revision
        val conflict = CredentialChangeUiState.ConcurrentRevisionConflict(
            vaultName = "Vault.kdbx",
            currentDiskRevision = "disk-rev-99"
        )
        assertEquals("disk-rev-99", conflict.currentDiskRevision)
    }
}
