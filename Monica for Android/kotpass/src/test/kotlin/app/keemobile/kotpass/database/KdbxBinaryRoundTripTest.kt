package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertTrue
import org.junit.Test

class KdbxBinaryRoundTripTest {
    @Test
    fun `KDBX4 compressed binary keeps its identity after encode and decode`() {
        val credentials = Credentials.from(EncryptedValue.fromString("test-password"))
        val compressed = BinaryData.Uncompressed(
            memoryProtection = true,
            rawContent = "steam-mafile-payload".encodeToByteArray()
        ).toCompressed()
        val original = (KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "Binary round trip"),
            credentials = credentials,
        ).let { database ->
            database.copy(
                header = database.header.copy(
                    kdfParameters = KdfParameters.Aes(
                        rounds = 1UL,
                        seed = ByteArray(32) { it.toByte() }.toByteString()
                    )
                )
            )
        }.modifyBinaries { mapOf(compressed.hash to compressed) } as KeePassDatabase.Ver4x)

        val encoded = ByteArrayOutputStream()
        original.encode(encoded)
        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            credentials,
        )

        assertTrue(original.binaries.keys == reopened.binaries.keys)
        assertTrue(original.innerHeader.hasSameBinaries((reopened as KeePassDatabase.Ver4x).innerHeader))
    }
}
