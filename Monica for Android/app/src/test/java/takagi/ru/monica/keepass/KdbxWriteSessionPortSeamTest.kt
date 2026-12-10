package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx06b.Kdx06bFixture

/**
 * The active-vault write adapter must reach the storage engine only through
 * [KdbxWriteSessionPort]: one commit, no direct reader, and a fail-closed
 * outcome when the commit fails.
 */
class KdbxWriteSessionPortSeamTest {

    @Test
    fun updateUsesOnlyTheWriteSessionPortAndFailsClosed() = runBlocking {
        val writer = RecordingWriteSession()
        val port = KeePassKdbxActiveVaultWritePort(
            writer = writer,
            credentialProvider = {
                ActiveVaultCredentialOverride(
                    password = "override-password",
                    keyFileBytes = byteArrayOf(7, 8),
                )
            },
        )

        val result = port.updateRoot(
            lease = testLease(),
            nativeUuid = UUID.randomUUID().toString(),
            draft = ActiveVaultPasswordDraft(
                title = "title",
                userName = "user",
                password = "secret",
                url = "https://example.test",
                notes = "notes",
            ),
        )

        assertTrue(result is ActiveVaultMutationCommit.NotCommitted)
        assertEquals(1, writer.commits)
        assertEquals(1L, writer.lastDatabaseId)
        assertEquals("rev-1", writer.lastRevision)
        assertEquals("override-password", writer.lastPassword)
        assertArrayEquals(byteArrayOf(7, 8), writer.lastKeyFileBytes)
        assertEquals(0, writer.opens)
        assertEquals(0, writer.invalidations)
    }

    @Test
    fun deleteMovesTheEntryIntoTheRecycleBinWhenTrashIsEnabled() = runBlocking {
        val database = Kdx06bFixture.decode(Kdx05aFixture.activeBytes())
        val entry = database.content.group.entries.first()
        val writer = CommittingWriteSession(database, committedRevision = "rev-2")
        val port = KeePassKdbxActiveVaultWritePort(
            writer = writer,
            credentialProvider = { null },
            trashEnabled = { true },
        )

        val result = port.deleteRoot(testLease(), entry.uuid.toString())

        assertTrue(result is ActiveVaultMutationCommit.Committed)
        val committed = requireNotNull(writer.committedDatabase)
        assertTrue(committed.content.meta.recycleBinEnabled)
        assertNotNull(committed.content.meta.recycleBinUuid)
        val flattened = ActiveVaultEntryMapper.flatten(committed, 1L)
        val recycled = flattened.single { candidate -> candidate.uuid == entry.uuid.toString() }
        assertTrue(recycled.isInRecycleBin)
    }

    @Test
    fun deleteStaysPermanentWhenTrashIsDisabled() = runBlocking {
        val database = Kdx06bFixture.decode(Kdx05aFixture.activeBytes())
        val entry = database.content.group.entries.first()
        val writer = CommittingWriteSession(database, committedRevision = "rev-2")
        val port = KeePassKdbxActiveVaultWritePort(
            writer = writer,
            credentialProvider = { null },
            trashEnabled = { false },
        )

        val result = port.deleteRoot(testLease(), entry.uuid.toString())

        assertTrue(result is ActiveVaultMutationCommit.Committed)
        val committed = requireNotNull(writer.committedDatabase)
        val flattened = ActiveVaultEntryMapper.flatten(committed, 1L)
        assertTrue(flattened.none { candidate -> candidate.uuid == entry.uuid.toString() })
    }

    private fun testLease(): ActiveVaultLease = ActiveVaultLease(
        leaseId = "lease-1",
        kind = ActiveVaultLeaseKind.MAIN,
        requestId = "request-1",
        sessionId = "session-1",
        databaseId = 1L,
        sourceId = "source-1",
        sourceRevision = "rev-1",
        purpose = ActiveVaultPurpose.HOME,
        caller = ActiveVaultCaller("seam-test", "seam-test"),
        lockGeneration = 1L,
        expiresAtMillis = Long.MAX_VALUE,
    )

    private class RecordingWriteSession : KdbxWriteSessionPort {
        var commits = 0
        var opens = 0
        var invalidations = 0
        var lastDatabaseId: Long? = null
        var lastRevision: String? = null
        var lastPassword: String? = null
        var lastKeyFileBytes: ByteArray? = null

        override suspend fun <T> commit(
            databaseId: Long,
            expectedRevisionToken: String?,
            passwordOverride: String?,
            keyFileBytesOverride: ByteArray?,
            mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
        ): KdbxWriteCommit<T> {
            commits++
            lastDatabaseId = databaseId
            lastRevision = expectedRevisionToken
            lastPassword = passwordOverride
            lastKeyFileBytes = keyFileBytesOverride
            throw IllegalStateException("seam-write-failed")
        }

        override suspend fun openNativeSession(
            databaseId: Long,
            passwordOverride: String?,
            keyFileBytesOverride: ByteArray?,
        ): Result<KeePassNativeSession> {
            opens++
            return Result.failure(IllegalStateException("unused"))
        }

        override fun invalidateCache(databaseId: Long) {
            invalidations++
        }
    }

    /** Applies the mutation to the fixture database and serves the committed read-back. */
    private class CommittingWriteSession(
        private val initialDatabase: KeePassDatabase,
        private val committedRevision: String,
    ) : KdbxWriteSessionPort {
        var committedDatabase: KeePassDatabase? = null

        override suspend fun <T> commit(
            databaseId: Long,
            expectedRevisionToken: String?,
            passwordOverride: String?,
            keyFileBytesOverride: ByteArray?,
            mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
        ): KdbxWriteCommit<T> {
            val base = KeePassSourceRevision("rev-1", 0)
            val plan = mutation(
                KdbxWriteSession(
                    transactionId = "tx-1",
                    databaseId = databaseId,
                    expectedBaseRevision = base,
                    database = committedDatabase ?: initialDatabase,
                )
            )
            committedDatabase = plan.updatedDatabase
            return KdbxWriteCommit(
                transactionId = "tx-1",
                expectedBaseRevision = base,
                finalMutationResult = plan.result,
                outcome = KdbxWriteOutcome.Committed(
                    KeePassSourceRevision(committedRevision, 0)
                ),
            )
        }

        override suspend fun openNativeSession(
            databaseId: Long,
            passwordOverride: String?,
            keyFileBytesOverride: ByteArray?,
        ): Result<KeePassNativeSession> {
            val database = committedDatabase
                ?: return Result.failure(IllegalStateException("no committed database"))
            return Result.success(
                KeePassNativeSessionBuilder.build(
                    databaseId = databaseId,
                    sourceRevision = KeePassSourceRevision(committedRevision, 0),
                    database = database,
                    pathKeyBuilder = { parent, name ->
                        if (parent.isNullOrEmpty()) name else "$parent/$name"
                    },
                )
            )
        }

        override fun invalidateCache(databaseId: Long) = Unit
    }
}
