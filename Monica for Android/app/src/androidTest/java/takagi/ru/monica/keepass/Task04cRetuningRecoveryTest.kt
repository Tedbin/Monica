package takagi.ru.monica.keepass

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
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
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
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

@RunWith(AndroidJUnit4::class)
class Task04cRetuningRecoveryTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val room: PasswordDatabase by lazy { PasswordDatabase.getDatabase(context) }
    private val dao by lazy { room.localKeePassDatabaseDao() }
    private val security by lazy { SecurityManager(context) }
    private val credentials = Credentials.from(EncryptedValue.fromString(PASSWORD))

    @Test
    fun retuningProfilesCommitOnceAndPreserveSemanticContent() = runBlocking {
        physicalGuard()
        val exportDir = File(context.filesDir, EXPORT_DIR).apply { mkdirs() }
        profiles().forEach { profile ->
            val fixture = createRegisteredFixture("success-${profile.name}")
            val service = KeePassKdbxService(context, dao, security)
            var encodes = 0
            service.encodeInvocationObserver = { if (it == fixture.databaseId) encodes++ }
            val started = System.nanoTime()
            val result = service.retuneNativeDatabase(
                fixture.databaseId,
                KeePassDatabaseRetuningRequest(
                    baseRevision = fixture.baseRevision,
                    cipherAlgorithm = profile.cipher,
                    targetKdfWorkProfile = profile.kdf,
                    credentials = credentials,
                ),
            )
            val elapsed = elapsedMillis(started)
            val snapshot = result.getOrThrow()
            assertEquals(1, encodes)
            assertTrue(snapshot.kdfWorkProfile.semanticallyEquals(profile.kdf))
            val decoded = decode(fixture.file)
            assertFixturePreserved(decoded)
            assertTrue(KeePassDatabaseSettingsEditor.workProfile(decoded).semanticallyEquals(profile.kdf))
            val intent = latestIntent(fixture.databaseId)
            assertNotNull(intent)
            assertEquals("DURABLE", intent?.commitState)
            assertEquals("APPLIED", intent?.projectionState)
            assertEquals("NONE", intent?.remoteState)
            val exported = File(exportDir, "task04c-${profile.name}.kdbx")
            fixture.file.copyTo(exported, overwrite = true)
            Log.i(
                TAG,
                "RETUNE_SUCCESS profile=${profile.name} cipher=${profile.cipher} elapsedMs=$elapsed " +
                    "encodeCount=$encodes base=${fixture.baseRevision.sha256} candidate=${revision(fixture.file).sha256} " +
                    "ledger=${intent?.commitState}/${intent?.projectionState}/${intent?.remoteState} export=${exported.absolutePath}",
            )
        }
    }

    @Test
    fun failurePathsLeaveBaseAuthoritativeAndLedgerConsistent() = runBlocking {
        physicalGuard()
        wrongCredentialFailure()
        revisionConflictFailure()
        candidateVerificationFailure()
        replacementFailure()
        cancellationBeforeIntent()
    }

    @Test
    fun seedProcessRestartRecoveryStates() = runBlocking {
        physicalGuard()
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val repository = KeePassWriteRecoveryRepository(room)
        val editor = preferences.edit().clear()
        RecoveryCase.entries.forEach { recoveryCase ->
            val fixture = createRegisteredFixture("restart-${recoveryCase.name.lowercase()}")
            val base = decode(fixture.file)
            val candidate = KeePassDatabaseSettingsEditor.retune(
                base,
                KeePassDatabaseRetuningRequest(
                    baseRevision = fixture.baseRevision,
                    cipherAlgorithm = KeePassCipherAlgorithm.AES,
                    targetKdfWorkProfile = profiles().first { it.name == "argon2d-v13-64m-t3-p4-secret-ad" }.kdf,
                    credentials = credentials,
                ),
            )
            val candidateFile = File(context.cacheDir, "${fixture.databaseId}-candidate.kdbx")
            encode(candidate, candidateFile)
            val candidateRevision = revision(candidateFile)
            val transactionId = "task04c-restart-${recoveryCase.name.lowercase()}-${fixture.databaseId}"
            repository.beginIntent(
                transactionId,
                fixture.databaseId,
                fixture.baseRevision,
                candidateRevision,
                KeePassWriteProjectionKind.DATABASE_METADATA,
                remotePayload = null,
            )
            when (recoveryCase) {
                RecoveryCase.BASE -> Unit
                RecoveryCase.CANDIDATE -> candidateFile.copyTo(fixture.file, overwrite = true)
                RecoveryCase.UNKNOWN -> {
                    val unknownFile = File(context.cacheDir, "${fixture.databaseId}-unknown.kdbx")
                    encode(fixtureDatabase(), unknownFile)
                    unknownFile.copyTo(fixture.file, overwrite = true)
                }
            }
            editor.putLong("${recoveryCase.name}_db", fixture.databaseId)
            editor.putString("${recoveryCase.name}_tx", transactionId)
            Log.i(TAG, "RECOVERY_SEED case=$recoveryCase db=${fixture.databaseId} tx=$transactionId current=${revision(fixture.file).sha256}")
        }
        assertTrue(editor.commit())
    }

    @Test
    fun verifyProcessRestartRecoveryStates() = runBlocking {
        physicalGuard()
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val repository = KeePassWriteRecoveryRepository(room)
        RecoveryCase.entries.forEach { recoveryCase ->
            val databaseId = preferences.getLong("${recoveryCase.name}_db", -1)
            val transactionId = preferences.getString("${recoveryCase.name}_tx", null)
            assertTrue("Missing process-restart seed for $recoveryCase", databaseId > 0 && transactionId != null)
            KeePassKdbxService.invalidateProcessCache(databaseId)
            val service = KeePassKdbxService(context, dao, security)
            val load = service.loadWorkspace(databaseId)
            load.getOrThrow()
            val intent = requireNotNull(repository.getIntent(requireNotNull(transactionId)))
            when (recoveryCase) {
                RecoveryCase.BASE -> {
                    assertEquals("ABORTED", intent.commitState)
                    assertEquals("ABORTED", intent.projectionState)
                }
                RecoveryCase.CANDIDATE -> {
                    assertEquals("DURABLE", intent.commitState)
                    assertEquals("APPLIED", intent.projectionState)
                }
                RecoveryCase.UNKNOWN -> {
                    assertEquals("CONFLICT", intent.commitState)
                    assertEquals("CONFLICT", intent.projectionState)
                }
            }
            assertEquals("NONE", intent.remoteState)
            Log.i(TAG, "RECOVERY_VERIFY case=$recoveryCase ledger=${intent.commitState}/${intent.projectionState}/${intent.remoteState} loadSuccess=${load.isSuccess}")
        }
    }

    @Test
    fun externalClientRoundTripsReopenInMonicaWithoutSemanticLoss() = runBlocking {
        physicalGuard()
        val externalDir = File(context.filesDir, EXTERNAL_DIR)
        val cases = listOf(
            ExternalRoundTrip(
                client = "K2PA-1.15-r3",
                file = File(externalDir, "k2pa-aes.kdbx"),
                expectedTitle = "TASK-04C interop marker-K2PA",
                expectedKdf = profiles().first { it.name == "aes-kdf-r600000" }.kdf,
                expectedCipher = KeePassCipherAlgorithm.AES,
            ),
            ExternalRoundTrip(
                client = "KeePassDX-4.5.5",
                file = File(externalDir, "keepassdx-argon2id.kdbx"),
                expectedTitle = "TASK-04C interop marker-KeePassDX",
                expectedKdf = profiles().first { it.name == "argon2id-v13-64m-t3-p4" }.kdf,
                expectedCipher = KeePassCipherAlgorithm.AES,
            ),
        )

        cases.forEach { roundTrip ->
            assertTrue("Missing external round-trip file: ${roundTrip.file}", roundTrip.file.isFile)
            val decoded = decode(roundTrip.file)
            assertFixturePreserved(decoded)
            val entry = decoded.content.group.entries.single { it.uuid == ENTRY_UUID }
            assertEquals(roundTrip.expectedTitle, entry.fields.getValue("Title").content)
            val settings = KeePassDatabaseSettingsEditor.snapshot(-1, decoded, readOnly = false)
            assertEquals(roundTrip.expectedCipher, settings.cipherAlgorithm)
            assertTrue(settings.kdfWorkProfile.semanticallyEquals(roundTrip.expectedKdf))

            val databaseId = dao.insertDatabase(
                LocalKeePassDatabase(
                    name = "TASK-04C external ${roundTrip.client}",
                    filePath = roundTrip.file.relativeTo(context.filesDir).path,
                    sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                    openMode = KeePassOpenMode.DIRECT,
                    encryptedPassword = security.encryptDataLegacyCompat(PASSWORD),
                ),
            )
            KeePassKdbxService.invalidateProcessCache(databaseId)
            val workspace = KeePassKdbxService(context, dao, security).loadWorkspace(databaseId).getOrThrow()
            val reopened = workspace.passwords.single { it.entryUuid == ENTRY_UUID.toString() }
            assertEquals(roundTrip.expectedTitle, reopened.title)
            assertEquals("interop-user", reopened.username)
            assertEquals("interop-secret", reopened.password)
            assertTrue(reopened.customFields.any { it.title == "External Unknown Field" && it.value == "unknown-preserved" })
            Log.i(
                TAG,
                "EXTERNAL_ROUNDTRIP client=${roundTrip.client} sha256=${revision(roundTrip.file).sha256} " +
                    "cipher=${settings.cipherAlgorithm} kdf=${settings.kdfAlgorithm} " +
                    "workspaceLoad=true title=${reopened.title} history=${entry.history.size} binaries=${entry.binaries.size}",
            )
        }
    }

    private suspend fun wrongCredentialFailure() {
        val fixture = createRegisteredFixture("wrong-credential")
        val service = KeePassKdbxService(context, dao, security)
        var encodes = 0
        service.encodeInvocationObserver = { encodes++ }
        val before = intentCount(fixture.databaseId)
        val result = service.retuneNativeDatabase(
            fixture.databaseId,
            request(fixture, Credentials.from(EncryptedValue.fromString("wrong"))),
        )
        assertTrue(result.isFailure)
        assertEquals(0, encodes)
        assertEquals(fixture.baseRevision, revision(fixture.file))
        assertEquals(before, intentCount(fixture.databaseId))
        Log.i(TAG, "FAILURE_PATH type=wrong-credential encodeCount=$encodes basePreserved=true error=${result.exceptionOrNull()?.javaClass?.simpleName}")
    }

    private suspend fun revisionConflictFailure() {
        val fixture = createRegisteredFixture("revision-conflict")
        val service = KeePassKdbxService(context, dao, security)
        var encodes = 0
        service.encodeInvocationObserver = { encodes++ }
        val result = service.retuneNativeDatabase(
            fixture.databaseId,
            request(fixture).copy(baseRevision = KeePassSourceRevision("stale", 1)),
        )
        assertTrue(result.isFailure)
        assertEquals(0, encodes)
        assertEquals(fixture.baseRevision, revision(fixture.file))
        Log.i(TAG, "FAILURE_PATH type=revision-conflict encodeCount=$encodes basePreserved=true error=${result.exceptionOrNull()?.javaClass?.simpleName}")
    }

    private suspend fun candidateVerificationFailure() {
        val fixture = createRegisteredFixture("candidate-verification")
        val service = KeePassKdbxService(context, dao, security)
        var encodes = 0
        service.encodeInvocationObserver = { encodes++ }
        service.retuningCandidateVerificationOverride = { _, _, _ -> error("injected candidate verification failure") }
        val before = intentCount(fixture.databaseId)
        val result = service.retuneNativeDatabase(fixture.databaseId, request(fixture))
        assertTrue(result.isFailure)
        assertEquals(1, encodes)
        assertEquals(fixture.baseRevision, revision(fixture.file))
        assertEquals(before, intentCount(fixture.databaseId))
        Log.i(TAG, "FAILURE_PATH type=candidate-verification encodeCount=$encodes basePreserved=true intentCreated=false")
    }

    private suspend fun replacementFailure() {
        val fixture = createRegisteredFixture("replacement")
        val service = KeePassKdbxService(context, dao, security)
        var encodes = 0
        service.encodeInvocationObserver = { encodes++ }
        service.beforeArtifactReplacementHook = { throw IOException("injected replacement failure") }
        val result = service.retuneNativeDatabase(fixture.databaseId, request(fixture))
        assertTrue(result.isFailure)
        assertEquals(1, encodes)
        assertEquals(fixture.baseRevision, revision(fixture.file))
        val intent = requireNotNull(latestIntent(fixture.databaseId))
        assertEquals("ABORTED", intent.commitState)
        assertEquals("ABORTED", intent.projectionState)
        Log.i(TAG, "FAILURE_PATH type=replacement encodeCount=$encodes basePreserved=true ledger=${intent.commitState}/${intent.projectionState}/${intent.remoteState}")
    }

    private suspend fun cancellationBeforeIntent() {
        val fixture = createRegisteredFixture("cancellation")
        val service = KeePassKdbxService(context, dao, security)
        var encodes = 0
        val reached = CompletableDeferred<Unit>()
        service.encodeInvocationObserver = { encodes++ }
        service.afterCandidateVerificationHook = {
            reached.complete(Unit)
            awaitCancellation()
        }
        val before = intentCount(fixture.databaseId)
        kotlinx.coroutines.coroutineScope {
            val operation = async { service.retuneNativeDatabase(fixture.databaseId, request(fixture)) }
            reached.await()
            operation.cancel()
            runCatching { operation.await() }
        }
        assertEquals(1, encodes)
        assertEquals(fixture.baseRevision, revision(fixture.file))
        assertEquals(before, intentCount(fixture.databaseId))
        Log.i(TAG, "FAILURE_PATH type=cancellation encodeCount=$encodes basePreserved=true intentCreated=false")
    }

    private fun request(fixture: RegisteredFixture, requestCredentials: Credentials = credentials) =
        KeePassDatabaseRetuningRequest(
            baseRevision = fixture.baseRevision,
            cipherAlgorithm = KeePassCipherAlgorithm.AES,
            targetKdfWorkProfile = profiles().first { it.name == "argon2d-v13-64m-t3-p4-secret-ad" }.kdf,
            credentials = requestCredentials,
        )

    private suspend fun createRegisteredFixture(name: String): RegisteredFixture {
        val directory = File(context.filesDir, "task04c").apply { mkdirs() }
        val file = File(directory, "$name-${UUID.randomUUID()}.kdbx")
        encode(fixtureDatabase(), file)
        val databaseId = dao.insertDatabase(
            LocalKeePassDatabase(
                name = "TASK-04C $name",
                filePath = file.relativeTo(context.filesDir).path,
                sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                openMode = KeePassOpenMode.DIRECT,
                encryptedPassword = security.encryptDataLegacyCompat(PASSWORD),
            ),
        )
        return RegisteredFixture(databaseId, file, revision(file))
    }

    private fun fixtureDatabase(): KeePassDatabase {
        val attachment = BinaryData.Uncompressed(false, "TASK-04C binary payload".toByteArray())
        val history = Entry(
            uuid = UUID.fromString("10000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of("Title" to EntryValue.Plain("Historical title")),
        )
        val entry = Entry(
            uuid = ENTRY_UUID,
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("TASK-04C interop marker"),
                "UserName" to EntryValue.Plain("interop-user"),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString("interop-secret")),
                "External Unknown Field" to EntryValue.Plain("unknown-preserved"),
            ),
            binaries = listOf(BinaryReference(attachment.hash, "task04c.bin")),
            history = listOf(history),
            customData = mapOf("plugin-state" to CustomDataValue("custom-preserved", Instant.parse("2026-09-27T00:00:00Z"))),
        )
        val created = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "TASK-04C fixture", customData = mapOf("opaque" to CustomDataValue("meta-preserved"))),
            credentials = credentials,
        ).let { database ->
            database.copy(
                header = database.header.copy(kdfParameters = KdfParameters.Aes(100UL, ByteArray(32) { 7 }.toByteString())),
            )
        }.modifyParentGroup { copy(entries = entries + entry) }
        return created.modifyBinaries { it + (attachment.hash to attachment) }
    }

    private fun assertFixturePreserved(database: KeePassDatabase) {
        val entry = database.content.group.entries.single { it.uuid == ENTRY_UUID }
        assertEquals("interop-user", entry.fields.getValue("UserName").content)
        assertEquals("interop-secret", entry.fields.getValue("Password").content)
        assertEquals("unknown-preserved", entry.fields.getValue("External Unknown Field").content)
        assertEquals("custom-preserved", entry.customData.getValue("plugin-state").value)
        assertTrue(entry.history.any { it.fields.getValue("Title").content == "Historical title" })
        val binary = database.binaries.getValue(entry.binaries.single().hash)
        assertArrayEquals("TASK-04C binary payload".toByteArray(), binary.inputStream().use { it.readBytes() })
        assertEquals("meta-preserved", database.content.meta.customData.getValue("opaque").value)
    }

    private fun profiles(): List<Profile> = listOf(
        Profile("aes-kdf-r600000", KdfParameters.Aes(600_000UL, ByteArray(32).toByteString()).workProfile(), KeePassCipherAlgorithm.AES),
        Profile("argon2d-v10-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2d, 0x10U), KeePassCipherAlgorithm.AES),
        Profile("argon2d-v13-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2d, 0x13U), KeePassCipherAlgorithm.CHACHA20),
        Profile("argon2id-v13-64m-t3-p4", argon(KdfParameters.Argon2.Variant.Argon2id, 0x13U), KeePassCipherAlgorithm.AES),
        Profile(
            "argon2d-v13-64m-t3-p4-secret-ad",
            argon(
                KdfParameters.Argon2.Variant.Argon2d,
                0x13U,
                "task04c-secret".toByteArray(),
                "task04c-associated-data".toByteArray(),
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

    private fun decode(file: File): KeePassDatabase = file.inputStream().use {
        KeePassDatabase.decode(it, credentials, cipherProviders = KeePassCodecSupport.cipherProviders)
    }

    private fun revision(file: File) = KeePassSourceSafety.revisionOf(file)

    private fun intentCount(databaseId: Long): Long = room.openHelper.readableDatabase.query(
        "SELECT COUNT(*) FROM keepass_write_intents WHERE database_id = ?",
        arrayOf(databaseId.toString()),
    ).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }

    private fun latestIntent(databaseId: Long): IntentState? = room.openHelper.readableDatabase.query(
        "SELECT transaction_id, commit_state, projection_state, remote_state FROM keepass_write_intents WHERE database_id = ? ORDER BY created_at DESC LIMIT 1",
        arrayOf(databaseId.toString()),
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else IntentState(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3))
    }

    private fun physicalGuard() {
        assertEquals("arm64-v8a", Build.SUPPORTED_ABIS.first())
        assertFalse("Emulator result is not physical ARM64 evidence", Build.MODEL.contains("sdk_gphone"))
        Log.i(TAG, "DEVICE git=${BuildConfig.GIT_SHA} model=${Build.MODEL} abi=${Build.SUPPORTED_ABIS.first()} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
    }

    private fun elapsedMillis(start: Long) = (System.nanoTime() - start) / 1_000_000L

    private data class RegisteredFixture(val databaseId: Long, val file: File, val baseRevision: KeePassSourceRevision)
    private data class Profile(val name: String, val kdf: app.keemobile.kotpass.database.header.KdfWorkProfile, val cipher: KeePassCipherAlgorithm)
    private data class IntentState(val transactionId: String, val commitState: String, val projectionState: String, val remoteState: String)
    private data class ExternalRoundTrip(
        val client: String,
        val file: File,
        val expectedTitle: String,
        val expectedKdf: app.keemobile.kotpass.database.header.KdfWorkProfile,
        val expectedCipher: KeePassCipherAlgorithm,
    )
    private enum class RecoveryCase { BASE, CANDIDATE, UNKNOWN }

    private companion object {
        const val TAG = "Task04cRetuning"
        const val PASSWORD = "task04c-password"
        const val EXPORT_DIR = "task04c-export"
        const val EXTERNAL_DIR = "task04c-external"
        const val PREFS = "task04c-recovery"
        val ENTRY_UUID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000004")
    }
}
