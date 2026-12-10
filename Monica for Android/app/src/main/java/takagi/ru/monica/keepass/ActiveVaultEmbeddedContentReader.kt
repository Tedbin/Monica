package takagi.ru.monica.keepass

import takagi.ru.monica.data.model.EmbeddedWalletContent
import takagi.ru.monica.notes.domain.NoteContentCodec

/**
 * Read-only embedded child content for the active-vault detail surface.
 *
 * The identity is the KDX-05-B child key (parent UUID plus
 * `#hex("embedded-note:note")`). Embedded writes are out of scope for
 * KDX-08-A; this reader only decodes what the parent entry already contains and
 * never falls back to the parent body or a legacy row.
 */
internal class ActiveVaultEmbeddedContentReader(
    authority: ActiveVaultAccessAuthority,
) {
    private val relations = ActiveVaultRelationResolver(authority)

    fun embeddedNotes(
        lease: ActiveVaultLease,
        parent: ActiveVaultEntry,
    ): ActiveVaultReadResult<List<ActiveVaultEmbeddedNoteView>> {
        val raw = parent.customFields[EMBEDDED_NOTE_FIELD]
        if (raw.isNullOrBlank()) {
            return ActiveVaultReadResult.Success(emptyList())
        }
        val relation = ActiveVaultRelationMapping.child(
            databaseId = parent.databaseId,
            parentUuid = parent.uuid,
            childKind = ActiveVaultChildKind.EMBEDDED_NOTE,
            localKey = EMBEDDED_NOTE_LOCAL_KEY,
        ) ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
        when (relations.resolve(lease, relation.id.uiKey)) {
            is ActiveVaultReadResult.Failure ->
                return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            is ActiveVaultReadResult.Success -> Unit
        }
        val snapshot = when (val read = EmbeddedWalletContent.read(raw)) {
            is EmbeddedWalletContent.ReadResult.Available -> read.snapshot
            else -> return ActiveVaultReadResult.Success(emptyList())
        }
        if (snapshot.kind != EmbeddedWalletContent.Kind.NOTE) {
            return ActiveVaultReadResult.Success(emptyList())
        }
        val body = NoteContentCodec.decode(
            itemData = snapshot.itemData.toString(),
            fallbackNotes = snapshot.notes,
        ).content
        return ActiveVaultReadResult.Success(
            listOf(
                ActiveVaultEmbeddedNoteView(
                    uiKey = relation.id.uiKey,
                    title = snapshot.title.ifBlank { parent.title },
                    body = body,
                )
            )
        )
    }

    /**
     * Read-only embedded bank-card/document/address content for one parent.
     *
     * Each slot is addressed by the KDX-05-B parent UUID plus
     * `#hex("embedded-wallet:<slot>")`. A slot that is absent or malformed is
     * skipped; it never falls back to the parent entry or to a legacy row.
     * Embedded writes remain out of scope, so no write path exists here.
     */
    fun embeddedWallet(
        lease: ActiveVaultLease,
        parent: ActiveVaultEntry,
    ): ActiveVaultReadResult<List<ActiveVaultEmbeddedWalletView>> {
        val views = mutableListOf<ActiveVaultEmbeddedWalletView>()
        WALLET_SLOTS.forEach { slot ->
            val raw = parent.customFields[slot.field]
            if (raw.isNullOrBlank()) return@forEach
            val relation = ActiveVaultRelationMapping.child(
                databaseId = parent.databaseId,
                parentUuid = parent.uuid,
                childKind = ActiveVaultChildKind.EMBEDDED_WALLET,
                localKey = slot.localKey,
            ) ?: return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
            when (relations.resolve(lease, relation.id.uiKey)) {
                is ActiveVaultReadResult.Failure ->
                    return ActiveVaultReadResult.Failure(ActiveVaultFailure.CorruptedSource)
                is ActiveVaultReadResult.Success -> Unit
            }
            val snapshot = when (val read = EmbeddedWalletContent.read(raw)) {
                is EmbeddedWalletContent.ReadResult.Available -> read.snapshot
                else -> return@forEach
            }
            if (snapshot.kind != slot.kind) return@forEach
            val view = ActiveVaultWalletProjection.viewFromSnapshot(
                kind = slot.contentKind,
                itemData = snapshot.itemData.toString(),
                notes = snapshot.notes,
            ) ?: return@forEach
            views += ActiveVaultEmbeddedWalletView(
                uiKey = relation.id.uiKey,
                title = snapshot.title.ifBlank { parent.title },
                kind = view.kind,
                fields = view.fields,
                notes = view.notes,
            )
        }
        return ActiveVaultReadResult.Success(views)
    }

    private data class WalletSlot(
        val field: String,
        val localKey: String,
        val kind: EmbeddedWalletContent.Kind,
        val contentKind: ActiveVaultContentKind,
    )

    private companion object {
        const val EMBEDDED_NOTE_FIELD = "monica.content.wallet.note"
        const val EMBEDDED_NOTE_LOCAL_KEY = "note"

        val WALLET_SLOTS = listOf(
            WalletSlot(
                field = "monica.content.wallet.bank_card",
                localKey = "bank_card",
                kind = EmbeddedWalletContent.Kind.BANK_CARD,
                contentKind = ActiveVaultContentKind.BANK_CARD,
            ),
            WalletSlot(
                field = "monica.content.wallet.document",
                localKey = "document",
                kind = EmbeddedWalletContent.Kind.DOCUMENT,
                contentKind = ActiveVaultContentKind.DOCUMENT,
            ),
            WalletSlot(
                field = "monica.content.wallet.address",
                localKey = "address",
                kind = EmbeddedWalletContent.Kind.ADDRESS,
                contentKind = ActiveVaultContentKind.BILLING_ADDRESS,
            ),
        )
    }
}