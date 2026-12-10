# KDBX write latency: phase attribution and benchmark plan

Date: 2026-09-26

## Evidence and current attribution

The current write entry point is `KeePassKdbxService.mutateDatabase`. It obtains
the per-database mutex, uses the loaded-database cache when available, applies a
mutation plan, and calls `writeDatabase` once ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7463-L7491)). A warm-cache mutation therefore does not necessarily pay a file read or KDBX decode; a cold mutation does (`loadDatabase` reads the source and calls `decodeDatabaseWithFallback`, [source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7498-L7535)). Credential fallback can also perform more than one decode/KDF attempt ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7569-L7625)).

The only shipped phase timing is around `encodeDatabaseArtifact`: the clock starts immediately before Kotpass `encode`, and ends after the temporary KDBX artifact is written and its SHA-256 revision is calculated ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L7980-L8021), [source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L286-L294)). It does **not** include mutation/build, source load/decode, final local replacement, SAF work, or remote upload/verification. The existing repository trace of `27,594 ms` for a 374,118-byte KDBX (Argon2d, 41 rounds, 64 MiB, parallelism 2) is consequently an encode-artifact duration, not an end-to-end write or a KDF-only duration (see [`docs/kdbx-write-performance-research.md`](../../../docs/kdbx-write-performance-research.md), “Why K2A Can Save the Same KDBX Much Faster”). There is no controlled target-device measurement proving that K2PA's reported roughly two seconds has the same phase boundary.

After encoding, internal storage copies the artifact to `<file>.tmp`, flushes and `fd.sync()`s it, renames the old file to `<file>.bak`, and atomically renames the temporary file ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8872-L8899)). SAF/external storage additionally reads and hashes the original, creates a recovery copy, writes through `ContentResolver`, re-reads and hashes the result, and may restore the recovery copy on failure ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8920-L8968)). Remote sources add working-copy synchronization or enqueue an upload after the local write ([source](../../../app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt#L8042-L8080)). These phases can explain a several-second end-to-end delay even when KDF is fast.

## Native Argon2 dispatch must be proven first

Kotpass's provider hook receives the complete KDBX Argon2 parameter set and falls
back to its Kotlin `Argon2Engine` when the provider returns null or a wrong-sized
result ([provider source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt#L5-L73)). The Kotlin engine fills each pass, slice, and lane in nested loops; its `parallelism` value does not create worker threads ([engine source](../../../kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/engines/Argon2Engine.kt#L111-L145)).

The JNI bridge accepts only Argon2d (`variant == 0`) and versions 1.0/1.3, converts bytes and memory from the KDBX units, and calls the bundled reference C `argon2_hash` when secret/additional data are absent or `argon2_ctx` when they are present ([bridge source](../../../rust-jni/src/lib.rs#L391-L467)). JNI failure returns null, which silently selects the slow Kotlin fallback. The native library is a generated artifact: `rust-jni/README.md` requires a separate `cargo ndk ... build --release` step, and this worktree currently contains neither `app/src/main/jniLibs/libmonica_rust_jni.so` nor a built copy under `app/build`. Therefore an APK assembled without that prebuild, or for an ABI not present in the APK, will exercise Kotlin despite the provider code being present. Verify the installed APK's `lib/<abi>/libmonica_rust_jni.so` and log a native invocation counter before comparing throughput.

The C source is the reference Argon2 implementation compiled with `-O3` and
`-pthread` ([build source](../../../rust-jni/build.rs#L1-L22)); no evidence in this
repository establishes that it has the same architecture-specific optimizations
or thread scheduling as the K2PA build. A native call is therefore necessary but
not sufficient to explain K2PA's speed.

## Repeatable benchmark matrix

Run on each target device/ABI in a release-like build, with the same KDBX bytes,
password, key file, KDF header, and cipher. Use at least 10 repetitions after one
warm-up for each cell; run five cold-cache repetitions separately. Report median,
p95, min/max, CPU ABI, thermal/battery state, database byte size, entry count,
KDF algorithm/version/rounds/memory/parallelism, and whether the native provider
was invoked or Kotlin fallback was used.

| Dimension | Cells |
| --- | --- |
| Database | small (~100 KiB), representative (~374 KiB), large (5-25 MiB) |
| Storage | internal file; SAF `content://` provider; remote working copy (if used) |
| Cache | warm loaded session; cold load/decode; invalid-credential fallback control |
| Operation | one custom-field update; one passkey bind; one Steam token + attachment; same actions batched in one mutation; repeated separate mutations control |
| KDF/backend | exact existing Argon2d parameters; same parameters with native provider disabled; same parameters with native provider enabled; AES-KDF control where available |

Instrument one operation with monotonic timestamps at these boundaries:

`queueWait` (request to mutex ownership), `loadRead`, `decode`, `mutationBuild`,
`kdf` (inside the provider and Kotlin fallback), `encodeXmlAndEncrypt` (the
remaining `encode` duration), `artifactRevision`, `localAtomicReplace`,
`safRecoveryAndWrite`, `remoteUpload`, `remoteVerify`, and `total`. Include a
per-encode native-call count and a fallback reason (`library missing`, `JNI
error`, `unsupported parameters`, or `wrong output length`). A provider timing
alone must not include JNI array conversion if the goal is to compare the true
application cost; report both native-body and end-to-end KDF timings.

The first implementation of this measurement can be diagnostic-only: keep the
existing KDF settings and file safety behavior unchanged. A known-answer test
must compare native and Kotlin output for Argon2d v1.0 and v1.3, with and without
secret/additional data, before enabling native results for production writes.

## Decision rule for the first optimization target

1. **Dispatch gate:** If the installed APK has no matching `.so`, native-call
   count is zero, or any sample falls back, fix native packaging/ABI/dispatch
   and rerun. This is the first target because no KDF comparison is meaningful
   until both backends execute.
2. **KDF gate:** With native dispatch proven, if KDF is at least 60% of warm
   `total` or encode time, optimize the Argon2d backend (C build flags,
   threading, JNI copies, and parameter handling) while preserving exact output.
   Do not lower existing KDF work implicitly; changing KDF parameters is an
   explicit credential re-encryption operation.
3. **Write/SAF gate:** If KDF is below 40% and SAF/recovery/remote phases dominate,
   optimize the storage path or defer remote upload while retaining revision
   checks and crash-safe replacement.
4. **Write-count gate:** If one user action records more than one encode, fix the
   writer/session batching boundary before micro-optimizing a single encode.
   Compare the batched operation against the repeated-mutation control using the
   same final database state.

The roughly two-second goal is only accepted when p95 total latency for the
representative database and operation is at or below two seconds on a named
device matrix. Otherwise report the measured lower bound by phase; moving work
to a background queue improves responsiveness but does not reduce elapsed time.

## Primary sources

- Monica `KeePassKdbxService` and Kotpass sources linked above.
- Monica Rust JNI bridge/build instructions: [`rust-jni/README.md`](../../../rust-jni/README.md), [`rust-jni/build.rs`](../../../rust-jni/build.rs).
- K2PA and KeePassDX source links collected in [`docs/kdbx-write-performance-research.md`](../../../docs/kdbx-write-performance-research.md#findings-from-k2a).
