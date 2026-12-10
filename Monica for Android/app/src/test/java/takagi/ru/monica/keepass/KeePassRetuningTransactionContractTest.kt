package takagi.ru.monica.keepass

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class KeePassRetuningTransactionContractTest {
    @Test
    fun `retuning authenticates and binds the base before building a candidate`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt",
        ).readText()
        val retuning = source.substringAfter("internal suspend fun retuneNativeDatabase")
            .substringBefore("internal suspend fun changeMasterCredentials")

        val authentication = retuning.indexOf("retuning-authentication")
        val candidateBuild = retuning.indexOf("KeePassDatabaseSettingsEditor.retune")
        assertTrue("retuning must decode the current base first", authentication >= 0)
        assertTrue("candidate construction must follow credential verification", candidateBuild > authentication)
        assertTrue(retuning.contains("expectedBaseRevision = request.baseRevision"))
        assertTrue(retuning.contains("request.credentials"))
        assertTrue(retuning.contains("KeePassDatabaseSettingsEditor.verifyRetunedCandidate"))
        assertTrue(retuning.contains("verificationMode = CandidateVerificationMode.FULL_CREDENTIAL_REOPEN"))
    }

    @Test
    fun `candidate verification happens before the durable write intent`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt",
        ).readText()
        val writer = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt",
        ).readText()

        val verification = writer.indexOf("adapters.source.verifyCandidate(")
        val candidateVerifier = writer.indexOf("plan.candidateVerifier?.invoke", verification)
        val intent = writer.indexOf("adapters.ledger.beginIntent(", candidateVerifier)
        assertTrue(verification >= 0)
        assertTrue(candidateVerifier > verification)
        assertTrue(intent > candidateVerifier)
        assertTrue(source.contains("credentials = plan.updatedDatabase.credentials"))
    }

    @Test
    fun `metadata API remains cryptographically closed`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/KeePassDatabaseSettings.kt",
        ).readText()
        val metadata = source.substringAfter("internal data class KeePassDatabaseMetadataUpdate")
            .substringBefore("internal data class KeePassDatabaseRetuningRequest")
        assertTrue(!metadata.contains("cipherAlgorithm"))
        assertTrue(!metadata.contains("kdfAlgorithm"))
        assertTrue(!metadata.contains("memoryBytes"))
        assertTrue(!metadata.contains("parallelism"))
    }

    private fun projectFile(relativePath: String): File {
        var directory: File? = File(System.getProperty("user.dir") ?: ".")
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
