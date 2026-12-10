package takagi.ru.monica.keepass.kdx06a

import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultHomeReadCoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password list and detail come only from the active KDBX`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)

        val rows = Kdx06aSupport.success(session.passwordRows())
        assertEquals(listOf(Kdx05aFixture.PASSWORD_TITLE), rows.map { it.title })
        assertTrue(rows.all { it.kind == ActiveVaultContentKind.PASSWORD })
        assertFalse(rows.toString().contains(Kdx05aFixture.NOTE_TITLE))
        assertFalse(rows.toString().contains(Kdx05aFixture.PASSWORD_SECRET))
        assertFalse(rows.toString().contains(Kdx05aFixture.PASSWORD_NOTE))
        assertFalse(rows.toString().contains(Kdx05aFixture.TOTP_SEED))

        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )
        assertTrue(handle < 0L)
        val detail = Kdx06aSupport.success(session.detailByHandle(handle))
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, detail.title)
        assertEquals(Kdx05aFixture.PASSWORD_USER, detail.userName)
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, detail.password)
        assertEquals(Kdx05aFixture.PASSWORD_NOTE, detail.notes)
        assertEquals(
            Kdx05aFixture.PASSWORD_CUSTOM_VALUE,
            detail.customFields[Kdx05aFixture.PASSWORD_CUSTOM_LABEL],
        )
    }

    @Test
    fun `lock clears the session and list detail fail closed`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )
        assertTrue(session.detailByHandle(handle) is ActiveVaultReadResult.Success)

        authority.lock()

        Kdx06aSupport.assertFailure(ActiveVaultFailure.Locked, session.revalidate())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Locked, session.passwordRows())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Locked, session.detailByHandle(handle))
    }

    @Test
    fun `session expiry fails closed`() {
        val clock = MutableTestClock()
        val authority = ActiveVaultAccessAuthority(
            clock = clock,
            sessionTimeoutMillis = 1_000L,
            backgroundTimeoutMillis = 1_000L,
        )
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )

        clock.advanceBy(2_000L)

        Kdx06aSupport.assertFailure(ActiveVaultFailure.Expired, session.revalidate())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Expired, session.passwordRows())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Expired, session.detailByHandle(handle))
    }

    @Test
    fun `source revision change fails closed without serving the old snapshot`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val revision = AtomicReference("kdx06a-revision-a")
        val session = Kdx06aSupport.session(authority, file, revision = revision)
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )

        revision.set("kdx06a-revision-b")

        Kdx06aSupport.assertFailure(ActiveVaultFailure.SourceChanged, session.revalidate())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.SourceChanged, session.passwordRows())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.SourceChanged, session.detailByHandle(handle))
    }

    @Test
    fun `legacy Room ids cross vault handles and missing entries are rejected`() {
        val authority = ActiveVaultAccessAuthority()
        val active = Kdx05aFixture.writeActive(temporaryFolder)
        val other = Kdx05aFixture.writeOther(temporaryFolder)
        val session = Kdx06aSupport.session(authority, active)

        Kdx06aSupport.assertFailure(ActiveVaultFailure.EntryNotFound, session.detailByHandle(42L))
        Kdx06aSupport.assertFailure(ActiveVaultFailure.EntryNotFound, session.detailByHandle(0L))
        Kdx06aSupport.assertFailure(ActiveVaultFailure.EntryNotFound, session.detailByHandle(-1L))

        val otherHandle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.OTHER_TITLE, Kdx05aFixture.OTHER_DATABASE_ID)
        )
        Kdx06aSupport.assertFailure(
            ActiveVaultFailure.EntryNotFound,
            session.detailByHandle(otherHandle),
        )
    }

    @Test
    fun `an index for another database cannot address the active session`() {
        val authority = ActiveVaultAccessAuthority()
        val active = Kdx05aFixture.writeActive(temporaryFolder)
        val other = Kdx05aFixture.writeOther(temporaryFolder)
        val session = Kdx06aSupport.session(authority, active)

        val otherAuthority = ActiveVaultAccessAuthority()
        val otherSession = Kdx06aSupport.session(
            authority = otherAuthority,
            file = other,
            databaseId = Kdx05aFixture.OTHER_DATABASE_ID,
            password = Kdx05aFixture.OTHER_PASSWORD,
        )
        val otherHandle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.OTHER_TITLE, Kdx05aFixture.OTHER_DATABASE_ID)
        )

        Kdx06aSupport.assertFailure(
            ActiveVaultFailure.EntryNotFound,
            session.detailByHandle(otherHandle),
        )
        val otherDetail = Kdx06aSupport.success(otherSession.detailByHandle(otherHandle))
        assertEquals(Kdx05aFixture.OTHER_SECRET, otherDetail.password)
    }
}
