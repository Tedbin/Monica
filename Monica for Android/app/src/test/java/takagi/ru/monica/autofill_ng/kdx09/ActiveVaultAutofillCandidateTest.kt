package takagi.ru.monica.autofill_ng.kdx09

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillMatchConfig
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSessionManager
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillStartResult
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultAutofillCandidateTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun manager(harness: Kdx09Harness) =
        ActiveVaultAutofillSessionManager(harness.access, clock = harness.clock)

    @Test
    fun candidatesContainMetadataOnlyAndExcludeOtherContentKinds() {
        val harness = Kdx09Harness(folder)
        val started = manager(harness).begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = "Example App",
            fieldSignatureKey = "sig",
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

        assertEquals(1, started.candidates.size)
        val candidate = started.candidates.single()
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, candidate.title)
        assertEquals(Kdx05aFixture.PASSWORD_USER, candidate.userNameHint)
        assertEquals("PASSWORD", candidate.typeLabel)
        assertEquals("READY", candidate.availability)
        assertEquals(harness.passwordIdentity(), candidate.identity)
        assertEquals(Kdx05aFixture.DATABASE_ID, candidate.databaseId)
        assertEquals(1, started.matched.size)
        assertEquals(candidate.identity, started.matched.single().identity)

        val rendered = buildString {
            append(started.candidates)
            started.candidates.forEach {
                append(it.title)
                append(it.userNameHint)
                append(it.website)
                append(it.groupPath)
            }
        }
        assertFalse(rendered.contains(Kdx05aFixture.PASSWORD_SECRET))
        assertFalse(rendered.contains(Kdx05aFixture.TOTP_SEED))
        assertFalse(rendered.contains(Kdx05aFixture.NOTE_BODY))
    }

    @Test
    fun recycledEntriesAreExcludedFromCandidates() {
        val harness = Kdx09Harness(folder)
        harness.lock()
        harness.movePasswordToRecycleBin()
        harness.open()

        val started = manager(harness).begin(
            packageName = "com.example.app",
            webDomain = "login.example.invalid",
            appDisplayName = "Example App",
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

        assertTrue(started.candidates.isEmpty())
        assertTrue(started.matched.isEmpty())
    }

    @Test
    fun metadataSearchNeverMatchesSecretValues() {
        val harness = Kdx09Harness(folder)
        val started = manager(harness).begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

        fun search(needle: String) = started.candidates.filter {
            it.title.contains(needle, true) ||
                it.userNameHint.contains(needle, true) ||
                it.website.contains(needle, true)
        }

        assertEquals(1, search("KDX05A_ACTIVE_USER").size)
        assertTrue(search(Kdx05aFixture.PASSWORD_SECRET).isEmpty())
        assertTrue(search(Kdx05aFixture.TOTP_SEED).isEmpty())
        assertTrue(search(Kdx05aFixture.NOTE_BODY).isEmpty())
    }

    @Test
    fun additionalUrlFieldsParticipateInMatching() {
        val harness = Kdx09Harness(
            folder,
            additionalUrl = "https://secondary.example.invalid/login",
        )
        val started = manager(harness).begin(
            packageName = "com.example.app",
            webDomain = "secondary.example.invalid",
            appDisplayName = "Example App",
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

        assertTrue(
            "candidate must expose every KDBX URL, not only the standard URL field",
            started.candidates.single().website.contains("secondary.example.invalid"),
        )
        assertEquals(1, started.matched.size)
    }

    @Test
    fun packageAndHostMatchingPreserveExistingRules() {
        val harness = Kdx09Harness(folder)
        fun matched(
            packageName: String,
            webDomain: String?,
            config: ActiveVaultAutofillMatchConfig = ActiveVaultAutofillMatchConfig(),
        ): Int {
            val result = manager(harness).begin(
                packageName = packageName,
                webDomain = webDomain,
                appDisplayName = "Example App",
                fieldSignatureKey = null,
                config = config,
            ) as ActiveVaultAutofillStartResult.Started
            return result.matched.size
        }

        assertEquals(1, matched("com.example.app", null))
        assertEquals(1, matched("com.example.app", "login.example.invalid"))
        assertEquals(1, matched("com.example.app", "auth.login.example.invalid"))
        assertEquals(1, matched("com.example.app", "other.example.invalid"))
        assertEquals(0, matched("com.example.app", "evil.test"))
        assertEquals(0, matched("com.other.app", null))
        assertEquals(
            0,
            matched(
                "com.example.app",
                "auth.login.example.invalid",
                ActiveVaultAutofillMatchConfig(
                    allowSubdomainMatch = false,
                    allowBaseDomainMatch = false,
                ),
            ),
        )
        assertEquals(
            0,
            matched(
                "com.example.app",
                null,
                ActiveVaultAutofillMatchConfig(allowPackageMatch = false),
            ),
        )
        assertEquals(
            0,
            matched(
                "com.example.app",
                null,
                ActiveVaultAutofillMatchConfig(maxSuggestions = 0),
            ),
        )
    }
}
