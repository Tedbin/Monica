package takagi.ru.monica.ime

internal val MonicaImeUiState.activeEntryCount: Int
    get() = when (activePanel) {
        MonicaImePanel.PASSWORDS -> entries.size
        MonicaImePanel.AUTHENTICATORS -> authenticatorEntries.size
        MonicaImePanel.DOCUMENTS -> cardWalletEntries.size
        MonicaImePanel.KEYBOARD, MonicaImePanel.GENERATOR -> 0
    }

internal fun MonicaImeUiState.isActivePanelAuthorized(): Boolean = when (activePanel) {
    MonicaImePanel.PASSWORDS -> passwordVaultUnlocked
    MonicaImePanel.AUTHENTICATORS -> authenticatorVaultUnlocked
    MonicaImePanel.DOCUMENTS -> documentsVaultUnlocked
    MonicaImePanel.KEYBOARD,
    MonicaImePanel.GENERATOR -> true
}

internal fun MonicaImePanel.toActiveVaultPanel(): takagi.ru.monica.keepass.ActiveVaultPanel? =
    when (this) {
        MonicaImePanel.PASSWORDS -> takagi.ru.monica.keepass.ActiveVaultPanel.PASSWORDS
        MonicaImePanel.AUTHENTICATORS -> takagi.ru.monica.keepass.ActiveVaultPanel.AUTHENTICATORS
        MonicaImePanel.DOCUMENTS -> takagi.ru.monica.keepass.ActiveVaultPanel.DOCUMENTS
        MonicaImePanel.KEYBOARD,
        MonicaImePanel.GENERATOR -> null
    }

internal fun takagi.ru.monica.keepass.ActiveVaultPanel.toImePanel(): MonicaImePanel =
    when (this) {
        takagi.ru.monica.keepass.ActiveVaultPanel.PASSWORDS -> MonicaImePanel.PASSWORDS
        takagi.ru.monica.keepass.ActiveVaultPanel.AUTHENTICATORS -> MonicaImePanel.AUTHENTICATORS
        takagi.ru.monica.keepass.ActiveVaultPanel.DOCUMENTS -> MonicaImePanel.DOCUMENTS
    }

internal fun MonicaImeUiState.startVaultSearch(): MonicaImeUiState {
    if (!activePanel.isVaultContentPanel() || !isActivePanelAuthorized()) return this
    return copy(
        isSearchEditing = true,
        keyboardMode = MonicaKeyboardMode.LETTERS,
        isUppercase = false
    )
}

internal fun MonicaImeUiState.selectVaultPanel(
    panel: MonicaImePanel,
    isLoading: Boolean
): MonicaImeUiState {
    val preserveQuery = panel == activePanel
    return copy(
        activePanel = panel,
        isAutofillPanelVisible = true,
        isAutofillLoading = isLoading,
        isSearchEditing = false,
        errorMessage = null,
        query = if (preserveQuery) query else "",
        passwordSortMode = if (preserveQuery) passwordSortMode else MonicaImePasswordSortMode.ALPHABETICAL
    )
}

internal fun MonicaImeUiState.canHandleBack(): Boolean =
    isSearchEditing || activePanel != MonicaImePanel.KEYBOARD

internal fun MonicaImeUiState.exitVaultPanel(): MonicaImeUiState = copy(
    activePanel = MonicaImePanel.KEYBOARD,
    isAutofillPanelVisible = false,
    isAutofillLoading = false,
    isSearchEditing = false,
    query = "",
    passwordSortMode = MonicaImePasswordSortMode.ALPHABETICAL,
    selectedDatabaseScope = MonicaImeDatabaseScope.All,
    errorMessage = null
)

// The source snapshot can stay cached while each panel has a different filtered projection.
internal data class ImeVaultPresentation(
    val query: String,
    val scope: MonicaImeDatabaseScope,
    val passwordSortMode: MonicaImePasswordSortMode,
    val activePackageName: String
)

internal fun MonicaImeUiState.vaultPresentation(): ImeVaultPresentation = ImeVaultPresentation(
    query = query.trim(),
    scope = selectedDatabaseScope,
    passwordSortMode = if (activePanel == MonicaImePanel.PASSWORDS) {
        passwordSortMode
    } else {
        MonicaImePasswordSortMode.ALPHABETICAL
    },
    activePackageName = if (
        activePanel == MonicaImePanel.PASSWORDS &&
        passwordSortMode == MonicaImePasswordSortMode.RELEVANCE
    ) activePackageName else ""
)
