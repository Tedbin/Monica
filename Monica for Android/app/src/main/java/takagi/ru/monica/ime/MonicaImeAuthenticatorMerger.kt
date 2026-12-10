package takagi.ru.monica.ime

import takagi.ru.monica.data.ImePasswordRow

internal object MonicaImeAuthenticatorMerger {
    fun mergeCandidateEntries(
        virtualEntries: List<MonicaImeAuthenticatorEntry>,
        storedEntries: List<MonicaImeAuthenticatorEntry>,
        passwordById: Map<Long, ImePasswordRow>
    ): List<MonicaImeAuthenticatorEntry> {
        val seenBoundPasswordIds = hashSetOf<Long>()
        val seenIndependentFingerprints = hashSetOf<String>()
        val candidateEntries = mutableListOf<MonicaImeAuthenticatorEntry>()

        for (virtual in virtualEntries) {
            val boundId = virtual.boundPasswordId
            if (boundId != null && seenBoundPasswordIds.add(boundId)) {
                candidateEntries.add(virtual)
                val scopeKey = virtual.keepassDatabaseId?.toString() ?: "local"
                val fingerprintKey = listOf(
                    scopeKey,
                    virtual.secretFingerprint.orEmpty(),
                    virtual.issuer.lowercase(),
                    virtual.accountName.lowercase()
                ).joinToString(":")
                if (!virtual.secretFingerprint.isNullOrBlank()) {
                    seenIndependentFingerprints.add(fingerprintKey)
                }
            }
        }

        for (stored in storedEntries) {
            val boundId = stored.boundPasswordId
            if (boundId != null) {
                if (!seenBoundPasswordIds.add(boundId)) {
                    continue
                }
                val boundPassword = passwordById[boundId]
                val effectiveStored = if (boundPassword != null) {
                    stored.copy(
                        keepassDatabaseId = boundPassword.keepassDatabaseId ?: stored.keepassDatabaseId,
                        isFavorite = stored.isFavorite || boundPassword.isFavorite
                    )
                } else {
                    stored
                }
                candidateEntries.add(effectiveStored)
                val scopeKey = effectiveStored.keepassDatabaseId?.toString() ?: "local"
                val fingerprintKey = listOf(
                    scopeKey,
                    effectiveStored.secretFingerprint.orEmpty(),
                    effectiveStored.issuer.lowercase(),
                    effectiveStored.accountName.lowercase()
                ).joinToString(":")
                if (!effectiveStored.secretFingerprint.isNullOrBlank()) {
                    seenIndependentFingerprints.add(fingerprintKey)
                }
            } else {
                val scopeKey = stored.keepassDatabaseId?.toString() ?: "local"
                val fingerprintKey = listOf(
                    scopeKey,
                    stored.secretFingerprint.orEmpty(),
                    stored.issuer.lowercase(),
                    stored.accountName.lowercase()
                ).joinToString(":")
                if (stored.secretFingerprint.isNullOrBlank() || seenIndependentFingerprints.add(fingerprintKey)) {
                    candidateEntries.add(stored)
                }
            }
        }

        return candidateEntries
    }
}
