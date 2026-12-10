# Monica Kotpass fork

This module vendors the Kotpass 0.10.0 Kotlin/JVM source at upstream commit
`4b6455872fb882b74787c9ba18dd7024a9dde69d` (MIT license in `LICENSE.txt`).
It remains in the original `app.keemobile.kotpass` packages to keep existing
application source compatible.

Monica's patch is limited to `cryptography/format/Argon2Kdf.kt`: it exposes an
optional provider boundary used by KDBX encode/decode, passes the complete
Argon2 parameter set through that boundary, and falls back to Kotpass's original
Kotlin engine when no provider result is available. No KDBX header values are
rewritten by the provider integration.

The app module supplies the provider using its existing Rust JNI library. The
Kotlin Argon2 implementation remains the fallback and the compatibility
baseline. See `../rust-jni/native/argon2/LICENSE` and its source headers for the
Argon2 reference implementation license and attribution.
