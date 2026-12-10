# Bundled Argon2 reference C

The source files here are from `P-H-C/phc-winner-argon2` commit
`f57e61e19229e23c4445b85494dbf7c07de721cb`. The upstream source offers either
CC0-1.0 or Apache-2.0 licensing; `LICENSE` contains both license texts and each
source file retains its upstream attribution header.

The build compiles the reference implementation into `libmonica_rust_jni.so`.
The Rust bridge calls `argon2_hash` for Argon2d inputs without secret or
associated data, and uses the same upstream `argon2_ctx` context API when those
optional KDBX parameters are present.
