package takagi.ru.monica.keepass.kdx04

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultKeyFile
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRequestEndResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWriteResult

internal object Kdx04 {
    const val PASSWORD = "kdx02-password-fixture"
    const val COMBINED = "kdx02-combined-passphrase"
    const val OTHER = "kdx02-other-passphrase"
    const val CALLER_ID = "home"
    const val PROCESS_NAME = "takagi.ru.monica"

    fun writeFixture(folder: TemporaryFolder, name: String): Path {
        val bytes = requireNotNull(Kdx04::class.java.getResourceAsStream("/kdx04/$name")) {
            "Missing KDX-04 fixture: $name"
        }.use { it.readBytes() }
        return folder.root.toPath().resolve(name).also { path ->
            Files.write(path, bytes)
        }
    }

    fun keyFile(path: Path): ActiveVaultKeyFile = ActiveVaultKeyFile { readBytesOrNull(path) }

    fun missingKeyFile(): ActiveVaultKeyFile = ActiveVaultKeyFile { null }

    fun source(
        databaseId: Long,
        path: Path,
        readOnly: Boolean = false,
        revisionProbe: (() -> String?)? = null,
    ): ActiveVaultSource = ActiveVaultSource(
        databaseId = databaseId,
        sourceId = path.fileName.toString(),
        readOnly = readOnly,
        bytesReader = { readBytesOrNull(path) },
        revisionProbe = revisionProbe,
    )

    fun request(
        databaseId: Long,
        path: Path,
        credential: ActiveVaultCredential,
        readOnly: Boolean = false,
        revisionProbe: (() -> String?)? = null,
    ): ActiveVaultOpenRequest = ActiveVaultOpenRequest(
        source = source(
            databaseId = databaseId,
            path = path,
            readOnly = readOnly,
            revisionProbe = revisionProbe,
        ),
        credential = credential,
    )

    fun caller(
        callerId: String = CALLER_ID,
        processName: String = PROCESS_NAME,
    ): ActiveVaultCaller = ActiveVaultCaller(callerId, processName)

    fun entryUuid(title: String): String =
        UUID.nameUUIDFromBytes("kdx02:$title".toByteArray()).toString()

    fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(path))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    fun filesUnder(root: Path): List<Path> =
        Files.walk(root).use { stream ->
            stream.filter(Files::isRegularFile).sorted().toList()
        }

    fun containsAscii(bytes: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        return (0..bytes.size - needle.size).any { start ->
            needle.indices.all { offset -> bytes[start + offset] == needle[offset] }
        }
    }

    fun assertOpened(result: ActiveVaultOpenResult): ActiveVaultSession =
        when (result) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }

    fun assertOpenFailure(expected: ActiveVaultFailure, result: ActiveVaultOpenResult) {
        when (result) {
            is ActiveVaultOpenResult.Opened -> error("Expected $expected, got opened session")
            is ActiveVaultOpenResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    fun assertGranted(result: ActiveVaultLeaseResult): ActiveVaultLease =
        when (result) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease success, got ${result.failure}")
        }

    fun assertLeaseFailure(expected: ActiveVaultFailure, result: ActiveVaultLeaseResult) {
        when (result) {
            is ActiveVaultLeaseResult.Granted -> error("Expected $expected, got granted lease")
            is ActiveVaultLeaseResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    fun <T> assertSuccess(result: ActiveVaultReadResult<T>): T =
        when (result) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> error("Expected read success, got ${result.failure}")
        }

    fun assertReadFailure(expected: ActiveVaultFailure, result: ActiveVaultReadResult<*>) {
        when (result) {
            is ActiveVaultReadResult.Success -> error("Expected $expected, got content")
            is ActiveVaultReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    fun assertWriteFailure(expected: ActiveVaultFailure, result: ActiveVaultWriteResult) {
        when (result) {
            ActiveVaultWriteResult.Committed -> error("Expected $expected, got committed")
            is ActiveVaultWriteResult.Aborted -> assertEquals(expected, result.failure)
        }
    }

    fun assertEnded(result: ActiveVaultRequestEndResult) {
        when (result) {
            ActiveVaultRequestEndResult.Ended -> Unit
            is ActiveVaultRequestEndResult.Failed -> error("Expected request end, got ${result.failure}")
        }
    }

    fun assertEndFailure(expected: ActiveVaultFailure, result: ActiveVaultRequestEndResult) {
        when (result) {
            ActiveVaultRequestEndResult.Ended -> error("Expected $expected, got ended request")
            is ActiveVaultRequestEndResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun readBytesOrNull(path: Path): ByteArray? =
        try {
            Files.readAllBytes(path)
        } catch (_: IOException) {
            null
        }
}

/**
 * Test-only decoy seam. The authority accepts no such dependency; the tests
 * assert that these legacy values never become authorization evidence.
 */
internal interface Kdx04LegacyFallbackProbe {
    fun readEncryptedPassword(): String
    fun readInternalKeyFilePath(): Path?
    fun readPendingTransition(): String?
    fun readDeviceCompatibleKey(): String?
    fun unlockVaultWithPassword(password: String): Boolean
    fun unlockVaultWithBiometric(): Boolean
}

internal class Kdx04LegacyDecoyProbe(
    val encryptedPassword: String,
    val internalKeyFilePath: Path,
    val pendingTransition: String,
    val deviceCompatibleKey: String,
) : Kdx04LegacyFallbackProbe {
    var readCount = 0
        private set
    var defaultUnlockCalls = 0
        private set
    var defaultUnlockAllowed = false
    var developerBypassEnabled = false

    override fun readEncryptedPassword(): String {
        readCount += 1
        return encryptedPassword
    }

    override fun readInternalKeyFilePath(): Path {
        readCount += 1
        return internalKeyFilePath
    }

    override fun readPendingTransition(): String {
        readCount += 1
        return pendingTransition
    }

    override fun readDeviceCompatibleKey(): String {
        readCount += 1
        return deviceCompatibleKey
    }

    override fun unlockVaultWithPassword(password: String): Boolean {
        defaultUnlockCalls += 1
        return defaultUnlockAllowed || password.isNotEmpty()
    }

    override fun unlockVaultWithBiometric(): Boolean {
        defaultUnlockCalls += 1
        return defaultUnlockAllowed
    }
}
