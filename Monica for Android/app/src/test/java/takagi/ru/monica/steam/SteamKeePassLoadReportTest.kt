package takagi.ru.monica.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.steam.data.SteamAccount
import takagi.ru.monica.steam.data.SteamKeePassAccountRecord
import takagi.ru.monica.steam.data.SteamKeePassLoadReport
import java.io.File

class SteamKeePassLoadReportTest {

    @Test
    fun steamKeePassLoadReportHoldsDiagnosticsAccurately() {
        val record = SteamKeePassAccountRecord(
            account = SteamAccount(
                id = -100L,
                steamId = "76561198000000000",
                accountName = "test_user",
                displayName = "test_user",
                deviceId = "android:test",
                sharedSecret = "secret",
                identitySecret = null,
                revocationCode = null,
                tokenGid = null,
                accessToken = null,
                refreshToken = null,
                steamLoginSecure = null,
                rawSteamGuardJson = "{}",
                selected = false,
                sortOrder = 0,
                createdAt = 0L,
                updatedAt = 0L
            ),
            entryUuid = "test-uuid-1",
            groupPath = "Steam"
        )
        val report = SteamKeePassLoadReport(
            records = listOf(record),
            markedEntryCount = 3,
            attachmentCount = 5,
            parsedCount = 1,
            missingAttachmentCount = 1,
            invalidMaFileCount = 1,
            skippedRecycleBinCount = 2
        )

        assertEquals(1, report.records.size)
        assertEquals(3, report.markedEntryCount)
        assertEquals(5, report.attachmentCount)
        assertEquals(1, report.parsedCount)
        assertEquals(1, report.missingAttachmentCount)
        assertEquals(1, report.invalidMaFileCount)
        assertEquals(2, report.skippedRecycleBinCount)
    }

    @Test
    fun steamViewModelGuardsAgainstMainThreadRoomSync() {
        val sourceFile = File("src/main/java/takagi/ru/monica/steam/ui/SteamViewModel.kt")
        assertTrue("SteamViewModel.kt source file must exist", sourceFile.exists())
        val content = sourceFile.readText()

        // Check that getAllDatabasesSync is executed with Dispatchers.IO
        val ioMatch = content.contains("withContext(Dispatchers.IO)")
        assertTrue("SteamViewModel must use withContext(Dispatchers.IO) around Room queries", ioMatch)

        // Ensure there is no naked getAllDatabasesSync outside IO
        val lines = content.lines()
        for ((index, line) in lines.withIndex()) {
            if (line.contains("getAllDatabasesSync()")) {
                // Preceding lines should show withContext(Dispatchers.IO)
                val preceding = lines.subList(maxOf(0, index - 5), index).joinToString("\n")
                assertTrue(
                    "getAllDatabasesSync on line ${index + 1} must be inside withContext(Dispatchers.IO)",
                    preceding.contains("withContext(Dispatchers.IO)")
                )
            }
        }
    }
}
