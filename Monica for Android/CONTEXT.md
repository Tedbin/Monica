# KeePass Persistence Context

This context describes the language used for KeePass/KDBX persistence and the Room data derived from it.

## Language

**KDBX write transaction**:
One confirmed business intent applied to one KDBX database from a known base revision to one durable final revision.
_Avoid_: one write per field, UI click (when it is only a draft edit)

**Writer session**:
A serialized opportunity to inspect one database revision, collect related mutations, and commit their combined final state.
_Avoid_: save callback

**Base revision**:
The source revision a write transaction observed and is required to preserve unless an explicit conflict resolution replaces it.
_Avoid_: current snapshot (when the snapshot may be stale)

**Candidate revision**:
The exact encoded KDBX revision a write transaction is attempting to make durable. Recovery may replay its derived work only when this revision is the current source.
_Avoid_: latest revision (which may refer to a later external write)

**Commit intent**:
A durable declaration that one transaction may replace a known base revision with one known candidate revision and may require projection or remote follow-up.
_Avoid_: transaction log entry (it does not make KDBX and Room one atomic store)

**Room projection**:
Room rows derived from KDBX content or metadata for local queries and app workflows; KDBX remains the authoritative KeePass content.
_Avoid_: Room mirror (unless referring to an independently writable backend)

**Remote upload work**:
A revision-specific request to publish a locally committed KDBX revision to its remote source.
_Avoid_: part of the local KDBX write transaction

**Projection recovery ledger**:
Durable coordination state used to decide whether Room projection work is pending, complete, aborted, or conflicted after process death.
_Avoid_: source of truth for KeePass content

**Remote upload outbox**:
Durable, revision-keyed remote upload work that begins only after the candidate KDBX revision is known to be durable.
_Avoid_: synchronous save

**Idempotency key**:
A stable identity for one database revision's remote upload work, used to suppress duplicate enqueue and completion effects.
_Avoid_: transaction id (which identifies the user write, not the remote side effect)

**KDF work profile**:
The password-hardening scheme and cost that must remain stable across an ordinary KDBX save: algorithm/variant UUID, Argon2 version, memory, iterations, parallelism, secret, associated data, or AES-KDF rounds. Semantic profile comparison excludes per-encode salt/seed and encryption-vector rotation, which are normal entropy changes.
_Avoid_: KDF settings (when it is unclear whether fresh entropy is included)

**KDF retuning transaction**:
An explicit, authenticated full re-encryption that replaces one known KDBX base revision with one verified candidate revision using a different KDF work profile.
_Avoid_: settings save, performance optimization

**Authenticated retuning authorization**:
The complete KDBX composite credential has successfully reopened the exact base revision bound to the retuning request; an unlocked Monica session alone is not authorization.
_Avoid_: account authentication, cached unlock state

**Retuning candidate verification**:
The encoded candidate has been reopened with the intended composite credential and its semantic content and requested KDF work profile have been independently checked before replacement.
_Avoid_: encode succeeded

**Metadata settings save**:
An ordinary KDBX write intent that changes database metadata or compression while inheriting the complete decoded cipher and KDF work profile. It is not authorization to change cryptographic work.
_Avoid_: database settings save (when it could imply cryptographic retuning)

**Device KDF recommendation**:
A benchmark result tied to one device, build, backend, and thermal state that may propose a KDF work profile at or above the portable security floor. It does not modify a database by itself.
_Avoid_: automatic KDF migration

**Password detail snapshot**:
The current presentation view of one password entry and its same-project replicas, including each secret's availability state and the entry's custom fields. It is not authoritative KeePass content and is not a persisted record.

**Password detail content plan**:
The ordered set of sections a password detail view may display, derived from the entry's available content, requested order, and feature availability. It is display policy, not persisted KDBX or Room content.
_Avoid_: saved content order, rendered detail, content block list

**Display section**:
One item in a password detail content plan, either fixed in the detail layout or positioned by the user's content order. It names content to render without carrying UI interaction state.
_Avoid_: detail card, content block

**Capability section**:
A display section shown because an available module can perform a meaningful action even when the entry has no existing related content, such as adding a passkey.
_Avoid_: empty section, action button

**Identity verification**:
An explicit confirmation of the unlocked vault user's identity before a sensitive password action; it may use the master password or an enabled biometric prompt.
_Avoid_: account authentication, cached unlock state

**Password deletion outcome**:
The reported result of applying one password deletion request, distinguishing success from a request that did not complete; it does not imply cross-store atomicity.
_Avoid_: delete callback, optimistic deletion

### Storage and backup

**KeePass-only business storage**:
A mode in which KeePass databases are the only persistent destinations for vault business entries. It permits local query projections, recovery coordination, application metadata, and device security storage.
_Avoid_: no local database, KDBX-only files (when auxiliary persistence remains)

**Monica local business store**:
The independent vault destination for business entries not owned by an external database. It is distinct from local data derived from KeePass content.
_Avoid_: Room (when referring only to this business destination)

**Legacy local migration source**:
Previously stored Monica local business content available through a restricted export or migration workflow, rather than as an active vault destination.
_Avoid_: hidden disposable data, local draft vault

**KeePass remote source**:
A provider-backed location for a KDBX database that is treated as a live KeePass database, rather than as an application backup archive.
_Avoid_: cloud backup (when referring to a Monica backup archive)

**Application cloud backup**:
An archive of Monica application data stored through a cloud provider; it is separate from live KeePass database synchronization.
_Avoid_: KeePass remote source

### Login authenticators

**Login-owned OTP**:
An authenticator belonging to one login entry, sharing that entry's identity and lifecycle. Viewing it in the authenticator list does not make it a separate authenticator.
_Avoid_: bound authenticator (when it implies two independently owned records)

**Standalone authenticator**:
An authenticator that exists independently of a login entry.
_Avoid_: unbound copy (when it is an independently owned authenticator)

**Authenticator inventory**:
The read-only projection that resolves stored authenticator rows against login owners, selects one visible row per owner, and reports identity conflicts without decrypting or persisting.
_Avoid_: authenticator cache (when it implies persistence)

### Vault access

**KDBX composite credential**:
The complete combination of password and/or key-file material required by a particular KDBX database. A password alone is not the complete credential when that database also requires a key file.
_Avoid_: app master password, master key (when referring to user-supplied credentials)

**Credential-constrained vault access**:
The security requirement that, outside a valid unlocked session, device-held caches and device keys alone cannot grant access to vault secrets without the complete KDBX composite credential or an explicitly enabled quick-unlock exception.
_Avoid_: hidden login screen, device-encrypted cache (neither establishes this requirement)

**Vault home**:
The Monica password list and its existing category views, scoped to the selected KDBX database after unlock. Native KeePass group browsing is an auxiliary view of that same database, not a separate vault.
_Avoid_: database picker, native browser (when referring to the default home)

**Active vault**:
The single KDBX database selected for normal browsing and business operations. Selecting another vault does not delete the previous file or its historical registration, and does not permit concurrent access to both.
_Avoid_: only database file, merged vault

**Vault session**:
The main-process, in-memory authorization for one active vault: the live session handle, its leases, its lock generation and the credential hand-off for one in-flight write. It is not a content store, not a credential store and not an IPC transport.
_Avoid_: vault runtime (when referring to the contract), login session

**Vault content write**:
One confirmed create, update or delete of vault content — an entry, an attachment, a passkey or a Steam account — committed through the active vault session to a durable KDBX revision, including lease acquisition, identity resolution, read-back verification and session rebase. It is not a Room staging row and not a storage-target selection.
_Avoid_: save callback, local draft save

**Legacy KDBX entry write port**:
The typed seam the legacy password editor uses to upsert, update and delete KDBX entries while keeping its own compatibility field mapping and Room projection. It is distinct from the active-vault content write seam.
_Avoid_: compatibility bridge (when referring to the seam), VaultContentWrite (for legacy saves)

**Vault content**:
All entry content, including titles, usernames, URLs, group names, notes, custom fields, OTP material, attachments, and exportable private keys. It excludes the minimal database and key-file location metadata retained for selecting and opening a vault.
_Avoid_: passwords only, non-sensitive entry metadata (when referring to titles or usernames)

### Notes and sharing

**KeePass note**:
A standalone note entry stored in the local KeePass database, separate from a password entry's own remarks.
_Avoid_: password remarks

**Password-linked note**:
A legacy Monica-side association between a password entry and a standalone KeePass note, stored in `boundNoteId`; it is distinct from the entry's remarks and is not part of KeePass's entry model. This branch disables creating, viewing, filtering, and changing the association while preserving existing IDs during unrelated edits.
_Avoid_: password note (ambiguous)

**Password remarks**:
Free-form text stored directly on a password entry, not a reference to a standalone note.
_Avoid_: linked note

**Bitwarden Send**:
A shareable text or file object provided through Bitwarden, separate from local KeePass notes.
_Avoid_: KeePass note, password-linked note
