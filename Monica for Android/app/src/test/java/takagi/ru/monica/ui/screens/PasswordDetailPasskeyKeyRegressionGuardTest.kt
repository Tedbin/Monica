package takagi.ru.monica.ui.screens

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class PasswordDetailPasskeyKeyRegressionGuardTest {

    @Test
    fun detailScreenDeclaresOnlyOnePasskeyLazyItemKey() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/screens/PasswordDetailScreen.kt"
        ).readText()
        val passkeyItemCount = Regex("""item\(\s*"passkeys"\s*\)""")
            .findAll(source)
            .count()

        assertEquals(
            "Password detail must not declare multiple LazyColumn items with the same passkeys key.",
            1,
            passkeyItemCount
        )
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!
        }
        return File(directory, relativePath)
    }
}
