package takagi.ru.monica.passkey.kdx11a

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import java.io.File
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.KeePassDxPasskeyCodec
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault
import takagi.ru.monica.passkey.ActiveVaultPasskeyBridge
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft
import takagi.ru.monica.passkey.ActiveVaultPasskeyFields
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteResult
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-11-A device acceptance on a fictional KDBX.
 *
 * The production bridge and KDBX writer are exercised: creation is verified by
 * reopening the file, discovery returns metadata only, material is read from the
 * committed KDBX, lock fails closed, and a read-only source rejects creation
 * without changing one byte.
 */
@RunWith(AndroidJUnit4::class)
class Kdx11aDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testContext = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private var vault: Kdx04eRegisteredVault? = null
    private var externalRowId: Long? = null
    private var externalFile: File? = null

    @Before
    fun setUp() {
        ActiveVaultRuntime.lock()
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.initialize(targetContext.applicationContext as Application)
        vault = installWritableVault()
    }

    @After
    fun tearDown() {
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.lock()
        externalRowId?.let { id ->
            runBlocking {
                PasswordDatabase.getDatabase(targetContext)
                    .localKeePassDatabaseDao()
                    .deleteDatabaseById(id)
            }
        }
        externalFile?.parentFile?.deleteRecursively()
        vault?.restore(targetContext)
    }

    @Test
    fun createDiscoverReadAndLockUseTheCommittedKdbx() = runBlocking {
        val draft = newDraft()

        val result = ActiveVaultPasskeyBridge.create(draft)
        val created = result as? ActiveVaultPasskeyWriteResult.Created
            ?: error("Expected Created, got $result")

        val entry = decode(vaultFile()).content.group.entries
            .firstOrNull { it.uuid.toString() == created.identity.nativeUuid }
            ?: error("created passkey entry missing from the committed KDBX")
        assertEquals(ActiveVaultPasskeyFields.ITEM_TYPE_VALUE, entry.fields["MonicaItemType"]?.content)
        assertNotNull(entry.fields[KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY])
        assertFalse(
            "KDBX passkey must not reference the device-protected cache",
            entry.fields[KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY]?.content.orEmpty()
                .startsWith("monica-passkey-key-ref-v1:"),
        )

        val candidates = when (
            val listed = ActiveVaultPasskeyBridge.discover(draft.rpId, emptySet())
        ) {
            is ActiveVaultReadResult.Success -> listed.value
            is ActiveVaultReadResult.Failure -> error("Discovery failed: ${listed.failure}")
        }
        val candidate = candidates.single { it.credentialId == draft.credentialId }
        assertEquals(draft.userName, candidate.userName)
        assertFalse(candidate.toString().contains("PRIVATE KEY"))

        val material = when (
            val read = ActiveVaultPasskeyBridge.readMaterial(created.identity.uiKey)
        ) {
            is ActiveVaultReadResult.Success -> read.value
            is ActiveVaultReadResult.Failure -> error("Material read failed: ${read.failure}")
        }
        assertEquals(draft.credentialId, material.credentialId)
        assertTrue(material.privateKeyPem.contains("BEGIN PRIVATE KEY"))

        ActiveVaultRuntime.lock()

        val lockedDiscovery = ActiveVaultPasskeyBridge.discover(draft.rpId, emptySet())
        assertTrue(
            "locked discovery must fail closed",
            lockedDiscovery is ActiveVaultReadResult.Failure &&
                lockedDiscovery.failure == ActiveVaultFailure.Locked,
        )
        val lockedRead = ActiveVaultPasskeyBridge.readMaterial(created.identity.uiKey)
        assertTrue(
            "locked material read must fail closed",
            lockedRead is ActiveVaultReadResult.Failure &&
                lockedRead.failure == ActiveVaultFailure.Locked,
        )
    }

    @Test
    fun readOnlySourceRejectsCreationAndLeavesTheFileUnchanged() = runBlocking {
        val file = installExternalReadOnlyVault()
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.lock()
        val opened = VaultContentReads.active.openForHome(
            databaseId = requireNotNull(externalRowId),
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("read-only fixture did not open: $opened", opened is ActiveVaultOpenResult.Opened)
        val before = file.readBytes()

        val result = ActiveVaultPasskeyBridge.create(newDraft())

        val rejected = result as? ActiveVaultPasskeyWriteResult.Rejected
            ?: error("Expected Rejected, got $result")
        assertEquals(ActiveVaultWriteIdentityFailure.ReadOnly, rejected.failure)
        assertTrue(
            "read-only creation changed the source file",
            before.contentEquals(file.readBytes()),
        )
    }

    private fun newDraft(): ActiveVaultPasskeyDraft {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(256)
        val pair = generator.generateKeyPair()
        val credentialId = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { index -> (index + 41).toByte() })
        return ActiveVaultPasskeyDraft(
            credentialId = credentialId,
            rpId = RP_ID,
            rpName = "KDX11A Device RP",
            userId = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("kdx11a-device-user".toByteArray()),
            userName = "kdx11a-device@example.invalid",
            userDisplayName = "KDX11A Device User",
            publicKeyAlgorithm = PasskeyEntry.ALGORITHM_ES256,
            publicKey = Base64.getEncoder().encodeToString(pair.public.encoded),
            privateKeyPkcs8Base64 = Base64.getEncoder().encodeToString(pair.private.encoded),
            isDiscoverable = true,
            backupEligible = true,
            backupState = true,
        )
    }

    private fun installWritableVault(): Kdx04eRegisteredVault {
        val installed = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = testContext.assets,
            fixture = FIXTURE,
            name = VAULT_NAME,
        )
        runBlocking {
            val dao = PasswordDatabase.getDatabase(targetContext).localKeePassDatabaseDao()
            val row = requireNotNull(dao.getDatabaseById(installed.id))
            dao.updateDatabase(
                row.copy(
                    encryptedPassword = SecurityManager(targetContext)
                        .encryptData(FIXTURE_PASSWORD),
                )
            )
        }
        val opened = VaultContentReads.active.openForHome(
            databaseId = installed.id,
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("writable fixture did not open: $opened", opened is ActiveVaultOpenResult.Opened)
        return installed
    }

    private fun installExternalReadOnlyVault(): File {
        val directory = File(targetContext.filesDir, "kdx11a-readonly/${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val file = File(directory, FIXTURE)
        testContext.assets.open("kdx04/$FIXTURE").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val dao = PasswordDatabase.getDatabase(targetContext).localKeePassDatabaseDao()
        val id = runBlocking {
            dao.insertDatabase(
                LocalKeePassDatabase(
                    name = "KDX11A read-only fixture",
                    filePath = Uri.fromFile(file).toString(),
                    storageLocation = KeePassStorageLocation.EXTERNAL,
                    sourceType = KeePassDatabaseSourceType.LOCAL_DOCUMENT_URI,
                    isOfflineAvailable = true,
                )
            )
        }
        check(id > 0L) { "external read-only row was not inserted" }
        externalRowId = id
        externalFile = file
        return file
    }

    private fun vaultFile(): File = requireNotNull(vault).file

    private fun decode(file: File): KeePassDatabase = KeePassDatabase.decode(
        file.inputStream(),
        Credentials.from(EncryptedValue.fromString(FIXTURE_PASSWORD)),
        contentParser = KeePassCodecSupport.contentParser,
        cipherProviders = KeePassCodecSupport.cipherProviders,
    )

    private companion object {
        const val FIXTURE = "password.kdbx"
        const val FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX11A device fixture"
        const val RP_ID = "device.example.invalid"
    }
}
