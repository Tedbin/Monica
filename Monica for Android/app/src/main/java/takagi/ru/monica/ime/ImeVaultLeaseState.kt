package takagi.ru.monica.ime

import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry

internal data class ImeVaultLeaseSnapshot(
    val generation: Long,
    val databaseId: Long,
    val databaseName: String,
    val leaseId: String,
    val panel: ActiveVaultPanel,
    val expiresAtMillis: Long,
    val entries: List<ActiveVaultEntry> = emptyList(),
    val panelEntries: List<ActiveVaultPanelEntry> = emptyList(),
)

/**
 * Lease-backed cache for the migrated IME vault panels.
 *
 * Every request starts a new generation, and a stale worker result can never
 * republish metadata after a lock, disconnect, expiry or database switch. The
 * snapshot expires on its own even if no further read arrives.
 */
internal class ImeVaultLeaseState(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var generation: Long = 0L
    private var snapshot: ImeVaultLeaseSnapshot? = null

    fun beginRequest(): Long = synchronized(this) {
        generation += 1L
        snapshot = null
        generation
    }

    fun currentGeneration(): Long = synchronized(this) { generation }

    fun publish(
        generationAtStart: Long,
        databaseId: Long,
        databaseName: String,
        leaseId: String,
        panel: ActiveVaultPanel,
        expiresAtMillis: Long,
        entries: List<ActiveVaultEntry> = emptyList(),
        panelEntries: List<ActiveVaultPanelEntry> = emptyList(),
        now: Long = clock(),
    ): Boolean = synchronized(this) {
        if (generationAtStart != generation || now >= expiresAtMillis) return@synchronized false
        snapshot = ImeVaultLeaseSnapshot(
            generation = generationAtStart,
            databaseId = databaseId,
            databaseName = databaseName,
            leaseId = leaseId,
            panel = panel,
            expiresAtMillis = expiresAtMillis,
            entries = entries,
            panelEntries = panelEntries,
        )
        true
    }

    fun snapshot(now: Long = clock()): ImeVaultLeaseSnapshot? = synchronized(this) {
        val current = snapshot ?: return@synchronized null
        if (now >= current.expiresAtMillis) {
            snapshot = null
            generation += 1L
            return@synchronized null
        }
        current
    }

    fun hasActiveLease(now: Long = clock()): Boolean = snapshot(now) != null

    fun clear() = synchronized(this) {
        generation += 1L
        snapshot = null
    }
}
