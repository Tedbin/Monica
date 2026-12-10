package takagi.ru.monica.keepass

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import takagi.ru.monica.backup.KdbxCredentialVerifier
import takagi.ru.monica.backup.KdbxVerificationResult
import takagi.ru.monica.backup.RestoreCommitFailure
import takagi.ru.monica.backup.RestoreCommitResult
import takagi.ru.monica.backup.RestoreCredentialMaterial

class ActiveVaultFileRestoreTargetTest {
    private lateinit var directory: File
    private lateinit var destination: File
    private val original = "original-encrypted-kdbx".toByteArray()
    private val replacement = "replacement-encrypted-kdbx".toByteArray()

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("kdx15b-restore").toFile()
        destination = File(directory, "active.kdbx")
        destination.writeBytes(original)
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `correct explicit credentials replace the file exactly once`() {
        val verifier = CredentialVerifier(expectedPassword = "correct")
        var committed = 0

        val result = target(verifier, onCommitted = { committed += 1; true })
            .replaceWithVerifiedSnapshot(
                replacement,
                RestoreCredentialMaterial.fromPassword("correct"),
            )

        assertTrue(result is RestoreCommitResult.Committed)
        assertEquals(1, committed)
        assertArrayEquals(replacement, destination.readBytes())
        assertEquals(2, verifier.calls)
    }

    @Test
    fun `wrong explicit credentials never replace the existing file`() {
        val verifier = CredentialVerifier(expectedPassword = "correct")
        var committed = 0

        val result = target(verifier, onCommitted = { committed += 1; true })
            .replaceWithVerifiedSnapshot(
                replacement,
                RestoreCredentialMaterial.fromPassword("wrong"),
            )

        assertEquals(RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION), result)
        assertEquals(0, committed)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun `tampered or undecodable snapshot never replaces the existing file`() {
        val verifier = CredentialVerifier(
            expectedPassword = "correct",
            verification = KdbxVerificationResult.CorruptOrUnsupported,
        )

        val result = target(verifier)
            .replaceWithVerifiedSnapshot(
                replacement,
                RestoreCredentialMaterial.fromPassword("correct"),
            )

        assertEquals(RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION), result)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun `read only target rejects before credentials are verified`() {
        val verifier = CredentialVerifier(expectedPassword = "correct")

        val result = FileActiveVaultRestoreTarget(
            destination = destination,
            verifier = verifier,
            readOnly = true,
        ).replaceWithVerifiedSnapshot(
            replacement,
            RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(RestoreCommitResult.Failed(RestoreCommitFailure.READ_ONLY), result)
        assertEquals(0, verifier.calls)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun `failed post-replacement open rolls the original bytes back`() {
        val verifier = CredentialVerifier(expectedPassword = "correct")

        val result = target(verifier, onCommitted = { false })
            .replaceWithVerifiedSnapshot(
                replacement,
                RestoreCredentialMaterial.fromPassword("correct"),
            )

        assertEquals(RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION), result)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun `source revision conflict leaves the existing file untouched`() {
        val verifier = CredentialVerifier(expectedPassword = "correct")

        val result = FileActiveVaultRestoreTarget(
            destination = destination,
            verifier = verifier,
            expectedRevision = "not-the-current-revision",
        ).replaceWithVerifiedSnapshot(
            replacement,
            RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(RestoreCommitResult.Failed(RestoreCommitFailure.CONFLICT), result)
        assertEquals(0, verifier.calls)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun `legacy isolation never calls the active vault replacement target`() {
        val service = takagi.ru.monica.backup.ManualRestoreService(
            verifier = CredentialVerifier(expectedPassword = "correct"),
            activeVaultTarget = object : takagi.ru.monica.backup.ActiveVaultRestoreTarget {
                override fun replaceWithVerifiedSnapshot(
                    encryptedSnapshot: ByteArray,
                    credentials: RestoreCredentialMaterial,
                ): RestoreCommitResult {
                    error("legacy isolation must never reach the replacement port")
                }
            },
            isolationChannel = takagi.ru.monica.backup.InMemoryLegacyMigrationIsolationChannel(),
        )
        val archive = legacyArchive()

        val outcome = service.restore(
            input = archive.inputStream(),
            credentials = RestoreCredentialMaterial.fromPassword("legacy"),
        )

        val isolated = outcome as takagi.ru.monica.backup.ManualRestoreOutcome.LegacyEntriesIsolated
        assertTrue(isolated.receipt.totalEntries > 0)
        assertFalse(File(directory, "active.kdbx").readBytes().contentEquals(replacement))
    }

    private fun target(
        verifier: KdbxCredentialVerifier,
        onCommitted: (RestoreCredentialMaterial) -> Boolean = { true },
    ): FileActiveVaultRestoreTarget = FileActiveVaultRestoreTarget(
        destination = destination,
        verifier = verifier,
        onCommitted = onCommitted,
    )

    private fun legacyArchive(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(output).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("backup/passwords/legacy.csv"))
            zip.write("title,password\nLegacy,secret\n".toByteArray())
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    private class CredentialVerifier(
        private val expectedPassword: String,
        private val verification: KdbxVerificationResult =
            KdbxVerificationResult.Verified(3),
    ) : KdbxCredentialVerifier {
        var calls: Int = 0
            private set

        override fun verify(
            encryptedSnapshot: ByteArray,
            credentials: RestoreCredentialMaterial,
        ): KdbxVerificationResult {
            calls += 1
            if (encryptedSnapshot.isEmpty()) return KdbxVerificationResult.CorruptOrUnsupported
            val password = credentials.passwordCopy()?.concatToString()
            val accepted = password == expectedPassword
            password?.toCharArray()?.fill('\u0000')
            return if (accepted) verification else KdbxVerificationResult.WrongCredentials
        }
    }
}
