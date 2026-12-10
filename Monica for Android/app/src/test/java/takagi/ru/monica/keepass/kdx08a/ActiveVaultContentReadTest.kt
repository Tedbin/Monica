package takagi.ru.monica.keepass.kdx08a

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeContentSession
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultOtpCode
import takagi.ru.monica.keepass.ActiveVaultOtpProjection
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultContentReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun otpListAndSearchUseMetadataOnly() {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithHotpAndEmbeddedNote(folder))
        val reader = harness.reader
        val lease = harness.currentLease()
        val rows = Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.TOTP)

        val totp = rows.single { it.title == Kdx08aFixture.TOTP_TITLE }
        assertEquals(Kdx08aFixture.TOTP_USER, totp.subtitle)
        assertTrue(totp.otpAvailable)
        val rendered = rows.toString()
        assertFalse(rendered.contains(Kdx08aFixture.TOTP_SEED))
        assertFalse(rendered.contains(Kdx08aFixture.NOTE_BODY))
        assertFalse(rendered.contains("HmacOtp"))

        assertTrue(
            Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.TOTP, Kdx08aFixture.TOTP_USER)
                .any { it.title == Kdx08aFixture.TOTP_TITLE }
        )
        assertTrue(
            Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.TOTP, Kdx08aFixture.TOTP_SEED)
                .isEmpty()
        )
    }

    @Test
    fun noteListDoesNotExposeBodyAndSearchCannotMatchIt() {
        val harness = Kdx08aHarness(folder)
        val reader = harness.reader
        val lease = harness.currentLease()
        val rows = Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.NOTE)

        assertTrue(rows.any { it.title == Kdx08aFixture.NOTE_TITLE })
        assertFalse(rows.toString().contains(Kdx08aFixture.NOTE_BODY))
        assertTrue(
            Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.NOTE, Kdx08aFixture.NOTE_BODY)
                .isEmpty()
        )
        assertTrue(
            Kdx08aFixture.rows(
                reader,
                lease,
                ActiveVaultContentKind.NOTE,
                Kdx08aFixture.NOTE_TITLE,
            ).any { it.title == Kdx08aFixture.NOTE_TITLE }
        )
    }

    @Test
    fun noteDetailReturnsBodyOnlyOnExplicitRead() {
        val harness = Kdx08aHarness(folder)
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val handle = ActiveVaultPresentationIdentity.handleFor(Kdx08aFixture.key(Kdx08aFixture.NOTE_TITLE))

        val detail = session.detailView(handle)
        assertTrue(detail is ActiveVaultReadResult.Success)
        val entry = (detail as ActiveVaultReadResult.Success).value.entry
        assertEquals(Kdx08aFixture.NOTE_BODY, entry.notes)
        assertEquals(
            Kdx08aFixture.NOTE_BODY,
            takagi.ru.monica.keepass.ActiveVaultContentFields.noteBody(entry),
        )
    }

    @Test
    fun totpCodeIsGeneratedOnDemandAndHotpIsUnavailable() {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithHotpAndEmbeddedNote(folder))
        val reader = harness.reader
        val lease = harness.currentLease()

        val totpEntry = harness.entry(Kdx08aFixture.key(Kdx08aFixture.TOTP_TITLE))
        val code = ActiveVaultOtpProjection.resolve(totpEntry, nowSeconds = 1_700_000_000L)
        assertTrue(code is ActiveVaultOtpCode.Available)
        val available = code as ActiveVaultOtpCode.Available
        assertEquals(6, available.code.length)
        assertEquals(30, available.periodSeconds)
        assertFalse(available.code.contains(Kdx08aFixture.TOTP_SEED))

        val hotpEntry = harness.entry(Kdx08aFixture.key(Kdx08aFixture.HOTP_TITLE))
        assertEquals(
            ActiveVaultOtpCode.Hotp,
            ActiveVaultOtpProjection.resolve(hotpEntry, nowSeconds = 1_700_000_000L),
        )
        val hotpRow = Kdx08aFixture.rows(reader, lease, ActiveVaultContentKind.TOTP)
            .single { it.title == Kdx08aFixture.HOTP_TITLE }
        assertFalse(hotpRow.otpAvailable)
    }

    @Test
    fun passwordDetailCarriesEmbeddedNoteAsReadOnlyChild() {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithHotpAndEmbeddedNote(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val passwordKey = Kdx08aFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val detail = session.detailView(ActiveVaultPresentationIdentity.handleFor(passwordKey))
        assertTrue(detail is ActiveVaultReadResult.Success)
        val embedded = (detail as ActiveVaultReadResult.Success).value.embeddedNotes
        assertEquals(1, embedded.size)
        assertEquals(Kdx08aFixture.EMBEDDED_NOTE_BODY, embedded.single().body)
        assertTrue(embedded.single().uiKey.startsWith("$passwordKey#"))
        assertTrue(embedded.single().uiKey.contains("#"))
    }

    @Test
    fun legacyRoomHandlesAreRejected() {
        val harness = Kdx08aHarness(folder)
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())

        listOf(42L, 0L, -1L).forEach { handle ->
            val result = session.detailByHandle(handle)
            assertTrue(result is ActiveVaultReadResult.Failure)
            assertEquals(ActiveVaultFailure.EntryNotFound, (result as ActiveVaultReadResult.Failure).failure)
        }
    }

    @Test
    fun lockFailsClosedForListAndDetail() {
        val harness = Kdx08aHarness(folder)
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val handle = ActiveVaultPresentationIdentity.handleFor(Kdx08aFixture.key(Kdx08aFixture.NOTE_TITLE))

        harness.authority.lock()

        val rows = session.rows(ActiveVaultContentKind.NOTE)
        assertTrue(rows is ActiveVaultReadResult.Failure)
        assertTrue((rows as ActiveVaultReadResult.Failure).failure in setOf(
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.UnknownLease,
        ))
        val detail = session.detailView(handle)
        assertTrue(detail is ActiveVaultReadResult.Failure)
    }

    @Test
    fun sourceRevisionChangeFailsClosed() {
        val harness = Kdx08aHarness(folder)
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        Files.write(harness.file.toPath(), byteArrayOf(1, 2, 3), StandardOpenOption.APPEND)

        val rows = session.rows(ActiveVaultContentKind.NOTE)
        assertTrue(rows is ActiveVaultReadResult.Failure)
        assertEquals(ActiveVaultFailure.SourceChanged, (rows as ActiveVaultReadResult.Failure).failure)
        assertTrue(session.detailByHandle(-42L) is ActiveVaultReadResult.Failure)
    }

    @Test
    fun vaultSwitchInvalidatesTheOldSessionAndIdentity() = runBlocking {
        val fileA = Kdx08aFixture.writeActive(folder, "kdx08a-a.kdbx")
        val fileB = Kdx05aFixture.writeOther(folder, "kdx08a-b.kdbx")
        val authority = ActiveVaultAccessAuthority()
        val reader = ActiveVaultContentReader(authority)
        val leaseA = open(authority, fileA, Kdx08aFixture.DATABASE_ID, Kdx08aFixture.PASSWORD)
        val sessionA = Kdx08aFixture.session(reader, leaseA)
        val oldHandle = ActiveVaultPresentationIdentity.handleFor(Kdx08aFixture.key(Kdx08aFixture.NOTE_TITLE))

        val leaseB = open(
            authority,
            fileB,
            Kdx08aFixture.OTHER_DATABASE_ID,
            Kdx08aFixture.OTHER_PASSWORD,
        )

        val staleRows = sessionA.rows(ActiveVaultContentKind.NOTE)
        assertTrue(staleRows is ActiveVaultReadResult.Failure)
        assertTrue(sessionA.detailByHandle(oldHandle) is ActiveVaultReadResult.Failure)

        val sessionB = Kdx08aFixture.session(reader, leaseB)
        assertTrue(sessionB.rows(ActiveVaultContentKind.NOTE).let {
            it is ActiveVaultReadResult.Success && it.value.isEmpty()
        })
        assertTrue(
            sessionB.detailByHandle(oldHandle) is ActiveVaultReadResult.Failure
        )
    }

    @Test
    fun anotherVaultKeyIsRejectedEvenWithALiveSession() {
        val harness = Kdx08aHarness(folder)
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val crossKey = Kdx08aFixture.key(
            Kdx05aFixture.NOTE_TITLE,
            databaseId = Kdx08aFixture.OTHER_DATABASE_ID,
        )
        val result = session.detailByHandle(ActiveVaultPresentationIdentity.handleFor(crossKey))
        assertTrue(result is ActiveVaultReadResult.Failure)
        assertEquals(
            ActiveVaultFailure.EntryNotFound,
            (result as ActiveVaultReadResult.Failure).failure,
        )
    }
}

private fun open(
    authority: ActiveVaultAccessAuthority,
    file: java.io.File,
    databaseId: Long,
    password: String,
): ActiveVaultLease {
    val source = ActiveVaultSource(
        databaseId = databaseId,
        sourceId = "kdx08a:${file.name}",
        bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
    )
    val opened = when (
        val result = authority.open(
            ActiveVaultOpenRequest(source, ActiveVaultCredential.Password(password))
        )
    ) {
        is ActiveVaultOpenResult.Opened -> result.session
        is ActiveVaultOpenResult.Failed -> error("Expected open, got ${result.failure}")
    }
    return when (val granted = authority.requestMainLease(opened, caller())) {
        is ActiveVaultLeaseResult.Granted -> granted.lease
        is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
    }
}

private fun caller() = takagi.ru.monica.keepass.ActiveVaultCaller(
    callerId = "kdx08a-read",
    processName = "takagi.ru.monica",
)
