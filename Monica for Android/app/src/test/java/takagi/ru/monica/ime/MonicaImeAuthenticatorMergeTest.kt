package takagi.ru.monica.ime

import org.junit.Assert.assertEquals
import org.junit.Test
import takagi.ru.monica.data.ImePasswordRow

class MonicaImeAuthenticatorMergeTest {

    private fun sampleImePassword(
        id: Long = 1L,
        title: String = "GitHub",
        username: String = "alice",
        keepassDatabaseId: Long? = 1L,
        keepassEntryUuid: String? = "entry-uuid-1",
        authenticatorKey: String = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP"
    ) = ImePasswordRow(
        id = id,
        title = title,
        username = username,
        website = "https://github.com",
        password = "password",
        appName = "GitHub",
        appPackageName = "com.github.android",
        isFavorite = false,
        authenticatorKey = authenticatorKey,
        keepassDatabaseId = keepassDatabaseId,
        keepassEntryUuid = keepassEntryUuid,
        mdbxDatabaseId = null,
        bitwardenVaultId = null,
        hasCustomFields = false
    )

    private fun sampleImeAuthEntry(
        id: Long,
        title: String = "GitHub",
        issuer: String = "GitHub",
        accountName: String = "alice",
        boundPasswordId: Long? = null,
        secretFingerprint: String? = "fingerprint-secret-1",
        keepassDatabaseId: Long? = 1L,
        keepassEntryUuid: String? = "entry-uuid-1"
    ) = MonicaImeAuthenticatorEntry(
        id = id,
        title = title,
        issuer = issuer,
        accountName = accountName,
        code = "123456",
        remainingSeconds = 25,
        isFavorite = false,
        sourceLabel = "KeePass",
        keepassDatabaseId = keepassDatabaseId,
        boundPasswordId = boundPasswordId,
        secretFingerprint = secretFingerprint,
        keepassEntryUuid = keepassEntryUuid
    )

    @Test
    fun virtualEntryFingerprintDeduplicatesUnboundStoredEntryWithMatchingSecret() {
        // Virtual entry created from PasswordEntry(authenticatorKey)
        val virtualEntry = sampleImeAuthEntry(
            id = -1L,
            boundPasswordId = 1L,
            keepassDatabaseId = 1L,
            secretFingerprint = "sha256-hash-secret",
            issuer = "github",
            accountName = "alice"
        )
        // Stored entry has no boundPasswordId (e.g., historical projection or unlinked row)
        val storedEntry = sampleImeAuthEntry(
            id = 101L,
            boundPasswordId = null,
            keepassDatabaseId = 1L,
            secretFingerprint = "sha256-hash-secret",
            issuer = "github",
            accountName = "alice"
        )

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = listOf(virtualEntry),
            storedEntries = listOf(storedEntry),
            passwordById = mapOf(1L to sampleImePassword(id = 1L))
        )

        assertEquals("Only virtual entry should be retained, stored duplicate must be dropped", 1, merged.size)
        assertEquals(-1L, merged.first().id)
    }

    @Test
    fun twoDifferentKeePassEntriesWithSameSecretAreNotAccidentallyMerged() {
        // Two distinct accounts with the same OTP secret (e.g., personal & work accounts or duplicate entries)
        val virtual1 = sampleImeAuthEntry(
            id = -1L,
            boundPasswordId = 1L,
            keepassDatabaseId = 1L,
            secretFingerprint = "same-shared-secret-hash",
            issuer = "github",
            accountName = "alice"
        )
        val virtual2 = sampleImeAuthEntry(
            id = -2L,
            boundPasswordId = 2L,
            keepassDatabaseId = 1L,
            secretFingerprint = "same-shared-secret-hash",
            issuer = "github",
            accountName = "bob"
        )

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = listOf(virtual1, virtual2),
            storedEntries = emptyList(),
            passwordById = mapOf(
                1L to sampleImePassword(id = 1L, username = "alice"),
                2L to sampleImePassword(id = 2L, username = "bob")
            )
        )

        assertEquals("Both distinct accounts must remain visible even with identical secrets", 2, merged.size)
        assertEquals(setOf(-1L, -2L), merged.map { it.id }.toSet())
    }

    @Test
    fun twoVirtualEntriesWithSameSecretAndSameIssuerAccountAreBothPreserved() {
        // Even if issuer and accountName are both identical/blank, separate password IDs must not hide each other
        val virtual1 = sampleImeAuthEntry(
            id = -10L,
            title = "Entry A",
            boundPasswordId = 10L,
            secretFingerprint = "shared-secret",
            issuer = "",
            accountName = ""
        )
        val virtual2 = sampleImeAuthEntry(
            id = -20L,
            title = "Entry B",
            boundPasswordId = 20L,
            secretFingerprint = "shared-secret",
            issuer = "",
            accountName = ""
        )

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = listOf(virtual1, virtual2),
            storedEntries = emptyList(),
            passwordById = mapOf(
                10L to sampleImePassword(id = 10L, title = "Entry A"),
                20L to sampleImePassword(id = 20L, title = "Entry B")
            )
        )

        assertEquals("Multiple passwords with separate IDs must not collide", 2, merged.size)
        assertEquals(setOf(-10L, -20L), merged.map { it.id }.toSet())
    }

    @Test
    fun storedEntryWithBoundPasswordIdAlreadyInVirtualEntriesIsDeduplicated() {
        val virtual = sampleImeAuthEntry(id = -1L, boundPasswordId = 1L)
        val stored = sampleImeAuthEntry(id = 100L, boundPasswordId = 1L)

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = listOf(virtual),
            storedEntries = listOf(stored),
            passwordById = mapOf(1L to sampleImePassword(id = 1L))
        )

        assertEquals(1, merged.size)
        assertEquals(-1L, merged.first().id)
    }

    @Test
    fun duplicateIndependentStoredEntriesInSameScopeAreDeduplicated() {
        val stored1 = sampleImeAuthEntry(
            id = 101L,
            boundPasswordId = null,
            keepassDatabaseId = 1L,
            secretFingerprint = "fingerprint-xyz",
            issuer = "service",
            accountName = "user"
        )
        val stored2 = sampleImeAuthEntry(
            id = 102L,
            boundPasswordId = null,
            keepassDatabaseId = 1L,
            secretFingerprint = "fingerprint-xyz",
            issuer = "service",
            accountName = "user"
        )

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = emptyList(),
            storedEntries = listOf(stored1, stored2),
            passwordById = emptyMap()
        )

        assertEquals("Duplicate independent stored entries must be collapsed to one", 1, merged.size)
        assertEquals(101L, merged.first().id)
    }

    @Test
    fun independentStoredEntriesInDifferentDatabaseScopesAreNotMerged() {
        val storedDb1 = sampleImeAuthEntry(
            id = 101L,
            boundPasswordId = null,
            keepassDatabaseId = 1L,
            secretFingerprint = "shared-secret",
            issuer = "service",
            accountName = "user"
        )
        val storedDb2 = sampleImeAuthEntry(
            id = 102L,
            boundPasswordId = null,
            keepassDatabaseId = 2L,
            secretFingerprint = "shared-secret",
            issuer = "service",
            accountName = "user"
        )

        val merged = MonicaImeAuthenticatorMerger.mergeCandidateEntries(
            virtualEntries = emptyList(),
            storedEntries = listOf(storedDb1, storedDb2),
            passwordById = emptyMap()
        )

        assertEquals("Same secret in different database scopes must remain distinct", 2, merged.size)
    }
}
