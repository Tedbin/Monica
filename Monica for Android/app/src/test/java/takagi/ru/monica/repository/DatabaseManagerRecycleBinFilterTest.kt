package takagi.ru.monica.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseManagerRecycleBinFilterTest {

    @Test
    fun databaseManagerVisibilityEnumValues() {
        val active = DatabaseManagerVisibility.ACTIVE_ONLY
        val maintenance = DatabaseManagerVisibility.RECYCLE_BIN_MAINTENANCE

        assertEquals("ACTIVE_ONLY", active.name)
        assertEquals("RECYCLE_BIN_MAINTENANCE", maintenance.name)
    }

    @Test
    fun databaseManagerRepositoryGuardsRecycleBinInBrowseAndRename() {
        val sourceFile = File("src/main/java/takagi/ru/monica/repository/DatabaseManagerRepository.kt")
        assertTrue("DatabaseManagerRepository.kt source file must exist", sourceFile.exists())
        val content = sourceFile.readText()

        assertTrue(
            "browse() must filter isInRecycleBin when ACTIVE_ONLY",
            content.contains("native.groups.filterNot { it.isInRecycleBin }") &&
                content.contains("native.entries.filterNot { it.isInRecycleBin }")
        )

        assertTrue(
            "rename() must reject recycle bin items",
            content.contains("check(!group.isInRecycleBin)") &&
                content.contains("check(!entry.isInRecycleBin)")
        )
    }

    @Test
    fun databaseManagerPortableGuardsRecycleBinInPreflightAndTransfer() {
        val portableFile = File("src/main/java/takagi/ru/monica/repository/DatabaseManagerPortable.kt")
        assertTrue("DatabaseManagerPortable.kt source file must exist", portableFile.exists())
        val content = portableFile.readText()

        assertTrue(
            "managerPreflightPortable must reject recycle bin entries",
            content.contains("check(!entry.isInRecycleBin) { \"Recycle bin items cannot be transferred.\" }")
        )

        assertTrue(
            "managerTransferPortable must reject recycle bin native entries and destination folders",
            content.contains("check(!native.isInRecycleBin) { \"Recycle bin items cannot be transferred.\" }") &&
                content.contains("check(!group.isInRecycleBin) { \"Cannot transfer into a recycle bin folder.\" }")
        )
    }
}
