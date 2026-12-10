package takagi.ru.monica.keepass.kdx02b

import java.util.UUID

/**
 * KDX-02-B test-only request broker prototype.
 *
 * The broker models the external behavior of a scoped, revocable vault read:
 * caller identity, provider process identity, request identity, active vault,
 * purpose, source revision, lock generation, panel/target epochs and expiry are
 * checked before a result is returned. It is deliberately independent of
 * production authentication, Room, Android lifecycle and the eventual IPC
 * protocol. Data-source selection remains undecided.
 */
class Kdx02bRequestBrokerPrototype(
    private val clock: () -> Long = System::currentTimeMillis,
    private val providerUid: Int = 2000,
    private val providerPid: Int = 4242,
    private val providerProcessName: String = ":kdx02b_vault",
    private val allowedPurpose: Kdx02bPurpose = Kdx02bPurpose.IME,
    private val sessionTtlMillis: Long = 10 * 60 * 1000L,
) {
    private data class VaultState(
        val vaultId: Long,
        val sourceRevision: String,
        val readOnly: Boolean,
        val entries: List<Kdx02bEntry>,
    ) {
        fun find(entryId: String): Kdx02bEntry? = entries.firstOrNull { it.entryId == entryId }
    }

    private data class RequestState(
        val requestId: String,
        val vaultId: Long,
        val purpose: Kdx02bPurpose,
        val sourceRevision: String,
        val lockGeneration: Long,
        val panelId: String,
        val targetId: String,
        val expiresAtMillis: Long,
        var terminal: Kdx02bFailure? = null,
    )

    private data class PendingState(
        val pendingToken: String,
        val requestId: String,
        val vaultId: Long,
        val entryId: String,
    )

    private data class PanelState(
        val panelId: String,
        val targetId: String,
    )

    private val vaults = linkedMapOf<Long, VaultState>()
    private val requests = linkedMapOf<String, RequestState>()
    private val pendingResponses = linkedMapOf<String, PendingState>()

    private var activeVaultId: Long? = null
    private var activeExpiresAtMillis: Long = 0L
    private var lockGeneration: Long = 0L
    private var panel: PanelState? = null

    private var callerToken: String? = null
    private var callerUid: Int? = null
    private var callerPid: Int? = null
    private var callerProcessName: String? = null
    private var processNonce: String = UUID.randomUUID().toString()

    fun hello(caller: Kdx02bCallerContext): Kdx02bHello = synchronized(this) {
        callerToken = UUID.randomUUID().toString()
        callerUid = caller.uid
        callerPid = caller.pid
        callerProcessName = caller.processName
        Kdx02bHello(
            callerToken = callerToken ?: error("caller token was not assigned"),
            processNonce = processNonce,
            providerUid = providerUid,
            providerPid = providerPid,
            providerProcessName = providerProcessName,
            callerUid = caller.uid,
            callerPid = caller.pid,
            callerProcessName = caller.processName,
            lockGeneration = lockGeneration,
        )
    }

    fun seedVault(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        snapshot: Kdx02bVaultSnapshot,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        if (snapshot.entries.any { it.vaultId != snapshot.vaultId }) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.InvalidRequest)
        }
        vaults[snapshot.vaultId] = snapshot.toState()
        Kdx02bResult.Success(Unit)
    }

    fun openVault(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        snapshot: Kdx02bVaultSnapshot,
    ): Kdx02bResult<Kdx02bVaultSnapshot> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        if (snapshot.entries.any { it.vaultId != snapshot.vaultId }) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.InvalidRequest)
        }

        revokeAll(Kdx02bFailure.Locked)
        vaults[snapshot.vaultId] = snapshot.toState()
        activeVaultId = snapshot.vaultId
        activeExpiresAtMillis = clock() + sessionTtlMillis.coerceAtLeast(1L)
        Kdx02bResult.Success(snapshot)
    }

    fun beginPanel(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
    ): Kdx02bResult<Kdx02bPanelGrant> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        if (activeVaultId == null) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.Locked)
        }
        val next = PanelState(
            panelId = UUID.randomUUID().toString(),
            targetId = UUID.randomUUID().toString(),
        )
        panel = next
        Kdx02bResult.Success(Kdx02bPanelGrant(next.panelId, next.targetId))
    }

    fun beginRequest(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        expectedRevision: String,
        ttlMillis: Long = 60_000L,
        panelId: String,
        targetId: String,
    ): Kdx02bResult<Kdx02bRequestGrant> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        val active = activeVault()
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.Locked)
        val currentPanel = panel
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        if (currentPanel.panelId != panelId) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        }
        if (currentPanel.targetId != targetId) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.InputTargetChanged)
        }

        requests[requestId]?.let { existing ->
            return@synchronized Kdx02bResult.Failure(
                existing.terminal ?: Kdx02bFailure.RequestIdReused,
            )
        }
        if (vaultId != active.vaultId) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.VaultMismatch)
        }
        if (purpose != allowedPurpose) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PurposeNotAllowed)
        }
        if (expectedRevision != active.sourceRevision) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.SourceChanged)
        }

        val now = clock()
        if (now >= activeExpiresAtMillis) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.Expired)
        }
        val expiresAt = minOf(now + ttlMillis.coerceAtLeast(1L), activeExpiresAtMillis)
        val request = RequestState(
            requestId = requestId,
            vaultId = active.vaultId,
            purpose = purpose,
            sourceRevision = active.sourceRevision,
            lockGeneration = lockGeneration,
            panelId = panelId,
            targetId = targetId,
            expiresAtMillis = expiresAt,
        )
        requests[requestId] = request
        Kdx02bResult.Success(
            Kdx02bRequestGrant(
                requestId = requestId,
                vaultId = active.vaultId,
                purpose = purpose,
                sourceRevision = active.sourceRevision,
                lockGeneration = lockGeneration,
                panelId = panelId,
                targetId = targetId,
                expiresAtMillis = expiresAt,
            ),
        )
    }

    fun read(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        entryId: String,
        panelId: String,
        targetId: String,
        beforePublish: () -> Unit = {},
    ): Kdx02bResult<Kdx02bEntry> {
        val first = synchronized(this) {
            readEntry(caller, scope, requestId, vaultId, purpose, entryId, panelId, targetId)
        }
        if (first is Kdx02bResult.Failure) return first

        beforePublish()

        return synchronized(this) {
            readEntry(caller, scope, requestId, vaultId, purpose, entryId, panelId, targetId)
        }
    }

    fun buildRead(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        entryId: String,
        panelId: String,
        targetId: String,
    ): Kdx02bResult<Kdx02bPendingResponse> = synchronized(this) {
        when (
            val result = readEntry(
                caller,
                scope,
                requestId,
                vaultId,
                purpose,
                entryId,
                panelId,
                targetId,
            )
        ) {
            is Kdx02bResult.Failure -> result
            is Kdx02bResult.Success -> {
                val pending = PendingState(
                    pendingToken = UUID.randomUUID().toString(),
                    requestId = requestId,
                    vaultId = vaultId,
                    entryId = entryId,
                )
                pendingResponses[pending.pendingToken] = pending
                Kdx02bResult.Success(
                    Kdx02bPendingResponse(
                        pendingToken = pending.pendingToken,
                        requestId = requestId,
                        vaultId = vaultId,
                        entryId = entryId,
                    ),
                )
            }
        }
    }

    fun publish(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        pendingToken: String,
        beforePublish: () -> Unit = {},
    ): Kdx02bResult<Kdx02bEntry> {
        val first = synchronized(this) {
            publishPending(caller, scope, pendingToken)
        }
        if (first is Kdx02bResult.Failure) return first

        beforePublish()

        return synchronized(this) {
            publishPending(caller, scope, pendingToken)
        }
    }

    fun completeRequest(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        val request = requests[requestId]
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.UnknownRequest)
        request.terminal?.let { return@synchronized Kdx02bResult.Failure(it) }
        request.terminal = Kdx02bFailure.RequestCompleted
        removePendingFor(requestId)
        Kdx02bResult.Success(Unit)
    }

    fun cancelRequest(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        val request = requests[requestId]
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.UnknownRequest)
        request.terminal?.let { return@synchronized Kdx02bResult.Failure(it) }
        request.terminal = Kdx02bFailure.RequestCancelled
        removePendingFor(requestId)
        Kdx02bResult.Success(Unit)
    }

    fun finishPanel(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        panelId: String,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        val current = panel
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        if (current.panelId != panelId) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        }
        requests.values
            .filter { it.panelId == panelId && it.terminal == null }
            .forEach { it.terminal = Kdx02bFailure.PanelEnded }
        pendingResponses.entries.removeAll { (_, pending) ->
            requests[pending.requestId]?.panelId == panelId
        }
        panel = null
        Kdx02bResult.Success(Unit)
    }

    fun switchInputTarget(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        panelId: String,
    ): Kdx02bResult<String> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        val current = panel
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        if (current.panelId != panelId) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.PanelEnded)
        }
        requests.values
            .filter {
                it.panelId == panelId &&
                    it.targetId == current.targetId &&
                    it.terminal == null
            }
            .forEach { it.terminal = Kdx02bFailure.InputTargetChanged }
        pendingResponses.entries.removeAll { (_, pending) ->
            requests[pending.requestId]?.targetId == current.targetId
        }
        val nextTarget = UUID.randomUUID().toString()
        panel = current.copy(targetId = nextTarget)
        Kdx02bResult.Success(nextTarget)
    }

    fun lock(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateScope(caller, scope)?.let { return@synchronized Kdx02bResult.Failure(it) }
        revokeAll(Kdx02bFailure.Locked)
        activeVaultId = null
        activeExpiresAtMillis = 0L
        panel = null
        Kdx02bResult.Success(Unit)
    }

    fun write(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        panelId: String,
        targetId: String,
    ): Kdx02bResult<Unit> = synchronized(this) {
        validateRequestState(
            caller,
            scope,
            requestId,
            vaultId,
            purpose,
            panelId,
            targetId,
        )?.let { return@synchronized Kdx02bResult.Failure(it) }
        val active = activeVault()
            ?: return@synchronized Kdx02bResult.Failure(Kdx02bFailure.Locked)
        if (active.readOnly) {
            return@synchronized Kdx02bResult.Failure(Kdx02bFailure.ReadOnly)
        }
        Kdx02bResult.Failure(Kdx02bFailure.WriteUnavailable)
    }

    fun simulateSourceRevisionChange(vaultId: Long, newRevision: String): Boolean =
        synchronized(this) {
            val vault = vaults[vaultId] ?: return@synchronized false
            vaults[vaultId] = vault.copy(sourceRevision = newRevision)
            true
        }

    fun onProcessRestart() {
        synchronized(this) {
            revokeAll(Kdx02bFailure.ProcessRestarted)
            activeVaultId = null
            activeExpiresAtMillis = 0L
            panel = null
            vaults.clear()
            requests.clear()
            pendingResponses.clear()
            callerToken = null
            callerUid = null
            callerPid = null
            callerProcessName = null
            processNonce = UUID.randomUUID().toString()
        }
    }

    fun sourceWriteCount(): Long = synchronized(this) { 0L }

    fun requestCount(): Int = synchronized(this) {
        requests.values.count { it.terminal == null }
    }

    private fun readEntry(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        entryId: String,
        panelId: String,
        targetId: String,
    ): Kdx02bResult<Kdx02bEntry> {
        validateRequestState(
            caller,
            scope,
            requestId,
            vaultId,
            purpose,
            panelId,
            targetId,
        )?.let { return Kdx02bResult.Failure(it) }
        val active = activeVault()
            ?: return Kdx02bResult.Failure(Kdx02bFailure.Locked)
        val entry = active.find(entryId)
        if (entry == null) {
            val foundElsewhere = vaults.values.any { vault ->
                vault.vaultId != active.vaultId && vault.find(entryId) != null
            }
            return Kdx02bResult.Failure(
                if (foundElsewhere) {
                    Kdx02bFailure.CrossVaultRejected
                } else {
                    Kdx02bFailure.EntryNotFound
                },
            )
        }
        if (entry.vaultId != active.vaultId) {
            return Kdx02bResult.Failure(Kdx02bFailure.CrossVaultRejected)
        }
        return Kdx02bResult.Success(entry)
    }

    private fun publishPending(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        pendingToken: String,
    ): Kdx02bResult<Kdx02bEntry> {
        validateScope(caller, scope)?.let { return Kdx02bResult.Failure(it) }
        val pending = pendingResponses[pendingToken]
            ?: return Kdx02bResult.Failure(Kdx02bFailure.UnknownRequest)
        return readEntry(
            caller = caller,
            scope = scope,
            requestId = pending.requestId,
            vaultId = pending.vaultId,
            purpose = requests[pending.requestId]?.purpose ?: Kdx02bPurpose.IME,
            entryId = pending.entryId,
            panelId = requests[pending.requestId]?.panelId.orEmpty(),
            targetId = requests[pending.requestId]?.targetId.orEmpty(),
        )
    }

    private fun validateRequestState(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
        requestId: String,
        vaultId: Long,
        purpose: Kdx02bPurpose,
        panelId: String,
        targetId: String,
    ): Kdx02bFailure? {
        validateScope(caller, scope)?.let { return it }
        val request = requests[requestId] ?: return Kdx02bFailure.UnknownRequest
        request.terminal?.let { return it }
        val active = activeVault() ?: return Kdx02bFailure.Locked
        if (request.vaultId != vaultId || request.vaultId != active.vaultId) {
            return Kdx02bFailure.VaultMismatch
        }
        if (request.purpose != purpose) {
            return Kdx02bFailure.PurposeMismatch
        }
        if (request.lockGeneration != lockGeneration) {
            return Kdx02bFailure.Locked
        }
        if (request.panelId != panelId) {
            return Kdx02bFailure.PanelEnded
        }
        if (request.targetId != targetId) {
            return Kdx02bFailure.InputTargetChanged
        }
        if (request.sourceRevision != active.sourceRevision) {
            return Kdx02bFailure.SourceChanged
        }
        val now = clock()
        if (now >= request.expiresAtMillis || now >= activeExpiresAtMillis) {
            return Kdx02bFailure.Expired
        }
        return null
    }

    private fun validateScope(
        caller: Kdx02bCallerContext,
        scope: Kdx02bRequestScope,
    ): Kdx02bFailure? {
        if (scope.processNonce != processNonce) {
            return Kdx02bFailure.ProcessRestarted
        }
        if (callerToken == null || scope.callerToken != callerToken) {
            return Kdx02bFailure.CallerIdentityRejected
        }
        if (callerUid == null ||
            callerPid == null ||
            caller.uid != callerUid ||
            caller.pid != callerPid
        ) {
            return Kdx02bFailure.CallerIdentityRejected
        }
        if (caller.uid != scope.expectedCallerUid) {
            return Kdx02bFailure.CallerUidRejected
        }
        if (caller.pid != scope.expectedCallerPid) {
            return Kdx02bFailure.CallerPidRejected
        }
        if (providerPid != scope.expectedProviderPid) {
            return Kdx02bFailure.ProcessIdentityRejected
        }
        if (scope.expectedLockGeneration != lockGeneration) {
            return Kdx02bFailure.Locked
        }
        return null
    }

    private fun revokeAll(failure: Kdx02bFailure) {
        lockGeneration += 1
        requests.values
            .filter { it.terminal == null }
            .forEach { it.terminal = failure }
        pendingResponses.clear()
    }

    private fun removePendingFor(requestId: String) {
        pendingResponses.entries.removeAll { (_, pending) ->
            pending.requestId == requestId
        }
    }

    private fun activeVault(): VaultState? = activeVaultId?.let(vaults::get)

    private fun Kdx02bVaultSnapshot.toState() = VaultState(
        vaultId = vaultId,
        sourceRevision = sourceRevision,
        readOnly = readOnly,
        entries = entries.toList(),
    )
}

data class Kdx02bCallerContext(
    val uid: Int,
    val pid: Int,
    val processName: String,
)

data class Kdx02bRequestScope(
    val callerToken: String,
    val processNonce: String,
    val expectedCallerUid: Int,
    val expectedCallerPid: Int,
    val expectedProviderPid: Int,
    val expectedLockGeneration: Long,
)

data class Kdx02bHello(
    val callerToken: String,
    val processNonce: String,
    val providerUid: Int,
    val providerPid: Int,
    val providerProcessName: String,
    val callerUid: Int,
    val callerPid: Int,
    val callerProcessName: String,
    val lockGeneration: Long,
)

data class Kdx02bVaultSnapshot(
    val vaultId: Long,
    val sourceRevision: String,
    val readOnly: Boolean,
    val entries: List<Kdx02bEntry>,
)

data class Kdx02bEntry(
    val vaultId: Long,
    val entryId: String,
    val title: String,
    val userName: String,
    val password: String,
    val marker: String,
)

data class Kdx02bPanelGrant(
    val panelId: String,
    val targetId: String,
)

data class Kdx02bRequestGrant(
    val requestId: String,
    val vaultId: Long,
    val purpose: Kdx02bPurpose,
    val sourceRevision: String,
    val lockGeneration: Long,
    val panelId: String,
    val targetId: String,
    val expiresAtMillis: Long,
)

data class Kdx02bPendingResponse(
    val pendingToken: String,
    val requestId: String,
    val vaultId: Long,
    val entryId: String,
)

enum class Kdx02bPurpose {
    HOME,
    AUTOFILL,
    IME,
    PASSKEY,
    ATTACHMENT,
}

sealed interface Kdx02bResult<out T> {
    data class Success<T>(val value: T) : Kdx02bResult<T>
    data class Failure(val failure: Kdx02bFailure) : Kdx02bResult<Nothing>
}

sealed interface Kdx02bFailure {
    data object CallerIdentityRejected : Kdx02bFailure
    data object CallerUidRejected : Kdx02bFailure
    data object CallerPidRejected : Kdx02bFailure
    data object ProcessIdentityRejected : Kdx02bFailure
    data object ProcessRestarted : Kdx02bFailure
    data object Locked : Kdx02bFailure
    data object UnknownRequest : Kdx02bFailure
    data object RequestCompleted : Kdx02bFailure
    data object RequestCancelled : Kdx02bFailure
    data object RequestIdReused : Kdx02bFailure
    data object PanelEnded : Kdx02bFailure
    data object InputTargetChanged : Kdx02bFailure
    data object Expired : Kdx02bFailure
    data object VaultMismatch : Kdx02bFailure
    data object PurposeMismatch : Kdx02bFailure
    data object PurposeNotAllowed : Kdx02bFailure
    data object SourceChanged : Kdx02bFailure
    data object CrossVaultRejected : Kdx02bFailure
    data object EntryNotFound : Kdx02bFailure
    data object ReadOnly : Kdx02bFailure
    data object WriteUnavailable : Kdx02bFailure
    data object InvalidRequest : Kdx02bFailure
}
