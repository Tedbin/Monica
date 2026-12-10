package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.PasswordUrlRules

class ActiveVaultAutofillMatcherTest {

    private fun candidate(
        website: String,
        rules: List<PasswordUrlRules.Rule> = emptyList(),
    ) = ActiveVaultAutofillCandidate(
        identity = "identity",
        databaseId = 1L,
        nativeUuid = "uuid",
        title = "Example",
        userNameHint = "user",
        website = website,
        groupPath = "",
        urlRules = rules,
    )

    @Test
    fun explicitNeverRuleSuppressesCandidateOnMatchingHost() {
        val result = ActiveVaultAutofillMatcher.rank(
            candidates = listOf(
                candidate(
                    website = "https://login.example.invalid",
                    rules = listOf(
                        PasswordUrlRules.Rule(
                            "https://login.example.invalid",
                            PasswordUrlRules.Mode.NEVER,
                        )
                    ),
                )
            ),
            packageName = "com.example.app",
            webDomain = "login.example.invalid",
            appDisplayName = "Example App",
            config = ActiveVaultAutofillMatchConfig(),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun hostRuleMatchesSecondaryUrl() {
        val result = ActiveVaultAutofillMatcher.rank(
            candidates = listOf(
                candidate(
                    website = "https://primary.example.invalid",
                    rules = listOf(
                        PasswordUrlRules.Rule(
                            "https://primary.example.invalid",
                            PasswordUrlRules.Mode.DEFAULT,
                        ),
                        PasswordUrlRules.Rule(
                            "https://secondary.example.invalid",
                            PasswordUrlRules.Mode.HOST,
                        ),
                    ),
                )
            ),
            packageName = "com.example.app",
            webDomain = "secondary.example.invalid",
            appDisplayName = "Example App",
            config = ActiveVaultAutofillMatchConfig(),
        )

        assertEquals(1, result.size)
    }

    @Test
    fun defaultRuleStillMatchesThePrimaryHost() {
        val result = ActiveVaultAutofillMatcher.rank(
            candidates = listOf(
                candidate(
                    website = "https://login.example.invalid",
                    rules = listOf(
                        PasswordUrlRules.Rule(
                            "https://login.example.invalid",
                            PasswordUrlRules.Mode.DEFAULT,
                        )
                    ),
                )
            ),
            packageName = "com.example.app",
            webDomain = "login.example.invalid",
            appDisplayName = "Example App",
            config = ActiveVaultAutofillMatchConfig(),
        )

        assertEquals(1, result.size)
    }
}
