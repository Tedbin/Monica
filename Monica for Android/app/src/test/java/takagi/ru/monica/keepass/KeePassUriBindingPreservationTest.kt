package takagi.ru.monica.keepass

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.viewmodel.PasswordViewModel

class KeePassUriBindingPreservationTest {

    @Test
    fun mergeKeePassUrlWithExisting_preservesLocallyAddedUrls() {
        val existingWebsite = "https://example.com, dq3s.b4e5w4dqwde.com"
        val incomingUrl = "https://example.com"
        val merged = PasswordViewModel.mergeKeePassUrlWithExisting(existingWebsite, incomingUrl)
        assertEquals("https://example.com, dq3s.b4e5w4dqwde.com", merged)
    }

    @Test
    fun mergeKeePassUrlWithExisting_doesNotDuplicateEquivalentUrls() {
        val existingWebsite = "https://example.com"
        val incomingUrl = "http://example.com/"
        val merged = PasswordViewModel.mergeKeePassUrlWithExisting(existingWebsite, incomingUrl)
        assertEquals("http://example.com/", merged)
    }

    @Test
    fun mergeKeePassUrlWithExisting_handlesEmptyExisting() {
        val existingWebsite = ""
        val incomingUrl = "https://example.com"
        val merged = PasswordViewModel.mergeKeePassUrlWithExisting(existingWebsite, incomingUrl)
        assertEquals("https://example.com", merged)
    }

    @Test
    fun mergeKeePassUrlWithExisting_handlesEmptyIncoming() {
        val existingWebsite = "https://example.com, dq3s.b4e5w4dqwde.com"
        val incomingUrl = ""
        val merged = PasswordViewModel.mergeKeePassUrlWithExisting(existingWebsite, incomingUrl)
        assertEquals("https://example.com, dq3s.b4e5w4dqwde.com", merged)
    }

    @Test
    fun mergeKeePassUrlWithExisting_appendsPreservedLocalUrlsToNewIncoming() {
        val existingWebsite = "https://old.com, dq3s.b4e5w4dqwde.com"
        val incomingUrl = "https://new.com"
        val merged = PasswordViewModel.mergeKeePassUrlWithExisting(existingWebsite, incomingUrl)
        assertEquals("https://new.com, https://old.com, dq3s.b4e5w4dqwde.com", merged)
    }

    @Test
    fun passwordViewModel_upsertKeePassEntries_mustSafelyMergeUrlAndPreserveAppPackage() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt"
        ).readText()
        val upsertBlock = source
            .substringAfter("private suspend fun upsertKeePassEntries(")
            .substringBefore("private suspend fun saveKeePassCustomFields(")

        assertTrue(
            "upsertKeePassEntries must call mergeKeePassUrlWithExisting to protect local multi-URL bindings",
            upsertBlock.contains("mergeKeePassUrlWithExisting(existing.website, item.url)")
        )
        assertTrue(
            "upsertKeePassEntries must preserve existing appPackageName when incoming item is blank",
            upsertBlock.contains("if (item.appPackageName.isNotBlank()) item.appPackageName else existing.appPackageName")
        )
        assertTrue(
            "upsertKeePassEntries must preserve existing appName when incoming item is blank",
            upsertBlock.contains("if (item.appName.isNotBlank()) item.appName else existing.appName")
        )
    }

    @Test
    fun keePassKdbxService_matchByKey_mustSupportMultiUrlMatching() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val matchBlock = source
            .substringAfter("private fun matchByKey(")
            .substringBefore("private fun matchesPasswordEntry(")

        assertTrue(
            "matchByKey must check URL token overlaps with PasswordWebsiteCodec",
            matchBlock.contains("PasswordWebsiteCodec.parse") &&
                matchBlock.contains("PasswordWebsiteCodec.normalizeForKey")
        )
    }

    @Test
    fun autofillPickerActivityV2_saveUriBinding_mustUpdateRoomImmediately() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivityV2.kt"
        ).readText()
        val saveBlock = source
            .substringAfter("private fun saveUriBinding(password: PasswordEntry)")
            .substringBefore("private fun copyToClipboard")

        val roomUpdateIndex = saveBlock.indexOf("repository.updatePasswordEntry(updatedEntry)")
        val syncUpdatedEntryIndex = saveBlock.indexOf("keepassUpdateExecutor.syncUpdatedEntry")

        assertTrue("Room update must exist in saveUriBinding", roomUpdateIndex != -1)
        assertTrue("KeePass sync must exist in saveUriBinding", syncUpdatedEntryIndex != -1)
        assertTrue(
            "Room update must precede KeePass sync to guarantee zero-latency UI persistence",
            roomUpdateIndex < syncUpdatedEntryIndex
        )
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!.canonicalFile
        }
        return File(directory, relativePath)
    }
}
