package takagi.ru.monica.keepass.kdx16

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.keepass.KdbxCredentialBoundary
import takagi.ru.monica.keepass.KdbxCredentialChangeResult
import takagi.ru.monica.keepass.KdbxCredentialFaultMode
import takagi.ru.monica.keepass.KdbxCredentialFaultPlan
import takagi.ru.monica.keepass.KdbxCredentialMaterial
import takagi.ru.monica.keepass.KdbxCredentialRecoveryDisposition
import takagi.ru.monica.keepass.KdbxCredentialStage
import takagi.ru.monica.keepass.KdbxProcessTerminationSignal
import takagi.ru.monica.keepass.KeePassDatabaseCredentialEditor
import takagi.ru.monica.keepass.KeePassKeyFileChangeMode
import takagi.ru.monica.keepass.KeePassWriteCommitState
import takagi.ru.monica.keepass.WriteRecoveryDescriptor
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

@RunWith(RobolectricTestRunner::class)
class Kdx16CredentialChangeProtocolTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val oldPassword = Kdx05aFixture.PASSWORD
    private val newPassword = "kdx16b-new-passphrase"

    @Test
    fun `password change commits new credential and keeps historical copies on old credential`() =
        runBlocking {
            val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
            val historical = harness.seedHistorical(harness.sourceBytes())
            val historicalDigest = sha256(historical)
            val baseTitles = harness.entryTitles()
            val newMaterial = passwordMaterial(newPassword)

            val result = harness.change(harness.request(newMaterial))

            val success = result as KdbxCredentialChangeResult.Success
            assertEquals(harness.revision(), success.revision)
            assertTrue(harness.opensWith(newMaterial))
            assertFalse(harness.opensWith(passwordMaterial(oldPassword)))
            assertEquals(baseTitles, harness.entryTitlesWith(newMaterial))
            assertFalse(success.boundary.internalKeyFileCopyCreated)
            assertFalse(success.boundary.fallbackOpenMaterialPersisted)
            assertTrue(success.boundary.historicalCopiesOpenWithOldCredential)

            assertEquals(1, harness.replaceCalls)
            assertEquals(1, harness.finalizeCalls)
            assertEquals(true, harness.finalizedPasswordPresent)
            assertNotNull(harness.record("tx-kdx16b"))
            assertTrue(
                harness.record("tx-kdx16b")?.descriptor is WriteRecoveryDescriptor.CredentialChange
            )

            assertEquals(historicalDigest, sha256(historical))
            assertTrue(harness.opensFileWith(historical, passwordMaterial(oldPassword)))
            assertFalse(harness.opensFileWith(historical, newMaterial))
            assertTrue(harness.fallbackDir.listFiles().isNullOrEmpty())
            assertTrue(harness.danglingCandidates("tx-kdx16b").isEmpty())
        }

    @Test
    fun `password changes to key file only`() = runBlocking {
        val otherKey = keyFile("kdx02-wrong-keyfile.xml")
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val newMaterial = keyMaterial(otherKey)

        val result = harness.change(
            harness.request(
                newMaterial = newMaterial,
                keyFileMode = KeePassKeyFileChangeMode.REPLACE,
                replacementKeyFileUri = "content://kdx16b/new-key.xml",
                replacementKeyFileName = "new-key.xml",
                replacementKeyFileFingerprint = "kdx16b-new-key-fingerprint",
            )
        )

        assertTrue("result=$result", result is KdbxCredentialChangeResult.Success)
        assertTrue(harness.opensWith(keyMaterial(otherKey)))
        assertFalse(harness.opensWith(passwordMaterial(oldPassword)))
        assertEquals(false, harness.finalizedPasswordPresent)
        assertEquals(KeePassKeyFileChangeMode.REPLACE, harness.finalizedKeyFileMode)
    }

    @Test
    fun `key file only changes to a different key file`() = runBlocking {
        val oldKey = keyFile("kdx02-keyfile.xml")
        val newKey = keyFile("kdx02-wrong-keyfile.xml")
        val source = KeePass16Sources.withKeyFile(oldKey)
        val harness = harnessFor(source, keyMaterial(oldKey))
        val newMaterial = keyMaterial(newKey)

        val result = harness.change(
            harness.request(
                newMaterial = newMaterial,
                keyFileMode = KeePassKeyFileChangeMode.REPLACE,
                replacementKeyFileUri = "content://kdx16b/other-key.xml",
                replacementKeyFileName = "other-key.xml",
                replacementKeyFileFingerprint = "kdx16b-other-key-fingerprint",
            )
        )

        assertTrue("result=$result", result is KdbxCredentialChangeResult.Success)
        assertTrue(harness.opensWith(keyMaterial(newKey)))
        assertFalse(harness.opensWith(keyMaterial(oldKey)))
    }

    @Test
    fun `password and key file changes to a new composite credential`() = runBlocking {
        val oldKey = keyFile("kdx02-keyfile.xml")
        val newKey = keyFile("kdx02-wrong-keyfile.xml")
        val source = KeePass16Sources.withComposite(oldPassword, oldKey)
        val harness = harnessFor(source, compositeMaterial(oldPassword, oldKey))
        val newMaterial = compositeMaterial(newPassword, newKey)

        val result = harness.change(
            harness.request(
                newMaterial = newMaterial,
                keyFileMode = KeePassKeyFileChangeMode.REPLACE,
                replacementKeyFileUri = "content://kdx16b/composite-key.xml",
                replacementKeyFileName = "composite-key.xml",
                replacementKeyFileFingerprint = "kdx16b-composite-key-fingerprint",
            )
        )

        assertTrue("result=$result", result is KdbxCredentialChangeResult.Success)
        assertTrue(harness.opensWith(compositeMaterial(newPassword, newKey)))
        assertFalse(harness.opensWith(compositeMaterial(oldPassword, oldKey)))
        assertFalse(harness.opensWith(passwordMaterial(newPassword)))
    }

    @Test
    fun `external revision mismatch is blocked and the external source is preserved`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val expected = harness.revision()
        val external = Kdx05aFixture.otherBytes()
        harness.writeExternalSource(external)

        val result = harness.change(
            harness.request(passwordMaterial(newPassword), expectedRevision = expected)
        )

        assertTrue(result is KdbxCredentialChangeResult.ConcurrentConflict)
        assertArrayEquals(external, harness.sourceBytes())
        assertEquals(0, harness.replaceCalls)
        assertNull(harness.record("tx-kdx16b"))
    }

    @Test
    fun `revision changed between prepare and replace is blocked`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val external = Kdx05aFixture.otherBytes()
        val externalAfterPrepare = takagi.ru.monica.keepass.KdbxCredentialFaultInjector { stage, boundary ->
            if (stage == KdbxCredentialStage.PREPARE &&
                boundary == KdbxCredentialBoundary.AFTER
            ) {
                harness.writeExternalSource(external)
            }
        }

        val result = harness.change(harness.request(passwordMaterial(newPassword)), externalAfterPrepare)

        assertTrue(result is KdbxCredentialChangeResult.ConcurrentConflict)
        assertArrayEquals(external, harness.sourceBytes())
        assertEquals(0, harness.replaceCalls)
    }

    @Test
    fun `read only source is rejected without writing`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val before = harness.sourceBytes()

        val result = harness.change(harness.request(passwordMaterial(newPassword), readOnly = true))

        assertTrue(result is KdbxCredentialChangeResult.ReadOnlyRejected)
        assertArrayEquals(before, harness.sourceBytes())
        assertEquals(0, harness.replaceCalls)
    }

    @Test
    fun `locked session aborts at prepare`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val before = harness.sourceBytes()

        val result = harness.change(harness.request(passwordMaterial(newPassword)), locked = true)

        val locked = result as KdbxCredentialChangeResult.Locked
        assertEquals(KdbxCredentialStage.PREPARE, locked.stage)
        assertArrayEquals(before, harness.sourceBytes())
    }

    @Test
    fun `post-commit verification failure is durable and never success`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        harness.failVerifyDurable = true
        val newMaterial = passwordMaterial(newPassword)

        val result = harness.change(harness.request(newMaterial))

        assertTrue(result is KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded)
        assertTrue(harness.opensWith(newMaterial))
        assertFalse(harness.opensWith(passwordMaterial(oldPassword)))
        assertEquals(1, harness.replaceCalls)
        assertEquals(0, harness.finalizeCalls)
    }

    @Test
    fun `registration finalization failure is durable and never success`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        harness.failFinalize = true
        val newMaterial = passwordMaterial(newPassword)

        val result = harness.change(harness.request(newMaterial))

        assertTrue(result is KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded)
        assertTrue(harness.opensWith(newMaterial))
        assertEquals(1, harness.replaceCalls)
        assertEquals(1, harness.finalizeCalls)
    }

    @Test
    fun `fault matrix classifies aborted durable and never claims room-only success`() = runBlocking {
        val cases = buildList {
            val stages = listOf(
                StageCase(KdbxCredentialStage.PREPARE, KdbxCredentialBoundary.BEFORE, Expected.ABORTED),
                StageCase(KdbxCredentialStage.CANDIDATE_CREATE, KdbxCredentialBoundary.BEFORE, Expected.ABORTED),
                StageCase(KdbxCredentialStage.CANDIDATE_VERIFY, KdbxCredentialBoundary.BEFORE, Expected.ABORTED),
                StageCase(KdbxCredentialStage.INTENT, KdbxCredentialBoundary.AFTER, Expected.ABORTED),
                StageCase(KdbxCredentialStage.REPLACE, KdbxCredentialBoundary.AFTER, Expected.DURABLE),
                StageCase(KdbxCredentialStage.PROJECTION, KdbxCredentialBoundary.BEFORE, Expected.DURABLE),
            )
            stages.forEach { stageCase ->
                KdbxCredentialFaultMode.entries.forEach { mode ->
                    add(FaultCase(stageCase, mode))
                }
            }
        }

        for (case in cases) {
            val context = "${case.stageCase.stage}/${case.mode}/${case.stageCase.boundary}"
            val oldMaterial = passwordMaterial(oldPassword)
            val newMaterial = passwordMaterial(newPassword)
            val harness = harnessFor(passwordSource(oldPassword), oldMaterial)
            val historical = harness.seedHistorical(harness.sourceBytes())
            val historicalDigest = sha256(historical)
            val baseTitles = harness.entryTitles()

            val request = harness.request(newMaterial, transactionId = "tx-${case.stageCase.stage}-${case.mode}")
            val fault = KdbxCredentialFaultPlan(
                stage = case.stageCase.stage,
                mode = case.mode,
                boundary = case.stageCase.boundary,
            )
            val thrown = runCatching {
                harness.change(request, fault)
            }.exceptionOrNull()

            when (case.mode) {
                KdbxCredentialFaultMode.CANCEL -> {
                    if (case.stageCase.expected == Expected.ABORTED) {
                        assertTrue("$context must cancel", thrown is CancellationException)
                    } else {
                        // After the commit point, cancellation must not undo the
                        // durable revision; it is classified as durable recovery.
                        assertTrue(
                            "$context post-commit cancel must be durable",
                            harness.outcome(request.transactionId) is
                                KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded,
                        )
                    }
                }
                KdbxCredentialFaultMode.PROCESS_DEATH ->
                    assertTrue("$context must terminate", thrown is KdbxProcessTerminationSignal)
                KdbxCredentialFaultMode.LOCK,
                KdbxCredentialFaultMode.FAIL ->
                    assertNull("$context must classify without throwing", thrown)
            }

            val recorded = harness.outcome(request.transactionId)
            assertNotNull("$context must record an outcome", recorded)
            assertNotEquals(
                "$context must not report success",
                true,
                recorded is KdbxCredentialChangeResult.Success,
            )

            when (case.stageCase.expected) {
                Expected.ABORTED -> {
                    assertTrue("$context source must keep the old credential", harness.opensWith(oldMaterial))
                    assertFalse("$context new credential must not open", harness.opensWith(newMaterial))
                    assertEquals("$context entries must be unchanged", baseTitles, harness.entryTitles())
                    assertEquals("$context must not replace the source", 0, harness.replaceCalls)
                }
                Expected.DURABLE -> {
                    assertTrue("$context source must use the new credential", harness.opensWith(newMaterial))
                    assertFalse("$context old credential must be rejected", harness.opensWith(oldMaterial))
                    assertEquals(
                        "$context entries must be unchanged after durable commit",
                        baseTitles,
                        harness.entryTitlesWith(newMaterial),
                    )
                    assertEquals("$context must replace exactly once", 1, harness.replaceCalls)
                }
            }

            val titles = if (case.stageCase.expected == Expected.ABORTED) {
                harness.entryTitles()
            } else {
                harness.entryTitlesWith(newMaterial)
            }
            assertEquals("$context must not duplicate entries", titles.size, titles.distinct().size)

            assertEquals("$context historical digest must not change", historicalDigest, sha256(historical))
            assertTrue(
                "$context historical copy must still open with the old credential",
                harness.opensFileWith(historical, passwordMaterial(oldPassword)),
            )
            assertFalse(
                "$context historical copy must not open with the new credential",
                harness.opensFileWith(historical, newMaterial),
            )

            val report = harness.recover()
            if (case.stageCase.expected == Expected.DURABLE) {
                assertTrue(
                    "$context recovery must classify durable",
                    report.notices.any {
                        it.disposition == KdbxCredentialRecoveryDisposition.DURABLE
                    },
                )
                assertTrue(
                    "$context recovery requires new credential re-entry",
                    report.requiresNewCredentialReentry,
                )
                assertEquals("$context must not rewrite the source during recovery", 1, harness.replaceCalls)
            } else {
                assertTrue(
                    "$context recovery must not report durable",
                    report.notices.none {
                        it.disposition == KdbxCredentialRecoveryDisposition.DURABLE
                    },
                )
            }
            assertTrue(
                "$context recovery must retain historical copies",
                report.historicalCopiesRetained,
            )
            assertTrue(
                "$context must not leave candidate artifacts",
                harness.danglingCandidates(request.transactionId).isEmpty(),
            )
            assertTrue(
                "$context must not create fallback open material",
                harness.fallbackDir.listFiles().isNullOrEmpty(),
            )
        }
    }

    @Test
    fun `aborted transaction orphan candidate is removed by recovery`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val request = harness.request(
            passwordMaterial(newPassword),
            transactionId = "tx-kdx16b-orphan",
        )
        val fault = KdbxCredentialFaultPlan(
            stage = KdbxCredentialStage.INTENT,
            mode = KdbxCredentialFaultMode.PROCESS_DEATH,
            boundary = KdbxCredentialBoundary.AFTER,
        )
        runCatching { harness.change(request, fault) }
        val record = harness.record(request.transactionId)
        assertNotNull(record)
        assertEquals(KeePassWriteCommitState.INTENT, record!!.commitState)

        val orphan = harness.createOrphanCandidate(request.transactionId)
        assertTrue(orphan.isFile)

        val report = harness.recover()

        assertEquals(
            KdbxCredentialRecoveryDisposition.ABORTED,
            report.notices.single().disposition,
        )
        assertFalse("orphan candidate must be removed", orphan.exists())
        assertTrue("source must stay on the old revision", harness.opensWith(passwordMaterial(oldPassword)))
        assertTrue(harness.fallbackDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `post-commit external change is a recovery conflict and is never overwritten`() = runBlocking {
        val harness = harnessFor(passwordSource(oldPassword), passwordMaterial(oldPassword))
        val historical = harness.seedHistorical(harness.sourceBytes())
        val historicalDigest = sha256(historical)
        val request = harness.request(
            passwordMaterial(newPassword),
            transactionId = "tx-kdx16b-conflict",
        )
        val fault = KdbxCredentialFaultPlan(
            stage = KdbxCredentialStage.REPLACE,
            mode = KdbxCredentialFaultMode.FAIL,
            boundary = KdbxCredentialBoundary.AFTER,
        )

        val result = harness.change(request, fault)
        assertTrue(result is KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded)

        val external = Kdx05aFixture.otherBytes()
        harness.writeExternalSource(external)
        val revisionBeforeRecovery = harness.revision()
        val replayBefore = harness.projectionReplayCalls()
        val retainedCandidate = harness.createOrphanCandidate(request.transactionId)
        val report = harness.recover()

        assertEquals(1, report.notices.size)
        assertEquals(
            KdbxCredentialRecoveryDisposition.CONFLICT,
            report.notices.single().disposition,
        )
        assertTrue(report.hasConflict)
        assertArrayEquals(external, harness.sourceBytes())
        assertEquals(revisionBeforeRecovery, harness.revision())
        assertEquals(replayBefore, harness.projectionReplayCalls())
        assertTrue("conflict must retain candidate material", retainedCandidate.exists())
        assertEquals(historicalDigest, sha256(historical))
        assertTrue(harness.opensFileWith(historical, passwordMaterial(oldPassword)))
    }

    private fun harnessFor(
        sourceBytes: ByteArray,
        baseMaterial: KdbxCredentialMaterial,
    ): Kdx16CredentialHarness = Kdx16CredentialHarness(
        root = temporaryFolder.newFolder(),
        sourceBytes = sourceBytes,
        baseMaterial = baseMaterial,
    )

    private fun passwordSource(password: String): ByteArray = KeePass16Sources.withPassword(password)

    private fun passwordMaterial(password: String): KdbxCredentialMaterial =
        KdbxCredentialMaterial.of(password, null)

    private fun keyMaterial(bytes: ByteArray): KdbxCredentialMaterial =
        KdbxCredentialMaterial.of("", bytes)

    private fun compositeMaterial(password: String, bytes: ByteArray): KdbxCredentialMaterial =
        KdbxCredentialMaterial.of(password, bytes)

    private fun keyFile(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("kdx02/$name")!!.use { it.readBytes() }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private enum class Expected { ABORTED, DURABLE }

    private data class StageCase(
        val stage: KdbxCredentialStage,
        val boundary: KdbxCredentialBoundary,
        val expected: Expected,
    )

    private data class FaultCase(
        val stageCase: StageCase,
        val mode: KdbxCredentialFaultMode,
    )
}

internal object KeePass16Sources {
    private val passwordCredentials = Credentials.from(EncryptedValue.fromString(Kdx05aFixture.PASSWORD))

    fun withPassword(password: String): ByteArray {
        val base = Kdx16CredentialHarness.decode(Kdx05aFixture.activeBytes(), passwordCredentials)
        return reencode(base, Credentials.from(EncryptedValue.fromString(password)))
    }

    fun withKeyFile(keyFileBytes: ByteArray): ByteArray {
        val base = Kdx16CredentialHarness.decode(Kdx05aFixture.activeBytes(), passwordCredentials)
        return reencode(base, Credentials.from(keyFileBytes))
    }

    fun withComposite(password: String, keyFileBytes: ByteArray): ByteArray {
        val base = Kdx16CredentialHarness.decode(Kdx05aFixture.activeBytes(), passwordCredentials)
        return reencode(
            base,
            Credentials.from(EncryptedValue.fromString(password), keyFileBytes),
        )
    }

    private fun reencode(base: KeePassDatabase, credentials: Credentials): ByteArray =
        Kdx16CredentialHarness.encode(
            KeePassDatabaseCredentialEditor.replace(base, credentials),
        )
}
