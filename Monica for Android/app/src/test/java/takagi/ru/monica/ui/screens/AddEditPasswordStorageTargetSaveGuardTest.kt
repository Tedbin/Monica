package takagi.ru.monica.ui.screens

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.testing.readSourceText

class AddEditPasswordStorageTargetSaveGuardTest {

    @Test
    fun editReportsNonReadyResolutionBeforeFallingBackToDefaultTarget() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt"
        ).readSourceText()
        val handleSaveBody = source
            .substringAfter("val handleSave: () -> Unit = handleSave@{")
            .substringBefore("val storageTargetsForSave = saveTargets")
        val guardIndex = handleSaveBody.indexOf("isEditing &&")
        val fallbackIndex = handleSaveBody.indexOf("saveTargets.isEmpty()")

        assertTrue(
            "Edit saves must handle the resolved target before the empty-selection fallback.",
            guardIndex >= 0 && fallbackIndex > guardIndex
        )
        assertTrue(
            "A non-Ready edit resolution must stop the save instead of retargeting to the default database.",
            handleSaveBody.substring(guardIndex, fallbackIndex)
                .contains("saveResolution !is BusinessStorageTargetResolution.Ready")
        )
        assertTrue(
            "Non-Ready edit resolutions must surface the resolver message or blocked-operation dialog.",
            handleSaveBody.contains("saveResolution.userMessage(context)") &&
                handleSaveBody.contains("blockedKeePassOperation = blocked")
        )
    }

    private fun projectFile(relativePath: String): File {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            candidates += File(dir, relativePath)
            dir = dir.parentFile
        }

        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find project file: $relativePath from ${System.getProperty("user.dir")}")
    }
}
