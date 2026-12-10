package takagi.ru.monica.keepass.kdx07

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KDX-07 session-credential guards.
 *
 * The single-vault flow deliberately keeps the KDBX password out of the
 * registration row, so the existing writer decodes the source with the
 * credential of the live session. These guards pin the boundaries of that
 * hand-off: in-memory only, live-session only, cleared on every lock path.
 */
class ActiveVaultSessionCredentialGuardTest {

    @Test
    fun `runtime holds the credential only for a published session`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt"
        ).readText()

        // Assigned in exactly one place: the Opened branch of open().
        val assignments = Regex("sessionCredential = request\\.credential")
            .findAll(source).count()
        assertEquals(1, assignments)
        val openedBranch = source.indexOf("if (result is ActiveVaultOpenResult.Opened")
        val assignment = source.indexOf("sessionCredential = request.credential")
        assertTrue(openedBranch in 0 until assignment)
        assertTrue(source.contains("internal fun sessionCredentialOverride()"))
        // Gated by the session handle, not liveness: a committed write marks the
        // source revision stale before the artifact is read back.
        assertTrue(source.contains("if (synchronized(this) { session } == null) return null"))
        assertFalse(
            "the credential must not require a live session during read-back",
            source.contains("if (!hasActiveSession()) return null"),
        )
        // Never persisted: no preference, file or database write of the secret.
        listOf(
            "SharedPreferences",
            "DataStore",
            "encryptedPassword",
            "writeText",
            "writeBytes",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultRuntime must not persist the session credential ($forbidden)",
                source.contains(forbidden),
            )
        }
    }

    @Test
    fun `every runtime lock path drops the session credential`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt"
        ).readText()
        val assignments = Regex("sessionCredential = null").findAll(source).count()

        // open-start, scoped terminal failure, rebase failure, lock,
        // main-task removal, screen lock.
        assertTrue("expected at least 6 clear sites, found $assignments", assignments >= 6)
        assertTrue(source.contains("fun lock()"))
        assertTrue(source.contains("fun onMainTaskRemoved()"))
        // Screen lock is routed through the lifecycle listener, which clears the
        // same in-memory credential before the app-wide session flag falls.
        assertTrue(source.contains("lifecycleCoordinator.addScreenLockListener"))
    }

    @Test
    fun `writer request carries the override but never replaces row credentials by default`() {
        val request = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt"
        ).readText()
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()

        assertTrue(request.contains("val passwordOverride: String? = null"))
        assertTrue(request.contains("val keyFileBytesOverride: ByteArray? = null"))
        assertTrue(
            service.contains("passwordOverride = passwordOverride"),
        )
        assertTrue(
            service.contains("keyFileBytesOverride = keyFileBytesOverride"),
        )
        // The row credential remains the default path for every other caller.
        assertTrue(service.contains("val kdbxPassword = passwordOverride ?: (encryptedDbPassword"))
        assertTrue(service.contains("keyFileBytesOverride\n                ?: keyFileUriOverride"))
    }

    @Test
    fun `write bridge sources the override from the live session only`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt"
        ).readText()

        // The bridge receives the credential through the vault seam; it must not
        // reach the runtime singleton or any storage path itself.
        assertTrue(source.contains("credentialProvider()"))
        assertFalse(source.contains("ActiveVaultRuntime.sessionCredentialOverride()"))
        assertTrue(source.contains("passwordOverride = override?.password"))
        assertTrue(source.contains("keyFileBytesOverride = override?.keyFileBytes"))
        // The legacy-state classifier may look at presence of a stored
        // credential, but the writer must never decrypt or reuse it.
        assertFalse(source.contains("decryptData("))
        assertFalse(source.contains("buildCredentials("))
        assertFalse(source.contains("writeText"))
        assertFalse(source.contains("SharedPreferences"))
    }

    @Test
    fun `single vault start never persists the entered credential`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt"
        ).readText()

        assertTrue(source.contains("persistCredential = false"))
        assertTrue(source.contains("keepKeyFileCopy = false"))
        // The typed password is plain remember state, never saved state.
        assertFalse(source.contains("rememberSaveable { mutableStateOf(\"\")"))
        assertFalse(source.contains("SavedStateHandle"))
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
