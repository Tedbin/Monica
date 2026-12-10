package takagi.ru.monica.steam.ui

/**
 * A live single-vault session must not leave the Steam page empty forever after
 * a transient read failure (vault rebase, lease contention, app-lifecycle
 * race). The session monitor only reloads when the bound database changes, so
 * an unchanged database id with no successful load needs its own retry.
 */
internal fun shouldRecoverActiveVaultList(
    isSingleVault: Boolean,
    storageDatabaseId: Long?,
    boundDatabaseId: Long?,
    loadedDatabaseId: Long?,
    accountsEmpty: Boolean,
    loading: Boolean,
    nowMillis: Long,
    nextAttemptAtMillis: Long,
): Boolean {
    if (!isSingleVault) return false
    val databaseId = storageDatabaseId ?: return false
    if (boundDatabaseId != databaseId) return false
    if (!accountsEmpty || loading) return false
    if (loadedDatabaseId == databaseId) return false
    return nowMillis >= nextAttemptAtMillis
}

/** Bounded exponential backoff: 2s, 4s, 8s, 16s, 32s, then 60s. */
internal fun activeVaultRecoveryDelayMillis(attempts: Int): Long {
    val base = ACTIVE_VAULT_RECOVERY_BASE_DELAY_MS shl attempts.coerceIn(0, 5)
    return base.coerceAtMost(ACTIVE_VAULT_RECOVERY_MAX_DELAY_MS)
}

private const val ACTIVE_VAULT_RECOVERY_BASE_DELAY_MS = 2_000L
private const val ACTIVE_VAULT_RECOVERY_MAX_DELAY_MS = 60_000L
