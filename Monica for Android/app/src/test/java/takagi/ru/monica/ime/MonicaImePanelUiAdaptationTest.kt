package takagi.ru.monica.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.utils.PasswordWebsiteCodec

class MonicaImePanelUiAdaptationTest {

    private val vaultPanels = listOf(
        MonicaImePanel.PASSWORDS,
        MonicaImePanel.AUTHENTICATORS,
        MonicaImePanel.DOCUMENTS
    )

    @Test
    fun panelAuthorizationIsStrictlyScopedToEachPanel() {
        vaultPanels.forEach { panel ->
            val unlockedState = MonicaImeUiState(
                activePanel = panel,
                passwordVaultUnlocked = panel == MonicaImePanel.PASSWORDS,
                authenticatorVaultUnlocked = panel == MonicaImePanel.AUTHENTICATORS,
                documentsVaultUnlocked = panel == MonicaImePanel.DOCUMENTS
            )
            assertTrue(
                "Panel $panel must be authorized when its specific flag is set",
                unlockedState.isActivePanelAuthorized()
            )

            // Other vault panel unlock flags must NOT authorize this panel
            val otherPanel = vaultPanels.first { it != panel }
            val wrongUnlockState = MonicaImeUiState(
                activePanel = panel,
                passwordVaultUnlocked = otherPanel == MonicaImePanel.PASSWORDS,
                authenticatorVaultUnlocked = otherPanel == MonicaImePanel.AUTHENTICATORS,
                documentsVaultUnlocked = otherPanel == MonicaImePanel.DOCUMENTS
            )
            assertFalse(
                "Panel $panel must not be authorized by $otherPanel's unlock flag",
                wrongUnlockState.isActivePanelAuthorized()
            )
        }

        // Non-vault panels are always authorized
        assertTrue(MonicaImeUiState(activePanel = MonicaImePanel.KEYBOARD).isActivePanelAuthorized())
        assertTrue(MonicaImeUiState(activePanel = MonicaImePanel.GENERATOR).isActivePanelAuthorized())
    }

    @Test
    fun activeEntryCountReflectsTheCurrentPanelOnly() {
        val mixedState = MonicaImeUiState(
            entries = List(2) {
                MonicaImePasswordEntry(
                    id = it.toLong(),
                    title = "Pass $it",
                    username = "user$it",
                    website = "",
                    packageName = "",
                    password = "secret",
                    isFavorite = false,
                    sourceLabel = "Local"
                )
            },
            authenticatorEntries = List(3) {
                MonicaImeAuthenticatorEntry(
                    id = it.toLong(),
                    title = "Auth $it",
                    issuer = "Issuer",
                    accountName = "acct$it",
                    code = "",
                    remainingSeconds = 30,
                    isFavorite = false,
                    sourceLabel = "Local",
                    secretsOnDemand = true
                )
            },
            cardWalletEntries = List(4) {
                MonicaImeCardWalletEntry(
                    id = it.toLong(),
                    title = "Card $it",
                    subtitle = "sub$it",
                    typeLabel = "Card",
                    isFavorite = false,
                    sourceLabel = "Local",
                    fields = emptyList(),
                    secretsOnDemand = true
                )
            }
        )

        assertEquals(2, mixedState.copy(activePanel = MonicaImePanel.PASSWORDS).activeEntryCount)
        assertEquals(3, mixedState.copy(activePanel = MonicaImePanel.AUTHENTICATORS).activeEntryCount)
        assertEquals(4, mixedState.copy(activePanel = MonicaImePanel.DOCUMENTS).activeEntryCount)
        assertEquals(0, mixedState.copy(activePanel = MonicaImePanel.KEYBOARD).activeEntryCount)
        assertEquals(0, mixedState.copy(activePanel = MonicaImePanel.GENERATOR).activeEntryCount)
    }

    @Test
    fun panelSelectionPreservesQueryWhenReselectedAndClearsWhenSwitched() {
        val initial = MonicaImeUiState(
            activePanel = MonicaImePanel.PASSWORDS,
            query = "github",
            passwordSortMode = MonicaImePasswordSortMode.RELEVANCE
        )

        // Reselecting the same panel keeps query and sort mode
        val reselected = initial.selectVaultPanel(MonicaImePanel.PASSWORDS, isLoading = false)
        assertEquals("github", reselected.query)
        assertEquals(MonicaImePasswordSortMode.RELEVANCE, reselected.passwordSortMode)
        assertFalse(reselected.isSearchEditing)

        // Switching to a different panel clears the query and resets sort mode
        val switched = initial.selectVaultPanel(MonicaImePanel.AUTHENTICATORS, isLoading = true)
        assertEquals(MonicaImePanel.AUTHENTICATORS, switched.activePanel)
        assertEquals("", switched.query)
        assertEquals(MonicaImePasswordSortMode.ALPHABETICAL, switched.passwordSortMode)
        assertTrue(switched.isAutofillLoading)
        assertFalse(switched.isSearchEditing)
    }

    @Test
    fun backNavigationHandlesSearchAndAuxiliaryPanelsHierarchically() {
        // While search editing in any panel, Back must be handled (returns to the list)
        val searchEditingState = MonicaImeUiState(
            activePanel = MonicaImePanel.PASSWORDS,
            isSearchEditing = true,
            query = "test"
        )
        assertTrue(searchEditingState.canHandleBack())

        // In any auxiliary panel (PASSWORDS, AUTHENTICATORS, DOCUMENTS, GENERATOR), Back returns to KEYBOARD
        vaultPanels.forEach { panel ->
            val panelState = MonicaImeUiState(activePanel = panel, isSearchEditing = false)
            assertTrue(panelState.canHandleBack())
        }
        assertTrue(MonicaImeUiState(activePanel = MonicaImePanel.GENERATOR, isSearchEditing = false).canHandleBack())

        // In the root KEYBOARD panel without search editing, Back delegates to system dismiss
        val keyboardState = MonicaImeUiState(activePanel = MonicaImePanel.KEYBOARD, isSearchEditing = false)
        assertFalse(keyboardState.canHandleBack())
    }

    @Test
    fun longTextDisplayTitleFallsBackGracefully() {
        // Normal title with website
        val normal = PasswordWebsiteCodec.formatDisplayTitle("GitHub", "https://github.com/login")
        assertEquals("GitHub", normal)

        // Empty title with website falls back to host
        val hostOnly = PasswordWebsiteCodec.formatDisplayTitle("", "https://sub.example.com/login")
        assertEquals("sub.example.com", hostOnly)

        // Empty title and empty website
        val empty = PasswordWebsiteCodec.formatDisplayTitle("", "")
        assertTrue(empty.isBlank())

        // Very long title is preserved by formatter (UI truncates via maxLines + Ellipsis)
        val veryLongTitle = "A".repeat(200)
        val formattedLong = PasswordWebsiteCodec.formatDisplayTitle(veryLongTitle, "https://example.com")
        assertEquals(veryLongTitle, formattedLong)
    }

    @Test
    fun exitVaultPanelTransitionsCleanlyToKeyboard() {
        val dirtyPanelState = MonicaImeUiState(
            activePanel = MonicaImePanel.DOCUMENTS,
            isAutofillPanelVisible = true,
            isAutofillLoading = true,
            isSearchEditing = true,
            query = "visa",
            errorMessage = "Lease lost"
        )
        val cleanState = dirtyPanelState.exitVaultPanel()

        assertEquals(MonicaImePanel.KEYBOARD, cleanState.activePanel)
        assertFalse(cleanState.isAutofillPanelVisible)
        assertFalse(cleanState.isAutofillLoading)
        assertFalse(cleanState.isSearchEditing)
        assertEquals("", cleanState.query)
        assertEquals(null, cleanState.errorMessage)
    }
}
