# KDBX write latency research

Date: 2026-09-26

Scope: primary-source review of KeePass2Android (K2PA/K2A) and KeePassDX, with a
comparison to Monica's current KDBX write path. The two reference projects do
not implement an incremental KDBX patch format. A normal edit still requires a
complete encrypted KDBX rewrite, including key derivation. Their useful ideas
are therefore pipeline, scheduling, atomicity, and KDF tuning rather than
changing one XML field in place.

## Findings from K2A

- `SaveDb.Run` performs a fast source-version check first and only hashes the
  original file when the fast check indicates a possible change. It then saves
  or merges in a worker thread, so serialization and conflict handling do not
  block the UI. See [SaveDB.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/database/edit/SaveDB.cs#L100-L202), especially lines 148-154 and 288-306.
- K2A serializes all operations through one `OperationRunner` queue and one
  worker thread. A save, merge, or sync operation cannot race another operation
  against the same in-memory database. See [OperationRunner.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/OperationRunner.cs#L68-L142).
- K2A writes through `IWriteTransaction`: the full KDBX stream is produced and
  then the transaction is committed. This gives a crash-safe handoff even
  though the KDBX payload itself is rewritten in full. See
  [Database.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/database/Database.cs#L228-L239).
- The K2A serializer creates fresh encryption/KDF state and writes the whole
  document on every `KdbxFile.Save`; there is no entry-level patch path. See
  [KdbxFile.Write.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/KeePassLib2Android/Serialization/KdbxFile.Write.cs#L64-L220).
- K2A explicitly coordinates merge writes with a modification watcher, and
  updates the in-memory index after the worker completes. This is a useful
  model for keeping the loaded session and the durable file in a known order.
  See [SaveDB.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/database/edit/SaveDB.cs#L251-L284).
- K2A's background modification watcher acquires a write lock before merge
  operations and releases it afterward, allowing the app to keep reader/UI
  access distinct from background writers. See
  [DatabaseModificationWatcher.cs](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/database/edit/DatabaseModificationWatcher.cs#L32-L53).
- On Android content storage, K2A's write transaction buffers the serialized
  stream and opens the target only at commit time. This improves failure
  isolation but can add a second full copy for SAF/cloud destinations; it is a
  correctness trade-off, not a KDBX performance optimization. See the
  [AndroidContentStorage.cs transaction](https://github.com/PhilippC/keepass2android/blob/f08f906fa105697a6ba6739deed0233e47434216/src/Kp2aBusinessLogic/Io/AndroidContentStorage.cs#L309-L346).

## Findings from KeePassDX

- KeePassDX routes database actions through the foreground bound
  `DatabaseTaskNotificationService`; the action is launched on
  `Dispatchers.IO` and the result is delivered back to the main scope. See
  [DatabaseTaskNotificationService.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/services/DatabaseTaskNotificationService.kt#L393-L493)
  and [#L646-L667](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/services/DatabaseTaskNotificationService.kt#L646-L667).
- `SaveDatabaseRunnable` is the single save boundary. It checks the source
  version, saves, and reports completion; node mutations inherit this runnable,
  so create/update/move/copy/delete operations do not each invent a separate
  persistence path. See [SaveDatabaseRunnable.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/database/action/SaveDatabaseRunnable.kt#L36-L93)
  and [ActionNodeDatabaseRunnable.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/database/action/node/ActionNodeDatabaseRunnable.kt#L27-L67).
- `Database.saveData` encodes to a temporary cache file and only then copies
  the finished bytes to the final SAF output stream. A failed encode therefore
  cannot leave a truncated final KDBX. See [Database.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/element/Database.kt#L785-L849).
- Master-credential changes and merges use the same save boundary, so they are
  not special ad-hoc writes. See [DatabaseTaskNotificationService.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/services/DatabaseTaskNotificationService.kt#L946-L968)
  and [MergeDatabaseRunnable.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/database/action/MergeDatabaseRunnable.kt#L53-L75).
- KeePassDX benchmarks Argon2/AES KDF parameters and accounts for available
  memory and CPU parallelism. This treats a multi-second save as an intentional
  KDF cost that should be measured and tuned, not hidden on the main thread.
  See [KdfEngine.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/crypto/kdf/KdfEngine.kt#L62-L124),
  [AppUtil.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/utils/AppUtil.kt#L292-L315),
  and [UpdateKeyDerivationDatabaseRunnable.kt](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/database/action/UpdateKeyDerivationDatabaseRunnable.kt#L50-L66).

## Implications for Monica

Monica already has several of the right primitives:

- `KeePassKdbxService.mutateDatabase` serializes per-database mutations with a
  mutex and funnels writes through `writeDatabase`
  ([source](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7381-L7408)).
- The encoder writes a temporary KDBX artifact before replacing internal files
  ([source](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8682-L8725)),
  and normal post-write decode verification is already disabled.
- A normal mutation still performs a full Kotpass `encode`, so KDF plus complete
  serialization remains the dominant expected cost. Remote sources may add an
  upload and verification after encoding
  ([source](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7898-L7958)).
- In the baseline before this optimization, master-credential changes encoded
  and decoded a preview, then called `writeDatabase`, which encoded again
  ([baseline source](../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1819-L1836)).
  The current worktree now retains one encoded artifact, verifies that artifact,
  and commits those exact bytes; this should be covered by timing and recovery
  tests because it removes one complete KDF/encode pass.

## Why K2A Can Save the Same KDBX Much Faster

The 2026-09-26 debug trace for passkey binding records one encode:
`db=3`, 374,118 input bytes, `elapsedMs=27594`, `ARGON2D`, 41 rounds,
64 MiB, parallelism 2. The log is emitted around `encodeDatabaseArtifact`, so
the 27.594 seconds cover Kotpass encoding to a temporary artifact and its
revision calculation, not the later final-file/remote commit. There is no
matching phase-level K2A trace; the reported ~2 seconds is an end-to-end
observation, not a controlled KDF benchmark.

With the user's same-database/same-settings comparison as the premise, the
strongest implementation-level explanation is:

- Monica uses Kotpass 0.10.0. Each encode creates a fresh Argon2 engine. Its
  pure-Kotlin memory fill walks pass, slice, and lane loops sequentially; the
  configured `parallelism=2` describes Argon2 lanes but this implementation
  does not process those lanes on parallel workers.
- K2A's Argon2d path calls `argon2_hash` in its bundled native C Argon2
  implementation, passing the time cost, memory cost, parallelism, and
  Argon2d variant. This is not evidence of a custom SIMD backend; the Android
  build includes the reference C implementation. Native execution and avoiding
  Kotlin's allocation-heavy block processing are still a substantial likely
  throughput advantage.
- Neither product reuses a prior KDF result to accelerate an ordinary save.
  Both generate fresh KDF/encryption state and rewrite the complete KDBX. The
  374 KB file size therefore does not make the KDF cheap; 41 passes over 64 MiB
  dominate far more than adding one field.
- Passkey binding is not shown to be the source of a second KDBX encode in this
  trace: it contains one encode-complete event. The coordinator can perform
  related password projection and Passkey mirror mutations separately in some
  workflows, but that is a further write-count optimization, not an explanation
  for this single 27.594-second encode.

This is a strong source-based diagnosis, not a measured 13.8x KDF comparison:
the two reported durations have different boundaries, and K2A's ~2 seconds is
not phase-instrumented. Run repeated same-device KDF-only benchmarks with the
exact Argon2d parameters (41, 64 MiB, p=2) and then compare full encode phases
to quantify the gap.

The existing `argon2kt` / Rust Bitwarden helpers are not drop-in replacements:
the exposed native APIs implement Argon2id, while this KDBX uses Argon2d. A
KDBX backend must preserve the file's variant, version, salt, memory, rounds,
parallelism, and any optional secret/additional-data parameters, as well as
produce interoperable output. The practical optimization order is therefore:

1. Benchmark Kotpass's KDF and full encode separately on target devices.
2. Prototype an Argon2d-capable native Kotpass provider/fork behind a narrow
   KDF interface, with known-answer vectors and KDBX round-trip tests against
   K2A/KeePassDX before considering adoption.
3. Keep KDF settings unchanged while validating that backend. Do not silently
   lower existing databases' KDF work; changing KDF parameters requires an
   explicit credential re-encryption flow.
4. Separately batch logically related binding and password-mirror changes so
   one user action cannot trigger multiple complete encodes. This reduces the
   count of expensive writes but will not make one encode itself faster.

## Recommendations (ordered)

1. **Measure phases before changing KDF defaults.** Add timing fields for load,
   mutation/build, KDF/encode, local atomic replace, remote upload, and remote
   verification. Record KDBX size, KDF algorithm, rounds/memory/parallelism, and
   whether the operation is a credential change. This distinguishes a 5-second
   KDF from a slow SAF/cloud write.
2. **Keep one serialized writer per database.** Preserve the existing mutex and
   make every KDBX mutation, including passkey/key binding, Steam token, custom
   fields, attachments, group operations, restore/history, and credential
   changes, enter the same queue. For multi-database moves, acquire IDs in
   sorted order as Monica already does to avoid lock inversion.
3. **Batch logically related edits into one encode.** A UI workflow should build
   one immutable `KeePassDatabase` result and call the save boundary once. Do
   not call one full encode per field or per imported token. This is the main
   latency win available without changing the KDBX format.
4. **Verify duplicate credential-change encoding is gone.** Reuse the verified
   temporary artifact for the commit, or use an API that returns an encoded
   artifact and revision so verification does not force a second KDF/encode
   pass. The current worktree takes this approach; retain regression coverage.
5. **Keep all encode/write work on a long-lived IO executor.** K2A's operation
   queue and KeePassDX's IO coroutine/service both make the UI await a completion
   result instead of blocking the UI thread. Do not create an unbounded thread
   per click; cancellation must not interrupt a commit after it starts.
6. **Retain temp-file plus atomic-replace semantics.** This is the shared safety
   pattern in KeePassDX, K2A transactions, and Monica. For SAF targets, write a
   complete temporary/cache artifact where possible and replace/commit only
   after encode succeeds; preserve revision checks for remote conflict safety.
7. **Offer KDF benchmarking/diagnostics rather than silently weakening KDF.**
   KeePassDX's benchmark approach can guide a user-facing or developer-only
   target (for example, a bounded save-time target). Any KDF change is a
   credential re-encryption operation and must remain explicit, authenticated,
   and covered by recovery/rollback tests.

## TASK-04 policy decision

The selected product model is **a fixed portable security floor plus explicit
user tuning**. This is deliberately different from both “one fixed profile for
all users” and “automatically derive every new file from the creation device.”
The fixed floor travels with the KDBX security statement; an optional benchmark
can recommend additional work, but applying it is a separate authenticated full
re-encryption transaction.

Existing databases preserve their complete KDF work profile. For Argon2 this
means variant/algorithm UUID, version, memory, iterations, parallelism, secret,
and associated data; for AES-KDF it means rounds. Kotpass's normal per-encode
salt/seed/vector regeneration remains required and is not a work-profile change.
Neither a two-second target nor a missing JNI library permits reducing work.

The source audit found one policy violation to fix before exposing retuning:
`KeePassDatabaseSettingsEditor.apply` reconstructs every KDBX4 KDF from visible
form values. It hard-codes Argon2 v1.3 and clears secret/associated data, so a
generic metadata settings save can rewrite hidden KDF fields. KDF/cipher changes
must move behind an explicit authenticated candidate-KDBX transaction; ordinary
metadata/compression saves must copy the existing KDF object.

The candidate future Argon2 floor is v1.3, at least 64 MiB and three iterations;
the AES-KDF compatibility candidate remains at least 600,000 rounds. The RFC
9106 second-recommended Argon2id profile (64 MiB, t=3, p=4) is the first
standard-profile candidate to test, not a selected release variant/default.
KeePass currently recommends Argon2d for client databases, while KeePassXC and
RFC 9106 recommend Argon2id; Monica currently accelerates only Argon2d v1.0/v1.3
through JNI. On 2026-09-27 no physical ARM64 device was connected. Therefore no
production default changes in TASK-04 and Issue 04 remains open.

The full decision, rejected alternatives, recovery state machine, physical
low/mid/high ARM64 matrix, direct benchmark commands, interop gate, and separate
acceptance criteria for existing/default/tuned databases are recorded in
[`Issue 04`](../.scratch/kdbx-write-latency/issues/04-kdf-policy-and-acceptance.md).

## Applied in Monica

- Master-credential changes now verify and commit the same encoded artifact,
  removing the former second full KDF/encode pass.
- Passkey rebinds update all affected password projections for one database in
  one compatibility-bridge call instead of one save per entry.
- KeePass Steam imports expose a batch attachment mutation. Multi-account
  migration now loads the entry projection once and performs one KDBX encode;
  the single-account API remains available for ordinary edits.
- Encode diagnostics record database size, elapsed encode time, and KDF
  parameters. This is intentionally diagnostic only; no KDF default is lowered.
- Room v79 now records a pre-replacement write intent containing transaction id,
  database id, base/candidate revisions, writer-owned projection state, remote
  state, and a revision-derived idempotency key. Recovery replays only when the
  current KDBX revision is the candidate; base aborts and unknown revisions
  conflict without blind replay.
- Remote uploads now use a durable revision outbox and the existing worker,
  pending ChangeSet rebase, conflict, retry, and verification path. Local KDBX
  replacement no longer waits for network I/O. A remote revision equality check
  suppresses duplicate upload after a crash between remote persistence and
  outbox completion.

These changes do not make one isolated Steam-token or password edit cheaper
than its required KDF and full KDBX serialization. A device measurement is
still required before considering an explicit KDF benchmark/settings flow.
They also do not provide provider-level SAF compare-and-swap, cross-process file
locking, or physical-device performance evidence. Issue 04 KDF policy remains
open pending physical-device and interoperability ratification; TASK-02's
translated-emulator measurements are not a native-device acceptance result.

## What not to copy

- Neither project proves that incremental KDBX patching is safe or interoperable;
  do not edit encrypted KDBX bytes in place.
- Moving encode to a worker does not reduce elapsed time by itself. It only keeps
  the UI responsive; phase timing and artifact reuse are still needed.
- Lowering Argon2 memory/iterations globally to make writes appear fast would
  weaken existing databases. Benchmark per device and require an explicit
  credential-change confirmation for parameter changes.
