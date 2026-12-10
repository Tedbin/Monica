package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassDatabaseSettingsTask04aTest {
    @Test
    fun `metadata save preserves every supported KDF work profile`() {
        val fixtures = listOf(
            databaseWithKdf(
                KdfParameters.Aes(
                    rounds = 600_000UL,
                    seed = ByteArray(32) { 1 }.toByteString()
                )
            ),
            databaseWithArgon2Profile(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                version = 0x10U,
                secret = byteArrayOf(1, 2, 3),
                associatedData = byteArrayOf(4, 5, 6)
            ),
            databaseWithArgon2Profile(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                version = 0x13U,
                secret = byteArrayOf(7, 8),
                associatedData = byteArrayOf(9, 10)
            ),
            databaseWithArgon2Profile(
                variant = KdfParameters.Argon2.Variant.Argon2id,
                version = 0x13U,
                secret = byteArrayOf(11, 12),
                associatedData = byteArrayOf(13, 14)
            )
        )

        fixtures.forEach { original ->
            val before = KeePassDatabaseSettingsEditor.snapshot(42L, original, readOnly = false)
            val updated = KeePassDatabaseSettingsEditor.applyMetadata(
                original,
                before.toMetadataUpdate().copy(name = "Metadata only")
            )

            assertTrue(
                before.kdfWorkProfile.semanticallyEquals(
                    KeePassDatabaseSettingsEditor.workProfile(updated)
                )
            )
            assertEquals(original.header.cipherId, updated.header.cipherId)
        }
    }

    @Test
    fun `metadata save preserves complete argon2 work profile while rotating salt only during encode`() {
        val original = databaseWithArgon2Profile(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            version = 0x10U,
            secret = byteArrayOf(1, 2, 3),
            associatedData = byteArrayOf(4, 5, 6)
        )
        val before = KeePassDatabaseSettingsEditor.snapshot(42L, original, readOnly = false)

        val updated = KeePassDatabaseSettingsEditor.applyMetadata(
            database = original,
            update = before.toMetadataUpdate().copy(name = "Metadata only")
        )

        assertEquals(before.kdfWorkProfile, KeePassDatabaseSettingsEditor.snapshot(42L, updated, false).kdfWorkProfile)
        assertEquals(original.header.cipherId, updated.header.cipherId)
        assertEquals("Metadata only", updated.content.meta.name)
        assertEquals(original.header.kdfParameters, (updated as KeePassDatabase.Ver4x).header.kdfParameters)
    }

    @Test
    fun `kdf work profile comparison ignores salt but includes secret and associated data`() {
        val first = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            salt = byteArrayOf(1, 2, 3).toByteString(),
            parallelism = 4U,
            memory = 64UL * 1024UL * 1024UL,
            iterations = 3UL,
            version = 0x13U,
            secretKey = byteArrayOf(9, 8).toByteString(),
            associatedData = byteArrayOf(7, 6).toByteString()
        )
        val rotated = first.copy(salt = byteArrayOf(4, 5, 6).toByteString())

        assertTrue(first.workProfile().semanticallyEquals(rotated.workProfile()))
        assertFalse(first.workProfile().semanticallyEquals(first.copy(secretKey = byteArrayOf(0).toByteString()).workProfile()))
        assertFalse(first.workProfile().semanticallyEquals(first.copy(associatedData = byteArrayOf(0).toByteString()).workProfile()))
    }

    @Test
    fun `ordinary encode rotates entropy without changing the work profile`() {
        val original = databaseWithKdf(
            KdfParameters.Aes(
                rounds = 1UL,
                seed = ByteArray(32) { 2 }.toByteString()
            )
        )
        val output = ByteArrayOutputStream()
        original.encode(output, cipherProviders = KeePassCodecSupport.cipherProviders)
        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(output.toByteArray()),
            original.credentials,
            cipherProviders = KeePassCodecSupport.cipherProviders
        ) as KeePassDatabase.Ver4x

        assertTrue(
            KeePassDatabaseSettingsEditor.workProfile(original)
                .semanticallyEquals(KeePassDatabaseSettingsEditor.workProfile(reopened))
        )
        assertNotEquals(original.header.masterSeed, reopened.header.masterSeed)
        assertNotEquals(original.header.kdfParameters, reopened.header.kdfParameters)
    }

    @Test
    fun `ordinary encode preserves argon2 version secret and associated data`() {
        val original = databaseWithArgon2Profile(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            version = 0x13U,
            secret = byteArrayOf(21, 22, 23),
            associatedData = byteArrayOf(24, 25, 26)
        )
        val output = ByteArrayOutputStream()
        original.encode(output, cipherProviders = KeePassCodecSupport.cipherProviders)
        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(output.toByteArray()),
            original.credentials,
            cipherProviders = KeePassCodecSupport.cipherProviders
        )

        assertTrue(
            KeePassDatabaseSettingsEditor.workProfile(original)
                .semanticallyEquals(KeePassDatabaseSettingsEditor.workProfile(reopened))
        )
    }

    @Test
    fun `generic settings update has no cryptographic mutation fields`() {
        val names = KeePassDatabaseMetadataUpdate::class.java.declaredFields.map { it.name }.toSet()

        assertFalse(names.contains("cipherAlgorithm"))
        assertFalse(names.contains("kdfAlgorithm"))
        assertFalse(names.contains("transformRounds"))
        assertFalse(names.contains("memoryBytes"))
        assertFalse(names.contains("parallelism"))
    }

    private fun databaseWithArgon2Profile(
        variant: KdfParameters.Argon2.Variant,
        version: UInt,
        secret: ByteArray,
        associatedData: ByteArray
    ): KeePassDatabase.Ver4x {
        return databaseWithKdf(
            KdfParameters.Argon2(
                variant = variant,
                salt = ByteArray(32) { it.toByte() }.toByteString(),
                parallelism = 2U,
                memory = 1UL * 1024UL * 1024UL,
                iterations = 1UL,
                version = version,
                secretKey = secret.toByteString(),
                associatedData = associatedData.toByteString()
            )
        )
    }

    private fun databaseWithKdf(kdf: KdfParameters): KeePassDatabase.Ver4x {
        val database = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "Fixture"),
            credentials = Credentials.from(EncryptedValue.fromString("password"))
        )
        return database.copy(
            header = database.header.copy(
                kdfParameters = kdf
            )
        )
    }
}
