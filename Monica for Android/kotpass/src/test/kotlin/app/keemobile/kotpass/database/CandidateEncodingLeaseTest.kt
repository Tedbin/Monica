package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateEncodingLeaseTest {

    private fun testArgon2Parameters() = KdfParameters.Argon2(
        salt = ByteArray(32) { (it + 1).toByte() }.toByteString(),
        parallelism = 1U,
        memory = 1UL * 1024UL * 1024UL, // 1 MiB for fast unit tests
        iterations = 1UL,
        version = 0x13U,
        secretKey = ByteString.EMPTY,
        associatedData = ByteString.EMPTY,
        variant = KdfParameters.Argon2.Variant.Argon2d,
    )

    private fun createTestDatabase(name: String, passphrase: String = "test-passphrase"): KeePassDatabase.Ver4x {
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
    fun `encodeCandidate and reopenSameArtifact successfully verifies and decodes database`() {
        val database = createTestDatabase("CandidateTestDb")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()
        assertTrue(candidateBytes.isNotEmpty())

        val reopened = lease.reopenSameArtifact(
            input = ByteArrayInputStream(candidateBytes),
            credentials = database.credentials,
        )
        assertNotNull(reopened)
        assertEquals("CandidateTestDb", reopened.content.meta.name)
        assertTrue(reopened is KeePassDatabase.Ver4x)
    }

    @Test
    fun `standard decode can independently open candidate artifact produced by encodeCandidate`() {
        val database = createTestDatabase("StandardDecodeTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        lease.close()
        val candidateBytes = output.toByteArray()

        val standardDecoded = KeePassDatabase.decode(
            inputStream = ByteArrayInputStream(candidateBytes),
            credentials = database.credentials,
        )
        assertEquals("StandardDecodeTest", standardDecoded.content.meta.name)
    }

    @Test
    fun `reopenSameArtifact is strictly single use`() {
        val database = createTestDatabase("SingleUseTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        // First reopen succeeds
        val reopened = lease.reopenSameArtifact(
            input = ByteArrayInputStream(candidateBytes),
            credentials = database.credentials,
        )
        assertNotNull(reopened)

        // Second reopen must fail with IllegalStateException
        val error = assertThrows(IllegalStateException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = database.credentials,
            )
        }
        assertTrue(error.message!!.contains("single-use only"))
    }

    @Test
    fun `closed lease rejects reopenSameArtifact`() {
        val database = createTestDatabase("ClosedLeaseTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        lease.close()

        val error = assertThrows(IllegalStateException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = database.credentials,
            )
        }
        assertTrue(error.message!!.contains("single-use only"))
    }

    @Test
    fun `reopenSameArtifact rejects mismatched credentials`() {
        val database = createTestDatabase("CredentialCheckTest", "correct-password")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        val wrongCredentials = Credentials.from(EncryptedValue.fromString("wrong-password"))
        val error = assertThrows(SecurityException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = wrongCredentials,
            )
        }
        assertTrue(error.message!!.contains("Credentials identity changed"))
    }

    @Test
    fun `reopenSameArtifact rejects tampered header bytes`() {
        val database = createTestDatabase("TamperedHeaderTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        // Tamper a byte in the header region (e.g. byte 20)
        candidateBytes[20] = (candidateBytes[20].toInt() xor 0xFF).toByte()

        assertThrows(Exception::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = database.credentials,
            )
        }
    }

    @Test
    fun `reopenSameArtifact rejects tampered content blocks`() {
        val database = createTestDatabase("TamperedContentTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        // Tamper a byte near the end (in the encrypted/HMAC block payload)
        val tamperIndex = candidateBytes.size - 20
        candidateBytes[tamperIndex] = (candidateBytes[tamperIndex].toInt() xor 0x55).toByte()

        assertThrows(Exception::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = database.credentials,
            )
        }
    }

    @Test
    fun `reopenSameArtifact rejects truncated artifact`() {
        val database = createTestDatabase("TruncatedTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        val truncated = candidateBytes.copyOf(candidateBytes.size - 16)

        assertThrows(Exception::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(truncated),
                credentials = database.credentials,
            )
        }
    }

    @Test
    fun `reopenSameArtifact rejects trailing junk bytes`() {
        val database = createTestDatabase("TrailingJunkTest")
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        // Append trailing junk bytes
        val withJunk = candidateBytes + byteArrayOf(1, 2, 3, 4, 5)

        val error = assertThrows(SecurityException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(withJunk),
                credentials = database.credentials,
            )
        }
        assertTrue(error.message!!.contains("Candidate artifact byte identity or length mismatch"))
    }

    @Test
    fun `encodeCandidate rejects Ver3x databases`() {
        val credentials = Credentials.from(EncryptedValue.fromString("ver3x-pass"))
        val ver3xDb = KeePassDatabase.Ver3x.create(
            rootName = "Root3x",
            meta = Meta(name = "Ver3xDb"),
            credentials = credentials,
        )
        val output = ByteArrayOutputStream()
        val error = assertThrows(UnsupportedOperationException::class.java) {
            ver3xDb.encodeCandidate(output)
        }
        assertTrue(error.message!!.contains("only supported for KDBX 4.x"))
    }

    @Test
    fun `concurrent close and reopen transitions cleanly without corruption`() {
        val database = createTestDatabase("ConcurrentTest")
        val output = ByteArrayOutputStream()
        val lease = database.encodeCandidate(output)
        val candidateBytes = output.toByteArray()

        val thread1 = Thread {
            lease.close()
        }
        val thread2 = Thread {
            runCatching {
                lease.reopenSameArtifact(
                    input = ByteArrayInputStream(candidateBytes),
                    credentials = database.credentials,
                )
            }
        }
        thread1.start()
        thread2.start()
        thread1.join()
        thread2.join()

        // After both threads finish, the lease must definitely be in CLOSED or VERIFIED state,
        // and subsequent reopen must fail.
        assertThrows(IllegalStateException::class.java) {
            lease.reopenSameArtifact(
                input = ByteArrayInputStream(candidateBytes),
                credentials = database.credentials,
            )
        }
    }

    @Test
    fun `reopenSameArtifact successfully handles real file backed by FileInputStream without premature close`() {
        val database = createTestDatabase("RealFileLeaseTest")
        val tempFile = java.io.File.createTempFile("kotpass-lease-file-test-", ".kdbx")
        try {
            val lease = tempFile.outputStream().use { output ->
                database.encodeCandidate(output)
            }
            val reopened = tempFile.inputStream().use { input ->
                lease.reopenSameArtifact(input, database.credentials)
            }
            assertNotNull(reopened)
            assertEquals("RealFileLeaseTest", reopened.content.meta.name)
        } finally {
            tempFile.delete()
        }
    }
}

