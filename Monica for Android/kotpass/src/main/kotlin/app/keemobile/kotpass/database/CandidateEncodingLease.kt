package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.cryptography.format.CipherProvider
import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import app.keemobile.kotpass.xml.DefaultXmlContentParser
import app.keemobile.kotpass.xml.XmlContentParser
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * An opaque lease for candidate artifact verification.
 *
 * Encapsulates the expected raw header bytes, credential fingerprint,
 * full artifact digest & length, and the transformed key derived during candidate encoding.
 * Strictly single-use: upon verification success, failure, or close, all secret materials
 * are zeroized and the lease enters a terminal state.
 */
public class CandidateEncodingLease private constructor(
    private val expectedHeaderBytes: ByteArray,
    private val credentialIdentityHash: ByteArray,
    private val expectedArtifactSha256: ByteArray,
    private val expectedArtifactLength: Long,
    private val transformedKey: ByteArray
) : AutoCloseable {

    private enum class State { ENCODED, VERIFYING, VERIFIED, CLOSED }

    private val lock = Any()
    private var state: State = State.ENCODED

    public fun reopenSameArtifact(
        input: InputStream,
        credentials: Credentials,
        contentParser: XmlContentParser = DefaultXmlContentParser,
        cipherProviders: List<CipherProvider> = BaseCiphers.entries,
        diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
    ): KeePassDatabase {
        val localKeyCopy: ByteArray
        synchronized(lock) {
            check(state == State.ENCODED) {
                "CandidateEncodingLease cannot verify in state $state (single-use only)"
            }
            state = State.VERIFYING
            localKeyCopy = transformedKey.copyOf()
        }

        try {
            // 1. Verify credential identity matches the credentials used during candidate encoding
            val currentCredHash = credentials.computeIdentityFingerprint()
            if (!MessageDigest.isEqual(credentialIdentityHash, currentCredHash)) {
                throw SecurityException("Credentials identity changed between encode and verify")
            }

            // 2. Wrap input stream to track read length and SHA-256
            val digest = MessageDigest.getInstance("SHA-256")
            val countingStream = CountingDigestInputStream(input, digest)

            // 3. Decode candidate using shared internal decoder
            val reopened = decodeInternal(
                inputStream = countingStream,
                credentials = credentials,
                validateHashes = true,
                contentParser = contentParser,
                cipherProviders = cipherProviders,
                diagnostics = diagnostics,
                expectedRawHeaderBytes = expectedHeaderBytes,
                preverifiedTransformedKey = localKeyCopy
            )

            // 4. Ensure input stream is consumed completely and verify artifact identity
            countingStream.consumeRemainingToEof()
            val actualLength = countingStream.bytesRead
            val actualSha256 = digest.digest()

            if (actualLength != expectedArtifactLength ||
                !MessageDigest.isEqual(expectedArtifactSha256, actualSha256)
            ) {
                throw SecurityException("Candidate artifact byte identity or length mismatch")
            }

            synchronized(lock) {
                state = State.VERIFIED
                zeroizeInternal()
            }
            return reopened
        } catch (t: Throwable) {
            synchronized(lock) {
                state = State.CLOSED
                zeroizeInternal()
            }
            throw t
        } finally {
            localKeyCopy.fill(0)
        }
    }

    override fun close() {
        synchronized(lock) {
            state = State.CLOSED
            zeroizeInternal()
        }
    }

    private fun zeroizeInternal() {
        transformedKey.fill(0)
        credentialIdentityHash.fill(0)
    }

    internal companion object {
        internal fun create(
            headerBytes: ByteArray,
            credentialHash: ByteArray,
            artifactSha256: ByteArray,
            artifactLength: Long,
            transformedKey: ByteArray
        ): CandidateEncodingLease = CandidateEncodingLease(
            expectedHeaderBytes = headerBytes.copyOf(),
            credentialIdentityHash = credentialHash.copyOf(),
            expectedArtifactSha256 = artifactSha256.copyOf(),
            expectedArtifactLength = artifactLength,
            transformedKey = transformedKey.copyOf()
        )
    }
}

internal class CountingDigestInputStream(
    private val input: InputStream,
    private val digest: MessageDigest
) : InputStream() {
    var bytesRead: Long = 0L
        private set

    override fun read(): Int {
        val b = input.read()
        if (b != -1) {
            bytesRead++
            digest.update(b.toByte())
        }
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = input.read(b, off, len)
        if (count > 0) {
            bytesRead += count
            digest.update(b, off, count)
        }
        return count
    }

    fun consumeRemainingToEof() {
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            bytesRead += count
            digest.update(buffer, 0, count)
        }
    }

    override fun close() {
        // No-op: decodeInternal wraps this stream in a Source and closes it on completion,
        // but CandidateEncodingLease needs to consume the remaining stream to EOF afterwards.
        // The outer caller of reopenSameArtifact owns the input lifecycle.
    }
}

internal class CountingDigestOutputStream(
    private val output: OutputStream,
    private val digest: MessageDigest
) : OutputStream() {
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        output.write(b)
        bytesWritten++
        digest.update(b.toByte())
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > 0) {
            output.write(b, off, len)
            bytesWritten += len
            digest.update(b, off, len)
        }
    }

    override fun flush() {
        output.flush()
    }

    override fun close() {
        output.close()
    }
}
