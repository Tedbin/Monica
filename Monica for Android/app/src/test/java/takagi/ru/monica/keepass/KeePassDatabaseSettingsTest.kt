package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.TimeData
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import takagi.ru.monica.data.KeePassKdfAlgorithm
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassDatabaseSettingsTest {
    @Test
    fun `candidate verification preserves compressed kdbx4 binaries`() {
        val credentials = passwordCredentials("password")
        val attachment = BinaryData.Uncompressed(
            memoryProtection = true,
            rawContent = "steam-mafile-payload".encodeToByteArray()
        ).toCompressed()
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Title" to EntryValue.Plain("Steam")),
            binaries = listOf(BinaryReference(attachment.hash, "steam.maFile"))
        )
        val original = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "Compressed binary fixture"),
            credentials = credentials,
        ).let { database ->
            database.copy(
                content = database.content.copy(
                    group = database.content.group.copy(entries = listOf(entry))
                )
            )
        }.modifyBinaries { mapOf(attachment.hash to attachment) }

        val encoded = ByteArrayOutputStream()
        original.encode(
            encoded,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )
        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            credentials,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )

        KeePassDatabaseSettingsEditor.verifyEquivalentCandidate(original, reopened)
    }

    @Test
    fun `candidate verification accepts kdbx timestamp precision truncation`() {
        val precise = Instant.parse("2026-09-28T10:20:30.123456789Z")
        val credentials = passwordCredentials("password")
        val original = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = "Timestamp fixture"),
            credentials = credentials,
        ).let { database ->
            val entry = Entry(
                uuid = UUID.randomUUID(),
                times = TimeData(
                    creationTime = precise,
                    lastAccessTime = precise,
                    lastModificationTime = precise,
                    locationChanged = precise,
                    expiryTime = precise,
                ),
                fields = EntryFields.of("Title" to EntryValue.Plain("Timestamp")),
            )
            database.copy(
                content = database.content.copy(
                    group = database.content.group.copy(
                        times = database.content.group.times?.copy(
                            creationTime = precise,
                            lastAccessTime = precise,
                            lastModificationTime = precise,
                            locationChanged = precise,
                        ),
                        entries = listOf(entry),
                    ),
                ),
            )
        }

        val encoded = ByteArrayOutputStream()
        original.encode(encoded, cipherProviders = KeePassCodecSupport.cipherProviders)
        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            credentials,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )

        KeePassDatabaseSettingsEditor.verifyEquivalentCandidate(original, reopened)
    }

    @Test
    fun `kdbx4 metadata update changes meta without rebuilding cryptographic header`() {
        val recycleUuid = UUID.randomUUID()
        val templatesUuid = UUID.randomUUID()
        val entryUuid = UUID.randomUUID()
        val original = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(
                generator = "External KeePass client",
                name = "Before",
                customData = mapOf("plugin" to CustomDataValue("keep-me"))
            ),
            credentials = passwordCredentials("old-password")
        ).let { database ->
            database.copy(
                content = database.content.copy(
                    group = database.content.group.copy(
                        groups = listOf(
                            Group(uuid = recycleUuid, name = "Trash"),
                            Group(uuid = templatesUuid, name = "Templates")
                        ),
                        entries = listOf(
                            Entry(
                                uuid = entryUuid,
                                fields = EntryFields.of(
                                    "Title" to EntryValue.Plain("Preserve me"),
                                    "Plugin Field" to EntryValue.Plain("opaque")
                                )
                            )
                        )
                    )
                )
            )
        }
        val before = KeePassDatabaseSettingsEditor.snapshot(DATABASE_ID, original, readOnly = false)

        val updated = KeePassDatabaseSettingsEditor.applyMetadata(
            database = original,
            update = before.toMetadataUpdate().copy(
                name = "After",
                description = "Native settings",
                defaultUsername = "octocat",
                color = "#4F7DFF",
                maintenanceHistoryDays = 120,
                historyMaxItems = 25,
                historyMaxSizeBytes = 8 * 1024 * 1024,
                masterKeyChangeRecommendationDays = 90,
                masterKeyChangeForceDays = 365,
                recycleBinEnabled = true,
                recycleBinGroupUuid = recycleUuid,
                templateGroupUuid = templatesUuid,
                compression = KeePassDatabaseCompression.NONE
            ),
            nowProvider = { Instant.parse("2026-08-17T16:00:00Z") }
        )
        val snapshot = KeePassDatabaseSettingsEditor.snapshot(DATABASE_ID, updated, readOnly = true)

        assertEquals("After", snapshot.name)
        assertEquals("Native settings", snapshot.description)
        assertEquals("octocat", snapshot.defaultUsername)
        assertEquals("#4F7DFF", snapshot.color)
        assertEquals(120, snapshot.maintenanceHistoryDays)
        assertEquals(25, snapshot.historyMaxItems)
        assertEquals(8 * 1024 * 1024, snapshot.historyMaxSizeBytes)
        assertEquals(90, snapshot.masterKeyChangeRecommendationDays)
        assertEquals(365, snapshot.masterKeyChangeForceDays)
        assertTrue(snapshot.recycleBinEnabled)
        assertEquals(recycleUuid, snapshot.recycleBinGroupUuid)
        assertEquals(templatesUuid, snapshot.templateGroupUuid)
        assertEquals(KeePassDatabaseCompression.NONE, snapshot.compression)
        assertEquals(before.cipherAlgorithm, snapshot.cipherAlgorithm)
        assertEquals(before.kdfAlgorithm, snapshot.kdfAlgorithm)
        assertEquals(before.transformRounds, snapshot.transformRounds)
        assertEquals(before.memoryBytes, snapshot.memoryBytes)
        assertEquals(before.parallelism, snapshot.parallelism)
        assertEquals(before.kdfWorkProfile, snapshot.kdfWorkProfile)
        assertTrue(snapshot.readOnly)
        assertEquals(original.header.masterSeed, updated.header.masterSeed)
        assertEquals("External KeePass client", updated.content.meta.generator)
        assertEquals("keep-me", updated.content.meta.customData.getValue("plugin").value)
        assertNotNull(findEntry(updated.content.group, entryUuid))
        assertEquals(
            "opaque",
            findEntry(updated.content.group, entryUuid)!!.fields.getValue("Plugin Field").content
        )
    }

    @Test
    fun `enabling recycle bin without a selected group creates one safely`() {
        val original = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(generator = "Fixture", name = "Recycle"),
            credentials = passwordCredentials("password")
        )

        val updated = KeePassDatabaseSettingsEditor.applyMetadata(
            original,
            KeePassDatabaseSettingsEditor.snapshot(DATABASE_ID, original, readOnly = false)
                .toUpdate()
                .copy(recycleBinEnabled = true, recycleBinGroupUuid = null)
        )

        val recycleUuid = updated.content.meta.recycleBinUuid
        assertTrue(updated.content.meta.recycleBinEnabled)
        assertNotNull(recycleUuid)
        assertNotNull(findGroup(updated.content.group, recycleUuid!!))
    }

    @Test
    fun `kdbx3 accepts metadata-only settings update`() {
        val original = KeePassDatabase.Ver3x.create(
            rootName = "Root",
            meta = Meta(generator = "Fixture", name = "KDBX3"),
            credentials = passwordCredentials("password")
        )
        val current = KeePassDatabaseSettingsEditor.snapshot(DATABASE_ID, original, readOnly = false)

        try {
            KeePassDatabaseSettingsEditor.applyMetadata(
                original,
                current.toMetadataUpdate()
            )
            assertEquals(KeePassKdfAlgorithm.AES_KDF, current.kdfAlgorithm)
        } catch (error: IllegalArgumentException) {
            fail("A metadata-only update should be valid for KDBX3: ${error.message}")
        }
    }

    @Test
    fun `compression setting maps to native header`() {
        val original = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(generator = "Fixture", name = "Compression"),
            credentials = passwordCredentials("password")
        )
        val update = KeePassDatabaseSettingsEditor.snapshot(DATABASE_ID, original, readOnly = false)
            .toUpdate()
            .copy(compression = KeePassDatabaseCompression.NONE)

        val updated = KeePassDatabaseSettingsEditor.applyMetadata(original, update)

        assertEquals(DatabaseHeader.Compression.None, updated.header.compression)
    }

    private fun passwordCredentials(password: String): Credentials =
        Credentials.from(EncryptedValue.fromString(password))

    private fun findEntry(group: Group, uuid: UUID): Entry? {
        group.entries.firstOrNull { it.uuid == uuid }?.let { return it }
        group.groups.forEach { child -> findEntry(child, uuid)?.let { return it } }
        return null
    }

    private fun findGroup(group: Group, uuid: UUID): Group? {
        if (group.uuid == uuid) return group
        group.groups.forEach { child -> findGroup(child, uuid)?.let { return it } }
        return null
    }

    private companion object {
        const val DATABASE_ID = 42L
    }
}
