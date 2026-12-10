package takagi.ru.monica.keepass.kdx02

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.errors.KeyfileError
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-02-A test-only prototype for a single active KDBX access seam.
 *
 * This file deliberately does not reference SecurityManager, SessionManager,
 * LocalKeePassDatabase, encryptedPassword, internal key-file copies, pending
 * transitions, device-compatible keys, or developer bypass settings. The only
 * credential input is the material supplied to [open] for this attempt.
 *
 * It is not a production implementation and must not be wired into UI or
 * business code. Data-source selection remains undecided.
 */
class Kdx02VaultAccessPrototype(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sessionTimeoutMillis: Long = 10 * 60 * 1000L,
    @Suppress("UNUSED_PARAMETER")
    private val legacyFallbackProbe: Kdx02LegacyFallbackProbe? = null,
) {
    private data class ActiveSession(
        val sessionId: String,
        val databaseId: Long,
        val sourcePath: Path,
        val sourceRevision: String,
        val readOnly: Boolean,
        val lockGeneration: Long,
        val openedAtMillis: Long,
        val expiresAtMillis: Long,
        val entries: List<Kdx02EntryView>,
    )

    private data class LeaseRecord(
        val lease: Kdx02Lease,
        val sessionId: String,
    )

    private var lockGeneration: Long = 0L
    private var activeSession: ActiveSession? = null
    private val leases = linkedMapOf<String, LeaseRecord>()

    fun open(
        request: Kdx02OpenRequest,
        beforePublish: () -> Unit = {},
    ): Kdx02OpenResult {
        val generationAtStart = synchronized(this) {
            revokeAllInternal()
        }

        if (request.credential is OpenMaterial.Cancelled) {
            return Kdx02OpenResult.Failed(OpenFailure.Cancelled)
        }

        val sourceBytes = try {
            Files.readAllBytes(request.source.path)
        } catch (_: NoSuchFileException) {
            return Kdx02OpenResult.Failed(OpenFailure.SourceUnavailable)
        } catch (_: IOException) {
            return Kdx02OpenResult.Failed(OpenFailure.SourceUnavailable)
        }

        val keyFileBytes = try {
            when (val credential = request.credential) {
                is OpenMaterial.PasswordOnly -> null
                is OpenMaterial.KeyFileOnly -> Files.readAllBytes(credential.keyFilePath)
                is OpenMaterial.PasswordAndKeyFile ->
                    Files.readAllBytes(credential.keyFilePath)
                OpenMaterial.Cancelled -> error("cancelled credentials were handled above")
            }
        } catch (_: NoSuchFileException) {
            return Kdx02OpenResult.Failed(OpenFailure.CredentialSourceUnavailable)
        } catch (_: IOException) {
            return Kdx02OpenResult.Failed(OpenFailure.CredentialSourceUnavailable)
        }

        val credentials = try {
            when (val credential = request.credential) {
                is OpenMaterial.PasswordOnly ->
                    Credentials.from(EncryptedValue.fromString(credential.password))
                is OpenMaterial.KeyFileOnly ->
                    Credentials.from(keyFileBytes ?: error("key file bytes are required"))
                is OpenMaterial.PasswordAndKeyFile ->
                    Credentials.from(
                        EncryptedValue.fromString(credential.password),
                        keyFileBytes ?: error("key file bytes are required"),
                    )
                OpenMaterial.Cancelled ->
                    error("cancelled credentials were handled above")
            }
        } catch (_: KeyfileError) {
            return Kdx02OpenResult.Failed(OpenFailure.InvalidCredential)
        } catch (_: IllegalArgumentException) {
            return Kdx02OpenResult.Failed(OpenFailure.InvalidCredential)
        }

        val database = try {
            KeePassDatabase.decode(
                ByteArrayInputStream(sourceBytes),
                credentials,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
        } catch (_: CryptoError.InvalidKey) {
            return Kdx02OpenResult.Failed(OpenFailure.InvalidCredential)
        } catch (_: KeyfileError) {
            return Kdx02OpenResult.Failed(OpenFailure.InvalidCredential)
        } catch (_: FormatError) {
            return Kdx02OpenResult.Failed(OpenFailure.CorruptedSource)
        } catch (_: IOException) {
            return Kdx02OpenResult.Failed(OpenFailure.CorruptedSource)
        } catch (_: IllegalArgumentException) {
            return Kdx02OpenResult.Failed(OpenFailure.CorruptedSource)
        }

        val entries = flattenEntries(database.content.group, request.source.databaseId)
        val now = clock()
        val sessionId = UUID.randomUUID().toString()
        val sourceRevision = revisionOf(sourceBytes)

        beforePublish()

        return synchronized(this) {
            if (lockGeneration != generationAtStart) {
                return@synchronized Kdx02OpenResult.Failed(OpenFailure.Locked)
            }

            val session = ActiveSession(
                sessionId = sessionId,
                databaseId = request.source.databaseId,
                sourcePath = request.source.path,
                sourceRevision = sourceRevision,
                readOnly = request.source.readOnly,
                lockGeneration = lockGeneration,
                openedAtMillis = now,
                expiresAtMillis = now + sessionTimeoutMillis.coerceAtLeast(1L),
                entries = entries,
            )
            activeSession = session
            Kdx02OpenResult.Opened(session.toHandle())
        }
    }

    fun requestLease(
        session: Kdx02SessionHandle,
        purpose: Kdx02Purpose,
        callerIdentity: String,
        ttlMillis: Long = 60_000L,
    ): Kdx02LeaseResult = synchronized(this) {
        val active = activeSession
            ?: return@synchronized Kdx02LeaseResult.Failed(OpenFailure.Locked)
        if (session.sessionId != active.sessionId || session.lockGeneration != lockGeneration) {
            return@synchronized Kdx02LeaseResult.Failed(OpenFailure.Locked)
        }
        if (session.databaseId != active.databaseId) {
            return@synchronized Kdx02LeaseResult.Failed(OpenFailure.CrossVaultRejected)
        }
        if (session.sourceRevision != active.sourceRevision) {
            return@synchronized Kdx02LeaseResult.Failed(OpenFailure.SourceChanged)
        }

        val now = clock()
        if (now >= active.expiresAtMillis || now >= session.expiresAtMillis) {
            return@synchronized Kdx02LeaseResult.Failed(OpenFailure.Expired)
        }

        val lease = Kdx02Lease(
            leaseId = UUID.randomUUID().toString(),
            sessionId = active.sessionId,
            databaseId = active.databaseId,
            sourceRevision = active.sourceRevision,
            purpose = purpose,
            callerIdentity = callerIdentity,
            lockGeneration = lockGeneration,
            expiresAtMillis = minOf(
                now + ttlMillis.coerceAtLeast(1L),
                active.expiresAtMillis,
            ),
        )
        leases[lease.leaseId] = LeaseRecord(lease = lease, sessionId = active.sessionId)
        Kdx02LeaseResult.Granted(lease)
    }

    fun list(
        lease: Kdx02Lease,
        beforePublish: () -> Unit = {},
    ): Kdx02ReadResult<List<Kdx02EntryView>> =
        readWithLease(lease, beforePublish) { session ->
            Kdx02ReadResult.Success(session.entries.sortedBy { it.title })
        }

    fun search(
        lease: Kdx02Lease,
        term: String,
        beforePublish: () -> Unit = {},
    ): Kdx02ReadResult<List<Kdx02EntryView>> =
        readWithLease(lease, beforePublish) { session ->
            val needle = term.trim()
            val matches = if (needle.isEmpty()) {
                session.entries
            } else {
                session.entries.filter { entry ->
                    entry.searchText().contains(needle, ignoreCase = true)
                }
            }
            Kdx02ReadResult.Success(matches.sortedBy { it.title })
        }

    fun detail(
        lease: Kdx02Lease,
        entryUuid: String,
        beforePublish: () -> Unit = {},
    ): Kdx02ReadResult<Kdx02EntryView> =
        readWithLease(lease, beforePublish) { session ->
            val entry = session.entries.firstOrNull { it.uuid == entryUuid }
                ?: return@readWithLease Kdx02ReadResult.Failure(OpenFailure.NotFound)
            Kdx02ReadResult.Success(entry)
        }

    fun write(
        lease: Kdx02Lease,
        mutation: Kdx02Mutation,
    ): Kdx02WriteResult = synchronized(this) {
        validateLease(lease)?.let { failure ->
            return@synchronized Kdx02WriteResult.Aborted(failure)
        }
        val session = activeSession ?: return@synchronized Kdx02WriteResult.Aborted(
            OpenFailure.Locked
        )
        if (session.readOnly) {
            return@synchronized Kdx02WriteResult.Aborted(OpenFailure.ReadOnly)
        }

        // KDX-03 owns commit/recovery. This checkpoint must not fake a commit.
        Kdx02WriteResult.Aborted(OpenFailure.WriteUnavailable)
    }

    fun lock() {
        synchronized(this) {
            revokeAllInternal()
        }
    }

    fun onMainTaskRemoved() {
        lock()
    }

    fun onProcessRestart() {
        lock()
    }

    /**
     * Test-only observation hook: makes an already-open lease observe a new
     * source revision without pretending the stale in-memory content is fresh.
     */
    fun simulateExternalSourceRevisionChange(newRevision: String) {
        synchronized(this) {
            val session = activeSession ?: return@synchronized
            activeSession = session.copy(sourceRevision = newRevision)
        }
    }

    private fun <T> readWithLease(
        lease: Kdx02Lease,
        beforePublish: () -> Unit,
        build: (ActiveSession) -> Kdx02ReadResult<T>,
    ): Kdx02ReadResult<T> {
        val first = synchronized(this) {
            val failure = validateLease(lease)
            if (failure != null) {
                return@synchronized Kdx02ReadResult.Failure(failure)
            }
            build(activeSession ?: error("validated lease without an active session"))
        }

        if (first is Kdx02ReadResult.Failure) {
            return first
        }

        beforePublish()

        return synchronized(this) {
            val failure = validateLease(lease)
            if (failure != null) {
                Kdx02ReadResult.Failure(failure)
            } else {
                first
            }
        }
    }

    private fun validateLease(lease: Kdx02Lease): OpenFailure? {
        val session = activeSession ?: return OpenFailure.Locked
        val record = leases[lease.leaseId] ?: return OpenFailure.Locked
        if (record.sessionId != session.sessionId ||
            lease.sessionId != session.sessionId ||
            lease.lockGeneration != lockGeneration
        ) {
            return OpenFailure.Locked
        }
        if (lease.databaseId != session.databaseId) {
            return OpenFailure.CrossVaultRejected
        }
        if (lease.sourceRevision != session.sourceRevision) {
            return OpenFailure.SourceChanged
        }

        val now = clock()
        if (now >= lease.expiresAtMillis || now >= session.expiresAtMillis) {
            return OpenFailure.Expired
        }
        return null
    }

    private fun revokeAllInternal(): Long {
        lockGeneration += 1
        activeSession = null
        leases.clear()
        return lockGeneration
    }

    private fun ActiveSession.toHandle() = Kdx02SessionHandle(
        sessionId = sessionId,
        databaseId = databaseId,
        sourceRevision = sourceRevision,
        readOnly = readOnly,
        lockGeneration = lockGeneration,
        expiresAtMillis = expiresAtMillis,
    )

    private fun flattenEntries(
        group: Group,
        databaseId: Long,
        parentPath: String = "",
    ): List<Kdx02EntryView> {
        val groupPath = if (parentPath.isEmpty()) group.name else "$parentPath/${group.name}"
        val entries = group.entries.map { entry ->
            entry.toView(databaseId = databaseId, groupPath = groupPath)
        }.toMutableList()
        group.groups.forEach { child ->
            entries += flattenEntries(child, databaseId, groupPath)
        }
        return entries
    }

    private fun Entry.toView(databaseId: Long, groupPath: String): Kdx02EntryView {
        val standardFields = setOf("Title", "UserName", "Password", "URL", "Notes")
        return Kdx02EntryView(
            databaseId = databaseId,
            uuid = uuid.toString(),
            title = fields["Title"]?.content.orEmpty(),
            userName = fields["UserName"]?.content.orEmpty(),
            password = fields["Password"]?.content.orEmpty(),
            url = fields["URL"]?.content.orEmpty(),
            notes = fields["Notes"]?.content.orEmpty(),
            customFields = fields.entries
                .filter { (key, _) -> key !in standardFields }
                .associate { (key, value) -> key to value.content },
            groupPath = groupPath,
        )
    }

    private fun Kdx02EntryView.searchText(): String = buildString {
        append(title)
        append('\n')
        append(userName)
        append('\n')
        append(url)
        append('\n')
        append(notes)
        append('\n')
        append(groupPath)
        customFields.toSortedMap().forEach { (key, value) ->
            append('\n')
            append(key)
            append('=')
            append(value)
        }
    }

    private fun revisionOf(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

data class Kdx02SourceDescriptor(
    val databaseId: Long,
    val path: Path,
    val readOnly: Boolean = false,
)

/**
 * Test-only decoy seam. The prototype intentionally never reads this interface;
 * it exists so tests can detect accidental legacy fallback use.
 */
interface Kdx02LegacyFallbackProbe {
    fun readEncryptedPassword(): String
    fun readInternalKeyFilePath(): Path?
    fun readPendingTransition(): String?
    fun readDeviceCompatibleKey(): String?
    fun unlockVaultWithPassword(password: String): Boolean
    fun unlockVaultWithBiometric(): Boolean
}

data class Kdx02OpenRequest(
    val source: Kdx02SourceDescriptor,
    val credential: OpenMaterial,
)

sealed interface OpenMaterial {
    data class PasswordOnly(val password: String) : OpenMaterial
    data class KeyFileOnly(val keyFilePath: Path) : OpenMaterial
    data class PasswordAndKeyFile(
        val password: String,
        val keyFilePath: Path,
    ) : OpenMaterial
    data object Cancelled : OpenMaterial
}

enum class Kdx02Purpose {
    HOME,
    AUTOFILL,
    IME,
    PASSKEY,
    ATTACHMENT,
    BACKUP_EXPORT,
}

data class Kdx02SessionHandle(
    val sessionId: String,
    val databaseId: Long,
    val sourceRevision: String,
    val readOnly: Boolean,
    val lockGeneration: Long,
    val expiresAtMillis: Long,
)

data class Kdx02Lease(
    val leaseId: String,
    val sessionId: String,
    val databaseId: Long,
    val sourceRevision: String,
    val purpose: Kdx02Purpose,
    val callerIdentity: String,
    val lockGeneration: Long,
    val expiresAtMillis: Long,
)

data class Kdx02EntryView(
    val databaseId: Long,
    val uuid: String,
    val title: String,
    val userName: String,
    val password: String,
    val url: String,
    val notes: String,
    val customFields: Map<String, String>,
    val groupPath: String,
)

sealed interface Kdx02OpenResult {
    data class Opened(val session: Kdx02SessionHandle) : Kdx02OpenResult
    data class Failed(val failure: OpenFailure) : Kdx02OpenResult
}

sealed interface Kdx02LeaseResult {
    data class Granted(val lease: Kdx02Lease) : Kdx02LeaseResult
    data class Failed(val failure: OpenFailure) : Kdx02LeaseResult
}

sealed interface Kdx02ReadResult<out T> {
    data class Success<T>(val value: T) : Kdx02ReadResult<T>
    data class Failure(val failure: OpenFailure) : Kdx02ReadResult<Nothing>
}

sealed interface Kdx02WriteResult {
    data object Committed : Kdx02WriteResult
    data class Aborted(val failure: OpenFailure) : Kdx02WriteResult
}

sealed interface Kdx02Mutation {
    data class Add(val title: String) : Kdx02Mutation
    data class Update(val entryUuid: String) : Kdx02Mutation
    data class Delete(val entryUuid: String) : Kdx02Mutation
    data class Import(val sourceLabel: String) : Kdx02Mutation
    data class Autosave(val entryUuid: String) : Kdx02Mutation
}

sealed interface OpenFailure {
    data object Locked : OpenFailure
    data object InvalidCredential : OpenFailure
    data object CredentialSourceUnavailable : OpenFailure
    data object SourceUnavailable : OpenFailure
    data object CorruptedSource : OpenFailure
    data object ReadOnly : OpenFailure
    data object SourceChanged : OpenFailure
    data object Expired : OpenFailure
    data object Cancelled : OpenFailure
    data object CrossVaultRejected : OpenFailure
    data object WriteUnavailable : OpenFailure
    data object NotFound : OpenFailure
}
