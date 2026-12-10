package takagi.ru.monica.keepass.kdx03a

import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.TimeData
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-03-A real-process verification on an Android device.
 *
 * The test process owns KDBX encoding/decoding. The test-only provider runs in
 * a separate process and owns the file protocol. A PROCESS_DEATH fault calls
 * android.os.Process.killProcess on the provider's own PID, so Binder death and
 * provider restart are real; the test then observes only durable files.
 */
@RunWith(AndroidJUnit4::class)
class Kdx03aCommitDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val providerUri = Uri.parse("content://takagi.ru.monica.test.kdx03a.commit")

    @Test
    fun successfulCommitPersistsSourceAndProjectionOnDevice() {
        val reset = reset()
        val request = request("KDX03A_DEVICE_COMMIT_OK")

        val result = commit(request)

        assertEquals("committed", result.getString("outcome"))
        val status = status()
        assertNotEquals(reset.getString("sourceRevision"), status.getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(status, request.marker))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(status))
        assertNoOwnedArtifacts(status)
    }

    @Test
    fun realProcessDeathBeforeSourcePersistLeavesSourceUnchanged() {
        val reset = reset()
        val before = requireNotNull(reset.getString("sourceRevision"))
        val request = request("KDX03A_DEVICE_DEATH_BEFORE_PERSIST")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_PERSIST", "BEFORE")
        val afterPid = awaitRestartedPid(beforePid)
        assertNotEquals(beforePid, afterPid)

        val recovery = recover()
        assertEquals("aborted", recovery.getString("outcome"))
        val status = status()
        assertEquals(before, status.getString("sourceRevision"))
        assertEquals(0, sourceMarkerCount(status, request.marker))
        assertTrue(projection(status).isEmpty())
        assertNoOwnedArtifacts(status)
    }

    @Test
    fun realProcessDeathAtEveryPreCommitStageAbortsWithoutContent() {
        val stages = listOf(
            "PREPARE",
            "CANDIDATE_CREATE",
            "CANDIDATE_VERIFY",
            "INTENT",
        )
        for (stage in stages) {
            val reset = reset()
            val before = requireNotNull(reset.getString("sourceRevision"))
            val request = request("KDX03A_DEVICE_DEATH_$stage")
            val beforePid = hello().getInt("providerPid")

            expectProcessDeath(request, stage, "AFTER")
            assertNotEquals(
                "$stage provider pid",
                beforePid,
                awaitRestartedPid(beforePid),
            )

            val recovery = recover()
            assertEquals("$stage recovery", "aborted", recovery.getString("outcome"))
            val status = status()
            assertEquals("$stage source revision", before, status.getString("sourceRevision"))
            assertEquals("$stage marker count", 0, sourceMarkerCount(status, request.marker))
            assertTrue("$stage projection", projection(status).isEmpty())
            assertNoOwnedArtifacts(status)
        }
    }

    @Test
    fun realProcessDeathAfterSourcePersistRetainsDurableRevision() {
        reset()
        val request = request("KDX03A_DEVICE_DEATH_AFTER_PERSIST")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_PERSIST", "AFTER")
        val afterPid = awaitRestartedPid(beforePid)
        assertNotEquals(beforePid, afterPid)

        val afterDeath = status()
        assertEquals(1, sourceMarkerCount(afterDeath, request.marker))
        assertTrue(projection(afterDeath).isEmpty())
        assertRetainedArtifacts(afterDeath)
        val durableRevision = requireNotNull(afterDeath.getString("sourceRevision"))

        val recovery = recover()
        assertEquals("durable", recovery.getString("outcome"))
        val afterRecovery = status()
        assertEquals(durableRevision, afterRecovery.getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(afterRecovery, request.marker))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(afterRecovery))
        assertNoOwnedArtifacts(afterRecovery)

        assertEquals("already_applied", recover().getString("outcome"))
        assertEquals(1, sourceMarkerCount(status(), request.marker))
    }

    @Test
    fun realProcessDeathBeforeProjectionReplaysWithoutRewritingSource() {
        reset()
        val request = request("KDX03A_DEVICE_DEATH_BEFORE_PROJECTION")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "PROJECTION", "BEFORE")
        val afterPid = awaitRestartedPid(beforePid)
        assertNotEquals(beforePid, afterPid)

        val afterDeath = status()
        assertEquals(1, sourceMarkerCount(afterDeath, request.marker))
        assertTrue(projection(afterDeath).isEmpty())
        assertRetainedArtifacts(afterDeath)
        val durableRevision = requireNotNull(afterDeath.getString("sourceRevision"))

        val recovery = recover()
        assertEquals("durable", recovery.getString("outcome"))
        val afterRecovery = status()
        assertEquals(durableRevision, afterRecovery.getString("sourceRevision"))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(afterRecovery))
        assertEquals(1, sourceMarkerCount(afterRecovery, request.marker))
    }

    @Test
    fun realProcessDeathAfterProjectionIsAlreadyApplied() {
        reset()
        val request = request("KDX03A_DEVICE_DEATH_AFTER_PROJECTION")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "PROJECTION", "AFTER")
        val afterPid = awaitRestartedPid(beforePid)
        assertNotEquals(beforePid, afterPid)

        val afterDeath = status()
        assertEquals(1, sourceMarkerCount(afterDeath, request.marker))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(afterDeath))

        val recovery = recover()
        assertEquals("already_applied", recovery.getString("outcome"))
        val afterRecovery = status()
        assertEquals(1, sourceMarkerCount(afterRecovery, request.marker))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(afterRecovery))
    }

    @Test
    fun retryAfterRealProcessDeathDoesNotDuplicateContent() {
        reset()
        val request = request("KDX03A_DEVICE_RETRY")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_PERSIST", "AFTER")
        awaitRestartedPid(beforePid)
        assertEquals("durable", recover().getString("outcome"))
        val revision = status().getString("sourceRevision")

        val retry = commit(request)
        assertEquals("already_committed", retry.getString("outcome"))
        val status = status()
        assertEquals(revision, status.getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(status, request.marker))
        assertEquals(mapOf(request.entryUuid to request.marker), projection(status))
    }

    @Test
    fun externalRevisionConflictIsClassifiedAndNotOverwritten() {
        reset()
        val request = request("KDX03A_DEVICE_CONFLICT_CANDIDATE")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "INTENT", "AFTER")
        awaitRestartedPid(beforePid)
        assertRetainedArtifacts(status())

        val externalMarker = "KDX03A_DEVICE_EXTERNAL_CONFLICT"
        val external = candidateBytes(
            UUID.nameUUIDFromBytes("kdx03a-device-external:$externalMarker".toByteArray())
                .toString(),
            externalMarker,
        )
        val replaced = call(
            "replace-source-external",
            Bundle().apply {
                putByteArray("sourceBytes", external)
                putString("expectedRevision", status().getString("sourceRevision"))
            },
        )
        assertTrue("external source replacement failed", replaced.getBoolean("ok"))
        val externalRevision = requireNotNull(replaced.getString("revision"))

        val recovery = recover()
        assertEquals("conflict", recovery.getString("outcome"))
        assertTrue(recovery.getBoolean("retained"))
        val afterConflict = status()
        assertEquals(externalRevision, afterConflict.getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(afterConflict, externalMarker))
        assertEquals(0, sourceMarkerCount(afterConflict, request.marker))
        assertTrue(projection(afterConflict).isEmpty())
        assertRetainedArtifacts(afterConflict)

        assertEquals("conflict", recover().getString("outcome"))
        assertEquals(externalRevision, status().getString("sourceRevision"))
    }

    @Test
    fun explicitSourceRestoreRequiresAuthorizationAndRejectsWhileLocked() {
        val reset = reset()
        val before = requireNotNull(reset.getString("sourceRevision"))
        val request = request("KDX03A_DEVICE_EXPLICIT_RESTORE")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_PERSIST", "AFTER")
        awaitRestartedPid(beforePid)
        val durableRevision = requireNotNull(status().getString("sourceRevision"))
        assertNotEquals(before, durableRevision)

        val denied = call(
            "restore",
            Bundle().apply {
                putString("transactionId", request.transactionId)
                putBoolean("authorized", false)
            },
        )
        assertEquals("permission_denied", denied.getString("failure"))
        assertEquals(durableRevision, status().getString("sourceRevision"))

        call("lock", Bundle())
        val lockedRestore = call(
            "restore",
            Bundle().apply {
                putString("transactionId", request.transactionId)
                putBoolean("authorized", true)
            },
        )
        assertEquals("locked", lockedRestore.getString("failure"))
        assertEquals(durableRevision, status().getString("sourceRevision"))

        reset()
        val restorable = request("KDX03A_DEVICE_EXPLICIT_RESTORE_OK")
        val restorableBaseline = requireNotNull(status().getString("sourceRevision"))
        val pid = hello().getInt("providerPid")
        expectProcessDeath(restorable, "SOURCE_PERSIST", "AFTER")
        awaitRestartedPid(pid)
        assertNotEquals(restorableBaseline, status().getString("sourceRevision"))

        val restored = call(
            "restore",
            Bundle().apply {
                putString("transactionId", restorable.transactionId)
                putBoolean("authorized", true)
            },
        )
        assertEquals("restored", restored.getString("outcome"))
        val afterRestore = status()
        assertEquals(restorableBaseline, afterRestore.getString("sourceRevision"))
        assertEquals(0, sourceMarkerCount(afterRestore, restorable.marker))
        assertTrue(projection(afterRestore).isEmpty())
    }

    @Test
    fun lockRejectsNewCommitButPreservesDurableRevisionAndRecoveryMaterial() {
        reset()
        val request = request("KDX03A_DEVICE_LOCK")

        val result = commit(request, "SOURCE_PERSIST", "AFTER", "LOCK")
        assertEquals("durable", result.getString("outcome"))
        assertTrue(result.getBoolean("locked"))
        val durable = status()
        assertEquals(1, sourceMarkerCount(durable, request.marker))
        assertTrue(projection(durable).isEmpty())
        assertRetainedArtifacts(durable)
        val durableRevision = requireNotNull(durable.getString("sourceRevision"))

        val rejected = commit(request("KDX03A_DEVICE_AFTER_LOCK"))
        assertEquals("locked", rejected.getString("outcome"))
        assertEquals(durableRevision, status().getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(status(), request.marker))
    }

    @Test
    fun storageProbeFindsDecoyButMarkerOnlyInProjection() {
        reset()
        val request = request("KDX03A_DEVICE_STORAGE_PROBE")
        assertEquals("committed", commit(request).getString("outcome"))

        val probe = call(
            "storage-probe",
            Bundle().apply {
                putStringArray("markers", arrayOf(request.marker, "KDX03A_DEVICE_DECOY"))
                putString("decoyMarker", "KDX03A_DEVICE_DECOY")
            },
        )
        val hits = probe.getStringArray("markerFiles").orEmpty().toList()
        assertTrue(hits.any { it.startsWith("decoy.txt=") })
        assertEquals(
            listOf("projection.properties=${request.marker}"),
            hits.filter { it.contains(request.marker) },
        )
        assertTrue(hits.none { it.startsWith("source.kdbx=") })
        assertTrue(hits.none { it.startsWith("candidates/") })
        assertTrue(hits.none { it.startsWith("recovery/") })
    }

    private data class Request(
        val transactionId: String,
        val entryUuid: String,
        val marker: String,
        val candidateBytes: ByteArray,
        val candidateHash: String,
    )

    private fun request(marker: String): Request {
        val transactionId = UUID.randomUUID().toString()
        val entryUuid = UUID.nameUUIDFromBytes("kdx03a-device:$marker".toByteArray()).toString()
        val candidate = candidateBytes(entryUuid, marker)
        return Request(
            transactionId = transactionId,
            entryUuid = entryUuid,
            marker = marker,
            candidateBytes = candidate,
            candidateHash = sha256(candidate),
        )
    }

    private fun commit(
        request: Request,
        stage: String? = null,
        boundary: String? = null,
        mode: String? = null,
    ): Bundle = call(
        "commit",
        Bundle().apply {
            putString("transactionId", request.transactionId)
            putString("entryUuid", request.entryUuid)
            putString("marker", request.marker)
            putByteArray("candidateBytes", request.candidateBytes)
            putString("expectedCandidateHash", request.candidateHash)
            if (stage != null) putString("stage", stage)
            if (boundary != null) putString("boundary", boundary)
            if (mode != null) putString("mode", mode)
        },
    )

    private fun expectProcessDeath(
        request: Request,
        stage: String,
        boundary: String,
    ) {
        val result = runCatching { commit(request, stage, boundary, "PROCESS_DEATH") }
        if (result.isSuccess) {
            // The provider may reply just before its scheduled self-kill.
            assertEquals("death_scheduled", result.getOrNull()?.getString("outcome"))
        }
    }

    private fun reset(): Bundle = call(
        "reset",
        Bundle().apply { putByteArray("fixtureBytes", fixtureBytes()) },
    )

    private fun recover(): Bundle = call("recover", Bundle())

    private fun status(): Bundle = call("status", Bundle())

    private fun hello(): Bundle = call("hello", Bundle())

    private fun call(method: String, extras: Bundle): Bundle =
        requireNotNull(context.contentResolver.call(providerUri, method, null, extras)) {
            "KDX-03-A provider returned null for $method"
        }

    private fun awaitRestartedPid(previousPid: Int): Int {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                val candidate = hello()
                if (candidate.getInt("providerPid") != previousPid) {
                    return candidate.getInt("providerPid")
                }
            } catch (_: Throwable) {
                // The old provider process may still be dying.
            }
            SystemClock.sleep(100L)
        }
        fail("Provider process did not restart after real process death")
        return -1
    }

    private fun sourceMarkerCount(status: Bundle, marker: String): Int {
        val bytes = requireNotNull(status.getByteArray("sourceBytes"))
        return flatten(decode(bytes).content.group).count { entryTitle(it) == marker }
    }

    private fun projection(status: Bundle): Map<String, String> {
        val raw = status.getString("projection").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return raw.lineSequence()
            .filter { it.contains('=') }
            .associate { line ->
                val index = line.indexOf('=')
                line.substring(0, index) to line.substring(index + 1)
            }
    }

    private fun assertNoOwnedArtifacts(status: Bundle) {
        val files = status.getStringArray("files").orEmpty().toList()
        assertTrue(
            "expected no candidate/temp/recovery artifacts, found $files",
            files.none {
                it.startsWith("candidates/") ||
                    it.startsWith("recovery/") ||
                    it.endsWith(".tmp")
            },
        )
    }

    private fun assertRetainedArtifacts(status: Bundle) {
        val files = status.getStringArray("files").orEmpty().toList()
        assertTrue("expected candidate artifact, found $files", files.any { it.startsWith("candidates/") })
        assertTrue("expected recovery artifact, found $files", files.any { it.startsWith("recovery/") })
    }

    private fun candidateBytes(entryUuid: String, marker: String): ByteArray {
        val database = decode(fixtureBytes())
        val ver4 = database as? KeePassDatabase.Ver4x
            ?: error("KDX-03-A fixture must be a KDBX 4 database")
        val entry = Entry(
            uuid = UUID.fromString(entryUuid),
            times = fixedTime(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(marker),
                "UserName" to EntryValue.Plain("KDX03A_DEVICE_USER"),
                "Password" to EntryValue.Encrypted(
                    EncryptedValue.fromString("{{SECRET_kdx03a_device_fixture}}"),
                ),
                "URL" to EntryValue.Plain("https://example.invalid/kdx03a-device"),
                "Notes" to EntryValue.Plain("KDX03A_DEVICE_TEST_ONLY_NOTE"),
            ),
        )
        val updated = ver4.copy(
            content = ver4.content.copy(
                group = ver4.content.group.copy(
                    entries = ver4.content.group.entries + entry,
                ),
            ),
        )
        return ByteArrayOutputStream().use { output ->
            updated.encode(
                output,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
            output.toByteArray()
        }
    }

    private fun decode(bytes: ByteArray): KeePassDatabase = KeePassDatabase.decode(
        ByteArrayInputStream(bytes),
        Credentials.from(EncryptedValue.fromString("kdx02-password-fixture")),
        contentParser = KeePassCodecSupport.contentParser,
        cipherProviders = KeePassCodecSupport.cipherProviders,
    )

    private fun fixtureBytes(): ByteArray =
        instrumentation.context.assets.open("kdx03a/password.kdbx").use { it.readBytes() }

    private fun flatten(group: Group): List<Entry> {
        val entries = group.entries.toMutableList()
        group.groups.forEach { child -> entries += flatten(child) }
        return entries
    }

    private fun entryTitle(entry: Entry): String = entry.fields["Title"]?.content.orEmpty()

    private fun fixedTime(): TimeData = TimeData(
        creationTime = Instant.parse("2026-01-01T00:00:00Z"),
        lastAccessTime = Instant.parse("2026-01-01T00:00:00Z"),
        lastModificationTime = Instant.parse("2026-01-01T00:00:00Z"),
        locationChanged = Instant.parse("2026-01-01T00:00:00Z"),
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}
