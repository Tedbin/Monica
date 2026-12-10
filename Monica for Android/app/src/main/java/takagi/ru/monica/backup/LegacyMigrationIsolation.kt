package takagi.ru.monica.backup

import java.util.Locale

enum class LegacyEntryKind {
    PASSWORD,
    AUTHENTICATOR,
    CARD_WALLET,
    NOTE,
    PASSKEY,
    TRASH,
    ATTACHMENT,
    OTHER_BUSINESS,
    APP_CONFIG,
    UNKNOWN,
}

data class LegacyArchiveEntry(
    val path: String,
    val bytes: ByteArray,
)

data class LegacyIsolationEntry(
    val path: String,
    val kind: LegacyEntryKind,
    val bytes: ByteArray,
)

data class LegacyIsolationBatch(
    val batchId: String,
    val sourceLabel: String?,
    val receivedAtEpochMs: Long,
    val entries: List<LegacyIsolationEntry>,
)

data class LegacyIsolationReceipt(
    val batchId: String,
    val totalEntries: Int,
    val countsByKind: Map<LegacyEntryKind, Int>,
    val transientOnly: Boolean = true,
)

/**
 * Restricted in-process destination for legacy Monica local business entries.
 *
 * There is intentionally no apply/import method. A future migration-preview UI
 * may read a staged batch and ask the user to move selected items into the
 * active KDBX through the normal write path. Nothing here touches Room or the
 * active vault.
 */
interface LegacyMigrationIsolationChannel {
    fun stage(batch: LegacyIsolationBatch): LegacyIsolationReceipt
}

object LegacyBackupClassifier {
    private val businessKinds = setOf(
        LegacyEntryKind.PASSWORD,
        LegacyEntryKind.AUTHENTICATOR,
        LegacyEntryKind.CARD_WALLET,
        LegacyEntryKind.NOTE,
        LegacyEntryKind.PASSKEY,
        LegacyEntryKind.TRASH,
        LegacyEntryKind.ATTACHMENT,
        LegacyEntryKind.OTHER_BUSINESS,
    )

    fun isBusinessEntry(path: String): Boolean = classify(path) in businessKinds

    fun classify(path: String): LegacyEntryKind {
        val normalized = path.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
        val leaf = normalized.substringAfterLast('/')
        return when {
            normalized.startsWith("monica_config/") ||
                normalized == "monica_config.json" ||
                normalized == "database_export.json" ||
                normalized == "monica_partial_backup.json" ||
                normalized == "categories.json" ||
                normalized == "native_api_tokens.json" ||
                normalized.startsWith("keepass_") -> LegacyEntryKind.APP_CONFIG

            normalized.startsWith("attachments/") -> LegacyEntryKind.ATTACHMENT

            normalized.startsWith("passkeys/") ||
                leaf.startsWith("passkey_") -> LegacyEntryKind.PASSKEY

            normalized.startsWith("trash/") ||
                normalized.contains("/trash/") -> LegacyEntryKind.TRASH

            normalized.contains("/passwords/") ||
                leaf.startsWith("password_") ||
                leaf == "passwords.csv" ||
                leaf == "password_history.json" ||
                leaf.endsWith("_password.csv") -> LegacyEntryKind.PASSWORD

            normalized.contains("/authenticators/") ||
                leaf.startsWith("totp_") ||
                leaf.startsWith("authenticator_") ||
                leaf.endsWith("_totp.csv") -> LegacyEntryKind.AUTHENTICATOR

            normalized.contains("/bank_cards/") ||
                normalized.contains("/documents/") ||
                normalized.contains("/billing_addresses/") ||
                normalized.contains("/payment_accounts/") ||
                leaf.startsWith("bank_card_") ||
                leaf.startsWith("document_") ||
                leaf.startsWith("billing_address_") ||
                leaf.startsWith("payment_account_") ||
                leaf.endsWith("_cards_docs.csv") -> LegacyEntryKind.CARD_WALLET

            normalized.contains("/notes/") ||
                leaf.startsWith("note_") ||
                leaf.endsWith("_notes.csv") -> LegacyEntryKind.NOTE

            leaf.endsWith("_other.csv") ||
                leaf == "secure_items.csv" ||
                leaf == "backup.csv" ||
                leaf == "timeline_history.json" ||
                leaf.endsWith("_generated_history.json") -> LegacyEntryKind.OTHER_BUSINESS

            else -> LegacyEntryKind.UNKNOWN
        }
    }

    fun collectBusinessEntries(entries: List<LegacyArchiveEntry>): List<LegacyIsolationEntry> =
        entries.mapNotNull { entry ->
            val kind = classify(entry.path)
            if (kind in businessKinds) {
                LegacyIsolationEntry(path = entry.path, kind = kind, bytes = entry.bytes)
            } else {
                null
            }
        }

    fun countByKind(entries: List<LegacyIsolationEntry>): Map<LegacyEntryKind, Int> =
        entries.groupingBy { it.kind }.eachCount().toSortedMap(compareBy { it.ordinal })
}

class InMemoryLegacyMigrationIsolationChannel : LegacyMigrationIsolationChannel {
    private val lock = Any()
    private val batches = LinkedHashMap<String, LegacyIsolationBatch>()

    override fun stage(batch: LegacyIsolationBatch): LegacyIsolationReceipt {
        require(batch.entries.isNotEmpty()) { "An empty legacy batch cannot be isolated" }
        require(batch.entries.all { it.kind != LegacyEntryKind.APP_CONFIG && it.kind != LegacyEntryKind.UNKNOWN }) {
            "Only legacy business entries may be isolated"
        }
        synchronized(lock) {
            require(!batches.containsKey(batch.batchId)) { "Duplicate legacy isolation batch" }
            batches[batch.batchId] = batch
        }
        return LegacyIsolationReceipt(
            batchId = batch.batchId,
            totalEntries = batch.entries.size,
            countsByKind = LegacyBackupClassifier.countByKind(batch.entries),
            transientOnly = true,
        )
    }

    /** Restricted preview access for a future migration screen. */
    fun getBatch(batchId: String): LegacyIsolationBatch? = synchronized(lock) { batches[batchId] }

    fun stagedBatchCount(): Int = synchronized(lock) { batches.size }

    /** Wipes in-memory payloads before dropping the batch. */
    fun release(batchId: String) {
        synchronized(lock) {
            batches.remove(batchId)?.entries?.forEach { it.bytes.fill(0) }
        }
    }

    fun clear() {
        synchronized(lock) {
            batches.values.forEach { batch -> batch.entries.forEach { it.bytes.fill(0) } }
            batches.clear()
        }
    }
}
