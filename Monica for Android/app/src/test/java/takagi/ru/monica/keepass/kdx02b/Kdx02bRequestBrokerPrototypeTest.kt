package takagi.ru.monica.keepass.kdx02b

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.kdx02.Kdx02EntryView
import takagi.ru.monica.keepass.kdx02.Kdx02LeaseResult
import takagi.ru.monica.keepass.kdx02.Kdx02OpenRequest
import takagi.ru.monica.keepass.kdx02.Kdx02OpenResult
import takagi.ru.monica.keepass.kdx02.Kdx02Purpose
import takagi.ru.monica.keepass.kdx02.Kdx02ReadResult
import takagi.ru.monica.keepass.kdx02.Kdx02SourceDescriptor
import takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototype
import takagi.ru.monica.keepass.kdx02.OpenMaterial

class Kdx02bRequestBrokerPrototypeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val passwordFixture = "kdx02-password-fixture"
    private val otherFixture = "kdx02-other-passphrase"
    private val caller = Kdx02bCallerContext(
        uid = 10_001,
        pid = 20_002,
        processName = "takagi.ru.monica",
    )
    private val activeVaultId = 101L
    private val otherVaultId = 102L

    @Test
    fun `restricted read validates caller request vault purpose and revision`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()

        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertEquals(
            "KDX02_ACTIVE_ALPHA",
            assertSuccess(
                broker.read(
                    caller = caller,
                    scope = session.scope,
                    requestId = requestId,
                    vaultId = activeVaultId,
                    purpose = Kdx02bPurpose.IME,
                    entryId = session.activeEntryId,
                    panelId = session.panel.panelId,
                    targetId = session.panel.targetId,
                ),
            ).title,
        )

        assertFailure(
            Kdx02bFailure.CrossVaultRejected,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.otherEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.VaultMismatch,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = otherVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.PurposeMismatch,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.HOME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.UnknownRequest,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.CallerIdentityRejected,
            broker.read(
                caller = caller,
                scope = session.scope.copy(callerToken = "wrong-token"),
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.CallerUidRejected,
            broker.read(
                caller = caller,
                scope = session.scope.copy(expectedCallerUid = caller.uid + 1),
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.CallerPidRejected,
            broker.read(
                caller = caller,
                scope = session.scope.copy(expectedCallerPid = caller.pid + 1),
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.ProcessIdentityRejected,
            broker.read(
                caller = caller,
                scope = session.scope.copy(expectedProviderPid = session.hello.providerPid + 1),
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.PurposeNotAllowed,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.HOME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.SourceChanged,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-stale",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
    }

    @Test
    fun `lock rejects old and new requests and changes lock generation`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )

        assertSuccess(broker.lock(caller, session.scope))

        assertFailure(
            Kdx02bFailure.Locked,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.Locked,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )

        val afterLock = broker.hello(caller)
        assertTrue(afterLock.lockGeneration > session.hello.lockGeneration)
    }

    @Test
    fun `late response built before lock is not published`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        val pending = assertSuccess(
            broker.buildRead(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.lock(caller, session.scope))

        assertFailure(
            Kdx02bFailure.Locked,
            broker.publish(
                caller = caller,
                scope = session.scope,
                pendingToken = pending.pendingToken,
            ),
        )
    }

    @Test
    fun `request completion rejects reuse while a new request can be authorized`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.completeRequest(caller, session.scope, requestId))

        assertFailure(
            Kdx02bFailure.RequestCompleted,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.RequestCompleted,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
    }

    @Test
    fun `cancel and timeout are distinguishable from lock`() {
        var now = 1_000L
        val broker = Kdx02bRequestBrokerPrototype(clock = { now })
        val session = newSession(broker)
        val cancelledId = UUID.randomUUID().toString()
        val timeoutId = UUID.randomUUID().toString()

        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = cancelledId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.cancelRequest(caller, session.scope, cancelledId))
        assertFailure(
            Kdx02bFailure.RequestCancelled,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = cancelledId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )

        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = timeoutId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                ttlMillis = 100L,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        now += 101L
        assertFailure(
            Kdx02bFailure.Expired,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = timeoutId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.lock(caller, session.scope))
        assertFailure(
            Kdx02bFailure.Locked,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = timeoutId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
    }

    @Test
    fun `panel end rejects old requests and old panel scope`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.finishPanel(caller, session.scope, session.panel.panelId))

        assertFailure(
            Kdx02bFailure.PanelEnded,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.PanelEnded,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        val newPanel = assertSuccess(broker.beginPanel(caller, session.scope))
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = newPanel.panelId,
                targetId = newPanel.targetId,
            ),
        )
    }

    @Test
    fun `input target switch rejects old target and accepts new target`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        val newTarget = assertSuccess(
            broker.switchInputTarget(caller, session.scope, session.panel.panelId),
        )
        assertNotEquals(session.panel.targetId, newTarget)

        assertFailure(
            Kdx02bFailure.InputTargetChanged,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.InputTargetChanged,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = newTarget,
            ),
        )
    }

    @Test
    fun `source revision change rejects stale request and stale expected revision`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertTrue(broker.simulateSourceRevisionChange(activeVaultId, "rev-b"))

        assertFailure(
            Kdx02bFailure.SourceChanged,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.SourceChanged,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-b",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
    }

    @Test
    fun `read only source rejects writes without source mutation`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker, readOnly = true)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.ReadOnly,
            broker.write(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertEquals(0L, broker.sourceWriteCount())
    }

    @Test
    fun `process restart rejects old scope and requires a fresh session`() {
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(broker)
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )

        broker.onProcessRestart()

        assertFailure(
            Kdx02bFailure.ProcessRestarted,
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertFailure(
            Kdx02bFailure.ProcessRestarted,
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = UUID.randomUUID().toString(),
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )

        val fresh = broker.hello(caller)
        assertNotEquals(session.hello.processNonce, fresh.processNonce)
        val freshScope = scope(fresh)
        assertSuccess(broker.openVault(caller, freshScope, activeSnapshot(activeVaultId, "rev-a", true)))
    }

    @Test
    fun `test KDBX storage probe finds no plaintext entry copy or recoverable material`() {
        val passwordPath = fixture("password.kdbx")
        val otherPath = fixture("other-registered.kdbx")
        val passwordHash = sha256(passwordPath)
        val otherHash = sha256(otherPath)
        val decoyPath = temporaryFolder.newFile("legacy-decoy.txt").toPath()
        Files.write(decoyPath, "KDX02_DECOY_ONLY".toByteArray())
        val beforeFiles = filesUnder(temporaryFolder.root.toPath())

        val activeEntries = entriesFromFixture(
            path = passwordPath,
            password = passwordFixture,
            vaultId = activeVaultId,
        )
        val otherEntries = entriesFromFixture(
            path = otherPath,
            password = otherFixture,
            vaultId = otherVaultId,
        )
        val broker = Kdx02bRequestBrokerPrototype()
        val session = newSession(
            broker = broker,
            activeEntries = activeEntries,
            otherEntries = otherEntries,
        )
        val requestId = UUID.randomUUID().toString()
        assertSuccess(
            broker.beginRequest(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                expectedRevision = "rev-a",
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(
            broker.read(
                caller = caller,
                scope = session.scope,
                requestId = requestId,
                vaultId = activeVaultId,
                purpose = Kdx02bPurpose.IME,
                entryId = session.activeEntryId,
                panelId = session.panel.panelId,
                targetId = session.panel.targetId,
            ),
        )
        assertSuccess(broker.lock(caller, session.scope))

        assertEquals(passwordHash, sha256(passwordPath))
        assertEquals(otherHash, sha256(otherPath))
        assertEquals(beforeFiles, filesUnder(temporaryFolder.root.toPath()))
        val markers = listOf(
            "KDX02_ACTIVE_ALPHA",
            "KDX02_ACTIVE_BETA",
            "KDX02_OTHER_DB_ENTRY",
        )
        val leaked = filesUnder(temporaryFolder.root.toPath()).filter { path ->
            val bytes = Files.readAllBytes(path)
            markers.any { marker -> containsAscii(bytes, marker) }
        }
        assertTrue("plaintext markers leaked into: $leaked", leaked.isEmpty())
        assertTrue(containsAscii(Files.readAllBytes(decoyPath), "KDX02_DECOY_ONLY"))
        assertEquals(0L, broker.sourceWriteCount())
    }

    private data class Session(
        val hello: Kdx02bHello,
        val scope: Kdx02bRequestScope,
        val panel: Kdx02bPanelGrant,
        val activeEntryId: String,
        val otherEntryId: String,
    )

    private fun newSession(
        broker: Kdx02bRequestBrokerPrototype,
        readOnly: Boolean = true,
        activeEntries: List<Kdx02bEntry> = activeSnapshot(activeVaultId, "rev-a", readOnly).entries,
        otherEntries: List<Kdx02bEntry> = otherSnapshot(otherVaultId, "rev-other", readOnly).entries,
    ): Session {
        val firstHello = broker.hello(caller)
        val firstScope = scope(firstHello)
        assertSuccess(
            broker.seedVault(
                caller,
                firstScope,
                Kdx02bVaultSnapshot(otherVaultId, "rev-other", readOnly, otherEntries),
            ),
        )
        assertSuccess(
            broker.openVault(
                caller,
                firstScope,
                Kdx02bVaultSnapshot(activeVaultId, "rev-a", readOnly, activeEntries),
            ),
        )
        val hello = broker.hello(caller)
        val scope = scope(hello)
        val panel = assertSuccess(broker.beginPanel(caller, scope))
        return Session(
            hello = hello,
            scope = scope,
            panel = panel,
            activeEntryId = activeEntries.first { it.marker == "KDX02_ACTIVE_ALPHA" }.entryId,
            otherEntryId = otherEntries.first { it.marker == "KDX02_OTHER_DB_ENTRY" }.entryId,
        )
    }

    private fun scope(hello: Kdx02bHello) = Kdx02bRequestScope(
        callerToken = hello.callerToken,
        processNonce = hello.processNonce,
        expectedCallerUid = caller.uid,
        expectedCallerPid = caller.pid,
        expectedProviderPid = hello.providerPid,
        expectedLockGeneration = hello.lockGeneration,
    )

    private fun activeSnapshot(
        vaultId: Long,
        revision: String,
        readOnly: Boolean,
    ): Kdx02bVaultSnapshot = Kdx02bVaultSnapshot(
        vaultId = vaultId,
        sourceRevision = revision,
        readOnly = readOnly,
        entries = listOf(
            Kdx02bEntry(
                vaultId = vaultId,
                entryId = UUID.nameUUIDFromBytes("kdx02b:active:$vaultId".toByteArray()).toString(),
                title = "KDX02_ACTIVE_ALPHA",
                userName = "KDX02_ACTIVE_USER_ALPHA",
                password = "synthetic-active-password",
                marker = "KDX02_ACTIVE_ALPHA",
            ),
        ),
    )

    private fun otherSnapshot(
        vaultId: Long,
        revision: String,
        readOnly: Boolean,
    ): Kdx02bVaultSnapshot = Kdx02bVaultSnapshot(
        vaultId = vaultId,
        sourceRevision = revision,
        readOnly = readOnly,
        entries = listOf(
            Kdx02bEntry(
                vaultId = vaultId,
                entryId = UUID.nameUUIDFromBytes("kdx02b:other:$vaultId".toByteArray()).toString(),
                title = "KDX02_OTHER_DB_ENTRY",
                userName = "KDX02_OTHER_DB_USER",
                password = "synthetic-other-password",
                marker = "KDX02_OTHER_DB_ENTRY",
            ),
        ),
    )

    private fun fixture(name: String): Path {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/kdx02/$name")) {
            "Missing KDX-02 fixture: $name"
        }.use { it.readBytes() }
        return temporaryFolder.root.toPath().resolve(name).also { path ->
            Files.write(path, bytes)
        }
    }

    private fun entriesFromFixture(
        path: Path,
        password: String,
        vaultId: Long,
    ): List<Kdx02bEntry> {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = prototype.open(
            Kdx02OpenRequest(
                source = Kdx02SourceDescriptor(vaultId, path, readOnly = true),
                credential = OpenMaterial.PasswordOnly(password),
            ),
        ) as Kdx02OpenResult.Opened
        val granted = prototype.requestLease(
            opened.session,
            Kdx02Purpose.HOME,
            "kdx02b-test",
        ) as Kdx02LeaseResult.Granted
        val entries = (prototype.list(granted.lease) as Kdx02ReadResult.Success).value
        return entries.map { it.toKdx02bEntry(vaultId) }
    }

    private fun Kdx02EntryView.toKdx02bEntry(vaultId: Long) = Kdx02bEntry(
        vaultId = vaultId,
        entryId = uuid,
        title = title,
        userName = userName,
        password = password,
        marker = title,
    )

    private fun <T> assertSuccess(result: Kdx02bResult<T>): T = when (result) {
        is Kdx02bResult.Success -> result.value
        is Kdx02bResult.Failure -> error("Expected success, got ${result.failure}")
    }

    private fun assertFailure(expected: Kdx02bFailure, result: Kdx02bResult<*>) {
        when (result) {
            is Kdx02bResult.Success -> error("Expected $expected, got success")
            is Kdx02bResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(path))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun filesUnder(root: Path): List<Path> =
        Files.walk(root).use { stream ->
            stream.filter(Files::isRegularFile).sorted().toList()
        }

    private fun containsAscii(bytes: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        return (0..bytes.size - needle.size).any { start ->
            needle.indices.all { offset -> bytes[start + offset] == needle[offset] }
        }
    }
}
