package takagi.ru.monica.keepass.kdx18c

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultVerificationResult
import takagi.ru.monica.keepass.kdx04.Kdx04

/**
 * Behavior of re-proving a live KDBX credential for one scoped request.
 *
 * These tests assert that verification never becomes a second session: the
 * original session, its leases and its revision binding stay authoritative,
 * and every lock/switch/revision race fails closed.
 */
class ActiveVaultCredentialVerificationTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun authority(): ActiveVaultAccessAuthority = ActiveVaultAccessAuthority()

    private fun verify(
        authority: ActiveVaultAccessAuthority,
        session: ActiveVaultSession,
        credential: ActiveVaultCredential,
    ): ActiveVaultVerificationResult = authority.verifyCredential(session, credential)

    private fun failureOf(result: ActiveVaultVerificationResult): ActiveVaultFailure =
        (result as ActiveVaultVerificationResult.Failed).failure

    @Test
    fun correctCredentialVerifiesWithoutReplacingSessionOrLease() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session = session,
                requestId = "kdx18c-request",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller(),
                ttlMillis = 60_000L,
            ),
        )

        val verified = verify(
            authority,
            session,
            ActiveVaultCredential.Password(Kdx04.PASSWORD),
        )

        assertTrue(verified is ActiveVaultVerificationResult.Verified)
        assertEquals(
            session.sessionId,
            (verified as ActiveVaultVerificationResult.Verified).session.sessionId,
        )
        assertTrue(authority.hasLiveSession())
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            Kdx04.assertSuccess(authority.list(lease)).map { it.title },
        )
    }

    @Test
    fun wrongCredentialFailsWithoutRevokingTheSessionOrLease() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session = session,
                requestId = "kdx18c-wrong",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller(),
                ttlMillis = 60_000L,
            ),
        )

        assertEquals(
            ActiveVaultFailure.InvalidCredential,
            failureOf(verify(authority, session, ActiveVaultCredential.Password("wrong-password"))),
        )
        assertTrue(authority.hasLiveSession())
        assertEquals(2, Kdx04.assertSuccess(authority.list(lease)).size)
    }

    @Test
    fun verificationCanBeRepeatedForTheSameLiveSession() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )

        repeat(3) {
            assertTrue(
                verify(authority, session, ActiveVaultCredential.Password(Kdx04.PASSWORD))
                    is ActiveVaultVerificationResult.Verified
            )
        }
        assertTrue(authority.hasLiveSession())
    }

    @Test
    fun keyFileOnlyAndCombinedCredentialsVerify() {
        val authority = authority()
        val keyPath = Kdx04.writeFixture(folder, "kdx02-keyfile.xml")
        val wrongKeyPath = Kdx04.writeFixture(folder, "kdx02-wrong-keyfile.xml")
        val keyOnlyPath = Kdx04.writeFixture(folder, "keyfile-only.kdbx")
        val combinedPath = Kdx04.writeFixture(folder, "combined.kdbx")

        val keyOnlySession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 2L,
                    path = keyOnlyPath,
                    credential = ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                ),
            ),
        )
        assertTrue(
            verify(
                authority,
                keyOnlySession,
                ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
            ) is ActiveVaultVerificationResult.Verified
        )
        assertEquals(
            ActiveVaultFailure.InvalidCredential,
            failureOf(
                verify(
                    authority,
                    keyOnlySession,
                    ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(wrongKeyPath)),
                )
            ),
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
        assertTrue(
            verify(
                authority,
                combinedSession,
                ActiveVaultCredential.PasswordAndKeyFile(
                    password = Kdx04.COMBINED,
                    keyFile = Kdx04.keyFile(keyPath),
                ),
            ) is ActiveVaultVerificationResult.Verified
        )
        assertEquals(
            ActiveVaultFailure.InvalidCredential,
            failureOf(
                verify(
                    authority,
                    combinedSession,
                    ActiveVaultCredential.Password(Kdx04.COMBINED),
                )
            ),
        )
    }

    @Test
    fun cancelledCredentialNeverVerifies() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )

        assertEquals(
            ActiveVaultFailure.Cancelled,
            failureOf(verify(authority, session, ActiveVaultCredential.Cancelled)),
        )
        assertTrue(authority.hasLiveSession())
    }

    @Test
    fun sourceRevisionChangeFailsBeforeDecodingStaleContent() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val revision = AtomicBoolean(false)
        val source = ActiveVaultSource(
            databaseId = 1L,
            sourceId = "kdx18c-revision",
            bytesReader = { Files.readAllBytes(path) },
            revisionProbe = { if (revision.get()) "rev-2" else "rev-1" },
        )
        val session = Kdx04.assertOpened(
            authority.open(
                takagi.ru.monica.keepass.ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                )
            ),
        )

        revision.set(true)

        assertEquals(
            ActiveVaultFailure.SourceChanged,
            failureOf(verify(authority, session, ActiveVaultCredential.Password(Kdx04.PASSWORD))),
        )
    }

    @Test
    fun lockDuringDecodeRejectsTheLateVerification() {
        val authority = authority()
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val blockReads = AtomicBoolean(false)
        val readEntered = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val source = ActiveVaultSource(
            databaseId = 1L,
            sourceId = "kdx18c-blocking",
            bytesReader = {
                if (blockReads.get()) {
                    readEntered.countDown()
                    check(releaseRead.await(10, TimeUnit.SECONDS))
                }
                Files.readAllBytes(path)
            },
            revisionProbe = { "rev-1" },
        )
        val session = Kdx04.assertOpened(
            authority.open(
                takagi.ru.monica.keepass.ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                )
            ),
        )
        blockReads.set(true)

        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val pending = executor.submit<ActiveVaultVerificationResult> {
                verify(authority, session, ActiveVaultCredential.Password(Kdx04.PASSWORD))
            }
            assertTrue(readEntered.await(10, TimeUnit.SECONDS))
            authority.lock()
            releaseRead.countDown()

            assertEquals(
                ActiveVaultFailure.Locked,
                failureOf(pending.get(10, TimeUnit.SECONDS)),
            )
            assertTrue(!authority.hasLiveSession())
        } finally {
            releaseRead.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun switchInvalidatesTheOldSessionAndOnlyTheNewSessionVerifies() {
        val authority = authority()
        val firstPath = Kdx04.writeFixture(folder, "password.kdbx")
        val secondPath = Kdx04.writeFixture(folder, "keyfile-only.kdbx")
        val keyPath = Kdx04.writeFixture(folder, "kdx02-keyfile.xml")

        val first = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, firstPath, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val second = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 2L,
                    path = secondPath,
                    credential = ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                ),
            ),
        )

        assertEquals(
            ActiveVaultFailure.Locked,
            failureOf(verify(authority, first, ActiveVaultCredential.Password(Kdx04.PASSWORD))),
        )
        assertTrue(
            verify(
                authority,
                second,
                ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
            ) is ActiveVaultVerificationResult.Verified
        )
    }

    @Test
    fun expiredSessionCannotVerify() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 5_000L,
            backgroundTimeoutMillis = 5_000L,
        )
        val path = Kdx04.writeFixture(folder, "password.kdbx")
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(1L, path, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        now += 5_001L

        assertEquals(
            ActiveVaultFailure.Expired,
            failureOf(verify(authority, session, ActiveVaultCredential.Password(Kdx04.PASSWORD))),
        )
    }
}
