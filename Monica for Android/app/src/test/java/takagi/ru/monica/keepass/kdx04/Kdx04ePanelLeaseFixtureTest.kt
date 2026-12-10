package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession

/**
 * Reads the committed KDX-04-E panel fixture through the production KDBX
 * decoder and the panel-scoped lease surface.
 */
class Kdx04ePanelLeaseFixtureTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `authenticator panel lists metadata and generates the otp on demand`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPanels(authority)
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "auth-fixture",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.AUTHENTICATORS,
            ),
        )
        assertEquals(ActiveVaultPanel.AUTHENTICATORS, lease.panel)

        val rows = Kdx04.assertSuccess(
            authority.panelList(lease, ActiveVaultPanel.AUTHENTICATORS, query = ""),
        )
        assertEquals(
            listOf(
                Kdx04ePanelFixtureGeneratorTest.OTP_TITLE,
                Kdx04ePanelFixtureGeneratorTest.OTP_SECOND_TITLE,
                Kdx04ePanelFixtureGeneratorTest.HOTP_TITLE,
            ),
            rows.map { it.title },
        )
        assertTrue("the favorite entry must sort first", rows.first().isFavorite)
        val hotp = rows.single { it.title == Kdx04ePanelFixtureGeneratorTest.HOTP_TITLE }
        assertFalse("HOTP has no current code", hotp.otpAvailable)
        assertEquals(0, hotp.otpPeriodSeconds)

        val alpha = rows.single { it.title == Kdx04ePanelFixtureGeneratorTest.OTP_TITLE }
        assertTrue(alpha.panelId.startsWith("otp:"))
        val otp = Kdx04.assertSuccess(
            authority.panelOtp(lease, ActiveVaultPanel.AUTHENTICATORS, alpha.panelId),
        )
        assertTrue("unexpected code: ${otp.code}", otp.code.matches(Regex("\\d{6}")))
        assertEquals(30, otp.periodSeconds)
        Kdx04.assertReadFailure(
            ActiveVaultFailure.OtpUnavailable,
            authority.panelOtp(lease, ActiveVaultPanel.AUTHENTICATORS, hotp.panelId),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.OtpUnavailable,
            authority.panelOtp(lease, ActiveVaultPanel.AUTHENTICATORS, "otp:missing"),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelFields(lease, ActiveVaultPanel.AUTHENTICATORS, alpha.panelId, emptyList()),
        )
    }

    @Test
    fun `document panel hides values until an explicit label is requested`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPanels(authority)
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "doc-fixture",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.DOCUMENTS,
            ),
        )
        assertEquals(ActiveVaultPanel.DOCUMENTS, lease.panel)

        val rows = Kdx04.assertSuccess(
            authority.panelList(lease, ActiveVaultPanel.DOCUMENTS, query = ""),
        )
        assertEquals(
            listOf(
                Kdx04ePanelFixtureGeneratorTest.CARD_TITLE,
                Kdx04ePanelFixtureGeneratorTest.DOCUMENT_TITLE,
            ),
            rows.map { it.title },
        )
        assertFalse(
            "a note-only entry must not become a wallet row",
            rows.any { it.title == Kdx04ePanelFixtureGeneratorTest.NOTE_TITLE },
        )
        val metadata = rows.joinToString("\n") { row ->
            listOf(row.title, row.subtitle, row.typeLabel, row.groupPath)
                .plus(row.fieldLabels)
                .joinToString("|")
        }
        assertFalse("metadata leaked the card number", metadata.contains(CARD_NUMBER))
        assertFalse("metadata leaked the cvv", metadata.contains(CARD_CVV))
        assertFalse("metadata leaked the document number", metadata.contains(DOCUMENT_NUMBER))

        val card = rows.single { it.title == Kdx04ePanelFixtureGeneratorTest.CARD_TITLE }
        assertTrue(card.fieldLabels.contains("Card Number"))
        val cardNumber = Kdx04.assertSuccess(
            authority.panelFields(
                lease,
                ActiveVaultPanel.DOCUMENTS,
                card.panelId,
                listOf("Card Number"),
            ),
        )
        assertEquals(listOf("Card Number" to CARD_NUMBER), cardNumber.map { it.label to it.value })

        val quickFill = Kdx04.assertSuccess(
            authority.panelFields(lease, ActiveVaultPanel.DOCUMENTS, card.panelId, emptyList()),
        )
        assertTrue(quickFill.any { it.label == "Card Number" && it.value == CARD_NUMBER })
        assertTrue(quickFill.any { it.label == "Card CVV" && it.value == CARD_CVV })

        val document = rows.single { it.title == Kdx04ePanelFixtureGeneratorTest.DOCUMENT_TITLE }
        val documentNumber = Kdx04.assertSuccess(
            authority.panelFields(
                lease,
                ActiveVaultPanel.DOCUMENTS,
                document.panelId,
                listOf("Document Number"),
            ),
        )
        assertEquals(
            listOf("Document Number" to DOCUMENT_NUMBER),
            documentNumber.map { it.label to it.value },
        )

        Kdx04.assertReadFailure(
            ActiveVaultFailure.EntryNotFound,
            authority.panelFields(lease, ActiveVaultPanel.DOCUMENTS, "doc:missing", emptyList()),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelOtp(lease, ActiveVaultPanel.DOCUMENTS, card.panelId),
        )
    }

    @Test
    fun `query filters metadata only and another panel cannot borrow the lease`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPanels(authority)
        val authLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "auth-query",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.AUTHENTICATORS,
            ),
        )
        val docLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "doc-query",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.DOCUMENTS,
            ),
        )
        assertNotEquals(authLease.leaseId, docLease.leaseId)

        val filtered = Kdx04.assertSuccess(
            authority.panelList(docLease, ActiveVaultPanel.DOCUMENTS, query = "CARD_ALPHA"),
        )
        assertEquals(listOf(KDX_CARD_TITLE), filtered.map { it.title })
        assertEquals(
            emptyList<String>(),
            Kdx04.assertSuccess(
                authority.panelList(docLease, ActiveVaultPanel.DOCUMENTS, query = CARD_NUMBER),
            ).map { it.title },
        )

        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelList(authLease, ActiveVaultPanel.DOCUMENTS, query = ""),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.list(authLease),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelFields(authLease, ActiveVaultPanel.AUTHENTICATORS, "doc:x", emptyList()),
        )
    }

    private fun openPanels(authority: ActiveVaultAccessAuthority): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, Kdx04ePanelFixtureGeneratorTest.FIXTURE_NAME)
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 42L,
                    path = path,
                    credential = ActiveVaultCredential.Password(
                        Kdx04ePanelFixtureGeneratorTest.PASSWORD,
                    ),
                ),
            ),
        )
    }

    private companion object {
        const val CARD_NUMBER = Kdx04ePanelFixtureGeneratorTest.CARD_NUMBER
        const val CARD_CVV = Kdx04ePanelFixtureGeneratorTest.CARD_CVV
        const val DOCUMENT_NUMBER = Kdx04ePanelFixtureGeneratorTest.DOCUMENT_NUMBER
        const val KDX_CARD_TITLE = Kdx04ePanelFixtureGeneratorTest.CARD_TITLE
    }
}
