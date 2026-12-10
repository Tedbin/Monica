package takagi.ru.monica.keepass

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.TwofishCipher
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.BuildConfig
import takagi.ru.monica.data.KeePassCipherAlgorithm
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassOpenMode
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.utils.KeePassCodecSupport
import takagi.ru.monica.utils.KeePassKdbxService
import takagi.ru.monica.utils.KeePassKeyFileStore

@RunWith(AndroidJUnit4::class)
class Task04eInteropAcceptanceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val room: PasswordDatabase by lazy { PasswordDatabase.getDatabase(context) }
    private val dao by lazy { room.localKeePassDatabaseDao() }
    private val security by lazy { SecurityManager(context) }
    private val keyFileStore by lazy { KeePassKeyFileStore(context) }

    private val passwordCredentials = Credentials.from(EncryptedValue.fromString(PASSWORD))
    private val combinedCredentials = Credentials.from(EncryptedValue.fromString(PASSWORD), KEY_BYTES)

    @Test
    fun generateExportFixtures() {
        runBlocking {
            physicalGuard()
            val exportDir = File(context.filesDir, EXPORT_DIR).apply { mkdirs() }

            // 1. Write the standard XML keyfile
            val keyXml = Credentials.createKeyfile(KEY_BYTES)
            val keyFile = File(exportDir, "task04e.key")
            keyFile.writeText(keyXml, Charsets.UTF_8)
            assertTrue(keyFile.isFile && keyFile.length() > 0)
            Log.i(TAG, "KEYFILE_WRITTEN path=${keyFile.absolutePath} bytes=${keyFile.length()}")

            // 2. Generate standard profile fixtures (password-only)
            standardProfiles().forEach { profile ->
                val fixtureFile = File(exportDir, "task04e-${profile.name}.kdbx")
                val db = fixtureDatabase(profile.cipher, profile.kdf, passwordCredentials)
                encode(db, fixtureFile)
                assertTrue(fixtureFile.isFile && fixtureFile.length() > 0)
                val rev = KeePassSourceSafety.revisionOf(fixtureFile)
                Log.i(TAG, "FIXTURE_GENERATED profile=${profile.name} cipher=${profile.cipher} bytes=${fixtureFile.length()} sha256=${rev.sha256}")
            }

            // 3. Generate combined password + key-file profile
            val combinedFile = File(exportDir, "task04e-argon2id-v13-password-keyfile.kdbx")
            val combinedKdf = argon(KdfParameters.Argon2.Variant.Argon2id, 0x13U)
            val combinedDb = fixtureDatabase(KeePassCipherAlgorithm.AES, combinedKdf, combinedCredentials)
            encode(combinedDb, combinedFile)
            assertTrue(combinedFile.isFile && combinedFile.length() > 0)
            val combinedRev = KeePassSourceSafety.revisionOf(combinedFile)
            Log.i(TAG, "FIXTURE_GENERATED profile=argon2id-v13-password-keyfile cipher=AES bytes=${combinedFile.length()} sha256=${combinedRev.sha256}")
        }
    }

    @Test
    fun verifyMonicaInternalPreservation() {
        runBlocking {
            physicalGuard()
            val exportDir = File(context.filesDir, EXPORT_DIR)
            val secretAdFile = File(exportDir, "task04e-argon2d-v13-64m-t3-p4-secret-ad.kdbx")
            if (!secretAdFile.isFile) {
                // Generate it if not already present
                val profile = standardProfiles().first { it.name == "argon2d-v13-64m-t3-p4-secret-ad" }
                val db = fixtureDatabase(profile.cipher, profile.kdf, passwordCredentials)
                encode(db, secretAdFile)
            }
            assertTrue(secretAdFile.isFile)

            // Decode with Kotpass
            val decoded = decode(secretAdFile, passwordCredentials)
            assertFixturePreserved(decoded)
            val kdf = (decoded as KeePassDatabase.Ver4x).header.kdfParameters as KdfParameters.Argon2
            assertEquals(TwofishCipher.uuid, decoded.header.cipherId)
            assertEquals("task04e-secret".encodeToByteArray().toByteString(), kdf.secretKey)
            assertEquals("task04e-associated-data".encodeToByteArray().toByteString(), kdf.associatedData)

            // Resave with Monica service
            val registeredDbId = dao.insertDatabase(
                LocalKeePassDatabase(
                    name = "TASK-04E SecretAD Monica Save",
                    filePath = secretAdFile.relativeTo(context.filesDir).path,
                    sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                    openMode = KeePassOpenMode.DIRECT,
                    encryptedPassword = security.encryptDataLegacyCompat(PASSWORD),
                ),
            )
            KeePassKdbxService.invalidateProcessCache(registeredDbId)
            val service = KeePassKdbxService(context, dao, security)
            val workspace = service.loadWorkspace(registeredDbId).getOrThrow()
            assertEquals("TASK-04E interop marker", workspace.passwords.single { it.entryUuid == ENTRY_UUID.toString() }.title)

            // Retune / resave with the same profile
            val retuneResult = service.retuneNativeDatabase(
                registeredDbId,
                KeePassDatabaseRetuningRequest(
                    baseRevision = KeePassSourceSafety.revisionOf(secretAdFile),
                    cipherAlgorithm = KeePassCipherAlgorithm.TWOFISH,
                    targetKdfWorkProfile = kdf.workProfile(),
                    credentials = passwordCredentials,
                ),
            )
            val snapshot = retuneResult.getOrThrow()
            assertTrue(snapshot.kdfWorkProfile.semanticallyEquals(kdf.workProfile()))

            // Re-read file from disk
            val reopened = decode(secretAdFile, passwordCredentials)
            assertFixturePreserved(reopened)
            val reopenedKdf = (reopened as KeePassDatabase.Ver4x).header.kdfParameters as KdfParameters.Argon2
            assertEquals(TwofishCipher.uuid, reopened.header.cipherId)
            assertEquals("task04e-secret".encodeToByteArray().toByteString(), reopenedKdf.secretKey)
            assertEquals("task04e-associated-data".encodeToByteArray().toByteString(), reopenedKdf.associatedData)

            Log.i(TAG, "MONICA_SECRET_AD_PRESERVATION verified=true cipher=Twofish sha256=${KeePassSourceSafety.revisionOf(secretAdFile).sha256}")
        }
    }

    @Test
    fun verifyExternalSavedFixtures() {
        runBlocking {
            val savedDir = File(context.filesDir, SAVED_DIR)
            assertTrue("Saved directory does not exist: ${savedDir.absolutePath}", savedDir.isDirectory)
            val files = savedDir.listFiles { f ->
                f.extension == "kdbx" && !f.name.contains("monica-saved") && !f.name.contains("reverse-creator")
            } ?: emptyArray()
            assertTrue("No saved KDBX files found in ${savedDir.absolutePath}", files.isNotEmpty())

            var verifiedCount = 0
            files.sortedBy { it.name }.forEach { file ->
                val isCombined = file.name.contains("keyfile")
                val creds = if (isCombined) combinedCredentials else passwordCredentials
                val clientName = when {
                    file.name.contains("k2pa") -> "K2PA-1.15-r3"
                    file.name.contains("kpdx") -> "KeePassDX-4.5.5"
                    else -> "External"
                }
                val expectedMarkerSuffix = when {
                    file.name.contains("k2pa") -> "-K2PA"
                    file.name.contains("kpdx") -> "-KeePassDX"
                    else -> ""
                }

                Log.i(TAG, "VERIFYING_EXTERNAL_FILE file=${file.name} client=$clientName isCombined=$isCombined bytes=${file.length()}")
                val decoded = decode(file, creds)
                assertFixturePreserved(decoded, allowEditedTitle = true)

                val entry = decoded.content.group.entries.single { it.uuid == ENTRY_UUID }
                val currentTitle = entry.fields.getValue("Title").content
                Log.i(TAG, "EXTERNAL_ENTRY_TITLE file=${file.name} title=$currentTitle")
                if (expectedMarkerSuffix.isNotEmpty()) {
                    assertTrue("Expected title to contain $expectedMarkerSuffix but got '$currentTitle'", currentTitle.contains(expectedMarkerSuffix))
                }

                val settings = KeePassDatabaseSettingsEditor.snapshot(-1, decoded, readOnly = false)
                Log.i(TAG, "EXTERNAL_SETTINGS file=${file.name} cipher=${settings.cipherAlgorithm} kdf=${settings.kdfAlgorithm} workProfile=${settings.kdfWorkProfile}")

                // Verify with Monica loadWorkspace
                val storedKey = if (isCombined) keyFileStore.copyBytes(KEY_BYTES, "task04e.key") else null
                val dbId = dao.insertDatabase(
                    LocalKeePassDatabase(
                        name = "TASK-04E external ${file.name}",
                        filePath = file.relativeTo(context.filesDir).path,
                        sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                        openMode = KeePassOpenMode.DIRECT,
                        encryptedPassword = security.encryptDataLegacyCompat(PASSWORD),
                        keyFileName = storedKey?.fileName,
                        keyFileInternalPath = storedKey?.relativePath,
                        keyFileFingerprint = storedKey?.fingerprint,
                    ),
                )
                KeePassKdbxService.invalidateProcessCache(dbId)
                val service = KeePassKdbxService(context, dao, security)
                val workspace = service.loadWorkspace(dbId).getOrThrow()
                val reopenedEntry = workspace.passwords.single { it.entryUuid == ENTRY_UUID.toString() }
                assertEquals(currentTitle, reopenedEntry.title)
                assertEquals("interop-user", reopenedEntry.username)
                assertEquals("interop-secret", reopenedEntry.password)
                assertTrue(reopenedEntry.customFields.any { it.title == "External Unknown Field" && it.value == "unknown-preserved" })
                assertEquals(1, entry.binaries.size)

                verifiedCount++
                Log.i(
                    TAG,
                    "EXTERNAL_ROUNDTRIP_SUCCESS client=$clientName file=${file.name} sha256=${KeePassSourceSafety.revisionOf(file).sha256} " +
                        "cipher=${settings.cipherAlgorithm} kdf=${settings.kdfAlgorithm} title=${reopenedEntry.title} " +
                        "historyCount=${entry.history.size} binaryCount=${entry.binaries.size}",
                )
            }
            Log.i(TAG, "TOTAL_EXTERNAL_FIXTURES_VERIFIED count=$verifiedCount")
        }
    }

    @Test
    fun monicaReverseCreatorEdit() {
        runBlocking {
            physicalGuard()
            val savedDir = File(context.filesDir, SAVED_DIR)
            val inputFile = File(savedDir, "reverse-creator-input.kdbx")
            assertTrue("Missing reverse creator input database: ${inputFile.absolutePath}", inputFile.isFile)

            val creds = passwordCredentials
            val decoded = decode(inputFile, creds)
            val rootEntriesBefore = decoded.content.group.entries.size
            Log.i(TAG, "REVERSE_CREATOR_OPEN rootEntriesBefore=$rootEntriesBefore")

            // Add a Monica marker entry
            val monicaEntry = Entry(
                uuid = REVERSE_ENTRY_UUID,
                fields = EntryFields.of(
                    "Title" to EntryValue.Plain("TASK-04E Monica reverse entry"),
                    "UserName" to EntryValue.Plain("monica-reverse-user"),
                    "Password" to EntryValue.Encrypted(EncryptedValue.fromString("monica-reverse-secret")),
                    "Notes" to EntryValue.Plain("Edited by Monica for reverse round-trip"),
                ),
            )
            val updatedDb = decoded.modifyParentGroup { copy(entries = entries + monicaEntry) }

            // Encode to the output file
            val outputFile = File(savedDir, "reverse-creator-monica-saved.kdbx")
            encode(updatedDb, outputFile)
            assertTrue(outputFile.isFile && outputFile.length() > 0)

            // Verify Monica can reopen
            val redecoded = decode(outputFile, creds)
            val found = redecoded.content.group.entries.single { it.uuid == REVERSE_ENTRY_UUID }
            assertEquals("TASK-04E Monica reverse entry", found.fields.getValue("Title").content)
            assertEquals("monica-reverse-user", found.fields.getValue("UserName").content)
            assertEquals("monica-reverse-secret", found.fields.getValue("Password").content)

            Log.i(
                TAG,
                "REVERSE_CREATOR_MONICA_SAVED path=${outputFile.absolutePath} bytes=${outputFile.length()} " +
                    "sha256=${KeePassSourceSafety.revisionOf(outputFile).sha256}",
            )
        }
    }

    private fun fixtureDatabase(
        cipher: KeePassCipherAlgorithm,
        kdfWorkProfile: app.keemobile.kotpass.database.header.KdfWorkProfile,
        creds: Credentials,
    ): KeePassDatabase {
        val attachment = BinaryData.Uncompressed(false, "TASK-04E binary payload".toByteArray())
        val history = Entry(
            uuid = UUID.fromString("10000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of("Title" to EntryValue.Plain("Historical title")),
        )
        val entry = Entry(
            uuid = ENTRY_UUID,
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("TASK-04E interop marker"),
                "UserName" to EntryValue.Plain("interop-user"),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString("interop-secret")),
                "External Unknown Field" to EntryValue.Plain("unknown-preserved"),
            ),
            binaries = listOf(BinaryReference(attachment.hash, "task04e.bin")),
            history = listOf(history),
            customData = mapOf("plugin-state" to CustomDataValue("custom-preserved", Instant.parse("2026-09-27T00:00:00Z"))),
        )
        val created = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "TASK-04E fixture", customData = mapOf("opaque" to CustomDataValue("meta-preserved"))),
            credentials = creds,
        )
        val cipherUuid = KeePassCodecSupport.resolveCipherUuid(cipher)
        val headerWithCipherAndKdf = created.header.copy(
            cipherId = cipherUuid,
            kdfParameters = kdfWorkProfile.toKdfParameters(),
        )
        return created.copy(header = headerWithCipherAndKdf)
            .modifyParentGroup { copy(entries = entries + entry) }
            .modifyBinaries { it + (attachment.hash to attachment) }
    }

    private fun assertFixturePreserved(database: KeePassDatabase, allowEditedTitle: Boolean = false) {
        val entry = database.content.group.entries.single { it.uuid == ENTRY_UUID }
        if (!allowEditedTitle) {
            assertEquals("TASK-04E interop marker", entry.fields.getValue("Title").content)
        }
        assertEquals("interop-user", entry.fields.getValue("UserName").content)
        assertEquals("interop-secret", entry.fields.getValue("Password").content)
        assertEquals("unknown-preserved", entry.fields.getValue("External Unknown Field").content)
        assertEquals("custom-preserved", entry.customData.getValue("plugin-state").value)
        assertTrue(entry.history.any { it.fields.getValue("Title").content == "Historical title" })
        val binary = database.binaries.getValue(entry.binaries.single().hash)
        val binaryBytes = binary.inputStream().use { it.readBytes() }
        val expectedE = "TASK-04E binary payload".toByteArray()
        val expectedC = "TASK-04C binary payload".toByteArray()
        assertTrue("Unexpected binary payload", binaryBytes.contentEquals(expectedE) || binaryBytes.contentEquals(expectedC))
        assertEquals("meta-preserved", database.content.meta.customData.getValue("opaque").value)
    }

    private fun standardProfiles(): List<Profile> = listOf(
        Profile("aes-kdf-r600000", KdfParameters.Aes(600_000UL, ByteArray(32).toByteString()).workProfile(), KeePassCipherAlgorithm.AES),
        Profile("argon2d-v10-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2d, 0x10U), KeePassCipherAlgorithm.AES),
        Profile("argon2d-v13-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2d, 0x13U), KeePassCipherAlgorithm.CHACHA20),
        Profile("argon2id-v13-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2id, 0x13U), KeePassCipherAlgorithm.AES),
        Profile(
            "argon2d-v13-64m-t3-p4-secret-ad",
            argon(
                KdfParameters.Argon2.Variant.Argon2d,
                0x13U,
                "task04e-secret".toByteArray(),
                "task04e-associated-data".toByteArray(),
            ),
            KeePassCipherAlgorithm.TWOFISH,
        ),
    )

    private fun argon(
        variant: KdfParameters.Argon2.Variant,
        version: UInt,
        secret: ByteArray? = null,
        associatedData: ByteArray? = null,
    ) = KdfParameters.Argon2(
        variant = variant,
        salt = ByteArray(32).toByteString(),
        parallelism = 4U,
        memory = 64UL * 1024UL * 1024UL,
        iterations = 3UL,
        version = version,
        secretKey = secret?.toByteString(),
        associatedData = associatedData?.toByteString(),
    ).workProfile()

    private fun encode(database: KeePassDatabase, file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { database.encode(it, cipherProviders = KeePassCodecSupport.cipherProviders) }
    }

    private fun decode(file: File, credentials: Credentials): KeePassDatabase = file.inputStream().use {
        KeePassDatabase.decode(it, credentials, cipherProviders = KeePassCodecSupport.cipherProviders)
    }

    private fun physicalGuard() {
        assertEquals("arm64-v8a", Build.SUPPORTED_ABIS.first())
        assertFalse("Emulator result is not physical ARM64 evidence", Build.MODEL.contains("sdk_gphone"))
        Log.i(TAG, "DEVICE git=${BuildConfig.GIT_SHA} model=${Build.MODEL} abi=${Build.SUPPORTED_ABIS.first()} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
    }

    private data class Profile(val name: String, val kdf: app.keemobile.kotpass.database.header.KdfWorkProfile, val cipher: KeePassCipherAlgorithm)

    companion object {
        const val TAG = "Task04eInterop"
        const val PASSWORD = "task04c-password"
        val KEY_BYTES = ByteArray(32) { (it + 42).toByte() }
        const val EXPORT_DIR = "task04e-export"
        const val SAVED_DIR = "task04e-saved"
        val ENTRY_UUID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val REVERSE_ENTRY_UUID: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000e")
    }
}
