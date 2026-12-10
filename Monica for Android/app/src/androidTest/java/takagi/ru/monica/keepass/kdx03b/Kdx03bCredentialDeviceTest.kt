package takagi.ru.monica.keepass.kdx03b

import android.net.Uri
import android.os.Bundle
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
import takagi.ru.monica.keepass.KeePassDatabaseCredentialEditor
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-03-B device verification with a real independent provider process.
 *
 * The instrumentation process encodes candidates with the new composite
 * credential. The provider owns only the durable file protocol and kills its
 * own PID at the requested fault boundary. After restart, assertions observe
 * durable files through the provider and reopen KDBX bytes in this process.
 */
@RunWith(AndroidJUnit4::class)
class Kdx03bCredentialDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val providerUri = Uri.parse("content://takagi.ru.monica.test.kdx03b.credentials")

    @Test
    fun successfulCredentialChangeReopensWithNewCredentialAndPreservesHistory() {
        val reset = reset()
        val request = request("KDX03B_DEVICE_COMMIT_OK")

        val result = change(request)

        assertEquals("committed", result.getString("outcome"))
        val status = status()
        assertNotEquals(reset.getString("sourceRevision"), status.getString("sourceRevision"))
        assertTrue(opensWith(status.sourceBytes(), NEW_PASSWORD))
        assertFalse(opensWith(status.sourceBytes(), OLD_PASSWORD))
        assertEquals(1, sourceMarkerCount(status, request.marker))
        assertEquals(mapOf(request.marker to "KDX03B_REVISION"), projection(status))
        assertEquals(reset.getString("historicalRevision"), status.getString("historicalRevision"))
        assertTrue(opensWith(status.historicalBytes(), OLD_PASSWORD))
        assertFalse(opensWith(status.historicalBytes(), NEW_PASSWORD))
        assertNoOwnedArtifacts(status)
    }

    @Test
    fun realProcessDeathBeforeCommitLeavesSourceAndHistoryUnchanged() {
        for (stage in listOf(
            "PREPARE",
            "CANDIDATE_CREATE",
            "CANDIDATE_VERIFY",
            "SOURCE_WRITE",
        )) {
            val reset = reset()
            val before = requireNotNull(reset.getString("sourceRevision"))
            val historical = requireNotNull(reset.getString("historicalRevision"))
            val request = request("KDX03B_DEVICE_DEATH_BEFORE_$stage")
            val beforePid = hello().getInt("providerPid")

            expectProcessDeath(
                request,
                stage,
                if (stage == "SOURCE_WRITE") "BEFORE" else "AFTER",
            )
            assertNotEquals(
                "$stage provider pid",
                beforePid,
                awaitRestartedPid(beforePid),
            )

            val recovery = recover(request.marker)
            assertEquals("$stage recovery", "aborted", recovery.getString("outcome"))
            val status = status()
            assertEquals("$stage source revision", before, status.getString("sourceRevision"))
            assertEquals("$stage history", historical, status.getString("historicalRevision"))
            assertEquals(
                "$stage marker count",
                0,
                sourceMarkerCount(status, request.marker, OLD_CREDENTIAL),
            )
            assertTrue("$stage projection", projection(status).isEmpty())
            assertTrue("$stage old credential", opensWith(status.sourceBytes(), OLD_PASSWORD))
            assertFalse("$stage new credential", opensWith(status.sourceBytes(), NEW_PASSWORD))
            assertNoOwnedArtifacts(status)
        }
    }

    @Test
    fun realProcessDeathAfterSourceWriteRetainsNewCredentialWithoutRollback() {
        reset()
        val request = request("KDX03B_DEVICE_DEATH_AFTER_SOURCE_WRITE")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_WRITE", "AFTER")
        assertNotEquals(beforePid, awaitRestartedPid(beforePid))

        val afterDeath = status()
        assertEquals(1, sourceMarkerCount(afterDeath, request.marker))
        assertTrue(opensWith(afterDeath.sourceBytes(), NEW_PASSWORD))
        assertFalse(opensWith(afterDeath.sourceBytes(), OLD_PASSWORD))
        assertTrue(projection(afterDeath).isEmpty())
        assertTrue(afterDeath.getString("registration").orEmpty().isBlank())
        assertRetainedArtifacts(afterDeath)
        val durableRevision = requireNotNull(afterDeath.getString("sourceRevision"))

        val recovery = recover(request.marker)
        assertEquals("durable", recovery.getString("outcome"))
        val afterRecovery = status()
        assertEquals(durableRevision, afterRecovery.getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(afterRecovery, request.marker))
        assertEquals(mapOf(request.marker to "KDX03B_REVISION"), projection(afterRecovery))
        assertTrue(afterRecovery.getString("registration").orEmpty().isNotBlank())
        assertEquals(
            afterDeath.getString("historicalRevision"),
            afterRecovery.getString("historicalRevision"),
        )
        assertNoOwnedArtifacts(afterRecovery)
        assertEquals("already_applied", recover(request.marker).getString("outcome"))
    }

    @Test
    fun realProcessDeathDuringRegistrationAndProjectionRetainsDurableRevision() {
        for ((stage, boundary) in listOf(
            "REGISTRATION_UPDATE" to "BEFORE",
            "REGISTRATION_UPDATE" to "AFTER",
            "PROJECTION_FINALIZE" to "BEFORE",
            "PROJECTION_FINALIZE" to "AFTER",
        )) {
            reset()
            val request = request("KDX03B_DEVICE_DEATH_FINALIZE_${stage}_$boundary")
            val beforePid = hello().getInt("providerPid")

            expectProcessDeath(request, stage, boundary)
            assertNotEquals(beforePid, awaitRestartedPid(beforePid))

            val afterDeath = status()
            assertEquals("$stage/$boundary marker", 1, sourceMarkerCount(afterDeath, request.marker))
            assertTrue(
                "$stage/$boundary new credential",
                opensWith(afterDeath.sourceBytes(), NEW_PASSWORD),
            )
            assertFalse(
                "$stage/$boundary old credential",
                opensWith(afterDeath.sourceBytes(), OLD_PASSWORD),
            )
            assertRetainedArtifacts(afterDeath)
            val durableRevision = requireNotNull(afterDeath.getString("sourceRevision"))

            val expectedRecovery = if (
                stage == "PROJECTION_FINALIZE" && boundary == "AFTER"
            ) {
                "already_applied"
            } else {
                "durable"
            }
            assertEquals(expectedRecovery, recover(request.marker).getString("outcome"))
            val afterRecovery = status()
            assertEquals(durableRevision, afterRecovery.getString("sourceRevision"))
            assertEquals(mapOf(request.marker to "KDX03B_REVISION"), projection(afterRecovery))
            assertTrue(afterRecovery.getString("registration").orEmpty().isNotBlank())
            assertEquals(1, sourceMarkerCount(afterRecovery, request.marker))
            assertNoOwnedArtifacts(afterRecovery)
        }
    }

    @Test
    fun retryAfterRealProcessDeathDoesNotDuplicateOrReplaceOldHistory() {
        reset()
        val request = request("KDX03B_DEVICE_RETRY")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_WRITE", "AFTER")
        awaitRestartedPid(beforePid)
        assertEquals("durable", recover(request.marker).getString("outcome"))
        val status = status()
        val revision = status.getString("sourceRevision")
        val historical = status.getString("historicalRevision")

        assertEquals("already_committed", change(request).getString("outcome"))
        val retried = status()
        assertEquals(revision, retried.getString("sourceRevision"))
        assertEquals(historical, retried.getString("historicalRevision"))
        assertEquals(1, sourceMarkerCount(retried, request.marker))
        assertEquals(mapOf(request.marker to "KDX03B_REVISION"), projection(retried))
        assertTrue(opensWith(retried.historicalBytes(), OLD_PASSWORD))
        assertFalse(opensWith(retried.historicalBytes(), NEW_PASSWORD))
    }

    @Test
    fun explicitTransactionRestoreIsSeparateFromReplayAndRequiresAuthorization() {
        val reset = reset()
        val before = requireNotNull(reset.getString("sourceRevision"))
        val historical = requireNotNull(reset.getString("historicalRevision"))
        val request = request("KDX03B_DEVICE_EXPLICIT_RESTORE")
        val beforePid = hello().getInt("providerPid")

        expectProcessDeath(request, "SOURCE_WRITE", "AFTER")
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
        val restorable = request("KDX03B_DEVICE_EXPLICIT_RESTORE_OK")
        val restorableBaseline = requireNotNull(status().getString("sourceRevision"))
        val restorableHistory = requireNotNull(status().getString("historicalRevision"))
        val pid = hello().getInt("providerPid")
        expectProcessDeath(restorable, "SOURCE_WRITE", "AFTER")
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
        assertEquals(restorableHistory, afterRestore.getString("historicalRevision"))
        assertEquals(
            0,
            sourceMarkerCount(afterRestore, restorable.marker, OLD_CREDENTIAL),
        )
        assertTrue(projection(afterRestore).isEmpty())
        assertTrue(opensWith(afterRestore.sourceBytes(), OLD_PASSWORD))
        assertFalse(opensWith(afterRestore.sourceBytes(), NEW_PASSWORD))
        assertEquals("aborted", recover(restorable.marker).getString("outcome"))
        assertTrue(projection(status()).isEmpty())
    }

    @Test
    fun lockRejectsNewChangeButPreservesDurableRevisionAndRecoveryMaterial() {
        reset()
        val request = request("KDX03B_DEVICE_LOCK")

        val result = change(request, "SOURCE_WRITE", "AFTER", "LOCK")
        assertEquals("durable", result.getString("outcome"))
        assertTrue(result.getBoolean("locked"))
        val durable = status()
        assertEquals(1, sourceMarkerCount(durable, request.marker))
        assertTrue(opensWith(durable.sourceBytes(), NEW_PASSWORD))
        assertFalse(opensWith(durable.sourceBytes(), OLD_PASSWORD))
        assertTrue(projection(durable).isEmpty())
        assertRetainedArtifacts(durable)
        val durableRevision = requireNotNull(durable.getString("sourceRevision"))

        val rejected = change(request("KDX03B_DEVICE_AFTER_LOCK"))
        assertEquals("locked", rejected.getString("outcome"))
        assertEquals(durableRevision, status().getString("sourceRevision"))
        assertEquals(1, sourceMarkerCount(status(), request.marker))
    }

    @Test
    fun readOnlyAndStorageProbesDistinguishNoWriteFromProjectionOnly() {
        reset()
        val readOnly = request("KDX03B_DEVICE_READ_ONLY")
        val rejected = change(readOnly.copyReadOnly())
        assertEquals("read_only_rejected", rejected.getString("outcome"))
        assertEquals(
            0,
            sourceMarkerCount(status(), readOnly.marker, OLD_CREDENTIAL),
        )
        assertNoOwnedArtifacts(status())

        val request = request("KDX03B_DEVICE_STORAGE_PROBE")
        assertEquals("committed", change(request).getString("outcome"))
        val probe = call(
            "storage-probe",
            Bundle().apply {
                putStringArray("markers", arrayOf(request.marker, "KDX03B_DEVICE_DECOY"))
                putString("decoyMarker", "KDX03B_DEVICE_DECOY")
            },
        )
        val hits = probe.getStringArray("markerFiles").orEmpty().toList()
        assertTrue(hits.any { it.startsWith("decoy.txt=") })
        val markerHits = hits.filter { it.contains(request.marker) }
        assertTrue(markerHits.any { it.startsWith("projection.properties=") })
        assertTrue(markerHits.none { it.startsWith("source.kdbx=") })
        assertTrue(markerHits.none { it.startsWith("historical/") })
        assertTrue(markerHits.none { it.startsWith("candidates/") })
        assertTrue(markerHits.none { it.startsWith("recovery/") })
        assertTrue(markerHits.none { it.startsWith("registration.properties=") })
    }

    private data class Request(
        val transactionId: String,
        val marker: String,
        val candidateBytes: ByteArray,
        val candidateHash: String,
        val readOnly: Boolean = false,
    ) {
        fun copyReadOnly(): Request = copy(readOnly = true)
    }

    private fun request(marker: String): Request {
        val candidate = candidateBytes(marker)
        return Request(
            transactionId = UUID.randomUUID().toString(),
            marker = marker,
            candidateBytes = candidate,
            candidateHash = sha256(candidate),
        )
    }

    private fun change(
        request: Request,
        stage: String? = null,
        boundary: String? = null,
        mode: String? = null,
    ): Bundle = call(
        "change",
        Bundle().apply {
            putString("transactionId", request.transactionId)
            putString("marker", request.marker)
            putByteArray("candidateBytes", request.candidateBytes)
            putString("expectedCandidateHash", request.candidateHash)
            putBoolean("readOnly", request.readOnly)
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
        val result = runCatching { change(request, stage, boundary, "PROCESS_DEATH") }
        if (result.isSuccess) {
            assertEquals("death_scheduled", result.getOrNull()?.getString("outcome"))
        }
    }

    private fun reset(): Bundle = call(
        "reset",
        Bundle().apply {
            putByteArray("fixtureBytes", fixtureBytes())
            putByteArray("historicalBytes", fixtureBytes())
        },
    )

    private fun recover(marker: String): Bundle = call(
        "recover",
        Bundle().apply { putString("marker", marker) },
    )

    private fun status(): Bundle = call("status", Bundle())

    private fun hello(): Bundle = call("hello", Bundle())

    private fun call(method: String, extras: Bundle): Bundle =
        requireNotNull(context.contentResolver.call(providerUri, method, null, extras)) {
            "KDX-03-B provider returned null for $method"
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

    private fun Bundle.sourceBytes(): ByteArray =
        requireNotNull(getByteArray("sourceBytes")) { "provider returned no source bytes" }

    private fun Bundle.historicalBytes(): ByteArray =
        requireNotNull(getByteArray("historicalBytes")) {
            "provider returned no historical copy bytes"
        }

    private fun sourceMarkerCount(
        status: Bundle,
        marker: String,
        credentials: Credentials = NEW_CREDENTIAL,
    ): Int {
        val database = decode(status.sourceBytes(), credentials)
        return flatten(database.content.group).count { entryTitle(it) == marker }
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

    private fun opensWith(bytes: ByteArray, password: String): Boolean = runCatching {
        decode(bytes, Credentials.from(EncryptedValue.fromString(password)))
    }.isSuccess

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

    private fun candidateBytes(marker: String): ByteArray {
        val database = decode(fixtureBytes(), OLD_CREDENTIAL)
        val updated = KeePassDatabaseCredentialEditor.replace(
            database = database,
            credentials = NEW_CREDENTIAL,
            nowProvider = { Instant.parse("2026-01-01T00:00:00Z") },
        )
        val ver4 = updated as? KeePassDatabase.Ver4x
            ?: error("KDX-03-B fixture must be a KDBX 4 database")
        val entry = Entry(
            uuid = UUID.nameUUIDFromBytes("kdx03b-device:$marker".toByteArray()),
            times = fixedTime(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(marker),
                "UserName" to EntryValue.Plain("KDX03B_DEVICE_USER"),
                "Password" to EntryValue.Encrypted(
                    EncryptedValue.fromString("{{SECRET_kdx03b_device_fixture}}"),
                ),
                "URL" to EntryValue.Plain("https://example.invalid/kdx03b-device"),
                "Notes" to EntryValue.Plain("KDX03B_DEVICE_TEST_ONLY_NOTE"),
            ),
        )
        val withEntry = ver4.copy(
            content = ver4.content.copy(
                group = ver4.content.group.copy(
                    entries = ver4.content.group.entries + entry,
                ),
            ),
        )
        return ByteArrayOutputStream().use { output ->
            withEntry.encode(
                output,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
            output.toByteArray()
        }
    }

    private fun decode(bytes: ByteArray, credentials: Credentials): KeePassDatabase =
        KeePassDatabase.decode(
            ByteArrayInputStream(bytes),
            credentials,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )

    private fun fixtureBytes(): ByteArray =
        instrumentation.context.assets.open("kdx03b/password.kdbx").use { it.readBytes() }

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

    private companion object {
        const val OLD_PASSWORD = "kdx02-password-fixture"
        const val NEW_PASSWORD = "{{SECRET_kdx03b_new}}"
        val OLD_CREDENTIAL: Credentials = Credentials.from(
            EncryptedValue.fromString(OLD_PASSWORD),
        )
        val NEW_CREDENTIAL: Credentials = Credentials.from(
            EncryptedValue.fromString(NEW_PASSWORD),
        )
    }
}
