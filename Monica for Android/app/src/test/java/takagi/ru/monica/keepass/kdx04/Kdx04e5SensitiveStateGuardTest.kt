package takagi.ru.monica.keepass.kdx04

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KDX-04-E-5 source guards for boundaries that cannot be asserted through a
 * JVM object graph: Compose saved instance state and the credential ownership
 * contract of the KDBX codec.
 */
class Kdx04e5SensitiveStateGuardTest {
    @Test
    fun `unlock password is not persisted in saved instance state`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultUnlockActivity.kt",
        ).readText()
        assertTrue(source.contains("var password by remember { mutableStateOf(\"\") }"))
        assertFalse(source.contains("var password by rememberSaveable"))
    }

    @Test
    fun `ime generated password is not persisted in saved instance state`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodUi.kt",
        ).readText()
        assertTrue(source.contains("var generatedPassword by remember {"))
        assertFalse(source.contains("var generatedPassword by rememberSaveable"))
        assertTrue(source.contains("var length by rememberSaveable"))
    }

    @Test
    fun `key file bytes are copied before kotpass takes ownership`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt",
        ).readText()
        assertTrue(
            "KeyFileOnly must copy the buffer before Credentials.from",
            source.contains("Credentials.from(requireNotNull(keyFileBytes).copyOf())"),
        )
        assertTrue(
            "PasswordAndKeyFile must copy the buffer before Credentials.from",
            source.contains("requireNotNull(keyFileBytes).copyOf()"),
        )
        assertTrue(source.contains("keyFileBytes?.fill(0)"))
    }

    @Test
    fun `ime lease reads fail closed on binder transport loss`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt",
        ).readText()
        assertTrue(source.contains("internal fun isLeaseTransportFailure"))
        assertTrue(source.contains("error is RemoteException"))
        assertTrue(
            "detail, OTP, wallet and status reads must all call handleReaderFailure",
            Regex("handleReaderFailure\\(").findAll(source).count() >= 5,
        )
        assertTrue(source.contains("withContext(Dispatchers.Main.immediate) { loseLease() }"))
    }

    @Test
    fun `ime lease loss drops the clear-all undo cache`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt",
        ).readText()
        val leaseLost = source.substringAfter("private fun handleLeaseLost()")
            .substringBefore("private fun handleScreenOff()")
        assertTrue(leaseLost.contains("clearPendingDeleteUndo()"))
        val screenOff = source.substringAfter("private fun handleScreenOff()")
            .substringBefore("private fun scheduleVaultLeaseRelease()")
        assertTrue(screenOff.contains("clearPendingDeleteUndo()"))
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
