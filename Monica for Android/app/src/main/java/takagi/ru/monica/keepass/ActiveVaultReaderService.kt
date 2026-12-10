package takagi.ru.monica.keepass

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Same-UID, non-exported Binder facade for the single active vault.
 *
 * The service never opens a vault, never issues a user-presence grant and never
 * accepts a caller-supplied UID/PID, request id or lease id as authority. The
 * main-process [ActiveVaultRuntime] remains the only owner of the session.
 */
class ActiveVaultReaderService : Service() {
    private data class CallerInfo(
        val uid: Int,
        val pid: Int,
        val processName: String,
    ) {
        val apiCaller: ActiveVaultCaller
            get() = ActiveVaultCaller("ipc:$uid:$pid", processName)
    }

    private data class LeaseRecord(
        val lease: ActiveVaultLease,
        val deathToken: IBinder,
        val recipient: IBinder.DeathRecipient,
    )

    private sealed interface ReadReply {
        data class Success(val bundle: Bundle) : ReadReply
        data class Failed(val failure: ActiveVaultFailure) : ReadReply
        data class TooLarge(val bundle: Bundle) : ReadReply
    }

    private sealed interface PanelArg {
        data object Absent : PanelArg
        data class Parsed(val panel: ActiveVaultPanel) : PanelArg
        data object Invalid : PanelArg
    }

    private val leases = LinkedHashMap<String, LeaseRecord>()

    private val binder = object : IActiveVaultReader.Stub() {
        override fun requestLease(request: Bundle?, deathToken: IBinder?): Bundle {
            val caller = callerOrNull()
            if (caller == null) {
                log("requestLease", -1, ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
                return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
            }
            if (!ActiveVaultRuntime.lifecycleReady) {
                log("requestLease", caller.pid, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
                return reply(ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            if (args.getInt(
                    ActiveVaultIpcProtocol.KEY_CLIENT_VERSION,
                    ActiveVaultIpcProtocol.INTERFACE_VERSION,
                ) != ActiveVaultIpcProtocol.INTERFACE_VERSION
            ) {
                return reply(ActiveVaultIpcProtocol.CODE_VERSION_MISMATCH)
            }
            val purpose = parsePurpose(args) ?: return reply(
                ActiveVaultIpcProtocol.CODE_INVALID_REQUEST
            )
            if (purpose !in IPC_PURPOSES) {
                return reply(ActiveVaultIpcProtocol.CODE_WRONG_PURPOSE)
            }
            val panelArg = parsePanel(args)
            if (panelArg is PanelArg.Invalid) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            // IME leases are panel-scoped; non-IME callers never send a panel.
            val panel = when (panelArg) {
                is PanelArg.Parsed -> panelArg.panel
                PanelArg.Absent -> null
                PanelArg.Invalid -> return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            if (purpose == ActiveVaultPurpose.IME && panel == null) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            if (purpose != ActiveVaultPurpose.IME && panel != null) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            val grantHandle = args.getString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE)
            if (grantHandle.isNullOrBlank() || deathToken == null) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            if (!canAcceptLease(caller)) {
                return reply(ActiveVaultIpcProtocol.CODE_TOO_MANY_REQUESTS)
            }
            if (!ActiveVaultRuntime.consumeGrant(
                    handle = grantHandle,
                    uid = caller.uid,
                    pid = caller.pid,
                    purpose = purpose,
                )
            ) {
                log("requestLease", caller.pid, ActiveVaultIpcProtocol.CODE_GRANT_INVALID)
                return reply(ActiveVaultIpcProtocol.CODE_GRANT_INVALID)
            }

            val requestId = ActiveVaultRuntime.newRequestId()
            val result = ActiveVaultRuntime.requestScopedLease(
                requestId = requestId,
                purpose = purpose,
                caller = caller.apiCaller,
                panel = panel,
            )
            return when (result) {
                is ActiveVaultLeaseResult.Granted -> {
                    val recipient = IBinder.DeathRecipient {
                        onClientDied(result.lease.leaseId)
                    }
                    try {
                        deathToken.linkToDeath(recipient, 0)
                    } catch (_: RemoteException) {
                        ActiveVaultRuntime.cancelLease(result.lease)
                        return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
                    }
                    synchronized(leases) {
                        leases[result.lease.leaseId] =
                            LeaseRecord(result.lease, deathToken, recipient)
                        liveLeaseCount.incrementAndGet()
                    }
                    if (purpose == ActiveVaultPurpose.IME) {
                        ActiveVaultUnlockBroker.onLeaseGranted(caller.uid, caller.pid)
                    }
                    reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                        putString(ActiveVaultIpcProtocol.KEY_REQUEST_ID, requestId)
                        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, result.lease.leaseId)
                        putLong(
                            ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS,
                            (result.lease.expiresAtMillis - SystemClock.elapsedRealtime())
                                .coerceAtLeast(0L),
                        )
                    }
                }
                is ActiveVaultLeaseResult.Failed -> reply(
                    ActiveVaultIpcProtocol.codeFor(result.failure),
                    result.failure,
                )
            }
        }

        override fun list(request: Bundle?): Bundle {
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.list(lease)) {
                    is ActiveVaultReadResult.Success ->
                        // The IME password panel has no recycle view; deleted
                        // credentials must never remain selectable there.
                        encodeEntries(
                            result.value.filterNot { it.isInRecycleBin },
                            includeSecrets = false,
                        )
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun search(request: Bundle?): Bundle {
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            val query = args.getString(ActiveVaultIpcProtocol.KEY_QUERY).orEmpty()
            if (query.length > ActiveVaultIpcProtocol.MAX_QUERY_CHARS) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.search(lease, query)) {
                    is ActiveVaultReadResult.Success ->
                        encodeEntries(
                            result.value.filterNot { it.isInRecycleBin },
                            includeSecrets = false,
                        )
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun detail(request: Bundle?): Bundle {
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            val uuid = args.getString(ActiveVaultIpcProtocol.KEY_ENTRY_UUID)
            if (uuid.isNullOrBlank() || uuid.length > ActiveVaultIpcProtocol.MAX_UUID_CHARS) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.detail(lease, uuid)) {
                    is ActiveVaultReadResult.Success -> {
                        val entry = encodeEntry(result.value, includeSecrets = true)
                        if (entry == null) {
                            ReadReply.TooLarge(
                                reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE)
                            )
                        } else {
                            ReadReply.Success(
                                reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                                    putBundle(ActiveVaultIpcProtocol.KEY_ENTRY, entry)
                                }
                            )
                        }
                    }
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun complete(request: Bundle?): Bundle = endRequest(request, complete = true)

        override fun cancel(request: Bundle?): Bundle = endRequest(request, complete = false)

        override fun listPanel(request: Bundle?): Bundle {
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            val panel = requiredPanel(args) ?: return reply(
                ActiveVaultIpcProtocol.CODE_INVALID_REQUEST
            )
            val query = args.getString(ActiveVaultIpcProtocol.KEY_QUERY).orEmpty()
            if (query.length > ActiveVaultIpcProtocol.MAX_QUERY_CHARS) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.panelList(lease, panel, query)) {
                    is ActiveVaultReadResult.Success -> encodePanelEntries(result.value)
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun panelOtpCode(request: Bundle?): Bundle {
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            val panel = requiredPanel(args) ?: return reply(
                ActiveVaultIpcProtocol.CODE_INVALID_REQUEST
            )
            val panelId = args.getString(ActiveVaultIpcProtocol.KEY_PANEL_ID)
            if (panelId.isNullOrBlank() ||
                panelId.length > ActiveVaultIpcProtocol.MAX_PANEL_ID_CHARS
            ) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.panelOtp(lease, panel, panelId)) {
                    is ActiveVaultReadResult.Success -> ReadReply.Success(
                        reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                            putString(ActiveVaultIpcProtocol.KEY_OTP_CODE, result.value.code)
                            putInt(
                                ActiveVaultIpcProtocol.KEY_REMAINING_SECONDS,
                                result.value.remainingSeconds,
                            )
                            putInt(
                                ActiveVaultIpcProtocol.KEY_PERIOD_SECONDS,
                                result.value.periodSeconds,
                            )
                        }
                    )
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun panelFillFields(request: Bundle?): Bundle {
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            val panel = requiredPanel(args) ?: return reply(
                ActiveVaultIpcProtocol.CODE_INVALID_REQUEST
            )
            val panelId = args.getString(ActiveVaultIpcProtocol.KEY_PANEL_ID)
            if (panelId.isNullOrBlank() ||
                panelId.length > ActiveVaultIpcProtocol.MAX_PANEL_ID_CHARS
            ) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            val labels = args.getStringArrayList(ActiveVaultIpcProtocol.KEY_FIELD_LABELS)
                .orEmpty()
            if (labels.size > ActiveVaultIpcProtocol.MAX_PANEL_LABELS ||
                labels.any {
                    it.isBlank() || it.length > ActiveVaultIpcProtocol.MAX_PANEL_FIELD_CHARS
                }
            ) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
            return read(request) { lease ->
                when (val result =
                    ActiveVaultRuntime.panelFields(lease, panel, panelId, labels)
                ) {
                    is ActiveVaultReadResult.Success -> encodePanelFields(result.value)
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun leaseStatus(request: Bundle?): Bundle {
            return read(request) { lease ->
                when (val result = ActiveVaultRuntime.leaseStatus(lease)) {
                    is ActiveVaultReadResult.Success -> ReadReply.Success(
                        reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                            putLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS, result.value)
                        }
                    )
                    is ActiveVaultReadResult.Failure -> ReadReply.Failed(result.failure)
                }
            }
        }

        override fun destroy() {
            cancelAllLeases()
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (!ActiveVaultRuntime.isVaultOwnerProcess) {
            stopSelf()
            return null
        }
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cancelAllLeases()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cancelAllLeases()
        super.onDestroy()
    }

    private fun read(
        request: Bundle?,
        block: (ActiveVaultLease) -> ReadReply,
    ): Bundle {
        val caller = callerOrNull()
            ?: return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
        val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        val leaseId = args.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (leaseId.isNullOrBlank()) {
            return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        }
        val record = synchronized(leases) { leases[leaseId] }
            ?: return reply(ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE)
        if (!belongsTo(record, caller)) {
            return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
        }
        return when (val result = block(record.lease)) {
            is ReadReply.Success -> result.bundle
            is ReadReply.TooLarge -> result.bundle
            is ReadReply.Failed -> {
                if (isTerminal(result.failure)) {
                    removeLease(record.lease.leaseId, unlinkDeath = true)
                }
                reply(ActiveVaultIpcProtocol.codeFor(result.failure), result.failure)
            }
        }
    }

    private fun encodeEntries(
        entries: List<ActiveVaultEntry>,
        includeSecrets: Boolean,
    ): ReadReply {
        if (entries.size > ActiveVaultIpcProtocol.MAX_ENTRIES) {
            return ReadReply.TooLarge(reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE))
        }
        val budget = CharBudget()
        val encoded = ArrayList<Bundle>(entries.size)
        for (entry in entries) {
            val bundle = encodeEntry(entry, includeSecrets, budget)
                ?: return ReadReply.TooLarge(
                    reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE)
                )
            encoded += bundle
        }
        return ReadReply.Success(
            reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                @Suppress("DEPRECATION")
                putParcelableArrayList(ActiveVaultIpcProtocol.KEY_ENTRIES, encoded)
            }
        )
    }

    private fun encodeEntry(
        entry: ActiveVaultEntry,
        includeSecrets: Boolean,
        budget: CharBudget = CharBudget(),
    ): Bundle? {
        val bundle = Bundle()
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_UUID,
            budget.accept(entry.uuid) ?: return null,
        )
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_TITLE,
            budget.accept(entry.title) ?: return null,
        )
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_USER_NAME,
            budget.accept(entry.userName) ?: return null,
        )
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_URL,
            budget.accept(entry.url) ?: return null,
        )
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_GROUP_PATH,
            budget.accept(entry.groupPath) ?: return null,
        )
        if (!includeSecrets) return bundle

        bundle.putString(
            ActiveVaultIpcProtocol.KEY_PASSWORD,
            budget.accept(entry.password) ?: return null,
        )
        bundle.putString(
            ActiveVaultIpcProtocol.KEY_NOTES,
            budget.accept(entry.notes) ?: return null,
        )
        if (entry.customFields.size > MAX_CUSTOM_FIELDS) return null
        val keys = ArrayList<String>(entry.customFields.size)
        val values = ArrayList<String>(entry.customFields.size)
        for ((key, value) in entry.customFields) {
            keys += budget.accept(key) ?: return null
            values += budget.accept(value) ?: return null
        }
        bundle.putStringArrayList(ActiveVaultIpcProtocol.KEY_CUSTOM_KEYS, keys)
        bundle.putStringArrayList(ActiveVaultIpcProtocol.KEY_CUSTOM_VALUES, values)
        return bundle
    }

    private fun encodePanelEntries(entries: List<ActiveVaultPanelEntry>): ReadReply {
        if (entries.size > ActiveVaultIpcProtocol.MAX_ENTRIES) {
            return ReadReply.TooLarge(reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE))
        }
        val budget = PanelCharBudget()
        val encoded = ArrayList<Bundle>(entries.size)
        for (entry in entries) {
            val bundle = encodePanelEntry(entry, budget)
                ?: return ReadReply.TooLarge(
                    reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE)
                )
            encoded += bundle
        }
        return ReadReply.Success(
            reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                @Suppress("DEPRECATION")
                putParcelableArrayList(ActiveVaultIpcProtocol.KEY_PANEL_ENTRIES, encoded)
            }
        )
    }

    private fun encodePanelEntry(
        entry: ActiveVaultPanelEntry,
        budget: PanelCharBudget,
    ): Bundle? {
        if (entry.fieldLabels.size > ActiveVaultIpcProtocol.MAX_PANEL_FIELDS) return null
        val labels = ArrayList<String>(entry.fieldLabels.size)
        for (label in entry.fieldLabels) {
            labels += budget.accept(label) ?: return null
        }
        return Bundle().apply {
            putString(
                ActiveVaultIpcProtocol.KEY_PANEL_ID,
                budget.accept(entry.panelId) ?: return null,
            )
            putString(
                ActiveVaultIpcProtocol.KEY_TITLE,
                budget.accept(entry.title) ?: return null,
            )
            putString(
                ActiveVaultIpcProtocol.KEY_SUBTITLE,
                budget.accept(entry.subtitle) ?: return null,
            )
            putString(
                ActiveVaultIpcProtocol.KEY_TYPE_LABEL,
                budget.accept(entry.typeLabel) ?: return null,
            )
            putString(
                ActiveVaultIpcProtocol.KEY_GROUP_PATH,
                budget.accept(entry.groupPath) ?: return null,
            )
            putBoolean(ActiveVaultIpcProtocol.KEY_FAVORITE, entry.isFavorite)
            putStringArrayList(ActiveVaultIpcProtocol.KEY_FIELD_LABELS, labels)
            putBoolean(ActiveVaultIpcProtocol.KEY_OTP_AVAILABLE, entry.otpAvailable)
            putInt(
                ActiveVaultIpcProtocol.KEY_OTP_PERIOD_SECONDS,
                entry.otpPeriodSeconds.coerceAtLeast(0),
            )
        }
    }

    private fun encodePanelFields(fields: List<ActiveVaultPanelFieldValue>): ReadReply {
        if (fields.size > ActiveVaultIpcProtocol.MAX_PANEL_FIELDS) {
            return ReadReply.TooLarge(reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE))
        }
        val budget = PanelCharBudget()
        val encoded = ArrayList<Bundle>(fields.size)
        for (field in fields) {
            val label = budget.accept(field.label)
                ?: return ReadReply.TooLarge(
                    reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE)
                )
            val value = budget.accept(field.value)
                ?: return ReadReply.TooLarge(
                    reply(ActiveVaultIpcProtocol.CODE_PAYLOAD_TOO_LARGE)
                )
            encoded += Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_FIELD_LABEL, label)
                putString(ActiveVaultIpcProtocol.KEY_FIELD_VALUE, value)
            }
        }
        return ReadReply.Success(
            reply(ActiveVaultIpcProtocol.CODE_OK).apply {
                @Suppress("DEPRECATION")
                putParcelableArrayList(ActiveVaultIpcProtocol.KEY_FIELDS, encoded)
            }
        )
    }

    private fun endRequest(request: Bundle?, complete: Boolean): Bundle {
        val caller = callerOrNull()
            ?: return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
        val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        val leaseId = args.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (leaseId.isNullOrBlank()) {
            return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        }
        val record = synchronized(leases) { leases[leaseId] }
            ?: return reply(ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE)
        if (!belongsTo(record, caller)) {
            return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
        }
        removeLease(leaseId, unlinkDeath = true)
        val result = if (complete) {
            ActiveVaultRuntime.completeLease(record.lease)
        } else {
            ActiveVaultRuntime.cancelLease(record.lease)
        }
        return when (result) {
            ActiveVaultRequestEndResult.Ended -> reply(ActiveVaultIpcProtocol.CODE_OK)
            is ActiveVaultRequestEndResult.Failed ->
                reply(ActiveVaultIpcProtocol.codeFor(result.failure), result.failure)
        }
    }

    private fun belongsTo(record: LeaseRecord, caller: CallerInfo): Boolean =
        record.lease.caller.callerId == caller.apiCaller.callerId &&
            record.lease.caller.processName == caller.processName

    private fun canAcceptLease(caller: CallerInfo): Boolean {
        pruneExpired()
        return synchronized(leases) {
            val forCaller = leases.values.count {
                it.lease.caller.callerId == caller.apiCaller.callerId
            }
            leases.size < ActiveVaultIpcProtocol.MAX_LEASES &&
                forCaller < ActiveVaultIpcProtocol.MAX_LEASES_PER_CALLER
        }
    }

    private fun pruneExpired() {
        val now = SystemClock.elapsedRealtime()
        val expired = synchronized(leases) {
            val list = leases.values
                .filter { now >= it.lease.expiresAtMillis }
            list.forEach { leases.remove(it.lease.leaseId) }
            list
        }
        expired.forEach { record ->
            liveLeaseCount.decrementAndGet()
            runCatching { record.deathToken.unlinkToDeath(record.recipient, 0) }
        }
    }

    private fun removeLease(leaseId: String, unlinkDeath: Boolean) {
        val removed = synchronized(leases) { leases.remove(leaseId) } ?: return
        liveLeaseCount.decrementAndGet()
        if (unlinkDeath) {
            runCatching { removed.deathToken.unlinkToDeath(removed.recipient, 0) }
        }
    }

    private fun onClientDied(leaseId: String) {
        val removed = synchronized(leases) { leases.remove(leaseId) } ?: return
        liveLeaseCount.decrementAndGet()
        ActiveVaultRuntime.cancelLease(removed.lease)
        log("clientDied", -1, ActiveVaultIpcProtocol.CODE_REQUEST_CANCELLED)
    }

    private fun cancelAllLeases() {
        val removed = synchronized(leases) {
            val all = leases.values.toList()
            leases.clear()
            all
        }
        removed.forEach { record ->
            liveLeaseCount.decrementAndGet()
            runCatching { record.deathToken.unlinkToDeath(record.recipient, 0) }
            ActiveVaultRuntime.cancelLease(record.lease)
        }
    }

    private fun callerOrNull(): CallerInfo? {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        val processName = resolveProcessName(pid) ?: return null
        if (!ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = uid,
                ownerUid = Process.myUid(),
                callerPid = pid,
                ownerPid = Process.myPid(),
                callerProcessName = processName,
                packageName = packageName,
            )
        ) {
            return null
        }
        return CallerInfo(uid = uid, pid = pid, processName = processName)
    }

    private fun resolveProcessName(pid: Int): String? {
        val direct = runCatching {
            val bytes = File("/proc/$pid/cmdline").readBytes()
            String(bytes, Charsets.UTF_8).substringBefore('\u0000')
        }.getOrNull()
        if (!direct.isNullOrBlank()) return direct
        return getSystemService(ActivityManager::class.java)
            ?.runningAppProcesses
            ?.firstOrNull { it.pid == pid }
            ?.processName
    }

    private fun parsePurpose(args: Bundle): ActiveVaultPurpose? {
        val name = args.getString(ActiveVaultIpcProtocol.KEY_PURPOSE) ?: return null
        return runCatching { ActiveVaultPurpose.valueOf(name) }.getOrNull()
    }

    private fun parsePanel(args: Bundle): PanelArg {
        val name = args.getString(ActiveVaultIpcProtocol.KEY_PANEL) ?: return PanelArg.Absent
        if (name.isBlank()) return PanelArg.Invalid
        val panel = runCatching { ActiveVaultPanel.valueOf(name) }.getOrNull()
            ?: return PanelArg.Invalid
        return PanelArg.Parsed(panel)
    }

    private fun requiredPanel(args: Bundle): ActiveVaultPanel? =
        (parsePanel(args) as? PanelArg.Parsed)?.panel

    private fun isTerminal(failure: ActiveVaultFailure): Boolean = failure in TERMINAL_FAILURES

    private fun reply(code: Int, failure: ActiveVaultFailure? = null): Bundle =
        Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, code)
            if (failure != null) {
                putString(ActiveVaultIpcProtocol.KEY_FAILURE, failure.name)
            }
        }

    private fun log(method: String, pid: Int, code: Int) {
        Log.d(TAG, "$method pid=$pid code=$code")
    }

    private class CharBudget(
        private var remaining: Int = ActiveVaultIpcProtocol.MAX_TOTAL_CHARS,
    ) {
        fun accept(value: String): String? {
            if (value.length > ActiveVaultIpcProtocol.MAX_FIELD_CHARS ||
                value.length > remaining
            ) {
                return null
            }
            remaining -= value.length
            return value
        }
    }

    private class PanelCharBudget(
        private var remaining: Int = ActiveVaultIpcProtocol.MAX_PANEL_TOTAL_CHARS,
    ) {
        fun accept(value: String): String? {
            if (value.length > ActiveVaultIpcProtocol.MAX_PANEL_FIELD_CHARS ||
                value.length > remaining
            ) {
                return null
            }
            remaining -= value.length
            return value
        }
    }

    companion object {
        private const val TAG = "ActiveVaultReader"
        private const val MAX_CUSTOM_FIELDS = 64
        private val IPC_PURPOSES = setOf(
            ActiveVaultPurpose.AUTOFILL,
            ActiveVaultPurpose.IME,
            ActiveVaultPurpose.PASSKEY,
        )
        private val TERMINAL_FAILURES = setOf(
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled,
            ActiveVaultFailure.SourceChanged,
            ActiveVaultFailure.CrossVaultRejected,
        )
        private val liveLeaseCount = AtomicInteger()

        @JvmStatic
        @VisibleForTesting
        fun debugLeaseCount(): Int = liveLeaseCount.get()
    }
}
