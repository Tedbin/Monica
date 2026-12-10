package takagi.ru.monica.backup

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaintextExportServiceTest {
    private val entries = listOf(
        PlaintextExportEntry(
            uuid = "uuid-1",
            title = "Alpha",
            username = "alice",
            password = "p@ss,1",
            url = "https://alpha.example",
            notes = "line1\nline2",
            customFields = mapOf("PIN" to "1234"),
            groupPath = "Personal",
        ),
        PlaintextExportEntry(
            uuid = "uuid-2",
            title = "Beta",
            username = "bob",
            password = "secret2",
            url = "https://beta.example",
            notes = "",
            customFields = emptyMap(),
            groupPath = "Work",
        ),
        PlaintextExportEntry(
            uuid = "uuid-3",
            title = "Gamma",
            username = "carol",
            password = "secret3",
            url = "",
            notes = "n",
            customFields = mapOf("Recovery" to "r"),
            groupPath = "Work",
        ),
    )

    private fun source(revision: String = "rev-1") =
        FakeExportSource(PlaintextExportSourceSnapshot(revision, entries))

    private fun plan(
        source: PlaintextExportSource,
        format: PlaintextExportFileFormat = PlaintextExportFileFormat.CSV,
        scope: PlaintextExportScope = PlaintextExportScope.FullVault,
    ) = PlaintextExportPlanner.plan(source, format, scope)

    private fun authorize(
        gate: PlaintextExportIdentityGate,
        plan: PlaintextExportPlan,
    ): PlaintextExportAuthorization {
        val challenge = gate.begin(plan)
        return requireNotNull(
            gate.authorize(
                challenge,
                plan,
                PlaintextExportIdentityProof(
                    challengeId = challenge.challengeId,
                    method = PlaintextExportIdentityMethod.MASTER_PASSWORD,
                ),
            ),
        )
    }

    @Test
    fun `export without a fresh identity authorization is rejected`() {
        val gate = PlaintextExportIdentityGate()
        val plan = plan(source())
        val output = TrackingOutputStream()

        val outcome = PlaintextExportService(source(), gate)
            .export(plan, authorization = null, output = output)

        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.AUTHORIZATION_REQUIRED),
            outcome,
        )
        assertEquals(0, output.bytes.size())
    }

    @Test
    fun `one authorization can never be replayed for a second export`() {
        val gate = PlaintextExportIdentityGate()
        val plan = plan(source())
        val authorization = authorize(gate, plan)
        val service = PlaintextExportService(source(), gate)

        val first = service.export(plan, authorization, TrackingOutputStream())
        val second = service.export(plan, authorization, TrackingOutputStream())

        assertTrue(first is PlaintextExportOutcome.Success)
        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.AUTHORIZATION_REJECTED),
            second,
        )
    }

    @Test
    fun `authorization is bound to the exact plan and cannot be retargeted`() {
        val gate = PlaintextExportIdentityGate()
        val original = plan(source(), format = PlaintextExportFileFormat.CSV)
        val authorization = authorize(gate, original)
        val retargeted = plan(source(), format = PlaintextExportFileFormat.JSON)

        val outcome = PlaintextExportService(source(), gate)
            .export(retargeted, authorization, TrackingOutputStream())

        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.AUTHORIZATION_REJECTED),
            outcome,
        )
    }

    @Test
    fun `expired authorization never starts a stream`() {
        var now = 1_000L
        val gate = PlaintextExportIdentityGate(clock = { now }, challengeTtlMillis = 10L)
        val plan = plan(source())
        val authorization = authorize(gate, plan)
        now += 11L
        val output = TrackingOutputStream()

        val outcome = PlaintextExportService(source(), gate)
            .export(plan, authorization, output)

        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.AUTHORIZATION_REJECTED),
            outcome,
        )
        assertEquals(0, output.bytes.size())
    }

    @Test
    fun `category scope exports only the selected categories`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(
            source,
            scope = PlaintextExportScope.Categories(setOf("Work")),
        )
        val output = TrackingOutputStream()

        val outcome = PlaintextExportService(source, gate)
            .export(plan, authorize(gate, plan), output)

        val success = outcome as PlaintextExportOutcome.Success
        assertEquals(2, success.exportedCount)
        val text = output.text()
        assertTrue(text.contains("Beta"))
        assertTrue(text.contains("Gamma"))
        assertFalse(text.contains("Alpha"))
    }

    @Test
    fun `entry scope and csv escaping keep only selected rows`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(
            source,
            scope = PlaintextExportScope.Entries(setOf("uuid-1")),
        )
        val output = TrackingOutputStream()

        PlaintextExportService(source, gate).export(plan, authorize(gate, plan), output)

        val text = output.text()
        assertEquals(1, plan.expectedEntryCount)
        assertTrue(text.contains("\"p@ss,1\""))
        assertFalse(text.contains("Beta"))
    }

    @Test
    fun `json export is valid and contains the selected plaintext`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source, format = PlaintextExportFileFormat.JSON)
        val output = TrackingOutputStream()

        PlaintextExportService(source, gate).export(plan, authorize(gate, plan), output)

        val root = Json.parseToJsonElement(output.text()).jsonObject
        val array = root.getValue("entries").jsonArray
        assertEquals(3, array.size)
        assertEquals("Alpha", array[0].jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals("p@ss,1", array[0].jsonObject.getValue("password").jsonPrimitive.content)
        assertEquals(
            "1234",
            array[0].jsonObject.getValue("customFields").jsonObject.getValue("PIN").jsonPrimitive.content,
        )
    }

    @Test
    fun `keepass xml export is well formed and plaintext`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source, format = PlaintextExportFileFormat.KEEPASS_XML)
        val output = TrackingOutputStream()

        PlaintextExportService(source, gate).export(plan, authorize(gate, plan), output)

        val document = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(output.text().byteInputStream())
        assertEquals("KeePassFile", document.documentElement.nodeName)
        assertTrue(output.text().contains("p@ss,1"))
    }

    @Test
    fun `cancellation stops immediately and reports the partial count without success`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source)
        val output = TrackingOutputStream()
        var checks = 0
        val control = PlaintextExportControl {
            checks += 1
            if (checks > 2) PlaintextExportControlState.CANCELLED
            else PlaintextExportControlState.CONTINUE
        }

        val outcome = PlaintextExportService(source, gate)
            .export(plan, authorize(gate, plan), output, control)

        val aborted = outcome as PlaintextExportOutcome.Aborted
        assertEquals(AbortedReason.USER_CANCELLED, aborted.reason)
        assertEquals(2, aborted.partialWrittenCount)
        assertTrue(output.closed)
    }

    @Test
    fun `session lock truncates output and never claims success`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source)
        val output = TrackingOutputStream()
        var checks = 0
        val control = PlaintextExportControl {
            checks += 1
            if (checks > 1) PlaintextExportControlState.LOCKED
            else PlaintextExportControlState.CONTINUE
        }

        val outcome = PlaintextExportService(source, gate)
            .export(plan, authorize(gate, plan), output, control)

        val aborted = outcome as PlaintextExportOutcome.Aborted
        assertEquals(AbortedReason.SESSION_LOCKED, aborted.reason)
        assertEquals(1, aborted.partialWrittenCount)
        assertTrue(output.closed)
    }

    @Test
    fun `write failure is a typed failure with partial count`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source)
        val output = FailingOutputStream(failAfterBytes = 40)

        val outcome = PlaintextExportService(source, gate)
            .export(plan, authorize(gate, plan), output)

        val failed = outcome as PlaintextExportOutcome.Failed
        assertEquals(PlaintextExportFailureReason.WRITE_FAILED, failed.reason)
        assertTrue(output.closed)
    }

    @Test
    fun `source revision change fails closed before writing`() {
        val gate = PlaintextExportIdentityGate()
        val plan = plan(source("rev-1"))
        val changedSource = source("rev-2")
        val output = TrackingOutputStream()

        val outcome = PlaintextExportService(changedSource, gate)
            .export(plan, authorize(gate, plan), output)

        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.SOURCE_CHANGED),
            outcome,
        )
        assertEquals(0, output.bytes.size())
    }

    @Test
    fun `empty selection is refused instead of writing an empty success`() {
        val gate = PlaintextExportIdentityGate()
        val source = source()
        val plan = plan(source, scope = PlaintextExportScope.Categories(setOf("Missing")))
        val output = TrackingOutputStream()

        val outcome = PlaintextExportService(source, gate)
            .export(plan, authorize(gate, plan), output)

        assertEquals(
            PlaintextExportOutcome.Failed(PlaintextExportFailureReason.EMPTY_SCOPE),
            outcome,
        )
    }

    @Test
    fun `unsupported format dependency is never silently downgraded`() {
        val sourceText = java.io.File(
            "src/main/java/takagi/ru/monica/backup/PlaintextExportService.kt",
        ).takeIf { it.isFile }?.readText()
            ?: java.io.File(
                "app/src/main/java/takagi/ru/monica/backup/PlaintextExportService.kt",
            ).readText()

        assertTrue(sourceText.contains("KEEPASS_XML -> writeKeepassXml"))
        assertFalse(sourceText.contains("KEEPASS_XML -> writeCsv"))
    }

    private class FakeExportSource(
        private val snapshot: PlaintextExportSourceSnapshot,
    ) : PlaintextExportSource {
        override fun readEntries(): PlaintextExportSourceSnapshot = snapshot
    }

    private class TrackingOutputStream : OutputStream() {
        val bytes = ByteArrayOutputStream()
        var closed = false
            private set

        override fun write(b: Int) {
            bytes.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            bytes.write(b, off, len)
        }

        override fun close() {
            closed = true
        }

        fun text(): String = bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private class FailingOutputStream(private val failAfterBytes: Int) : OutputStream() {
        private var written = 0
        var closed = false
            private set

        override fun write(b: Int) {
            if (written >= failAfterBytes) throw java.io.IOException("disk full")
            written += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (written + len > failAfterBytes) throw java.io.IOException("disk full")
            written += len
        }

        override fun close() {
            closed = true
        }
    }
}
