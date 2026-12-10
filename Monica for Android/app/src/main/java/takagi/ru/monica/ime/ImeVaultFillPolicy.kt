package takagi.ru.monica.ime

/**
 * Every IME fill starts under a captured input generation and a live
 * broker/reader lease. Before publishing the value the service re-checks all
 * bindings; a target switch, panel switch, lost lease or search edit turns the
 * attempt into a no-op instead of committing stale text.
 */
internal data class ImeFillAttempt(
    val expectedPanel: MonicaImePanel,
    val activePanel: MonicaImePanel,
    val panelAuthorized: Boolean,
    val inputViewVisible: Boolean,
    val targetUnchanged: Boolean,
    val connectionUnchanged: Boolean,
    val requestStillCurrent: Boolean,
    val searchEditing: Boolean,
)

internal object ImeVaultFillPolicy {
    fun allowsCommit(attempt: ImeFillAttempt): Boolean =
        allowsNextStep(attempt) && attempt.connectionUnchanged

    /**
     * Sequential fill legitimately moves focus between fields, so only the
     * request, panel and input-generation bindings are revalidated per step.
     */
    fun allowsNextStep(attempt: ImeFillAttempt): Boolean =
        attempt.expectedPanel.isVaultContentPanel() &&
            attempt.activePanel == attempt.expectedPanel &&
            attempt.panelAuthorized &&
            attempt.inputViewVisible &&
            attempt.targetUnchanged &&
            attempt.requestStillCurrent &&
            !attempt.searchEditing
}
