package takagi.ru.monica.keepass.kdx05b

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultChildKind
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCreateCommit
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLegacyHandling
import takagi.ru.monica.keepass.ActiveVaultLegacyStateKind
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSnapshot
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSource
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRelation
import takagi.ru.monica.keepass.ActiveVaultRelationMapping
import takagi.ru.monica.keepass.ActiveVaultRelationResolver
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityResult
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityService
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultWriteIdentityTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password create publishes a native identity that survives reopen`() = runBlocking {
        val s = scenario()

        val published = assertPublished(
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft())
        )

        assertEquals(Kdx05aFixture.DATABASE_ID, published.identity.databaseId)
        assertEquals(s.port.lastCommittedUuid, published.identity.nativeUuid)
        assertFalse(published.identity.uiKey.contains("room:", ignoreCase = true))
        assertFalse(published.identity.uiKey.contains("local:", ignoreCase = true))
        assertEquals(1, s.port.commits)

        // The lease used for the write can no longer serve the pre-write index.
        assertFailure(
            ActiveVaultFailure.SourceChanged,
            ActiveVaultContentReader(s.authority).snapshot(s.lease),
        )

        val reopenedAuthority = ActiveVaultAccessAuthority()
        val reopenedLease = Kdx05bFixture.open(reopenedAuthority, s.file)
        val reader = ActiveVaultContentReader(reopenedAuthority)
        val index = success(reader.snapshot(reopenedLease))
        val row = requireNotNull(index.row(published.identity.uiKey))
        assertEquals(ActiveVaultContentKind.PASSWORD, row.kind)
        assertEquals(Kdx05bFixture.NEW_PASSWORD_TITLE, row.title)
        assertEquals(Kdx05bFixture.NEW_PASSWORD_USER, row.subtitle)

        val detail = success(reader.detail(index, reopenedLease, published.identity.uiKey))
        assertEquals(Kdx05bFixture.NEW_PASSWORD_SECRET, detail.password)
        assertEquals(Kdx05bFixture.NEW_PASSWORD_URL, detail.url)
        assertEquals(published.identity.nativeUuid, detail.uuid)
    }

    @Test
    fun `standalone note create publishes an identity independent of any Room id`() = runBlocking {
        val s = scenario()

        val published = assertPublished(
            s.service.createRoot(s.lease, Kdx05bFixture.newNoteDraft())
        )

        val reopenedAuthority = ActiveVaultAccessAuthority()
        val reopenedLease = Kdx05bFixture.open(reopenedAuthority, s.file)
        val reader = ActiveVaultContentReader(reopenedAuthority)
        val index = success(reader.snapshot(reopenedLease))
        val row = requireNotNull(index.row(published.identity.uiKey))
        assertEquals(ActiveVaultContentKind.NOTE, row.kind)
        assertEquals(Kdx05bFixture.NEW_NOTE_TITLE, row.title)
        assertEquals("", row.subtitle)

        val detail = success(reader.detail(index, reopenedLease, published.identity.uiKey))
        assertEquals(Kdx05bFixture.NEW_NOTE_BODY, detail.notes)
        assertEquals(published.identity.nativeUuid, detail.uuid)
        assertEquals(
            published.identity,
            ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, detail.uuid),
        )
    }

    @Test
    fun `lock prevents commit and publication`() = runBlocking {
        val s = scenario()
        val before = Kdx05bFixture.sha256(s.file)

        s.authority.lock()

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.Locked,
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals(ActiveVaultFailure.Locked, rejected.cause)
        assertEquals(0, s.port.attempts)
        assertEquals(0, s.legacy.snapshotCalls)
        assertEquals(before, Kdx05bFixture.sha256(s.file))
    }

    @Test
    fun `process restart prevents commit and publication`() = runBlocking {
        val s = scenario()
        val before = Kdx05bFixture.sha256(s.file)

        s.authority.onProcessRestart()

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.Locked,
            s.service.createRoot(s.lease, Kdx05bFixture.newNoteDraft()),
        )
        assertEquals(ActiveVaultFailure.Locked, rejected.cause)
        assertEquals(0, s.port.attempts)
        assertEquals(before, Kdx05bFixture.sha256(s.file))
    }

    @Test
    fun `a new authority after process restart rejects the old lease without commit`() = runBlocking {
        val s = scenario()
        val restartedAuthority = ActiveVaultAccessAuthority()
        val restartedService = ActiveVaultWriteIdentityService(
            authority = restartedAuthority,
            legacyStateSource = s.legacy,
            createPort = s.port,
        )
        val before = Kdx05bFixture.sha256(s.file)

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.Locked,
            restartedService.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals(ActiveVaultFailure.Locked, rejected.cause)
        assertEquals(0, s.port.attempts)
        assertEquals(before, Kdx05bFixture.sha256(s.file))
    }

    @Test
    fun `lock or restart during commit suppresses identity publication`() = runBlocking {
        listOf<Pair<String, (Scenario) -> Unit>>(
            "lock" to { s -> s.port.afterCommit = { s.authority.lock() } },
            "process restart" to { s -> s.port.afterCommit = { s.authority.onProcessRestart() } },
            "main task removed" to { s -> s.port.afterCommit = { s.authority.onMainTaskRemoved() } },
        ).forEach { (label, installHook) ->
            val s = scenario()
            installHook(s)

            val rejected = assertRejected(
                ActiveVaultWriteIdentityFailure.Locked,
                s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
            )

            assertEquals("$label: the KDBX commit itself must have happened", 1, s.port.commits)
            assertEquals(ActiveVaultFailure.Locked, rejected.cause)
        }
    }

    @Test
    fun `external source revision conflict prevents commit`() = runBlocking {
        val s = scenario()
        val before = Kdx05bFixture.sha256(s.file)

        // Any external byte change is a revision conflict even if the caller has
        // not read the source again.
        s.file.appendBytes(byteArrayOf(0))
        val mutated = Kdx05bFixture.sha256(s.file)
        assertNotEquals(before, mutated)

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.SourceChanged,
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals(ActiveVaultFailure.SourceChanged, rejected.cause)
        assertEquals(0, s.port.attempts)
        assertEquals(mutated, Kdx05bFixture.sha256(s.file))
    }

    @Test
    fun `commit refusal and exception leave no row or identity`() = runBlocking {
        listOf(
            Kdx05bCommitBehavior.Refuse(ActiveVaultFailure.WriteUnavailable),
            Kdx05bCommitBehavior.FailWithException,
        ).forEach { behavior ->
            val s = scenario()
            val before = Kdx05bFixture.sha256(s.file)
            val expectedSnapshot = s.legacy.snapshotValue
            s.port.behavior = behavior

            assertRejected(
                ActiveVaultWriteIdentityFailure.WriteFailed,
                s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
            )

            assertEquals(1, s.port.attempts)
            assertEquals(0, s.port.commits)
            assertEquals(before, Kdx05bFixture.sha256(s.file))
            assertEquals(expectedSnapshot, s.legacy.snapshotValue)
        }
    }

    @Test
    fun `durable but unfinished commit never publishes an identity`() = runBlocking {
        val s = scenario()
        s.port.behavior = Kdx05bCommitBehavior.DurableNeedsRecovery

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals(1, s.port.commits)
        assertTrue(rejected.legacyState != null)

        // The source did change, but the caller received no success and no
        // addressable identity; the old lease fails closed.
        assertFailure(
            ActiveVaultFailure.SourceChanged,
            ActiveVaultContentReader(s.authority).snapshot(s.lease),
        )
        val committedUuid = requireNotNull(s.port.lastCommittedUuid)
        val reopenedAuthority = ActiveVaultAccessAuthority()
        val reopenedLease = Kdx05bFixture.open(reopenedAuthority, s.file)
        val reader = ActiveVaultContentReader(reopenedAuthority)
        val index = success(reader.snapshot(reopenedLease))
        val recoveredKey = requireNotNull(
            ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, committedUuid)
        ).uiKey
        assertEquals(
            Kdx05bFixture.NEW_PASSWORD_TITLE,
            success(reader.detail(index, reopenedLease, recoveredKey)).title,
        )
    }

    @Test
    fun `duplicate native identity is refused`() = runBlocking {
        val s = scenario()
        val existingUuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE)
        s.port.behavior = Kdx05bCommitBehavior.DuplicateUuid(existingUuid)
        val before = Kdx05bFixture.sha256(s.file)

        assertRejected(
            ActiveVaultWriteIdentityFailure.DuplicateIdentity,
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )

        assertEquals(0, s.port.commits)
        assertEquals(before, Kdx05bFixture.sha256(s.file))
    }

    @Test
    fun `ambiguous source identities are refused before commit`() = runBlocking {
        val folder = temporaryFolder.newFolder()
        val file = Kdx05bFixture.writeAmbiguous(folder)
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx05bFixture.open(authority, file)
        val legacy = Kdx05bLegacyStateSource()
        val port = Kdx05bWritePort(file)
        val service = ActiveVaultWriteIdentityService(authority, legacy, port)
        val before = Kdx05bFixture.sha256(file)

        assertRejected(
            ActiveVaultWriteIdentityFailure.AmbiguousIdentity,
            service.createRoot(lease, Kdx05bFixture.newPasswordDraft()),
        )

        assertEquals(0, port.attempts)
        assertEquals(before, Kdx05bFixture.sha256(file))
    }

    @Test
    fun `foreign database identity is refused`() = runBlocking {
        val s = scenario()
        s.port.behavior = Kdx05bCommitBehavior.ForeignDatabase(Kdx05aFixture.OTHER_DATABASE_ID)

        assertRejected(
            ActiveVaultWriteIdentityFailure.CrossVaultRejected,
            s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        Unit
    }

    @Test
    fun `pending credential transition and unfinished recovery block new writes`() = runBlocking {
        val blockingStates = listOf(
            ActiveVaultLegacyStateSnapshot(
                databaseId = Kdx05aFixture.DATABASE_ID,
                pendingCredentialTransition = true,
            ) to ActiveVaultLegacyStateKind.PENDING_CREDENTIAL_TRANSITION,
            ActiveVaultLegacyStateSnapshot(
                databaseId = Kdx05aFixture.DATABASE_ID,
                incompleteWriteRecovery = true,
            ) to ActiveVaultLegacyStateKind.INCOMPLETE_WRITE_RECOVERY,
        )

        blockingStates.forEach { (state, expectedReason) ->
            val s = scenario()
            s.legacy.snapshotValue = state
            val before = Kdx05bFixture.sha256(s.file)

            val rejected = assertRejected(
                ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                s.service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
            )

            assertEquals(listOf(expectedReason), rejected.legacyState?.blockedReasons)
            assertEquals(0, s.port.attempts)
            assertEquals(before, Kdx05bFixture.sha256(s.file))
            // The snapshot is read-only; nothing cleared the pending state.
            assertEquals(state, s.legacy.snapshotValue)
        }
    }

    @Test
    fun `legacy rows and ciphers are preview-only and left unchanged`() = runBlocking {
        val s = scenario()
        val legacySnapshot = ActiveVaultLegacyStateSnapshot(
            databaseId = Kdx05aFixture.DATABASE_ID,
            legacyRoomBusinessRows = 3,
            legacyRoomCipherRows = 2,
            legacyLocalEntries = 1,
            legacyRegistrationCredential = true,
        )
        s.legacy.snapshotValue = legacySnapshot

        val published = assertPublished(
            s.service.createRoot(s.lease, Kdx05bFixture.newNoteDraft())
        )

        assertTrue(published.legacyState.previewAvailable)
        assertFalse(published.legacyState.writeBlocked)
        assertTrue(
            published.legacyState.findings.any {
                it.kind == ActiveVaultLegacyStateKind.LEGACY_ROOM_BUSINESS_ROWS &&
                    it.handling == ActiveVaultLegacyHandling.PREVIEW_ONLY &&
                    it.count == 3
            }
        )
        assertTrue(
            published.legacyState.findings.any {
                it.kind == ActiveVaultLegacyStateKind.LEGACY_ROOM_CIPHER_ROWS &&
                    it.handling == ActiveVaultLegacyHandling.PREVIEW_ONLY &&
                    it.count == 2
            }
        )
        assertTrue(
            published.legacyState.findings.any {
                it.kind == ActiveVaultLegacyStateKind.LEGACY_REGISTRATION_CREDENTIAL &&
                    it.handling == ActiveVaultLegacyHandling.IGNORED
            }
        )
        assertEquals(legacySnapshot, s.legacy.snapshotValue)
    }

    @Test
    fun `unreadable legacy state fails closed`() = runBlocking {
        val folder = temporaryFolder.newFolder()
        val file = File(folder, Kdx05bFixture.ACTIVE_FILE).apply {
            writeBytes(Kdx05aFixture.activeBytes())
        }
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx05bFixture.open(authority, file)
        val port = Kdx05bWritePort(file)
        val service = ActiveVaultWriteIdentityService(
            authority = authority,
            legacyStateSource = object : ActiveVaultLegacyStateSource {
                override suspend fun snapshot(databaseId: Long): ActiveVaultLegacyStateSnapshot =
                    throw IllegalStateException("legacy-state-unavailable")
            },
            createPort = port,
        )

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
            service.createRoot(lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals("IllegalStateException", rejected.detail)
        assertEquals(0, port.attempts)
    }

    @Test
    fun `legacy state for another database fails closed`() = runBlocking {
        val s = scenario()
        val service = ActiveVaultWriteIdentityService(
            authority = s.authority,
            legacyStateSource = object : ActiveVaultLegacyStateSource {
                override suspend fun snapshot(databaseId: Long): ActiveVaultLegacyStateSnapshot =
                    ActiveVaultLegacyStateSnapshot(databaseId = databaseId + 1L)
            },
            createPort = s.port,
        )

        val rejected = assertRejected(
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
            service.createRoot(s.lease, Kdx05bFixture.newPasswordDraft()),
        )
        assertEquals("legacy-state-database-mismatch", rejected.detail)
        assertEquals(0, s.port.attempts)
    }

    @Test
    fun `relation mapping is deterministic and rejects legacy or ambiguous child keys`() {
        val uuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE)
        val root = requireNotNull(ActiveVaultRelationMapping.root(Kdx05aFixture.DATABASE_ID, uuid))
        val noteChild = requireNotNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "note",
            )
        )
        val noteChildAgain = requireNotNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "note",
            )
        )

        assertEquals("kdbx:${Kdx05aFixture.DATABASE_ID}:$uuid", root.id.uiKey)
        assertEquals(noteChild, noteChildAgain)
        assertEquals(root, ActiveVaultRelationMapping.parse(root.id.uiKey))
        assertEquals(noteChild, ActiveVaultRelationMapping.parse(noteChild.id.uiKey))
        assertNotEquals(root.id.uiKey, noteChild.id.uiKey)

        listOf(
            "42",
            "room:42",
            "local:42",
            "kdbx:not-a-number:$uuid",
            "kdbx:7:not-a-uuid",
            keyWithSubKey(uuid, "note"),
            keyWithSubKey(uuid, "embedded-note:"),
            keyWithSubKey(uuid, "embedded-note:Note"),
            keyWithSubKey(uuid, "embedded-note:note with space"),
            keyWithSubKey(uuid, "embedded-note:note:extra"),
            keyWithSubKey(uuid, "unknown-namespace:note"),
        ).forEach { raw ->
            assertNull("Expected $raw to be rejected", ActiveVaultRelationMapping.parse(raw))
        }

        assertNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                "42",
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "note",
            )
        )
        assertNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "Note With Space",
            )
        )
    }

    @Test
    fun `relation resolver addresses roots and existing children without parent fallback`() {
        val file = Kdx05bFixture.writeWithEmbeddedContent(temporaryFolder.root)
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx05bFixture.open(authority, file)
        val resolver = ActiveVaultRelationResolver(authority)
        val uuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE)

        val root = requireNotNull(ActiveVaultRelationMapping.root(Kdx05aFixture.DATABASE_ID, uuid))
        val resolvedRoot = success(resolver.resolve(lease, root.id.uiKey))
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, resolvedRoot.entry.title)
        assertNull(resolvedRoot.childSubKey)

        val parent = success(authority.list(lease))
            .first { it.title == Kdx05aFixture.PASSWORD_TITLE }
        assertEquals(
            setOf("embedded-note:note", "embedded-wallet:bank_card"),
            ActiveVaultRelationMapping.existingChildSubKeys(parent),
        )

        val noteChild = requireNotNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "note",
            )
        )
        val resolvedChild = success(resolver.resolve(lease, noteChild.id.uiKey))
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, resolvedChild.entry.title)
        assertEquals("embedded-note:note", resolvedChild.childSubKey)

        // A missing embedded slot is not silently mapped to the parent entry.
        val missingChild = requireNotNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_WALLET,
                "document",
            )
        )
        assertFailure(
            ActiveVaultFailure.EntryNotFound,
            resolver.resolve(lease, missingChild.id.uiKey),
        )

        // Legacy ids never resolve, and a child key for another database is
        // rejected instead of being looked up in this vault.
        assertFailure(ActiveVaultFailure.EntryNotFound, resolver.resolve(lease, "42"))
        val foreignChild = requireNotNull(
            ActiveVaultRelationMapping.child(
                Kdx05aFixture.OTHER_DATABASE_ID,
                uuid,
                ActiveVaultChildKind.EMBEDDED_NOTE,
                "note",
            )
        )
        assertFailure(
            ActiveVaultFailure.CrossVaultRejected,
            resolver.resolve(lease, foreignChild.id.uiKey),
        )
    }

    private data class Scenario(
        val file: File,
        val authority: ActiveVaultAccessAuthority,
        val lease: ActiveVaultLease,
        val legacy: Kdx05bLegacyStateSource,
        val port: Kdx05bWritePort,
        val service: ActiveVaultWriteIdentityService,
    )

    private fun scenario(): Scenario {
        val folder = temporaryFolder.newFolder()
        val file = File(folder, Kdx05bFixture.ACTIVE_FILE).apply {
            writeBytes(Kdx05aFixture.activeBytes())
        }
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx05bFixture.open(authority, file)
        val legacy = Kdx05bLegacyStateSource()
        val port = Kdx05bWritePort(file)
        return Scenario(
            file = file,
            authority = authority,
            lease = lease,
            legacy = legacy,
            port = port,
            service = ActiveVaultWriteIdentityService(authority, legacy, port),
        )
    }

    private fun keyWithSubKey(uuid: String, subKey: String): String =
        requireNotNull(
            ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, uuid, subKey)
        ).uiKey

    private fun assertPublished(
        result: ActiveVaultWriteIdentityResult,
    ): ActiveVaultWriteIdentityResult.Published = when (result) {
        is ActiveVaultWriteIdentityResult.Published -> result
        is ActiveVaultWriteIdentityResult.Rejected ->
            error("Expected publication, got ${result.failure} (${result.cause})")
    }

    private fun assertRejected(
        expected: ActiveVaultWriteIdentityFailure,
        result: ActiveVaultWriteIdentityResult,
    ): ActiveVaultWriteIdentityResult.Rejected {
        val rejected = when (result) {
            is ActiveVaultWriteIdentityResult.Rejected -> result
            is ActiveVaultWriteIdentityResult.Published ->
                error("Expected $expected, got identity ${result.identity.uiKey}")
        }
        assertEquals(expected, rejected.failure)
        return rejected
    }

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
}
