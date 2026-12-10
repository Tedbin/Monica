Part of: kdbx-write-latency
Type: design specification
Status: resolved (TASK-03A writer/session and TASK-03B recovery/outbox implemented)
Blocked by: 01

## TASK-03A implementation boundary (2026-09-27)

Implemented in `KeePassKdbxService`:

- `executeWriteSession` exposes a transaction id, observed base revision, final
  mutation result and typed commit outcome (`NoChange`, `Committed`, `Conflict`,
  or `Failed` with KDBX durability).
- Existing per-database mutexes remain the writer queue; different database ids
  remain independent and existing sorted multi-database locking is unchanged.
- A source revision is checked before mutation/encode and immediately before
  replacement. Internal replacement retains `.tmp`/`.bak` on promotion failure
  rather than truncating the only valid copy. Commit work is non-cancellable
  once replacement starts; cancellation after encode but before replacement
  discards the candidate.
- Encode invocation observation is available for focused write-count tests.
- Native editor field/presentation/pending-attachment saving and same-database
  passkey binding/rebinding now use one KDBX mutation. Steam marker plus maFile
  attachment was already batched and remains on that path.

Not implemented by TASK-03A: a Room projection recovery ledger/schema, a remote
upload outbox, provider-level SAF compare-and-swap, or physical-device
validation. Room callback failures are reported as `Committed(projectionPending)`
by the session result, but no process-death ledger is claimed.

## TASK-03B implementation boundary (2026-09-27)

- Room v79 adds a minimal `keepass_write_intents` ledger and
  `keepass_remote_upload_outbox`; no existing entity, column, migration,
  `StorageTarget`, Bitwarden stub, or MDBX stub was removed or changed.
- Each intent records transaction/database ids, base/candidate SHA-256 plus size,
  writer-owned projection kind/state, remote state, and a revision-derived
  idempotency key. The same transaction id is queryable after process death.
- Intent and `WAITING_COMMIT` outbox state are written after encode and before
  replacement. Candidate recovery activates pending ChangeSets and upload work;
  base recovery aborts them; an unrelated revision marks both projection and
  remote work conflicted and never replays candidate data.
- Replayable writer-owned projections are the callbacks TASK-03A actually owned:
  `LocalKeePassDatabase.entryCount` and database metadata/KDF settings. They run
  with ledger completion in one Room transaction, so retry is idempotent.
  Page-owned password/secure-item/passkey compatibility indexing remains in its
  existing ViewModel/repository paths and is not claimed as consolidated.
- Local KDBX replacement no longer performs network I/O. The outbox-driven worker
  retains the existing per-database upload mutex, pending ChangeSet planner,
  remote version preconditions, rebase/conflict path, verification, and retry
  behavior. Newer durable revisions supersede older queued revisions.
- Before retrying a remote write, the worker compares the complete remote
  revision with the candidate. An exact match completes the outbox without a
  duplicate upload, covering death after remote persistence but before Room
  completion.
- Focused JVM tests exercise intent/base cancellation, candidate and unknown
  revision recovery, repeat projection/outbox finalization, enqueue dedupe,
  retry/conflict/completion, and newer-revision supersession. An Android
  migration test covers v78→v79 table/index/cascade creation and passed 1/1 on
  the connected x86_64 emulator. The focused JVM suite and
  `compileDebugKotlin --console=plain` also passed. No physical-device
  validation is claimed.

## Decision

One **KDBX write transaction** is one explicit user-confirmed business intent
against one KDBX database: it starts from an observed base revision, applies all
related changes to one final immutable `KeePassDatabase`, and commits at most
one encoded artifact for that database. UI keystrokes and draft edits are not
transactions. A no-op produces no encode. A transaction may change many entries,
fields, binaries, and related Room rows, but callers cannot cause nested writes
from inside it.

Examples:

- Saving an entry editor commits its scalar fields, custom fields, presentation
  properties, and selected attachments together. Adding/removing several custom
  fields while editing is one save, not one write per field. A direct
  add/delete action from a detail screen is one transaction per confirmed
  action.
- Binding or rebinding a passkey updates the old and new password-side binding
  metadata and any KeePass-compatible passkey record in one KDBX transaction
  when those records belong to the same database. Its Room rows are finalized
  as the corresponding projection step.
- Saving a Steam token and its maFile attachment, marker custom field, and old
  attachment cleanup is one transaction. Attachment previews/cache files are
  derived artifacts and must not trigger another KDBX encode.
- A multi-entry import, delete, move-within-database, or batch edit applies all
  changes to one evolving database value and encodes once. Independent user
  confirmations remain independent transactions.
- Cross-database moves are not atomic across files. Acquire database locks in
  ascending ID order; commit the target and source as separately reported
  transactions (at most one encode per changed database), retaining the
  existing explicit compensation/recovery behavior. Never claim a global
  rollback after only one side is durable.

This decision reduces duplicate full KDBX rewrites; it does not make one full
KDBX encode incremental or guarantee a two-second save.

## Source evidence

All references below are to the current `no-bitwarden` worktree. These describe
existing behavior, not implementation of the proposed interface.

### Writer and mutation scope

- The companion object owns process-level per-database mutation mutexes and
  distinct load/upload mutex maps; its comment states that different databases
  can queue independently and multi-database operations lock in ID order
  ([`KeePassKdbxService.kt`](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L626-L690)).
- `mutateDatabase` acquires the mutation mutex before cache lookup/load, builds
  one `MutationPlan`, calls `writeDatabase` once, runs `afterWrite`, then
  returns. The lock therefore spans read-modify-write through the Room callback
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7463-L7490)).
- `MutationPlan` contains one final `updatedDatabase`, result, optional remote
  callback, and optional `afterWrite`; it is not a public multi-operation
  session or typed commit result ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L859-L864)).
- The loaded database contains its source revision, ETag, and last-modified
  metadata ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7498-L7535)).
- Mutexes are process-local. The code sorts multi-database locks, but there is
  no evidence of cross-process file locking. Require/verify FIFO fairness at
  the writer interface rather than assuming it from the current call sites.

### Encode, revision, and replacement

- `writeDatabase` calls `encodeDatabaseArtifact` once and passes that same
  artifact to `writeDatabaseArtifact`; the artifact includes a revision
  calculated from encoded bytes ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7980-L8004), [source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8806-L8815)). This is the concrete invariant the new session should preserve.
- `encodeKeePassDatabaseArtifactFile` closes the encoded output and derives
  `KeePassSourceRevision` from the finished artifact ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L286-L294)); revision must identify the exact bytes committed, not a second encode.
- Internal-file writes stage a sibling `.tmp`, flush and `fd.sync`, rename the
  previous target to `.bak`, then rename the temp. If rename fails, current
  code copies bytes directly to the target; backup deletion follows the write
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8844-L8899)). This fallback is not a strict atomic replacement and startup recovery for an interrupted rename sequence is not established.
- SAF/external writes compare the current source revision with the expected
  revision before output, create a recovery copy, write through the provider,
  re-read and verify the target revision, and attempt a verified restore on
  failure; a failed restore retains the recovery copy
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8920-L8968)). Provider writes are not shown to be atomic; there remains a time-of-check/time-of-use window after revision check.
- `mutateDatabase` supplies the loaded revision to the write path. The visible
  stale-source check is in `writeExternal`; no equivalent re-read/check is
  visible in `writeInternal`. Preventing another process/editor from replacing
  an internal file while encode runs is therefore a required addition, not a
  current guarantee.

### Room, caller workflows, and repeated writes

- The KDBX service's ordinary read projection recalculates
  `LocalKeePassDatabase.entryCount`; selected mutation callbacks update it after
  KDBX persistence ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1537-L1595), [source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1660-L1669)). It does not atomically update every `PasswordEntry`/`SecureItem` projection as part of `mutateDatabase`.
- `mutateDatabase` invokes `afterWrite` only after `writeDatabase` returns, but
  catches and rethrows an `afterWrite` failure as a mutation failure without
  rolling back the already durable KDBX file ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7473-L7488)). Therefore an error result can currently be ambiguous to a caller unless it separately checks durable revision.
- Legacy KDBX indexing refreshes password, custom-field, history, TOTP, passkey,
  note, and card projections through separate DAO/repository operations, then
  marks the revision indexed. The projection index gate is in memory, so a
  process restart makes the next relevant refresh stale and eligible for
  reconciliation; there is no durable revision/projection ledger or universal
  immediate refresh established. See [`PasswordViewModel.kt`](../../../app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt#L1623-L1664), [`KeePassProjectionIndexGate.kt`](../../../app/src/main/java/takagi/ru/monica/keepass/KeePassProjectionIndexGate.kt#L17-L53), and service refresh decision ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L3211-L3239)).
- Passkey refresh scans databases, syncs imported rows and repairs password
  links before marking the revision indexed ([`PasskeyViewModel.kt`](../../../app/src/main/java/takagi/ru/monica/viewmodel/PasskeyViewModel.kt#L438-L466)); repository reconciliation deletes stale records and inserts/retains current rows through separate DAO calls ([`PasskeyRepository.kt`](../../../app/src/main/java/takagi/ru/monica/repository/PasskeyRepository.kt#L274-L303)). No transaction spanning the complete imported snapshot is established.
- `commitMirrorThenRoom` is a separate helper: it commits the remote mirror,
  then Room, and attempts mirror rollback on failure; it is not an atomic
  KDBX+Room transaction ([`MdbxMutationConsistency.kt`](../../../app/src/main/java/takagi/ru/monica/repository/MdbxMutationConsistency.kt#L20-L43)). Do not use it as evidence that KDBX and Room already share a transaction.
- Password custom fields can be applied within `updatePasswordEntry`; the
  batch password API evolves a single database and emits one plan
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1614-L1722)).
- `PasskeyBindingCoordinator.bind` batches old/new password binding updates,
  but subsequently updates the passkey record via a separate executor/Room
  path. Its compensation can issue another password-side write
  ([`PasskeyBindingCoordinator.kt`](../../../app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt#L83-L153), [source](../../../app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt#L246-L253)). This is a concrete user action that may currently write the same KDBX more than once.
- `SteamKeePassAccountStore` composes marker field plus maFile attachment and
  calls `upsertPasswordEntriesWithAttachments` once for the account batch
  ([`SteamKeePassAccountStore.kt`](../../../app/src/main/java/takagi/ru/monica/steam/data/SteamKeePassAccountStore.kt#L136-L164)); the service applies entry and binary changes to one working database and emits one plan ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L3695-L3804)). This is the existing positive batching example.
- `KeePassNativeEntrySaveCoordinator` has split paths: editing an entry can
  save fields/presentation then attachments in another call; creation can save
  creation first and optional presentation next
  ([`KeePassNativeEntrySaveCoordinator.kt`](../../../app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeEntrySaveCoordinator.kt#L61-L145)). The editor's user-visible Save should become one transaction.
- Attachment execution commits KDBX before writing encrypted local preview/cache
  material; cache failure does not roll back the KDBX attachment
  ([`KeePassAttachmentExecutor.kt`](../../../app/src/main/java/takagi/ru/monica/attachments/executor/KeePassAttachmentExecutor.kt#L90-L153)). The location and atomicity of every Room attachment-row update remain to be confirmed.

## Proposed writer interface

Prefer one deep writer module at the existing KDBX write seam. Callers submit a
business command and learn only the base revision, transaction identity, and
typed result; they do not manage encoding, files, locks, backups, or projection
recovery themselves. The following is illustrative Kotlin pseudocode, not an
implemented API:

```kotlin
suspend fun <T> executeWrite(
    databaseId: Long,
    transactionId: TransactionId,
    expectedBase: KeePassSourceRevision,
    command: WriteSession.() -> T
): WriteCommit<T>

interface WriteSession {
    val baseRevision: KeePassSourceRevision
    fun updateEntry(id: EntryId, change: EntryChange)
    fun updateEntries(changes: List<EntryChange>)
    fun putAttachment(entryId: EntryId, attachment: AttachmentChange)
    fun updatePasskeyBinding(change: PasskeyBindingChange)
    fun stageProjection(change: ProjectionChange)
}

sealed interface WriteCommit<out T> {
    data class Committed<T>(
        val value: T,
        val revision: KeePassSourceRevision,
        val projection: ProjectionState,
        val remote: RemoteQueueState
    ) : WriteCommit<T>
    data class Conflict(val expected: KeePassSourceRevision, val actual: KeePassSourceRevision?) : WriteCommit<Nothing>
    data class Failed(val stage: CommitStage, val durableState: DurableState, val cause: Throwable) : WriteCommit<Nothing>
}
```

The production form should be smaller than this sketch: a single command
interface/result family with a private session builder is preferable to a
public bag of setters. The callback is synchronous and side-effect-free while
the lock is held. Read credentials, attachment bytes, and UI input before
admission; do no network call, prompt, or reentrant writer call inside it. The
`executeWrite` invocation is the transaction; the writer commits once after the
command returns successfully, so callers cannot commit the same session twice.
Apply each list operation to one evolving `KeePassDatabase`; invoke
`encodeDatabaseArtifact` once in the writer's commit phase. Reuse that exact artifact for
revision validation, replacement, verification, and any required remote queue
payload. Do not re-encode for a preview, Room projection, or remote enqueue.

Example intent:

```kotlin
writer.executeWrite(dbId, txId, observedRevision) {
    updateEntries(oldBindingRemoval + newBindingAddition)
    updatePasskeyBinding(passkeyRecordChange)
    stageProjection(passwordRows + passkeyRow)
}.also { result -> renderCommitState(result) }
```

Guarantees: zero encodes for a validated no-op; otherwise no more than one
complete KDBX encode per changed database transaction; one immutable final
candidate; explicit stale-base conflict; result identifies whether KDBX is
durable, Room projection is pending, and remote upload is pending. A caller
cancelled after commit has begun can query the transaction ID to resolve its
outcome.

### Queue and stale-write rules

- One FIFO writer queue per database. Admission orders requests; the owner holds
  the database writer from fresh base validation through KDBX durable commit
  and durable recording of projection/remote work. Keep different database
  queues independent. Existing distinct global decode serialization may still
  constrain cold loads and should be measured separately.
- Bind the session to the exact `expectedBase` revision observed by the user
  action. Re-read/validate the current source under the queue before mutation,
  and validate it again immediately before replacement. On mismatch return
  `Conflict`, do not merge or overwrite implicitly, and do not start encode if
  the mismatch is already known. A changed source detected after encode still
  rejects that artifact and preserves the external version.
- Internal source revision checks must cover the current file immediately
  before replacement. Use same-directory temp + fsync, atomic rename where
  supported, retain the old version until the new file is verified, and recover
  `.tmp/.bak` states on startup. Never fall back to truncating the only current
  copy when atomic promotion fails; report failure and retain recoverable
  artifacts.
- SAF cannot promise atomic replacement across arbitrary providers. Keep the
  local candidate artifact, expected-revision check, pre-write recovery copy,
  post-write full revision verification, verified restoration attempt, and
  retained recovery copy on failed restoration. If the provider may change
  concurrently after the precheck, report the residual race and avoid claiming
  cross-process CAS unless the provider supports it.
- Cross-database commands acquire sorted IDs. Return per-database commit
  outcomes and identify the incomplete side; compensation is a new transaction,
  not rollback of an already durable KDBX artifact.

## Cancellation and crash consistency

Treat commit as a state machine; cancellation semantics depend on the durable
KDBX replacement point:

| State | Cancellation/result | Required durable state |
| --- | --- | --- |
| Waiting for writer / before load | Remove queued request; propagate cancellation | No KDBX or Room mutation; 0 encode |
| Base read or mutation build | Cancel cooperatively | No candidate commit; 0 encode if not started |
| Encode in progress | Cancel encoder if supported; otherwise await it then discard artifact | Current KDBX and Room unchanged; temp removed; encode invocation may be 1 but completed encode is not committed |
| Artifact ready, before commit intent | Cancellation may discard candidate | Current KDBX and Room unchanged; 1 completed encode at most |
| Projection intent recorded, before KDBX replace | Cancel/abort intent while still in old revision | Startup reconciliation sees base revision and marks intent aborted; old KDBX remains |
| Internal/SAF replacement started | Non-cancellable commit critical section: finish and verify candidate or restore/retain backup; do not return a false rollback | Transaction status is queryable by ID even if caller stops awaiting |
| KDBX durable, Room finalization running | Finish Room commit non-cancellably when possible; otherwise retain pending marker for idempotent repair | KDBX remains authoritative; return committed/projection-pending, not failed-as-if-no-write |
| Remote upload | Not part of local writer commit; cancellation/retry affects only outbox work | Local KDBX commit stays durable; remote state reports queued/retrying/conflict |

KDBX and Room cannot share a physical atomic transaction. Use KDBX as the
authoritative content and persist a small Room write-intent record immediately
before file replacement, after the candidate revision is known. The record
contains transaction/database IDs, base and candidate revisions, and a
projection-rebuild-required marker (plus an idempotency key for remote work).
After the KDBX revision verifies, apply/finalize relevant Room rows in one Room
transaction where practical, update `LocalKeePassDatabase.entryCount`, and
remove the pending marker. If Room finalization fails, preserve the marker and
return `Committed(projectionPending)`.

Recovery compares the current KDBX revision with the intent: base revision
means the file commit did not happen and the intent can be aborted; candidate
revision means KDBX won and projection must be rebuilt/replayed idempotently;
neither means a newer/external version exists and requires refresh/conflict
handling, never blind replay. On process restart the in-memory
`KeePassProjectionIndexGate` is empty, so the relevant refresh path can rebuild
projections, but current refresh is page/consumer driven rather than a durable
startup guarantee. A new pending-intent recovery coordinator must run before a
stale projection is exposed as current.

The exact projection payload/ownership remains to be confirmed: existing KDBX
refresh spans multiple DAOs and is not one Room transaction; the new writer
must either make its projection delta replayable or force an idempotent
database-revision refresh. A Room intent is coordination metadata, not a claim
that KDBX and Room became atomically committed.

## Optional remote-backed sources

When an optional remote compatibility source is enabled, the local write
transaction ends when its KDBX artifact is durably written and its candidate
revision recorded. Put upload work into a durable revision-keyed outbox and
release the local writer before network upload/retry. Return
`localCommitted + remotePending` as a successful local result. Preserve per-db
upload ordering/deduplication and the existing remote conflict path. Upload
failure cannot roll back a local commit. If remote conflict resolution later
creates a merged KDBX artifact, count and report that as a separate sync/merge
transaction; do not hide a second encode in the local edit's result. Current
`writeDatabaseArtifact` may synchronize inline while the mutation lock is held
([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8052-L8083)); moving network work out of this interval is a proposed change, not current behavior.

WebDAV and OneDrive are optional compatibility surfaces, not mandatory local
write or Issue 04 acceptance paths. Their outbox/rebase contracts remain useful
implementation support, but live account, provider, and network evidence needs
its own opt-in compatibility task.

## Alternatives and trade-offs

1. **Keep independent method-level mutations.** Each helper remains simple, but
   one rebind/editor action can encode after each helper and then encode again
   for compensation. It has low caller change cost and fails the one-intent
   write-count goal.
2. **Debounce/coalesce separate writes in a timer queue.** This might merge
   rapid field/API calls but blurs user confirmation boundaries, delays durable
   saves, complicates cancellation/result attribution, and cannot safely infer
   whether two commands should be atomic. Explicit session batching is chosen.
3. **Room-first with rollback if KDBX fails.** It preserves optimistic Room
   behavior but creates a second rollback protocol and a crash window; current
   mirror helpers only cover selected backends. KDBX-first plus durable intent
   is chosen because Room is a projection of KDBX content.
4. **In-place encrypted KDBX patching or weaken KDF defaults.** Rejected: not
   shown interoperable, bypasses full-file integrity/revision rules, or reduces
   existing database security. The transaction reduces count, not per-encode
   work.

## Write-count and performance acceptance

- Changed transaction: exactly one invocation of the full Kotpass encode path
  per affected database; no more than one completed encoded artifact is ever
  committed. A validated no-op or stale-base conflict detected before encode:
  zero invocations.
- Failed/cancelled transaction after encode begins: at most one invocation,
  zero committed candidate unless replacement reached its durable point; temp
  artifact is deleted or retained only under explicit recovery ownership.
- Capture separate counters for transaction ID, encode attempts/completions,
  artifact candidate/base revisions, replacement outcome, projection result,
  and remote outbox state. Do not infer count only from UI latency logs.
- Compare a batched command and N independent mutation control from the same
  initial KDBX to byte-decoded equivalent final content. Batched count must be
  1; control count is N for N changed transactions. Compare content, not raw
  encrypted bytes, because salts/IVs may differ.
- TASK-02 measured on Android 17 `sdk_gphone16k_x86_64` through
  `libndk_translation.so`: native Argon2d KDF median/p95 2.508/2.601 s and
  synthetic full encode median/p95 2.629/2.759 s. Encode excludes load, final
  replacement, SAF, remote work, and full user-workflow overhead. This is
  emulator evidence only, not native-device or end-to-end evidence
  ([benchmark](05-native-device-benchmark.md)). The earlier 27.594 s trace is
  encode-artifact/revision timing, not a KDF-only or total-write measurement
  ([phase attribution](01-phase-attribution.md)).
- Write-count correctness can be accepted independently from native-device
  throughput. Do not state a two-second end-to-end goal as met until p95 total
  latency is measured on named physical devices and representative user files,
  with separate internal and SAF results. Remote-backed results are required
  only if the optional WebDAV/OneDrive compatibility surface is promoted to a
  product promise. TASK-02 remains translated-emulator evidence; physical
  SM-X810 KDF/encode evidence does not establish total-write latency. Issue 04
  KDF policy and scoped acceptance are closed.

## Acceptance test matrix

These are required tests for the future implementation; they are not claims
that current test seams can already simulate every failure point.

| Scenario | Expected encode count | Final KDBX | Room/projection | File/recovery expectation |
| --- | ---: | --- | --- | --- |
| Add one custom field and save | 1; no encode while drafting | Field exists once with protection/order preserved | Row/index reflects committed revision; pending refresh is explicit if not immediately rebuilt | New revision verified; old backup removed only after success |
| Delete one custom field and save | 1 | Field absent; unrelated unknown fields preserved | Projection no longer returns field | Same replacement/recovery contract as add |
| Passkey bind/rebind, same database | 1 for old+new binding plus compatible passkey record | Both affected entries/record agree | Password/passkey rows finalize together or remain marked pending | No compensating second encode on the success path |
| Steam token + maFile attachment + marker | 1 | Token fields, marker, attachment bytes/name and old attachment cleanup agree | Steam/password/attachment projection corresponds to candidate revision | Candidate fully verified before old revision is discarded |
| Batch N entries vs N independent writes | 1 batched; N changed independent commits | Same semantic final entry set | All rows correspond to final revision | No intermediate artifact is reported as batch success |
| Same-database concurrent mutations, same base | First accepted command 1; stale peer 0 if detected before encode (or 1 rejected artifact if source changes during encode) | No lost update; peer gets explicit conflict/retry | Projection matches winner only | Current revision preserved; transaction IDs distinguish outcomes |
| Different databases concurrently | 1 per changed database | Both candidates persist independently | Each database revision updates independently | Demonstrate overlapping work without shared writer lock |
| Stale revision before queue admission/encode | 0 | Current newer KDBX unchanged | No stale projection applied | No candidate replacement or recovery copy promoted |
| External change during encode | At most 1 rejected encode | External/current version remains; candidate not promoted | No candidate rows; conflict shown | Internal fingerprint check or SAF revision check rejects before replacement |
| Cancel before encode / while queued | 0 | Unchanged | Unchanged | No temp/intent leak |
| Cancel during encode / after artifact before commit | At most 1 attempt; no committed candidate | Unchanged | Unchanged; pending intent absent or aborted | Temp removed; backup/current unchanged |
| Cancel after replacement begins | 1 | Either verified candidate or verified restored old revision; never ambiguous success | Projection committed or repair-pending | Non-cancellable section records outcome; retained recovery material on uncertainty |
| Internal atomic promotion failure/process death | 1 | Old or new complete KDBX only | Old projection or pending marker until reconciliation | `.tmp/.bak` recovery test proves no truncate-only current file and no premature backup deletion |
| SAF output/verification failure | 1 | Old revision restored when provider permits; otherwise outcome is recovery-required | No candidate projection unless candidate revision verified | Preserve recovery copy when restore cannot be verified |
| Room projection write failure/process death after KDBX commit | 1 | Candidate KDBX remains authoritative | `projectionPending`; retry/restart rebuild is idempotent and converges to candidate | Transaction marker survives and is cleared only after successful projection |
| Optional remote upload unavailable/conflicted | 1 local encode; later merge encode, if any, is a separately identified sync transaction | Local candidate remains locally committed | Local projection reflects it | Durable upload pending/conflict state; no network work holds local writer |

## Unresolved risks and follow-up

- Consolidate, if desired, the page-owned passkey, attachment,
  `PasswordEntry`, and `SecureItem` compatibility projections currently spread
  across ViewModels and repositories. TASK-03B only owns the writer callbacks
  listed above.
- Internal `.tmp/.bak` and SAF recovery copies retain their existing ownership;
  the ledger records transaction outcome but does not add startup promotion of
  orphaned file artifacts.
- Validate internal-file stale-source checks across app processes and SAF
  provider races; the current per-process mutex is not a cross-process lock.
- Expose persisted transaction/outbox status beyond the current internal query
  interface if a user-facing recovery screen is required.
- Measure queue wait, encode, internal replacement, SAF recovery/write,
  projection, and total p50/p95 on named physical devices. Add upload and
  remote verification only in the optional WebDAV/OneDrive compatibility task;
  TASK-02 emulator timing is not a substitute.
- Issue 04's KDF policy/acceptance is closed within scope. Do not lower
  existing KDF work as part of write batching.
