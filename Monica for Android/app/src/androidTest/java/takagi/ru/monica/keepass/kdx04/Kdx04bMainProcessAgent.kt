package takagi.ru.monica.keepass.kdx04

import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRequestEndResult
import takagi.ru.monica.keepass.ActiveVaultSession

/**
 * KDX-04-B test-only main-process agent.
 *
 * It lives in the instrumentation (target app) process and is the only object
 * holding the production [ActiveVaultAccessAuthority] for the independent
 * provider process. Every transaction derives the scoped lease caller from
 * real Binder UID/PID, not from provider-supplied strings. Provider death is
 * observed through `linkToDeath`, which cancels the issued request.
 *
 * This is a test IPC contract, not the production IPC design.
 */
internal class Kdx04bMainProcessAgent(
    private val authority: ActiveVaultAccessAuthority,
    private val session: ActiveVaultSession,
) : Kdx04bMainBinder.Handler {
    val binder: IBinder = Kdx04bMainBinder(this)

    private val knownLeases = ConcurrentHashMap<String, ActiveVaultLease>()
    private val deathRecipients = ConcurrentHashMap<String, IBinder.DeathRecipient>()
    private val deathBinders = ConcurrentHashMap<String, IBinder>()
    private val lateGate = LateReadGate()
    private val deathLatch = CountDownLatch(1)

    @Volatile
    var providerDeathCount: Int = 0
        private set

    fun awaitLateReadStarted(timeoutMillis: Long): Boolean =
        lateGate.started.await(timeoutMillis, TimeUnit.MILLISECONDS)

    fun releaseLateRead() {
        lateGate.release()
    }

    fun awaitProviderDeath(timeoutMillis: Long): Boolean =
        deathLatch.await(timeoutMillis, TimeUnit.MILLISECONDS)

    fun knownLeaseIds(): Set<String> = knownLeases.keys.toSet()

    override fun handle(
        code: Int,
        arguments: Bundle,
        callingUid: Int,
        callingPid: Int,
    ): Bundle {
        val callerFailure = verifyCaller(arguments, callingUid, callingPid)
        if (callerFailure != null) {
            return failure(callerFailure.name)
        }
        return when (code) {
            Kdx04bIpcProtocol.CODE_REQUEST_LEASE ->
                requestLease(arguments, callingUid, callingPid)
            Kdx04bIpcProtocol.CODE_READ -> read(arguments, late = false)
            Kdx04bIpcProtocol.CODE_READ_LATE -> read(arguments, late = true)
            Kdx04bIpcProtocol.CODE_COMPLETE -> endRequest(arguments, complete = true)
            Kdx04bIpcProtocol.CODE_CANCEL -> endRequest(arguments, complete = false)
            else -> failure(ActiveVaultFailure.InvalidRequest.name)
        }
    }

    private fun verifyCaller(
        arguments: Bundle,
        callingUid: Int,
        callingPid: Int,
    ): ActiveVaultFailure? {
        if (callingUid == Process.myUid()) {
            return ActiveVaultFailure.CallerRejected
        }
        val claimedPid = arguments.getInt(Kdx04bIpcProtocol.KEY_PROVIDER_PID, -1)
        if (claimedPid <= 0 || claimedPid != callingPid) {
            return ActiveVaultFailure.CallerRejected
        }
        return null
    }

    private fun requestLease(
        arguments: Bundle,
        callingUid: Int,
        callingPid: Int,
    ): Bundle {
        val requestId = arguments.getString(Kdx04bIpcProtocol.KEY_REQUEST_ID)
            ?: return failure(ActiveVaultFailure.InvalidRequest.name)
        val purposeName = arguments.getString(Kdx04bIpcProtocol.KEY_PURPOSE)
            ?: return failure(ActiveVaultFailure.InvalidRequest.name)
        val purpose = try {
            ActiveVaultPurpose.valueOf(purposeName)
        } catch (_: IllegalArgumentException) {
            return failure(ActiveVaultFailure.InvalidRequest.name)
        }
        val ttlMillis = arguments.getLong(Kdx04bIpcProtocol.KEY_TTL_MILLIS, 60_000L)
        val expectedRevision = arguments.getString(Kdx04bIpcProtocol.KEY_EXPECTED_REVISION)
        val caller = ActiveVaultCaller(
            callerId = "ipc:$callingUid:$callingPid",
            processName = "kdx04b_test_provider",
        )

        val result = authority.requestScopedLease(
            session = session,
            requestId = requestId,
            purpose = purpose,
            caller = caller,
            ttlMillis = ttlMillis,
            expectedRevision = expectedRevision,
        )
        val lease = when (result) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> return failure(result.failure.name)
        }
        knownLeases[lease.leaseId] = lease

        val deathBinder = arguments.getBinder(Kdx04bIpcProtocol.KEY_DEATH_BINDER)
        if (deathBinder != null) {
            val recipient = IBinder.DeathRecipient {
                onProviderDied(lease)
            }
            try {
                deathBinder.linkToDeath(recipient, 0)
                deathRecipients[lease.leaseId] = recipient
                deathBinders[lease.leaseId] = deathBinder
            } catch (_: RemoteException) {
                onProviderDied(lease)
            }
        }
        return leaseBundle(lease, requestId)
    }

    private fun onProviderDied(lease: ActiveVaultLease) {
        authority.cancelRequest(lease)
        deathRecipients.remove(lease.leaseId)
        deathBinders.remove(lease.leaseId)
        providerDeathCount += 1
        deathLatch.countDown()
    }

    private fun read(arguments: Bundle, late: Boolean): Bundle {
        val lease = lookupLease(arguments) ?: return failure(ActiveVaultFailure.UnknownLease.name)
        val result = if (late) {
            authority.list(lease) {
                lateGate.enter()
            }
        } else {
            authority.list(lease)
        }
        return when (result) {
            is ActiveVaultReadResult.Success -> entriesBundle(result.value)
            is ActiveVaultReadResult.Failure -> failure(result.failure.name)
        }
    }

    private fun endRequest(arguments: Bundle, complete: Boolean): Bundle {
        val lease = lookupLease(arguments) ?: return failure(ActiveVaultFailure.UnknownLease.name)
        val result = if (complete) {
            authority.completeRequest(lease)
        } else {
            authority.cancelRequest(lease)
        }
        return when (result) {
            ActiveVaultRequestEndResult.Ended -> {
                unlinkDeath(lease)
                success()
            }
            is ActiveVaultRequestEndResult.Failed -> failure(result.failure.name)
        }
    }

    private fun lookupLease(arguments: Bundle): ActiveVaultLease? {
        val leaseId = arguments.getString(Kdx04bIpcProtocol.KEY_LEASE_ID) ?: return null
        return knownLeases[leaseId]
    }

    private fun unlinkDeath(lease: ActiveVaultLease) {
        val recipient = deathRecipients.remove(lease.leaseId) ?: return
        val binder = deathBinders.remove(lease.leaseId) ?: return
        try {
            binder.unlinkToDeath(recipient, 0)
        } catch (_: RuntimeException) {
            // The provider process may already be gone in a death test.
        }
    }

    private fun leaseBundle(lease: ActiveVaultLease, requestId: String): Bundle =
        success().apply {
            putString(Kdx04bIpcProtocol.KEY_LEASE_ID, lease.leaseId)
            putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, requestId)
            putString(Kdx04bIpcProtocol.KEY_SESSION_ID, lease.sessionId)
            putLong(Kdx04bIpcProtocol.KEY_DATABASE_ID, lease.databaseId)
            putString(Kdx04bIpcProtocol.KEY_SOURCE_ID, lease.sourceId)
            putString(Kdx04bIpcProtocol.KEY_SOURCE_REVISION, lease.sourceRevision)
            putString(Kdx04bIpcProtocol.KEY_PURPOSE, lease.purpose.name)
            putLong(Kdx04bIpcProtocol.KEY_LOCK_GENERATION, lease.lockGeneration)
            putLong(Kdx04bIpcProtocol.KEY_EXPIRES_AT_MILLIS, lease.expiresAtMillis)
        }

    private fun entriesBundle(entries: List<ActiveVaultEntry>): Bundle =
        success().apply {
            putStringArray(
                Kdx04bIpcProtocol.KEY_TITLES,
                entries.map { it.title }.toTypedArray(),
            )
            putStringArray(
                Kdx04bIpcProtocol.KEY_USER_NAMES,
                entries.map { it.userName }.toTypedArray(),
            )
            putInt(Kdx04bIpcProtocol.KEY_COUNT, entries.size)
        }

    private fun success(): Bundle = Bundle().apply {
        putString(Kdx04bIpcProtocol.KEY_STATUS, Kdx04bIpcProtocol.STATUS_OK)
    }

    private fun failure(name: String): Bundle = Bundle().apply {
        putString(Kdx04bIpcProtocol.KEY_STATUS, Kdx04bIpcProtocol.STATUS_FAILURE)
        putString(Kdx04bIpcProtocol.KEY_FAILURE, name)
    }

    private class LateReadGate {
        val started = CountDownLatch(1)
        private val release = CountDownLatch(1)

        fun enter() {
            started.countDown()
            release.await(20, TimeUnit.SECONDS)
        }

        fun release() {
            release.countDown()
        }
    }
}
