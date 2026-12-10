package takagi.ru.monica.keepass

import java.util.Date
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.PasswordHistoryEntry
import takagi.ru.monica.utils.PasswordWebsiteCodec

/**
 * Converts KDX-05-A metadata rows into the existing list-card model.
 *
 * The produced entry is metadata-only: password, notes and authenticator
 * material stay empty, and the id is a negative presentation handle. It is not
 * a Room row and must never be passed to a write path.
 */
internal object ActiveVaultPasswordProjection {
    fun toListEntry(
        row: ActiveVaultContentIndexRow,
        notePreview: String = "",
    ): PasswordEntry {
        val handle = ActiveVaultPresentationIdentity.handleFor(row.uiKey)
        val iconType = when {
            row.customIconUuid != null -> "CUSTOM"
            row.url.isNotBlank() -> "WEBSITE_FAVICON"
            else -> "NONE"
        }
        val timestamp = row.lastModificationTimeMillis.takeIf { it > 0 }
            ?: row.creationTimeMillis.takeIf { it > 0 }
            ?: 0L
        val urls = row.urls.ifEmpty {
            listOf(row.url).filter { it.isNotBlank() }
        }
        return PasswordEntry(
            id = handle,
            title = row.title,
            website = PasswordWebsiteCodec.encode(urls),
            username = row.subtitle,
            password = "",
            notes = notePreview,
            createdAt = Date(row.creationTimeMillis),
            updatedAt = Date(timestamp),
            isFavorite = row.isFavorite,
            isGroupCover = row.isGroupCover,
            appName = row.appName,
            appPackageName = row.appPackageName,
            customIconType = iconType,
            keepassDatabaseId = row.id.databaseId,
            keepassGroupPath = row.groupPath,
        )
    }

    /**
     * Binding candidates additionally carry the durable KDBX UUID. The id stays
     * a presentation handle and must not be used as a Room primary key.
     */
    fun toBindingCandidate(row: ActiveVaultContentIndexRow): PasswordEntry =
        toListEntry(row).copy(keepassEntryUuid = row.id.nativeUuid)

    /**
     * Converts KDBX history snapshots into the existing detail-history row model.
     *
     * IDs are deterministic negative presentation handles, never Room primary keys,
     * and the parent entry keeps its own negative handle.
     */
    fun toHistoryEntries(
        entry: ActiveVaultEntry,
        entryHandle: Long,
    ): List<PasswordHistoryEntry> = entry.history.mapIndexed { index, snapshot ->
        PasswordHistoryEntry(
            id = ActiveVaultPresentationIdentity.handleFor(
                "${entry.uuid}:history:$index:${snapshot.lastUsedAtMillis}"
            ),
            entryId = entryHandle,
            password = snapshot.password,
            lastUsedAt = Date(snapshot.lastUsedAtMillis),
        )
    }

    /** Detail-only labels/values; internal Monica/KeePass markers are hidden. */
    fun visibleCustomFields(entry: ActiveVaultEntry): List<Pair<String, String>> =
        entry.customFields.entries
            .asSequence()
            .filter { (name, _) -> name.isNotBlank() }
            .filterNot { (name, _) -> isInternalField(name) }
            .filterNot { (name, _) -> isUrlField(name) }
            .sortedBy { (name, _) -> name.lowercase() }
            .map { (name, value) -> name to value }
            .toList()

    private fun isUrlField(name: String): Boolean =
        KeePassUrlCodec.isAdditionalUrlField(name) ||
            name.equals("URL", ignoreCase = true)

    private fun isInternalField(name: String): Boolean =
        name.startsWith("Monica", ignoreCase = true) ||
            name.startsWith("KPEX_", ignoreCase = true) ||
            name.startsWith("_etm_", ignoreCase = true) ||
            name.startsWith("__monica_", ignoreCase = true) ||
            name.equals("boundNoteId", ignoreCase = true) ||
            name.equals(ActiveVaultContentFields.FIELD_APP_NAME, ignoreCase = true) ||
            name.equals(ActiveVaultContentFields.FIELD_APP_PACKAGE_NAME, ignoreCase = true) ||
            KeePassTotpCodec.isOtpField(name)
}
