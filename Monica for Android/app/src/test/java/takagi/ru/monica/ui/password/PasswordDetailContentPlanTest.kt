package takagi.ru.monica.ui.password

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.domain.provider.PasswordSource
import takagi.ru.monica.data.model.PasswordContentBlocks

class PasswordDetailContentPlanTest {
    @Test
    fun planKeepsFixedSectionsAndDropsEmptyDynamicSections() {
        val entry = PasswordEntry(
            id = 7L,
            title = "Example",
            website = "example.com",
            username = "user",
            password = "secret"
        )

        val sections = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                websiteTargets = listOf("https://example.com"),
                storageInfo = listOf(
                    PasswordStorageInfo(7L, "local", "local|Root", "Local", "Local", "Root")
                ),
                createdAt = "created",
                updatedAt = "updated",
                featureAvailability = PasswordDetailFeatureAvailability(false, false)
            )
        )

        assertTrue(sections.first() is PasswordDetailDisplaySection.Header)
        assertTrue(sections.any { it is PasswordDetailDisplaySection.Passwords })
        assertTrue(sections.any { it is PasswordDetailDisplaySection.Websites })
        assertTrue(sections.any { it is PasswordDetailDisplaySection.PasswordHistory })
        assertTrue(sections.any { it is PasswordDetailDisplaySection.StorageInfo })
        assertTrue(sections.last() is PasswordDetailDisplaySection.TimeInfo)
        assertFalse(sections.any { it is PasswordDetailDisplaySection.CustomFields })
        assertFalse(sections.any { it is PasswordDetailDisplaySection.Attachments })
        assertFalse(sections.any { it is PasswordDetailDisplaySection.Notes })
    }

    @Test
    fun planPreservesDamagedBlockAndIgnoresUnknownToken() {
        val entry = PasswordEntry(id = 8L, title = "Example", website = "", username = "", password = "")
        val damaged = PasswordContentBlocks.Stored("BLOCK:future", null)

        val sections = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                savedContentOrder = listOf("FUTURE_SECTION", "BLOCK:future"),
                contentBlocks = listOf(damaged),
                storageInfo = listOf(PasswordStorageInfo(8L, "local", "local|Root", "Local", "Local", "Root")),
                featureAvailability = PasswordDetailFeatureAvailability(false, false)
            )
        )

        assertTrue(sections.any { it == PasswordDetailDisplaySection.ContentBlock(damaged) })
        assertFalse(sections.any { it.toString().contains("FUTURE_SECTION") })
    }

    @Test
    fun boundNoteSectionRequiresExplicitFeatureAvailability() {
        val entry = PasswordEntry(
            id = 81L,
            title = "Legacy link",
            website = "",
            username = "",
            password = "",
            boundNoteId = 14L
        )
        val common = PasswordDetailContentInput(
            entry = entry,
            noteModuleAvailable = true,
            hasBoundNoteReference = true,
            storageInfo = listOf(PasswordStorageInfo(81L, "local", "local|Root", "Local", "Local", "Root")),
            featureAvailability = PasswordDetailFeatureAvailability(false, false)
        )

        val hidden = PasswordDetailContentPlan.build(common)
        val enabled = PasswordDetailContentPlan.build(common.copy(boundNotesEnabled = true))

        assertFalse(hidden.any { it is PasswordDetailDisplaySection.BoundNote })
        assertTrue(enabled.any { it is PasswordDetailDisplaySection.BoundNote })
    }

    @Test
    fun planRetainsUnreadablePasswordAsVisibleContent() {
        val entry = PasswordEntry(id = 9L, title = "Unreadable", website = "", username = "", password = "")

        val sections = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                unavailablePasswordSources = mapOf(9L to PasswordSource.Local),
                storageInfo = listOf(PasswordStorageInfo(9L, "local", "local|Root", "Local", "Local", "Root")),
                featureAvailability = PasswordDetailFeatureAvailability(false, false)
            )
        )

        assertTrue(sections.any { it is PasswordDetailDisplaySection.Passwords })
    }

    @Test
    fun disabledBitwardenNeverProducesSnapshotSectionForLegacyRows() {
        val entry = PasswordEntry(
            id = 10L,
            title = "Legacy",
            website = "",
            username = "",
            password = "",
            bitwardenVaultId = 4L,
            bitwardenCipherId = "cipher"
        )

        val hidden = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                featureAvailability = PasswordDetailFeatureAvailability(bitwarden = false, mdbx = false),
                storageInfo = listOf(PasswordStorageInfo(10L, "bw:4", "bw:4|Root", "Disabled", "Disabled", "Root"))
            )
        )
        val visible = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                featureAvailability = PasswordDetailFeatureAvailability(bitwarden = true, mdbx = false),
                storageInfo = listOf(PasswordStorageInfo(10L, "bw:4", "bw:4|Root", "Bitwarden", "Vault", "Root"))
            )
        )

        assertFalse(hidden.any { it is PasswordDetailDisplaySection.BitwardenSnapshot })
        assertTrue(visible.any { it is PasswordDetailDisplaySection.BitwardenSnapshot })
    }

    @Test
    fun planUsesSavedOrderForContentButKeepsWalletAsOneSection() {
        val entry = PasswordEntry(
            id = 11L,
            title = "Card",
            website = "",
            username = "",
            password = "",
            creditCardNumber = "4111111111111111"
        )

        val sections = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = entry,
                savedContentOrder = listOf("NOTES", "PAYMENT", "ADDRESS"),
                paymentTitle = "Payment",
                addressTitle = "Address",
                storageInfo = listOf(PasswordStorageInfo(11L, "local", "local|Root", "Local", "Local", "Root")),
                featureAvailability = PasswordDetailFeatureAvailability(false, false)
            )
        )

        val walletIndex = sections.indexOfFirst { it is PasswordDetailDisplaySection.WalletInformation }
        assertTrue(walletIndex >= 0)
        assertEquals(
            1,
            sections.count { it is PasswordDetailDisplaySection.WalletInformation }
        )
        assertFalse(sections.any { it is PasswordDetailDisplaySection.Notes })
    }

    @Test
    fun unknownSupplementalFieldsRemainVisibleAsCustomFields() {
        val known = CustomField(
            id = 1L,
            entryId = 12L,
            title = "monica.content.payment.bankName",
            value = "Example Bank"
        )
        val future = CustomField(
            id = 2L,
            entryId = 12L,
            title = "monica.content.payment.futureField",
            value = "preserve me"
        )

        val sections = PasswordDetailContentPlan.build(
            PasswordDetailContentInput(
                entry = PasswordEntry(id = 12L, title = "Future field", website = "", username = "", password = ""),
                displayCustomFields = listOf(known, future),
                supplementalFieldSections = mapOf(known.title to "PAYMENT"),
                savedContentOrder = listOf("CUSTOM_FIELDS"),
                storageInfo = listOf(PasswordStorageInfo(12L, "local", "local|Root", "Local", "Local", "Root")),
                featureAvailability = PasswordDetailFeatureAvailability(false, false)
            )
        )

        val customFields = sections.filterIsInstance<PasswordDetailDisplaySection.CustomFields>().single()
        assertEquals(listOf(future), customFields.fields)
    }
}
