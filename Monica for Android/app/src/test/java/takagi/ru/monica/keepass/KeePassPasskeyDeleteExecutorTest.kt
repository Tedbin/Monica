package takagi.ru.monica.keepass

import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import takagi.ru.monica.data.PasskeyEntry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class KeePassPasskeyDeleteExecutorTest {

    @Test
    fun deletePrunesLocalRowWhenVaultAlreadyDroppedTheCredential() = runBlocking {
        val stored = passkey(credentialId = credentialId(seed = 1))
        val bridge = FakeBridge(deleteCount = 0, remaining = listOf(passkey(credentialId = credentialId(seed = 2))))
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(stored) { deleted += it }

        assertTrue(result.isSuccess)
        assertEquals(listOf(stored), deleted)
    }

    @Test
    fun deleteFailsWithoutTouchingLocalRowWhenVaultStillHasTheCredential() = runBlocking {
        val stored = passkey(credentialId = credentialId(seed = 3))
        val bridge = FakeBridge(deleteCount = 0, remaining = listOf(passkey(credentialId = credentialId(seed = 3))))
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(stored) { deleted += it }

        assertTrue(result.isFailure)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun deleteFailsWhenVaultReadBackFails() = runBlocking {
        val bridge = FakeBridge(deleteCount = 0, readFailure = IllegalStateException("decode failed"))
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(passkey()) { deleted += it }

        assertTrue(result.isFailure)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun deleteRemovesLocalRowAfterVaultDeleteSucceeds() = runBlocking {
        val stored = passkey()
        val bridge = FakeBridge(deleteCount = 1)
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(stored) { deleted += it }

        assertTrue(result.isSuccess)
        assertEquals(listOf(stored), deleted)
        assertEquals(1, bridge.deleteCalls)
    }

    @Test
    fun deletePropagatesVaultFailureAndKeepsLocalRow() = runBlocking {
        val bridge = FakeBridge(deleteFailure = IllegalStateException("write failed"))
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(passkey()) { deleted += it }

        assertTrue(result.isFailure)
        assertTrue(deleted.isEmpty())
        assertEquals(0, bridge.readCalls)
    }

    @Test
    fun deleteSkipsVaultForNonKeePassPasskey() = runBlocking {
        val local = passkey(databaseId = null, mode = PasskeyEntry.MODE_LEGACY)
        val bridge = FakeBridge(deleteCount = 0)
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(local) { deleted += it }

        assertTrue(result.isSuccess)
        assertEquals(listOf(local), deleted)
        assertEquals(0, bridge.deleteCalls)
    }

    @Test
    fun deleteMatchesCredentialsAcrossBase64Encodings() = runBlocking {
        val raw = ByteArray(32) { index -> (index + 5).toByte() }
        val standard = Base64.getEncoder().encodeToString(raw)
        val stored = passkey(credentialId = standard)
        val bridge = FakeBridge(
            deleteCount = 0,
            remaining = listOf(passkey(credentialId = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)))
        )
        val deleted = mutableListOf<PasskeyEntry>()

        val result = KeePassPasskeyDeleteExecutor(bridge).delete(stored) { deleted += it }

        assertTrue(result.isFailure)
        assertTrue(deleted.isEmpty())
    }

    private fun credentialId(seed: Int): String = testCredentialId(seed)

    private fun passkey(
        id: Long = 1L,
        credentialId: String = credentialId(seed = 1),
        databaseId: Long? = 7L,
        mode: String = PasskeyEntry.MODE_KEEPASS_COMPAT,
    ): PasskeyEntry = PasskeyEntry(
        id = id,
        credentialId = credentialId,
        rpId = "webauthn.io",
        rpName = "webauthn.io",
        userId = "",
        userName = "monica_test",
        userDisplayName = "monica_test",
        publicKey = "",
        privateKeyAlias = "",
        keepassDatabaseId = databaseId,
        passkeyMode = mode,
    )

    private class FakeBridge(
        private val deleteCount: Int = 0,
        private val remaining: List<PasskeyEntry> = emptyList(),
        private val deleteFailure: Throwable? = null,
        private val readFailure: Throwable? = null,
    ) : KeePassPasskeyDeleteBridge {
        var deleteCalls = 0
            private set
        var readCalls = 0
            private set

        override suspend fun deleteLegacyPasskeys(
            databaseId: Long,
            passkeys: List<PasskeyEntry>
        ): Result<Int> {
            deleteCalls++
            return deleteFailure?.let { Result.failure(it) } ?: Result.success(deleteCount)
        }

        override suspend fun readLegacyPasskeys(databaseId: Long): Result<List<PasskeyEntry>> {
            readCalls++
            return readFailure?.let { Result.failure(it) } ?: Result.success(remaining)
        }
    }
}

private fun testCredentialId(seed: Int): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { index -> (index + seed).toByte() })
