package app.keemobile.kotpass.diagnostics

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class CodecDiagnosticsTest {

    private fun createMinimalDb(credentials: Credentials): KeePassDatabase {
        val base = KeePassDatabase.Ver4x.create(
            rootName = "TestRoot",
            meta = Meta(name = "TestDb"),
            credentials = credentials
        )
        val argon2Params = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            salt = ByteArray(32) { 0x42.toByte() }.toByteString(),
            parallelism = 1u,
            memory = 1024u * 1024u, // 1 MiB for fast test
            iterations = 1u,
            version = 0x13u,
            secretKey = null,
            associatedData = null
        )
        return base.copy(
            header = base.header.copy(
                kdfParameters = argon2Params
            )
        )
    }

    @Test
    fun `encode and decode emit kdf trace events with correct phase and zero secrets`() {
        val passphrase = "test-secret-passphrase"
        val credentials = Credentials.from(EncryptedValue.fromString(passphrase))
        val db = createMinimalDb(credentials)

        val encodeEvents = CopyOnWriteArrayList<KdfTraceEvent>()
        val encodeDiagnostics = CodecDiagnostics(CodecPhase.MUTATION_ENCODE) { event ->
            encodeEvents.add(event)
        }

        val out = ByteArrayOutputStream()
        db.encode(outputStream = out, diagnostics = encodeDiagnostics)
        val encodedBytes = out.toByteArray()
        assertTrue(encodedBytes.isNotEmpty())

        assertEquals(1, encodeEvents.size)
        val encodeEvent = encodeEvents.first()
        assertEquals(CodecPhase.MUTATION_ENCODE, encodeEvent.phase)
        assertTrue(encodeEvent.durationNanos >= 0)
        assertEquals("Argon2d", encodeEvent.kdfUuid)
        // Ensure no secrets leaked in toString or fields
        val str = encodeEvent.toString()
        assertFalse(str.contains(passphrase))

        // Decode with verify phase
        val decodeEvents = CopyOnWriteArrayList<KdfTraceEvent>()
        val decodeDiagnostics = CodecDiagnostics(CodecPhase.CANDIDATE_VERIFY_DECODE) { event ->
            decodeEvents.add(event)
        }

        val reopened = KeePassDatabase.decode(
            inputStream = ByteArrayInputStream(encodedBytes),
            credentials = credentials,
            diagnostics = decodeDiagnostics
        )
        assertEquals(1, decodeEvents.size)
        val decodeEvent = decodeEvents.first()
        assertEquals(CodecPhase.CANDIDATE_VERIFY_DECODE, decodeEvent.phase)
        assertTrue(decodeEvent.durationNanos >= 0)
    }

    @Test
    fun `codec diagnostics callback throwing exception does not break encoding`() {
        val credentials = Credentials.from(EncryptedValue.fromString("password"))
        val db = createMinimalDb(credentials)

        val throwingDiagnostics = CodecDiagnostics(CodecPhase.MUTATION_ENCODE) {
            throw RuntimeException("Diagnostics intentional failure")
        }

        val out = ByteArrayOutputStream()
        // Must complete successfully without throwing
        db.encode(outputStream = out, diagnostics = throwingDiagnostics)
        assertTrue(out.size() > 0)
    }
}
