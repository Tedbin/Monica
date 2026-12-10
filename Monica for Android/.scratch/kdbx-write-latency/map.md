## Destination

Produce an evidence-backed implementation specification for reducing local KDBX mutation latency (custom fields, passkey binding, Steam tokens, and related writes) without weakening existing KDF security or breaking KeePass interoperability. The specification must identify the dominant phases, choose the native/Kotlin KDF strategy, define batching and writer-queue boundaries, and state measurable acceptance criteria (including when a roughly two-second target is unattainable).

## Notes

Domain: KeePass/KDBX full-file persistence on Android, Kotpass, JNI/Rust/native Argon2, SAF and internal file stores.

Use the `research`, `grilling`, and `domain-modeling` skills as decisions become available. Existing evidence is in `docs/kdbx-write-performance-research.md` and `docs/KEEPASS_WRITE_IMPACT_INVENTORY.md`; treat those as hypotheses to verify, not as final measurements. Preserve KeePass-First behavior and the branch's no-Bitwarden/no-MDBX invariants.

## Decisions so far

- [Phase attribution and benchmark matrix](issues/01-phase-attribution.md): the shipped 27.6s number covers temporary-artifact encode/revision only; prove native dispatch first, then choose KDF, storage, or write-count optimization from phase medians/p95.
- [Native Argon2d dispatch and throughput](issues/02-native-argon2d.md): the bridge is parameter-compatible; TASK-01 now packages its generated `.so` in normal Gradle builds with fallback diagnostics. The bundled C is reference code; TASK-02's translated-emulator comparison remains diagnostic, while TASK-04C adds one physical ARM64 KDF/encode cell without completing TASK-02's full physical three-backend comparison.
- [Write count and writer/session design](issues/03-write-count-and-session.md): TASK-03A adds the narrow session outcome API, revision checks, encode observation, stronger internal replacement failure handling, native editor batching, and same-database passkey batching. TASK-03B adds the v79 Room recovery ledger, revision-keyed remote outbox, candidate/base/unknown recovery decisions, replayable writer-owned projections, and deferred upload through the existing remote conflict/rebase path. WebDAV/OneDrive transport remains an optional compatibility surface; provider-level SAF CAS, cross-process locking, broader page-owned projection consolidation, and physical-device end-to-end performance confirmation remain follow-up work.
- [KDF policy and acceptance](issues/04-kdf-policy-and-acceptance.md): Issue 04 is closed for the scoped KDBX4 Android interop and storage/default-policy decision. Existing databases preserve their complete KDF work profile; ordinary saves may rotate salts/vectors but may not rewrite algorithm/version/work. TASK-04C/04D provide one physical SM-X810 benchmark/recovery cell, and TASK-04E covers the scoped K2PA/KeePassDX round trips. Non-empty Argon2 secret/associated-data remains advanced/non-portable; Argon2id remains a documented candidate, not a production default.

### TASK-01: Gradle Rust JNI packaging and fallback diagnostics

Status: 已全面闭环验证通过（Closed/Done）。`app:buildRustJni` now invokes
`cargo ndk` for the configured ABI set (default: `arm64-v8a`) and exposes its `build/generated/rust-jni/jniLibs` output through
the Android `jniLibs` source set, so matching APK splits package
`libmonica_rust_jni.so` automatically.
All Rust facade loading and calls share an in-memory degraded marker and emit
explicit WARNING/ERROR logs before retaining their existing Kotlin fallback.

Verification: `./gradlew :kotpass:test --console=plain`,
`./gradlew :app:compileDebugKotlin -x buildRustJni --console=plain`,
`./gradlew :app:assembleDebug --console=plain`, and the forced
`./gradlew :app:buildRustJni --rerun-tasks --console=plain` passed on a host with
Rust, `cargo-ndk`, and Android NDK 25.2.9519653. The three configured Rust JNI
libraries were generated with the expected ELF ABIs; the current APK split
configuration packages the arm64-v8a library in the final debug APK.

### TASK-02: Native Argon2d device benchmark

Status: translated-emulator benchmark completed; the TASK-02 physical three-backend
comparison remains pending. TASK-04C separately supplies one physical SM-X810
KDF/encode cell. On Android 17/API 37 `sdk_gphone16k_x86_64`, arm64 JNI ran through
`libndk_translation.so`; native C and K2PA were approximately 2.5s per KDF
versus 7.2s for Kotpass Kotlin at Argon2d v1.3 / 64 MiB / 41 passes / 2 lanes.
Native C and K2PA were within overlapping sample ranges. Full raw samples,
APK/build evidence, method and limits are in
[`issues/05-native-device-benchmark.md`](issues/05-native-device-benchmark.md).
Do not generalize this translated-emulator result to native arm64 hardware.

## Remaining follow-up

- On the synthetic emulator encode, KDF dominates the measured encode interval; whether it dominates end-to-end internal/SAF writes and repeated-mutation workflows remains unknown. Remote totals are intentionally outside the current required gate because WebDAV/OneDrive are optional compatibility surfaces.
- The physical SM-X810 result confirms one native ARM64 implementation path, but does not establish a cross-device latency envelope or a two-second end-to-end target for representative user databases.
- Issue 03 follow-up details: page-owned compatibility projections remain distributed across ViewModels/repositories; cross-process locking and SAF race handling remain unimplemented. Writer-owned entry-count/database-metadata projection state and transaction outcomes are now durable and queryable.
- The full unit-suite baseline still needs cleanup/reclassification. Optional remote compatibility needs a separate live fixture/account task if the product elects to support it as a release promise.

Issue 03 write-count correctness is now specified independently from the native-device latency conclusion. TASK-02's translated-emulator encode results do not establish physical-device throughput or end-to-end write latency. Issue 04's policy and scoped acceptance are closed without changing production defaults; this does not claim that every optional storage compatibility path has live evidence.

### TASK-04: KDBX KDF policy and performance acceptance

Status: closed on 2026-09-28 for the scoped KDBX4 Android interop and
storage/default-policy decision. The selected model is a fixed security floor
plus an optional device recommendation that can only be applied through an
explicit, authenticated full re-encryption transaction. Existing databases
retain their decoded algorithm, Argon2 version, memory, iterations,
parallelism, secret, and associated data; AES-KDF rounds are retained.
Per-encode salt/seed/vector rotation remains normal and is not a work-profile
change. WebDAV/OneDrive live compatibility is optional follow-up work, not an
Issue 04 gate.

TASK-04A is implemented on 2026-09-27. The generic settings update now carries
only metadata and compression; the editor applies only those fields and the
service continues through the existing write session. The KDF domain now has a
complete semantic work profile containing algorithm/variant UUID, Argon2
version, memory, iterations, parallelism, secret, associated data, or
AES-KDF rounds. Profile comparison excludes salt/seed and normal vector
rotation. The settings screen displays the current cryptographic summary but
does not expose a cryptographic apply action because the current session cannot
safely obtain and verify the KDBX composite credential.

TASK-04B is implemented on 2026-09-27. The retuning request carries the exact
base revision, complete composite KDBX credentials, explicit cipher, and full
target KDF work profile. The writer reopens the bound base with those
credentials before candidate construction, creates fresh KDF/vector entropy,
encodes one candidate, decodes and semantically verifies that exact artifact,
then reuses the existing intent, replacement/recovery, Room projection, and
revision-keyed remote outbox flow. The retuning apply seam remains internal and
the current UI does not expose it because it cannot safely collect a complete
composite credential.

Focused tests cover Argon2d v1.0/v1.3, Argon2id v1.3, non-empty secret and
associated data, AES-KDF rounds, salt/seed-insensitive comparison, entropy
rotation during ordinary encode, and the generic API's absence of cipher/KDF
mutation fields. Native JNI currently covers Argon2d v1.0/v1.3 only;
exact-parameter Kotlin fallback remains required and must never authorize lower
parameters.

The candidate future floor is Argon2 v1.3 with at least 64 MiB and three
iterations, or AES-KDF with at least 600,000 rounds for an explicit compatibility
profile. Argon2id v1.3 / 64 MiB / t=3 / p=4 is the first standard candidate to
test, not a production variant/default: primary sources differ between Argon2d
and Argon2id for client databases, there is no native Argon2id provider, and no
physical-device matrix. No production default was changed.

Acceptance now distinguishes existing-file correctness, standard new-file
defaults, and user-tuned profiles. The two-second target applies only to a named
cell's representative internal-write p95; it never permits weakening an
existing/floor profile. Direct physical-device commands and a raw collection
template are in Issue 04. Later on 2026-09-27, physical serial
`R52N80SAVVT` (`SM-X810`, arm64-v8a, Android 16/API 36) completed the TASK-04C
KDF/encode and retuning/recovery instrumentation. The raw results are in
[`evidence/task-04c/REPORT.md`](evidence/task-04c/REPORT.md). This single device
does not establish a universal device matrix. User-scoped K2PA/KeePassDX
save/reopen round trips passed for the scoped standard profiles, while both
clients failed the non-empty Argon2 secret/associated-data fixture. The latter
remains explicitly advanced/non-portable; the candidate Argon2id default stays
deferred and production defaults remain unchanged. Issue 04 is closed within
the stated scope.

### TASK-03B: Room projection recovery ledger and remote outbox

Status: implemented on 2026-09-27. Room schema v79 adds `keepass_write_intents`
and `keepass_remote_upload_outbox`. The writer records transaction/database ids,
base and candidate revisions, projection/remote states, and a revision-derived
idempotency key before replacement. Recovery aborts a base-revision intent,
replays writer-owned projection/outbox finalization for the candidate revision,
and marks an unknown revision conflicted without replay.

Remote KDBX upload no longer runs inside the local replacement section. The
existing WorkManager drain, pending ChangeSet rebase, remote conflict handling,
verification, and recovery-copy behavior remain the optional remote
compatibility implementation behind the outbox. Exact remote revision
comparison suppresses a duplicate upload when the process died after remote
persistence but before outbox completion. None of this makes WebDAV/OneDrive a
mandatory current-release acceptance surface.

Focused JVM tests cover intent cancellation, candidate/base/unknown recovery,
idempotent projection/outbox finalization, pending ChangeSet dedupe, retry,
conflict, completion, and newer-revision supersession. The v78→v79 Android
migration test passed 1/1 on the connected x86_64 emulator after manual ADB
installation of the arm64 debug/test APKs. `compileDebugKotlin` also passed.
No physical-device validation was performed.

Still unresolved: provider-level SAF TOCTOU/CAS, cross-process file locking,
consolidation of page-owned compatibility projections, physical-device
end-to-end latency validation, and the optional WebDAV/OneDrive live
compatibility path. TASK-02 remains translated-emulator evidence only; the
physical SM-X810 KDF/encode evidence does not establish total-write latency.

## Follow-up tasks

- **Core latency:** add a diagnostic phase harness for queue wait, load/decode,
  mutation, KDF/encode, internal replacement, SAF write/recovery, projection,
  and total p50/p95 on named physical devices and representative databases.
- **SAF completion:** finish the deferred provider acceptance for candidate
  reopen/semantic verification, Room projection/outbox convergence, and
  provider race/atomicity limitations.
- **Optional remote compatibility (TASK-04H):** only if WebDAV/OneDrive are
  made a product promise, provide controlled accounts/fixtures and validate
  authentication, conditional writes, ETag/version conflicts, rebase, retry,
  process death, outbox deduplication, remote reopen/verification, and the
  `localCommitted + remotePending` UI state. This task must not reopen Issue 04.
- **Optional broad compatibility (TASK-04G):** separately decide whether to
  cover KDBX3 breadth, key-file-only credentials, desktop KeePass/KeePassXC,
  or a KDBX4 reverse-creator corpus.
- **Repository cleanup:** reclassify or fix the 56 baseline full-unit-suite
  failures, prioritizing any failure that touches KDBX crypto, credentials,
  recovery, SAF, or the outbox.

## Out of scope

- Editing encrypted KDBX bytes in place or inventing a non-interoperable incremental file format.
- Removing KeePass fields, changing the branch's storage-model compatibility, or re-enabling Bitwarden/MDBX.
