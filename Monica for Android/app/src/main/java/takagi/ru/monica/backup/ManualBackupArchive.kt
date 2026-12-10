package takagi.ru.monica.backup

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ManualBackupManifest(
    val format: String,
    val formatVersion: Int,
    val createdAtEpochMs: Long,
    val vault: ManualBackupVault,
    val settings: Map<String, String> = emptyMap(),
    val security: ManualBackupSecurityDeclaration = ManualBackupSecurityDeclaration(),
)

@Serializable
data class ManualBackupVault(
    val displayName: String,
    val entryCount: Int,
    val snapshotSizeBytes: Long,
    val snapshotSha256: String,
    val keyFile: BackupKeyFileHint? = null,
)

@Serializable
data class ManualBackupSecurityDeclaration(
    val containsCredentialMaterial: Boolean = false,
    val containsKeyFileBytes: Boolean = false,
    val containsSessionCache: Boolean = false,
)

internal class NotKdbxSnapshotException : Exception("Snapshot is not an encrypted KDBX file")

internal class ArchiveTooLargeException : Exception("Archive exceeds the supported size")

sealed interface ManualBackupArchiveContent {
    data class SingleKdbx(
        val manifest: ManualBackupManifest,
        val snapshotBytes: ByteArray,
    ) : ManualBackupArchiveContent

    data class Legacy(
        val entries: List<LegacyArchiveEntry>,
    ) : ManualBackupArchiveContent

    data class EncryptedLegacy(
        val encryptedBytes: ByteArray,
    ) : ManualBackupArchiveContent

    data class Invalid(
        val reason: ArchiveInvalidReason,
    ) : ManualBackupArchiveContent

    data object Unrecognized : ManualBackupArchiveContent
}

enum class ArchiveInvalidReason {
    MALFORMED_ZIP,
    UNSAFE_ENTRY_PATH,
    DUPLICATE_ENTRY,
    ENTRY_TOO_LARGE,
    MANIFEST_INVALID,
    UNSUPPORTED_FORMAT,
    SNAPSHOT_MISSING,
    SNAPSHOT_NOT_KDBX,
    CHECKSUM_MISMATCH,
    UNEXPECTED_ENTRY,
    SECRET_MATERIAL_PRESENT,
    LEGACY_PASSWORD_REQUIRED,
    LEGACY_CREDENTIAL_REJECTED,
    LEGACY_DECRYPTION_FAILED,
}

/**
 * Single-KDBX manual backup container.
 *
 * Entries:
 *  - `vault.kdbx`: the encrypted KDBX snapshot, byte-for-byte.
 *  - `manifest.json`: non-secret metadata, checksum and allowlisted settings.
 *
 * No key file, password, session cache or decrypted content is ever written.
 * The snapshot entry is written first and hashed while streaming; the manifest
 * is appended afterwards, so no plaintext intermediate file is required.
 */
object ManualBackupArchive {
    const val FORMAT: String = "monica.single-kdbx.manual-backup"
    const val FORMAT_VERSION: Int = 1
    const val MANIFEST_ENTRY: String = "manifest.json"
    const val SNAPSHOT_ENTRY: String = "vault.kdbx"

    const val MAX_MANIFEST_BYTES: Int = 1024 * 1024
    const val MAX_LEGACY_ENTRY_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_UNCOMPRESSED_BYTES: Long = 640L * 1024L * 1024L

    private const val LEGACY_ENCRYPTED_HEADER = "MONICA_ENC_V1"
    private const val COPY_BUFFER_SIZE = 64 * 1024

    private val zipMagic = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val emptyZipMagic = byteArrayOf(0x50, 0x4B, 0x05, 0x06)

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    data class Written(
        val manifest: ManualBackupManifest,
        val snapshotSha256: String,
        val snapshotSizeBytes: Long,
        val archiveBytesWritten: Long,
    )

    fun write(
        output: OutputStream,
        snapshot: InputStream,
        displayName: String,
        entryCount: Int,
        keyFileHint: BackupKeyFileHint?,
        settings: Map<String, String>,
        createdAtEpochMs: Long,
    ): Written {
        val sanitizedSettings = BackupSettingsPolicy.sanitize(settings)
        val sanitizedHint = BackupKeyFileHintPolicy.sanitize(keyFileHint)
        val safeDisplayName = sanitizeDisplayName(displayName)

        val counting = CountingOutputStream(output)
        val zip = ZipOutputStream(counting, Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffered = if (snapshot is BufferedInputStream) {
            snapshot
        } else {
            BufferedInputStream(snapshot, COPY_BUFFER_SIZE)
        }

        val header = ByteArray(KdbxSnapshotPolicy.HEADER_SIZE)
        readFully(buffered, header)
        if (!KdbxSnapshotPolicy.isKdbxHeader(header)) throw NotKdbxSnapshotException()

        zip.putNextEntry(ZipEntry(SNAPSHOT_ENTRY).apply { time = createdAtEpochMs })
        zip.write(header)
        digest.update(header)
        var snapshotSize = header.size.toLong()
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val read = buffered.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            snapshotSize += read
            if (snapshotSize > KdbxSnapshotPolicy.MAX_SNAPSHOT_BYTES) {
                throw ArchiveTooLargeException()
            }
            zip.write(buffer, 0, read)
            digest.update(buffer, 0, read)
        }
        zip.closeEntry()

        val sha256 = digest.digest().toHex()
        val manifest = ManualBackupManifest(
            format = FORMAT,
            formatVersion = FORMAT_VERSION,
            createdAtEpochMs = createdAtEpochMs,
            vault = ManualBackupVault(
                displayName = safeDisplayName,
                entryCount = entryCount.coerceAtLeast(0),
                snapshotSizeBytes = snapshotSize,
                snapshotSha256 = sha256,
                keyFile = sanitizedHint,
            ),
            settings = sanitizedSettings,
            security = ManualBackupSecurityDeclaration(),
        )
        val manifestBytes = json
            .encodeToString(ManualBackupManifest.serializer(), manifest)
            .toByteArray(Charsets.UTF_8)
        if (manifestBytes.size > MAX_MANIFEST_BYTES) throw ArchiveTooLargeException()

        zip.putNextEntry(ZipEntry(MANIFEST_ENTRY).apply { time = createdAtEpochMs })
        zip.write(manifestBytes)
        zip.closeEntry()
        zip.finish()
        zip.flush()

        return Written(
            manifest = manifest,
            snapshotSha256 = sha256,
            snapshotSizeBytes = snapshotSize,
            archiveBytesWritten = counting.count,
        )
    }

    fun read(archiveBytes: ByteArray): ManualBackupArchiveContent {
        if (archiveBytes.size > MAX_UNCOMPRESSED_BYTES) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.ENTRY_TOO_LARGE)
        }
        if (hasEncryptedLegacyHeader(archiveBytes)) {
            return ManualBackupArchiveContent.EncryptedLegacy(archiveBytes)
        }
        if (!hasZipMagic(archiveBytes)) {
            return ManualBackupArchiveContent.Unrecognized
        }

        var manifestBytes: ByteArray? = null
        var snapshotBytes: ByteArray? = null
        val otherEntries = ArrayList<LegacyArchiveEntry>()
        val seenNames = HashSet<String>()
        var totalUncompressed = 0L

        try {
            ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = normalizeEntryName(entry.name)
                    if (name == null) {
                        zip.closeEntry()
                        continue
                    }
                    if (!seenNames.add(name)) {
                        return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.DUPLICATE_ENTRY)
                    }
                    if (name == MANIFEST_ENTRY) {
                        val payload = readEntry(zip, MAX_MANIFEST_BYTES.toLong())
                        manifestBytes = payload
                        totalUncompressed += payload.size
                    } else if (name == SNAPSHOT_ENTRY) {
                        val payload = readEntry(zip, KdbxSnapshotPolicy.MAX_SNAPSHOT_BYTES)
                        snapshotBytes = payload
                        totalUncompressed += payload.size
                    } else {
                        val payload = readEntry(zip, MAX_LEGACY_ENTRY_BYTES)
                        totalUncompressed += payload.size
                        otherEntries += LegacyArchiveEntry(path = name, bytes = payload)
                    }
                    if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                        return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.ENTRY_TOO_LARGE)
                    }
                    zip.closeEntry()
                }
            }
        } catch (_: ArchiveTooLargeException) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.ENTRY_TOO_LARGE)
        } catch (_: IllegalArgumentException) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.UNSAFE_ENTRY_PATH)
        } catch (_: Exception) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.MALFORMED_ZIP)
        }

        if (manifestBytes == null) {
            return if (otherEntries.any { LegacyBackupClassifier.isBusinessEntry(it.path) }) {
                ManualBackupArchiveContent.Legacy(otherEntries)
            } else {
                ManualBackupArchiveContent.Unrecognized
            }
        }

        if (snapshotBytes == null) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.SNAPSHOT_MISSING)
        }
        if (otherEntries.isNotEmpty()) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.UNEXPECTED_ENTRY)
        }

        val manifest = try {
            json.decodeFromString(ManualBackupManifest.serializer(), manifestBytes.decodeToString())
        } catch (_: Exception) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.MANIFEST_INVALID)
        }
        if (manifest.format != FORMAT) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.UNSUPPORTED_FORMAT)
        }
        if (manifest.formatVersion != FORMAT_VERSION) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.UNSUPPORTED_FORMAT)
        }
        if (manifest.security.containsCredentialMaterial ||
            manifest.security.containsKeyFileBytes ||
            manifest.security.containsSessionCache
        ) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.SECRET_MATERIAL_PRESENT)
        }
        if (manifest.vault.displayName.isBlank() ||
            manifest.vault.displayName.length > MAX_DISPLAY_NAME_LENGTH ||
            manifest.vault.displayName.any(Char::isISOControl) ||
            manifest.vault.entryCount < 0
        ) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.MANIFEST_INVALID)
        }

        val sanitizedSettings = try {
            BackupSettingsPolicy.sanitize(manifest.settings)
        } catch (_: Exception) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.SECRET_MATERIAL_PRESENT)
        }
        if (sanitizedSettings != manifest.settings) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.SECRET_MATERIAL_PRESENT)
        }
        val sanitizedHint = try {
            BackupKeyFileHintPolicy.sanitize(manifest.vault.keyFile)
        } catch (_: Exception) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.MANIFEST_INVALID)
        }
        if (sanitizedHint != manifest.vault.keyFile?.takeIf { it.required }) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.MANIFEST_INVALID)
        }

        if (snapshotBytes.size.toLong() != manifest.vault.snapshotSizeBytes) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.CHECKSUM_MISMATCH)
        }
        val actualSha256 = MessageDigest.getInstance("SHA-256").digest(snapshotBytes).toHex()
        if (!actualSha256.equals(manifest.vault.snapshotSha256, ignoreCase = true)) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.CHECKSUM_MISMATCH)
        }
        if (!KdbxSnapshotPolicy.isKdbxHeader(snapshotBytes)) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.SNAPSHOT_NOT_KDBX)
        }

        return ManualBackupArchiveContent.SingleKdbx(
            manifest = manifest,
            snapshotBytes = snapshotBytes,
        )
    }

    fun read(input: InputStream): ManualBackupArchiveContent {
        val bytes = try {
            input.readAllLimited(MAX_UNCOMPRESSED_BYTES)
        } catch (_: ArchiveTooLargeException) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.ENTRY_TOO_LARGE)
        } catch (_: Exception) {
            return ManualBackupArchiveContent.Unrecognized
        }
        return read(bytes)
    }

    private fun sanitizeDisplayName(raw: String): String {
        val filtered = raw.trim()
            .take(MAX_DISPLAY_NAME_LENGTH)
            .filterNot(Char::isISOControl)
            .trim()
        return filtered.ifEmpty { "KeePass" }
    }

    private fun normalizeEntryName(raw: String): String? {
        val name = raw.replace('\\', '/').trimStart('/')
        if (name.isEmpty() || name.endsWith('/')) return null
        if (name.any { it == '\u0000' }) throw IllegalArgumentException("Invalid entry name")
        val segments = name.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IllegalArgumentException("Unsafe entry path")
        }
        return name
    }

    private fun readEntry(zip: ZipInputStream, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > limit) throw ArchiveTooLargeException()
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read <= 0) throw NotKdbxSnapshotException()
            offset += read
        }
    }

    private fun hasEncryptedLegacyHeader(bytes: ByteArray): Boolean {
        val header = LEGACY_ENCRYPTED_HEADER.toByteArray(Charsets.UTF_8)
        if (bytes.size < header.size) return false
        for (index in header.indices) {
            if (bytes[index] != header[index]) return false
        }
        return true
    }

    private fun hasZipMagic(bytes: ByteArray): Boolean =
        startsWith(bytes, zipMagic) || startsWith(bytes, emptyZipMagic)

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (index in prefix.indices) {
            if (bytes[index] != prefix[index]) return false
        }
        return true
    }

    private class CountingOutputStream(
        private val delegate: OutputStream,
    ) : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()
    }

    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val result = CharArray(size * 2)
        for (index in indices) {
            val value = this[index].toInt() and 0xFF
            result[index * 2] = digits[value ushr 4]
            result[index * 2 + 1] = digits[value and 0x0F]
        }
        return String(result)
    }

    private fun InputStream.readAllLimited(limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > limit) throw ArchiveTooLargeException()
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private const val MAX_DISPLAY_NAME_LENGTH = 256
}
