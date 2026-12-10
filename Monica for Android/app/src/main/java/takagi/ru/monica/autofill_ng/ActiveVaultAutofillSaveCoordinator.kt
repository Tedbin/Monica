package takagi.ru.monica.autofill_ng

import java.util.UUID
import takagi.ru.monica.autofill_ng.core.AutofillLogger
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.VaultContentWrites
import takagi.ru.monica.keepass.VaultWriteAccess
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.retryable

/** The only write seam used by autofill saves. */
internal fun interface ActiveVaultAutofillWritePort {
    suspend fun create(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasswordDraft,
    ): VaultWriteOutcome
}

/** Duplicate-aware update seam; absent when the caller only creates. */
internal fun interface ActiveVaultAutofillUpdatePort {
    suspend fun update(
        lease: ActiveVaultLease,
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
    ): VaultWriteOutcome
}

/**
 * Pending save proposals for the live KDBX session.
 *
 * The password lives only in this in-memory object and is never placed in an
 * Intent, SavedState, notification, log or preference. A proposal is bound to
 * the session id and source revision that were live when Android delivered the
 * save request; any lock, switch, revision change or process restart rejects it.
 */
internal class ActiveVaultAutofillSaveCoordinator(
    private val access: ActiveVaultAutofillAccess,
    private val writePort: ActiveVaultAutofillWritePort,
    private val updatePort: ActiveVaultAutofillUpdatePort? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val requestIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val tokenFactory: () -> String = { UUID.randomUUID().toString() },
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val maxProposals: Int = DEFAULT_MAX_PROPOSALS,
) {
    private data class Pending(
        val token: String,
        val proposal: AutofillSaveProposal,
        val title: String,
        val sessionId: String,
        val databaseId: Long,
        val sourceId: String,
        val sourceRevision: String,
        val readOnly: Boolean,
        val createdAtMillis: Long,
        val expiresAtMillis: Long,
    )

    private val pending = linkedMapOf<String, Pending>()

    fun put(
        proposal: AutofillSaveProposal,
        suggestedTitle: String,
    ): String? = synchronized(this) {
        purgeExpiredLocked()
        val session = access.currentSession()
        if (session == null) {
            AutofillLogger.w("SAVE", "Save proposal dropped: no live active vault session")
            return@synchronized null
        }
        if (session.readOnly) {
            // Still create a token so the UI can report an explicit read-only
            // rejection instead of silently pretending the save succeeded.
        }
        val now = clock()
        val token = tokenFactory()
        pending[token] = Pending(
            token = token,
            proposal = proposal,
            title = deriveTitle(proposal, suggestedTitle),
            sessionId = session.sessionId,
            databaseId = session.databaseId,
            sourceId = session.sourceId,
            sourceRevision = session.sourceRevision,
            readOnly = session.readOnly,
            createdAtMillis = now,
            expiresAtMillis = now + ttlMillis.coerceAtLeast(1L),
        )
        while (pending.size > maxProposals) {
            val eldest = pending.entries.firstOrNull() ?: break
            pending.remove(eldest.key)
        }
        AutofillLogger.i(
            "SAVE",
            "Save proposal registered",
            metadata = mapOf(
                "pending" to pending.size,
                "readOnly" to session.readOnly,
                "databaseId" to session.databaseId,
            ),
        )
        token
    }

    /** Metadata-only preview for the confirmation screen. */
    fun preview(token: String): ActiveVaultAutofillSavePreview? = synchronized(this) {
        val item = pending[token] ?: run {
            AutofillLogger.w(
                "SAVE",
                "Save preview missing: proposal not registered in this process",
                metadata = mapOf("pending" to pending.size),
            )
            return@synchronized null
        }
        if (clock() >= item.expiresAtMillis) {
            pending.remove(token)
            AutofillLogger.w("SAVE", "Save preview missing: proposal expired")
            return@synchronized null
        }
        ActiveVaultAutofillSavePreview(
            title = item.title,
            userName = item.proposal.username,
            password = item.proposal.password,
            website = item.proposal.website.ifBlank { item.proposal.packageName },
            packageName = item.proposal.packageName,
        )
    }

    fun isReadOnly(token: String): Boolean = synchronized(this) {
        pending[token]?.readOnly == true
    }

    suspend fun save(token: String): ActiveVaultAutofillSaveOutcome =
        save(token, title = null, userName = null, password = null, website = null)

    /**
     * Saves with user-reviewed values. Null keeps the proposal value; the
     * password still never leaves this process.
     */
    suspend fun save(
        token: String,
        title: String?,
        userName: String?,
        password: String?,
        website: String?,
    ): ActiveVaultAutofillSaveOutcome {
        val item = synchronized(this) {
            val candidate = pending[token] ?: return rejected(
                ActiveVaultWriteIdentityFailure.Locked,
                detail = "save-request-unknown",
            )
            if (clock() >= candidate.expiresAtMillis) {
                pending.remove(token)
                return rejected(
                    ActiveVaultWriteIdentityFailure.Locked,
                    detail = "save-request-expired",
                )
            }
            candidate
        }

        val current = access.currentSession() ?: run {
            remove(token)
            return rejected(ActiveVaultWriteIdentityFailure.Locked, detail = "vault-locked")
        }
        if (current.sessionId != item.sessionId ||
            current.databaseId != item.databaseId ||
            current.sourceId != item.sourceId
        ) {
            remove(token)
            return rejected(ActiveVaultWriteIdentityFailure.Locked, detail = "vault-switched")
        }
        if (current.sourceRevision != item.sourceRevision) {
            remove(token)
            return rejected(
                ActiveVaultWriteIdentityFailure.SourceChanged,
                detail = "source-revision-changed",
            )
        }
        if (item.readOnly || current.readOnly) {
            remove(token)
            // Reject before a lease or the KDBX mutation port is touched.
            return rejected(ActiveVaultWriteIdentityFailure.ReadOnly, detail = "read-only-source")
        }

        val lease = when (
            val result = access.requestLease(current, requestIdFactory(), DEFAULT_LEASE_TTL_MILLIS)
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> {
                remove(token)
                return rejected(mapFailure(result.failure), detail = result.failure.name)
            }
        }
        if (lease.sessionId != current.sessionId ||
            lease.databaseId != current.databaseId ||
            lease.sourceRevision != current.sourceRevision
        ) {
            access.complete(lease)
            remove(token)
            return rejected(ActiveVaultWriteIdentityFailure.Locked, detail = "lease-mismatch")
        }
        when (val status = access.leaseStatus(lease)) {
            is ActiveVaultReadResult.Success -> Unit
            is ActiveVaultReadResult.Failure -> {
                access.complete(lease)
                remove(token)
                return rejected(mapFailure(status.failure), detail = status.failure.name)
            }
        }

        val resolvedTitle = title?.trim().takeUnless { it.isNullOrBlank() } ?: item.title
        val resolvedWebsite = website?.trim().takeUnless { it.isNullOrBlank() }
            ?: item.proposal.website
        val draft = ActiveVaultPasswordDraft(
            title = resolvedTitle,
            userName = userName?.trim() ?: item.proposal.username,
            password = password?.takeIf { it.isNotEmpty() } ?: item.proposal.password,
            url = saveUrl(item.proposal, resolvedWebsite),
            notes = "",
        )
        val existingUiKey = findExistingUiKey(
            lease = lease,
            title = resolvedTitle,
            userName = draft.userName,
            website = resolvedWebsite,
        )
        val outcome = try {
            val result = if (existingUiKey != null && updatePort != null) {
                updatePort.update(lease, existingUiKey, draft)
            } else {
                writePort.create(lease, draft)
            }
            mapWriteResult(result)
        } finally {
            remove(token)
            runCatching { access.complete(lease) }
        }
        return outcome
    }

    /**
     * Returns the single exact title/username/host match, or null when the
     * save should create a new entry. Ambiguous matches never overwrite data.
     */
    private fun findExistingUiKey(
        lease: ActiveVaultLease,
        title: String,
        userName: String,
        website: String,
    ): String? {
        if (updatePort == null || title.isBlank()) return null
        val entries = when (val listed = access.list(lease)) {
            is ActiveVaultReadResult.Success -> listed.value
            is ActiveVaultReadResult.Failure -> return null
        }
        val targetHost = hostOf(website)
        val matches = entries.filter { entry ->
            entry.title.equals(title, ignoreCase = true) &&
                entry.userName.equals(userName, ignoreCase = true) &&
                (targetHost.isBlank() || hostOf(entry.url) == targetHost)
        }
        if (matches.size != 1) return null
        val match = matches.single()
        return takagi.ru.monica.keepass.ActiveVaultContentId.of(
            databaseId = match.databaseId,
            nativeUuid = match.uuid,
        )?.uiKey
    }

    private fun hostOf(raw: String): String =
        raw.trim()
            .substringAfter("://", raw.trim())
            .substringBefore('/')
            .substringBefore(':')
            .trim()
            .lowercase()

    fun invalidateAll() = synchronized(this) {
        if (pending.isNotEmpty()) {
            AutofillLogger.w(
                "SAVE",
                "Save proposals invalidated",
                metadata = mapOf("pending" to pending.size),
            )
        }
        pending.clear()
    }

    fun pendingCountForTesting(): Int = synchronized(this) { pending.size }

    private fun remove(token: String) = synchronized(this) { pending.remove(token) }

    private fun purgeExpiredLocked() {
        val now = clock()
        pending.entries.removeIf { now >= it.value.expiresAtMillis }
    }

    private fun deriveTitle(
        proposal: AutofillSaveProposal,
        suggestedTitle: String,
    ): String {
        val host = proposal.origin.host?.trim()?.takeIf { it.isNotBlank() }
        val app = suggestedTitle.trim().takeIf { it.isNotBlank() }
        return host
            ?: app
            ?: proposal.packageName.substringAfterLast('.').takeIf { it.isNotBlank() }
            ?: proposal.packageName.takeIf { it.isNotBlank() }
            ?: DEFAULT_TITLE
    }

    private fun saveUrl(proposal: AutofillSaveProposal, editedWebsite: String): String {
        val edited = editedWebsite.trim()
        if (edited.startsWith("http://", true) || edited.startsWith("https://", true)) {
            return edited
        }
        val host = edited.takeIf { it.isNotBlank() }
            ?: proposal.origin.host?.trim()?.takeIf { it.isNotBlank() }
        if (host != null) {
            val scheme = proposal.origin.scheme?.trim()?.takeIf { it.isNotBlank() } ?: "https"
            return "$scheme://$host"
        }
        val packageName = proposal.packageName.trim()
        return if (packageName.isNotBlank()) "androidapp://$packageName" else ""
    }

    private fun mapWriteResult(result: VaultWriteOutcome): ActiveVaultAutofillSaveOutcome =
        when (result) {
            is VaultWriteOutcome.Committed ->
                ActiveVaultAutofillSaveOutcome.Saved(result.sourceRevision)
            is VaultWriteOutcome.Rejected ->
                ActiveVaultAutofillSaveOutcome.Rejected(
                    failure = result.failure,
                    retryable = result.retryable,
                    detail = result.detail,
                )
        }

    private fun mapFailure(failure: ActiveVaultFailure): ActiveVaultWriteIdentityFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked
            ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected,
            ActiveVaultFailure.CallerRejected,
            ActiveVaultFailure.WrongPurpose -> ActiveVaultWriteIdentityFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultWriteIdentityFailure.EntryNotFound
            ActiveVaultFailure.InvalidRequest -> ActiveVaultWriteIdentityFailure.InvalidRequest
            else -> ActiveVaultWriteIdentityFailure.Denied
        }

    private fun rejected(
        failure: ActiveVaultWriteIdentityFailure,
        detail: String,
    ): ActiveVaultAutofillSaveOutcome.Rejected =
        ActiveVaultAutofillSaveOutcome.Rejected(
            failure = failure,
            retryable = failure.retryable,
            detail = detail,
        )

    internal companion object {
        const val DEFAULT_TTL_MILLIS = 5 * 60 * 1000L
        const val DEFAULT_LEASE_TTL_MILLIS = 60_000L
        const val DEFAULT_MAX_PROPOSALS = 8
        const val DEFAULT_TITLE = "Saved credential"
    }
}

internal object ActiveVaultAutofillSaves {
    val coordinator = ActiveVaultAutofillSaveCoordinator(
        access = ActiveVaultAutofillRuntimeAccess(),
        writePort = ActiveVaultAutofillWritePort { lease, draft ->
            VaultContentWrites.active.create(
                VaultWriteIntent.Create.Entry(draft, access = VaultWriteAccess.Scoped(lease)),
            )
        },
        updatePort = ActiveVaultAutofillUpdatePort { lease, uiKey, draft ->
            VaultContentWrites.active.update(
                VaultWriteIntent.Update.Entry(
                    uiKey,
                    draft,
                    access = VaultWriteAccess.Scoped(lease),
                ),
            )
        },
    )
}
