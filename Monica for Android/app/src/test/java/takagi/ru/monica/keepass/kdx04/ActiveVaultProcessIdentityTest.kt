package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultProcessIdentity

/**
 * KDX-04-C process topology: exactly one process owns the authority and only
 * the IME helper process may bind the reader service.
 */
class ActiveVaultProcessIdentityTest {
    private val packageName = "takagi.ru.monica"

    @Test
    fun `main process must match the package name exactly`() {
        assertTrue(ActiveVaultProcessIdentity.isMainProcess(packageName, packageName))
        assertFalse(
            ActiveVaultProcessIdentity.isMainProcess("$packageName:ime", packageName),
        )
        assertFalse(ActiveVaultProcessIdentity.isMainProcess("$packageName.other", packageName))
        assertFalse(ActiveVaultProcessIdentity.isMainProcess(packageName + " ", packageName))
        assertFalse(ActiveVaultProcessIdentity.isMainProcess(null, packageName))
    }

    @Test
    fun `only the ime helper process is accepted for IPC`() {
        assertTrue(ActiveVaultProcessIdentity.isImeProcess("$packageName:ime", packageName))
        assertFalse(ActiveVaultProcessIdentity.isImeProcess(packageName, packageName))
        assertFalse(
            ActiveVaultProcessIdentity.isImeProcess("$packageName:ime2", packageName),
        )
        assertFalse(
            ActiveVaultProcessIdentity.isImeProcess("other.app:ime", packageName),
        )
        assertFalse(ActiveVaultProcessIdentity.isImeProcess(null, packageName))
    }
}
