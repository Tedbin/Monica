package takagi.ru.monica.backup

import java.util.UUID

/**
 * Per-action authorization for plaintext export (T23).
 *
 * A challenge is bound to one exact export plan and expires quickly. The gate
 * only issues an authorization after an explicit identity proof produced by the
 * current user-presence attempt (`BiometricPrompt` or a re-entered master
 * password). Nothing here reads the live unlock session, so an already-open
 * vault can never authorize an export by itself.
 *
 * An authorization is single-use: [consume] rejects a replay even when the same
 * plan is exported twice. Callers must begin a new challenge for every export.
 */
class PlaintextExportIdentityGate(
    private val clock: () -> Long = System::currentTimeMillis,
    private val challengeTtlMillis: Long = 120_000L,
) {
    private class Entry(
        val planFingerprint: String,
        val expiresAtMillis: Long,
        var authorized: Boolean = false,
        var consumed: Boolean = false,
    )

    private val challenges = LinkedHashMap<String, Entry>()

    fun begin(plan: PlaintextExportPlan): PlaintextExportChallenge {
        val now = clock()
        val challenge = PlaintextExportChallenge(
            challengeId = UUID.randomUUID().toString(),
            planFingerprint = plan.fingerprint,
            createdAtMillis = now,
            expiresAtMillis = now + challengeTtlMillis.coerceAtLeast(1L),
        )
        synchronized(this) {
            challenges[challenge.challengeId] = Entry(
                planFingerprint = plan.fingerprint,
                expiresAtMillis = challenge.expiresAtMillis,
            )
        }
        return challenge
    }

    /**
     * Converts a successful identity prompt into a one-export authorization.
     * Returns null for unknown challenges, expired challenges, plan mismatches
     * and challenges that were already authorized or consumed.
     */
    fun authorize(
        challenge: PlaintextExportChallenge,
        plan: PlaintextExportPlan,
        proof: PlaintextExportIdentityProof?,
    ): PlaintextExportAuthorization? {
        if (proof == null || proof.challengeId != challenge.challengeId) return null
        val now = clock()
        synchronized(this) {
            val entry = challenges[challenge.challengeId] ?: return null
            if (entry.authorized || entry.consumed) return null
            if (now >= entry.expiresAtMillis) return null
            if (entry.planFingerprint != plan.fingerprint) return null
            if (challenge.planFingerprint != plan.fingerprint) return null
            entry.authorized = true
        }
        return PlaintextExportAuthorization(
            challengeId = challenge.challengeId,
            planFingerprint = plan.fingerprint,
            issuedAtMillis = now,
            method = proof.method,
        )
    }

    /** Validates and burns one authorization. */
    fun consume(
        authorization: PlaintextExportAuthorization?,
        plan: PlaintextExportPlan,
    ): Boolean {
        if (authorization == null) return false
        return synchronized(this) {
            val entry = challenges[authorization.challengeId] ?: return false
            if (!entry.authorized || entry.consumed) return false
            if (clock() >= entry.expiresAtMillis) return false
            if (authorization.planFingerprint != entry.planFingerprint) return false
            if (plan.fingerprint != entry.planFingerprint) return false
            entry.consumed = true
            true
        }
    }
}
