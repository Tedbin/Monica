Part of: kdbx-write-latency
Type: grilling
Status: **closed** (TASK-04A/B/C/D/E/F completed; scoped KDBX4 Android interop and storage/default-policy acceptance closed)
Blocked by: 01, 02

## Question

Given measured phase costs and native Argon2d results, choose the KDF policy: keep existing parameters unchanged, offer an explicit per-device benchmark and credential re-encryption flow for new parameters, or accept a different target. Define security/interoperability gates and latency acceptance criteria for existing versus newly tuned databases without making a low/mid/high device matrix a mandatory gate.

## Decision

Choose **a fixed security floor plus explicit user tuning**.

- Existing databases keep their decoded KDF scheme and work profile. An ordinary
  content save must not change the algorithm UUID, Argon2 version, memory,
  iterations, parallelism, secret, or associated data. AES-KDF rounds are also
  preserved. Kotpass may and should regenerate per-encode entropy such as the
  Argon2 salt/AES seed, master seed, IV, and inner-stream key.
- A device benchmark may produce a recommendation. It never silently applies
  parameters, never lowers an existing database, and never treats a translated
  emulator as device evidence.
- Applying a recommendation is a distinct, authenticated **KDF retuning
  transaction**: one candidate KDBX is encoded with the requested profile,
  verified, promoted through the writer/recovery protocol, and projected/uploaded
  only after the candidate revision is durable.
- The roughly two-second goal is a performance target for named phases and a
  named reference device. It is not a security cap. If the fixed floor or an existing
  stronger profile takes longer, Monica preserves it and reports the measured
  cost instead of reducing work.
- No production default changes are made in TASK-04. The proposed Argon2id floor
  and default profile remain **document-only candidates**; they are deferred to
  a separately authenticated policy/retuning task. One physical ARM64 device is
  sufficient to verify the implementation path, but a low/mid/high device
  matrix is explicitly outside this issue and cannot be used to claim
  cross-device performance ratification.

This rejects both a single fixed profile with no tuning path and automatic
per-device creation parameters. The former cannot account for the Android
device range; the latter makes a portable KDBX depend on the creation device,
native-library availability, and transient thermal state. A fixed floor keeps
the security statement portable, while explicit tuning can add work above it.

## Evidence classification

| Evidence | What it establishes | What it does not establish |
| --- | --- | --- |
| Current source at `c66734a9` | Current defaults, supported KDF fields, save/re-encryption paths, fallback behavior | Physical-device latency or ecosystem compatibility |
| TASK-02 on `sdk_gphone16k_x86_64` | Packaged arm64 JNI can execute through `libndk_translation.so`; native and Kotlin produce the same tested Argon2d digest | Native ARM64 throughput, thermal behavior, OOM rate, or an end-to-end target |
| Existing 27.594 s trace | One encode-artifact/revision interval for Argon2d 64 MiB / 41 passes / p=2 | KDF-only time, final I/O, or total user latency |
| Primary-source review | Format semantics and other implementations' supported/configured profiles | Monica release acceptance without scoped runtime evidence |

On 2026-09-27, `adb devices -l` exposed only `emulator-5554`, model
`sdk_gphone16k_x86_64`, primary ABI `x86_64`, `ro.kernel.qemu=1`. No physical
ARM64 measurement was available for this task.

## TASK-04C physical execution (2026-09-27)

TASK-04C subsequently ran on physical serial `R52N80SAVVT`, Samsung `SM-X810`,
primary ABI `arm64-v8a`, Android 16/API 36, with `ro.kernel.qemu=0`. The complete
report and raw evidence are in
[`evidence/task-04c/REPORT.md`](../evidence/task-04c/REPORT.md).

- The 20-sample physical benchmark passed for AES-KDF 600,000 rounds; Argon2d
  v1.0/v1.3; Argon2id v1.3 exact Kotlin fallback; non-empty Argon2 secret and
  associated data; and AES/ChaCha20/Twofish encode. Argon2d native and forced
  fallback digests matched, native-eligible production samples were native hits,
  and no parameter was lowered.
- Five authenticated retuning profiles each encoded exactly once and converged
  to `DURABLE/APPLIED/NONE`. Wrong credential, stale revision, candidate
  verification failure, replacement failure, cancellation, and post-force-stop
  base/candidate/unknown recovery all preserved the documented ledger rules.
- Per the user's scope change, Android interop covered K2PA 1.15-r3 and
  KeePassDX 4.5.5 only. Both opened AES-KDF, Argon2d v1.0, Argon2d v1.3, and
  Argon2id v1.3 fixtures. Each client saved one retuned database, and Monica
  reopened both with exact KDF/cipher and semantic content preserved.
- Both Android clients failed the fixture containing non-empty Argon2 secret and
  associated data plus Twofish. K2PA reports unsupported non-null `pbSecretKey`;
  KeePassDX reports `HeaderHmacMismatchException`. Therefore the scoped Android
  interoperability gate does not pass.
- This is one physical-device cell only. It verifies the implementation path,
  not a universal Android performance envelope. SAF/remote phases, KDBX3,
  credential modes, reverse creator, and the broader default-policy matrix are
  now conditional follow-ups rather than mandatory gates for every KDBX4
  Android interop result. No production default is changed.

## Current implementation audit

### Create

- `KeePassDatabaseCreationOptions` currently defaults local creation to KDBX4,
  AES, Argon2d v1.3, 32 MiB, 8 iterations, p=2. Remote compatibility creation
  defaults to KDBX4, AES, AES-KDF, 600,000 rounds
  ([source](../../../app/src/main/java/takagi/ru/monica/data/LocalKeePassDatabase.kt#L60)).
- Local creation exposes advanced KDF controls and accepts values normalized to
  one iteration, 1 MiB to 1 GiB, and p=1..32. These are implementation bounds,
  not an evidence-backed security floor
  ([source](../../../app/src/main/java/takagi/ru/monica/ui/screens/LocalKeePassScreen.kt#L543)).
- WebDAV and OneDrive start from the AES-KDF compatibility profile but expose
  advanced choices. The Google Drive implementation retains compatibility
  defaults in code, but its current UI entry is disabled by
  `GOOGLE_DRIVE_ENTRY_ENABLED=false`; it is not a formal current-release
  entrance. All reachable creation paths converge on `createConfiguredDatabase`,
  which writes Argon2d/id v1.3 or AES-KDF as selected
  ([source](../../../app/src/main/java/takagi/ru/monica/viewmodel/LocalKeePassViewModel.kt#L4377)).

### Open

- The KDBX header is decoded before the database object is returned. The exact
  AES-KDF or Argon2 parameters from the file feed `KeyTransform`; Argon2 includes
  variant, version, salt, secret, associated data, iterations, parallelism, and
  memory ([source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/KeyTransform.kt#L30)).
- Kotpass parses Argon2d and Argon2id. The engine recognizes v1.0 and v1.3, but
  `Version.from` currently maps every non-v1.3 value to v1.0. A future policy
  implementation must reject unknown versions explicitly rather than execute
  them as v1.0
  ([source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/engines/Argon2Engine.kt#L58)).
- Cached loaded databases avoid repeated decode/KDF until invalidation. A cold
  load and each credential fallback candidate can pay a full KDF
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8067)).

### Ordinary save

- Content mutations evolve the decoded `KeePassDatabase`; they do not construct
  a new KDF profile. Kotpass `encode` regenerates entropy while copying the
  existing work parameters, then performs a full KDF and full-file encode
  ([source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/database/Encoder.kt#L24),
  [source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/database/modifiers/DatabaseHeader.kt#L10)).
- The TASK-03 writer encodes at most once for a changed transaction, records the
  candidate revision, checks the base revision before promotion, and uses the
  existing internal/SAF recovery behavior. Remote upload is deferred through the
  outbox. None of this permits changing KDF work to meet latency.

### Settings and KDF inheritance gap

TASK-04A closes this inheritance gap for ordinary settings saves:

- `KdfWorkProfile` now represents algorithm/variant UUID, Argon2 version,
  memory, iterations, parallelism, secret, associated data, and AES-KDF rounds.
  Its semantic comparison excludes salt/seed and normal encryption-vector
  rotation.
- `KeePassDatabaseSettingsUpdate` carries only metadata and compression. The
  editor's `applyMetadata` changes Meta and compression while retaining the
  decoded cipher and complete KDF object. The service uses this boundary for
  native database settings writes.
- The settings screen no longer exposes cipher/KDF controls in the generic Save
  action. It can display the current cryptographic summary, but does not apply
  cryptographic changes without a current composite-credential verification
  seam.
- Focused regression tests cover Argon2d v1.0/v1.3, Argon2id v1.3, non-empty
  secret/associated data, AES-KDF rounds, salt/seed-insensitive comparison,
  ordinary entropy rotation, and the generic API field boundary.

TASK-04B implements the authenticated retuning transaction. Its request binds
a current base revision, complete composite credential, explicit cipher, and
target profile. The service reopens the exact base with that credential before
candidate construction, encodes one candidate, reopens and verifies that exact
artifact for semantic content and complete target profile equality, and then
uses the existing write intent/replacement/recovery/projection/outbox path. A
wrong credential or candidate verification error occurs before durable intent;
revision conflict, replacement failure, cancellation, process death, and
post-durable Room/remote follow-up remain represented by the existing typed
commit/recovery states. The current settings UI remains without a retuning apply
action because it cannot safely obtain a complete composite credential.

### Master-credential change

- `changeMasterCredentials` keeps the existing KDF profile, replaces the
  composite credentials, regenerates encryption vectors, encodes one candidate,
  decodes that exact artifact with the new credentials, then promotes it under
  the recovery ledger
  ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L1914)).
- The UI currently verifies Monica's master password before opening the KDBX
  credential-change dialog. A KDF retuning flow needs its own current-KDBX
  authentication rule; Monica account authentication alone is not proof that a
  candidate was authorized against the current KDBX base revision.

### Native and fallback

- The Rust/JNI provider accepts Argon2d only, versions v1.0/v1.3, complete
  secret/associated-data inputs, byte-aligned memory in KiB, and exact
  iterations/parallelism. Argon2id, an unavailable ABI, load/call failure, or
  unsupported parameters return null
  ([source](../../../app/src/main/java/takagi/ru/monica/rustcore/RustKeePassArgon2Core.kt#L7),
  [source](../../../rust-jni/src/lib.rs#L391)).
- Kotpass then runs its exact-parameter Kotlin Argon2 engine. It does not lower
  parameters, but it is sequential across lanes and can be much slower or use
  enough managed heap to fail
  ([source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt#L27)).
- OOM is mapped to `KDF_MEMORY_INSUFFICIENT`, but existing write preflight
  estimates database/payload buffers only; it does not reserve the KDF memory
  profile ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassError.kt#L61),
  [source](../../../app/src/main/java/takagi/ru/monica/keepass/KeePassWritePreflight.kt#L18)).

## Existing database policy

1. The authoritative KDF work profile is the decoded KDBX header, not Room's
   cached metadata or a creation default.
2. Ordinary save, merge, conflict replay, recovery, credential change, and
   remote rebase preserve the algorithm and work profile unless the transaction
   is explicitly a KDF retuning transaction.
3. Normal encode-time salt/seed/vector rotation is allowed and required; it is
   not a work-profile change.
4. Existing profiles below the new-file floor remain openable and savable. Show
   an advisory only; do not auto-upgrade because that can strand another device.
5. Existing profiles above the floor are never reduced to hit a latency target.
6. Unsupported algorithm/version or insufficient memory fails closed with a
   specific error. It must not be rewritten to a supported/weaker profile.
7. A save is accepted for correctness when the pre/post semantic KDF work
   profile is identical, the candidate reopens with the same credentials, and
   content/unknown fields survive. Raw encrypted bytes are expected to differ.

## New database policy

### Selected model

Use three explicit concepts:

- **Standard profile**: fixed, portable parameters selected only after the
  matrix passes.
- **Compatibility profile**: explicit AES-KDF/KDBX choice for environments that
  require it; it is not an automatic fallback from Argon2.
- **Device recommendation**: an optional benchmark result that may increase
  work above the floor after confirmation. It is tied to the measured backend,
  device, build, and thermal state and is not silently reused as a global default.

### Candidate floor, not yet a production default

| Profile | Candidate lower bound | Notes |
| --- | --- | --- |
| KDBX4 Argon2 | v1.3; memory >= 64 MiB; iterations >= 3; p >= 1 | Argon2id is the preferred standard candidate; Argon2d remains required for existing files and explicit interoperability profiles. No default switch until native Argon2id/performance and interop gates pass. |
| KDBX4/KDBX3 AES-KDF | rounds >= 600,000 | Compatibility candidate based on the current Monica compatibility default; must still pass measured unlock/save and cross-implementation gates. |

The first standard profile candidate to test is KDBX4 + AES cipher + Argon2id
v1.3, 64 MiB, t=3, p=4. This follows the portable second-recommended Argon2id
profile from RFC 9106, but it is **not an approved production variant/default in
this task**: Monica has no native Argon2id provider, KeePass and KeePassXC make
different Argon2d/id recommendations for client databases, and the current
scope intentionally does not require a low/mid/high physical-device matrix.
The scoped Android interop corpus and one named physical reference measurement
are sufficient evidence for this issue; if those gates fail, retain the current
defaults and decide from the raw data.

Creation/tuning UI must reject below-floor values for new or retuned databases.
It may still import/open weaker existing files. Expert options may increase
memory/iterations, but the recommendation engine must not suggest memory above
256 MiB or above 25% of the measured process memory budget, whichever is lower,
without a separate high-memory warning and successful allocation probe. Keep at
least 64 MiB of measured headroom for decode/XML/candidate buffers. These limits
are resource guards, not format limits.

## Benchmark and retuning flow

### Benchmark

1. Use a synthetic random password/key and salt. Never benchmark with the user's
   KDBX credential or content.
2. Record app version, Git SHA, build type, APK hash, device model, SoC/ABI,
   Android/API, RAM/memory class, power mode, battery level, thermal status and
   temperatures, KDF tuple, backend, native-hit/fallback reason, and raw samples.
3. Run an allocation probe before formal samples. Abort on memory pressure,
   thermal status >= `SEVERE`, battery saver, backgrounding, cancellation, or
   any native/fallback mismatch.
4. Calibrate by increasing iterations only after selecting an allowed fixed
   algorithm/version/memory/parallelism tuple. Do not search below the floor.
5. A user-tuning recommendation targets KDF-only median 750-1,250 ms and p95 <=
   1,500 ms on that named device. If the floor already exceeds the target, the
   recommendation is the floor and the UI reports its measured duration.
6. A degraded Kotlin fallback run is diagnostic only and cannot authorize a
   lower recommendation. Otherwise a later native-capable build would retain the
   reduced work while becoming much faster.

### Authenticated full re-encryption

1. Re-read the current source and bind the request to its base revision.
2. Verify the current composite KDBX credential against that revision, or require
   a documented unexpired unlocked-session reauthentication that is equivalent.
3. Show current and candidate algorithm/version/memory/iterations/parallelism,
   measured KDF time, expected save/unlock effect, and a clear warning that every
   client must support the candidate.
4. Build one immutable candidate database with the same content and credentials
   but the new KDF profile; generate fresh salt/seed/vectors.
5. Encode to a private candidate file, derive its revision, decode it with the
   intended credentials, and compare semantic content plus the exact candidate
   KDF profile.
6. Record the existing write intent, then promote the candidate through the
   internal atomic replacement or SAF recovery-copy path. Do not add provider
   CAS or cross-process locking in TASK-04.
7. Finalize the Room metadata projection and enqueue the revision-keyed remote
   outbox only after the candidate is durable.

### Cancellation, death, and recovery

| State | Required behavior |
| --- | --- |
| Benchmark queued/running | Cancellation deletes synthetic state; no KDBX or Room change |
| Candidate build/encode | Cancellation deletes the private candidate; base remains authoritative |
| Candidate verified, before intent | Cancellation may discard candidate; no durable mutation |
| Intent recorded, before replacement | Base revision on recovery aborts the intent |
| Replacement started | Non-cancellable critical section; finish candidate or verified restore/retained recovery copy |
| Process death after replacement | Candidate revision replays projection/outbox; base aborts; unknown revision conflicts |
| Remote upload | Local re-encryption stays committed; upload retries/conflicts through the existing outbox path |

For a credential plus KDF change, retain the encrypted credential-transition
material until recovery proves whether base or candidate is current. For a
same-credential retune, the existing ledger is sufficient to identify the
revision outcome, but the candidate/backup still follows current storage rules.

## Native-unavailable fallback policy

1. Fallback must use the exact decoded algorithm, version, password/key input,
   salt, secret/associated data, memory, iterations, parallelism, and output size.
2. Never substitute Argon2d for Argon2id, v1.0 for an unknown version, AES-KDF
   for Argon2, or lower any cost value.
3. Argon2d v1.0/v1.3 may use JNI only when the native provider returns a valid
   32-byte result. Argon2id currently uses Kotlin. AES-KDF uses its existing path.
4. Before Kotlin fallback on high-memory Argon2, include KDF memory plus database
   buffers in preflight. If the resource envelope is unsafe, fail before encode
   with `KDF_MEMORY_INSUFFICIENT`; preserve the original file and candidate state.
5. Log and expose `native-hit`, `fallback`, and the reason. Fallback is compatible
   functionality, not an accepted native performance sample.
6. Benchmark/tuning must be backend-stable across all formal samples. Any
   fallback invalidates that benchmark cell.

## Interoperability gate

The mandatory gate is limited to the Android clients in the current product
scope: K2PA 1.15-r3 and KeePassDX 4.5.5. Desktop KeePass/KeePassXC remains an
optional follow-up unless the product explicitly promises desktop
interoperability.

For the supported KDBX4 standard profiles, Monica creates or tunes the file,
the selected Android client opens it, changes a marker entry, saves it, and
Monica reopens it. At least one representative reverse-creator case is also
required when bidirectional interoperability is a product goal:

```text
external client creates KDBX
-> Monica opens and saves it
-> external client reopens it
```

Record fixture SHA-256 before/after, semantic-content comparison, algorithm
UUID/version/work profile, cipher, KDBX version, application version, and
pass/fail. Raw ciphertext equality is not expected. Every accepted case must
also prove history, unknown/custom fields, meta custom data, and binary
preservation where present.

Mandatory KDBX4 profile set:

- Argon2d v1.0;
- Argon2d v1.3;
- Argon2id v1.3;
- AES-KDF with 600,000 rounds.

Credential coverage is conditional on the actual product surface:

- password-only is mandatory;
- password plus key-file is mandatory if combined credentials are exposed;
- key-file-only is optional unless the UI and product contract support it.

KDBX3 is not a KDBX4 KDF-policy gate. Keep it only when legacy KDBX3 import or
save compatibility is a current product promise; otherwise track it as a
separate legacy-compatibility task.

The existing non-empty Argon2 secret/associated-data plus Twofish fixture is a
preservation and failure-classification case. Monica must retain the fields and
reopen its own output. K2PA's `Unsupported configuration: non-null pbSecretKey`
and KeePassDX's `HeaderHmacMismatchException` remain complete external-client
failure evidence. This profile is `advanced/non-portable`, not a fabricated
interop pass, and it must not change the production default.

Any external implementation that cannot open and resave a proposed standard
profile blocks calling that profile broadly portable. It may remain an
explicitly labeled advanced profile.

## Primary-source basis

- The KeePass KDBX specification defines built-in AES-KDF, Argon2d, and
  Argon2id UUIDs; Argon2 v1.0/v1.3; and the KDBX units/ranges for iterations,
  memory, and parallelism. It marks v1.3 recommended and marks salt/seed fields
  as regenerated values: [KeePass KDBX format specification](https://keepass.info/help/kb/kdbx.html).
- KeePass documents a cancellable KDF test and a one-second calibration, warns
  that the result differs on other devices, recommends testing every device,
  and currently prefers Argon2d for client-side password databases while still
  supporting Argon2id: [KeePass security documentation](https://keepass.info/help/base/security.html).
- KeePassXC recommends about one second, warns that a mobile device may take two
  to four times longer than a desktop, recommends Argon2id against timing-based
  attacks, and identifies Argon2d as the maximum-compatibility option:
  [KeePassXC database operations](https://github.com/keepassxreboot/keepassxc/blob/develop/docs/topics/DatabaseOperations.adoc#database-settings).
- RFC 9106's second recommended memory-constrained profile is Argon2id v1.3,
  m=64 MiB, t=3, p=4. It also says that application-specific selection should
  choose affordable memory/time and then determine iterations:
  [RFC 9106 section 4](https://datatracker.ietf.org/doc/html/rfc9106#section-4).
- KeePass documents that it generates a fresh 256-bit Argon2 salt on every save,
  uses v1.3 by default, and normally creates no secret/associated data:
  [KeePass KDBX 4 notes](https://keepass.info/help/kb/kdbx_4.html).

These sources justify the candidate and the need for portable cross-device
testing. TASK-04E supplies the scoped Android evidence, but the final policy
intentionally keeps the candidate/default deferred rather than changing
production defaults. Repository-specific source findings are cited in the audit above and summarized in
[`kdf-primary-source-research.md`](../kdf-primary-source-research.md).

## Performance scope after TASK-04D

The low/mid/high physical-device matrix is removed from the mandatory scope of
Issue 04. The physical `SM-X810 / arm64-v8a / Android 16` result remains useful
as implementation-path evidence, but it does not ratify a universal Android
latency envelope or a production default for every device class.

Keep KDF-only and synthetic encode measurements where they are needed to
diagnose regressions. Do not require a three-class database/thermal/storage
matrix before closing the KDBX4 interoperability decision. Any future default
performance claim must name its tested device, backend, fixture, and thermal
conditions.

SAF and remote phase measurements are conditional on those storage paths being
part of the current release. They are not inferred from KDF-only or internal
encode timings.

## Acceptance criteria

### Existing database save

- 100% semantic KDF work-profile preservation across ordinary save, merge,
  conflict replay, recovery, credential change, and remote rebase tests.
- Zero silent KDF downgrade/algorithm/version substitution and zero committed
  partial candidates in fault-injection tests.
- Zero OOM/process death in the supported resource envelope; unsafe profiles
  fail before encode with the original revision intact.
- For Argon2d cells eligible for JNI, every accepted native-performance sample
  is a native hit. A fallback run is reported separately.
- Performance is reported, not enforced by weakening. The two-second goal is met
  only for a cell whose representative internal-write `total` p95 is <=2,000 ms.
  Stronger existing files may exceed it and still pass correctness acceptance.
- Against an accepted same-device/same-fixture baseline, median and p95 for each
  phase must not regress by more than 10% without an explained correctness or
  security trade-off.

### New database standard profile

Before changing production defaults:

- the scoped KDBX4 interoperability cells pass;
- the fixed profile remains at or above the security floor;
- one named physical ARM64 device has a reproducible reference measurement;
- no external-client failure is hidden by fallback, parameter lowering, or
  default-policy changes.

The single-device measurement is a reference, not a cross-device guarantee.
Failure of a latency target does not authorize reducing the floor. It blocks the
default change and requires backend optimization, a different explicitly
reviewed standard profile, or revised product expectations.

### Explicit user tuning

- Current KDBX authentication, base-revision binding, explicit confirmation,
  candidate verification, rollback/recovery, and interoperability warning all pass.
- The recommendation never falls below the floor and is based on 20 valid,
  backend-stable samples with KDF median 750-1,250 ms and p95 <=1,500 ms, unless
  the floor itself is slower.
- After retuning, three repeated opens and three saves succeed in Monica, and the
  selected external interoperability applications complete the round trip.
- Cancellation/process-death injection at every state converges to base,
  candidate, or explicit conflict with no unknown silent outcome.

### When two seconds is unreachable

- Keep the stronger existing or floor profile unchanged.
- Show phase-aware progress after a short delay; do not display a false frozen
  state or promise a fixed completion time.
- Wording states that the database's security settings require the measured
  time on this device and that storage/provider/upload can add more time.
- Offer `Keep current security` as the primary action. Offer `Review KDF
  settings` only through the explicit authenticated retuning flow, with current
  and candidate values and no “speed up automatically” action.
- If remote storage is supported in the release, remote UI distinguishes
  `locally saved, upload pending` from remote completion.
- Never describe emulator timing as the user's expected device timing.

## Direct physical-device benchmark commands

The existing instrumentation benchmark covers KDF-only and synthetic full encode;
it does not cover internal/SAF/remote end-to-end phases. Run it on the named
physical ARM64 reference device when a reproducible measurement is needed, then
attach the raw log. Replace `SERIAL` with the actual device serial; the script
selects the newest generated ARM64 APK. This command does not establish a
low/mid/high matrix or a universal device-performance claim.

```bash
export SERIAL='<physical-device-serial>'
export ADB=/home/zyj/android-sdk/platform-tools/adb
export TEST_APK='app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'

git rev-parse HEAD
android --version
$ADB devices -l
test "$($ADB -s "$SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')" = 'arm64-v8a'
QEMU="$($ADB -s "$SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')"
test -z "$QEMU" || test "$QEMU" = '0'

for p in ro.product.manufacturer ro.product.model ro.product.device \
  ro.product.cpu.abi ro.product.cpu.abilist ro.build.version.release \
  ro.build.version.sdk ro.hardware; do
  printf '%s=' "$p"
  $ADB -s "$SERIAL" shell getprop "$p" | tr -d '\r'
done
$ADB -s "$SERIAL" shell cat /proc/meminfo | sed -n '1,5p'
$ADB -s "$SERIAL" shell dumpsys battery
$ADB -s "$SERIAL" shell dumpsys thermalservice

./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
APP_APK="$(find app/build/outputs/apk/debug -maxdepth 1 -type f \
  -name 'Monica-Android-arm64-v8a-*.APK' -printf '%T@ %p\n' \
  | sort -nr | awk 'NR == 1 { print $2 }')"
test -n "$APP_APK" && test -f "$APP_APK" && test -f "$TEST_APK"
sha256sum "$APP_APK" "$TEST_APK"
unzip -l "$APP_APK" 'lib/arm64-v8a/libmonica_rust_jni.so'
$ADB -s "$SERIAL" install -r "$APP_APK"
$ADB -s "$SERIAL" install -r "$TEST_APK"
$ADB -s "$SERIAL" logcat -c
$ADB -s "$SERIAL" shell am instrument -w \
  -e class takagi.ru.monica.rustcore.KdbxNativeArgon2BenchmarkTest \
  takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
$ADB -s "$SERIAL" logcat -d -v threadtime \
  -s KdbxArgonBenchmark:I MonicaRustNative:I AndroidRuntime:E \
  > "/tmp/kdbx-kdf-${SERIAL}-$(git rev-parse --short HEAD).log"
$ADB -s "$SERIAL" shell dumpsys thermalservice \
  > "/tmp/kdbx-thermal-${SERIAL}-after.txt"
```

The full phase matrix needs a follow-up diagnostic harness because production
logs currently time encode only. Do not infer internal, SAF, or remote totals
from the command above.

### Collection template

```text
run_id:
date_utc:
git_sha:
build_type / app_version / APK_SHA256:
device_serial / manufacturer / model / device:
physical_guard: ro.kernel.qemu= ; primary_abi=
SoC / RAM / Android / API:
power_mode / battery_start_end:
thermal_status_start_end / temperatures_start_end:
fixture_name / fixture_SHA256 / bytes / entries / attachments:
storage: internal | SAF(provider/package/version) | remote(type/provider)
cache_state: cold | warm | hot
operation:
KDF: algorithm_uuid / variant / version / memory_bytes / iterations_or_rounds / parallelism / secret_AD_presence
backend: rust-jni | kotpass-kotlin | AES; native_hits= ; fallback_reason=
warmups=1; samples=20 (raw_ms):
queueWait:
loadRead:
decode:
mutationBuild:
kdf:
encode_total:
artifactRevision:
localAtomicReplace_or_SAF:
projection:
local_total:
remoteUpload:
remoteVerify:
median / nearest-rank-p95 / min / max per phase:
failures / OOM / cancellations:
interop_app_versions / results:
notes:
```

## Rejected alternatives

1. **Silently lower existing KDF work to two seconds.** Rejected as a security
   regression and an interoperability surprise.
2. **Generate every new profile automatically from the creation device.**
   Rejected because KDBX is portable and device/backend/thermal conditions change.
3. **Keep only one fixed profile and no tuning.** Rejected because it cannot meet
   both low-end resource safety and high-end user-selected hardening.
4. **Treat Kotlin fallback as permission to lower parameters.** Rejected; fallback
   changes implementation, not the KDBX security contract.
5. **Use TASK-02 translated-emulator timing as ARM64 acceptance.** Rejected by
   evidence class.
6. **Keep KDF controls in the generic settings Save transaction.** Rejected
   because it permits unreviewed full re-encryption and currently loses hidden
   Argon2 fields.
7. **Implement incremental encrypted writes, provider-level SAF CAS, or
   cross-process locking here.** Out of scope; their absence remains explicit.

## Evidence gaps and follow-up tasks

- `TASK-04A`: **implemented 2026-09-27**; split metadata save from
  cryptographic apply, add complete work-profile representation/comparison, and
  preserve the decoded cipher/KDF on ordinary saves.
- `TASK-04B`: **implemented 2026-09-27**; authenticated KDF/cipher retuning with
  current composite-credential reauthentication, base-revision binding,
  candidate verification, durable replacement/recovery, projection/outbox
  finalization, and KDF-aware validation without changing native/fallback
  parameters.
- `TASK-04C`: **executed 2026-09-27 on physical SM-X810** for KDF/encode,
  authenticated retuning, recovery, and user-scoped K2PA/KeePassDX interop.
  Evidence is retained; the non-empty Argon2 secret/AD interoperability failure
  is now explicitly classified as advanced/non-portable.
- `TASK-04D`: **executed 2026-09-27 on physical SM-X810**. Kotpass now has
  byte/semantic KDBX4 Argon2 secret/associated-data regression coverage, and
  the ARM64 benchmark, retuning, failure, and recovery checks pass. K2PA
  1.15-r3 rejects non-null `pbSecretKey`; KeePassDX 4.5.5 reports
  `HeaderHmacMismatchException`. The profile is retained as advanced/non-portable
  with complete raw evidence, not marked interoperable. The mandatory Android
  KDBX4 save/reopen corpus and policy decision were subsequently closed. See
  `evidence/task-04d/REPORT.md`.
- `TASK-04E`: **executed 2026-09-28 on physical SM-X810**. Completed the
  K2PA 1.15-r3 and KeePassDX 4.5.5 round-trip corpus for AES-KDF 600,000 rounds,
  Argon2d v1.0, Argon2d v1.3 (ChaCha20), and Argon2id v1.3. Reopen confirmed
  preservation of history, unknown fields, custom data, and binary attachments.
  Reverse creator round-trip verified (KeePassDX created -> Monica edited/saved ->
  KeePassDX reopened). Non-empty Argon2 secret/associated data confirmed as
  advanced/non-portable failure-classification case with complete K2PA and
  KeePassDX logs. All 4 physical acceptance instrumentation tests passed. See
  `evidence/task-04e/REPORT.md`.
- `TASK-04F`: **closed 2026-09-28**. The internal and SAF paths were audited,
  and the existing WebDAV/OneDrive code plus revision-keyed outbox/rebase
  contracts were recorded as optional compatibility support. Google Drive was
  confirmed dormant because `GOOGLE_DRIVE_ENTRY_ENABLED=false`. No remote
  account, token, endpoint, or live upload was required for Issue 04 closure.
  The final policy is to preserve each decoded KDBX header profile, never
  silently tune/lower it, retain secret/associated data as advanced/non-portable,
  and leave the Argon2id candidate/default deferred. See
  `evidence/task-04f/REPORT.md`.
- `TASK-04G` (optional): legacy and broad compatibility follow-up for KDBX3,
  key-file-only, desktop KeePass/KeePassXC reverse creator, and other explicitly
  requested compatibility surfaces.
- `TASK-04H` (optional): WebDAV/OneDrive compatibility validation if the product
  later promises those transports. Supply controlled accounts/fixtures and test
  authentication, conditional writes, ETag/version conflicts, rebase/retry,
  process death, outbox deduplication, remote reopen/verification, and the
  local-commit/remote-pending state. TASK-04H must not reopen Issue 04.
- Full repository unit-test failures remain a separate cleanup/reclassification
  task. They block TASK-04 only when a failing test touches KDBX crypto,
  credential, recovery, or SAF behavior in the scoped acceptance. Optional
  WebDAV/OneDrive failures belong to TASK-04H only if that compatibility task is
  explicitly started.

Known non-blocking residuals remain explicit: SAF has a provider TOCTOU window,
no provider-level CAS, and writer locks are process-local; live SAF-provider
runs remain deferred until the product has a test provider. WebDAV/OneDrive live
account runs are optional compatibility work, not unresolved Issue 04 gates.
The current Android external save corpus is complete for the scoped KDBX4
profiles (AES-KDF 600,000; Argon2d v1.0/v1.3; Argon2id v1.3), while the
non-empty secret/associated-data profile remains advanced/non-portable. The
TASK-04E reverse creator is KDBX3.1, not KDBX4. KDBX3 breadth, key-file-only,
desktop clients, and a low/mid/high device matrix remain outside Issue 04.

Issue 04 is **CLOSED**. TASK-04G and TASK-04H are not started and are only
justified by future explicit product requirements for those optional
compatibility surfaces.

### SAF-only and optional-remote boundary

后续如启动 SAF-only 验收任务，该任务与 WebDAV/OneDrive、TASK-04G 及桌面/legacy
兼容性任务相互独立。Remote 不属于 SAF 任务依赖、验收项或阻塞条件；TASK-04G
和 TASK-04H 同样不属于依赖、验收项或阻塞条件。缺少 remote 账号、服务、token、
桌面客户端或兼容性 fixture，不得暂停或扩大 SAF 任务，也不得重新打开已关闭的
Issue 04。SAF-only 任务只能依据 provider read/write-back、candidate/recovery、
revision/hash、取消和 process-death 证据判定 PASS、DEFERRED 或 BLOCKED。
