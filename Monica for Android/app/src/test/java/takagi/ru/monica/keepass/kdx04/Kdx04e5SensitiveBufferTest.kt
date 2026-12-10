package takagi.ru.monica.keepass.kdx04

import java.nio.file.Files
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultKeyFile
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultSource

/**
 * KDX-04-E-5 audit: the source and key-file buffers supplied for one open must
 * not outlive the attempt in a recoverable plaintext form.
 *
 * The KDBX password itself is a Kotlin String and the kotpass credential
 * values are obfuscated but not wipeable; those boundaries are recorded in the
 * E-5 implementation document and ADR 0005 instead of being asserted here.
 */
class Kdx04e5SensitiveBufferTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `successful combined open wipes source and key file copies`() {
        val authority = ActiveVaultAccessAuthority()
        val combinedPath = Kdx04.writeFixture(temporaryFolder, "combined.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val sourceCopies = mutableListOf<ByteArray>()
        val keyCopies = mutableListOf<ByteArray>()

        val result = authority.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = 1L,
                    sourceId = "combined.kdbx",
                    bytesReader = {
                        Files.readAllBytes(combinedPath).also(sourceCopies::add)
                    },
                ),
                credential = ActiveVaultCredential.PasswordAndKeyFile(
                    password = Kdx04.COMBINED,
                    keyFile = ActiveVaultKeyFile {
                        Files.readAllBytes(keyPath).also(keyCopies::add)
                    },
                ),
            ),
        )
        Kdx04.assertOpened(result)

        assertTrue("expected a revision copy and an open copy", sourceCopies.size >= 2)
        assertTrue(keyCopies.isNotEmpty())
        sourceCopies.forEachIndexed { index, bytes ->
            assertWiped("source copy $index", bytes)
        }
        keyCopies.forEachIndexed { index, bytes ->
            assertWiped("key-file copy $index", bytes)
        }
    }

    @Test
    fun `key-file-only open wipes source and key file copies`() {
        val authority = ActiveVaultAccessAuthority()
        val keyOnlyPath = Kdx04.writeFixture(temporaryFolder, "keyfile-only.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val sourceCopies = mutableListOf<ByteArray>()
        val keyCopies = mutableListOf<ByteArray>()

        val result = authority.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = 2L,
                    sourceId = "keyfile-only.kdbx",
                    bytesReader = {
                        Files.readAllBytes(keyOnlyPath).also(sourceCopies::add)
                    },
                ),
                credential = ActiveVaultCredential.KeyFileOnly(
                    ActiveVaultKeyFile {
                        Files.readAllBytes(keyPath).also(keyCopies::add)
                    },
                ),
            ),
        )
        Kdx04.assertOpened(result)
        sourceCopies.forEachIndexed { index, bytes ->
            assertWiped("source copy $index", bytes)
        }
        keyCopies.forEachIndexed { index, bytes ->
            assertWiped("key-file copy $index", bytes)
        }
    }

    @Test
    fun `failed open wipes source and key file copies`() {
        val authority = ActiveVaultAccessAuthority()
        val combinedPath = Kdx04.writeFixture(temporaryFolder, "combined.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val sourceCopies = mutableListOf<ByteArray>()
        val keyCopies = mutableListOf<ByteArray>()

        val result = authority.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = 3L,
                    sourceId = "combined.kdbx",
                    bytesReader = {
                        Files.readAllBytes(combinedPath).also(sourceCopies::add)
                    },
                ),
                credential = ActiveVaultCredential.PasswordAndKeyFile(
                    password = "wrong-password",
                    keyFile = ActiveVaultKeyFile {
                        Files.readAllBytes(keyPath).also(keyCopies::add)
                    },
                ),
            ),
        )
        Kdx04.assertOpenFailure(ActiveVaultFailure.InvalidCredential, result)
        sourceCopies.forEachIndexed { index, bytes ->
            assertWiped("source copy $index", bytes)
        }
        keyCopies.forEachIndexed { index, bytes ->
            assertWiped("key-file copy $index", bytes)
        }
    }

    @Test
    fun `revision probe without an explicit hash wipes its temporary source copy`() {
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val copies = mutableListOf<ByteArray>()
        val source = ActiveVaultSource(
            databaseId = 4L,
            sourceId = "password.kdbx",
            bytesReader = { Files.readAllBytes(passwordPath).also(copies::add) },
        )

        assertNotNull(source.currentRevision())
        assertTrue(copies.isNotEmpty())
        copies.forEachIndexed { index, bytes ->
            assertWiped("revision copy $index", bytes)
        }
    }

    private fun assertWiped(label: String, bytes: ByteArray) {
        assertTrue("$label must not be empty", bytes.isNotEmpty())
        assertTrue(
            "$label is still plaintext (${bytes.take(8).toList()})",
            bytes.all { it == 0.toByte() },
        )
    }
}
