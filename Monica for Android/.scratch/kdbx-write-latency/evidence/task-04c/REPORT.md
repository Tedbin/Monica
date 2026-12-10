# TASK-04C physical ARM64 acceptance report

Date: 2026-09-27

Status: **executed, acceptance incomplete, Issue 04 remains open**.

The user narrowed the external-client scope to Android K2PA and KeePassDX.
Desktop KeePass and KeePassXC were not tested and are not claimed here.

## Device and build

| Item | Evidence |
| --- | --- |
| Serial | `R52N80SAVVT` |
| Manufacturer/model/device | Samsung `SM-X810` / `gts9pwifi` |
| ABI | primary `arm64-v8a`; abilist `arm64-v8a,armeabi-v7a,armeabi` |
| Android/API | Android 16 / API 36 |
| Physical guard | `ro.kernel.qemu=0` |
| SoC/board | `SM8250` / `kona` (reported properties) |
| RAM | `MemTotal: 7,807,372 kB` |
| Git HEAD / BuildConfig SHA | `2ca519834ea10792d9d66b347a0b5412c40b4c4c` / `2ca51983` |
| App APK | `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092712-06.APK` |
| App APK SHA-256 | `1006cd6c37791bc5dde06a63491dc288da3d38e8b60baffddaa532b534fe48d1` |
| Test APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Test APK SHA-256 | `42b1df9765a5c82b86a34c4d78bde2e362ef6c670e8aaf26c611a3c6d3abd1f4` |
| Signing/native packaging | both APKs verify with APK Signature Scheme v2; app contains `lib/arm64-v8a/libmonica_rust_jni.so` (739,520 bytes) |

Android CLI 1.0.16406183 installed both APKs with exit code 0. The forced delta
reinstall messages explicitly report successful transfer. Monica cold-started,
had a live process, and emitted no `FATAL EXCEPTION` in the captured
`AndroidRuntime` log.

Build/test status:

- `compileDebugAndroidTestKotlin` and `assembleDebugAndroidTest`: pass.
- Focused TASK-04B JVM tests, `:kotpass:test`, and `compileDebugKotlin`: pass
  (`13` focused app tests, no failures).
- Targeted physical instrumentation below: all six test invocations pass.
- Full `testDebugUnitTest`: **not green**: 1,948 tests, 56 failures, 2 skipped.
  The TASK-04 focused suite is green, but the full-suite failure remains a
  repository-level release blocker and is not hidden by this report.

## Physical benchmark

Method: one warm-up and 20 formal samples per KDF/encode cell. The synthetic
database is larger than 250 KiB. Times are milliseconds; p95 is nearest-rank.

| Profile/backend | KDF median / p95 / min-max | AES encode median / p95 / min-max | Result |
| --- | ---: | ---: | --- |
| AES-KDF 600,000 / AES | 1262 / 1590 / 1246-1605 | 1395 / 1758 / 1388-1778 | pass, 0 failures |
| Argon2d v1.0, 64 MiB, t=3, p=4 / Rust JNI | 273 / 341 / 237-347 | 467 / 509 / 422-513 | pass, native hit |
| Argon2d v1.3, 64 MiB, t=3, p=4 / Rust JNI | 303 / 350 / 260-364 | 492 / 546 / 397-549 | pass, native hit |
| Argon2id v1.3, 64 MiB, t=3, p=4 / exact Kotlin fallback | 1151 / 1457 / 1133-1464 | 1310 / 1594 / 1272-1600 | pass, native miss then exact fallback |
| Argon2d v1.3 with non-empty secret/AD / Rust JNI | 304 / 357 / 256-397 | 497 / 531 / 451-534 | pass, native hit |

Cipher comparison using Argon2d v1.3 / 64 MiB / t=3 / p=4:

| Cipher | Encode median / p95 / min-max | Result |
| --- | ---: | --- |
| AES | 492 / 546 / 397-549 | pass |
| ChaCha20 | 509 / 561 / 458-572 | pass |
| Twofish | 509 / 563 / 408-570 | pass |

Production and forced-fallback digests matched for every KDF profile. Argon2d
v1.0/v1.3, including non-empty secret/associated data, recorded one native call
and one native hit. Argon2id recorded one native call and zero hits, then used
the exact Kotlin parameters. No fallback lowered or translated a parameter.

Thermal status was `0` before and after. AP temperature changed 27.8 -> 38.4 C,
battery 27.4 -> 27.5 C, and skin 30.8 -> 34.3 C. Battery stayed at 89% on USB.
Instrumentation duration was 193.279 seconds, with no `AndroidRuntime` fatal.

## Retuning and recovery

Each successful retune authenticated the complete composite credential, bound
the current base revision, encoded exactly once, reopened the candidate, and
preserved content, history, unknown/custom fields, meta custom data, and binary.

| Target | Cipher | Elapsed | Encode count | Ledger/projection/outbox |
| --- | --- | ---: | ---: | --- |
| AES-KDF 600,000 | AES | 2918 ms | 1 | `DURABLE/APPLIED/NONE` |
| Argon2d v1.0 64 MiB/t3/p4 | AES | 807 ms | 1 | `DURABLE/APPLIED/NONE` |
| Argon2d v1.3 64 MiB/t3/p4 | ChaCha20 | 894 ms | 1 | `DURABLE/APPLIED/NONE` |
| Argon2id v1.3 64 MiB/t3/p4 | AES | 2755 ms | 1 | `DURABLE/APPLIED/NONE` |
| Argon2d v1.3 64 MiB/t3/p4 + secret/AD | Twofish | 837 ms | 1 | `DURABLE/APPLIED/NONE` |

Failure-path results:

| Injection | Result |
| --- | --- |
| Wrong credential | 0 encodes; base preserved; no intent |
| Stale base revision | 0 encodes; base preserved |
| Candidate verification failure | 1 encode; base preserved; no intent |
| Replacement failure | 1 encode; base preserved; `ABORTED/ABORTED/NONE` |
| Cancellation after verification, before intent | 1 encode; base preserved; no intent |

After an actual app force-stop, recovery converged as follows:

- current base revision -> `ABORTED/ABORTED/NONE`, load succeeds;
- current candidate revision -> `DURABLE/APPLIED/NONE`, load succeeds;
- unknown valid KDBX revision -> `CONFLICT/CONFLICT/NONE`, load succeeds.

All cases used local internal databases, so outbox state is correctly `NONE`.
This run does not claim a physical remote-upload/outbox network test.

## Android interoperability

Synthetic credential: password `task04c-password`. The fixture contains marker
content, an encrypted password, an original history entry, non-empty entry/meta
custom data, unknown field `External Unknown Field`, and binary `task04c.bin`.

### K2PA

Version: `1.15-r3` (`versionCode=251`, target SDK 35).

| Profile | Open | Save | Notes |
| --- | --- | --- | --- |
| AES-KDF 600,000 / AES | pass | pass | title changed to `...-K2PA`; output SHA-256 `fd0e2903f5d5b6ff5aed9ded8d12357e24771316cdd14948de296ceef6dbd7d6` |
| Argon2d v1.0 / AES | pass | not repeated | marker visible in root UI |
| Argon2d v1.3 / ChaCha20 | pass | not repeated | marker visible in root UI |
| Argon2id v1.3 / AES | pass | not repeated | opened the KeePassDX-saved round trip |
| Argon2d v1.3 + secret/AD / Twofish | **fail** | blocked | `System.ArgumentOutOfRangeException: Unsupported configuration: non-null pbSecretKey` |

K2PA sets `FLAG_SECURE`, so its screenshots are black. The archived UI XML,
profile filename, entry-detail fields, history, attachment, save result, and
full application log are the evidence. No `AndroidRuntime` fatal occurred.

### KeePassDX

Version: `4.5.5` (`versionCode=45500`, target SDK 36). The user-provided build
exposed screenshot mode, which is visible in the archived UI evidence.

| Profile | Open | Save | Notes |
| --- | --- | --- | --- |
| AES-KDF 600,000 / AES | pass | not repeated | marker visible |
| Argon2d v1.0 / AES | pass | not repeated | marker visible |
| Argon2d v1.3 / ChaCha20 | pass | not repeated | marker visible |
| Argon2id v1.3 / AES | pass | pass | title changed to `...-KeePassDX`; output SHA-256 `54e36c35c4d1b89eb6ef7eb08271d58408352760341f8dfe9fe897174bb1a5b1` |
| Argon2d v1.3 + secret/AD / Twofish | **fail** | blocked | `HeaderHmacMismatchException` while loading |

The failure remained on the credential screen and did not crash the process.
The application log records `Unable to load the database` and the full stack.

### Monica reopen and semantic verification

Physical instrumentation copied both externally saved files into Monica's
private source directory, decoded them, asserted the exact work profile/cipher,
and reopened them through `KeePassKdbxService.loadWorkspace`:

- K2PA round trip: AES, exact 600,000-round profile, history count 2, one binary;
- KeePassDX round trip: AES, exact Argon2id v1.3 64 MiB/t3/p4 profile, history
  count 2, one binary.

Both retained username/password, original historical title, unknown field,
entry custom data, meta custom data, and binary payload. The failed retuning
candidate never created a durable intent or replaced the shared base, so an
external client had no failed candidate that it could mistake for a successful
commit.

## Acceptance decision

TASK-04C provides valid physical ARM64 timing and recovery evidence for this
single device. It does **not** ratify a production default and does **not** close
Issue 04 because:

1. the non-empty secret/associated-data + Twofish fixture cannot be opened by
   either scoped Android external client;
2. only one physical device was measured, not the required low/mid/high matrix;
3. SAF and remote working-copy/upload phase measurements were not executed;
4. key-file-only, combined credentials, KDBX3, reverse-creator, and repeated
   external save cycles were not executed;
5. the full repository unit suite has 56 failures;
6. desktop KeePass/KeePassXC were explicitly excluded by the user and are not
   claimed as evidence.

No production default KDF changed, no KDF parameter was lowered or auto-tuned,
no composite-credential check was bypassed, generic metadata APIs did not regain
cipher/KDF fields, and Bitwarden/MDBX isolation was not modified.

Raw evidence, UI dumps, failure logs, and synthetic fixtures are stored beside
this report. `manifest.sha256` identifies every archived artifact.
