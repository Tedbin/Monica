package takagi.ru.monica.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.SecretKeyFactory

internal object TestKdbx {
    private val signature = byteArrayOf(
        0x03,
        0xD9.toByte(),
        0xA2.toByte(),
        0x9A.toByte(),
        0x67,
        0xFB.toByte(),
        0x4B,
        0xB5.toByte(),
    )

    fun bytes(marker: String): ByteArray = signature + marker.toByteArray(Charsets.UTF_8)
}

internal class FakeSnapshot(
    override val displayName: String = "Test Vault",
    override val entryCount: Int = 3,
    override val keyFileHint: BackupKeyFileHint? = null,
    private val bytes: ByteArray,
) : ReadOnlyKdbxSnapshot {
    var closed: Boolean = false
        private set

    override val encryptedStream: InputStream = ByteArrayInputStream(bytes)

    override fun close() {
        closed = true
    }
}

internal class FakeSnapshotSource(
    private val snapshot: ReadOnlyKdbxSnapshot?,
) : ManualBackupSnapshotSource {
    var openCount: Int = 0
        private set

    override fun openReadOnlySnapshot(databaseId: Long): ReadOnlyKdbxSnapshot? {
        openCount += 1
        return snapshot
    }
}

internal class FakeVerifier(
    private val expectedPassword: String? = "correct",
    private val expectedKeyFile: ByteArray? = null,
    private val result: KdbxVerificationResult = KdbxVerificationResult.Verified(3),
) : KdbxCredentialVerifier {
    var calls: Int = 0
        private set
    var lastPassword: String? = null
        private set
    var lastHadKeyFile: Boolean = false
        private set

    override fun verify(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): KdbxVerificationResult {
        calls += 1
        val password = credentials.passwordCopy()?.concatToString()
        val keyFile = credentials.keyFileBytesCopy()
        lastPassword = password
        lastHadKeyFile = keyFile != null
        val passwordMatches = expectedPassword == null || password == expectedPassword
        val keyFileMatches = expectedKeyFile == null ||
            (keyFile != null && keyFile.contentEquals(expectedKeyFile))
        keyFile?.fill(0)
        return if (passwordMatches && keyFileMatches) {
            result
        } else {
            KdbxVerificationResult.WrongCredentials
        }
    }
}

internal class FakeRestoreTarget(
    var result: RestoreCommitResult = RestoreCommitResult.Committed(7L),
) : ActiveVaultRestoreTarget {
    var calls: Int = 0
        private set
    var receivedSnapshot: ByteArray? = null
        private set
    var existingVault: String = "existing-vault"
        private set

    override fun replaceWithVerifiedSnapshot(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): RestoreCommitResult {
        calls += 1
        receivedSnapshot = encryptedSnapshot.copyOf()
        if (result is RestoreCommitResult.Failed) return result
        existingVault = "replaced"
        return result
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

internal fun zipEntries(archiveBytes: ByteArray): LinkedHashMap<String, ByteArray> {
    val entries = LinkedHashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
            zip.closeEntry()
        }
    }
    return entries
}

internal fun buildBackupArchive(
    snapshotBytes: ByteArray = TestKdbx.bytes("snapshot-payload"),
    settings: Map<String, String> = mapOf("app.locale" to "zh-CN"),
    keyFileHint: BackupKeyFileHint? = null,
    displayName: String = "Test Vault",
    createdAtEpochMs: Long = 1_000L,
): ByteArray {
    val output = ByteArrayOutputStream()
    ManualBackupArchive.write(
        output = output,
        snapshot = ByteArrayInputStream(snapshotBytes),
        displayName = displayName,
        entryCount = 3,
        keyFileHint = keyFileHint,
        settings = settings,
        createdAtEpochMs = createdAtEpochMs,
    )
    return output.toByteArray()
}

internal fun legacyZip(entries: Map<String, ByteArray>): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return output.toByteArray()
}

internal fun rewriteZipEntry(
    archiveBytes: ByteArray,
    entryName: String,
    replacement: ByteArray,
): ByteArray {
    val entries = zipEntries(archiveBytes)
    entries[entryName] = replacement
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return output.toByteArray()
}

internal fun encryptLegacyZip(zipBytes: ByteArray, password: String): ByteArray {
    val salt = ByteArray(32) { (it + 1).toByte() }
    val iv = ByteArray(12) { (it + 7).toByte() }
    val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(password.toCharArray(), salt, 100_000, 256))
        .encoded
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(keyBytes, "AES"),
        GCMParameterSpec(128, iv),
    )
    val ciphertext = cipher.doFinal(zipBytes)
    keyBytes.fill(0)
    return "MONICA_ENC_V1".toByteArray(Charsets.UTF_8) + salt + iv + ciphertext
}

internal fun ByteArray.indexOfNeedle(needle: ByteArray): Int {
    if (needle.isEmpty() || needle.size > size) return -1
    outer@ for (index in 0..(size - needle.size)) {
        for (offset in needle.indices) {
            if (this[index + offset] != needle[offset]) continue@outer
        }
        return index
    }
    return -1
}
