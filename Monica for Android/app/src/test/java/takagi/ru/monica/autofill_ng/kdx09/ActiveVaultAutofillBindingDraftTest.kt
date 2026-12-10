package takagi.ru.monica.autofill_ng.kdx09

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillBindingWriter
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillCredential

class ActiveVaultAutofillBindingDraftTest {

    private val credential = ActiveVaultAutofillCredential(
        title = "GitHub",
        userName = "octocat",
        password = "s3cret",
        website = "https://github.com/login",
        entryTitle = "GitHub",
        notes = "notes",
    )

    @Test
    fun webFlowAppendsDomainWithoutBindingTheBrowser() {
        val draft = requireNotNull(
            ActiveVaultAutofillBindingWriter.buildBindingDraft(
                credential = credential,
                webDomain = "github.io",
                appPackageName = "org.mozilla.firefox",
                appDisplayName = "Firefox",
            )
        )

        assertEquals("https://github.com/login", draft.url)
        assertEquals(listOf("github.io"), draft.additionalUrls)
        assertEquals("", draft.appPackageName)
        assertEquals("", draft.appName)
    }

    @Test
    fun webFlowAddsMissingDomainAsAdditionalUrl() {
        val draft = requireNotNull(
            ActiveVaultAutofillBindingWriter.buildBindingDraft(
                credential = credential,
                webDomain = "github.io",
                appPackageName = null,
                appDisplayName = null,
            )
        )

        assertEquals("https://github.com/login", draft.url)
        assertEquals(listOf("github.io"), draft.additionalUrls)
    }

    @Test
    fun webFlowSkipsWriteWhenDomainAlreadyBound() {
        val draft = ActiveVaultAutofillBindingWriter.buildBindingDraft(
            credential = credential,
            webDomain = "github.com",
            appPackageName = null,
            appDisplayName = null,
        )

        assertNull(draft)
    }

    @Test
    fun appFlowAppendsBindingAndKeepsExistingOnes() {
        val withBinding = credential.copy(
            appPackageName = "com.example.one",
            appName = "Example One",
        )
        val draft = requireNotNull(
            ActiveVaultAutofillBindingWriter.buildBindingDraft(
                credential = withBinding,
                webDomain = null,
                appPackageName = "com.example.two",
                appDisplayName = "Example Two",
            )
        )

        assertEquals("com.example.one|com.example.two", draft.appPackageName)
        assertEquals("Example One|Example Two", draft.appName)
        assertEquals("https://github.com/login", draft.url)
        assertTrue(draft.additionalUrls.isEmpty())
    }

    @Test
    fun webFlowOnEntryWithoutUrlUsesTheDomainAsPrimaryUrl() {
        val noUrl = credential.copy(website = "", additionalUrls = emptyList())
        val draft = requireNotNull(
            ActiveVaultAutofillBindingWriter.buildBindingDraft(
                credential = noUrl,
                webDomain = "github.com",
                appPackageName = null,
                appDisplayName = null,
            )
        )

        assertEquals("github.com", draft.url)
        assertTrue(draft.additionalUrls.isEmpty())
    }

    @Test
    fun browserPackageIsNeverBound() {
        val draft = ActiveVaultAutofillBindingWriter.buildBindingDraft(
            credential = credential,
            webDomain = null,
            appPackageName = "com.android.chrome",
            appDisplayName = "Chrome",
        )

        assertNull(draft)
    }
}
