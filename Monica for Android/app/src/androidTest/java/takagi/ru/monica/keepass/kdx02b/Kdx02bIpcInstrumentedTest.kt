package takagi.ru.monica.keepass.kdx02b

import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import takagi.ru.monica.utils.KeePassCodecSupport

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Kdx02bIpcInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val providerUri = Uri.parse("content://takagi.ru.monica.test.kdx02b.vault")

    private val passwordFixture = "kdx02-password-fixture"
    private val otherFixture = "kdx02-other-passphrase"
    private val activeVaultId = 9101L
    private val otherVaultId = 9102L
    private val activeRevision = "rev-a"

    @Test
    fun a_providerIsIndependentAndReadIsScoped() {
        val session = freshSession()
        assertNotEquals(Process.myPid(), session.providerPid)
        assertNotEquals(Process.myUid(), session.providerUid)
        assertEquals(Process.myUid(), session.callerUid)
        assertEquals(Process.myPid(), session.callerPid)

        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        val active = requireSuccess(read(session, requestId, session.activeEntryId))
        assertEquals("KDX02_ACTIVE_ALPHA", active.getString("title"))
        assertEquals("KDX02_ACTIVE_USER_ALPHA", active.getString("userName"))
        assertFalse(active.getString("password").isNullOrEmpty())

        assertFailure(
            "CrossVaultRejected",
            read(session, requestId, session.otherEntryId),
        )
        assertFailure(
            "VaultMismatch",
            read(session, requestId, session.activeEntryId, vaultId = otherVaultId),
        )
        assertFailure(
            "PurposeMismatch",
            read(session, requestId, session.activeEntryId, purpose = "HOME"),
        )
        assertFailure(
            "UnknownRequest",
            read(session, UUID.randomUUID().toString(), session.activeEntryId),
        )
        assertFailure(
            "CallerIdentityRejected",
            call(
                "read",
                readExtras(session, requestId, session.activeEntryId).apply {
                    putString("callerToken", "wrong-token")
                },
            ),
        )
        assertFailure(
            "CallerUidRejected",
            call(
                "read",
                readExtras(session, requestId, session.activeEntryId).apply {
                    putInt("expectedCallerUid", session.callerUid + 1)
                },
            ),
        )
        assertFailure(
            "CallerPidRejected",
            call(
                "read",
                readExtras(session, requestId, session.activeEntryId).apply {
                    putInt("expectedCallerPid", session.callerPid + 1)
                },
            ),
        )
        assertFailure(
            "ProcessIdentityRejected",
            call(
                "read",
                readExtras(session, requestId, session.activeEntryId).apply {
                    putInt("expectedProviderPid", session.providerPid + 1)
                },
            ),
        )
        assertFailure(
            "PurposeNotAllowed",
            beginRequest(
                session,
                UUID.randomUUID().toString(),
                purpose = "HOME",
            ),
        )
        assertFailure(
            "VaultMismatch",
            beginRequest(
                session,
                UUID.randomUUID().toString(),
                vaultId = otherVaultId,
            ),
        )
        assertFailure(
            "SourceChanged",
            beginRequest(
                session,
                UUID.randomUUID().toString(),
                revision = "rev-stale",
            ),
        )
    }

    @Test
    fun b_lockRejectsOldAndNewRequestsAndLatePublish() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(read(session, requestId, session.activeEntryId))

        val pending = requireSuccess(build(session, requestId, session.activeEntryId))
        assertFalse(pending.containsKey("title"))
        assertFalse(pending.containsKey("password"))
        val pendingToken = requireNotNull(pending.getString("pendingToken"))

        requireSuccess(call("lock", scopeExtras(session.scope)))

        assertFailure(
            "Locked",
            call(
                "publish",
                scopeExtras(session.scope).apply {
                    putString("pendingToken", pendingToken)
                },
            ),
        )
        assertFailure("Locked", read(session, requestId, session.activeEntryId))
        assertFailure(
            "Locked",
            beginRequest(session, UUID.randomUUID().toString()),
        )

        val afterLock = hello()
        assertTrue(afterLock.getLong("lockGeneration") > session.lockGeneration)
    }

    @Test
    fun c_completeRejectsReuseButAllowsNewAuthorization() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(
            call(
                "complete",
                scopeExtras(session.scope).apply { putString("requestId", requestId) },
            ),
        )

        assertFailure("RequestCompleted", read(session, requestId, session.activeEntryId))
        assertFailure(
            "RequestCompleted",
            beginRequest(session, requestId),
        )
        requireSuccess(beginRequest(session, UUID.randomUUID().toString()))
    }

    @Test
    fun d_cancelRejectsOldRequest() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(
            call(
                "cancel",
                scopeExtras(session.scope).apply { putString("requestId", requestId) },
            ),
        )
        assertFailure("RequestCancelled", read(session, requestId, session.activeEntryId))
    }

    @Test
    fun e_timeoutIsDistinctFromLock() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId, ttlMillis = 1L))
        SystemClock.sleep(25L)
        assertFailure("Expired", read(session, requestId, session.activeEntryId))
        requireSuccess(call("lock", scopeExtras(session.scope)))
        assertFailure("Locked", read(session, requestId, session.activeEntryId))
    }

    @Test
    fun f_panelEndRejectsOldPanelAndNewRequestsInThatPanel() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(
            call(
                "finish-panel",
                scopeExtras(session.scope).apply { putString("panelId", session.panelId) },
            ),
        )

        assertFailure("PanelEnded", read(session, requestId, session.activeEntryId))
        assertFailure("PanelEnded", beginRequest(session, UUID.randomUUID().toString()))

        val newPanel = requireSuccess(call("begin-panel", scopeExtras(session.scope)))
        val newPanelId = requireNotNull(newPanel.getString("panelId"))
        val newTargetId = requireNotNull(newPanel.getString("targetId"))
        requireSuccess(
            beginRequest(
                session,
                UUID.randomUUID().toString(),
                panelId = newPanelId,
                targetId = newTargetId,
            ),
        )
    }

    @Test
    fun g_inputTargetSwitchRejectsOldTargetAndAcceptsNewTarget() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))

        val switched = requireSuccess(
            call(
                "switch-input-target",
                scopeExtras(session.scope).apply { putString("panelId", session.panelId) },
            ),
        )
        val newTargetId = requireNotNull(switched.getString("targetId"))
        assertNotEquals(session.targetId, newTargetId)

        assertFailure("InputTargetChanged", read(session, requestId, session.activeEntryId))
        assertFailure("InputTargetChanged", beginRequest(session, UUID.randomUUID().toString()))
        requireSuccess(
            beginRequest(
                session,
                UUID.randomUUID().toString(),
                targetId = newTargetId,
            ),
        )
    }

    @Test
    fun h_sourceRevisionChangeRejectsOldRequestAndOldRevision() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(
            call(
                "simulate-source-change",
                scopeExtras(session.scope).apply {
                    putLong("vaultId", activeVaultId)
                    putString("sourceRevision", "rev-b")
                },
            ),
        )

        assertFailure("SourceChanged", read(session, requestId, session.activeEntryId))
        assertFailure(
            "SourceChanged",
            beginRequest(session, UUID.randomUUID().toString(), revision = activeRevision),
        )
        requireSuccess(
            beginRequest(session, UUID.randomUUID().toString(), revision = "rev-b"),
        )
    }

    @Test
    fun i_readOnlySourceRejectsWritesWithoutSourceMutation() {
        val session = freshSession(readOnly = true)
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        assertFailure(
            "ReadOnly",
            call(
                "write",
                scopeExtras(session.scope).apply {
                    putString("requestId", requestId)
                    putLong("vaultId", activeVaultId)
                    putString("purpose", "IME")
                    putString("panelId", session.panelId)
                    putString("targetId", session.targetId)
                },
            ),
        )
        val status = requireSuccess(call("status", scopeExtras(session.scope)))
        assertEquals(0L, status.getLong("sourceWriteCount"))
    }

    @Test
    fun j_storageProbeFindsDecoyButNoEntryMarkersOrRecoverableMaterial() {
        val beforeHash = sha256Asset("password.kdbx")
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(read(session, requestId, session.activeEntryId))

        val probe = requireSuccess(call("storage-probe", scopeExtras(session.scope)))
        assertFalse(probe.getBoolean("activeMarkerFound"))
        assertFalse(probe.getBoolean("otherMarkerFound"))
        assertTrue(probe.getBoolean("decoyMarkerFound"))
        assertFalse(probe.getBoolean("recoverableMaterialFound"))
        assertFalse(probe.getBoolean("roomUsed"))
        assertEquals(0L, probe.getLong("sourceWriteCount"))
        assertEquals(beforeHash, sha256Asset("password.kdbx"))
    }

    @Test
    fun z_providerProcessRestartRejectsOldAndUnopenedNewRequests() {
        val session = freshSession()
        val requestId = UUID.randomUUID().toString()
        requireSuccess(beginRequest(session, requestId))
        requireSuccess(read(session, requestId, session.activeEntryId))
        val beforePid = session.providerPid
        requireSuccess(call("kill-process", scopeExtras(session.scope)))

        val deadline = SystemClock.elapsedRealtime() + 5_000L
        var after: Bundle? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                val candidate = hello()
                if (candidate.getInt("providerPid") != beforePid) {
                    after = candidate
                    break
                }
            } catch (_: Exception) {
                // The old provider process may be dying while the test polls.
            }
            SystemClock.sleep(100L)
        }
        assertNotNull("Provider process did not restart", after)
        val restarted = requireNotNull(after)
        assertNotEquals(beforePid, restarted.getInt("providerPid"))

        assertFailure("ProcessRestarted", read(session, requestId, session.activeEntryId))
        assertFailure(
            "ProcessRestarted",
            beginRequest(session, UUID.randomUUID().toString()),
        )

        val freshScope = scopeFromHello(restarted)
        assertFailure(
            "Locked",
            call(
                "begin-request",
                scopeExtras(freshScope).apply {
                    putString("requestId", UUID.randomUUID().toString())
                    putLong("vaultId", activeVaultId)
                    putString("purpose", "IME")
                    putString("expectedRevision", activeRevision)
                    putString("panelId", session.panelId)
                    putString("targetId", session.targetId)
                },
            ),
        )
    }

    private data class RequestScope(
        val callerToken: String,
        val processNonce: String,
        val expectedCallerUid: Int,
        val expectedCallerPid: Int,
        val expectedProviderPid: Int,
        val expectedLockGeneration: Long,
    )

    private data class Session(
        val scope: RequestScope,
        val providerUid: Int,
        val providerPid: Int,
        val callerUid: Int,
        val callerPid: Int,
        val lockGeneration: Long,
        val panelId: String,
        val targetId: String,
        val activeEntryId: String,
        val otherEntryId: String,
    )

    private fun freshSession(readOnly: Boolean = true): Session {
        val firstHello = hello()
        val firstScope = scopeFromHello(firstHello)
        val activeEntries = entriesFromAsset("password.kdbx", passwordFixture, activeVaultId)
        val otherEntries = entriesFromAsset(
            "other-registered.kdbx",
            otherFixture,
            otherVaultId,
        )
        requireSuccess(
            call(
                "seed-vault",
                scopeExtras(firstScope).apply {
                    putLong("vaultId", otherVaultId)
                    putString("sourceRevision", "rev-other")
                    putBoolean("readOnly", readOnly)
                    putParcelableArray("entries", otherEntries)
                },
            ),
        )
        requireSuccess(
            call(
                "open",
                scopeExtras(firstScope).apply {
                    putLong("vaultId", activeVaultId)
                    putString("sourceRevision", activeRevision)
                    putBoolean("readOnly", readOnly)
                    putParcelableArray("entries", activeEntries)
                },
            ),
        )
        val afterOpen = hello()
        val scope = scopeFromHello(afterOpen)
        val panel = requireSuccess(call("begin-panel", scopeExtras(scope)))
        return Session(
            scope = scope,
            providerUid = afterOpen.getInt("providerUid"),
            providerPid = afterOpen.getInt("providerPid"),
            callerUid = afterOpen.getInt("callerUid"),
            callerPid = afterOpen.getInt("callerPid"),
            lockGeneration = afterOpen.getLong("lockGeneration"),
            panelId = requireNotNull(panel.getString("panelId")),
            targetId = requireNotNull(panel.getString("targetId")),
            activeEntryId = activeEntries.first { it.getString("title") == "KDX02_ACTIVE_ALPHA" }
                .getString("entryId")!!,
            otherEntryId = otherEntries.first { it.getString("title") == "KDX02_OTHER_DB_ENTRY" }
                .getString("entryId")!!,
        )
    }

    private fun hello(): Bundle = requireSuccess(call("hello", Bundle()))

    private fun scopeFromHello(hello: Bundle): RequestScope = RequestScope(
        callerToken = requireNotNull(hello.getString("callerToken")),
        processNonce = requireNotNull(hello.getString("processNonce")),
        expectedCallerUid = hello.getInt("callerUid"),
        expectedCallerPid = hello.getInt("callerPid"),
        expectedProviderPid = hello.getInt("providerPid"),
        expectedLockGeneration = hello.getLong("lockGeneration"),
    )

    private fun scopeExtras(scope: RequestScope): Bundle = Bundle().apply {
        putString("callerToken", scope.callerToken)
        putString("processNonce", scope.processNonce)
        putInt("expectedCallerUid", scope.expectedCallerUid)
        putInt("expectedCallerPid", scope.expectedCallerPid)
        putInt("expectedProviderPid", scope.expectedProviderPid)
        putLong("expectedLockGeneration", scope.expectedLockGeneration)
    }

    private fun beginRequest(
        session: Session,
        requestId: String,
        vaultId: Long = activeVaultId,
        purpose: String = "IME",
        revision: String = activeRevision,
        ttlMillis: Long = 60_000L,
        panelId: String = session.panelId,
        targetId: String = session.targetId,
    ): Bundle = call(
        "begin-request",
        scopeExtras(session.scope).apply {
            putString("requestId", requestId)
            putLong("vaultId", vaultId)
            putString("purpose", purpose)
            putString("expectedRevision", revision)
            putLong("ttlMillis", ttlMillis)
            putString("panelId", panelId)
            putString("targetId", targetId)
        },
    )

    private fun readExtras(
        session: Session,
        requestId: String,
        entryId: String,
        vaultId: Long = activeVaultId,
        purpose: String = "IME",
        panelId: String = session.panelId,
        targetId: String = session.targetId,
    ): Bundle = scopeExtras(session.scope).apply {
        putString("requestId", requestId)
        putLong("vaultId", vaultId)
        putString("purpose", purpose)
        putString("entryId", entryId)
        putString("panelId", panelId)
        putString("targetId", targetId)
    }

    private fun read(
        session: Session,
        requestId: String,
        entryId: String,
        vaultId: Long = activeVaultId,
        purpose: String = "IME",
        panelId: String = session.panelId,
        targetId: String = session.targetId,
    ): Bundle = call(
        "read",
        readExtras(session, requestId, entryId, vaultId, purpose, panelId, targetId),
    )

    private fun build(
        session: Session,
        requestId: String,
        entryId: String,
    ): Bundle = call(
        "build",
        readExtras(session, requestId, entryId),
    )

    private fun call(method: String, extras: Bundle): Bundle {
        return requireNotNull(context.contentResolver.call(providerUri, method, null, extras)) {
            "KDX-02-B provider returned null for $method"
        }
    }

    private fun requireSuccess(bundle: Bundle): Bundle {
        assertTrue(
            "Expected success, got ${bundle.getString("failure")}",
            bundle.getBoolean("ok"),
        )
        return bundle
    }

    private fun assertFailure(expected: String, bundle: Bundle) {
        assertFalse("Expected $expected, got success", bundle.getBoolean("ok"))
        assertEquals(expected, bundle.getString("failure"))
    }

    private fun entriesFromAsset(
        name: String,
        password: String,
        vaultId: Long,
    ): Array<Bundle> {
        val bytes = instrumentation.context.assets.open("kdx02b/$name").use { it.readBytes() }
        val database = KeePassDatabase.decode(
            ByteArrayInputStream(bytes),
            Credentials.from(EncryptedValue.fromString(password)),
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )
        return flatten(database.content.group).map { entry ->
            Bundle().apply {
                putLong("vaultId", vaultId)
                putString("entryId", entry.uuid.toString())
                putString("title", entry.fields["Title"]?.content.orEmpty())
                putString("userName", entry.fields["UserName"]?.content.orEmpty())
                putString("password", entry.fields["Password"]?.content.orEmpty())
                putString("marker", entry.fields["Title"]?.content.orEmpty())
            }
        }.toTypedArray()
    }

    private fun flatten(group: Group): List<Entry> {
        val entries = group.entries.toMutableList()
        group.groups.forEach { child -> entries += flatten(child) }
        return entries
    }

    private fun sha256Asset(name: String): String {
        val bytes = instrumentation.context.assets.open("kdx02b/$name").use { it.readBytes() }
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
