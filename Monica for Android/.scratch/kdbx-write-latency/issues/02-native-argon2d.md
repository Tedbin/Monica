Part of: kdbx-write-latency
Type: research
Status: resolved
Blocked by: 01

## Question

Does the current Rust/JNI Argon2 provider actually execute for KDBX Argon2d (variant, version, salt, secret/additional data, rounds, memory, parallelism), and does it produce the same bytes and materially better throughput than Kotpass's Kotlin engine and K2PA's native C path? If not, identify the exact ABI/variant/build/dispatch defect and select a compatible implementation.

## Answer

The bridge is correctly wired for Argon2d KDBX parameters and its Rust
`Argon2Context` matches the bundled PHC C header; no variant, version, salt,
secret/AD, or callback ABI defect was found. The observed slowdown is explained
by dispatch: this checkout has no generated `libmonica_rust_jni.so`, and the
Gradle build does not generate it. `System.loadLibrary` therefore fails, the
provider returns `null`, and Kotpass intentionally falls back to its sequential
Kotlin Argon2 engine. CI builds the `.so` in a separate `cargo ndk` step and
verifies APK entries, but a local Gradle build without that step cannot measure
native throughput.

The C implementation is the upstream reference implementation built with
`-O3 -pthread`; K2PA's prebuilt API does not accept KDBX secret/associated-data
fields, so it is not a drop-in replacement for all KDBX files. First package
and verify the JNI library, record native-hit/fallback reasons, and rerun issue
01's phase matrix. Only if native-hit timings remain slower should an optimized
libargon2 build with full `argon2_ctx` support be evaluated.

Findings: [research note](../research/02-native-argon2d.md)
