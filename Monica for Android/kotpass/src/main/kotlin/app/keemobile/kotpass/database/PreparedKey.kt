package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.KeyTransform
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import java.security.MessageDigest

/**
 * An opaque, single-use container for precomputed KDF key material.
 *
 * Encapsulates the fresh KDF parameters (including fresh salt/seed) and the derived
 * transformed key. Strictly single-use: upon consume or close, the transformed key
 * is zeroized.
 */
public class PreparedKey private constructor(
    public val kdfParameters: KdfParameters,
    private val transformedKey: ByteArray,
    private val credentialIdentityHash: ByteArray
) : AutoCloseable {

    private val lock = Any()
    private var consumedOrClosed = false

    public fun consumeOnce(credentials: Credentials): Pair<KdfParameters, ByteArray> {
        synchronized(lock) {
            check(!consumedOrClosed) { "PreparedKey has already been consumed or closed" }
            val currentHash = credentials.computeIdentityFingerprint()
            if (!MessageDigest.isEqual(credentialIdentityHash, currentHash)) {
                throw SecurityException("Credentials identity changed since key was prepared")
            }
            consumedOrClosed = true
            val keyCopy = transformedKey.copyOf()
            zeroizeInternal()
            return kdfParameters to keyCopy
        }
    }

    override fun close() {
        synchronized(lock) {
            consumedOrClosed = true
            zeroizeInternal()
        }
    }

    private fun zeroizeInternal() {
        transformedKey.fill(0)
        credentialIdentityHash.fill(0)
    }

    public companion object {
        public fun prepare(
            kdfParameters: KdfParameters,
            credentials: Credentials,
            diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
        ): PreparedKey {
            val key = KeyTransform.transformedKey(kdfParameters, credentials, diagnostics)
            return PreparedKey(
                kdfParameters = kdfParameters,
                transformedKey = key,
                credentialIdentityHash = credentials.computeIdentityFingerprint()
            )
        }
    }
}
