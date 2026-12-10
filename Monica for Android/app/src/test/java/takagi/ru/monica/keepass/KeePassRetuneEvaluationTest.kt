package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.KeePassCipherAlgorithm
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class KeePassRetuneEvaluationTest {

    private fun sampleDatabase(
        kdf: KdfParameters,
        title: String = "Important Entry",
        boundNoteId: Long? = 42L,
    ): KeePassDatabase.Ver4x {
        val credentials = Credentials.from(EncryptedValue.fromString("master-pass"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "RetuneEvaluationVault"),
            credentials = credentials,
        )
        val entry = Entry(
            uuid = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(title),
                "UserName" to EntryValue.Plain("alice"),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString("secret-pwd")),
            ),
            customData = mapOf(
                "boundNoteId" to CustomDataValue(boundNoteId?.toString().orEmpty()),
                "customFlag" to CustomDataValue("preserve-me"),
            ),
        )
        return base.copy(
            header = base.header.copy(kdfParameters = kdf),
        ).modifyParentGroup {
            copy(entries = entries + entry)
        } as KeePassDatabase.Ver4x
    }

    @Test
    fun `retuning transaction preserves boundNoteId, custom data, and secret fields`() {
        val initialKdf = KdfParameters.Aes(
            rounds = 100_000UL,
            seed = ByteArray(32) { 1 }.toByteString(),
        )
        val originalDb = sampleDatabase(initialKdf, boundNoteId = 999L)

        // Target profile upgrades to Argon2id with 3 iterations, 64 MiB
        val targetProfile = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            salt = ByteArray(32) { 2 }.toByteString(),
            parallelism = 2U,
            memory = 64UL * 1024UL * 1024UL,
            iterations = 3UL,
            version = 0x13U,
            secretKey = null,
            associatedData = null,
        ).workProfile()

        val request = KeePassDatabaseRetuningRequest(
            baseRevision = KeePassSourceRevision("test-file", 1),
            cipherAlgorithm = KeePassCipherAlgorithm.CHACHA20,
            targetKdfWorkProfile = targetProfile,
            credentials = originalDb.credentials,
        )

        val candidate = KeePassDatabaseSettingsEditor.retune(
            database = originalDb,
            request = request,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )

        // Verify retuned candidate passes equivalence check
        KeePassDatabaseSettingsEditor.verifyRetunedCandidate(originalDb, candidate, request)

        // Verify entry content and custom metadata (e.g. boundNoteId) are strictly preserved
        val retunedEntry = candidate.content.group.entries.single {
            it.uuid == UUID.fromString("11111111-2222-3333-4444-555555555555")
        }
        assertEquals("Important Entry", retunedEntry.fields["Title"]?.content)
        assertEquals("alice", retunedEntry.fields["UserName"]?.content)
        assertEquals("999", retunedEntry.customData["boundNoteId"]?.value)
        assertEquals("preserve-me", retunedEntry.customData["customFlag"]?.value)

        // Entropy must be rotated
        assertNotEquals(originalDb.header.masterSeed, candidate.header.masterSeed)
        assertNotEquals(originalDb.header.encryptionIV, candidate.header.encryptionIV)
    }

    @Test
    fun `anti-downgrade evaluation rejects retuning with invalid or corrupted work profile`() {
        val originalDb = sampleDatabase(
            KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                salt = ByteArray(32).toByteString(),
                parallelism = 2U,
                memory = 64UL * 1024UL * 1024UL,
                iterations = 41UL,
                version = 0x13U,
                secretKey = null,
                associatedData = null,
            ),
        )

        // Retuning with zero iterations must be rejected
        val invalidZeroIterationsProfile = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            salt = ByteArray(32).toByteString(),
            parallelism = 2U,
            memory = 64UL * 1024UL * 1024UL,
            iterations = 0UL,
            version = 0x13U,
            secretKey = null,
            associatedData = null,
        ).workProfile()

        assertThrows(IllegalArgumentException::class.java) {
            KeePassDatabaseSettingsEditor.retune(
                originalDb,
                KeePassDatabaseRetuningRequest(
                    baseRevision = KeePassSourceRevision("test-file", 1),
                    cipherAlgorithm = KeePassCipherAlgorithm.AES,
                    targetKdfWorkProfile = invalidZeroIterationsProfile,
                    credentials = originalDb.credentials,
                ),
            )
        }
    }

    @Test
    fun `retuning requires authenticated base and rejects unauthenticated credentials`() {
        val originalDb = sampleDatabase(
            KdfParameters.Aes(rounds = 1000UL, seed = ByteArray(32).toByteString())
        )
        val wrongCredentials = Credentials.from(EncryptedValue.fromString("wrong-password"))

        // An unauthenticated base cannot be decoded with wrong credentials
        val encodedOriginal = ByteArrayOutputStream()
        originalDb.encode(encodedOriginal, cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders)

        val baseDecodeFailure = runCatching {
            KeePassDatabase.decode(
                ByteArrayInputStream(encodedOriginal.toByteArray()),
                wrongCredentials,
                cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
            )
        }.exceptionOrNull()
        assertNotNull(baseDecodeFailure)

        // When candidate is produced with new credentials, reopening with old credentials fails
        val request = KeePassDatabaseRetuningRequest(
            baseRevision = KeePassSourceRevision("test-file", 1),
            cipherAlgorithm = KeePassCipherAlgorithm.AES,
            targetKdfWorkProfile = KdfParameters.Aes(2000UL, ByteArray(32).toByteString()).workProfile(),
            credentials = wrongCredentials,
        )
        val candidate = KeePassDatabaseSettingsEditor.retune(
            database = originalDb,
            request = request,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )

        val encodedCandidate = ByteArrayOutputStream()
        candidate.encode(encodedCandidate, cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders)

        val candidateDecodeFailureWithOriginal = runCatching {
            KeePassDatabase.decode(
                ByteArrayInputStream(encodedCandidate.toByteArray()),
                originalDb.credentials,
                cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
            )
        }.exceptionOrNull()
        assertNotNull(candidateDecodeFailureWithOriginal)

        // Decoding with proper request credentials succeeds and passes verification
        val decodedWithRequestCreds = KeePassDatabase.decode(
            ByteArrayInputStream(encodedCandidate.toByteArray()),
            request.credentials,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        KeePassDatabaseSettingsEditor.verifyRetunedCandidate(originalDb, decodedWithRequestCreds, request)
    }
}
