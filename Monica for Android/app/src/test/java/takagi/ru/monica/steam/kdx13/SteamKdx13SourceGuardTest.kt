package takagi.ru.monica.steam.kdx13

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.testing.readSourceText

class SteamKdx13SourceGuardTest {
    @Test
    fun `Steam writes use the existing KDBX writer with the live lease revision`() {
        val bridge = source("app/src/main/java/takagi/ru/monica/steam/data/SteamActiveVaultBridge.kt")

        assertTrue(bridge.contains("KdbxWriteSessionPort"))
        assertTrue(bridge.contains("service.commit("))
        assertTrue(bridge.contains("expectedRevisionToken = lease.sourceRevision"))
        assertTrue(bridge.contains("passwordOverride = credential.password"))
        assertTrue(bridge.contains("keyFileBytesOverride = credential.keyFileBytes"))
        assertTrue(bridge.contains("rebaseAfterCommittedWrite(lease, revision, entries)"))
        assertTrue(bridge.contains("ActiveVaultReadMutationGate.begin()"))
        assertTrue(bridge.contains("read-back-steam-content-mismatch"))
        assertTrue(bridge.contains("SteamExternalMaFileContract.MARKER_VALUE"))
        assertTrue(bridge.contains("memoryProtection = true"))
        assertTrue(bridge.contains("SteamExternalMaFileContract.isMaFile"))
    }

    @Test
    fun `active bridge never depends on SteamDatabase Repository or compatibility encryption`() {
        val bridge = source("app/src/main/java/takagi/ru/monica/steam/data/SteamActiveVaultBridge.kt")
        val access = source("app/src/main/java/takagi/ru/monica/steam/data/SteamVaultAccess.kt")
        val combined = bridge + "\n" + access

        assertFalse(combined.contains("SteamDatabase.getDatabase"))
        assertFalse(combined.contains("SteamAccountRepository("))
        assertFalse(combined.contains("syncKeePassAccountsCache("))
        assertFalse(combined.contains("encryptDataLegacyCompat("))
        assertFalse(combined.contains("getKeePassAccountRecords("))
        assertFalse(combined.contains("FileOutputStream("))
    }

    @Test
    fun `Steam ViewModel fails closed on lock read only and an absent session`() {
        val viewModel = source("app/src/main/java/takagi/ru/monica/steam/ui/SteamViewModel.kt")

        assertTrue(viewModel.contains("SteamActiveVaultBridge.loadAccounts"))
        assertTrue(viewModel.contains("SteamActiveVaultBridge.upsert"))
        assertTrue(viewModel.contains("SteamActiveVaultBridge.delete"))
        assertTrue(viewModel.contains("failClosedForVaultLock"))
        assertTrue(viewModel.contains("requireLiveVaultForNetwork"))
        assertTrue(viewModel.contains("clearedForVaultLock"))
        assertTrue(viewModel.contains("kdx06b_read_only"))
        assertTrue(viewModel.contains("refreshRejection"))
        assertTrue(viewModel.contains("hasLiveSession()"))
        assertFalse(viewModel.contains("localKeePassDatabaseDao().getAllDatabasesSync().firstOrNull"))

        val beforeLocalObserver = viewModel.substringBefore("repository.observeAccounts()")
        assertTrue(beforeLocalObserver.contains("if (!singleVaultMode)"))
    }

    @Test
    fun `Steam API access tokens are never forwarded across redirects`() {
        val client = source("app/src/main/java/takagi/ru/monica/steam/network/SteamApiClient.kt")

        assertTrue(client.contains("private val apiClient = client.newBuilder()"))
        assertTrue(client.contains("followRedirects(false)"))
        assertTrue(client.contains("apiClient.newCall(httpRequest)"))
        assertTrue(client.contains("Steam community redirect blocked"))
        assertTrue(client.contains("api.steampowered.com/"))
    }

    @Test
    fun `Steam QR scanner does not load the local Room account table in single vault mode`() {
        val scanner = source("app/src/main/java/takagi/ru/monica/steam/ui/SteamQrScannerScreen.kt")

        assertTrue(scanner.contains("SteamActiveVaultBridge.loadAccounts()"))
        assertTrue(scanner.indexOf("if (singleVaultMode)") < scanner.indexOf("SteamStorageSource.Local -> repository.getAccounts()"))
    }

    private fun source(path: String): String = projectFile(path).readSourceText()

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!.canonicalFile
        }
        return File(directory, relativePath)
    }
}
