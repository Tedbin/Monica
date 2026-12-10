package takagi.ru.monica.keepass.kdx08a

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeReadCoordinator
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultReadMutationGate
import takagi.ru.monica.keepass.ActiveVaultReadResult

class ActiveVaultReadMutationGateTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun revalidationDuringCommittedWriteDoesNotLockAndRebuildSeesTheCommit() = runBlocking {
        val harness = Kdx08aHarness(folder)
        var runtimeLocks = 0
        val coordinator = coordinator(harness) { runtimeLocks += 1 }

        val initial = coordinator.sync()
        assertTrue(initial is ActiveVaultHomeReadState.Active)
        assertFalse(initial.activeRows().any { it.title == Kdx08aFixture.NEW_NOTE_TITLE })

        ActiveVaultReadMutationGate.begin()
        try {
            val saved = harness.create(Kdx08aFixture.noteDraft())
            assertTrue(saved is VaultWriteOutcome.Committed)

            // Simulates the periodic read revalidation landing between the KDBX
            // replacement and the read-session rebuild.
            val duringWrite = coordinator.sync()
            assertTrue(duringWrite is ActiveVaultHomeReadState.Active)
            assertFalse(duringWrite.activeRows().any { it.title == Kdx08aFixture.NEW_NOTE_TITLE })
            assertEquals(0, runtimeLocks)
        } finally {
            ActiveVaultReadMutationGate.end()
        }

        val rebuilt = coordinator.afterCommittedWrite()
        assertTrue(rebuilt is ActiveVaultHomeReadState.Active)
        assertTrue(rebuilt.activeRows().any { it.title == Kdx08aFixture.NEW_NOTE_TITLE })
        assertEquals(0, runtimeLocks)
    }

    @Test
    fun aReadHoldingThePreCommitSessionRebuildsAfterOurOwnWrite() = runBlocking {
        val harness = Kdx08aHarness(folder)
        var runtimeLocks = 0
        val coordinator = coordinator(harness) { runtimeLocks += 1 }

        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Active)

        // The authority is rebased by the write while the coordinator still
        // holds the pre-commit session, exactly like a read that overlapped the
        // multi-second commit.
        val saved = harness.create(Kdx08aFixture.noteDraft())
        assertTrue(saved is VaultWriteOutcome.Committed)

        val state = coordinator.sync()
        assertTrue(state is ActiveVaultHomeReadState.Active)
        assertTrue(state.activeRows().any { it.title == Kdx08aFixture.NEW_NOTE_TITLE })
        assertEquals(0, runtimeLocks)
    }

    @Test
    fun rowsFromThePreCommitSessionRebuildAfterOurOwnWrite() = runBlocking {
        val harness = Kdx08aHarness(folder)
        var runtimeLocks = 0
        val coordinator = coordinator(harness) { runtimeLocks += 1 }

        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Active)

        val saved = harness.create(Kdx08aFixture.noteDraft())
        assertTrue(saved is VaultWriteOutcome.Committed)

        val rows = coordinator.rows(ActiveVaultContentKind.NOTE)
        assertTrue(rows is ActiveVaultReadResult.Success)
        assertTrue(
            (rows as ActiveVaultReadResult.Success).value
                .any { it.title == Kdx08aFixture.NEW_NOTE_TITLE }
        )
        assertEquals(0, runtimeLocks)
    }

    @Test
    fun externalRevisionChangeStillFailsClosedAndRevokes() = runBlocking {
        val harness = Kdx08aHarness(folder)
        var runtimeLocks = 0
        val coordinator = coordinator(harness) { runtimeLocks += 1 }

        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Active)

        val replacement = Kdx08aFixture.writeWithHotpAndEmbeddedNote(folder)
        Files.write(
            harness.file.toPath(),
            replacement.readBytes(),
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )

        val state = coordinator.sync()
        assertTrue(state is ActiveVaultHomeReadState.Locked)
        assertEquals(ActiveVaultFailure.SourceChanged, (state as ActiveVaultHomeReadState.Locked).failure)
        assertEquals(1, runtimeLocks)
    }

    private fun coordinator(
        harness: Kdx08aHarness,
        lockRuntime: () -> Unit,
    ): ActiveVaultHomeReadCoordinator = ActiveVaultHomeReadCoordinator(
        hasLiveSession = { harness.authority.hasLiveSession() },
        requestLease = { harness.requestHomeLease() },
        createReader = { harness.reader },
        databaseName = { "KDX08A fixture" },
        lockRuntime = lockRuntime,
    )

    private fun ActiveVaultHomeReadState.activeRows() =
        (this as ActiveVaultHomeReadState.Active).rows
}
