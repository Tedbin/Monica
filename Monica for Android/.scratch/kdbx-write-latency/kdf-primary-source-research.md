# TASK-04 KDBX KDF primary-source research

Date: 2026-09-27

Repository baseline: `c66734a9a06b562de3ed91b7c055d408bb983506`

Scope: first-party specifications, documentation, release source, and the
current Monica/Kotpass worktree. This note does not treat translated-emulator
data as physical-device evidence and does not select production KDF defaults.

## Evidence labels

- **Normative**: a requirement from RFC 9106.
- **Upstream implementation fact**: behavior visible in a named official
  release's source code. It is not a KDBX-format requirement.
- **Project fact**: behavior visible at the Monica baseline above.
- **Inference**: a proposed consequence of the cited facts; it still requires a
  policy decision or testing.

## Source ledger

| Source | Frozen revision / retrieval evidence | Use in this note |
| --- | --- | --- |
| RFC 9106, *Argon2 Memory-Hard Function for Password Hashing and Proof-of-Work Applications* | Published September 2021; [RFC Editor HTML](https://www.rfc-editor.org/rfc/rfc9106.html), [text](https://www.rfc-editor.org/rfc/rfc9106.txt) | Normative Argon2 v1.3 parameter semantics and CFRG recommendations |
| KeePass 2.61.1 official source archive | Official [KeePass download/source page](https://keepass.info/download.html); downloaded `KeePass-2.61.1-Source.zip`, SHA-256 `711bd9ec7076661678469e51bae876debac07a08c32f1b1c6b3b8fe5e761c13a`; assembly version `2.61.1.0` | KDBX 4 variant dictionary fields, supported KDFs, defaults, benchmark behavior |
| KeePass official security documentation | [Protection against dictionary attacks](https://keepass.info/help/base/security.html#secdictprotect) | User-facing KeePass tuning guidance and cross-device warning |
| KeePassXC 2.7.12 | Release tag commit [`860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda`](https://github.com/keepassxreboot/keepassxc/tree/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda), released 2026-03-10 | Current stable creation default, benchmark behavior, supported Argon2 range |
| KeePassDX 4.5.5 | Release tag commit [`2db52c5fd016aad50352ba60383f6aefd29100c4`](https://github.com/Kunzisoft/KeePassDX/tree/2db52c5fd016aad50352ba60383f6aefd29100c4), released 2026-09-25 | Current Android creation/benchmark defaults, KDF support and memory guard |
| Android Developers | [Memory overview](https://developer.android.com/topic/performance/memory-overview), [`ActivityManager`](https://developer.android.com/reference/android/app/ActivityManager), [`ActivityManager.MemoryInfo`](https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo) | Platform memory/OOM constraints; no fixed universally safe Argon2 allocation |
| Monica/Kotpass worktree | Baseline commit above; relative source links below | Existing create/open/save/settings/credential-change/fallback and candidate-write facts |

## KDBX 4 KDF representation and Argon2 semantics

### KDBX 4 variant dictionary

**Upstream implementation fact (KeePass 2.61.1):** KDBX 4 outer-header field
ID `11` contains serialized `KdfParameters`, superseding KDBX 3's separate
transform seed and rounds fields. `KdfParameters` is a variant dictionary whose
`$UUID` byte array selects the KDF. See `KeePassLib/Serialization/KdbxFile.cs`
lines 241-255, `KdbxFile.Write.cs` lines 248-260, and
`Cryptography/KeyDerivation/KdfParameters.cs` lines 31-77 in the verified
official source archive.

The interoperable field mapping implemented by KeePass and Kotpass is:

| Key | Type | Meaning |
| --- | --- | --- |
| `$UUID` | byte array | KDF identifier |
| `S` | byte array | Argon2 salt or AES-KDF seed |
| `P` | `UInt32` | Argon2 degree of parallelism / lanes |
| `M` | `UInt64` | Argon2 memory in **bytes** in the KDBX dictionary |
| `I` | `UInt64` | Argon2 passes/iterations |
| `V` | `UInt32` | Argon2 version (`0x10` or `0x13` in the reviewed clients) |
| `K` | byte array | Optional Argon2 secret value |
| `A` | byte array | Optional Argon2 associated data |
| `R` | `UInt64` | AES-KDF rounds |

Evidence: KeePass 2.61.1 `Argon2Kdf.cs` lines 39-52 and `AesKdf.cs` lines
41-46; Monica's vendored Kotpass
[`KdfParameters.kt`](../../kotpass/src/main/kotlin/app/keemobile/kotpass/database/header/KdfParameters.kt)
and [`KdfConst.kt`](../../kotpass/src/main/kotlin/app/keemobile/kotpass/constants/KdfConst.kt).
KeePassXC 2.7.12 divides KDBX `M` by 1024 before passing KiB to Argon2 and
multiplies by 1024 when serializing, independently confirming that KDBX stores
bytes ([`Argon2Kdf.cpp`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/crypto/kdf/Argon2Kdf.cpp#L96-L148)).

KDF UUIDs used by all three reviewed implementations:

- AES-KDF: `c9d9f39a-628a-4460-bf74-0d08c18a4fea`.
- Argon2d: `ef636ddf-8c29-444b-91f7-a9a403e30a0c`.
- Argon2id: `9e298b19-56db-4773-b23d-fc3ec6f0a1e6`.

### RFC 9106 requirements

**Normative:** RFC 9106 specifies Argon2 version 1.3 and requires the version
input to be `0x13`. It defines `p` as 1 to `2^24-1` lanes, memory `m` as KiB in
the range `8*p` to `2^32-1`, passes `t` as 1 to `2^32-1`, optional secret `K`,
optional associated data `X`, and type values 0/1/2 for Argon2d/i/id. A
16-byte unique salt is recommended for password hashing. See [RFC 9106
sections 3.1 and 3.2](https://www.rfc-editor.org/rfc/rfc9106.html#section-3.1).

**Normative:** an RFC-9106 implementation must support Argon2id; Argon2d and
Argon2i are optional. The first general recommendation is Argon2id, `t=1`,
`p=4`, 2 GiB; the second, explicitly for memory-constrained environments, is
Argon2id, `t=3`, `p=4`, 64 MiB. Both use a 128-bit salt and 256-bit tag. See
[section 4](https://www.rfc-editor.org/rfc/rfc9106.html#section-4) and
[section 7.4](https://www.rfc-editor.org/rfc/rfc9106.html#section-7.4).

**Applicability inference:** these are generic Argon2 recommendations, not a
KDBX mobile-client latency or OOM standard. They establish a useful security
reference point, but they do not prove that 64 MiB is safe in every Android app
state, nor that an existing Argon2d KDBX should be silently converted to
Argon2id. Existing-file compatibility and explicit re-encryption remain separate
requirements.

### Version compatibility

**Upstream implementation fact:** RFC 9106 itself specifies only `0x13`, while
KeePass 2.61.1, KeePassXC 2.7.12, KeePassDX 4.5.5, and Kotpass accept historical
Argon2 versions `0x10` through `0x13`. Therefore:

- `0x13` is the only defensible version for newly generated or explicitly
  retuned parameters.
- `0x10` is an existing-file compatibility case and must not be rewritten by an
  ordinary save merely because `0x13` is current.

## Official client implementation facts

### KeePass 2.61.1

**Upstream implementation fact:** the base `PwDatabase` initializes with
AES-KDF, and AES-KDF defaults to 600,000 rounds (`PwDatabase.cs` line 57,
`KdfPool.cs` lines 42-55, `AesKdf.cs` lines 64-68, `PwDefs.cs` line 116).
KeePass supports AES-KDF, Argon2d, and Argon2id.

When an Argon2 KDF is selected, its source defaults are:

| Parameter | KeePass 2.61.1 default |
| --- | ---: |
| Version | `0x13` |
| Iterations | 2 |
| Memory | 64 MiB |
| Parallelism | 2 |
| Salt | fresh random 32 bytes on save |

Evidence: official source `KeePassLib/Cryptography/KeyDerivation/Argon2Kdf.cs`
lines 54-72, 98-133. KeePass accepts versions `0x10..0x13` and reads optional
`K`/`A`; its native fast path declines `K`/`A` and falls back to the managed
implementation, preserving semantics (lines 135-176 and 191-207).

**Upstream implementation fact:** the database settings UI has a cancellable
"1 Second Delay" benchmark. For Argon2 it starts from the KDF defaults and
scales iterations to a 1000 ms target. KeePass documentation warns that the
same parameters may take a different time or exceed memory on other devices,
and recommends testing every device. Its manual tuning procedure starts at
two iterations, selects memory and parallelism from the weakest target device,
then adjusts for acceptable time. See official source
`KeePass/Forms/DatabaseSettingsForm.cs` lines 667-780 and the [security
documentation](https://keepass.info/help/base/security.html#secdictprotect).

**Unable to elevate to a format requirement:** KeePass's documentation currently
prefers Argon2d for its desktop client threat model, whereas RFC 9106 generally
prefers Argon2id. This is a product threat-model choice, not a KDBX rule.

### KeePassXC 2.7.12

**Upstream implementation fact:** a new database is initialized as KDBX 4,
AES-256 cipher, Argon2d KDF, then immediately benchmarks iterations for the
default 1000 ms target. The initial Argon2 values are v1.3, 64 MiB, four lanes
(capped by detected ideal thread count), and ten rounds before benchmarking.
See [`DatabaseSettingsWidgetEncryption.cpp`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/gui/dbsettings/DatabaseSettingsWidgetEncryption.cpp#L50-L169),
[`Argon2Kdf.h`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/crypto/kdf/Argon2Kdf.h#L21-L37),
and [`Kdf.h`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/crypto/kdf/Kdf.h#L48-L57).

**Upstream implementation fact:** KeePassXC supports AES-KDF, Argon2d, and
Argon2id and accepts Argon2 versions `0x10..0x13`. In basic settings it retains
the current KDF family and adjusts rounds to the selected time target; advanced
settings expose family, rounds, memory, and parallelism. Its code writes a
32-byte salt and 32-byte output and does not implement KDBX Argon2 secret or
associated-data fields. See [`Argon2Kdf.cpp`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/crypto/kdf/Argon2Kdf.cpp#L27-L159)
and [`DatabaseSettingsWidgetEncryption.cpp`](https://github.com/keepassxreboot/keepassxc/blob/860e51d8e9a5a67e73de79b173ae9bd5bdb5ebda/src/gui/dbsettings/DatabaseSettingsWidgetEncryption.cpp#L256-L390).

### KeePassDX 4.5.5

**Upstream implementation fact:** `DatabaseKDBX` and `KdfFactory.defaultKdf`
default to AES-KDF. New database creation randomizes the current/default KDF and
benchmarks it to 1000 ms using current device limits. See
[`DatabaseKDBX.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/element/database/DatabaseKDBX.kt#L75-L113),
[`KdfFactory.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/crypto/kdf/KdfFactory.kt),
and [`CreateDatabaseRunnable.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/database/action/CreateDatabaseRunnable.kt#L65-L96).

KeePassDX supports AES-KDF, Argon2d, and Argon2id. Its Argon2 engine defaults,
before a benchmark, are v1.3, 3 iterations, 16 MiB, and parallelism 4; versions
`0x10..0x13` are accepted. Secret/associated data are declared but not used.
See [`Argon2Kdf.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/crypto/kdf/Argon2Kdf.kt).

**Upstream implementation fact:** KeePassDX's benchmark sets parallelism to the
available processor count (within KDF limits), memory to the smaller of the
device-derived limit and the KDF's default, and scales iterations to the target
time. For KDF operations, version 4.5.5 computes the device limit as 75% of
currently available system memory, capped at `UInt.MAX_VALUE`, and rejects an
open if the requested memory exceeds the fresh limit. See
[`KdfEngine.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/crypto/kdf/KdfEngine.kt#L54-L124),
[`Limits.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/database/src/main/java/com/kunzisoft/keepass/database/crypto/kdf/Limits.kt#L42-L53),
and [`AppUtil.kt`](https://github.com/Kunzisoft/KeePassDX/blob/2db52c5fd016aad50352ba60383f6aefd29100c4/app/src/main/java/com/kunzisoft/keepass/utils/AppUtil.kt#L214-L302).

**Source inconsistency to retain as a caution:** KeePassDX's `MIN_MEMORY`
expression evaluates to 8192 bytes, while its adjacent comment says 8 MiB.
This note does not resolve whether that is an intentional compatibility floor or
a comment/code defect; it must not be copied as Monica's security minimum.

## Android memory/OOM constraints

**Platform fact:** Android assigns each app an approximate per-application heap
class that varies by device. Exceeding the heap capacity can produce
`OutOfMemoryError`; `ActivityManager.MemoryInfo` exposes current `availMem`, a
`lowMemory` signal, and the system's low-memory `threshold`, while
`isLowRamDevice()` identifies devices with constrained RAM. The official APIs
do not publish one Argon2 allocation that is safe across all devices and app
states. Sources: [memory overview](https://developer.android.com/topic/performance/memory-overview),
[`getMemoryClass()`](https://developer.android.com/reference/android/app/ActivityManager#getMemoryClass()),
[`isLowRamDevice()`](https://developer.android.com/reference/android/app/ActivityManager#isLowRamDevice()),
and [`MemoryInfo`](https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo).

**Inference:** an Android benchmark/re-encryption flow needs a conservative
allocation guard based on current device/process conditions and must treat
allocation failure or process death as a recoverable benchmark/re-encryption
failure. Moving Argon2 to JNI avoids a large JVM array but does not make physical
RAM unlimited or eliminate process-level OOM risk. No reviewed Android first-
party source justifies Monica's current 1 GiB UI maximum as a safe runtime
allocation on all devices.

## Monica and Kotpass implementation facts at the baseline

### Creation and stored metadata

- New local KDBX options default to KDBX 4, AES cipher, Argon2d v1.3, 8
  iterations, 32 MiB, parallelism 2. Remote creation uses a separate
  compatibility profile: KDBX 4, AES cipher, AES-KDF, 600,000 rounds. The
  normalization floor is only one iteration, 1 MiB, and parallelism 1; these
  are implementation bounds, not an evidence-backed security policy
  ([`LocalKeePassDatabase.kt`](../../app/src/main/java/takagi/ru/monica/data/LocalKeePassDatabase.kt)).
- `createConfiguredDatabase` explicitly writes the chosen KDF and always emits
  Argon2 v1.3 with no secret or associated data
  ([`LocalKeePassViewModel.kt`](../../app/src/main/java/takagi/ru/monica/viewmodel/LocalKeePassViewModel.kt)).
- Room stores a projection of KDBX version/cipher/KDF/work factors. The loaded
  KDBX header remains authoritative, and `inferCreationOptions` derives the
  projection from the decoded header
  ([`KeePassKdbxService.kt`](../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt)).

### Open, ordinary save, settings, and credential change

- Opening decodes the KDBX header and KDF parameters through Kotpass; no path
  found replaces them with Monica defaults merely because the file was opened.
- Ordinary mutation starts from the decoded immutable database and encodes that
  database. Kotpass regenerates the master seed, IV, and KDF salt/seed on every
  encode while copying the existing KDF family, version, iterations, memory,
  parallelism, secret, and associated data
  ([`Encoder.kt`](../../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Encoder.kt),
  [`DatabaseHeader.kt`](../../kotpass/src/main/kotlin/app/keemobile/kotpass/database/modifiers/DatabaseHeader.kt)).
  Thus "preserve parameters" must not be misread as "reuse the salt".
- Database encryption settings can explicitly replace cipher/KDF/work factors,
  set Argon2 version 1.3, and regenerate vectors. The current UI save path
  performs the full write but does not separately authenticate a KDF-only
  change; only the master-credential flow first verifies Monica's master
  password. This is a current product gap relative to TASK-04's proposed
  "explicit, authenticated re-encryption" requirement
  ([`KeePassDatabaseSettings.kt`](../../app/src/main/java/takagi/ru/monica/keepass/KeePassDatabaseSettings.kt),
  [`KeePassNativeDatabaseSettingsScreen.kt`](../../app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeDatabaseSettingsScreen.kt)).
- Master-credential replacement changes credentials on the existing database
  object, encodes one candidate, decodes that exact artifact with the new
  credentials, and then commits it. It does not intentionally replace the KDF
  work factors
  ([`KeePassKdbxService.kt`](../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt)).

### Native provider and fallback

- Kotpass passes variant, version, password, salt, optional secret/associated
  data, iterations, parallelism, memory bytes, and output length to an optional
  provider. `null` or a wrong output length selects the Kotlin engine with the
  **same parameters**
  ([`Argon2Kdf.kt`](../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt)).
- Monica's JNI provider currently accepts only Argon2d. Argon2id, a missing
  library/ABI, invalid parameters, or JNI failure returns `null` and therefore
  uses Kotpass's compatible Kotlin path; diagnostics mark the native runtime as
  degraded. No reviewed fallback changes KDF family or work factors
  ([`KeePassCodecSupport.kt`](../../app/src/main/java/takagi/ru/monica/utils/KeePassCodecSupport.kt),
  [`RustKeePassArgon2Core.kt`](../../app/src/main/java/takagi/ru/monica/rustcore/RustKeePassArgon2Core.kt),
  [`RustNativeRuntime.kt`](../../app/src/main/java/takagi/ru/monica/rustcore/RustNativeRuntime.kt)).

**Policy implication:** native unavailability may change latency and OOM
exposure, but must never silently change variant, version, memory, iterations,
or parallelism. If the exact parameters cannot be executed safely, the operation
must fail visibly or remain pending; it must not auto-weaken the KDBX.

### Candidate, replacement, and recovery facts

- A write session encodes one candidate artifact, computes its exact revision,
  records base/candidate intent before replacement, and rechecks the base
  revision before promotion.
- Internal storage writes a fully flushed sibling `.tmp`, stages the prior file
  as `.bak`, promotes by rename, verifies the persisted revision, and retains
  recoverable artifacts on promotion/fsync failure.
- SAF writes retain a recovery copy, write the complete candidate, verify the
  resulting revision, and attempt a verified restore on failure. Provider-level
  atomic replace/CAS is not established; the precheck-to-write TOCTOU window
  remains.
- Remote upload starts from the durable candidate via the Room outbox; it is not
  part of local candidate replacement.

Evidence: [`KeePassKdbxService.kt`](../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt),
[`KeePassWriteRecovery.kt`](../../app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt),
and the baseline design record
[`issues/03-write-count-and-session.md`](issues/03-write-count-and-session.md).

**Inference for future KDF re-encryption:** reuse this candidate/intent/revision
state machine, but add explicit credential verification and a durable operation
state that distinguishes benchmarking, candidate encoded, replacement started,
candidate durable, projection pending, and failed/rolled back. Do not claim SAF
CAS or cross-process locking.

## Interoperability gates supported by the evidence

These are research conclusions, not completion of Issue 04:

1. Preserve an existing database's KDF UUID, Argon2 version, iterations,
   memory, and parallelism during ordinary saves. Fresh salt/seed generation is
   expected.
2. Generate only Argon2 v1.3 (`0x13`) for new or explicitly retuned Argon2
   settings; continue reading and preserving v1.0 (`0x10`) files.
3. Keep `K` and `A` null for Monica-created/tuned databases. KeePass supports
   them, but KeePassXC and KeePassDX reviewed releases do not implement them.
4. Interoperability testing must open, edit, save, reopen, and compare KDF
   parameters in KeePass 2.61.1, KeePassXC 2.7.12, and KeePassDX 4.5.5 for:
   AES-KDF, Argon2d v1.3, Argon2id v1.3, and at least one preserved Argon2 v1.0
   fixture. A simple one-way open test is insufficient.
5. A benchmark result is device/backend-specific. Record whether JNI was hit or
   Kotpass fallback ran. The TASK-02 translated emulator is dispatch/performance
   development evidence only, not an ARM64 physical-device acceptance result.

## Facts that remain unconfirmed

- No real ARM64 low-, mid-, or high-end device measurements were supplied for
  KDF-only, encode, internal replace, SAF, or remote working-copy commit.
- No reviewed source provides a universal Android-safe memory fraction or an
  evidence-backed Monica security floor. KeePassDX's 75%-of-current-available
  rule is an implementation choice, not Android or KDBX policy.
- KeePass's base source initializes AES-KDF and exposes Argon2 defaults and a
  benchmark, but this review did not execute the Windows new-database wizard;
  therefore it does not claim a runtime screenshot-level creation result beyond
  the cited source path.
- KeePassDX source establishes AES-KDF as its object/default factory and a
  one-second creation benchmark. This review did not execute every creation UI
  option or OEM build variant.
- No first-party evidence establishes that a two-second end-to-end save target
  is achievable for existing strong KDFs across Monica's target devices and
  storage providers.
- Cross-process file locking and provider-level SAF compare-and-swap remain
  unimplemented and outside this research task.

## Research-only conclusion

The first-party evidence supports preserving all existing work factors,
restricting KDF changes to an explicit full re-encryption transaction, using
Argon2 v1.3 for newly generated parameters, retaining exact-parameter fallback,
and validating all tuned files across the three named clients. It does **not**
yet support changing Monica's production defaults, choosing a final Android
memory floor, claiming the two-second target, or closing Issue 04 without real
ARM64 device evidence.
