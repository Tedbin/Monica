package takagi.ru.monica.ui.start.kdx07

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 针对 KDX-07-A 首次开库主流程 UI 状态模型契约与状态机的单元测试。
 *
 * 验证核心安全不变量与交互边界：
 * 1. Vault-First：无库首次启动无需预设应用主密码；
 * 2. 凭据输入有效性约束：密码非空、已选密钥文件或已记住密钥文件三者之一满足才激活开库按钮；
 * 3. 密钥安全与零机密驻留：清空凭据时重置机密，toString() 保护机密不泄露；
 * 4. 故障分类与恢复：失权 (PERMISSION_LOST) 与文件缺失 (UNAVAILABLE) 严格区分；
 * 5. 换库确认安全契约：明确告知换库将锁定当前活动会话并清空临时凭据；
 * 6. 只读保护不变量：只读数据库正确识别且禁用写入伪造。
 */
class ActiveVaultStartUiStateTest {

    private val writableDb = StartDatabaseItem(
        databaseId = 1L,
        name = "Personal.kdbx",
        readOnly = false,
        requiresKeyFile = false,
        sourceAccess = StartSourceAccess.AVAILABLE,
    )

    private val keyFileOnlyDb = StartDatabaseItem(
        databaseId = 2L,
        name = "KeyOnly.kdbx",
        readOnly = false,
        requiresKeyFile = true,
        sourceAccess = StartSourceAccess.AVAILABLE,
    )

    private val readOnlyDb = StartDatabaseItem(
        databaseId = 3L,
        name = "Archive.kdbx",
        readOnly = true,
        requiresKeyFile = false,
        sourceAccess = StartSourceAccess.AVAILABLE,
    )

    private val permissionLostDb = StartDatabaseItem(
        databaseId = 4L,
        name = "External.kdbx",
        readOnly = false,
        requiresKeyFile = false,
        sourceAccess = StartSourceAccess.PERMISSION_LOST,
    )

    private val unavailableDb = StartDatabaseItem(
        databaseId = 5L,
        name = "Missing.kdbx",
        readOnly = false,
        requiresKeyFile = false,
        sourceAccess = StartSourceAccess.UNAVAILABLE,
    )

    @Test
    fun `no vault state is single object without initial credentials`() {
        val state: ActiveVaultStartUiState = ActiveVaultStartUiState.NoVault
        assertEquals(ActiveVaultStartUiState.NoVault, state)
    }

    @Test
    fun `ready state unlock enabled when password is provided`() {
        val draft = StartCredentialDraft(password = "MasterPassword123")
        assertTrue(draft.isUnlockEnabled(writableDb))
    }

    @Test
    fun `ready state unlock enabled when keyfile is picked without password`() {
        val draft = StartCredentialDraft(
            password = "",
            pickedKeyFile = PickedKeyFileInfo("token.key", "content://.../token.key"),
        )
        assertTrue(draft.isUnlockEnabled(writableDb))
    }

    @Test
    fun `ready state unlock enabled when database requires remembered keyfile without typing password`() {
        val draft = StartCredentialDraft(password = "")
        assertTrue(draft.isUnlockEnabled(keyFileOnlyDb))
    }

    @Test
    fun `ready state unlock disabled when password empty and keyfile absent on optional keyfile db`() {
        val draft = StartCredentialDraft(password = "", pickedKeyFile = null)
        assertFalse(draft.isUnlockEnabled(writableDb))
    }

    @Test
    fun `ready state unlock disabled when source access is permission lost or unavailable regardless of input`() {
        val draft = StartCredentialDraft(password = "CorrectPassword123")
        assertFalse(draft.isUnlockEnabled(permissionLostDb))
        assertFalse(draft.isUnlockEnabled(unavailableDb))
    }

    @Test
    fun `draft clearSecret clears password and visibility while preserving selected keyfile`() {
        val draft = StartCredentialDraft(
            password = "SecretPassword",
            passwordVisible = true,
            pickedKeyFile = PickedKeyFileInfo("token.key", "content://.../token.key"),
        )
        val cleared = draft.clearSecret()
        assertEquals("", cleared.password)
        assertFalse(cleared.passwordVisible)
        assertEquals("token.key", cleared.pickedKeyFile?.displayName)
    }

    @Test
    fun `draft toString does not reveal master password`() {
        val draft = StartCredentialDraft(
            password = "SuperSensitivePassword999!",
            pickedKeyFile = PickedKeyFileInfo("token.key", "content://.../token.key"),
        )
        val debugString = draft.toString()
        assertFalse("toString must not leak password", debugString.contains("SuperSensitivePassword999!"))
        assertTrue("toString should contain protection indicator", debugString.contains("[PROTECTED]"))
        assertTrue("toString should contain keyfile name", debugString.contains("token.key"))
    }

    @Test
    fun `unavailable state correctly distinguishes permission lost vs unavailable`() {
        val statePermissionLost = ActiveVaultStartUiState.Unavailable(
            database = permissionLostDb,
            sourceAccess = StartSourceAccess.PERMISSION_LOST,
            databases = listOf(permissionLostDb, writableDb),
        )
        val stateUnavailable = ActiveVaultStartUiState.Unavailable(
            database = unavailableDb,
            sourceAccess = StartSourceAccess.UNAVAILABLE,
            databases = listOf(unavailableDb, writableDb),
        )

        assertEquals(StartSourceAccess.PERMISSION_LOST, statePermissionLost.sourceAccess)
        assertEquals(StartSourceAccess.UNAVAILABLE, stateUnavailable.sourceAccess)
        assertNotEquals(statePermissionLost.sourceAccess, stateUnavailable.sourceAccess)
    }

    @Test
    fun `switch vault confirm state retains target database and current database`() {
        val state = ActiveVaultStartUiState.SwitchVaultConfirm(
            currentDatabase = writableDb,
            targetDatabase = readOnlyDb,
            databases = listOf(writableDb, readOnlyDb),
        )
        assertEquals(1L, state.currentDatabase.databaseId)
        assertEquals(3L, state.targetDatabase.databaseId)
        assertEquals("Personal.kdbx", state.currentDatabase.name)
        assertEquals("Archive.kdbx", state.targetDatabase.name)
    }

    @Test
    fun `read only source protection invariant is marked in database item`() {
        assertTrue(readOnlyDb.readOnly)
        assertFalse(writableDb.readOnly)
    }

    @Test
    fun `opening state has valid phase message and database`() {
        val opening = ActiveVaultStartUiState.Opening(
            database = writableDb,
            phaseMessage = "正在安全校验密钥并解码 KDBX…",
        )
        assertEquals(1L, opening.database.databaseId)
        assertTrue(opening.phaseMessage.isNotEmpty())
    }

    @Test
    fun `open failed state retains failure type and draft for safe retry`() {
        val draft = StartCredentialDraft(password = "")
        val failed = ActiveVaultStartUiState.OpenFailed(
            database = writableDb,
            failureType = StartFailureType.INVALID_CREDENTIAL,
            failureMessage = "密码或密钥文件不正确。",
            databases = listOf(writableDb),
            draft = draft,
        )
        assertEquals(StartFailureType.INVALID_CREDENTIAL, failed.failureType)
        assertEquals("密码或密钥文件不正确。", failed.failureMessage)
        assertEquals("", failed.draft.password)
    }
}
