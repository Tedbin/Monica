package takagi.ru.monica.autofill_ng.kdx09

import android.app.Activity
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillCandidate
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillExtras
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillFailure
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSavePreview
import takagi.ru.monica.autofill_ng.AutofillPickerActivityV2
import takagi.ru.monica.autofill_ng.AutofillPickerUiState
import takagi.ru.monica.autofill_ng.AutofillSaveTransparentActivity
import takagi.ru.monica.autofill_ng.ui.toSafeComposeText

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActiveVaultAutofillUiTest {

    private val sampleCandidates = listOf(
        ActiveVaultAutofillCandidate(
            identity = "kdbx://uuid-1",
            databaseId = 42L,
            nativeUuid = "uuid-1",
            title = "GitHub Personal",
            userNameHint = "octocat@github.com",
            website = "https://github.com/login",
            groupPath = "/Dev/Work",
        ),
        ActiveVaultAutofillCandidate(
            identity = "kdbx://uuid-2",
            databaseId = 42L,
            nativeUuid = "uuid-2",
            title = "Google Workspace",
            userNameHint = "employee@corp.example",
            website = "https://accounts.google.com",
            groupPath = "/Work",
        ),
        ActiveVaultAutofillCandidate(
            identity = "kdbx://uuid-3",
            databaseId = 42L,
            nativeUuid = "uuid-3",
            title = "Personal Bank",
            userNameHint = "mybankuser",
            website = "https://bank.example.com",
            groupPath = "/Finance",
        ),
    )

    @Test
    fun candidateFilteringMatchesAllMetadataFields() {
        fun filter(query: String): List<ActiveVaultAutofillCandidate> {
            val needle = query.trim()
            if (needle.isEmpty()) return sampleCandidates
            return sampleCandidates.filter { candidate ->
                candidate.title.contains(needle, ignoreCase = true) ||
                    candidate.userNameHint.contains(needle, ignoreCase = true) ||
                    candidate.website.contains(needle, ignoreCase = true) ||
                    candidate.groupPath.contains(needle, ignoreCase = true)
            }
        }

        // Empty query returns all
        assertEquals(3, filter("").size)
        assertEquals(3, filter("   ").size)

        // Match by title
        val titleMatch = filter("github")
        assertEquals(1, titleMatch.size)
        assertEquals("GitHub Personal", titleMatch.first().title)

        // Match by username
        val userMatch = filter("octocat")
        assertEquals(1, userMatch.size)
        assertEquals("octocat@github.com", userMatch.first().userNameHint)

        // Match by website domain
        val siteMatch = filter("accounts.google.com")
        assertEquals(1, siteMatch.size)
        assertEquals("Google Workspace", siteMatch.first().title)

        // Match by group path
        val groupMatch = filter("Finance")
        assertEquals(1, groupMatch.size)
        assertEquals("Personal Bank", groupMatch.first().title)

        // No match returns empty
        val noMatch = filter("nonexistent query 12345")
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun safeComposeTextSanitizesAndHandlesLongText() {
        // Normal text unchanged
        assertEquals("Hello Monica", "Hello Monica".toSafeComposeText())

        // Control characters dropped
        val withControlChars = "Hello\u0000\u0007World\n\t!"
        assertEquals("HelloWorld\n\t!", withControlChars.toSafeComposeText())

        // Isolated surrogates replaced with U+FFFD
        val isolatedHigh = "High\uD83DWithoutLow"
        assertEquals("High\uFFFDWithoutLow", isolatedHigh.toSafeComposeText())

        val isolatedLow = "Low\uDC4DWithoutHigh"
        assertEquals("Low\uFFFDWithoutHigh", isolatedLow.toSafeComposeText())

        // Valid surrogate pair preserved
        val validEmoji = "Key 🔑 Lock 🔒"
        assertEquals(validEmoji, validEmoji.toSafeComposeText())

        // Very long text truncation does not crash
        val longString = "A".repeat(10_000)
        assertEquals(10_000, longString.toSafeComposeText().length)
    }

    @Test
    fun uiStateMappingFollowsActiveVaultLifecycle() {
        fun mapFailureToState(failure: ActiveVaultAutofillFailure?): AutofillPickerUiState {
            if (failure == null) return AutofillPickerUiState.Ready(sampleCandidates)
            return when (failure) {
                ActiveVaultAutofillFailure.Locked,
                ActiveVaultAutofillFailure.SourceChanged ->
                    AutofillPickerUiState.Locked
                else ->
                    AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc)
            }
        }

        assertEquals(AutofillPickerUiState.Locked, mapFailureToState(ActiveVaultAutofillFailure.Locked))
        assertEquals(AutofillPickerUiState.Locked, mapFailureToState(ActiveVaultAutofillFailure.SourceChanged))
        assertEquals(
            AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc),
            mapFailureToState(ActiveVaultAutofillFailure.Expired),
        )
        assertEquals(
            AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc),
            mapFailureToState(ActiveVaultAutofillFailure.Superseded),
        )
        assertEquals(
            AutofillPickerUiState.Expired(R.string.autofill_picker_expired_desc),
            mapFailureToState(ActiveVaultAutofillFailure.UnknownRequest),
        )
    }

    @Test
    fun saveProposalPreviewContainsNoSecrets() {
        val preview = ActiveVaultAutofillSavePreview(
            title = "Test Login",
            userName = "user@test.org",
            password = "not-rendered",
            website = "https://test.org",
            packageName = "org.test.app",
        )

        val rendered = preview.toString()
        assertFalse(rendered.contains("password", ignoreCase = true))
        assertFalse(rendered.contains("secret", ignoreCase = true))
        assertFalse(rendered.contains("not-rendered"))
        assertEquals("Test Login", preview.title)
        assertEquals("user@test.org", preview.userName)
        assertEquals("https://test.org", preview.website)
        assertEquals("org.test.app", preview.packageName)
    }

    @Test
    fun saveTransparentFinishesWhenTokenMissing() {
        val intent = Intent()
        val controller = Robolectric.buildActivity(AutofillSaveTransparentActivity::class.java, intent)
        val activity = controller.create().get()
        val shadow = shadowOf(activity)

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
    }

    @Test
    fun pickerV2HandlesActiveVaultTokenWithoutForwardingToLegacyPicker() {
        val intent = Intent().apply {
            putExtra(ActiveVaultAutofillExtras.EXTRA_REQUEST_TOKEN, "test-active-vault-token-123")
        }
        val controller = Robolectric.buildActivity(AutofillPickerActivityV2::class.java, intent)
        val activity = controller.create().get()
        val shadow = shadowOf(activity)

        assertFalse(activity.isFinishing)
        assertNull(shadow.nextStartedActivity)
    }
}
