package takagi.ru.monica.keepass.kdx05a

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentIndexBuilder
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource

class ActiveVaultContentReadModelTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password note and totp rows come only from the active KDBX`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val lease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val reader = ActiveVaultContentReader(authority)

        val index = success(reader.snapshot(lease))
        assertEquals(3, index.rows.size)

        val passwordRow = requireNotNull(index.row(key(Kdx05aFixture.PASSWORD_TITLE)))
        val noteRow = requireNotNull(index.row(key(Kdx05aFixture.NOTE_TITLE)))
        val totpRow = requireNotNull(index.row(key(Kdx05aFixture.TOTP_TITLE)))

        assertEquals(ActiveVaultContentKind.PASSWORD, passwordRow.kind)
        assertEquals(ActiveVaultContentKind.NOTE, noteRow.kind)
        assertEquals(ActiveVaultContentKind.TOTP, totpRow.kind)
        assertTrue(totpRow.isFavorite)
        assertFalse(passwordRow.isFavorite)
        assertEquals(listOf(Kdx05aFixture.PASSWORD_CUSTOM_LABEL), passwordRow.fieldLabels)
        assertEquals("", noteRow.subtitle)
        assertTrue(totpRow.otpAvailable)

        // The metadata index deliberately carries no password, note body or seed.
        val renderedRows = index.rows.toString()
        assertFalse(renderedRows.contains(Kdx05aFixture.PASSWORD_SECRET))
        assertFalse(renderedRows.contains(Kdx05aFixture.NOTE_BODY))
        assertFalse(renderedRows.contains(Kdx05aFixture.TOTP_SEED))

        assertEquals(
            listOf(Kdx05aFixture.PASSWORD_TITLE),
            success(reader.list(index, lease, ActiveVaultContentKind.PASSWORD)).map { it.title },
        )
        assertEquals(
            listOf(Kdx05aFixture.NOTE_TITLE),
            success(reader.list(index, lease, ActiveVaultContentKind.NOTE)).map { it.title },
        )
        assertEquals(
            listOf(Kdx05aFixture.NOTE_TITLE),
            success(reader.list(index, lease, query = "note")).map { it.title },
        )
        // A note body is content, not index metadata, so it is never searchable
        // from a retained metadata snapshot.
        assertTrue(success(reader.list(index, lease, query = Kdx05aFixture.NOTE_BODY)).isEmpty())

        val passwordDetail = success(reader.detail(index, lease, key(Kdx05aFixture.PASSWORD_TITLE)))
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, passwordDetail.password)
        assertEquals(
            Kdx05aFixture.PASSWORD_CUSTOM_VALUE,
            passwordDetail.customFields[Kdx05aFixture.PASSWORD_CUSTOM_LABEL],
        )
        val noteDetail = success(reader.detail(index, lease, key(Kdx05aFixture.NOTE_TITLE)))
        assertEquals(Kdx05aFixture.NOTE_BODY, noteDetail.notes)
        val totpDetail = success(reader.detail(index, lease, key(Kdx05aFixture.TOTP_TITLE)))
        assertEquals(Kdx05aFixture.TOTP_SEED, totpDetail.customFields["TOTP Seed"])
    }

    @Test
    fun `lock makes an existing index and its detail unusable`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val lease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val reader = ActiveVaultContentReader(authority)
        val index = success(reader.snapshot(lease))

        authority.lock()

        assertFailure(ActiveVaultFailure.Locked, reader.snapshot(lease))
        assertFailure(ActiveVaultFailure.Locked, reader.list(index, lease))
        assertFailure(
            ActiveVaultFailure.Locked,
            reader.detail(index, lease, key(Kdx05aFixture.PASSWORD_TITLE)),
        )
    }

    @Test
    fun `a reopened session rejects the old index`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val reader = ActiveVaultContentReader(authority)
        val oldLease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val oldIndex = success(reader.snapshot(oldLease))

        val newLease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        assertNotEquals(oldLease.sessionId, newLease.sessionId)

        assertFailure(ActiveVaultFailure.Locked, reader.list(oldIndex, oldLease))
        assertFailure(ActiveVaultFailure.SourceChanged, reader.list(oldIndex, newLease))
        assertFailure(
            ActiveVaultFailure.SourceChanged,
            reader.detail(oldIndex, newLease, key(Kdx05aFixture.PASSWORD_TITLE)),
        )

        val newIndex = success(reader.snapshot(newLease))
        assertEquals(3, newIndex.rows.size)
        assertNotEquals(oldIndex.sessionId, newIndex.sessionId)
        assertEquals(
            Kdx05aFixture.PASSWORD_SECRET,
            success(reader.detail(newIndex, newLease, key(Kdx05aFixture.PASSWORD_TITLE))).password,
        )
    }

    @Test
    fun `an index cannot be replayed against another active vault`() {
        val authority = ActiveVaultAccessAuthority()
        val activeFile = Kdx05aFixture.writeActive(temporaryFolder)
        val otherFile = Kdx05aFixture.writeOther(temporaryFolder)
        val reader = ActiveVaultContentReader(authority)
        val activeLease = open(authority, activeFile, Kdx05aFixture.DATABASE_ID)
        val activeIndex = success(reader.snapshot(activeLease))

        val otherLease = open(
            authority = authority,
            file = otherFile,
            databaseId = Kdx05aFixture.OTHER_DATABASE_ID,
            password = Kdx05aFixture.OTHER_PASSWORD,
        )

        assertFailure(ActiveVaultFailure.CrossVaultRejected, reader.list(activeIndex, otherLease))
        assertFailure(
            ActiveVaultFailure.CrossVaultRejected,
            reader.detail(activeIndex, otherLease, key(Kdx05aFixture.PASSWORD_TITLE)),
        )
        val otherIndex = success(reader.snapshot(otherLease))
        assertEquals(listOf(Kdx05aFixture.OTHER_TITLE), otherIndex.rows.map { it.title })
    }

    @Test
    fun `legacy room identities and embedded keys are rejected`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val lease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val reader = ActiveVaultContentReader(authority)
        val index = success(reader.snapshot(lease))
        val activeKey = key(Kdx05aFixture.PASSWORD_TITLE)
        val uuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE)

        listOf("42", "room:42", "local:42", "kdbx:not-a-number:$uuid", "kdbx:7:not-a-uuid").forEach { raw ->
            assertFailure(ActiveVaultFailure.EntryNotFound, reader.detail(index, lease, raw))
        }
        assertFailure(
            ActiveVaultFailure.CrossVaultRejected,
            reader.detail(index, lease, "kdbx:${Kdx05aFixture.OTHER_DATABASE_ID}:$uuid"),
        )

        val embedded = requireNotNull(
            ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, uuid, "Embedded Field")
        )
        assertFailure(ActiveVaultFailure.EntryNotFound, reader.detail(index, lease, embedded.uiKey))
        assertEquals(
            embedded,
            ActiveVaultContentId.parse(embedded.uiKey),
        )

        // Native UUID casing is canonicalised; a legacy row id can never be
        // turned into a native identity because it is not a UUID.
        assertEquals(
            activeKey,
            requireNotNull(ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, uuid.uppercase())).uiKey,
        )
        assertNull(ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, "42"))
    }

    @Test
    fun `index build fails closed on ambiguous or foreign entries`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val lease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val entries = success(authority.list(lease))

        assertBuildFailure(
            ActiveVaultFailure.CorruptedSource,
            ActiveVaultContentIndexBuilder.build(lease, listOf(entries.first(), entries.first())),
        )
        assertBuildFailure(
            ActiveVaultFailure.CorruptedSource,
            ActiveVaultContentIndexBuilder.build(
                lease,
                listOf(entries.first().copy(uuid = "not-a-native-uuid")),
            ),
        )
        assertBuildFailure(
            ActiveVaultFailure.CrossVaultRejected,
            ActiveVaultContentIndexBuilder.build(
                lease,
                listOf(entries.first().copy(databaseId = lease.databaseId + 1L)),
            ),
        )
    }

    @Test
    fun `source revision change invalidates the snapshot`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val revision = AtomicReference("revision-a")
        val source = ActiveVaultSource(
            databaseId = Kdx05aFixture.DATABASE_ID,
            sourceId = "kdx05a-revision-source",
            bytesReader = { Files.readAllBytes(file.toPath()) },
            revisionProbe = { revision.get() },
        )
        val session = when (val opened = authority.open(
            ActiveVaultOpenRequest(
                source = source,
                credential = ActiveVaultCredential.Password(Kdx05aFixture.PASSWORD),
            ),
        )) {
            is ActiveVaultOpenResult.Opened -> opened.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${opened.failure}")
        }
        val lease = when (val granted = authority.requestMainLease(session, caller())) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
        val reader = ActiveVaultContentReader(authority)
        val index = success(reader.snapshot(lease))

        revision.set("revision-b")

        assertFailure(ActiveVaultFailure.SourceChanged, reader.list(index, lease))
        assertFailure(
            ActiveVaultFailure.SourceChanged,
            reader.detail(index, lease, key(Kdx05aFixture.NOTE_TITLE)),
        )
        assertFailure(ActiveVaultFailure.SourceChanged, reader.snapshot(lease))
    }

    @Test
    fun `recycle bin group and entries are filtered out from ordinary lists and detail`() {
        val authority = ActiveVaultAccessAuthority()
        val (file, _) = Kdx05aFixture.writeActiveWithRecycleBin(temporaryFolder, recycleBinTitle = "KDX05A_DELETED")
        val lease = open(authority, file, Kdx05aFixture.DATABASE_ID)
        val reader = ActiveVaultContentReader(authority)

        val index = success(reader.snapshot(lease))
        // Total rows in index still reflects all entries for maintenance
        assertEquals(4, index.rows.size)

        // Ordinary list excludes the deleted entry
        val ordinaryRows = success(reader.list(index, lease))
        assertEquals(3, ordinaryRows.size)
        assertFalse(ordinaryRows.any { it.title == "KDX05A_DELETED" })
        assertTrue(index.rows.first { it.title == "KDX05A_DELETED" }.isInRecycleBin)

        // Ordinary detail rejects entry in recycle bin
        val deletedKey = requireNotNull(ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, Kdx05aFixture.uuid("KDX05A_DELETED"))).uiKey
        assertFailure(ActiveVaultFailure.EntryNotFound, reader.detail(index, lease, deletedKey))
    }

    private fun open(
        authority: ActiveVaultAccessAuthority,
        file: File,
        databaseId: Long,
        password: String = Kdx05aFixture.PASSWORD,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx05a:${file.name}",
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
        )
        val session = when (val opened = authority.open(
            ActiveVaultOpenRequest(
                source = source,
                credential = ActiveVaultCredential.Password(password),
            ),
        )) {
            is ActiveVaultOpenResult.Opened -> opened.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${opened.failure}")
        }
        return when (val granted = authority.requestMainLease(session, caller())) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
    }

    private fun caller(): ActiveVaultCaller =
        ActiveVaultCaller(callerId = "kdx05a-home", processName = "takagi.ru.monica")

    private fun key(title: String): String = requireNotNull(
        ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, Kdx05aFixture.uuid(title))
    ).uiKey

    private fun <T> success(result: ActiveVaultReadResult<T>): T = when (result) {
        is ActiveVaultReadResult.Success -> result.value
        is ActiveVaultReadResult.Failure -> error("Expected success, got ${result.failure}")
    }

    private fun assertFailure(
        expected: ActiveVaultFailure,
        result: ActiveVaultReadResult<*>,
    ) {
        when (result) {
            is ActiveVaultReadResult.Success -> error("Expected $expected, got content")
            is ActiveVaultReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    private fun assertBuildFailure(
        expected: ActiveVaultFailure,
        result: ActiveVaultReadResult<*>,
    ) = assertFailure(expected, result)
}
