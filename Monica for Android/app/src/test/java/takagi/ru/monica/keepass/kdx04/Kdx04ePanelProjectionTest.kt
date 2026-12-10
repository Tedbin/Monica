package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry
import takagi.ru.monica.keepass.ActiveVaultPanelProjection

/**
 * KDX-04-E-2 main-process projection contract.
 *
 * AUTHENTICATORS and DOCUMENTS rows are metadata only. OTP codes and wallet
 * values are produced only by the explicit OTP/fill calls and never appear in
 * the list projection.
 */
class Kdx04ePanelProjectionTest {

    @Test
    fun `authenticator list carries metadata and otp is generated on demand`() {
        val entries = listOf(
            otpEntry(
                title = "KDX02_OTP_ALPHA",
                userName = "kdx02-alpha@example.invalid",
                fields = mapOf(
                    "TOTP Seed" to SECRET,
                    "TOTP Settings" to "30;6",
                    "MonicaIsFavorite" to "true",
                ),
            ),
        )

        val rows = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.AUTHENTICATORS,
            query = "",
            nowSeconds = 60L,
        )
        assertEquals(1, rows.size)
        val row = rows.single()
        assertTrue(row.title.contains("KDX02_OTP_ALPHA"))
        assertTrue(row.otpAvailable)
        assertEquals(30, row.otpPeriodSeconds)
        assertTrue(row.isFavorite)
        assertFalse(row.metadataContains(SECRET))

        val otp = ActiveVaultPanelProjection.otp(
            entries,
            ActiveVaultPanel.AUTHENTICATORS,
            row.panelId,
            nowSeconds = 60L,
        )
        assertNotNull(otp)
        assertEquals(6, otp!!.code.length)
        assertTrue(otp.code.all(Char::isDigit))
        assertTrue(otp.remainingSeconds in 0..30)
        assertTrue(
            "list projection type must not become a password projection",
            ActiveVaultPanelProjection.list(
                entries,
                ActiveVaultPanel.PASSWORDS,
                "",
                60L,
            ).isEmpty(),
        )
    }

    @Test
    fun `recycle bin entries are excluded from panel projections and lookups`() {
        val recycledOtp = otpEntry(
            title = "KDX02_RECYCLED_OTP",
            userName = "kdx02-recycled@example.invalid",
            fields = mapOf(
                "TOTP Seed" to SECRET,
                "TOTP Settings" to "30;6",
            ),
        ).copy(isInRecycleBin = true)
        val liveOtp = otpEntry(
            title = "KDX02_LIVE_OTP",
            userName = "kdx02-live@example.invalid",
            fields = mapOf(
                "TOTP Seed" to SECRET,
                "TOTP Settings" to "30;6",
            ),
        )
        val recycledCard = bankCardEntry(
            title = "KDX02_RECYCLED_CARD",
            fields = mapOf(
                "Card Number" to CARD_NUMBER,
                "Expiry Month" to "01",
                "Expiry Year" to "2030",
            ),
        ).copy(isInRecycleBin = true)
        val liveCard = bankCardEntry(
            title = "KDX02_LIVE_CARD",
            fields = mapOf(
                "Card Number" to CARD_NUMBER,
                "Expiry Month" to "01",
                "Expiry Year" to "2030",
            ),
        )
        val entries = listOf(recycledOtp, liveOtp, recycledCard, liveCard)

        assertEquals(
            listOf("KDX02_LIVE_OTP"),
            ActiveVaultPanelProjection.list(
                entries,
                ActiveVaultPanel.AUTHENTICATORS,
                "",
                60L,
            ).map { it.title },
        )
        assertEquals(
            listOf("KDX02_LIVE_CARD"),
            ActiveVaultPanelProjection.list(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                "",
                60L,
            ).map { it.title },
        )

        val recycledOtpPanelId = "otp:${recycledOtp.uuid}"
        assertFalse(
            ActiveVaultPanelProjection.isKnownPanelId(
                entries,
                ActiveVaultPanel.AUTHENTICATORS,
                recycledOtpPanelId,
            )
        )
        assertNull(
            ActiveVaultPanelProjection.otp(
                entries,
                ActiveVaultPanel.AUTHENTICATORS,
                recycledOtpPanelId,
                60L,
            )
        )

        val recycledCardPanelId = "doc:${recycledCard.uuid}"
        assertFalse(
            ActiveVaultPanelProjection.isKnownPanelId(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                recycledCardPanelId,
            )
        )
        assertNull(
            ActiveVaultPanelProjection.fields(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                recycledCardPanelId,
                listOf("Card Number"),
            )
        )
    }

    @Test
    fun `hotp entries are listed without a usable current code`() {
        val entries = listOf(
            otpEntry(
                title = "KDX02_HOTP_ALPHA",
                userName = "kdx02-hotp@example.invalid",
                fields = mapOf(
                    "TOTP Seed" to SECRET,
                    "OTP Type" to "hotp",
                    "HOTP Counter" to "0",
                ),
            ),
        )

        val row = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.AUTHENTICATORS,
            "",
            60L,
        ).single()
        assertFalse(row.otpAvailable)
        assertEquals(0, row.otpPeriodSeconds)
        assertNull(
            ActiveVaultPanelProjection.otp(
                entries,
                ActiveVaultPanel.AUTHENTICATORS,
                row.panelId,
                60L,
            ),
        )
    }

    @Test
    fun `document list hides values and fill returns only requested labels`() {
        val entries = listOf(
            bankCardEntry(
                title = "KDX02_CARD_ALPHA",
                fields = mapOf(
                    "Card Number" to CARD_NUMBER,
                    "Card Holder" to "KDX02 CARD HOLDER",
                    "Expiry Month" to "01",
                    "Expiry Year" to "2030",
                    "Card CVV" to CARD_CVV,
                    "Bank Name" to "KDX02 Bank",
                ),
            ),
        )

        val row = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.DOCUMENTS,
            "",
            60L,
        ).single()
        assertTrue(row.fieldLabels.contains("Card Number"))
        assertTrue(row.fieldLabels.contains("Card CVV"))
        assertFalse(row.metadataContains(CARD_NUMBER))
        assertFalse(row.metadataContains(CARD_CVV))

        assertEquals(
            listOf("Card Number"),
            ActiveVaultPanelProjection.fields(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                row.panelId,
                listOf("Card Number"),
            )?.map { it.label },
        )
        assertEquals(
            CARD_NUMBER,
            ActiveVaultPanelProjection.fields(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                row.panelId,
                listOf("Card Number"),
            )?.single()?.value,
        )
        val quickFill = ActiveVaultPanelProjection.fields(
            entries,
            ActiveVaultPanel.DOCUMENTS,
            row.panelId,
            emptyList(),
        ).orEmpty()
        assertTrue(quickFill.any { it.label == "Card Number" && it.value == CARD_NUMBER })
        assertTrue(quickFill.any { it.label == "Card CVV" && it.value == CARD_CVV })
        // The wrong panel never yields wallet values.
        assertNull(
            ActiveVaultPanelProjection.fields(
                entries,
                ActiveVaultPanel.AUTHENTICATORS,
                row.panelId,
                emptyList(),
            ),
        )
    }

    @Test
    fun `embedded wallet content is projected and notes are skipped`() {
        val embeddedDocument = """
            {"version":1,"id":"kdx02-wallet-embedded","kind":"DOCUMENT",
             "title":"KDX02 Embedded Passport","notes":"KDX02 embedded notes",
             "favorite":true,
             "data":{"documentType":"PASSPORT","documentNumber":"KDX02-EMB-1",
                     "fullName":"KDX02 EMB OWNER"},
             "assets":[]}
        """.trimIndent()
        val embeddedNote = """
            {"version":1,"id":"kdx02-wallet-note","kind":"NOTE",
             "title":"KDX02 Wallet Note","notes":"KDX02 note",
             "favorite":false,"data":{"text":"KDX02 note"},"assets":[]}
        """.trimIndent()
        val entries = listOf(
            ActiveVaultEntry(
                databaseId = 1L,
                uuid = "kdx02-embedded-entry",
                title = "KDX02_EMBEDDED_OWNER",
                userName = "",
                password = "",
                url = "",
                notes = "",
                customFields = mapOf(
                    "monica.content.wallet.passport" to embeddedDocument,
                    "monica.content.wallet.note" to embeddedNote,
                ),
                groupPath = "KDX02/Wallet",
            ),
        )

        val rows = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.DOCUMENTS,
            "",
            60L,
        )
        assertEquals(1, rows.size)
        val row = rows.single()
        assertTrue(row.panelId.startsWith("doc:"))
        assertEquals("KDX02 Embedded Passport", row.title)
        assertTrue(row.isFavorite)
        assertTrue(row.fieldLabels.contains("Document Number"))
        assertFalse(row.metadataContains("KDX02-EMB-1"))

        assertEquals(
            "KDX02-EMB-1",
            ActiveVaultPanelProjection.fields(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                row.panelId,
                listOf("Document Number"),
            )?.single()?.value,
        )
    }

    @Test
    fun `document list is bounded and query filters metadata only`() {
        val entries = (0 until 60).map { index ->
            bankCardEntry(
                title = "KDX02_DOC_%02d".format(index),
                fields = mapOf(
                    "Card Number" to "400000000000%04d".format(index),
                    "Card Holder" to "KDX02 HOLDER $index",
                    "Expiry Month" to "01",
                    "Expiry Year" to "2030",
                ),
            )
        }

        val all = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.DOCUMENTS,
            "",
            60L,
        )
        assertEquals(50, all.size)

        val filtered = ActiveVaultPanelProjection.list(
            entries,
            ActiveVaultPanel.DOCUMENTS,
            query = "KDX02_DOC_59",
            60L,
        )
        assertEquals(listOf("KDX02_DOC_59"), filtered.map { it.title })
        assertTrue(
            ActiveVaultPanelProjection.list(
                entries,
                ActiveVaultPanel.DOCUMENTS,
                query = "4000000000000059",
                60L,
            ).isEmpty(),
        )
    }

    private fun ActiveVaultPanelEntry.metadataContains(
        needle: String,
    ): Boolean = buildString {
        append(title)
        append('\n')
        append(subtitle)
        append('\n')
        append(typeLabel)
        append('\n')
        append(groupPath)
        fieldLabels.forEach { append('\n'); append(it) }
    }.contains(needle)

    private fun otpEntry(
        title: String,
        userName: String,
        fields: Map<String, String>,
    ): ActiveVaultEntry = ActiveVaultEntry(
        databaseId = 1L,
        uuid = "kdx02-otp-$title",
        title = title,
        userName = userName,
        password = "",
        url = "",
        notes = "",
        customFields = fields,
        groupPath = "KDX02/Authenticator",
    )

    private fun bankCardEntry(
        title: String,
        fields: Map<String, String>,
    ): ActiveVaultEntry = ActiveVaultEntry(
        databaseId = 1L,
        uuid = "kdx02-card-$title",
        title = title,
        userName = "",
        password = "",
        url = "",
        notes = "",
        customFields = fields + ("MonicaItemType" to "BANK_CARD"),
        groupPath = "KDX02/Cards",
    )

    private companion object {
        private const val SECRET = "JBSWY3DPEHPK3PXP"
        private const val CARD_NUMBER = "4111111111111111"
        private const val CARD_CVV = "123"
    }
}
