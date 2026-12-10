# TASK-04D Android KDBX secret/associated-data interop report

Date: 2026-09-27

Status: **executed; Issue 04 remains open**.

## Source and device

| Item | Evidence |
| --- | --- |
| Baseline commit | `686ed2030539c5fb26d2a34b4f14b27952aaec28` |
| Working-tree source commit | `686ed2030539c5fb26d2a34b4f14b27952aaec28` plus uncommitted TASK-04D patch |
| Serial | `R52N80SAVVT` |
| Model/device | `SM-X810` / `gts9pwifi` |
| ABI | `arm64-v8a` |
| Android/API | Android 16 / API 36 |
| Physical guard | `ro.kernel.qemu=0` |
| K2PA | 1.15-r3, versionCode 251 |
| KeePassDX | 4.5.5, versionCode 45500 |
| Android CLI | 1.0.16406183 |

## Code change and regression coverage

The Kotpass KDBX4 Argon2 header implementation already encoded `K` and `A` as
`VariantItem.Bytes`, decoded them as byte strings, and passed both values through
`KeyTransform` to the Argon2 provider. TASK-04D corrects stale comments that
called these fields unsupported and adds
`KdbxArgon2SecretAssociatedDataTest`.

The new tests cover:

- exact KDF Variant Dictionary bytes before and after read/write;
- non-empty secret and associated data semantic preservation;
- real KDBX4 Argon2d v1.3 plus non-empty secret/AD plus Twofish encode/reopen;
- exact cipher, Argon2 variant/version, memory, iterations, parallelism, secret,
  and associated-data consistency;
- wrong composite credential failing with `CryptoError.InvalidKey` and no decoded
  success result.

## Build artifacts

| Artifact | Path | SHA-256 |
| --- | --- | --- |
| App APK | `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092712-02.APK` | `2f9baaeecc840cef6ab9ad3ecbcd1f50eb8340d8e6785b1d543020f52b061723` |
| Test APK | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `6ea0e2704608a3398a66f4d6c56688f50f5b168de416666c7c4982d60ca66eda` |

`assembleDebug`, `assembleDebugAndroidTest`, and serial `adb install -r` both
completed successfully. The first Gradle connected invocation was intentionally
retained as a tooling failure: the custom uppercase `.APK` name made ddmlib see
an empty main APK list. Direct `adb am instrument` was then used with the
already-installed APKs, as required by the Android CLI fallback procedure.

## Test results

| Command / invocation | Result |
| --- | --- |
| `:kotpass:test` | PASS, including new K/A tests |
| focused `testDebugUnitTest` | PASS: retuning and transaction contract tests |
| `compileDebugKotlin` | PASS after serialized clean rebuild; 7m56s |
| full `testDebugUnitTest` | **FAIL baseline residual**: 1,948 tests, 56 failures, 2 skipped |
| `assembleDebug` | PASS |
| `assembleDebugAndroidTest` | PASS |
| physical benchmark | PASS: 1 test, 190.388s |
| physical retuning success | PASS: 1 test, 12.553s |
| physical failure paths | PASS: 1 test, 3.194s |
| physical recovery seed | PASS: 1 test, 1.446s |
| physical recovery verify | PASS: 1 test, 1.227s |

Raw instrumentation and AndroidRuntime files are under `evidence/task-04d/raw/`.
The AndroidRuntime captures contain normal `am` runner startup and VM exit only;
the fatal scan found no `FATAL EXCEPTION`, `Caused by`, or application crash.

## Secret/associated-data root cause

Monica/Kotpass is not dropping or rewriting the fields. The new JVM test proves
the KDBX Variant Dictionary bytes and decoded semantics survive a byte-level
round trip. The physical TASK-04C benchmark already proved that native Rust JNI
and the exact Kotlin Argon2 fallback produce the same digest while receiving the
non-empty secret and associated data. Physical retuning also encoded and reopened
the profile with Twofish and converged the normal recovery state.

The scoped external-client blocker is therefore capability, not a confirmed
Monica/Kotpass encoding or derivation defect:

- K2PA 1.15-r3 rejects the profile explicitly in
  `KeePassLib.Cryptography.KeyDerivation.Argon2Kdf.Transform` with
  `Unsupported configuration: non-null pbSecretKey`.
- KeePassDX 4.5.5 reaches KDBX open and reports
  `HeaderHmacMismatchException`; this is consistent with a client that does not
  derive the key using the file's non-empty K/A values.

The complete raw K2PA log, KeePassDX log, AndroidRuntime logs, input fixture, and
SHA manifest remain archived from TASK-04C. The profile is classified as
**advanced/non-portable**. No field is cleared, truncated, ignored, or silently
translated, and no default profile was changed to satisfy either client.

## Interoperability matrix

The matrix below combines the retained TASK-04C physical client evidence with
the TASK-04D Monica regression and physical rerun. `not repeated` is intentionally
not reported as pass.

| Profile | K2PA open/save/Monica reopen | KeePassDX open/save/Monica reopen | Monica native/reopen |
| --- | --- | --- | --- |
| AES-KDF 600,000 / AES | pass / pass / pass | pass / not repeated / not repeated | pass |
| Argon2d v1.0 / AES | pass / not repeated / not repeated | pass / not repeated / not repeated | pass |
| Argon2d v1.3 / ChaCha20 | pass / not repeated / not repeated | pass / not repeated / not repeated | pass |
| Argon2id v1.3 / AES | pass / not repeated / not repeated | pass / pass / pass | pass, exact Kotlin fallback |
| Argon2d v1.3 + non-empty secret/AD / Twofish | **fail / blocked / blocked** | **fail / blocked / blocked** | pass; classified non-portable |

For every successful Monica retuning cell, history, unknown/custom fields,
meta custom data, and binary payload were preserved. The external round-trip
fixtures that were actually saved by K2PA and KeePassDX were reopened by Monica
with the exact expected profile and semantic content in TASK-04C.

## Recovery ledger and remaining acceptance gates

Physical retuning and recovery retained the expected states:

- successful local commit: `DURABLE/APPLIED/NONE`;
- wrong credential, stale revision, candidate verification failure, replacement
  failure, and cancellation: base preserved; no false success;
- replacement failure: `ABORTED/ABORTED/NONE`;
- process restart on base/candidate/unknown revision: `ABORTED/ABORTED/NONE`,
  `DURABLE/APPLIED/NONE`, and `CONFLICT/CONFLICT/NONE` respectively;
- all cells used local internal storage, so `remoteState=NONE` is correct;
  no remote upload claim is made.

Still incomplete and explicitly not ratified:

- low/mid/high physical ARM64 device matrix; only SM-X810 is available;
- SAF and remote working-copy/upload phase measurements;
- KDBX3, key-file-only, and combined password/key-file credentials;
- full external save/reopen corpus for every non-secret profile;
- reverse creator and desktop KeePass/KeePassXC coverage;
- full repository JVM suite's existing 56 failures.

The next tasks are **TASK-04E** for the expanded KeePass/KeePassXC/KeePassDX
round-trip corpus and reverse creator, and **TASK-04F** for credentials,
KDBX3, SAF/remote phases, device matrix, and final floor/default ratification.
Issue 04 remains **open** until its default ratification gates are all met.
