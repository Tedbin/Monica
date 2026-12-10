package takagi.ru.monica.steam.data

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import takagi.ru.monica.keepass.ActiveVaultAttachmentIds
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.steam.importer.SteamMaFileParser
import takagi.ru.monica.steam.importer.SteamMaFilePayload

/**
 * How one Steam operation may use the single active KDBX.
 *
 * The active session is the only content and write authority in single-vault
 * mode. A missing/expired session fails closed; a read-only source allows
 * browsing and token display but rejects every business or session write.
 */
internal enum class SteamVaultAccessFailure {
    Locked,
    ReadOnly,
    SourceChanged,
    CrossVaultRejected,
    Unavailable,
    WriteFailed,
    DurableNeedsRecovery,
}

internal fun takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.toSteamAccessFailure(): SteamVaultAccessFailure =
    when (this) {
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.Locked ->
            SteamVaultAccessFailure.Locked
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.ReadOnly ->
            SteamVaultAccessFailure.ReadOnly
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.SourceChanged ->
            SteamVaultAccessFailure.SourceChanged
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.CrossVaultRejected ->
            SteamVaultAccessFailure.CrossVaultRejected
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.Denied ->
            SteamVaultAccessFailure.Unavailable
        takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.DurableNeedsRecovery ->
            SteamVaultAccessFailure.DurableNeedsRecovery
        else -> SteamVaultAccessFailure.WriteFailed
    }

/** Immutable view of the active vault session used by Steam gates. */
internal data class SteamVaultSessionState(
    val live: Boolean,
    val databaseId: Long?,
    val readOnly: Boolean,
) {
    companion object {
        val Locked = SteamVaultSessionState(live = false, databaseId = null, readOnly = false)
    }
}

internal object SteamVaultAccessPolicy {
    fun loadRejection(
        state: SteamVaultSessionState,
        expectedDatabaseId: Long?,
    ): SteamVaultAccessFailure? = when {
        !state.live || state.databaseId == null -> SteamVaultAccessFailure.Locked
        expectedDatabaseId != null && expectedDatabaseId != state.databaseId ->
            SteamVaultAccessFailure.CrossVaultRejected
        else -> null
    }

    fun writeRejection(
        state: SteamVaultSessionState,
        expectedDatabaseId: Long?,
    ): SteamVaultAccessFailure? = loadRejection(state, expectedDatabaseId)
        ?: if (state.readOnly) SteamVaultAccessFailure.ReadOnly else null

    fun networkRejection(state: SteamVaultSessionState): SteamVaultAccessFailure? =
        if (state.live && state.databaseId != null) null else SteamVaultAccessFailure.Locked

    /**
     * Token refresh mutates the stored maFile, so it is a write. Read-only
     * sources may keep using a still-valid access token but must not rotate
     * or persist a replacement session.
     */
    fun refreshRejection(
        state: SteamVaultSessionState,
        needsRefresh: Boolean,
    ): SteamVaultAccessFailure? = networkRejection(state)
        ?: if (needsRefresh && state.readOnly) SteamVaultAccessFailure.ReadOnly else null
}

internal sealed interface SteamVaultLoadResult {
    data class Loaded(
        val databaseId: Long,
        val readOnly: Boolean,
        val records: List<SteamKeePassAccountRecord>,
    ) : SteamVaultLoadResult

    data class Failure(val failure: SteamVaultAccessFailure) : SteamVaultLoadResult
}

internal sealed interface SteamVaultWriteResult {
    data class Saved(
        val record: SteamKeePassAccountRecord,
        val sourceRevision: String,
    ) : SteamVaultWriteResult

    data class Deleted(
        val entryUuid: String,
        val sourceRevision: String,
    ) : SteamVaultWriteResult

    data class DurableNeedsRecovery(
        val databaseId: Long,
        val sourceRevision: String?,
        val cause: String? = null,
    ) : SteamVaultWriteResult

    data class Rejected(
        val failure: SteamVaultAccessFailure,
        val cause: String? = null,
    ) : SteamVaultWriteResult
}

internal class SteamVaultWriteRejectedException(
    val failure: SteamVaultAccessFailure,
) : IllegalStateException("Steam vault write rejected: $failure")

/** Raised when a lease-bound attachment read is revoked mid-load. */
internal class SteamVaultAccessRevokedException(
    val failure: SteamVaultAccessFailure,
) : IOException("Steam vault access revoked: $failure")

internal data class SteamVaultWritePayload(
    val existingEntryUuid: String?,
    val groupPath: String?,
    val account: SteamAccount,
)

internal interface SteamVaultWritePort {
    suspend fun upsert(
        databaseId: Long,
        payload: SteamVaultWritePayload,
    ): SteamVaultWriteResult

    suspend fun delete(
        databaseId: Long,
        entryUuid: String,
        groupPath: String?,
    ): SteamVaultWriteResult
}

/**
 * Applies the lock/read-only/cross-vault decision before the KDBX port runs.
 *
 * The counters in tests use this seam to prove a rejected operation never
 * invokes the writer and therefore cannot create a local or partial record.
 */
internal class SteamVaultWriteCoordinator(
    private val session: () -> SteamVaultSessionState,
    private val expectedDatabaseId: () -> Long?,
    private val port: SteamVaultWritePort,
) {
    suspend fun upsert(payload: SteamVaultWritePayload): SteamVaultWriteResult =
        execute { state, databaseId -> port.upsert(databaseId, payload) }

    suspend fun delete(
        entryUuid: String,
        groupPath: String?,
    ): SteamVaultWriteResult =
        execute { _, databaseId -> port.delete(databaseId, entryUuid, groupPath) }

    private suspend fun execute(
        block: suspend (SteamVaultSessionState, Long) -> SteamVaultWriteResult,
    ): SteamVaultWriteResult {
        val state = session()
        val expected = expectedDatabaseId()
        val rejection = SteamVaultAccessPolicy.writeRejection(state, expected)
        if (rejection != null) {
            return SteamVaultWriteResult.Rejected(rejection)
        }
        val databaseId = state.databaseId ?: return SteamVaultWriteResult.Rejected(
            SteamVaultAccessFailure.Locked
        )
        return runCatching { block(state, databaseId) }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            SteamVaultWriteResult.Rejected(
                SteamVaultAccessFailure.WriteFailed,
                error.javaClass.simpleName,
            )
        }
    }
}

/**
 * Reads Steam maFile accounts from the live in-memory entry projection.
 *
 * Only marked entries are considered, only maFile-sized attachments are
 * parsed, and every byte buffer is zeroed after parsing. The loader never
 * writes to Room, preferences or a cache directory.
 */
internal class SteamVaultAccountLoader(
    private val parser: SteamMaFileParser = SteamMaFileParser(),
) {
    fun load(
        databaseId: Long,
        entries: List<ActiveVaultEntry>,
        openAttachment: (entryUuid: String, attachmentId: String) -> InputStream?,
    ): SteamVaultLoadResult {
        val records = mutableListOf<SteamKeePassAccountRecord>()
        var markedCount = 0
        var attachmentReadFailureCount = 0
        for (entry in entries) {
            if (!SteamExternalMaFileContract.isMarked(
                    entry.customFields.map { (name, value) -> name to value }
                )
            ) {
                continue
            }
            markedCount++
            val candidates = SteamExternalMaFileContract.candidateFileNames(
                entry.attachments.map { it.fileName }
            )
                .flatMap { name -> entry.attachments.filter { it.fileName == name } }
                .distinctBy { it.attachmentId }
            var loaded: SteamKeePassAccountRecord? = null
            for (attachment in candidates) {
                if (attachment.sizeBytes <= 0L ||
                    attachment.sizeBytes > SteamExternalMaFileContract.MAX_MAFILE_BYTES
                ) {
                    continue
                }
                val stream = try {
                    openAttachment(entry.uuid, attachment.attachmentId)
                } catch (revoked: SteamVaultAccessRevokedException) {
                    return SteamVaultLoadResult.Failure(revoked.failure)
                } catch (_: IOException) {
                    attachmentReadFailureCount++
                    null
                }
                if (stream == null) {
                    attachmentReadFailureCount++
                    continue
                }
                val bytes = try {
                    readExact(stream, attachment.sizeBytes.toInt())
                } catch (revoked: SteamVaultAccessRevokedException) {
                    return SteamVaultLoadResult.Failure(revoked.failure)
                } catch (_: IOException) {
                    attachmentReadFailureCount++
                    null
                } finally {
                    runCatching { stream.close() }
                }
                if (bytes == null) {
                    continue
                }
                val parsed = try {
                    if (bytes.isEmpty() || bytes.size > SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
                        null
                    } else {
                        parser.parse(
                            maFileContent = bytes.toString(Charsets.UTF_8),
                            fileName = attachment.fileName,
                        )
                    }
                } catch (_: Throwable) {
                    null
                } finally {
                    bytes.fill(0)
                } ?: continue
                val displayName = entry.title.trim().takeIf { title ->
                    title.isNotBlank() && title != parsed.accountName && title != parsed.steamId
                } ?: parsed.displayName
                loaded = SteamKeePassAccountRecord(
                    account = parsed.toVaultAccount(
                        id = SteamKeePassAccountStore.runtimeAccountId(databaseId, entry.uuid)
                    ).copy(
                        displayName = displayName,
                        storageFolderId = entry.groupPath,
                    ),
                    entryUuid = entry.uuid,
                    groupPath = entry.groupPath,
                )
                break
            }
            if (loaded != null) {
                records += loaded
            }
        }
        if (markedCount > 0 && records.isEmpty() && attachmentReadFailureCount > 0) {
            return SteamVaultLoadResult.Failure(SteamVaultAccessFailure.Unavailable)
        }
        val indexed = records.mapIndexed { index, record ->
            record.copy(
                account = record.account.copy(
                    selected = index == 0,
                    sortOrder = index,
                )
            )
        }
        return SteamVaultLoadResult.Loaded(
            databaseId = databaseId,
            readOnly = false,
            records = indexed,
        )
    }

    /**
     * Reads exactly the projected plaintext size into one caller-owned buffer.
     * A short/long stream is rejected, so a stale size cannot smuggle extra
     * bytes into the parser.
     */
    private fun readExact(stream: InputStream, expectedSize: Int): ByteArray? {
        if (expectedSize <= 0 || expectedSize > SteamExternalMaFileContract.MAX_MAFILE_BYTES) {
            return null
        }
        val bytes = ByteArray(expectedSize)
        var offset = 0
        while (offset < expectedSize) {
            val read = stream.read(bytes, offset, expectedSize - offset)
            if (read < 0) {
                bytes.fill(0)
                return null
            }
            if (read == 0) continue
            offset += read
        }
        if (stream.read() >= 0) {
            bytes.fill(0)
            return null
        }
        return bytes
    }
}

internal fun SteamMaFilePayload.toVaultAccount(
    id: Long,
    existing: SteamAccount? = null,
): SteamAccount {
    val now = System.currentTimeMillis()
    return SteamAccount(
        id = id,
        steamId = steamId,
        accountName = accountName,
        displayName = displayName,
        deviceId = deviceId,
        sharedSecret = sharedSecret,
        identitySecret = identitySecret,
        revocationCode = revocationCode,
        tokenGid = tokenGid,
        accessToken = accessToken,
        refreshToken = refreshToken,
        steamLoginSecure = steamLoginSecure,
        rawSteamGuardJson = rawJson,
        selected = existing?.selected ?: true,
        sortOrder = existing?.sortOrder ?: 0,
        createdAt = existing?.createdAt?.takeIf { it > 0L } ?: now,
        updatedAt = now,
        categoryId = existing?.categoryId,
    )
}

internal fun steamMaFileExpectedAttachmentId(bytes: ByteArray, fileName: String): String {
    val hashHex = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
    return ActiveVaultAttachmentIds.encode(hashHex = hashHex, fileName = fileName)
}
