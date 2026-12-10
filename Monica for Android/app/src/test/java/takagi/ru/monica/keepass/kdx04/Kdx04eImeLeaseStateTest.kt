package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.ime.ImeVaultLeaseState
import takagi.ru.monica.ime.MonicaImePanel
import takagi.ru.monica.ime.MonicaImeUiState
import takagi.ru.monica.ime.imeLeaseCustomFieldId
import takagi.ru.monica.ime.imeLeaseEntryId
import takagi.ru.monica.ime.isActivePanelAuthorized
import takagi.ru.monica.ime.startVaultSearch
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry

/**
 * KDX-04-E-1 IME-side authorization and cache contract.
 *
 * The migrated PASSWORDS panel is authorized only by a live broker/reader
 * lease. A legacy session unlock flag must not open it, and metadata cached
 * from a lease must disappear on release, expiry or a new request generation.
 */
class Kdx04eImeLeaseStateTest {

    @Test
    fun `legacy session unlock never authorizes the password panel`() {
        val legacyOnly = MonicaImeUiState(
            unlocked = true,
            passwordVaultUnlocked = false,
            activePanel = MonicaImePanel.PASSWORDS,
            entries = listOf(entry("legacy-entry").toImeEntry()),
        )

        assertFalse(legacyOnly.isActivePanelAuthorized())
        assertSame("search must stay closed without a lease", legacyOnly, legacyOnly.startVaultSearch())
        assertFalse(
            "legacy unlock must not change the leased-panel flag",
            legacyOnly.copy(unlocked = true, passwordVaultUnlocked = false).passwordVaultUnlocked,
        )

        val leased = legacyOnly.copy(passwordVaultUnlocked = true)
        assertTrue(leased.isActivePanelAuthorized())
        val searching = leased.startVaultSearch()
        assertTrue(searching.isSearchEditing)
        assertEquals(leased.entries, searching.entries)
    }

    @Test
    fun `legacy session unlock never authorizes authenticator or document panels`() {
        val locked = MonicaImeUiState(unlocked = false)
        assertTrue(
            locked.copy(activePanel = MonicaImePanel.KEYBOARD).isActivePanelAuthorized(),
        )
        assertTrue(
            locked.copy(activePanel = MonicaImePanel.GENERATOR).isActivePanelAuthorized(),
        )
        assertFalse(
            locked.copy(activePanel = MonicaImePanel.AUTHENTICATORS).isActivePanelAuthorized(),
        )
        assertFalse(
            locked.copy(activePanel = MonicaImePanel.DOCUMENTS).isActivePanelAuthorized(),
        )
        assertFalse(
            "legacy session state must not authorize AUTHENTICATORS",
            locked.copy(activePanel = MonicaImePanel.AUTHENTICATORS, unlocked = true)
                .isActivePanelAuthorized(),
        )
        assertFalse(
            "legacy session state must not authorize DOCUMENTS",
            locked.copy(activePanel = MonicaImePanel.DOCUMENTS, unlocked = true)
                .isActivePanelAuthorized(),
        )
        assertTrue(
            locked.copy(
                activePanel = MonicaImePanel.AUTHENTICATORS,
                authenticatorVaultUnlocked = true,
            ).isActivePanelAuthorized(),
        )
        assertTrue(
            locked.copy(
                activePanel = MonicaImePanel.DOCUMENTS,
                documentsVaultUnlocked = true,
            ).isActivePanelAuthorized(),
        )
        // Panel flags are independent: one panel's lease cannot authorize another.
        assertFalse(
            locked.copy(
                activePanel = MonicaImePanel.AUTHENTICATORS,
                passwordVaultUnlocked = true,
                documentsVaultUnlocked = true,
            ).isActivePanelAuthorized(),
        )
        assertFalse(
            locked.copy(
                activePanel = MonicaImePanel.DOCUMENTS,
                passwordVaultUnlocked = true,
                authenticatorVaultUnlocked = true,
            ).isActivePanelAuthorized(),
        )
    }

    @Test
    fun `metadata cache is published only for the current request generation`() {
        val state = ImeVaultLeaseState(clock = { 1_000L })
        val firstGeneration = state.beginRequest()
        assertTrue(publish(state, firstGeneration, expiresAtMillis = 10_000L))
        assertNotNull(state.snapshot())
        assertEquals(listOf("KDX02_ACTIVE_ALPHA"), state.snapshot()?.entries?.map { it.title })

        val secondGeneration = state.beginRequest()
        assertNotEquals(firstGeneration, secondGeneration)
        assertNull("starting a request must drop the old metadata", state.snapshot())
        assertFalse(publish(state, firstGeneration, expiresAtMillis = 10_000L))
        assertNull(state.snapshot())

        assertTrue(publish(state, secondGeneration, expiresAtMillis = 10_000L))
        assertEquals(secondGeneration, state.snapshot()?.generation)
    }

    @Test
    fun `panel snapshot is bound to the lease panel and cleared on release`() {
        val state = ImeVaultLeaseState(clock = { 1_000L })
        val generation = state.beginRequest()
        assertTrue(
            publish(
                state,
                generation,
                expiresAtMillis = 10_000L,
                panel = ActiveVaultPanel.AUTHENTICATORS,
            ),
        )

        val snapshot = state.snapshot()
        assertEquals(ActiveVaultPanel.AUTHENTICATORS, snapshot?.panel)
        assertEquals(1, snapshot?.panelEntries?.size)
        assertTrue(snapshot!!.panelEntries.single().otpAvailable)

        state.clear()
        assertNull(state.snapshot())
    }

    @Test
    fun `release clears metadata and invalidates in-flight results`() {
        val state = ImeVaultLeaseState(clock = { 1_000L })
        val generation = state.beginRequest()
        assertTrue(publish(state, generation, expiresAtMillis = 10_000L))
        assertTrue(state.hasActiveLease())

        state.clear()

        assertFalse(state.hasActiveLease())
        assertNull(state.snapshot())
        assertNotEquals(generation, state.currentGeneration())
        assertFalse(publish(state, generation, expiresAtMillis = 10_000L))
        assertNull(state.snapshot())
    }

    @Test
    fun `lease expiry is enforced on read and cannot be republished`() {
        var now = 1_000L
        val state = ImeVaultLeaseState(clock = { now })
        val generation = state.beginRequest()
        assertTrue(publish(state, generation, expiresAtMillis = 2_000L))
        assertEquals(generation, state.snapshot(now = 1_999L)?.generation)

        assertEquals(null, state.snapshot(now = 2_000L))
        assertFalse(state.hasActiveLease(now = 2_000L))
        assertNotEquals(generation, state.currentGeneration())
        assertFalse(publish(state, generation, expiresAtMillis = 5_000L))

        val freshGeneration = state.beginRequest()
        assertFalse(
            "a lease already past its deadline must never be published",
            publish(state, freshGeneration, expiresAtMillis = now, now = now),
        )
        assertNull(state.snapshot())
    }

    @Test
    fun `lease entry and custom field ids are stable across snapshots`() {
        val alpha = entry("KDX02_ACTIVE_ALPHA")
        val beta = entry("KDX02_ACTIVE_BETA")

        assertEquals(imeLeaseEntryId(alpha.uuid), imeLeaseEntryId(alpha.uuid))
        assertNotEquals(imeLeaseEntryId(alpha.uuid), imeLeaseEntryId(beta.uuid))
        assertEquals(imeLeaseCustomFieldId("otp"), imeLeaseCustomFieldId("otp"))
        assertNotEquals(imeLeaseCustomFieldId("otp"), imeLeaseCustomFieldId("pin"))
        assertNotEquals(
            "entry and field id namespaces must not collide",
            imeLeaseEntryId(alpha.uuid),
            imeLeaseCustomFieldId(alpha.uuid),
        )
    }

    private fun publish(
        state: ImeVaultLeaseState,
        generation: Long,
        expiresAtMillis: Long,
        now: Long = 1_000L,
        panel: ActiveVaultPanel = ActiveVaultPanel.PASSWORDS,
    ): Boolean = state.publish(
        generationAtStart = generation,
        databaseId = 1L,
        databaseName = "KDX02 fixture",
        leaseId = "lease-$generation",
        panel = panel,
        expiresAtMillis = expiresAtMillis,
        entries = listOf(entry("KDX02_ACTIVE_ALPHA")),
        panelEntries = listOf(
            ActiveVaultPanelEntry(
                panelId = "otp:${Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")}",
                title = "KDX02_ACTIVE_ALPHA",
                subtitle = "KDX02_ISSUER",
                typeLabel = "TOTP",
                isFavorite = false,
                groupPath = "",
                fieldLabels = emptyList(),
                otpAvailable = true,
                otpPeriodSeconds = 30,
            ),
        ),
        now = now,
    )

    private fun entry(title: String): ActiveVaultEntry = ActiveVaultEntry(
        databaseId = 1L,
        uuid = Kdx04.entryUuid(title),
        title = title,
        userName = "KDX02_ACTIVE_USER_ALPHA",
        password = "",
        url = "",
        notes = "",
        customFields = emptyMap(),
        groupPath = "",
    )

    private fun ActiveVaultEntry.toImeEntry(): takagi.ru.monica.ime.MonicaImePasswordEntry =
        takagi.ru.monica.ime.MonicaImePasswordEntry(
            id = imeLeaseEntryId(uuid),
            title = title,
            username = userName,
            website = url,
            packageName = "",
            password = "",
            isFavorite = false,
            sourceLabel = "KDX02 fixture",
            keepassDatabaseId = databaseId,
            appName = "",
            entryUuid = uuid,
            secretsOnDemand = true,
        )
}
