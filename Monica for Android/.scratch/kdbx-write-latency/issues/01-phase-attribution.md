Part of: kdbx-write-latency
Type: research
Status: resolved

## Question

What is the measured time breakdown for representative local KDBX writes on target devices: load/decode, mutation/build, KDF, XML serialization/compression, encryption/block framing, temporary-file/revision work, atomic replace/SAF I/O, and remote work? Define a repeatable benchmark matrix and decide which phase is the first optimization target.

## Answer

No target-device phase breakdown is currently present. The app only times the
temporary-artifact `encode` interval, which includes Kotpass KDF/serialization/
encryption and revision hashing but excludes load, mutation, final replacement,
SAF, and remote work. A prior 27,594 ms trace is therefore not a KDF-only or
end-to-end measurement.

The first gate is proving native dispatch in the installed APK: Kotpass silently
falls back to its sequential Kotlin Argon2 engine when `libmonica_rust_jni.so`
is missing, the ABI is absent, JNI fails, or parameters are unsupported. The
worktree has no generated `.so`; the Rust build is a separate `cargo ndk` step.
The bridge accepts Argon2d v1.0/v1.3 and calls the bundled reference C
implementation, including `argon2_ctx` for secret/additional data. It currently
does not prove K2PA-equivalent architecture-specific throughput.

Use the phase boundaries and matrix in [the research note](../research/01-phase-attribution.md): warm/cold cache, internal/SAF/remote storage, small/representative/large databases, individual versus batched custom-field/passkey/Steam writes, native enabled/disabled, and exact KDF controls. Record native-hit/fallback reason, KDF and encode separately, and report median/p95 on named devices. Optimize dispatch/packaging first; then KDF only if it dominates; otherwise target SAF/remote I/O or duplicate encode count. Do not lower existing KDF settings implicitly. The two-second target is accepted only as a measured p95 on a specified device matrix.
