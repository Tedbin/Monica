package takagi.ru.monica.passkey.kdx11b

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault
import takagi.ru.monica.passkey.ActiveVaultPasskeyBridge
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft
import takagi.ru.monica.passkey.ActiveVaultPasskeyFields
import takagi.ru.monica.passkey.ActiveVaultPasskeySignFailure
import takagi.ru.monica.passkey.ActiveVaultPasskeySignRequest
import takagi.ru.monica.passkey.ActiveVaultPasskeySignResult
import takagi.ru.monica.passkey.ActiveVaultPasskeySignSession
import takagi.ru.monica.passkey.ActiveVaultPasskeySignStartResult
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteResult
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-11-B device acceptance on fictional KDBX files.
 *
 * Exercises the production bridge: signing and verifying a real assertion,
 * explicit publication, lock/cancel/switch revocation, and read-only signing
 * without source or Room-statistics changes.
 */
@RunWith(AndroidJUnit4::class)
class Kdx11bDeviceTest {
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
    fun signsVerifiesAndPublishesWithinTheLiveSession() = runBlocking {
        val draft = newDraft()
        val created = ActiveVaultPasskeyBridge.create(draft) as ActiveVaultPasskeyWriteResult.Created
        val session = begin(created.identity.uiKey)

        val signed = ActiveVaultPasskeyBridge.sign(session, request(draft.rpId))
        val assertion = (signed as? ActiveVaultPasskeySignResult.Signed)?.assertion
            ?: error("Expected Signed, got $signed")
        assertSignatureVerifies(assertion, draft.publicKey)
        assertArrayEquals(
            MessageDigest.getInstance("SHA-256").digest(draft.rpId.toByteArray()),
            assertion.authenticatorData.copyOfRange(0, 32),
        )
        val flags = assertion.authenticatorData[32].toInt() and 0xff
        assertEquals(0x01, flags and 0x01)
        assertEquals(0x04, flags and 0x04)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0),
            assertion.authenticatorData.copyOfRange(33, 37),
        )
        assertFalse(assertion.toWebAuthnResponseJson().contains("PRIVATE KEY"))

        var delivered = false
        assertNull(
            ActiveVaultPasskeyBridge.publish(session, assertion.credentialId) {
                delivered = true
            }
        )
        assertTrue(delivered)

        ActiveVaultPasskeyBridge.completeSigning(session)
        assertRejected(
            ActiveVaultPasskeyBridge.sign(session, request(draft.rpId)),
            ActiveVaultPasskeySignFailure.RequestCompleted,
        )
        var lateDelivered = false
        assertNotNull(
            ActiveVaultPasskeyBridge.publish(session, assertion.credentialId) {
                lateDelivered = true
            }
        )
        assertFalse(lateDelivered)
    }

    @Test
    fun lockAfterBeginFailsClosedAndDoesNotPublish() = runBlocking {
        val draft = newDraft()
        val created = ActiveVaultPasskeyBridge.create(draft) as ActiveVaultPasskeyWriteResult.Created
        val session = begin(created.identity.uiKey)

        ActiveVaultRuntime.lock()

        assertRejected(
            ActiveVaultPasskeyBridge.sign(session, request(draft.rpId)),
            ActiveVaultPasskeySignFailure.Locked,
        )
        var delivered = false
        assertNotNull(
            ActiveVaultPasskeyBridge.publish(session, created.identity.uiKey) {
                delivered = true
            }
        )
        assertFalse(delivered)
    }

    @Test
    fun cancelAfterBeginFailsClosed() = runBlocking {
        val draft = newDraft()
        val created = ActiveVaultPasskeyBridge.create(draft) as ActiveVaultPasskeyWriteResult.Created
        val session = begin(created.identity.uiKey)
        ActiveVaultPasskeyBridge.cancelSigning(session)

        assertRejected(
            ActiveVaultPasskeyBridge.sign(session, request(draft.rpId)),
            ActiveVaultPasskeySignFailure.RequestCancelled,
        )
    }

    @Test
    fun vaultSwitchAfterBeginFailsClosed() = runBlocking {
        val draft = newDraft()
        val created = ActiveVaultPasskeyBridge.create(draft) as ActiveVaultPasskeyWriteResult.Created
        val session = begin(created.identity.uiKey)

        val external = installExternalReadOnlyVault()
        VaultContentReads.active.resetForTesting()
        val opened = VaultContentReads.active.openForHome(
            databaseId = requireNotNull(externalRowId),
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("second vault did not open: $opened", opened is ActiveVaultOpenResult.Opened)

        assertRejected(
            ActiveVaultPasskeyBridge.sign(session, request(draft.rpId)),
            ActiveVaultPasskeySignFailure.Locked,
        )
        var delivered = false
        assertNotNull(
            ActiveVaultPasskeyBridge.publish(session, created.identity.uiKey) {
                delivered = true
            }
        )
        assertFalse(delivered)
    }

    @Test
    fun readOnlySourceSignsWithoutChangingSourceOrRoomStatistics() = runBlocking {
        val draft = newDraft()
        val (file, uiKey) = installExternalReadOnlyVaultWithPasskey(draft)
        VaultContentReads.active.resetForTesting()
        val opened = VaultContentReads.active.openForHome(
            databaseId = requireNotNull(externalRowId),
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("read-only vault did not open: $opened", opened is ActiveVaultOpenResult.Opened)

        val beforeBytes = file.readBytes()
        val beforeRoom = roomPasskeys().size
        val session = begin(uiKey)

        val signed = ActiveVaultPasskeyBridge.sign(session, request(draft.rpId))
        val assertion = (signed as? ActiveVaultPasskeySignResult.Signed)?.assertion
            ?: error("Expected read-only Signed, got $signed")
        assertSignatureVerifies(assertion, draft.publicKey)

        var delivered = false
        assertNull(
            ActiveVaultPasskeyBridge.publish(session, assertion.credentialId) {
                delivered = true
            }
        )
        assertTrue(delivered)

        assertTrue(
            "read-only signing changed the source file",
            beforeBytes.contentEquals(file.readBytes()),
        )
        val afterRoom = roomPasskeys()
        assertEquals(beforeRoom, afterRoom.size)
        assertTrue(
            "read-only signing wrote a Room passkey row",
            afterRoom.none { it.credentialId == draft.credentialId },
        )
    }

    private fun begin(uiKey: String): ActiveVaultPasskeySignSession =
        when (val started = ActiveVaultPasskeyBridge.beginSigning(uiKey)) {
            is ActiveVaultPasskeySignStartResult.Started -> started.session
            is ActiveVaultPasskeySignStartResult.Failed ->
                error("Expected signing session, got ${started.failure}")
        }

    private fun request(rpId: String): ActiveVaultPasskeySignRequest =
        ActiveVaultPasskeySignRequest(
            rpId = rpId,
            challenge = "kdx11b-device-challenge",
            origin = "https://$rpId",
            requestOrigin = "https://$rpId",
            callingOrigin = null,
            clientDataHash = null,
            androidPackageName = "takagi.ru.monica.test",
            userVerification = "required",
            userVerified = true,
        )

    private fun assertRejected(
        result: ActiveVaultPasskeySignResult,
        expected: ActiveVaultPasskeySignFailure,
    ) {
        val rejected = result as? ActiveVaultPasskeySignResult.Rejected
            ?: error("Expected Rejected($expected), got $result")
        assertEquals(expected, rejected.failure)
    }

    private fun assertSignatureVerifies(
        assertion: takagi.ru.monica.passkey.ActiveVaultPasskeyAssertion,
        publicKeyBase64: String,
    ) {
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64))
        )
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(assertion.authenticatorData + assertion.clientDataHash)
        }
        assertTrue("signature did not verify", verifier.verify(assertion.signature))
    }

    private fun roomPasskeys(): List<PasskeyEntry> = runBlocking {
        PasswordDatabase.getDatabase(targetContext).passkeyDao().getAllPasskeysSync()
    }

    private fun newDraft(): ActiveVaultPasskeyDraft {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(256)
        val pair = generator.generateKeyPair()
        val credentialId = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { index -> (index + 71).toByte() })
        return ActiveVaultPasskeyDraft(
            credentialId = credentialId,
            rpId = RP_ID,
            rpName = "KDX11B Device RP",
            userId = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("kdx11b-device-user".toByteArray()),
            userName = "kdx11b-device@example.invalid",
            userDisplayName = "KDX11B Device User",
            publicKeyAlgorithm = PasskeyEntry.ALGORITHM_ES256,
            publicKey = Base64.getEncoder().encodeToString(pair.public.encoded),
            privateKeyPkcs8Base64 = Base64.getEncoder().encodeToString(pair.private.encoded),
            isDiscoverable = true,
            isUserVerificationRequired = true,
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
        val directory = File(targetContext.filesDir, "kdx11b-readonly/${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val file = File(directory, FIXTURE)
        testContext.assets.open("kdx04/$FIXTURE").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        registerExternal(file)
        return file
    }

    private fun installExternalReadOnlyVaultWithPasskey(
        draft: ActiveVaultPasskeyDraft,
    ): Pair<File, String> {
        val directory = File(targetContext.filesDir, "kdx11b-readonly/${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val file = File(directory, FIXTURE)
        val seedUuid = UUID.nameUUIDFromBytes("kdx11b-device-seed".toByteArray())
        testContext.assets.open("kdx04/$FIXTURE").use { input ->
            val database = KeePassDatabase.decode(
                input,
                Credentials.from(EncryptedValue.fromString(FIXTURE_PASSWORD)),
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
            val updated = KeePassNativeManagement.createEntry(
                database = database,
                targetGroupUuid = database.content.group.uuid,
                fields = ActiveVaultPasskeyFields.create(draft),
                entryUuid = seedUuid,
            )
            ByteArrayOutputStream().use { output ->
                updated.encode(output, random = SecureRandom())
                file.writeBytes(output.toByteArray())
            }
        }
        val rowId = registerExternal(file)
        val uiKey = requireNotNull(
            ActiveVaultContentId.of(rowId, seedUuid.toString())
        ).uiKey
        return file to uiKey
    }

    private fun registerExternal(file: File): Long {
        val dao = PasswordDatabase.getDatabase(targetContext).localKeePassDatabaseDao()
        val id = runBlocking {
            dao.insertDatabase(
                LocalKeePassDatabase(
                    name = "KDX11B read-only fixture",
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
        return id
    }

    private companion object {
        const val FIXTURE = "password.kdbx"
        const val FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX11B device fixture"
        const val RP_ID = "device.kdx11b.example.invalid"
    }
}
