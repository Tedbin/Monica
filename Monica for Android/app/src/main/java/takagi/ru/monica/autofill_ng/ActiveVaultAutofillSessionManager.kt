package takagi.ru.monica.autofill_ng

import java.util.UUID
import takagi.ru.monica.data.model.PasswordUrlRules
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentIndexBuilder
import takagi.ru.monica.keepass.ActiveVaultContentIndexRow
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRequestEndResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.KeePassTotpCodec
import takagi.ru.monica.keepass.KeePassUrlCodec
import takagi.ru.monica.keepass.VaultContentAccess
import takagi.ru.monica.utils.PasswordWebsiteCodec

/** Narrow seam over the main-process active vault; production uses [ActiveVaultAutofillRuntimeAccess]. */
internal interface ActiveVaultAutofillAccess {
    fun currentSession(): ActiveVaultSession?

    fun requestLease(
        session: ActiveVaultSession,
        requestId: String,
        ttlMillis: Long,
    ): ActiveVaultLeaseResult

    fun list(lease: ActiveVaultLease): ActiveVaultReadResult<List<ActiveVaultEntry>>

    fun detail(lease: ActiveVaultLease, nativeUuid: String): ActiveVaultReadResult<ActiveVaultEntry>

    fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long>

    fun complete(lease: ActiveVaultLease): ActiveVaultRequestEndResult
}

/**
 * Process-memory registry of autofill requests bound to one active KDBX session.
 *
 * A request holds only a scoped lease and metadata candidates. A password is
 * read from the authority once, after the request was explicitly authenticated
 * and the lease still matches the same session, revision and lock generation.
 * Nothing here is persisted; a process restart starts empty and every old token
 * becomes unknown.
 */
internal class ActiveVaultAutofillSessionManager(
    private val access: ActiveVaultAutofillAccess,
    private val clock: () -> Long = System::currentTimeMillis,
    private val requestIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val tokenFactory: () -> String = { UUID.randomUUID().toString() },
    private val requestTtlMillis: Long = DEFAULT_REQUEST_TTL_MILLIS,
    private val maxRequests: Int = DEFAULT_MAX_REQUESTS,
) {
    private data class Entry(
        val token: String,
        val scopeKey: String,
        val generation: Long,
        val session: ActiveVaultSession,
        val lease: ActiveVaultLease,
        val packageName: String,
        val webDomain: String?,
        val fieldSignatureKey: String?,
        val candidates: List<ActiveVaultAutofillCandidate>,
        val matched: List<ActiveVaultAutofillCandidate>,
        val createdAtMillis: Long,
        val expiresAtMillis: Long,
        var authenticatedAtMillis: Long? = null,
        var consumed: Boolean = false,
    )

    private data class LockedEntry(
        val token: String,
        val scopeKey: String,
        val generation: Long,
        val packageName: String,
        val webDomain: String?,
        val appDisplayName: String?,
        val fieldSignatureKey: String?,
        val config: ActiveVaultAutofillMatchConfig,
        val createdAtMillis: Long,
        val expiresAtMillis: Long,
    )

    private val entries = linkedMapOf<String, Entry>()
    private val lockedEntries = linkedMapOf<String, LockedEntry>()
    private val latestGenerationByScope = mutableMapOf<String, Long>()
    private val terminalFailures = linkedMapOf<String, ActiveVaultAutofillFailure>()
    private var generationCounter = 0L

    fun begin(
        packageName: String,
        webDomain: String?,
        appDisplayName: String?,
        fieldSignatureKey: String?,
        config: ActiveVaultAutofillMatchConfig,
    ): ActiveVaultAutofillStartResult = synchronized(this) {
        purgeExpiredLocked()
        val generation = ++generationCounter
        val scopeKey = scopeKey(packageName, webDomain, fieldSignatureKey)
        latestGenerationByScope[scopeKey] = generation
        supersedeScopeLocked(scopeKey)

        val session = access.currentSession()
        if (session == null) {
            val token = tokenFactory()
            val now = clock()
            lockedEntries[token] = LockedEntry(
                token = token,
                scopeKey = scopeKey,
                generation = generation,
                packageName = packageName,
                webDomain = webDomain,
                appDisplayName = appDisplayName,
                fieldSignatureKey = fieldSignatureKey,
                config = config,
                createdAtMillis = now,
                expiresAtMillis = now + requestTtlMillis.coerceAtLeast(1L),
            )
            return@synchronized ActiveVaultAutofillStartResult.Locked(token)
        }

        val leaseResult = access.requestLease(session, requestIdFactory(), requestTtlMillis)
        val lease = when (leaseResult) {
            is ActiveVaultLeaseResult.Granted -> leaseResult.lease
            is ActiveVaultLeaseResult.Failed ->
                return@synchronized ActiveVaultAutofillStartResult.Failed(
                    mapFailure(leaseResult.failure)
                )
        }
        if (lease.sessionId != session.sessionId ||
            lease.databaseId != session.databaseId ||
            lease.sourceId != session.sourceId ||
            lease.sourceRevision != session.sourceRevision
        ) {
            access.complete(lease)
            return@synchronized ActiveVaultAutofillStartResult.Failed(
                ActiveVaultAutofillFailure.Locked
            )
        }

        val listed = when (val result = access.list(lease)) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> {
                access.complete(lease)
                return@synchronized ActiveVaultAutofillStartResult.Failed(mapFailure(result.failure))
            }
        }
        val index = when (val built = ActiveVaultContentIndexBuilder.build(lease, listed)) {
            is ActiveVaultReadResult.Success -> built.value
            is ActiveVaultReadResult.Failure -> {
                access.complete(lease)
                return@synchronized ActiveVaultAutofillStartResult.Failed(mapFailure(built.failure))
            }
        }
        val byUuid = listed.associateBy { it.uuid.lowercase() }
        val candidates = index.rows
            .asSequence()
            .filter { it.kind == ActiveVaultContentKind.PASSWORD && !it.isInRecycleBin }
            .mapNotNull { row ->
                val entry = byUuid[row.id.nativeUuid.lowercase()] ?: return@mapNotNull null
                if (row.id.subKey != null) return@mapNotNull null
                ActiveVaultAutofillCandidate(
                    identity = row.id.uiKey,
                    databaseId = row.id.databaseId,
                    nativeUuid = row.id.nativeUuid,
                    title = row.title.ifBlank { entry.userName.ifBlank { row.id.nativeUuid } },
                    userNameHint = row.subtitle,
                    website = autofillWebsite(row, entry),
                    groupPath = row.groupPath,
                    typeLabel = "PASSWORD",
                    availability = "READY",
                    urlRules = autofillUrlRules(entry),
                )
            }
            .toList()

        val matched = ActiveVaultAutofillMatcher.rank(
            candidates = candidates,
            packageName = packageName,
            webDomain = webDomain,
            appDisplayName = appDisplayName,
            config = config,
        )

        val now = clock()
        val token = tokenFactory()
        entries[token] = Entry(
            token = token,
            scopeKey = scopeKey,
            generation = generation,
            session = session,
            lease = lease,
            packageName = packageName,
            webDomain = webDomain,
            fieldSignatureKey = fieldSignatureKey,
            candidates = candidates,
            matched = matched,
            createdAtMillis = now,
            expiresAtMillis = now + requestTtlMillis.coerceAtLeast(1L),
        )
        while (entries.size > maxRequests) {
            val eldest = entries.entries.firstOrNull() ?: break
            completeAndRemoveLocked(eldest.key)
        }
        ActiveVaultAutofillStartResult.Started(
            token = token,
            candidates = candidates,
            matched = matched,
        )
    }

    fun candidates(token: String): List<ActiveVaultAutofillCandidate> = synchronized(this) {
        val entry = entries[token] ?: return@synchronized emptyList()
        if (validateLocked(entry, requireAuthentication = false) != null) emptyList()
        else entry.candidates.toList()
    }

    /** Ranked context matches; the picker shows these above the full list. */
    fun suggested(token: String): List<ActiveVaultAutofillCandidate> = synchronized(this) {
        val entry = entries[token] ?: return@synchronized emptyList()
        if (validateLocked(entry, requireAuthentication = false) != null) emptyList()
        else entry.matched.toList()
    }

    fun confirmPublish(token: String): ActiveVaultAutofillFailure? = synchronized(this) {
        val entry = entries[token] ?: return@synchronized missingFailure(token)
        validateLocked(entry, requireAuthentication = false)
    }

    fun isCandidate(token: String, identity: String): Boolean = synchronized(this) {
        val entry = entries[token] ?: return@synchronized false
        if (validateLocked(entry, requireAuthentication = false) != null) return@synchronized false
        entry.candidates.any { it.identity == identity }
    }

    fun isRequestValid(token: String): Boolean = synchronized(this) {
        val locked = lockedEntries[token]
        if (locked != null) {
            return@synchronized clock() < locked.expiresAtMillis
        }
        val entry = entries[token] ?: return@synchronized false
        validateLocked(entry, requireAuthentication = false) == null
    }

    fun matchAfterUnlock(token: String): ActiveVaultAutofillStartResult = synchronized(this) {
        purgeExpiredLocked()
        val locked = lockedEntries.remove(token)
            ?: return@synchronized ActiveVaultAutofillStartResult.Failed(missingFailure(token))
        if (clock() > locked.expiresAtMillis) {
            terminalFailures[token] = ActiveVaultAutofillFailure.Expired
            return@synchronized ActiveVaultAutofillStartResult.Failed(ActiveVaultAutofillFailure.Expired)
        }
        val latest = latestGenerationByScope[locked.scopeKey]
        if (latest != null && latest != locked.generation) {
            terminalFailures[token] = ActiveVaultAutofillFailure.Superseded
            return@synchronized ActiveVaultAutofillStartResult.Failed(ActiveVaultAutofillFailure.Superseded)
        }
        val session = access.currentSession()
            ?: return@synchronized ActiveVaultAutofillStartResult.Failed(ActiveVaultAutofillFailure.Locked)

        val leaseResult = access.requestLease(session, requestIdFactory(), requestTtlMillis)
        val lease = when (leaseResult) {
            is ActiveVaultLeaseResult.Granted -> leaseResult.lease
            is ActiveVaultLeaseResult.Failed ->
                return@synchronized ActiveVaultAutofillStartResult.Failed(mapFailure(leaseResult.failure))
        }
        if (lease.sessionId != session.sessionId ||
            lease.databaseId != session.databaseId ||
            lease.sourceId != session.sourceId ||
            lease.sourceRevision != session.sourceRevision
        ) {
            access.complete(lease)
            return@synchronized ActiveVaultAutofillStartResult.Failed(ActiveVaultAutofillFailure.Locked)
        }

        val listed = when (val result = access.list(lease)) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> {
                access.complete(lease)
                return@synchronized ActiveVaultAutofillStartResult.Failed(mapFailure(result.failure))
            }
        }
        val index = when (val built = ActiveVaultContentIndexBuilder.build(lease, listed)) {
            is ActiveVaultReadResult.Success -> built.value
            is ActiveVaultReadResult.Failure -> {
                access.complete(lease)
                return@synchronized ActiveVaultAutofillStartResult.Failed(mapFailure(built.failure))
            }
        }
        val byUuid = listed.associateBy { it.uuid.lowercase() }
        val candidates = index.rows
            .asSequence()
            .filter { it.kind == ActiveVaultContentKind.PASSWORD && !it.isInRecycleBin }
            .mapNotNull { row ->
                val entry = byUuid[row.id.nativeUuid.lowercase()] ?: return@mapNotNull null
                if (row.id.subKey != null) return@mapNotNull null
                ActiveVaultAutofillCandidate(
                    identity = row.id.uiKey,
                    databaseId = row.id.databaseId,
                    nativeUuid = row.id.nativeUuid,
                    title = row.title.ifBlank { entry.userName.ifBlank { row.id.nativeUuid } },
                    userNameHint = row.subtitle,
                    website = autofillWebsite(row, entry),
                    groupPath = row.groupPath,
                    typeLabel = "PASSWORD",
                    availability = "READY",
                    urlRules = autofillUrlRules(entry),
                )
            }
            .toList()

        val matched = ActiveVaultAutofillMatcher.rank(
            candidates = candidates,
            packageName = locked.packageName,
            webDomain = locked.webDomain,
            appDisplayName = locked.appDisplayName,
            config = locked.config,
        )

        val now = clock()
        entries[token] = Entry(
            token = token,
            scopeKey = locked.scopeKey,
            generation = locked.generation,
            session = session,
            lease = lease,
            packageName = locked.packageName,
            webDomain = locked.webDomain,
            fieldSignatureKey = locked.fieldSignatureKey,
            candidates = candidates,
            matched = matched,
            createdAtMillis = now,
            expiresAtMillis = now + requestTtlMillis.coerceAtLeast(1L),
        )
        ActiveVaultAutofillStartResult.Started(
            token = token,
            candidates = candidates,
            matched = matched,
        )
    }

    /**
     * The standard URL field carries only the primary address. Additional URLs
     * live in KP2A_URL/URL_n fields and are already projected into the index row.
     */
    private fun autofillWebsite(row: ActiveVaultContentIndexRow, entry: ActiveVaultEntry): String {
        val urls = row.urls.filter { it.isNotBlank() }
        return PasswordWebsiteCodec.encode(urls.ifEmpty { listOf(row.url.ifBlank { entry.url }) })
    }

    private fun autofillUrlRules(entry: ActiveVaultEntry): List<PasswordUrlRules.Rule> =
        PasswordUrlRules.decode(entry.customFields[PasswordUrlRules.FIELD].orEmpty()).orEmpty()

    /** Request origin, used only for the process-local keep-unlocked grant scope. */
    fun requestScope(token: String): Pair<String, String?>? = synchronized(this) {
        lockedEntries[token]?.let { return@synchronized Pair(it.packageName, it.webDomain) }
        val entry = entries[token] ?: return@synchronized null
        entry.packageName to entry.webDomain
    }

    fun markAuthenticated(token: String): ActiveVaultAutofillFailure? = synchronized(this) {
        val entry = entries[token] ?: return@synchronized missingFailure(token)
        validateLocked(entry, requireAuthentication = false)?.let { return@synchronized it }
        entry.authenticatedAtMillis = clock()
        null
    }

    /**
     * Reads the chosen credential. This is the only method that returns secret
     * material, and it refuses unless the caller authenticated this exact token
     * and the lease still matches the live session and source revision.
     */
    fun resolveCredential(
        token: String,
        identity: String,
    ): ActiveVaultAutofillCredentialResult = synchronized(this) {
        val entry = entries[token]
            ?: return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                missingFailure(token)
            )
        validateLocked(entry, requireAuthentication = true)?.let {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(it)
        }
        val parsed = ActiveVaultContentId.parse(identity)
            ?: return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                ActiveVaultAutofillFailure.InvalidIdentity
            )
        if (parsed.subKey != null) {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                ActiveVaultAutofillFailure.InvalidIdentity
            )
        }
        if (parsed.databaseId != entry.session.databaseId ||
            parsed.databaseId != entry.lease.databaseId
        ) {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                ActiveVaultAutofillFailure.CrossVaultRejected
            )
        }
        if (parsed.uiKey !in entry.candidates.map { it.identity }) {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                ActiveVaultAutofillFailure.InvalidIdentity
            )
        }
        val detail = when (val result = access.detail(entry.lease, parsed.nativeUuid)) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure ->
                return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                    mapFailure(result.failure)
                )
        }
        if (detail.databaseId != entry.session.databaseId ||
            !detail.uuid.equals(parsed.nativeUuid, ignoreCase = true)
        ) {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(
                ActiveVaultAutofillFailure.CrossVaultRejected
            )
        }
        // Recheck the lease after reading; a lock or switch during the read must
        // not publish a credential from a stale session.
        validateLocked(entry, requireAuthentication = true)?.let {
            return@synchronized ActiveVaultAutofillCredentialResult.Rejected(it)
        }
        entry.consumed = true
        val title = detail.title.ifBlank { detail.userName }
        val urls = KeePassUrlCodec.extractUrls(detail.url, detail.customFields)
        val credential = ActiveVaultAutofillCredential(
            title = title,
            userName = detail.userName,
            password = detail.password,
            website = urls.firstOrNull() ?: detail.url,
            totpData = KeePassTotpCodec.parseFields(
                getField = { detail.customFields[it].orEmpty() },
                issuer = title,
                accountName = detail.userName,
                link = detail.url,
            ),
            entryTitle = detail.title,
            notes = detail.notes,
            additionalUrls = urls.drop(1),
            appPackageName = ActiveVaultContentFields.appPackageName(detail.customFields),
            appName = ActiveVaultContentFields.appName(detail.customFields),
        )
        ActiveVaultAutofillCredentialResult.Resolved(credential)
    }

    /**
     * Final revalidation between reading the credential and publishing the
     * dataset. The lease is still live here, so a lock, switch or revision
     * change that happened during the read discards the late result.
     */
    fun finishCredentialPublication(token: String): ActiveVaultAutofillFailure? = synchronized(this) {
        val entry = entries[token] ?: return@synchronized missingFailure(token)
        val failure = validateLocked(
            entry,
            requireAuthentication = true,
            allowConsumed = true,
        )
        if (failure != null) {
            completeAndRemoveLocked(token)
            return@synchronized failure
        }
        entry.consumed = true
        completeAndRemoveLocked(token)
        null
    }

    fun discard(token: String) = synchronized(this) {
        lockedEntries.remove(token)
        completeAndRemoveLocked(token)
    }

    /**
     * Clears every pending request. Called on screen off, app lock and service
     * destruction; process restart and vault switch are detected by validation.
     */
    fun invalidateAll() = synchronized(this) {
        lockedEntries.clear()
        entries.keys.toList().forEach { completeAndRemoveLocked(it) }
        latestGenerationByScope.clear()
        terminalFailures.clear()
        generationCounter += 1L
    }

    fun pendingCountForTesting(): Int = synchronized(this) { entries.size }

    private fun validateLocked(
        entry: Entry,
        requireAuthentication: Boolean,
        allowConsumed: Boolean = false,
    ): ActiveVaultAutofillFailure? {
        val now = clock()
        if (now >= entry.expiresAtMillis) {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.Expired
        }
        if (entry.consumed && !allowConsumed) return ActiveVaultAutofillFailure.Consumed
        if (latestGenerationByScope[entry.scopeKey] != entry.generation) {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.Superseded
        }
        val current = access.currentSession() ?: run {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.Locked
        }
        if (current.sessionId != entry.session.sessionId) {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.Locked
        }
        if (current.databaseId != entry.session.databaseId ||
            current.sourceId != entry.session.sourceId
        ) {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.CrossVaultRejected
        }
        if (current.sourceRevision != entry.session.sourceRevision) {
            completeAndRemoveLocked(entry.token)
            return ActiveVaultAutofillFailure.SourceChanged
        }
        when (val status = access.leaseStatus(entry.lease)) {
            is ActiveVaultReadResult.Success -> Unit
            is ActiveVaultReadResult.Failure -> {
                val failure = mapFailure(status.failure)
                completeAndRemoveLocked(entry.token)
                return failure
            }
        }
        if (requireAuthentication && entry.authenticatedAtMillis == null) {
            return ActiveVaultAutofillFailure.NotAuthenticated
        }
        return null
    }

    private fun supersedeScopeLocked(scopeKey: String) {
        lockedEntries.entries
            .filter { it.value.scopeKey == scopeKey }
            .map { it.key }
            .toList()
            .forEach { token ->
                lockedEntries.remove(token)
                recordTerminalLocked(token, ActiveVaultAutofillFailure.Superseded)
            }
        entries.entries
            .filter { it.value.scopeKey == scopeKey }
            .map { it.key }
            .forEach { token ->
                completeAndRemoveLocked(token, ActiveVaultAutofillFailure.Superseded)
            }
    }

    private fun completeAndRemoveLocked(
        token: String,
        terminal: ActiveVaultAutofillFailure? = null,
    ) {
        val entry = entries.remove(token) ?: return
        terminal?.let { recordTerminalLocked(token, it) }
        runCatching { access.complete(entry.lease) }
    }

    private fun recordTerminalLocked(token: String, failure: ActiveVaultAutofillFailure) {
        terminalFailures[token] = failure
        while (terminalFailures.size > MAX_TERMINAL_REQUESTS) {
            val eldest = terminalFailures.keys.firstOrNull() ?: break
            terminalFailures.remove(eldest)
        }
    }

    private fun missingFailure(token: String): ActiveVaultAutofillFailure =
        terminalFailures[token] ?: ActiveVaultAutofillFailure.UnknownRequest

    private fun purgeExpiredLocked() {
        val now = clock()
        lockedEntries.entries
            .filter { now >= it.value.expiresAtMillis }
            .map { it.key }
            .toList()
            .forEach { token ->
                lockedEntries.remove(token)
                recordTerminalLocked(token, ActiveVaultAutofillFailure.Expired)
            }
        entries.entries
            .filter { now >= it.value.expiresAtMillis }
            .map { it.key }
            .forEach(::completeAndRemoveLocked)
    }

    private fun scopeKey(
        packageName: String,
        webDomain: String?,
        fieldSignatureKey: String?,
    ): String = listOf(
        packageName.trim().lowercase(),
        webDomain.orEmpty().trim().lowercase(),
        fieldSignatureKey.orEmpty().trim().lowercase(),
    ).joinToString("|")

    private fun mapFailure(failure: ActiveVaultFailure): ActiveVaultAutofillFailure =
        when (failure) {
            ActiveVaultFailure.Locked -> ActiveVaultAutofillFailure.Locked
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultAutofillFailure.Expired
            ActiveVaultFailure.SourceChanged -> ActiveVaultAutofillFailure.SourceChanged
            ActiveVaultFailure.CrossVaultRejected,
            ActiveVaultFailure.CallerRejected,
            ActiveVaultFailure.WrongPurpose,
            ActiveVaultFailure.WrongPanel -> ActiveVaultAutofillFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultAutofillFailure.EntryNotFound
            ActiveVaultFailure.InvalidRequest -> ActiveVaultAutofillFailure.InvalidIdentity
            else -> ActiveVaultAutofillFailure.Unavailable
        }

    internal companion object {
        const val DEFAULT_REQUEST_TTL_MILLIS = 5 * 60 * 1000L
        const val DEFAULT_MAX_REQUESTS = 16
        const val MAX_TERMINAL_REQUESTS = 64
    }
}

/** Production binding to the main-process vault session. */
internal class ActiveVaultAutofillRuntimeAccess(
    private val vault: VaultContentAccess = ActiveVaultRuntime,
) : ActiveVaultAutofillAccess {
    private val caller = ActiveVaultCaller(
        callerId = "monica-autofill",
        processName = "main",
    )

    override fun currentSession(): ActiveVaultSession? =
        vault.currentSessionSnapshot()

    override fun requestLease(
        session: ActiveVaultSession,
        requestId: String,
        ttlMillis: Long,
    ): ActiveVaultLeaseResult =
        vault.requestScopedLease(
            requestId = requestId,
            purpose = ActiveVaultPurpose.AUTOFILL,
            caller = caller,
            ttlMillis = ttlMillis,
        )

    override fun list(lease: ActiveVaultLease): ActiveVaultReadResult<List<ActiveVaultEntry>> =
        vault.contentReader()?.entries(lease)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    override fun detail(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultReadResult<ActiveVaultEntry> =
        vault.contentReader()?.detail(lease, nativeUuid)
            ?: ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    override fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long> =
        vault.leaseStatus(lease)

    override fun complete(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        vault.completeLease(lease)
}

/** Process-only singleton used by the service and its UI activities. */
internal object ActiveVaultAutofillRequests {
    val manager = ActiveVaultAutofillSessionManager(ActiveVaultAutofillRuntimeAccess())
}
