package takagi.ru.monica.keepass.kdx03a

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Kdx03aCommitPrototypeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `successful commit persists one source revision and one projection`() {
        val prototype = newPrototype()
        val before = prototype.sourceRevision()
        val request = request("KDX03A_COMMIT_OK")

        val result = prototype.commit(request)

        assertTrue(result is Kdx03aCommitResult.Committed)
        assertNotEquals(before, prototype.sourceRevision())
        assertSourceHasExactlyOneMarker(prototype, request.marker)
        assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
        assertNoOwnedArtifacts(prototype)
        assertMarkerOnlyInProjection(prototype, request.marker)
    }

    @Test
    fun `pre commit lock cancel and simulated death leave the source unchanged`() {
        val stages = listOf(
            Kdx03aStage.PREPARE,
            Kdx03aStage.CANDIDATE_CREATE,
            Kdx03aStage.CANDIDATE_VERIFY,
            Kdx03aStage.INTENT,
        )
        val modes = listOf(
            Kdx03aFaultMode.LOCK,
            Kdx03aFaultMode.CANCEL,
            Kdx03aFaultMode.PROCESS_DEATH,
        )

        for (stage in stages) {
            for (mode in modes) {
                val prototype = newPrototype()
                val before = prototype.sourceRevision()
                val request = request(
                    marker = "KDX03A_PRECOMMIT_${stage.name}_${mode.name}",
                    fault = Kdx03aFault(stage, mode, Kdx03aFaultBoundary.AFTER),
                )

                val attempt = runCatching { prototype.commit(request) }
                when (mode) {
                    Kdx03aFaultMode.LOCK ->
                        assertTrue("$stage/$mode", attempt.getOrNull() is Kdx03aCommitResult.Locked)
                    Kdx03aFaultMode.CANCEL ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.exceptionOrNull() is Kdx03aCancelledException,
                        )
                    Kdx03aFaultMode.PROCESS_DEATH ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.exceptionOrNull() is Kdx03aSimulatedProcessDeath,
                        )
                    Kdx03aFaultMode.FAIL -> error("FAIL is not part of this matrix")
                }

                assertEquals("$stage/$mode source revision", before, prototype.sourceRevision())
                assertFalse(
                    "$stage/$mode source marker",
                    prototype.readSourceEntries().any { it.title == request.marker },
                )
                assertTrue("$stage/$mode projection", prototype.projectionEntries().isEmpty())

                val recovery = prototype.recover()
                assertTrue("$stage/$mode recovery", recovery is Kdx03aRecoveryResult.Aborted)
                assertEquals("$stage/$mode recovery revision", before, prototype.sourceRevision())
                assertTrue("$stage/$mode recovery projection", prototype.projectionEntries().isEmpty())
                assertNoOwnedArtifacts(prototype)
            }
        }
    }

    @Test
    fun `source persistence faults retain the durable revision and replay idempotently`() {
        val modes = listOf(
            Kdx03aFaultMode.LOCK,
            Kdx03aFaultMode.CANCEL,
            Kdx03aFaultMode.PROCESS_DEATH,
        )

        for (mode in modes) {
            val prototype = newPrototype()
            val before = prototype.sourceRevision()
            val request = request(
                marker = "KDX03A_DURABLE_${mode.name}",
                fault = Kdx03aFault(
                    Kdx03aStage.SOURCE_PERSIST,
                    mode,
                    Kdx03aFaultBoundary.AFTER,
                ),
            )

            val attempt = runCatching { prototype.commit(request) }
            when (mode) {
                Kdx03aFaultMode.LOCK -> {
                    val result = attempt.getOrNull() as Kdx03aCommitResult.DurableNeedsRecovery
                    assertTrue(result.locked)
                    assertTrue(result.projectionPending)
                    assertTrue(result.recoveryRetained)
                    assertTrue(result.candidateRetained)
                }
                Kdx03aFaultMode.CANCEL ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03aCancelledException)
                Kdx03aFaultMode.PROCESS_DEATH ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03aSimulatedProcessDeath)
                Kdx03aFaultMode.FAIL -> error("FAIL is not part of this matrix")
            }

            assertNotEquals(before, prototype.sourceRevision())
            assertSourceHasExactlyOneMarker(prototype, request.marker)
            assertTrue(prototype.projectionEntries().isEmpty())
            assertRetainedArtifacts(prototype)
            val durableRevision = prototype.sourceRevision()

            if (mode == Kdx03aFaultMode.LOCK) {
                val rejected = prototype.commit(request("KDX03A_AFTER_LOCK"))
                assertTrue(rejected is Kdx03aCommitResult.Locked)
                assertEquals(durableRevision, prototype.sourceRevision())
                assertSourceHasExactlyOneMarker(prototype, request.marker)
            }

            val recovery = prototype.recover()
            assertTrue(recovery is Kdx03aRecoveryResult.Durable)
            assertTrue((recovery as Kdx03aRecoveryResult.Durable).projectionApplied)
            assertEquals(durableRevision, prototype.sourceRevision())
            assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
            assertSourceHasExactlyOneMarker(prototype, request.marker)

            val second = prototype.recover()
            assertTrue(second is Kdx03aRecoveryResult.AlreadyApplied)
            assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
            assertSourceHasExactlyOneMarker(prototype, request.marker)

            if (mode == Kdx03aFaultMode.LOCK) {
                assertRetainedArtifacts(prototype)
            } else {
                assertNoOwnedArtifacts(prototype)
            }
        }
    }

    @Test
    fun `projection completion faults never roll back the durable source`() {
        val modes = listOf(
            Kdx03aFaultMode.LOCK,
            Kdx03aFaultMode.CANCEL,
            Kdx03aFaultMode.PROCESS_DEATH,
        )

        for (mode in modes) {
            val prototype = newPrototype()
            val request = request(
                marker = "KDX03A_PROJECTION_${mode.name}",
                fault = Kdx03aFault(
                    Kdx03aStage.PROJECTION,
                    mode,
                    Kdx03aFaultBoundary.AFTER,
                ),
            )

            val attempt = runCatching { prototype.commit(request) }
            when (mode) {
                Kdx03aFaultMode.LOCK -> {
                    val result = attempt.getOrNull() as Kdx03aCommitResult.Committed
                    assertTrue(result.projectionApplied)
                    assertTrue(result.locked)
                }
                Kdx03aFaultMode.CANCEL ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03aCancelledException)
                Kdx03aFaultMode.PROCESS_DEATH ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03aSimulatedProcessDeath)
                Kdx03aFaultMode.FAIL -> error("FAIL is not part of this matrix")
            }

            assertSourceHasExactlyOneMarker(prototype, request.marker)
            assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())

            val recovery = prototype.recover()
            assertTrue(recovery is Kdx03aRecoveryResult.AlreadyApplied)
            assertSourceHasExactlyOneMarker(prototype, request.marker)
            assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
        }
    }

    @Test
    fun `projection write failure replays without writing the source or duplicating`() {
        val prototype = newPrototype()
        val request = request(
            marker = "KDX03A_PROJECTION_FAILURE",
            fault = Kdx03aFault(
                Kdx03aStage.PROJECTION,
                Kdx03aFaultMode.FAIL,
                Kdx03aFaultBoundary.BEFORE,
            ),
        )

        val result = prototype.commit(request)

        assertTrue(result is Kdx03aCommitResult.DurableNeedsRecovery)
        assertTrue((result as Kdx03aCommitResult.DurableNeedsRecovery).projectionPending)
        assertSourceHasExactlyOneMarker(prototype, request.marker)
        assertTrue(prototype.projectionEntries().isEmpty())
        assertRetainedArtifacts(prototype)
        val durableRevision = prototype.sourceRevision()

        val recovery = prototype.recover()
        assertTrue(recovery is Kdx03aRecoveryResult.Durable)
        assertEquals(durableRevision, prototype.sourceRevision())
        assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
        assertSourceHasExactlyOneMarker(prototype, request.marker)

        val second = prototype.recover()
        assertTrue(second is Kdx03aRecoveryResult.AlreadyApplied)
        assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
        assertSourceHasExactlyOneMarker(prototype, request.marker)
        assertNoOwnedArtifacts(prototype)
    }

    @Test
    fun `retry with the same transaction or marker does not duplicate content`() {
        val prototype = newPrototype()
        val request = request("KDX03A_RETRY")
        assertTrue(prototype.commit(request) is Kdx03aCommitResult.Committed)
        val committedRevision = prototype.sourceRevision()

        val sameTransaction = prototype.commit(request)
        assertTrue(sameTransaction is Kdx03aCommitResult.AlreadyCommitted)
        assertEquals(committedRevision, prototype.sourceRevision())
        assertSourceHasExactlyOneMarker(prototype, request.marker)
        assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())

        val newTransactionSameMarker = prototype.commit(
            Kdx03aWriteRequest(
                transactionId = UUID.randomUUID().toString(),
                entryUuid = request.entryUuid,
                marker = request.marker,
            ),
        )
        assertTrue(newTransactionSameMarker is Kdx03aCommitResult.AlreadyCommitted)
        assertEquals(committedRevision, prototype.sourceRevision())
        assertSourceHasExactlyOneMarker(prototype, request.marker)
        assertEquals(mapOf(request.entryUuid to request.marker), prototype.projectionEntries())
    }

    @Test
    fun `unknown source revision is conflict and is never overwritten by recovery`() {
        val prototype = newPrototype()
        val request = request(
            marker = "KDX03A_CONFLICT_CANDIDATE",
            fault = Kdx03aFault(
                Kdx03aStage.INTENT,
                Kdx03aFaultMode.PROCESS_DEATH,
                Kdx03aFaultBoundary.AFTER,
            ),
        )
        assertTrue(
            runCatching { prototype.commit(request) }.exceptionOrNull()
                is Kdx03aSimulatedProcessDeath,
        )
        assertRetainedArtifacts(prototype)

        prototype.simulateExternalSourceRevision("KDX03A_EXTERNAL_CONFLICT")
        val externalRevision = prototype.sourceRevision()
        assertTrue(
            prototype.readSourceEntries().any { it.title == "KDX03A_EXTERNAL_CONFLICT" },
        )

        val recovery = prototype.recover()
        assertTrue(recovery is Kdx03aRecoveryResult.Conflict)
        assertEquals(externalRevision, prototype.sourceRevision())
        assertTrue(prototype.projectionEntries().isEmpty())
        assertRetainedArtifacts(prototype)
        assertTrue(
            prototype.storageSnapshot(
                listOf(request.marker, "KDX03A_EXTERNAL_CONFLICT"),
            ).none { it.plaintextMarkers.isNotEmpty() },
        )

        val second = prototype.recover()
        assertTrue(second is Kdx03aRecoveryResult.Conflict)
        assertEquals(externalRevision, prototype.sourceRevision())
        assertTrue(prototype.projectionEntries().isEmpty())
    }

    @Test
    fun `write failure before source persistence leaves no recovery material`() {
        val prototype = newPrototype()
        val before = prototype.sourceRevision()
        val request = request(
            marker = "KDX03A_WRITE_FAILURE",
            fault = Kdx03aFault(
                Kdx03aStage.SOURCE_PERSIST,
                Kdx03aFaultMode.FAIL,
                Kdx03aFaultBoundary.BEFORE,
            ),
        )

        val result = prototype.commit(request)

        assertTrue(result is Kdx03aCommitResult.Aborted)
        assertEquals(Kdx03aStage.SOURCE_PERSIST, (result as Kdx03aCommitResult.Aborted).stage)
        assertEquals(before, prototype.sourceRevision())
        assertTrue(prototype.projectionEntries().isEmpty())
        assertNoOwnedArtifacts(prototype)
        assertTrue(prototype.recover() is Kdx03aRecoveryResult.Aborted)
        assertEquals(before, prototype.sourceRevision())
    }

    @Test
    fun `explicit source restore is permissioned and separate from projection replay`() {
        val root = temporaryFolder.newFolder("restore").toPath()
        val first = Kdx03aCommitPrototype(root)
        first.initializeFromFixture(fixtureBytes())
        val before = first.sourceRevision()
        val request = request(
            marker = "KDX03A_EXPLICIT_RESTORE",
            fault = Kdx03aFault(
                Kdx03aStage.SOURCE_PERSIST,
                Kdx03aFaultMode.PROCESS_DEATH,
                Kdx03aFaultBoundary.AFTER,
            ),
        )
        assertTrue(
            runCatching { first.commit(request) }.exceptionOrNull()
                is Kdx03aSimulatedProcessDeath,
        )
        val durableRevision = first.sourceRevision()
        assertNotEquals(before, durableRevision)
        assertRetainedArtifacts(first)

        assertTrue(
            first.restoreRecoveryCopy(request.transactionId, authorized = false)
                is Kdx03aSourceRestoreResult.PermissionDenied,
        )
        assertEquals(durableRevision, first.sourceRevision())

        first.lock()
        assertTrue(
            first.restoreRecoveryCopy(request.transactionId, authorized = true)
                is Kdx03aSourceRestoreResult.Locked,
        )
        assertEquals(durableRevision, first.sourceRevision())

        val second = Kdx03aCommitPrototype(root)
        val restored = second.restoreRecoveryCopy(request.transactionId, authorized = true)
        assertTrue(restored is Kdx03aSourceRestoreResult.Restored)
        assertEquals(before, second.sourceRevision())
        assertTrue(second.projectionEntries().isEmpty())
        assertTrue(second.recover() is Kdx03aRecoveryResult.Aborted)
        assertEquals(before, second.sourceRevision())
    }

    @Test
    fun `storage probe detects a decoy and finds the marker only in the test projection`() {
        val prototype = newPrototype()
        val request = request("KDX03A_STORAGE_PROBE")
        assertTrue(prototype.commit(request) is Kdx03aCommitResult.Committed)
        val decoy = prototype.rootForTest().resolve("decoy.txt")
        Files.write(decoy, "KDX03A_DECOY_ONLY".toByteArray())

        val snapshot = prototype.storageSnapshot(
            listOf(request.marker, "KDX03A_DECOY_ONLY"),
        )
        val decoyEntry = snapshot.firstOrNull { it.relativePath == "decoy.txt" }
        assertNotNull(decoyEntry)
        assertTrue(decoyEntry!!.plaintextMarkers.contains("KDX03A_DECOY_ONLY"))

        val markerFiles = snapshot
            .filter { it.plaintextMarkers.contains(request.marker) }
            .map { it.relativePath }
        assertEquals(listOf("projection.properties"), markerFiles)
        assertTrue(
            snapshot.none {
                it.relativePath.startsWith("candidates/") ||
                    it.relativePath.startsWith("recovery/") ||
                    it.relativePath.endsWith(".tmp")
            },
        )
    }

    private fun newPrototype(): Kdx03aCommitPrototype {
        val root = temporaryFolder.newFolder(UUID.randomUUID().toString()).toPath()
        return Kdx03aCommitPrototype(root).also { it.initializeFromFixture(fixtureBytes()) }
    }

    private fun fixtureBytes(): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("kdx02/password.kdbx"))
            .use { it.readBytes() }

    private fun request(
        marker: String,
        fault: Kdx03aFault? = null,
    ): Kdx03aWriteRequest = Kdx03aWriteRequest(
        transactionId = UUID.randomUUID().toString(),
        entryUuid = UUID.nameUUIDFromBytes("kdx03a:$marker".toByteArray()).toString(),
        marker = marker,
        fault = fault,
    )

    private fun assertSourceHasExactlyOneMarker(
        prototype: Kdx03aCommitPrototype,
        marker: String,
    ) {
        assertEquals(1, prototype.readSourceEntries().count { it.title == marker })
    }

    private fun assertNoOwnedArtifacts(prototype: Kdx03aCommitPrototype) {
        val files = prototype.storageSnapshot(emptyList()).map { it.relativePath }
        assertTrue(
            "expected no candidate/temp/recovery artifacts, found $files",
            files.none {
                it.startsWith("candidates/") ||
                    it.startsWith("recovery/") ||
                    it.endsWith(".tmp")
            },
        )
    }

    private fun assertRetainedArtifacts(prototype: Kdx03aCommitPrototype) {
        val files = prototype.storageSnapshot(emptyList()).map { it.relativePath }
        assertTrue("expected candidate artifact, found $files", files.any { it.startsWith("candidates/") })
        assertTrue("expected recovery artifact, found $files", files.any { it.startsWith("recovery/") })
    }

    private fun assertMarkerOnlyInProjection(
        prototype: Kdx03aCommitPrototype,
        marker: String,
    ) {
        val markerFiles = prototype.storageSnapshot(listOf(marker))
            .filter { it.plaintextMarkers.contains(marker) }
            .map { it.relativePath }
        assertEquals(listOf("projection.properties"), markerFiles)
    }
}
