package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encodeCandidate
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassCandidateVerificationTest {

    private fun testArgon2Parameters() = KdfParameters.Argon2(
        salt = ByteArray(32) { (it + 1).toByte() }.toByteString(),
        parallelism = 1U,
        memory = 1UL * 1024UL * 1024UL,
        iterations = 1UL,
        version = 0x13U,
        secretKey = ByteString.EMPTY,
        associatedData = ByteString.EMPTY,
        variant = KdfParameters.Argon2.Variant.Argon2d,
    )

    private fun createTestDatabase(name: String, passphrase: String = "test-pass"): KeePassDatabase.Ver4x {
        val credentials = Credentials.from(EncryptedValue.fromString(passphrase))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = name),
            credentials = credentials,
        )
        return base.copy(
            header = base.header.copy(
                kdfParameters = testArgon2Parameters()
            )
        )
    }

    @Test
    fun `verification receipt binds transaction, revisions, and mode without secrets`() {
        val baseRev = KeePassSourceRevision(sha256 = "base-sha256", sizeBytes = 1000L)
        val candRev = KeePassSourceRevision(sha256 = "candidate-sha256", sizeBytes = 1050L)
        val txId = UUID.randomUUID().toString()

        val receipt = CandidateVerificationReceipt(
            transactionId = txId,
            baseRevision = baseRev,
            candidateRevision = candRev,
            mode = CandidateVerificationMode.SAME_ARTIFACT_REOPEN,
        )

        assertEquals(txId, receipt.transactionId)
        assertEquals(baseRev, receipt.baseRevision)
        assertEquals(candRev, receipt.candidateRevision)
        assertEquals(CandidateVerificationMode.SAME_ARTIFACT_REOPEN, receipt.mode)

        // Verify toString does not leak secrets (receipt contains only identifiers)
        val receiptString = receipt.toString()
        assertTrue(receiptString.contains(txId))
        assertTrue(receiptString.contains("SAME_ARTIFACT_REOPEN"))
        assertFalse(receiptString.contains("password"))
        assertFalse(receiptString.contains("key"))
    }

    @Test
    fun `same artifact lease reopen matches candidate bytes and semantic contents`() {
        val database = createTestDatabase("LeaseReopenVerification")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(
            outputStream = output,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )
        val candidateBytes = output.toByteArray()

        val reopened = lease.reopenSameArtifact(
            input = ByteArrayInputStream(candidateBytes),
            credentials = database.credentials,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )

        assertNotNull(reopened)
        assertEquals("LeaseReopenVerification", reopened.content.meta.name)
        assertTrue(reopened is KeePassDatabase.Ver4x)
    }

    @Test
    fun `common mode failure defense - full credential reopen detects credential changes that lease would reject`() {
        val database = createTestDatabase("CommonModeDefense", "initial-secret")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(
            outputStream = output,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )
        val candidateBytes = output.toByteArray()

        val alteredCredentials = Credentials.from(EncryptedValue.fromString("altered-secret"))

        // 1. Lease explicitly rejects verification because credential identity changed
        assertThrows(SecurityException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = alteredCredentials,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
        }

        // 2. Full independent decode fails because KDF derivation produces different key
        assertThrows(Exception::class.java) {
            KeePassDatabase.decode(
                inputStream = ByteArrayInputStream(candidateBytes),
                credentials = alteredCredentials,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
        }
    }

    @Test
    fun `encodeKeePassCandidateArtifactFile and reopen with real file passes semantic equivalence`() {
        val database = createTestDatabase("FileArtifactCandidate", "secret-pass")
        val file = java.io.File.createTempFile("candidate-artifact-test-", ".kdbx")
        try {
            val (revision, lease) = takagi.ru.monica.utils.encodeKeePassCandidateArtifactFile(database, file)
            assertTrue(file.isFile)
            assertTrue(revision.sizeBytes > 0L)

            val reopened = file.inputStream().use { stream ->
                lease.reopenSameArtifact(
                    input = stream,
                    credentials = database.credentials,
                    contentParser = KeePassCodecSupport.contentParser,
                    cipherProviders = KeePassCodecSupport.cipherProviders,
                )
            }
            assertNotNull(reopened)
            assertEquals("FileArtifactCandidate", reopened.content.meta.name)
            KeePassDatabaseSettingsEditor.verifyEquivalentCandidate(
                expected = database,
                candidate = reopened,
            )
        } finally {
            file.delete()
        }
    }
}

