# Native Argon2d dispatch and throughput findings

## Conclusion

The Kotlin dispatch and the Rust/C implementation are logically connected, and
the C `argon2_context` declaration matches the bundled upstream header. The
current checkout nevertheless cannot execute that path in a normal local
Gradle build: there is no `app/src/main/jniLibs/*/libmonica_rust_jni.so`, and
`app/build.gradle` has no Rust build task or `rust-jni` dependency. The native
library is generated only by CI's separate `cargo ndk` step. With the library
missing, `System.loadLibrary("monica_rust_jni")` is caught and the provider
returns `null`; Kotpass then deliberately runs its Kotlin `Argon2Engine`.
Therefore the observed 5+ second writes are not evidence that the native C
implementation is slow or produces wrong bytes. They primarily demonstrate a
packaging/dispatch miss.

## Dispatch trace

* `KeePassCodecSupport` installs a provider at object initialization and passes
  all KDBX parameters through (`app/src/main/java/takagi/ru/monica/utils/KeePassCodecSupport.kt:11-27`).
* `Argon2Kdf.transformKey` accepts the provider result only when it is exactly
  32 bytes; any `null` or wrong length falls back to `Argon2Engine`
  (`kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/format/Argon2Kdf.kt:47-73`).
  `Argon2Engine.fillMemoryBlocks` is a Kotlin loop over passes, slices, and
  lanes (`kotpass/src/main/kotlin/app/keemobile/kotpass/cryptography/engines/Argon2Engine.kt:100-120`),
  so this fallback is expected to be materially slower on high-memory KDFs.
* `RustKeePassArgon2Core.ensureLoaded` calls `System.loadLibrary` once and
  converts any load/link error into `nativeAvailable = false`
  (`app/src/main/java/takagi/ru/monica/rustcore/RustKeePassArgon2Core.kt:14-27`).
  `derive` then returns `null` when unavailable (`:41-58`), with no diagnostic
  that would distinguish a missing ABI from a native return error.
* The worktree has no generated `libmonica_rust_jni.so` under
  `app/src/main/jniLibs`; the only checked-in native libraries are MDBX
  libraries in `mdbx-engine/src/main/jniLibs`. `app/build.gradle` only excludes
  MDBX JNI libraries and contains no Rust build hook (`app/build.gradle:200-207`).
* CI explicitly performs the missing step before Gradle: `cargo ndk -t
  arm64-v8a -t armeabi-v7a -o ../app/src/main/jniLibs build --release`, then
  asserts both files and verifies that both APK entries contain
  `libmonica_rust_jni.so` (`../.github/workflows/Android.yml:40-54,67-90`; same
  checks in `../.github/workflows/Android-Preview.yml:67-80,185-205`). A local
  `assembleDebug`/`assembleRelease` without that step therefore always uses
  the fallback.

## Variant and ABI correctness

The Rust function accepts KDBX Argon2d only (`variant == 0`) and versions 1.0
or 1.3 (`rust-jni/src/lib.rs:405-407`), which matches the KDBX Argon2d path.
It converts memory bytes to the C API's KiB unit after requiring a 1024-byte
multiple (`:408-415`), preserves password/salt/secret/associated data, and
passes `lanes == threads == parallelism` (`:449-469`). With no secret or AD it
uses `argon2_hash`; with either present it uses `argon2_ctx`, so the optional
KDBX fields are not silently discarded (`:430-469`).

The locally declared `Argon2Context` has the same field order and widths as the
bundled C `argon2_context`: pointers, `uint32_t` lengths/costs, `size_t`
allocator callback arguments, then flags (`rust-jni/src/lib.rs:20-39`;
`rust-jni/native/argon2/include/argon2.h:161-218`). No source-level ABI defect
was found for the supported 32/64-bit Android ABIs. The existing instrumented
test exercises version 1.3 with secret and associated data and checks the known
answer (`app/src/androidTest/java/takagi/ru/monica/rustcore/RustKeePassArgon2InstrumentedTest.kt:11-33`),
but it cannot run successfully unless the generated JNI library is installed.

## Why this does not yet establish K2PA speed

The bundled implementation is the PHC Argon2 reference C source, compiled by
`rust-jni/build.rs` with `-O3`, `-std=c89`, and `-pthread`
(`rust-jni/build.rs:4-22`; provenance in `rust-jni/native/argon2/README.md:1-10`).
That is a valid parallel C implementation, but the repository has no benchmark
comparing it with Kotpass or K2PA, no native-hit counter, and no compiler/CPU
feature report. K2PA's `argon2kt` AAR is a separate prebuilt native artifact;
its public API can hash Argon2d but only accepts password and salt, not KDBX
secret/associated-data fields. Reusing it directly would therefore be
incorrect for KDBX files that set those fields. A speed claim requires an APK
with the generated library and a device benchmark that records native hit vs
fallback, exact KDF parameters, and median/p95 KDF time.

## Recommended resolution

1. Make the native build/package step part of every benchmarkable local build
   (or fail the benchmark when `libmonica_rust_jni.so` is absent). Verify the
   APK's `lib/<abi>/libmonica_rust_jni.so` entry and log a native-hit marker.
2. Run the phase matrix from issue 01 with native enabled and disabled. Only
   optimize Argon2 after proving it dominates the encode interval.
3. If native C remains slower than K2PA after confirmed dispatch, benchmark
   identical Argon2d parameters and inspect compiler/ABI flags. Prefer a
   maintained libargon2 build that supports `argon2_ctx` (secret/AD), or add
   architecture-specific optimized code; do not substitute K2PA's two-buffer
   API when KDBX optional fields are present.

## Sources

All implementation claims above are based on the repository sources cited
inline. The Argon2 C API and context layout are from the bundled PHC reference
header (`rust-jni/native/argon2/include/argon2.h`), whose README records the
upstream commit and licenses (`rust-jni/native/argon2/README.md:1-10`).
