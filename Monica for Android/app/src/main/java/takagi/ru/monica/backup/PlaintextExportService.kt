package takagi.ru.monica.backup

import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/**
 * Streams selected active-KDBX business rows to a caller-owned output stream.
 *
 * Security properties:
 *  - A fresh, single-use [PlaintextExportAuthorization] is mandatory for every
 *    call; the live unlock session is never accepted as authorization.
 *  - The source is the active KDBX read projection only. There is no Room,
 *    legacy-local or file-system fallback and no write to the KDBX source.
 *  - No plaintext temporary file is created: bytes go straight to [output].
 *  - Cancellation, lock and write failures stop new output immediately, close
 *    the stream and report a partial count. They never report success.
 */
class PlaintextExportService(
    private val source: PlaintextExportSource,
    private val identityGate: PlaintextExportIdentityGate,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun export(
        plan: PlaintextExportPlan,
        authorization: PlaintextExportAuthorization?,
        output: OutputStream,
        control: PlaintextExportControl = PlaintextExportControl.Continue,
        onProgress: (exported: Int, total: Int) -> Unit = { _, _ -> },
    ): PlaintextExportOutcome {
        if (!identityGate.consume(authorization, plan)) {
            return PlaintextExportOutcome.Failed(
                if (authorization == null) {
                    PlaintextExportFailureReason.AUTHORIZATION_REQUIRED
                } else {
                    PlaintextExportFailureReason.AUTHORIZATION_REJECTED
                },
            )
        }

        val snapshot = try {
            source.readEntries()
        } catch (_: Exception) {
            return PlaintextExportOutcome.Failed(PlaintextExportFailureReason.SOURCE_UNAVAILABLE)
        }
        if (snapshot.sourceRevision != plan.sourceRevision) {
            return PlaintextExportOutcome.Failed(PlaintextExportFailureReason.SOURCE_CHANGED)
        }

        val entries = try {
            plan.scope.select(snapshot.entries)
        } catch (_: Exception) {
            return PlaintextExportOutcome.Failed(PlaintextExportFailureReason.SOURCE_UNAVAILABLE)
        }
        if (entries.isEmpty()) {
            return PlaintextExportOutcome.Failed(PlaintextExportFailureReason.EMPTY_SCOPE)
        }

        val sink = CountingWriter(output)
        val writer = BufferedWriter(OutputStreamWriter(sink, Charsets.UTF_8), BUFFER_BYTES)
        var exported = 0
        try {
            when (plan.format) {
                PlaintextExportFileFormat.CSV -> writeCsv(
                    writer = writer,
                    entries = entries,
                    control = control,
                    onWritten = { current ->
                        exported = current
                        onProgress(current, entries.size)
                    },
                )
                PlaintextExportFileFormat.JSON -> writeJson(
                    writer = writer,
                    entries = entries,
                    control = control,
                    onWritten = { current ->
                        exported = current
                        onProgress(current, entries.size)
                    },
                )
                PlaintextExportFileFormat.KEEPASS_XML -> writeKeepassXml(
                    writer = writer,
                    entries = entries,
                    control = control,
                    onWritten = { current ->
                        exported = current
                        onProgress(current, entries.size)
                    },
                )
            }
        } catch (_: ExportStoppedException) {
            closeQuietly(writer, flush = true)
            return PlaintextExportOutcome.Aborted(
                reason = AbortedReason.USER_CANCELLED,
                partialWrittenCount = exported,
                partialBytesWritten = sink.count,
            )
        } catch (_: ExportSessionLockedException) {
            closeQuietly(writer, flush = true)
            return PlaintextExportOutcome.Aborted(
                reason = AbortedReason.SESSION_LOCKED,
                partialWrittenCount = exported,
                partialBytesWritten = sink.count,
            )
        } catch (_: Exception) {
            closeQuietly(writer, flush = false)
            return PlaintextExportOutcome.Failed(
                reason = PlaintextExportFailureReason.WRITE_FAILED,
                partialWrittenCount = exported,
            )
        }

        return try {
            writer.flush()
            PlaintextExportOutcome.Success(
                exportedCount = exported,
                format = plan.format,
                bytesWritten = sink.count,
            )
        } catch (_: Exception) {
            closeQuietly(writer, flush = false)
            PlaintextExportOutcome.Failed(
                reason = PlaintextExportFailureReason.WRITE_FAILED,
                partialWrittenCount = exported,
            )
        }
    }

    private fun writeCsv(
        writer: BufferedWriter,
        entries: List<PlaintextExportEntry>,
        control: PlaintextExportControl,
        onWritten: (Int) -> Unit,
    ) {
        writer.write("title,username,password,url,notes,group_path,custom_fields_json")
        writer.newLine()
        entries.forEachIndexed { index, entry ->
            checkControl(control)
            writeCsvRow(
                writer,
                listOf(
                    entry.title,
                    entry.username,
                    entry.password,
                    entry.url,
                    entry.notes,
                    entry.category,
                    encodeCustomFields(entry.customFields),
                ),
            )
            writer.newLine()
            onWritten(index + 1)
        }
        checkControl(control)
    }

    private fun writeJson(
        writer: BufferedWriter,
        entries: List<PlaintextExportEntry>,
        control: PlaintextExportControl,
        onWritten: (Int) -> Unit,
    ) {
        writer.write("{\"format\":\"monica.plaintext-export\",\"version\":1,")
        writer.write("\"exportedAtEpochMs\":")
        writer.write(clock().toString())
        writer.write(",\"entries\":[")
        entries.forEachIndexed { index, entry ->
            checkControl(control)
            if (index > 0) writer.write(",")
            writer.write("{")
            writeJsonField(writer, "title", entry.title, first = true)
            writeJsonField(writer, "username", entry.username)
            writeJsonField(writer, "password", entry.password)
            writeJsonField(writer, "url", entry.url)
            writeJsonField(writer, "notes", entry.notes)
            writeJsonField(writer, "groupPath", entry.category)
            writer.write(",\"customFields\":{")
            entry.customFields.entries.forEachIndexed { fieldIndex, (key, value) ->
                if (fieldIndex > 0) writer.write(",")
                writer.write(jsonString(key))
                writer.write(":")
                writer.write(jsonString(value))
            }
            writer.write("}}")
            onWritten(index + 1)
        }
        checkControl(control)
        writer.write("]}")
        writer.newLine()
    }

    private fun writeKeepassXml(
        writer: BufferedWriter,
        entries: List<PlaintextExportEntry>,
        control: PlaintextExportControl,
        onWritten: (Int) -> Unit,
    ) {
        writer.write("<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?>")
        writer.newLine()
        writer.write("<KeePassFile><Meta><Generator>Monica</Generator><DatabaseName>")
        writer.write(xmlEscape("Monica Plaintext Export"))
        writer.write("</DatabaseName></Meta><Root><Group><Name>")
        writer.write(xmlEscape("Monica Export"))
        writer.write("</Name>")
        entries.forEachIndexed { index, entry ->
            checkControl(control)
            writer.write("<Entry>")
            writer.write("<UUID>")
            writer.write(xmlEscape(entry.uuid))
            writer.write("</UUID>")
            writeXmlString(writer, "Title", entry.title)
            writeXmlString(writer, "UserName", entry.username)
            writeXmlString(writer, "Password", entry.password)
            writeXmlString(writer, "URL", entry.url)
            writeXmlString(writer, "Notes", entry.notes)
            writeXmlString(writer, "GroupPath", entry.category)
            entry.customFields.forEach { (key, value) ->
                if (key.isBlank()) return@forEach
                writeXmlString(writer, key, value, prefixIfReserved = true)
            }
            writer.write("</Entry>")
            onWritten(index + 1)
        }
        checkControl(control)
        writer.write("</Group></Root></KeePassFile>")
        writer.newLine()
    }

    private fun checkControl(control: PlaintextExportControl) {
        when (control.state()) {
            PlaintextExportControlState.CONTINUE -> Unit
            PlaintextExportControlState.CANCELLED -> throw ExportStoppedException()
            PlaintextExportControlState.LOCKED -> throw ExportSessionLockedException()
        }
    }

    private fun writeCsvRow(writer: BufferedWriter, values: List<String>) {
        values.forEachIndexed { index, value ->
            if (index > 0) writer.write(",")
            writer.write(csvEscape(value))
        }
    }

    private fun writeJsonField(
        writer: BufferedWriter,
        key: String,
        value: String,
        first: Boolean = false,
    ) {
        if (!first) writer.write(",")
        writer.write(jsonString(key))
        writer.write(":")
        writer.write(jsonString(value))
    }

    private fun writeXmlString(
        writer: BufferedWriter,
        key: String,
        value: String,
        prefixIfReserved: Boolean = false,
    ) {
        val safeKey = if (prefixIfReserved && key in RESERVED_XML_KEYS) "Custom_$key" else key
        writer.write("<String><Key>")
        writer.write(xmlEscape(safeKey))
        writer.write("</Key><Value>")
        writer.write(xmlEscape(value))
        writer.write("</Value></String>")
    }

    private fun encodeCustomFields(fields: Map<String, String>): String {
        if (fields.isEmpty()) return "{}"
        return buildString {
            append('{')
            fields.entries.forEachIndexed { index, (key, value) ->
                if (index > 0) append(',')
                append(jsonString(key))
                append(':')
                append(jsonString(value))
            }
            append('}')
        }
    }

    private fun closeQuietly(writer: BufferedWriter, flush: Boolean) {
        runCatching { if (flush) writer.flush() }
        // Closing owns the caller's output stream only on abort/failure paths;
        // the success path flushes and lets the SAF caller close it.
        runCatching { writer.close() }
    }

    private class CountingWriter(private val delegate: OutputStream) : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()

        override fun close() = delegate.close()
    }

    private class ExportStoppedException : Exception()
    private class ExportSessionLockedException : Exception()

    private companion object {
        const val BUFFER_BYTES = 16 * 1024
        val RESERVED_XML_KEYS = setOf("Title", "UserName", "Password", "URL", "Notes")

        fun csvEscape(value: String): String {
            val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            if (!needsQuotes) return value
            return buildString(value.length + 2) {
                append('"')
                value.forEach { char ->
                    if (char == '"') append("\"\"") else append(char)
                }
                append('"')
            }
        }

        fun jsonString(value: String): String {
            val primitive = JsonPrimitive(value)
            return Json.encodeToString(JsonPrimitive.serializer(), primitive)
        }

        fun xmlEscape(value: String): String = buildString(value.length + 8) {
            value.forEach { char ->
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(char)
                }
            }
        }
    }
}
