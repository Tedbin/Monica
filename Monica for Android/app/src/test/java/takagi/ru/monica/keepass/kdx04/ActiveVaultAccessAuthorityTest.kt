package takagi.ru.monica.keepass.kdx04

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLeaseKind
import takagi.ru.monica.keepass.ActiveVaultMutation
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession

class ActiveVaultAccessAuthorityTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password keyfile and combined explicit credentials publish working sessions`() {
        val authority = ActiveVaultAccessAuthority()
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val keyOnlyPath = Kdx04.writeFixture(temporaryFolder, "keyfile-only.kdbx")
        val combinedPath = Kdx04.writeFixture(temporaryFolder, "combined.kdbx")

        val passwordSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 1L,
                    path = passwordPath,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
        val passwordLease = Kdx04.assertGranted(
            authority.requestMainLease(passwordSession, Kdx04.caller()),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            Kdx04.assertSuccess(authority.list(passwordLease)).map { it.title },
        )
        assertEquals(
            "KDX02_ACTIVE_USER_ALPHA",
            Kdx04.assertSuccess(
                authority.detail(passwordLease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
            ).userName,
        )

        val keyOnlySession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 2L,
                    path = keyOnlyPath,
                    credential = ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                ),
            ),
        )
        val keyOnlyLease = Kdx04.assertGranted(
            authority.requestMainLease(keyOnlySession, Kdx04.caller()),
        )
        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            Kdx04.assertSuccess(authority.list(keyOnlyLease)).map { it.title },
        )

        val combinedSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 3L,
                    path = combinedPath,
                    credential = ActiveVaultCredential.PasswordAndKeyFile(
                        password = Kdx04.COMBINED,
                        keyFile = Kdx04.keyFile(keyPath),
                    ),
                ),
            ),
        )
        val combinedLease = Kdx04.assertGranted(
            authority.requestMainLease(combinedSession, Kdx04.caller()),
        )
        assertEquals(
            listOf("KDX02_COMBINED_ENTRY"),
            Kdx04.assertSuccess(authority.list(combinedLease)).map { it.title },
        )
    }

    @Test
    fun `process owned write rebases the live session and revokes outstanding leases`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        var revision = "owned-rev-1"
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 7L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = { revision },
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        val entries = Kdx04.assertSuccess(authority.list(lease))
        revision = "owned-rev-2"

        val rebased = Kdx04.assertOpened(
            authority.rebaseAfterProcessOwnedWrite(databaseId = 7L, entries = entries),
        )

        assertEquals("owned-rev-2", rebased.sourceRevision)
        assertEquals(session.sessionId, rebased.sessionId)
        Kdx04.assertReadFailure(ActiveVaultFailure.SourceChanged, authority.list(lease))
        val freshLease = Kdx04.assertGranted(authority.requestMainLease(rebased, Kdx04.caller()))
        assertEquals(
            entries.map { it.title },
            Kdx04.assertSuccess(authority.list(freshLease)).map { it.title },
        )
    }

    @Test
    fun `process owned write without a revision change keeps the live session`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 8L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = { "owned-same-rev" },
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        val entries = Kdx04.assertSuccess(authority.list(lease))

        val rebased = Kdx04.assertOpened(
            authority.rebaseAfterProcessOwnedWrite(databaseId = 8L, entries = entries),
        )

        assertEquals("owned-same-rev", rebased.sourceRevision)
        assertEquals(
            entries.map { it.title },
            Kdx04.assertSuccess(authority.list(lease)).map { it.title },
        )
    }

    @Test
    fun `process owned write rejects another database`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 9L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = { "owned-cross-rev" },
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        val entries = Kdx04.assertSuccess(authority.list(lease))

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.CrossVaultRejected,
            authority.rebaseAfterProcessOwnedWrite(databaseId = 10L, entries = entries),
        )
    }

    @Test
    fun `wrong explicit material and incomplete combinations are invalid credentials`() {
        val authority = ActiveVaultAccessAuthority()
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val keyOnlyPath = Kdx04.writeFixture(temporaryFolder, "keyfile-only.kdbx")
        val combinedPath = Kdx04.writeFixture(temporaryFolder, "combined.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val wrongKeyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-wrong-keyfile.xml")

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    1L,
                    passwordPath,
                    ActiveVaultCredential.Password("wrong-password"),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    2L,
                    keyOnlyPath,
                    ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(wrongKeyPath)),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    3L,
                    keyOnlyPath,
                    ActiveVaultCredential.Password(""),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    4L,
                    combinedPath,
                    ActiveVaultCredential.Password(Kdx04.COMBINED),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    5L,
                    combinedPath,
                    ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    6L,
                    combinedPath,
                    ActiveVaultCredential.PasswordAndKeyFile(
                        Kdx04.COMBINED,
                        Kdx04.keyFile(wrongKeyPath),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `cancel missing source missing keyfile and corrupted source are distinguishable`() {
        val authority = ActiveVaultAccessAuthority()
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val combinedPath = Kdx04.writeFixture(temporaryFolder, "combined.kdbx")
        val corruptedPath = Kdx04.writeFixture(temporaryFolder, "corrupted.kdbx")
        val missingSource = temporaryFolder.root.toPath().resolve("missing.kdbx")

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.Cancelled,
            authority.open(
                Kdx04.request(1L, passwordPath, ActiveVaultCredential.Cancelled),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.SourceUnavailable,
            authority.open(
                Kdx04.request(2L, missingSource, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.CredentialSourceUnavailable,
            authority.open(
                Kdx04.request(
                    3L,
                    combinedPath,
                    ActiveVaultCredential.KeyFileOnly(Kdx04.missingKeyFile()),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.CorruptedSource,
            authority.open(
                Kdx04.request(4L, corruptedPath, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
    }

    @Test
    fun `a failed open publishes nothing and revokes the previous session`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        Kdx04.assertSuccess(authority.list(lease))

        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    10L,
                    passwordPath,
                    ActiveVaultCredential.Password("wrong-password"),
                ),
            ),
        )

        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.search(lease, "ALPHA"),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, Kdx04.caller()),
        )

        val reopened = openPassword(authority)
        val reopenedLease = Kdx04.assertGranted(
            authority.requestMainLease(reopened, Kdx04.caller()),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            Kdx04.assertSuccess(authority.list(reopenedLease)).map { it.title },
        )
    }

    @Test
    fun `legacy credential decoys never become authorization evidence`() {
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val wrongKeyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-wrong-keyfile.xml")
        val decoy = Kdx04LegacyDecoyProbe(
            encryptedPassword = Kdx04.PASSWORD,
            internalKeyFilePath = keyPath,
            pendingTransition = "decoy-pending-transition",
            deviceCompatibleKey = "decoy-device-compatible-key",
        ).apply {
            defaultUnlockAllowed = true
            developerBypassEnabled = true
        }
        val authority = ActiveVaultAccessAuthority()

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    1L,
                    passwordPath,
                    ActiveVaultCredential.Password("wrong-password"),
                ),
            ),
        )
        Kdx04.assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                Kdx04.request(
                    2L,
                    passwordPath,
                    ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(wrongKeyPath)),
                ),
            ),
        )
        assertEquals(0, decoy.readCount)
        assertEquals(0, decoy.defaultUnlockCalls)
        assertEquals(Kdx04.PASSWORD, decoy.encryptedPassword)
        assertEquals(keyPath, decoy.internalKeyFilePath)
        assertEquals("decoy-pending-transition", decoy.pendingTransition)
        assertEquals("decoy-device-compatible-key", decoy.deviceCompatibleKey)

        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    3L,
                    passwordPath,
                    ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        Kdx04.assertSuccess(authority.list(lease))
        assertEquals(0, decoy.readCount)
        assertEquals(0, decoy.defaultUnlockCalls)
        assertTrue(decoy.defaultUnlockAllowed)
        assertTrue(decoy.developerBypassEnabled)
    }

    @Test
    fun `main and scoped request leases are distinct authorizations`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)

        val mainLease = Kdx04.assertGranted(
            authority.requestMainLease(session, Kdx04.caller()),
        )
        assertEquals(ActiveVaultLeaseKind.MAIN, mainLease.kind)
        assertNull(mainLease.requestId)
        assertEquals(ActiveVaultPurpose.HOME, mainLease.purpose)
        Kdx04.assertSuccess(authority.list(mainLease))

        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.InvalidRequest,
            authority.requestScopedLease(
                session,
                requestId = "request-home",
                purpose = ActiveVaultPurpose.HOME,
                caller = Kdx04.caller(),
            ),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.InvalidRequest,
            authority.requestScopedLease(
                session,
                requestId = " ",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller(),
            ),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.InvalidRequest,
            authority.requestMainLease(session, Kdx04.caller(callerId = " ")),
        )

        val scopedLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-1",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        assertEquals(ActiveVaultLeaseKind.SCOPED_REQUEST, scopedLease.kind)
        assertEquals("request-1", scopedLease.requestId)
        assertEquals(ActiveVaultPurpose.AUTOFILL, scopedLease.purpose)
        Kdx04.assertSuccess(authority.list(scopedLease))

        Kdx04.assertEndFailure(
            ActiveVaultFailure.InvalidRequest,
            authority.completeRequest(mainLease),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.SourceChanged,
            authority.requestScopedLease(
                session,
                requestId = "request-stale",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                expectedRevision = "revision-from-another-writer",
            ),
        )
    }

    @Test
    fun `completed and cancelled requests stay terminal and request ids cannot be reused`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)

        val completed = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-complete",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertSuccess(authority.list(completed))
        Kdx04.assertEnded(authority.completeRequest(completed))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCompleted,
            authority.list(completed),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCompleted,
            authority.detail(completed, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                session,
                requestId = "request-complete",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )

        val cancelled = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-cancel",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
            ),
        )
        Kdx04.assertEnded(authority.cancelRequest(cancelled))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCancelled,
            authority.list(cancelled),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCancelled,
            authority.search(cancelled, "ALPHA"),
        )
    }

    @Test
    fun `lease and session expiry are reported separately from lock`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 5_000L,
        )
        val session = openPassword(authority)
        val lease = Kdx04.assertGranted(
            authority.requestMainLease(
                session = session,
                caller = Kdx04.caller(),
                ttlMillis = 1_000L,
            ),
        )

        now += 1_001L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Expired,
            authority.search(lease, "ALPHA"),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Expired,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )

        now = 6_001L
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Expired,
            authority.requestMainLease(session, Kdx04.caller()),
        )
        authority.lock()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
    }

    @Test
    fun `external source revision changes invalidate reads and new leases`() {
        var revision = "revision-1"
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 1L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = { revision },
                ),
            ),
        )
        assertEquals("revision-1", session.sourceRevision)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        Kdx04.assertSuccess(authority.list(lease))

        revision = "revision-2"
        Kdx04.assertReadFailure(ActiveVaultFailure.SourceChanged, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.SourceChanged,
            authority.search(lease, "ALPHA"),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.SourceChanged,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.SourceChanged,
            authority.requestMainLease(session, Kdx04.caller()),
        )
    }

    @Test
    fun `a source change during open publishes no session`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        var probes = 0
        val probe = {
            probes += 1
            if (probes == 1) "revision-1" else "revision-2"
        }

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.SourceChanged,
            authority.open(
                Kdx04.request(
                    databaseId = 1L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = probe,
                ),
            ),
        )
    }

    @Test
    fun `lock increments generation and rejects old sessions and leases`() {
        val authority = ActiveVaultAccessAuthority()
        val first = openPassword(authority)
        val firstLease = Kdx04.assertGranted(
            authority.requestMainLease(first, Kdx04.caller()),
        )
        Kdx04.assertSuccess(authority.list(firstLease))

        authority.lock()

        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(firstLease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.search(firstLease, "ALPHA"),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(firstLease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(first, Kdx04.caller()),
        )

        val second = openPassword(authority)
        assertNotEquals(first.lockGeneration, second.lockGeneration)
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(first, Kdx04.caller()),
        )
        Kdx04.assertGranted(authority.requestMainLease(second, Kdx04.caller()))
    }

    @Test
    fun `main task removal and process restart reject the old generation`() {
        val afterTaskRemoval = ActiveVaultAccessAuthority()
        val taskSession = openPassword(afterTaskRemoval)
        val taskLease = Kdx04.assertGranted(
            afterTaskRemoval.requestMainLease(taskSession, Kdx04.caller()),
        )
        afterTaskRemoval.onMainTaskRemoved()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, afterTaskRemoval.list(taskLease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            afterTaskRemoval.search(taskLease, "ALPHA"),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            afterTaskRemoval.requestMainLease(taskSession, Kdx04.caller()),
        )

        val afterRestart = ActiveVaultAccessAuthority()
        val restartSession = openPassword(afterRestart)
        val restartLease = Kdx04.assertGranted(
            afterRestart.requestMainLease(restartSession, Kdx04.caller()),
        )
        afterRestart.onProcessRestart()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, afterRestart.list(restartLease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            afterRestart.detail(restartLease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            afterRestart.requestMainLease(restartSession, Kdx04.caller()),
        )
    }

    @Test
    fun `opening another vault revokes the old session and never mixes libraries`() {
        val authority = ActiveVaultAccessAuthority()
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val otherPath = Kdx04.writeFixture(temporaryFolder, "other-registered.kdbx")

        val firstSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 21L,
                    path = passwordPath,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
        val firstLease = Kdx04.assertGranted(
            authority.requestMainLease(firstSession, Kdx04.caller()),
        )

        val secondSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 22L,
                    path = otherPath,
                    credential = ActiveVaultCredential.Password(Kdx04.OTHER),
                ),
            ),
        )
        val secondLease = Kdx04.assertGranted(
            authority.requestMainLease(secondSession, Kdx04.caller()),
        )

        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(firstLease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(firstLease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(firstSession, Kdx04.caller()),
        )

        val entries = Kdx04.assertSuccess(authority.list(secondLease))
        assertEquals(listOf("KDX02_OTHER_DB_ENTRY"), entries.map { it.title })
        assertTrue(entries.all { it.databaseId == 22L })
        assertTrue(Kdx04.assertSuccess(authority.search(secondLease, "KDX02_ACTIVE")).isEmpty())
    }

    @Test
    fun `late open and read results are rejected after lock`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")

        Kdx04.assertOpenFailure(
            ActiveVaultFailure.Locked,
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ) {
                authority.lock()
            },
        )

        val session = openPassword(authority)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.list(lease) { authority.lock() },
        )

        val afterReopen = openPassword(authority)
        val afterReopenLease = Kdx04.assertGranted(
            authority.requestMainLease(afterReopen, Kdx04.caller()),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.search(afterReopenLease, "ALPHA") { authority.lock() },
        )
    }

    @Test
    fun `late read results are rejected when the source changes before publication`() {
        var revision = "revision-1"
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 1L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = { revision },
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        Kdx04.assertReadFailure(
            ActiveVaultFailure.SourceChanged,
            authority.list(lease) { revision = "revision-2" },
        )
        Kdx04.assertReadFailure(ActiveVaultFailure.SourceChanged, authority.list(lease))
    }

    @Test
    fun `forged vault purpose caller and generation bindings are rejected`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority, databaseId = 31L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        Kdx04.assertReadFailure(
            ActiveVaultFailure.CrossVaultRejected,
            authority.list(lease.copy(databaseId = 999L)),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.CrossVaultRejected,
            authority.list(lease.copy(sourceId = "another-source")),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPurpose,
            authority.list(lease.copy(purpose = ActiveVaultPurpose.ATTACHMENT)),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.CallerRejected,
            authority.list(lease.copy(caller = Kdx04.caller("ime", "takagi.ru.monica.ime"))),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.list(lease.copy(lockGeneration = lease.lockGeneration + 1L)),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.list(lease.copy(sessionId = "another-session")),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.UnknownLease,
            authority.list(lease.copy(leaseId = "another-lease")),
        )
    }

    @Test
    fun `read only vaults permit reads and reject every mutation`() {
        val authority = ActiveVaultAccessAuthority()
        val keyOnlyPath = Kdx04.writeFixture(temporaryFolder, "keyfile-only.kdbx")
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val before = Kdx04.sha256(keyOnlyPath)

        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 41L,
                    path = keyOnlyPath,
                    credential = ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                    readOnly = true,
                ),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            Kdx04.assertSuccess(authority.list(lease)).map { it.title },
        )
        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            Kdx04.assertSuccess(authority.search(lease, "KEYONLY")).map { it.title },
        )
        assertEquals(
            "KDX02_KEYONLY_USER",
            Kdx04.assertSuccess(
                authority.detail(lease, Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ).userName,
        )

        listOf(
            ActiveVaultMutation.Add("blocked"),
            ActiveVaultMutation.Update(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Delete(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Import("blocked-import"),
            ActiveVaultMutation.Autosave(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
        ).forEach { mutation ->
            Kdx04.assertWriteFailure(
                ActiveVaultFailure.ReadOnly,
                authority.write(lease, mutation),
            )
        }
        assertEquals(before, Kdx04.sha256(keyOnlyPath))
    }

    @Test
    fun `writable vaults do not fake a commit in this checkpoint`() {
        val authority = ActiveVaultAccessAuthority()
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val before = Kdx04.sha256(path)
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(51L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        Kdx04.assertWriteFailure(
            ActiveVaultFailure.WriteUnavailable,
            authority.write(lease, ActiveVaultMutation.Add("not-yet-implemented")),
        )
        assertEquals(before, Kdx04.sha256(path))
    }

    @Test
    fun `reads do not write decrypted markers or modify fixtures`() {
        val names = listOf(
            "password.kdbx",
            "keyfile-only.kdbx",
            "combined.kdbx",
            "other-registered.kdbx",
            "kdx02-keyfile.xml",
        )
        val paths = names.associateWith { name -> Kdx04.writeFixture(temporaryFolder, name) }
        val decoyPath = temporaryFolder.root.toPath().resolve("decoy.txt")
        Files.write(decoyPath, "KDX04_DECOY_ONLY fictional decoy".toByteArray())
        val before = Kdx04.filesUnder(temporaryFolder.root.toPath())
            .associateWith { path -> Kdx04.sha256(path) }

        val authority = ActiveVaultAccessAuthority()
        val passwordSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    61L,
                    paths.getValue("password.kdbx"),
                    ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
        val passwordLease = Kdx04.assertGranted(
            authority.requestMainLease(passwordSession, Kdx04.caller()),
        )
        Kdx04.assertSuccess(authority.list(passwordLease))
        Kdx04.assertSuccess(authority.search(passwordLease, "ACTIVE"))
        Kdx04.assertSuccess(
            authority.detail(passwordLease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )

        val keyOnlySession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    62L,
                    paths.getValue("keyfile-only.kdbx"),
                    ActiveVaultCredential.KeyFileOnly(
                        Kdx04.keyFile(paths.getValue("kdx02-keyfile.xml")),
                    ),
                ),
            ),
        )
        Kdx04.assertSuccess(
            authority.list(
                Kdx04.assertGranted(
                    authority.requestMainLease(keyOnlySession, Kdx04.caller()),
                ),
            ),
        )

        val combinedSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    63L,
                    paths.getValue("combined.kdbx"),
                    ActiveVaultCredential.PasswordAndKeyFile(
                        Kdx04.COMBINED,
                        Kdx04.keyFile(paths.getValue("kdx02-keyfile.xml")),
                    ),
                ),
            ),
        )
        Kdx04.assertSuccess(
            authority.list(
                Kdx04.assertGranted(
                    authority.requestMainLease(combinedSession, Kdx04.caller()),
                ),
            ),
        )

        val after = Kdx04.filesUnder(temporaryFolder.root.toPath())
            .associateWith { path -> Kdx04.sha256(path) }
        assertEquals(before, after)

        val markers = listOf(
            "KDX02_ACTIVE_ALPHA",
            "KDX02_ACTIVE_BETA",
            "KDX02_KEYONLY_ENTRY",
            "KDX02_COMBINED_ENTRY",
            "KDX02_OTHER_DB_ENTRY",
        )
        val leaked = after.keys.filter { path ->
            val bytes = Files.readAllBytes(path)
            markers.any { marker -> Kdx04.containsAscii(bytes, marker) }
        }
        assertTrue("plaintext markers leaked into: $leaked", leaked.isEmpty())
        assertTrue(
            Kdx04.containsAscii(Files.readAllBytes(decoyPath), "KDX04_DECOY_ONLY"),
        )
    }

    @Test
    fun `panel scoped IME leases cannot read another panel`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)

        val authenticatorLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-otp",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.AUTHENTICATORS,
            ),
        )
        assertEquals(ActiveVaultPanel.AUTHENTICATORS, authenticatorLease.panel)
        Kdx04.assertSuccess(
            authority.panelList(
                authenticatorLease,
                ActiveVaultPanel.AUTHENTICATORS,
                "",
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelList(authenticatorLease, ActiveVaultPanel.DOCUMENTS, ""),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.list(authenticatorLease),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelOtp(
                authenticatorLease,
                ActiveVaultPanel.DOCUMENTS,
                "otp:missing",
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.OtpUnavailable,
            authority.panelOtp(
                authenticatorLease,
                ActiveVaultPanel.AUTHENTICATORS,
                "otp:missing",
            ),
        )
        assertTrue(Kdx04.assertSuccess(authority.leaseStatus(authenticatorLease)) > 0L)

        val documentLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-doc",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.DOCUMENTS,
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelFields(
                documentLease,
                ActiveVaultPanel.AUTHENTICATORS,
                "doc:missing",
                listOf("Card Number"),
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.EntryNotFound,
            authority.panelFields(
                documentLease,
                ActiveVaultPanel.DOCUMENTS,
                "doc:missing",
                listOf("Card Number"),
            ),
        )
    }

    private fun openPassword(
        authority: ActiveVaultAccessAuthority,
        databaseId: Long = 10L,
    ): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = databaseId,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
    }
}
