package takagi.ru.monica.keepass.kdx03b

import app.keemobile.kotpass.database.encode
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Kdx03bCredentialChangePrototypeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `successful change commits source registration and projection without old credential`() {
        val prototype = newPrototype()
        val before = prototype.sourceRevision()
        val historical = prototype.historicalRevisions()
        val request = request("KDX03B_COMMIT_OK")

        val result = prototype.changeCredentials(request)

        assertTrue(result is Kdx03bCredentialChangeResult.Committed)
        assertNotEquals(before, prototype.sourceRevision())
        assertEquals(1, prototype.sourceMarkerCount(request.marker))
        assertTrue(
            prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(NEW_PASSWORD))
                is Kdx03bReadOnlyLoadResult.Loaded,
        )
        assertTrue(
            prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                is Kdx03bReadOnlyLoadResult.InvalidCredential,
        )
        assertEquals(historical, prototype.historicalRevisions())
        assertTrue(prototype.registration().isNotEmpty())
        assertEquals(
            mapOf(request.marker to "KDX03B_REVISION"),
            prototype.projectionEntries(),
        )
        assertNoOwnedArtifacts(prototype)
        assertMarkerOnlyInProjection(prototype, request.marker)
    }

    @Test
    fun `pre commit lock cancel death and failure leave source and history unchanged`() {
        val stages = listOf(
            Kdx03bCredentialStage.PREPARE,
            Kdx03bCredentialStage.CANDIDATE_CREATE,
            Kdx03bCredentialStage.CANDIDATE_VERIFY,
            Kdx03bCredentialStage.SOURCE_WRITE,
        )
        val modes = listOf(
            Kdx03bFaultMode.LOCK,
            Kdx03bFaultMode.CANCEL,
            Kdx03bFaultMode.PROCESS_DEATH,
            Kdx03bFaultMode.FAIL,
        )

        for (stage in stages) {
            for (mode in modes) {
                val prototype = newPrototype()
                val before = prototype.sourceRevision()
                val historical = prototype.historicalRevisions()
                val request = request(
                    marker = "KDX03B_PRECOMMIT_${stage.name}_${mode.name}",
                    fault = Kdx03bFault(
                        stage = stage,
                        mode = mode,
                        boundary = if (stage == Kdx03bCredentialStage.SOURCE_WRITE) {
                            Kdx03bFaultBoundary.BEFORE
                        } else {
                            Kdx03bFaultBoundary.AFTER
                        },
                    ),
                )

                val attempt = runCatching { prototype.changeCredentials(request) }
                when (mode) {
                    Kdx03bFaultMode.LOCK ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.getOrNull() is Kdx03bCredentialChangeResult.Locked,
                        )
                    Kdx03bFaultMode.CANCEL ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.exceptionOrNull() is Kdx03bCancelledException,
                        )
                    Kdx03bFaultMode.PROCESS_DEATH ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.exceptionOrNull() is Kdx03bSimulatedProcessDeath,
                        )
                    Kdx03bFaultMode.FAIL ->
                        assertTrue(
                            "$stage/$mode",
                            attempt.getOrNull() is Kdx03bCredentialChangeResult.Aborted,
                        )
                }

                assertEquals("$stage/$mode source", before, prototype.sourceRevision())
                assertEquals("$stage/$mode history", historical, prototype.historicalRevisions())
                if (mode == Kdx03bFaultMode.LOCK) {
                    assertEquals(
                        "$stage/$mode locked read",
                        Kdx03bReadOnlyLoadResult.Locked,
                        prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD)),
                    )
                } else {
                    assertEquals(
                        "$stage/$mode new credential",
                        Kdx03bReadOnlyLoadResult.InvalidCredential,
                        prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(NEW_PASSWORD)),
                    )
                    assertTrue(
                        "$stage/$mode old credential",
                        prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                            is Kdx03bReadOnlyLoadResult.Loaded,
                    )
                }
                assertTrue("$stage/$mode projection", prototype.projectionEntries().isEmpty())

                val recovery = prototype.recover()
                assertTrue(
                    "$stage/$mode recovery",
                    recovery is Kdx03bRecoveryResult.Aborted ||
                        recovery is Kdx03bRecoveryResult.NoRecovery,
                )
                assertEquals("$stage/$mode recovery source", before, prototype.sourceRevision())
                assertTrue("$stage/$mode recovery projection", prototype.projectionEntries().isEmpty())
                assertNoOwnedArtifacts(prototype)
            }
        }
    }

    @Test
    fun `source write lock cancel and death retain durable new credential`() {
        val modes = listOf(
            Kdx03bFaultMode.LOCK,
            Kdx03bFaultMode.CANCEL,
            Kdx03bFaultMode.PROCESS_DEATH,
        )

        for (mode in modes) {
            val prototype = newPrototype()
            val before = prototype.sourceRevision()
            val historical = prototype.historicalRevisions()
            val request = request(
                marker = "KDX03B_DURABLE_${mode.name}",
                fault = Kdx03bFault(
                    Kdx03bCredentialStage.SOURCE_WRITE,
                    mode,
                    Kdx03bFaultBoundary.AFTER,
                ),
            )

            val attempt = runCatching { prototype.changeCredentials(request) }
            when (mode) {
                Kdx03bFaultMode.LOCK -> {
                    val result = attempt.getOrNull()
                        as Kdx03bCredentialChangeResult.DurableNeedsRecovery
                    assertTrue(result.locked)
                    assertTrue(result.registrationPending)
                    assertTrue(result.projectionPending)
                    assertTrue(result.recoveryRetained)
                    assertTrue(result.candidateRetained)
                }
                Kdx03bFaultMode.CANCEL ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03bInterruptedAfterCommit)
                Kdx03bFaultMode.PROCESS_DEATH ->
                    assertTrue(attempt.exceptionOrNull() is Kdx03bSimulatedProcessDeath)
                Kdx03bFaultMode.FAIL -> error("FAIL is not part of this matrix")
            }

            assertNotEquals(before, prototype.sourceRevision())
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertTrue(prototype.projectionEntries().isEmpty())
            if (mode == Kdx03bFaultMode.LOCK) {
                assertEquals(
                    Kdx03bReadOnlyLoadResult.Locked,
                    prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD)),
                )
            } else {
                assertTrue(
                    prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                        is Kdx03bReadOnlyLoadResult.InvalidCredential,
                )
            }
            assertEquals(historical, prototype.historicalRevisions())
            assertRetainedArtifacts(prototype)
            val durableRevision = prototype.sourceRevision()

            if (mode == Kdx03bFaultMode.LOCK) {
                val rejected = prototype.changeCredentials(request("KDX03B_AFTER_LOCK"))
                assertTrue(rejected is Kdx03bCredentialChangeResult.Locked)
                assertEquals(durableRevision, prototype.sourceRevision())
            }

            val recovery = prototype.recover()
            assertTrue(recovery is Kdx03bRecoveryResult.Durable)
            assertTrue((recovery as Kdx03bRecoveryResult.Durable).registrationUpdated)
            assertTrue(recovery.projectionApplied)
            assertEquals(durableRevision, prototype.sourceRevision())
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertEquals(
                mapOf(request.marker to "KDX03B_REVISION"),
                prototype.projectionEntries(),
            )
            assertEquals(historical, prototype.historicalRevisions())

            val second = prototype.recover()
            assertTrue(second is Kdx03bRecoveryResult.AlreadyApplied)
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertEquals(
                mapOf(request.marker to "KDX03B_REVISION"),
                prototype.projectionEntries(),
            )
            if (mode == Kdx03bFaultMode.LOCK) {
                assertRetainedArtifacts(prototype)
            } else {
                assertNoOwnedArtifacts(prototype)
            }
        }
    }

    @Test
    fun `registration and projection failures retain durable revision and replay idempotently`() {
        for (stage in listOf(
            Kdx03bCredentialStage.REGISTRATION_UPDATE,
            Kdx03bCredentialStage.PROJECTION_FINALIZE,
        )) {
            val prototype = newPrototype()
            val request = request(
                marker = "KDX03B_FINALIZE_${stage.name}",
                fault = Kdx03bFault(stage, Kdx03bFaultMode.FAIL, Kdx03bFaultBoundary.BEFORE),
            )

            val result = prototype.changeCredentials(request)

            assertTrue(result is Kdx03bCredentialChangeResult.DurableNeedsRecovery)
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertTrue(
                prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                    is Kdx03bReadOnlyLoadResult.InvalidCredential,
            )
            assertRetainedArtifacts(prototype)
            val durableRevision = prototype.sourceRevision()

            val recovery = prototype.recover()
            assertTrue(recovery is Kdx03bRecoveryResult.Durable)
            assertEquals(durableRevision, prototype.sourceRevision())
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertEquals(
                mapOf(request.marker to "KDX03B_REVISION"),
                prototype.projectionEntries(),
            )
            assertTrue(prototype.registration().isNotEmpty())

            val second = prototype.recover()
            assertTrue(second is Kdx03bRecoveryResult.AlreadyApplied)
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            assertEquals(
                mapOf(request.marker to "KDX03B_REVISION"),
                prototype.projectionEntries(),
            )
            assertNoOwnedArtifacts(prototype)
        }
    }

    @Test
    fun `registration and projection lock cancel and death preserve durable revision`() {
        for (stage in listOf(
            Kdx03bCredentialStage.REGISTRATION_UPDATE,
            Kdx03bCredentialStage.PROJECTION_FINALIZE,
        )) {
            for (boundary in listOf(
                Kdx03bFaultBoundary.BEFORE,
                Kdx03bFaultBoundary.AFTER,
            )) {
                for (mode in listOf(
                    Kdx03bFaultMode.LOCK,
                    Kdx03bFaultMode.CANCEL,
                    Kdx03bFaultMode.PROCESS_DEATH,
                )) {
                    val prototype = newPrototype()
                    val before = prototype.sourceRevision()
                    val historical = prototype.historicalRevisions()
                    val request = request(
                        marker = "KDX03B_POSTCOMMIT_${stage.name}_${boundary.name}_${mode.name}",
                        fault = Kdx03bFault(stage, mode, boundary),
                    )

                    val attempt = runCatching { prototype.changeCredentials(request) }
                    when (mode) {
                        Kdx03bFaultMode.LOCK -> {
                            val result = attempt.getOrNull()
                            if (
                                stage == Kdx03bCredentialStage.PROJECTION_FINALIZE &&
                                boundary == Kdx03bFaultBoundary.AFTER
                            ) {
                                assertTrue(
                                    "$stage/$boundary/$mode projection is already complete",
                                    result is Kdx03bCredentialChangeResult.Committed,
                                )
                            } else {
                                assertTrue(
                                    "$stage/$boundary/$mode durable",
                                    result is Kdx03bCredentialChangeResult.DurableNeedsRecovery &&
                                        result.locked,
                                )
                            }
                        }
                        Kdx03bFaultMode.CANCEL ->
                            assertTrue(
                                "$stage/$boundary/$mode cancellation",
                                attempt.exceptionOrNull() is Kdx03bInterruptedAfterCommit,
                            )
                        Kdx03bFaultMode.PROCESS_DEATH ->
                            assertTrue(
                                "$stage/$boundary/$mode death",
                                attempt.exceptionOrNull() is Kdx03bSimulatedProcessDeath,
                            )
                        Kdx03bFaultMode.FAIL -> error("FAIL is not part of this matrix")
                    }

                    assertNotEquals("$stage/$boundary/$mode source", before, prototype.sourceRevision())
                    assertEquals(
                        "$stage/$boundary/$mode marker",
                        1,
                        prototype.sourceMarkerCount(request.marker),
                    )
                    assertEquals(
                        "$stage/$boundary/$mode history",
                        historical,
                        prototype.historicalRevisions(),
                    )
                    assertRetainedArtifacts(prototype)

                    val projectionBeforeRecovery = prototype.projectionEntries()
                    val recovery = prototype.recover()
                    val projectionExpected =
                        stage == Kdx03bCredentialStage.PROJECTION_FINALIZE &&
                            boundary == Kdx03bFaultBoundary.AFTER
                    if (projectionExpected) {
                        assertEquals(
                            mapOf(request.marker to "KDX03B_REVISION"),
                            projectionBeforeRecovery,
                        )
                        assertTrue(
                            "$stage/$boundary/$mode recovery",
                            recovery is Kdx03bRecoveryResult.AlreadyApplied,
                        )
                    } else {
                        assertTrue(
                            "$stage/$boundary/$mode pre-recovery projection",
                            projectionBeforeRecovery.isEmpty(),
                        )
                        assertTrue(
                            "$stage/$boundary/$mode recovery",
                            recovery is Kdx03bRecoveryResult.Durable,
                        )
                    }
                    assertEquals(
                        mapOf(request.marker to "KDX03B_REVISION"),
                        prototype.projectionEntries(),
                    )
                    assertEquals(1, prototype.sourceMarkerCount(request.marker))
                    assertEquals(historical, prototype.historicalRevisions())

                    val second = prototype.recover()
                    assertTrue(second is Kdx03bRecoveryResult.AlreadyApplied)
                    assertEquals(1, prototype.sourceMarkerCount(request.marker))
                    assertEquals(
                        mapOf(request.marker to "KDX03B_REVISION"),
                        prototype.projectionEntries(),
                    )
                    if (mode == Kdx03bFaultMode.LOCK) {
                        assertRetainedArtifacts(prototype)
                    } else {
                        assertNoOwnedArtifacts(prototype)
                    }
                }
            }
        }
    }

    @Test
    fun `key file only and combined credential changes reopen with the new composite credential`() {
        val keyFile = Files.readAllBytes(fixture("kdx02/kdx02-keyfile.xml"))
        val replacementKeyFile = Files.readAllBytes(fixture("kdx02/kdx02-wrong-keyfile.xml"))
        val cases = listOf(
            Pair(
                Kdx03bCredentialMaterial.Password(OLD_PASSWORD),
                Kdx03bCredentialMaterial.KeyFileOnly(keyFile),
            ),
            Pair(
                Kdx03bCredentialMaterial.KeyFileOnly(keyFile),
                Kdx03bCredentialMaterial.KeyFileOnly(replacementKeyFile),
            ),
            Pair(
                Kdx03bCredentialMaterial.PasswordAndKeyFile(OLD_PASSWORD, keyFile),
                Kdx03bCredentialMaterial.PasswordAndKeyFile(NEW_PASSWORD, replacementKeyFile),
            ),
        )

        for ((index, pair) in cases.withIndex()) {
            val (oldCredential, newCredential) = pair
            val prototype = newPrototype(
                oldCredential = oldCredential,
                newCredential = newCredential,
                sourceBytes = databaseBytes(oldCredential),
                historicalBytes = databaseBytes(oldCredential),
            )
            val request = request(
                "KDX03B_COMPOSITE_${index}_${newCredential.javaClass.simpleName}",
            )

            assertTrue(prototype.changeCredentials(request) is Kdx03bCredentialChangeResult.Committed)
            assertTrue(
                prototype.readOnlyLoad(newCredential) is Kdx03bReadOnlyLoadResult.Loaded,
            )
            assertTrue(
                prototype.readOnlyLoad(oldCredential) is Kdx03bReadOnlyLoadResult.InvalidCredential,
            )
            assertEquals(1, prototype.sourceMarkerCount(request.marker))
            val historicalWithOld = prototype.readHistoricalCopy(1, oldCredential)
            assertTrue(historicalWithOld is Kdx03bHistoricalCopyResult.Opened)
            assertTrue((historicalWithOld as Kdx03bHistoricalCopyResult.Opened).unchanged)
            val historicalWithNew = prototype.readHistoricalCopy(1, newCredential)
            assertTrue(historicalWithNew is Kdx03bHistoricalCopyResult.Rejected)
            assertTrue((historicalWithNew as Kdx03bHistoricalCopyResult.Rejected).unchanged)
        }
    }

    @Test
    fun `retry does not duplicate source or projection entries`() {
        val prototype = newPrototype()
        val request = request("KDX03B_RETRY")
        assertTrue(prototype.changeCredentials(request) is Kdx03bCredentialChangeResult.Committed)
        val committedRevision = prototype.sourceRevision()

        val sameTransaction = prototype.changeCredentials(request)
        assertTrue(sameTransaction is Kdx03bCredentialChangeResult.AlreadyCommitted)
        assertEquals(committedRevision, prototype.sourceRevision())
        assertEquals(1, prototype.sourceMarkerCount(request.marker))
        assertEquals(
            mapOf(request.marker to "KDX03B_REVISION"),
            prototype.projectionEntries(),
        )

        val recovery = prototype.recover()
        assertTrue(recovery is Kdx03bRecoveryResult.AlreadyApplied)
        assertEquals(1, prototype.sourceMarkerCount(request.marker))
        assertEquals(
            mapOf(request.marker to "KDX03B_REVISION"),
            prototype.projectionEntries(),
        )
        assertNoOwnedArtifacts(prototype)
    }

    @Test
    fun `external revision is conflict and recovery never overwrites it`() {
        val prototype = newPrototype()
        val request = request(
            marker = "KDX03B_CONFLICT_CANDIDATE",
            fault = Kdx03bFault(
                Kdx03bCredentialStage.REGISTRATION_UPDATE,
                Kdx03bFaultMode.PROCESS_DEATH,
                Kdx03bFaultBoundary.AFTER,
            ),
        )
        assertTrue(
            runCatching { prototype.changeCredentials(request) }.exceptionOrNull()
                is Kdx03bSimulatedProcessDeath,
        )
        assertRetainedArtifacts(prototype)

        prototype.simulateExternalSourceRevision("KDX03B_EXTERNAL_CONFLICT")
        val externalRevision = prototype.sourceRevision()
        val recovery = prototype.recover()
        assertTrue(recovery is Kdx03bRecoveryResult.Conflict)
        assertEquals(externalRevision, prototype.sourceRevision())
        assertTrue(prototype.projectionEntries().isEmpty())
        assertRetainedArtifacts(prototype)
        assertTrue(
            prototype.storageSnapshot(listOf(request.marker, "KDX03B_EXTERNAL_CONFLICT"))
                .none { it.plaintextMarkers.isNotEmpty() },
        )

        val second = prototype.recover()
        assertTrue(second is Kdx03bRecoveryResult.Conflict)
        assertEquals(externalRevision, prototype.sourceRevision())
    }

    @Test
    fun `read only load and historical copy probes have no write side effects`() {
        val prototype = newPrototype()
        val before = prototype.sourceRevision()
        val historical = prototype.historicalRevisions()

        assertTrue(
            prototype.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                is Kdx03bReadOnlyLoadResult.Loaded,
        )
        assertEquals(before, prototype.sourceRevision())
        assertEquals(historical, prototype.historicalRevisions())

        val oldCopy = prototype.readHistoricalCopy(1, Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
        assertTrue(oldCopy is Kdx03bHistoricalCopyResult.Opened)
        assertTrue((oldCopy as Kdx03bHistoricalCopyResult.Opened).unchanged)
        assertEquals(historical, prototype.historicalRevisions())

        val request = request("KDX03B_HISTORICAL_BOUNDARY")
        assertTrue(prototype.changeCredentials(request) is Kdx03bCredentialChangeResult.Committed)
        assertEquals(historical, prototype.historicalRevisions())

        val oldCopyAfter = prototype.readHistoricalCopy(
            1,
            Kdx03bCredentialMaterial.Password(OLD_PASSWORD),
        )
        assertTrue(oldCopyAfter is Kdx03bHistoricalCopyResult.Opened)
        assertTrue((oldCopyAfter as Kdx03bHistoricalCopyResult.Opened).unchanged)
        val newCredentialOnOldCopy = prototype.readHistoricalCopy(
            1,
            Kdx03bCredentialMaterial.Password(NEW_PASSWORD),
        )
        assertTrue(newCredentialOnOldCopy is Kdx03bHistoricalCopyResult.Rejected)
        assertTrue((newCredentialOnOldCopy as Kdx03bHistoricalCopyResult.Rejected).unchanged)
        assertEquals(historical, prototype.historicalRevisions())
    }

    @Test
    fun `explicit transaction recovery is permissioned locked and separate from replay`() {
        val root = temporaryFolder.newFolder("restore").toPath()
        val first = Kdx03bCredentialChangePrototype(root)
        first.initializeFromFixture(fixtureBytes(), listOf(fixtureBytes()))
        val before = first.sourceRevision()
        val historical = first.historicalRevisions()
        val request = request(
            marker = "KDX03B_EXPLICIT_RESTORE",
            fault = Kdx03bFault(
                Kdx03bCredentialStage.SOURCE_WRITE,
                Kdx03bFaultMode.PROCESS_DEATH,
                Kdx03bFaultBoundary.AFTER,
            ),
        )
        assertTrue(
            runCatching { first.changeCredentials(request) }.exceptionOrNull()
                is Kdx03bSimulatedProcessDeath,
        )
        val durableRevision = first.sourceRevision()
        assertNotEquals(before, durableRevision)
        assertTrue(
            first.restoreTransactionRecovery(request.transactionId, authorized = false)
                is Kdx03bRestoreResult.PermissionDenied,
        )
        assertEquals(durableRevision, first.sourceRevision())

        first.lock()
        assertTrue(
            first.restoreTransactionRecovery(request.transactionId, authorized = true)
                is Kdx03bRestoreResult.Locked,
        )
        assertEquals(durableRevision, first.sourceRevision())

        val second = Kdx03bCredentialChangePrototype(root)
        val restored = second.restoreTransactionRecovery(
            request.transactionId,
            authorized = true,
        )
        assertTrue(restored is Kdx03bRestoreResult.Restored)
        assertEquals(before, second.sourceRevision())
        assertEquals(historical, second.historicalRevisions())
        assertTrue(second.projectionEntries().isEmpty())
        assertTrue(
            second.readOnlyLoad(Kdx03bCredentialMaterial.Password(OLD_PASSWORD))
                is Kdx03bReadOnlyLoadResult.Loaded,
        )
        assertTrue(
            second.readOnlyLoad(Kdx03bCredentialMaterial.Password(NEW_PASSWORD))
                is Kdx03bReadOnlyLoadResult.InvalidCredential,
        )
    }

    @Test
    fun `read only requests are rejected without touching source`() {
        val prototype = newPrototype()
        val before = prototype.sourceRevision()
        val result = prototype.changeCredentials(
            request("KDX03B_READ_ONLY").copy(readOnly = true),
        )
        assertTrue(result is Kdx03bCredentialChangeResult.ReadOnlyRejected)
        assertEquals(before, prototype.sourceRevision())
        assertNoOwnedArtifacts(prototype)
    }

    @Test
    fun `storage probe detects a decoy and only projection contains the marker`() {
        val prototype = newPrototype()
        val request = request("KDX03B_STORAGE_PROBE")
        assertTrue(prototype.changeCredentials(request) is Kdx03bCredentialChangeResult.Committed)
        Files.write(
            prototype.rootForTest().resolve("decoy.txt"),
            "KDX03B_DECOY_ONLY".toByteArray(Charsets.UTF_8),
        )

        val snapshot = prototype.storageSnapshot(
            listOf(request.marker, "KDX03B_DECOY_ONLY"),
        )
        assertTrue(
            snapshot.firstOrNull { it.relativePath == "decoy.txt" }
                ?.plaintextMarkers
                ?.contains("KDX03B_DECOY_ONLY") == true,
        )
        assertEquals(
            listOf("projection.properties"),
            snapshot.filter { it.plaintextMarkers.contains(request.marker) }
                .map { it.relativePath },
        )
        assertTrue(
            snapshot.none {
                it.relativePath.startsWith("candidates/") ||
                    it.relativePath.startsWith("recovery/") ||
                    it.relativePath.endsWith(".tmp")
            },
        )
    }

    private fun newPrototype(
        oldCredential: Kdx03bCredentialMaterial = Kdx03bCredentialMaterial.Password(OLD_PASSWORD),
        newCredential: Kdx03bCredentialMaterial = Kdx03bCredentialMaterial.Password(NEW_PASSWORD),
        sourceBytes: ByteArray = fixtureBytes(),
        historicalBytes: ByteArray = fixtureBytes(),
    ): Kdx03bCredentialChangePrototype {
        val root = temporaryFolder.newFolder(UUID.randomUUID().toString()).toPath()
        return Kdx03bCredentialChangePrototype(
            rootDir = root,
            oldCredential = oldCredential,
            newCredential = newCredential,
        ).also { prototype ->
            prototype.initializeFromFixture(
                bytes = sourceBytes,
                historicalCopies = listOf(historicalBytes),
            )
        }
    }

    private fun databaseBytes(credential: Kdx03bCredentialMaterial): ByteArray {
        val base = app.keemobile.kotpass.database.KeePassDatabase.Ver4x.create(
            rootName = "KDX03B Root",
            meta = app.keemobile.kotpass.models.Meta(name = "KDX03B composite fixture"),
            credentials = credential.toCredentials(),
        )
        return java.io.ByteArrayOutputStream().use { output ->
            base.encode(
                output,
                contentParser = takagi.ru.monica.utils.KeePassCodecSupport.contentParser,
                cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
            )
            output.toByteArray()
        }
    }

    private fun fixtureBytes(): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("kdx02/password.kdbx"))
            .use { it.readBytes() }

    private fun fixture(path: String): Path =
        Path.of(
            requireNotNull(javaClass.classLoader?.getResource(path)?.toURI()),
        )

    private fun request(
        marker: String,
        fault: Kdx03bFault? = null,
    ): Kdx03bCredentialChangeRequest = Kdx03bCredentialChangeRequest(
        transactionId = UUID.randomUUID().toString(),
        marker = marker,
        fault = fault,
    )

    private fun assertNoOwnedArtifacts(prototype: Kdx03bCredentialChangePrototype) {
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

    private fun assertRetainedArtifacts(prototype: Kdx03bCredentialChangePrototype) {
        val files = prototype.storageSnapshot(emptyList()).map { it.relativePath }
        assertTrue("expected candidate artifact, found $files", files.any { it.startsWith("candidates/") })
        assertTrue("expected recovery artifact, found $files", files.any { it.startsWith("recovery/") })
    }

    private fun assertMarkerOnlyInProjection(
        prototype: Kdx03bCredentialChangePrototype,
        marker: String,
    ) {
        assertEquals(
            listOf("projection.properties"),
            prototype.storageSnapshot(listOf(marker))
                .filter { it.plaintextMarkers.contains(marker) }
                .map { it.relativePath },
        )
    }

    private companion object {
        const val OLD_PASSWORD = "kdx02-password-fixture"
        const val NEW_PASSWORD = "{{SECRET_kdx03b_new}}"
    }
}
