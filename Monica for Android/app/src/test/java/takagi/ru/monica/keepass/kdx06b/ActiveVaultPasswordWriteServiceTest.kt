package takagi.ru.monica.keepass.kdx06b

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSnapshot
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteChange
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.retryable
import takagi.ru.monica.utils.KeePassCustomFieldData

class ActiveVaultPasswordWriteServiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun createCommitsAndRebasesListAndDetail() = runBlocking {
        val harness = Kdx06bHarness(folder)

        val result = harness.create()

        val saved = assertSaved(result)
        assertEquals(VaultWriteChange.CREATED, saved.change)
        val identity = requireNotNull(saved.contentId)
        assertEquals(identity.nativeUuid, harness.port.lastCreatedUuid)
        assertEquals(1, harness.port.commits)

        val reopened = Kdx06bFixture.entryTitle(harness.file, Kdx06bFixture.NEW_TITLE)
            ?: error("Committed KDBX does not contain the created entry")
        assertEquals(Kdx06bFixture.NEW_USER, reopened.fields["UserName"]?.content)
        assertEquals(Kdx06bFixture.NEW_SECRET, reopened.fields["Password"]?.content)
        assertEquals(Kdx06bFixture.NEW_NOTE, reopened.fields["Notes"]?.content)

        val rows = Kdx06bFixture.rows(harness)
        assertTrue(rows.any { row -> row.title == Kdx06bFixture.NEW_TITLE })

        val reader = ActiveVaultContentReader(harness.authority)
        val snapshot = when (val current = reader.snapshot(harness.currentLease())) {
            is ActiveVaultReadResult.Success -> current.value
            is ActiveVaultReadResult.Failure -> error("Expected index, got ${current.failure}")
        }
        val row = snapshot.rows.first { candidate -> candidate.title == Kdx06bFixture.NEW_TITLE }
        val detail = when (
            val current = reader.detail(snapshot, harness.currentLease(), row.uiKey)
        ) {
            is ActiveVaultReadResult.Success -> current.value
            is ActiveVaultReadResult.Failure -> error("Expected detail, got ${current.failure}")
        }
        assertEquals(Kdx06bFixture.NEW_SECRET, detail.password)
    }

    @Test
    fun updatePreservesLegacyCustomFieldAndRebases() = runBlocking {
        val harness = Kdx06bHarness(
            folder,
            file = Kdx06bFixture.writeWithCustomField(folder),
        )
        val uiKey = Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val saved = assertSaved(harness.update(uiKey, Kdx06bFixture.updatedDraft()))

        assertEquals(VaultWriteChange.UPDATED, saved.change)
        assertEquals(uiKey, saved.contentId?.uiKey)
        val updated = Kdx06bFixture.entryTitle(harness.file, Kdx06bFixture.UPDATED_TITLE)
            ?: error("Updated entry missing from the committed KDBX")
        assertEquals(Kdx06bFixture.UPDATED_USER, updated.fields["UserName"]?.content)
        assertEquals(Kdx06bFixture.UPDATED_SECRET, updated.fields["Password"]?.content)
        assertEquals(
            Kdx06bFixture.LEGACY_BOUND_NOTE_VALUE,
            updated.fields[Kdx06bFixture.LEGACY_BOUND_NOTE_FIELD]?.content,
        )
        assertTrue(
            Kdx06bFixture.rows(harness).any { row -> row.title == Kdx06bFixture.UPDATED_TITLE }
        )
    }

    @Test
    fun updateAllowsFavoriteToggleOnUntitledEntry() = runBlocking {
        val harness = Kdx06bHarness(
            folder,
            file = Kdx06bFixture.writeBlankTitled(folder),
        )
        val uiKey = Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)
        val draft = ActiveVaultPasswordDraft(
            title = "",
            userName = Kdx05aFixture.PASSWORD_USER,
            password = Kdx05aFixture.PASSWORD_SECRET,
            url = "https://example.invalid/kdx05a",
            notes = Kdx05aFixture.PASSWORD_NOTE,
            customFields = listOf(
                KeePassCustomFieldData(
                    title = Kdx05aFixture.PASSWORD_CUSTOM_LABEL,
                    value = Kdx05aFixture.PASSWORD_CUSTOM_VALUE,
                    isProtected = false,
                    sortOrder = 0,
                )
            ),
            favorite = true,
        )

        val saved = assertSaved(harness.update(uiKey, draft))

        assertEquals(VaultWriteChange.UPDATED, saved.change)
        val row = Kdx06bFixture.rows(harness).first { candidate -> candidate.uiKey == uiKey }
        assertEquals("", row.title)
        assertTrue(row.isFavorite)
    }

    @Test
    fun deleteRemovesEntryAndReturnsNoAddressableIdentity() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val uiKey = Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val saved = assertSaved(harness.delete(uiKey))

        assertEquals(VaultWriteChange.DELETED, saved.change)
        assertNull(saved.contentId)
        assertNull(Kdx06bFixture.entryTitle(harness.file, Kdx05aFixture.PASSWORD_TITLE))
        assertTrue(
            Kdx06bFixture.rows(harness).none { row ->
                row.title == Kdx05aFixture.PASSWORD_TITLE
            }
        )
    }

    @Test
    fun deleteIntoRecycleBinIsReportedAsDeletedAndLeavesTheActiveList() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.MoveToRecycleBin
        val uiKey = Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val saved = assertSaved(harness.delete(uiKey))

        assertEquals(VaultWriteChange.DELETED, saved.change)
        assertNull(saved.contentId)
        val recycled = Kdx06bFixture.entryTitle(harness.file, Kdx05aFixture.PASSWORD_TITLE)
        assertTrue(recycled != null)
        assertTrue(
            Kdx06bFixture.rows(harness).none { row ->
                !row.isInRecycleBin && row.title == Kdx05aFixture.PASSWORD_TITLE
            }
        )
    }

    @Test
    fun readOnlySourceRejectsBeforeThePortAndLeavesTheSourceUnchanged() = runBlocking {
        val harness = Kdx06bHarness(folder, readOnly = true)
        val before = Kdx06bFixture.sha256(harness.file)

        assertRejected(harness.create(), ActiveVaultWriteIdentityFailure.ReadOnly)
        assertRejected(
            harness.update(
                Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE),
                Kdx06bFixture.updatedDraft(),
            ),
            ActiveVaultWriteIdentityFailure.ReadOnly,
        )
        assertRejected(
            harness.delete(Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)),
            ActiveVaultWriteIdentityFailure.ReadOnly,
        )

        assertEquals(0, harness.port.createAttempts)
        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
        assertEquals(before, Kdx06bFixture.sha256(harness.file))
    }

    @Test
    fun lockRejectsBeforeThePort() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val before = Kdx06bFixture.sha256(harness.file)
        harness.authority.lock()

        assertRejected(harness.create(), ActiveVaultWriteIdentityFailure.Locked)
        assertRejected(
            harness.update(
                Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE),
                Kdx06bFixture.updatedDraft(),
            ),
            ActiveVaultWriteIdentityFailure.Locked,
        )
        assertRejected(
            harness.delete(Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)),
            ActiveVaultWriteIdentityFailure.Locked,
        )

        assertEquals(0, harness.port.createAttempts)
        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
        assertEquals(before, Kdx06bFixture.sha256(harness.file))
    }

    @Test
    fun expiredSessionRejectsBeforeThePort() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val before = Kdx06bFixture.sha256(harness.file)
        harness.clock.advanceBy(11 * 60 * 1000L)

        assertRejected(harness.create(), ActiveVaultWriteIdentityFailure.Locked)
        assertEquals(0, harness.port.createAttempts)
        assertEquals(before, Kdx06bFixture.sha256(harness.file))
    }

    @Test
    fun externalRevisionChangeRejectsBeforeThePort() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val before = harness.file.readBytes()
        harness.file.appendBytes(byteArrayOf(0))

        assertRejected(harness.create(), ActiveVaultWriteIdentityFailure.SourceChanged)

        assertEquals(0, harness.port.createAttempts)
        assertEquals((before.size + 1).toLong(), harness.file.length())
    }

    @Test
    fun pendingCredentialTransitionBlocksTheWrite() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.legacyState.snapshotValue = ActiveVaultLegacyStateSnapshot(
            databaseId = Kdx06bFixture.DATABASE_ID,
            pendingCredentialTransition = true,
        )
        val before = Kdx06bFixture.sha256(harness.file)

        assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
        )

        assertEquals(0, harness.port.createAttempts)
        assertEquals(before, Kdx06bFixture.sha256(harness.file))
    }

    @Test
    fun incompleteWriteRecoveryBlocksTheWrite() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.legacyState.snapshotValue = ActiveVaultLegacyStateSnapshot(
            databaseId = Kdx06bFixture.DATABASE_ID,
            incompleteWriteRecovery = true,
        )

        assertRejected(
            harness.update(
                Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE),
                Kdx06bFixture.updatedDraft(),
            ),
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
        )
        assertRejected(
            harness.delete(Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)),
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
        )

        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
    }

    @Test
    fun mismatchedLegacySnapshotFailsClosed() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.legacyState.snapshotValue = ActiveVaultLegacyStateSnapshot(
            databaseId = Kdx06bFixture.OTHER_DATABASE_ID,
        )

        assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
        )
        assertEquals(0, harness.port.createAttempts)
    }

    @Test
    fun legacyAndMalformedIdentitiesAreRejectedWithoutTouchingThePort() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val otherVaultKey = requireNotNull(
            ActiveVaultContentId.of(
                Kdx06bFixture.OTHER_DATABASE_ID,
                Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE),
            )
        ).uiKey
        val childKey = Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE) +
            "#" + "656d6265646465642d6e6f74653a6e6f7465"

        val cases = listOf(
            "42" to ActiveVaultWriteIdentityFailure.InvalidRequest,
            "room:42" to ActiveVaultWriteIdentityFailure.InvalidRequest,
            "local:42" to ActiveVaultWriteIdentityFailure.InvalidRequest,
            "kdbx:7:not-a-uuid" to ActiveVaultWriteIdentityFailure.InvalidRequest,
            childKey to ActiveVaultWriteIdentityFailure.InvalidRequest,
            otherVaultKey to ActiveVaultWriteIdentityFailure.CrossVaultRejected,
        )
        cases.forEach { (identity, failure) ->
            assertRejected(harness.update(identity, Kdx06bFixture.updatedDraft()), failure)
            assertRejected(harness.delete(identity), failure)
        }

        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
    }

    @Test
    fun missingEntryIsRejectedAfterTheIndexRebuild() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val missing = requireNotNull(
            ActiveVaultContentId.of(
                Kdx06bFixture.DATABASE_ID,
                UUID.randomUUID().toString(),
            )
        ).uiKey

        assertRejected(
            harness.update(missing, Kdx06bFixture.updatedDraft()),
            ActiveVaultWriteIdentityFailure.EntryNotFound,
        )
        assertRejected(
            harness.delete(missing),
            ActiveVaultWriteIdentityFailure.EntryNotFound,
        )

        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
    }

    @Test
    fun ambiguousNativeUuidsFailClosed() = runBlocking {
        val harness = Kdx06bHarness(
            folder,
            file = Kdx06bFixture.writeAmbiguous(folder),
        )

        assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.AmbiguousIdentity,
        )
        assertEquals(0, harness.port.createAttempts)
    }

    @Test
    fun staleCommittedRevisionIsNotPublished() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.StaleRevision

        assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )
        Unit
    }

    @Test
    fun duplicateCommittedUuidIsNotPublished() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.DuplicateUuid

        assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.DuplicateIdentity,
        )
        Unit
    }

    @Test
    fun committedButUnreadableArtifactRequiresRecoveryAndNoIdentity() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.WrongFields

        val rejected = assertRejected(
            harness.create(),
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
        )
        assertFalse(rejected.retryable)
    }

    @Test
    fun transientWriteFailureKeepsARetryPathAndRetryDoesNotReuseAnIdentity() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.FailWithException

        val first = assertRejected(
            harness.create(rebase = false),
            ActiveVaultWriteIdentityFailure.WriteFailed,
        )
        assertTrue(first.retryable)
        assertNull(harness.port.lastCreatedUuid)

        harness.port.behavior = Kdx06bBehavior.Normal
        val saved = assertSaved(harness.create())
        val createdUuid = requireNotNull(saved.contentId).nativeUuid
        assertEquals(createdUuid, harness.port.lastCreatedUuid)
        assertEquals(1, harness.port.commits)
    }

    @Test
    fun postCommitRebaseFailureNeverReturnsAnIdentity() = runBlocking {
        val harness = Kdx06bHarness(folder)
        val lease = harness.currentLease()

        val result = harness.service.create(
            lease = lease,
            draft = Kdx06bFixture.newDraft(),
        ) { _, _ -> ActiveVaultWriteIdentityFailure.Locked }

        val rejected = result as? VaultWriteOutcome.Rejected
            ?: error("Expected Rejected, got $result")
        assertEquals(ActiveVaultWriteIdentityFailure.Locked, rejected.failure)
        assertFalse(rejected.retryable)
        // The KDBX may already be durable, but no addressable identity is exposed.
        assertTrue(Kdx06bFixture.entryTitle(harness.file, Kdx06bFixture.NEW_TITLE) != null)
    }

    @Test
    fun deleteThatLeavesTheEntryBehindIsNotReportedAsSaved() = runBlocking {
        val harness = Kdx06bHarness(folder)
        harness.port.behavior = Kdx06bBehavior.DeleteNoop

        assertRejected(
            harness.delete(Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE)),
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )
        Unit
    }

    @Test
    fun failureClassificationMatchesTheRetryContract() {
        val retryable = setOf(
            ActiveVaultWriteIdentityFailure.Locked,
            ActiveVaultWriteIdentityFailure.SourceChanged,
            ActiveVaultWriteIdentityFailure.WriteFailed,
        )
        ActiveVaultWriteIdentityFailure.entries.forEach { failure ->
            assertEquals(
                "retryable mismatch for $failure",
                failure in retryable,
                failure.retryable,
            )
        }
    }

    private fun assertSaved(
        result: VaultWriteOutcome,
    ): VaultWriteOutcome.Committed =
        result as? VaultWriteOutcome.Committed
            ?: error("Expected Saved, got $result")

    private fun assertRejected(
        result: VaultWriteOutcome,
        failure: ActiveVaultWriteIdentityFailure,
    ): VaultWriteOutcome.Rejected {
        val rejected = result as? VaultWriteOutcome.Rejected
            ?: error("Expected Rejected($failure), got $result")
        assertEquals(failure, rejected.failure)
        assertEquals(failure.retryable, rejected.retryable)
        return rejected
    }
}
