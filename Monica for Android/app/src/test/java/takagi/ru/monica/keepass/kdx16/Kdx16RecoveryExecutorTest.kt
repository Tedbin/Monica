package takagi.ru.monica.keepass.kdx16

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import takagi.ru.monica.keepass.KdbxContentBinding
import takagi.ru.monica.keepass.KdbxContentCommitDescriptor
import takagi.ru.monica.keepass.KdbxContentKind
import takagi.ru.monica.keepass.KdbxContentOperation
import takagi.ru.monica.keepass.KdbxExplicitSourceRestorePort
import takagi.ru.monica.keepass.KdbxExplicitSourceRestoreRequest
import takagi.ru.monica.keepass.KdbxProjectionReplayRequest
import takagi.ru.monica.keepass.KdbxRecoveryLedgerPort
import takagi.ru.monica.keepass.KdbxRecoveryOutcome
import takagi.ru.monica.keepass.KdbxRecoveryProjectionPort
import takagi.ru.monica.keepass.KdbxRecoveryRecord
import takagi.ru.monica.keepass.KdbxRecoveryRollbackPort
import takagi.ru.monica.keepass.KdbxRecoveryState
import takagi.ru.monica.keepass.KdbxSourceRestoreResult
import takagi.ru.monica.keepass.KdbxWriteRecoveryExecutor
import takagi.ru.monica.keepass.KeePassProjectionState
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.KeePassWriteCommitState
import takagi.ru.monica.keepass.KeePassWriteProjectionKind

class Kdx16RecoveryExecutorTest {
    private val base = KeePassSourceRevision("base", 10L)
    private val candidate = KeePassSourceRevision("candidate", 20L)
    private val external = KeePassSourceRevision("external", 30L)

    @Test
    fun `durable recovery replays projection once and never rewrites the source`() = runBlocking {
        val content = descriptor(KdbxContentKind.PASSWORD)
        val ledger = MemoryLedger(record(content = content))
        val projection = RecordingProjection()
        val rollback = RecordingRollback()
        val executor = KdbxWriteRecoveryExecutor(ledger, projection, rollback)

        val report = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)

        assertEquals(1, report.outcomes.size)
        val outcome = report.outcomes.single()
        assertEquals(KdbxRecoveryState.PROJECTION_REPLAYED, outcome.state)
        assertEquals(content, outcome.content)
        assertFalse(outcome.projectionPending)
        assertEquals(1, projection.requests.size)
        val request = projection.requests.single()
        assertEquals(content.projectionKey, request.projectionKey)
        assertEquals("kdx16-idempotency", request.idempotencyKey)
        assertEquals(KdbxContentKind.PASSWORD, request.content?.kind)
        assertEquals(KeePassWriteCommitState.DURABLE, ledger.records.getValue("tx").commitState)
        assertEquals(
            KeePassProjectionState.APPLIED,
            ledger.records.getValue("tx").projectionState,
        )
        assertEquals(0, rollback.count)

        val second = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)
        assertTrue(second.outcomes.isEmpty())
        val direct = executor.recoverRecord(ledger.records.getValue("tx"), candidate)
        assertEquals(KdbxRecoveryState.ALREADY_APPLIED, direct.state)
        assertEquals(1, projection.requests.size)
    }

    @Test
    fun `projection failure stays durable and retries with the same key`() = runBlocking {
        val content = descriptor(KdbxContentKind.NOTE)
        val ledger = MemoryLedger(record(content = content))
        val projection = RecordingProjection(failures = 1)
        val executor = KdbxWriteRecoveryExecutor(ledger, projection)

        val first = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)
        val pending = first.outcomes.single()
        assertEquals(KdbxRecoveryState.DURABLE, pending.state)
        assertTrue(pending.projectionPending)
        assertEquals("kdx16-projection-failure", pending.cause)
        assertEquals(
            KeePassProjectionState.PENDING,
            ledger.records.getValue("tx").projectionState,
        )

        val second = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)
        assertEquals(
            KdbxRecoveryState.PROJECTION_REPLAYED,
            second.outcomes.single().state,
        )
        assertEquals(2, projection.requests.size)
        assertEquals(
            projection.requests[0].projectionKey,
            projection.requests[1].projectionKey,
        )

        val third = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)
        assertTrue(third.outcomes.isEmpty())
        assertEquals(2, projection.requests.size)
    }

    @Test
    fun `aborted recovery cleans pre commit material exactly once`() = runBlocking {
        val ledger = MemoryLedger(record(content = descriptor(KdbxContentKind.OTP)))
        val projection = RecordingProjection()
        val rollback = RecordingRollback()
        val executor = KdbxWriteRecoveryExecutor(ledger, projection, rollback)

        val report = executor.recover(Kdx16Fixture.DATABASE_ID, base)
        assertEquals(KdbxRecoveryState.ABORTED, report.outcomes.single().state)
        assertEquals(1, rollback.count)
        assertEquals(0, projection.requests.size)
        assertEquals(KeePassWriteCommitState.ABORTED, ledger.records.getValue("tx").commitState)

        val direct = executor.recoverRecord(ledger.records.getValue("tx"), base)
        assertEquals(KdbxRecoveryState.ABORTED, direct.state)
        assertEquals(1, rollback.count)
        assertEquals(0, projection.requests.size)
    }

    @Test
    fun `unknown revision is conflict and never changes source or projection`() = runBlocking {
        val ledger = MemoryLedger(record(content = descriptor(KdbxContentKind.CARD_WALLET)))
        val projection = RecordingProjection()
        val rollback = RecordingRollback()
        val executor = KdbxWriteRecoveryExecutor(ledger, projection, rollback)

        val report = executor.recover(Kdx16Fixture.DATABASE_ID, external)
        assertEquals(KdbxRecoveryState.CONFLICT, report.outcomes.single().state)
        assertEquals(KeePassWriteCommitState.CONFLICT, ledger.records.getValue("tx").commitState)
        assertEquals(0, projection.requests.size)
        assertEquals(0, rollback.count)

        val direct = executor.recoverRecord(ledger.records.getValue("tx"), external)
        assertEquals(KdbxRecoveryState.CONFLICT, direct.state)
        assertEquals(1, ledger.calls.count { it == "conflict:tx" })
        assertEquals(0, projection.requests.size)
    }

    @Test
    fun `write failure rollback refuses a durable or unknown revision`() = runBlocking {
        val ledger = MemoryLedger(record(content = descriptor(KdbxContentKind.PASSWORD)))
        val rollback = RecordingRollback()
        val executor = KdbxWriteRecoveryExecutor(ledger, RecordingProjection(), rollback)

        val durable = executor.rollbackPreCommit(ledger.records.getValue("tx"), candidate)
        assertEquals(KdbxRecoveryState.ROLLBACK_REFUSED, durable.state)
        assertEquals(0, rollback.count)

        val unknown = executor.rollbackPreCommit(ledger.records.getValue("tx"), external)
        assertEquals(KdbxRecoveryState.ROLLBACK_REFUSED, unknown.state)
        assertEquals(0, rollback.count)

        val aborted = executor.rollbackPreCommit(ledger.records.getValue("tx"), base)
        assertEquals(KdbxRecoveryState.ABORTED, aborted.state)
        assertEquals(1, rollback.count)
        assertEquals(KeePassWriteCommitState.ABORTED, ledger.records.getValue("tx").commitState)
    }

    @Test
    fun `explicit source restore is permissioned locked and idempotent`() = runBlocking {
        val content = descriptor(KdbxContentKind.PASSKEY)
        val ledger = MemoryLedger(record(content = content))
        val restore = RecordingRestore(candidate)
        val executor = KdbxWriteRecoveryExecutor(
            ledger = ledger,
            projection = RecordingProjection(),
            sourceRestore = restore,
        )
        val request = KdbxExplicitSourceRestoreRequest(
            record = ledger.records.getValue("tx"),
            authorized = false,
            locked = false,
        )

        assertEquals(
            KdbxSourceRestoreResult.PermissionDenied,
            executor.restoreSource(request),
        )
        assertEquals(0, restore.restoreCalls)

        assertEquals(
            KdbxSourceRestoreResult.Locked,
            executor.restoreSource(request.copy(authorized = true, locked = true)),
        )
        assertEquals(0, restore.restoreCalls)

        val restored = executor.restoreSource(
            request.copy(authorized = true, locked = false),
        )
        assertTrue(restored is KdbxSourceRestoreResult.Restored)
        assertEquals(base, (restored as KdbxSourceRestoreResult.Restored).revision)
        assertEquals(1, restore.restoreCalls)
        assertEquals(candidate, restore.lastExpected)
        assertEquals(KeePassWriteCommitState.ABORTED, ledger.records.getValue("tx").commitState)

        assertEquals(
            KdbxSourceRestoreResult.AlreadyRestored,
            executor.restoreSource(request.copy(authorized = true, locked = false)),
        )
        assertEquals(1, restore.restoreCalls)
    }

    @Test
    fun `explicit source restore refuses an unknown external revision`() = runBlocking {
        val ledger = MemoryLedger(record(content = descriptor(KdbxContentKind.STEAM)))
        val restore = RecordingRestore(external)
        val executor = KdbxWriteRecoveryExecutor(
            ledger = ledger,
            projection = RecordingProjection(),
            sourceRestore = restore,
        )

        val result = executor.restoreSource(
            KdbxExplicitSourceRestoreRequest(
                record = ledger.records.getValue("tx"),
                authorized = true,
                locked = false,
            ),
        )
        assertEquals(KdbxSourceRestoreResult.Conflict(external), result)
        assertEquals(0, restore.restoreCalls)
        assertEquals(KeePassWriteCommitState.INTENT, ledger.records.getValue("tx").commitState)
    }

    @Test
    fun `recovery carries every content kind and a stable projection key`() = runBlocking {
        val ledger = MemoryLedger(
            *KdbxContentKind.entries.map { kind ->
                record(
                    transactionId = "tx-${kind.name}",
                    content = descriptor(kind),
                    idempotencyKey = "idem-${kind.name}",
                )
            }.toTypedArray(),
        )
        val projection = RecordingProjection()
        val executor = KdbxWriteRecoveryExecutor(ledger, projection)

        val report = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)

        assertEquals(KdbxContentKind.entries.size, report.outcomes.size)
        assertTrue(report.outcomes.all { it.state == KdbxRecoveryState.PROJECTION_REPLAYED })
        assertEquals(
            KdbxContentKind.entries.toSet(),
            projection.requests.mapNotNull { it.content?.kind }.toSet(),
        )
        assertEquals(
            projection.requests.size,
            projection.requests.map { it.projectionKey }.distinct().size,
        )

        val second = executor.recover(Kdx16Fixture.DATABASE_ID, candidate)
        assertTrue(second.outcomes.isEmpty())
    }

    private fun descriptor(kind: KdbxContentKind): KdbxContentCommitDescriptor =
        KdbxContentCommitDescriptor(
            kind = kind,
            identity = requireNotNull(
                takagi.ru.monica.keepass.ActiveVaultContentId.of(
                    databaseId = Kdx16Fixture.DATABASE_ID,
                    nativeUuid = Kdx16Fixture.entryUuid("KDX16_${kind.name}").toString(),
                ),
            ),
            operation = KdbxContentOperation.UPDATE,
            binding = when (kind) {
                KdbxContentKind.PASSKEY -> KdbxContentBinding.Passkey(
                    credentialId = "kdx16-public-credential",
                )
                KdbxContentKind.ATTACHMENT -> KdbxContentBinding.Attachment(
                    listOf("v1:kdx16-hash:kdx16-receipt.txt"),
                )
                KdbxContentKind.STEAM -> KdbxContentBinding.Steam(
                    "v1:kdx16-hash:kdx16-steam.maFile",
                )
                KdbxContentKind.PASSWORD,
                KdbxContentKind.OTP,
                KdbxContentKind.NOTE,
                KdbxContentKind.CARD_WALLET -> KdbxContentBinding.None
            },
        )

    private fun record(
        transactionId: String = "tx",
        content: KdbxContentCommitDescriptor? = null,
        idempotencyKey: String = "kdx16-idempotency",
    ): KdbxRecoveryRecord = KdbxRecoveryRecord(
        transactionId = transactionId,
        databaseId = Kdx16Fixture.DATABASE_ID,
        baseRevision = base,
        candidateRevision = candidate,
        projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
        commitState = KeePassWriteCommitState.INTENT,
        projectionState = KeePassProjectionState.PENDING,
        content = content,
        idempotencyKey = idempotencyKey,
    )

    private class MemoryLedger(
        vararg initial: KdbxRecoveryRecord,
    ) : KdbxRecoveryLedgerPort {
        val records = LinkedHashMap<String, KdbxRecoveryRecord>()
        val calls = mutableListOf<String>()

        init {
            initial.forEach { records[it.transactionId] = it }
        }

        override suspend fun recoverable(databaseId: Long): List<KdbxRecoveryRecord> =
            records.values.filter { record ->
                record.databaseId == databaseId &&
                    (record.commitState == KeePassWriteCommitState.INTENT ||
                        record.projectionState == KeePassProjectionState.PENDING)
            }

        override suspend fun get(transactionId: String): KdbxRecoveryRecord? =
            records[transactionId]

        override suspend fun markDurable(transactionId: String) {
            calls += "durable:$transactionId"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(commitState = KeePassWriteCommitState.DURABLE)
            }
        }

        override suspend fun markProjectionApplied(transactionId: String) {
            calls += "applied:$transactionId"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.APPLIED
                    },
                )
            }
        }

        override suspend fun markAborted(transactionId: String) {
            calls += "aborted:$transactionId"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.ABORTED,
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.ABORTED
                    },
                )
            }
        }

        override suspend fun markConflict(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
        ) {
            calls += "conflict:$transactionId"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.CONFLICT,
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.CONFLICT
                    },
                )
            }
        }
    }

    private class RecordingProjection(
        var failures: Int = 0,
    ) : KdbxRecoveryProjectionPort {
        val requests = mutableListOf<KdbxProjectionReplayRequest>()

        override suspend fun replay(request: KdbxProjectionReplayRequest) {
            requests += request
            if (failures > 0) {
                failures -= 1
                throw IllegalStateException("kdx16-projection-failure")
            }
        }
    }

    private class RecordingRollback : KdbxRecoveryRollbackPort {
        var count: Int = 0
            private set

        override suspend fun discard(record: KdbxRecoveryRecord) {
            count += 1
        }
    }

    private class RecordingRestore(
        var current: KeePassSourceRevision,
    ) : KdbxExplicitSourceRestorePort {
        var restoreCalls: Int = 0
            private set
        var lastExpected: KeePassSourceRevision? = null
            private set

        override suspend fun currentRevision(databaseId: Long): KeePassSourceRevision = current

        override suspend fun restoreBaseCopy(
            record: KdbxRecoveryRecord,
            expectedCurrentRevision: KeePassSourceRevision,
        ): KeePassSourceRevision {
            restoreCalls += 1
            lastExpected = expectedCurrentRevision
            current = record.baseRevision
            return current
        }
    }
}
