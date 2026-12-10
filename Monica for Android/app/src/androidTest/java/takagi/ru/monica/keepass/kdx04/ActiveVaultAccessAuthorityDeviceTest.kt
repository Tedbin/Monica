package takagi.ru.monica.keepass.kdx04

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultKeyFile
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseKind
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultMutation
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWriteResult

/**
 * Device verification in the instrumentation process with real Android file IO.
 *
 * Independent-process revocation and process death remain KDX-04-B scope and
 * are marked 待验证 in the checkpoint document; this test does not claim them.
 */
@RunWith(AndroidJUnit4::class)
class ActiveVaultAccessAuthorityDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var workDir: File

    @Before
    fun setUp() {
        workDir = File(context.cacheDir, "kdx04-device-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun explicitCompositeCredentialsOpenAndRead() {
        val authority = ActiveVaultAccessAuthority()
        val passwordFile = copyFixture("password.kdbx")
        val keyFile = copyFixture("kdx02-keyfile.xml")
        val keyOnlyFile = copyFixture("keyfile-only.kdbx")
        val combinedFile = copyFixture("combined.kdbx")

        val passwordSession = assertOpened(
            authority.open(
                request(1L, passwordFile, ActiveVaultCredential.Password(PASSWORD)),
            ),
        )
        val passwordLease = assertGranted(
            authority.requestMainLease(passwordSession, caller()),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            assertSuccess(authority.list(passwordLease)).map { it.title },
        )
        assertEquals(
            "KDX02_ACTIVE_USER_ALPHA",
            assertSuccess(
                authority.detail(passwordLease, entryUuid("KDX02_ACTIVE_ALPHA")),
            ).userName,
        )

        val keyOnlySession = assertOpened(
            authority.open(
                request(
                    2L,
                    keyOnlyFile,
                    ActiveVaultCredential.KeyFileOnly(keyFileSource(keyFile)),
                ),
            ),
        )
        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            assertSuccess(
                authority.list(
                    assertGranted(authority.requestMainLease(keyOnlySession, caller())),
                ),
            ).map { it.title },
        )

        val combinedSession = assertOpened(
            authority.open(
                request(
                    3L,
                    combinedFile,
                    ActiveVaultCredential.PasswordAndKeyFile(
                        COMBINED,
                        keyFileSource(keyFile),
                    ),
                ),
            ),
        )
        assertEquals(
            listOf("KDX02_COMBINED_ENTRY"),
            assertSuccess(
                authority.list(
                    assertGranted(authority.requestMainLease(combinedSession, caller())),
                ),
            ).map { it.title },
        )
    }

    @Test
    fun wrongCredentialsDoNotPublishAndFailuresStayDistinguishable() {
        val authority = ActiveVaultAccessAuthority()
        val passwordFile = copyFixture("password.kdbx")
        val combinedFile = copyFixture("combined.kdbx")
        val corruptedFile = copyFixture("corrupted.kdbx")

        assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                request(11L, passwordFile, ActiveVaultCredential.Password("wrong-password")),
            ),
        )
        assertOpenFailure(
            ActiveVaultFailure.InvalidCredential,
            authority.open(
                request(
                    12L,
                    combinedFile,
                    ActiveVaultCredential.Password(COMBINED),
                ),
            ),
        )
        assertOpenFailure(
            ActiveVaultFailure.CredentialSourceUnavailable,
            authority.open(
                request(
                    13L,
                    combinedFile,
                    ActiveVaultCredential.KeyFileOnly(ActiveVaultKeyFile { null }),
                ),
            ),
        )
        assertOpenFailure(
            ActiveVaultFailure.SourceUnavailable,
            authority.open(
                request(
                    14L,
                    File(workDir, "missing.kdbx"),
                    ActiveVaultCredential.Password(PASSWORD),
                ),
            ),
        )
        assertOpenFailure(
            ActiveVaultFailure.CorruptedSource,
            authority.open(
                request(15L, corruptedFile, ActiveVaultCredential.Password(PASSWORD)),
            ),
        )

        val session = assertOpened(
            authority.open(
                request(16L, passwordFile, ActiveVaultCredential.Password(PASSWORD)),
            ),
        )
        assertGranted(authority.requestMainLease(session, caller()))
    }

    @Test
    fun lockRejectsOldSessionLeaseAndLateRead() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)
        val lease = assertGranted(authority.requestMainLease(session, caller()))
        assertSuccess(authority.list(lease))

        val lateAuthority = ActiveVaultAccessAuthority()
        val lateSession = openPassword(lateAuthority)
        val lateLease = assertGranted(
            lateAuthority.requestMainLease(lateSession, caller()),
        )
        assertReadFailure(
            ActiveVaultFailure.Locked,
            lateAuthority.list(lateLease) { lateAuthority.lock() },
        )

        authority.lock()
        assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, caller()),
        )

        val reopened = openPassword(authority)
        assertNotEquals(session.lockGeneration, reopened.lockGeneration)
        assertGranted(authority.requestMainLease(reopened, caller()))
    }

    @Test
    fun scopedRequestsAreIsolatedAndTerminal() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)

        val mainLease = assertGranted(authority.requestMainLease(session, caller()))
        assertNull(mainLease.requestId)
        assertEquals(ActiveVaultLeaseKind.MAIN, mainLease.kind)

        assertLeaseFailure(
            ActiveVaultFailure.InvalidRequest,
            authority.requestScopedLease(
                session,
                requestId = "request-home",
                purpose = ActiveVaultPurpose.HOME,
                caller = caller(),
            ),
        )

        val completed = assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-complete",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = caller("autofill"),
            ),
        )
        assertEquals(ActiveVaultLeaseKind.SCOPED_REQUEST, completed.kind)
        assertSuccess(authority.list(completed))
        assertEquals(
            takagi.ru.monica.keepass.ActiveVaultRequestEndResult.Ended,
            authority.completeRequest(completed),
        )
        assertReadFailure(ActiveVaultFailure.RequestCompleted, authority.list(completed))
        assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                session,
                requestId = "request-complete",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = caller("autofill"),
            ),
        )

        val cancelled = assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-cancel",
                purpose = ActiveVaultPurpose.IME,
                caller = caller("ime"),
            ),
        )
        assertEquals(
            takagi.ru.monica.keepass.ActiveVaultRequestEndResult.Ended,
            authority.cancelRequest(cancelled),
        )
        assertReadFailure(ActiveVaultFailure.RequestCancelled, authority.list(cancelled))
    }

    @Test
    fun sourceRevisionChangeAndVaultSwitchRejectOldLeases() {
        var revision = "device-revision-1"
        val authority = ActiveVaultAccessAuthority()
        val passwordFile = copyFixture("password.kdbx")
        val otherFile = copyFixture("other-registered.kdbx")

        val session = assertOpened(
            authority.open(
                request(
                    databaseId = 21L,
                    file = passwordFile,
                    credential = ActiveVaultCredential.Password(PASSWORD),
                    revisionProbe = { revision },
                ),
            ),
        )
        val lease = assertGranted(authority.requestMainLease(session, caller()))
        assertSuccess(authority.list(lease))

        revision = "device-revision-2"
        assertReadFailure(ActiveVaultFailure.SourceChanged, authority.list(lease))
        assertLeaseFailure(
            ActiveVaultFailure.SourceChanged,
            authority.requestMainLease(session, caller()),
        )

        val otherSession = assertOpened(
            authority.open(
                request(
                    databaseId = 22L,
                    file = otherFile,
                    credential = ActiveVaultCredential.Password(OTHER),
                ),
            ),
        )
        val otherLease = assertGranted(
            authority.requestMainLease(otherSession, caller()),
        )
        assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        assertEquals(
            listOf("KDX02_OTHER_DB_ENTRY"),
            assertSuccess(authority.list(otherLease)).map { it.title },
        )
        assertTrue(assertSuccess(authority.search(otherLease, "KDX02_ACTIVE")).isEmpty())
    }

    @Test
    fun readOnlyRejectsMutationsAndWritableDoesNotFakeCommit() {
        val authority = ActiveVaultAccessAuthority()
        val keyOnlyFile = copyFixture("keyfile-only.kdbx")
        val keyFile = copyFixture("kdx02-keyfile.xml")
        val keyOnlyBefore = sha256(keyOnlyFile)

        val readOnlySession = assertOpened(
            authority.open(
                request(
                    databaseId = 41L,
                    file = keyOnlyFile,
                    credential = ActiveVaultCredential.KeyFileOnly(keyFileSource(keyFile)),
                    readOnly = true,
                ),
            ),
        )
        val readOnlyLease = assertGranted(
            authority.requestMainLease(readOnlySession, caller()),
        )
        assertSuccess(authority.list(readOnlyLease))
        listOf(
            ActiveVaultMutation.Add("blocked"),
            ActiveVaultMutation.Update(entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Delete(entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Import("blocked-import"),
            ActiveVaultMutation.Autosave(entryUuid("KDX02_KEYONLY_ENTRY")),
        ).forEach { mutation ->
            assertWriteFailure(
                ActiveVaultFailure.ReadOnly,
                authority.write(readOnlyLease, mutation),
            )
        }
        assertEquals(keyOnlyBefore, sha256(keyOnlyFile))

        val writableFile = copyFixture("password.kdbx")
        val writableBefore = sha256(writableFile)
        val writableSession = assertOpened(
            authority.open(
                request(42L, writableFile, ActiveVaultCredential.Password(PASSWORD)),
            ),
        )
        val writableLease = assertGranted(
            authority.requestMainLease(writableSession, caller()),
        )
        assertWriteFailure(
            ActiveVaultFailure.WriteUnavailable,
            authority.write(writableLease, ActiveVaultMutation.Add("not-implemented")),
        )
        assertEquals(writableBefore, sha256(writableFile))
    }

    @Test
    fun readsLeaveFixtureFilesEncryptedAndUnmodified() {
        val files = listOf(
            "password.kdbx",
            "keyfile-only.kdbx",
            "combined.kdbx",
            "other-registered.kdbx",
            "kdx02-keyfile.xml",
        ).associateWith { name -> copyFixture(name) }
        val before = files.values.associateWith { file -> sha256(file) }

        val authority = ActiveVaultAccessAuthority()
        val session = assertOpened(
            authority.open(
                request(
                    51L,
                    files.getValue("password.kdbx"),
                    ActiveVaultCredential.Password(PASSWORD),
                ),
            ),
        )
        val lease = assertGranted(authority.requestMainLease(session, caller()))
        assertSuccess(authority.list(lease))
        assertSuccess(authority.search(lease, "ACTIVE"))
        assertSuccess(
            authority.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )

        val after = files.values.associateWith { file -> sha256(file) }
        assertEquals(before, after)
        assertEquals(
            files.values.map { it.name }.sorted(),
            workDir.listFiles().orEmpty().map { it.name }.sorted(),
        )

        val markers = listOf(
            "KDX02_ACTIVE_ALPHA",
            "KDX02_ACTIVE_BETA",
            "KDX02_KEYONLY_ENTRY",
            "KDX02_COMBINED_ENTRY",
            "KDX02_OTHER_DB_ENTRY",
        )
        val leaked = files.values.filter { file ->
            val bytes = file.readBytes()
            markers.any { marker -> containsAscii(bytes, marker) }
        }
        assertTrue("plaintext markers leaked into: $leaked", leaked.isEmpty())
    }

    private fun openPassword(authority: ActiveVaultAccessAuthority): ActiveVaultSession {
        val file = copyFixture("password.kdbx")
        return assertOpened(
            authority.open(
                request(10L, file, ActiveVaultCredential.Password(PASSWORD)),
            ),
        )
    }

    private fun copyFixture(name: String): File {
        val target = File(workDir, name)
        instrumentation.context.assets.open("kdx04/$name").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private fun request(
        databaseId: Long,
        file: File,
        credential: ActiveVaultCredential,
        readOnly: Boolean = false,
        revisionProbe: (() -> String?)? = null,
    ): ActiveVaultOpenRequest = ActiveVaultOpenRequest(
        source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = file.name,
            readOnly = readOnly,
            bytesReader = { readBytesOrNull(file) },
            revisionProbe = revisionProbe,
        ),
        credential = credential,
    )

    private fun keyFileSource(file: File): ActiveVaultKeyFile =
        ActiveVaultKeyFile { readBytesOrNull(file) }

    private fun readBytesOrNull(file: File): ByteArray? =
        try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }

    private fun caller(callerId: String = "home"): ActiveVaultCaller =
        ActiveVaultCaller(callerId, "takagi.ru.monica")

    private fun entryUuid(title: String): String =
        UUID.nameUUIDFromBytes("kdx02:$title".toByteArray()).toString()

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun containsAscii(bytes: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        return (0..bytes.size - needle.size).any { start ->
            needle.indices.all { offset -> bytes[start + offset] == needle[offset] }
        }
    }

    private fun assertOpened(result: ActiveVaultOpenResult): ActiveVaultSession =
        when (result) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }

    private fun assertOpenFailure(expected: ActiveVaultFailure, result: ActiveVaultOpenResult) {
        when (result) {
            is ActiveVaultOpenResult.Opened -> error("Expected $expected, got opened session")
            is ActiveVaultOpenResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun assertGranted(result: ActiveVaultLeaseResult): ActiveVaultLease =
        when (result) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease success, got ${result.failure}")
        }

    private fun assertLeaseFailure(expected: ActiveVaultFailure, result: ActiveVaultLeaseResult) {
        when (result) {
            is ActiveVaultLeaseResult.Granted -> error("Expected $expected, got granted lease")
            is ActiveVaultLeaseResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun <T> assertSuccess(result: ActiveVaultReadResult<T>): T =
        when (result) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> error("Expected read success, got ${result.failure}")
        }

    private fun assertReadFailure(expected: ActiveVaultFailure, result: ActiveVaultReadResult<*>) {
        when (result) {
            is ActiveVaultReadResult.Success -> error("Expected $expected, got content")
            is ActiveVaultReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    private fun assertWriteFailure(expected: ActiveVaultFailure, result: ActiveVaultWriteResult) {
        when (result) {
            ActiveVaultWriteResult.Committed -> error("Expected $expected, got committed")
            is ActiveVaultWriteResult.Aborted -> assertEquals(expected, result.failure)
        }
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val COMBINED = "kdx02-combined-passphrase"
        const val OTHER = "kdx02-other-passphrase"
    }
}
