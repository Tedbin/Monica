package takagi.ru.monica.utils

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeePassWriteSessionContractTest {
    @Test
    fun serviceExposesSingleArtifactSessionAndDurableOutcomes() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val writer = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt"
        ).readText()
        assertTrue(source.contains("internal suspend fun <T> executeWriteSession"))
        assertTrue(source.contains("kdbxWriter.commit("))
        assertTrue(source.contains("kdbxWriter.commitPreparedLocked("))
        assertTrue(source.contains("kdbxWriter.commitArtifactLocked("))
        assertTrue(writer.contains("KdbxWriteOutcome.Conflict"))
        assertTrue(writer.contains("KdbxWriteOutcome.Committed"))
        assertTrue(writer.contains("projectionPending"))
        assertTrue(source.contains("encodeDatabaseArtifact("))
        assertTrue(source.contains("writeRecoveryRepository.beginIntent("))
        assertTrue(source.contains("writeRecoveryRepository.markCandidateDurable(transactionId)"))
        assertTrue(source.contains("KeePassWriteRecoveryDecision.decide("))
        assertTrue(writer.contains("currentCoroutineContext().ensureActive()"))
        assertTrue(writer.contains("outcomes[transactionId]"))
        assertTrue(writer.contains("withContext(NonCancellable)"))

        val session = source
            .substringAfter("override suspend fun openSession")
            .substringBefore("override suspend fun currentRevision")
        assertTrue(
            session.indexOf("val currentRevision = currentSourceRevision") <
                session.indexOf("recoverPendingWriteIntents"),
        )
    }

    @Test
    fun confirmedEditorAndSameDatabasePasskeyWorkflowsUseOneMutationBoundary() {
        val editor = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeEntrySaveCoordinator.kt"
        ).readText()
        assertTrue(editor.contains("viewModel.saveNativeEntryDraft("))
        assertFalse(editor.contains("addNativeAttachments("))

        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val nativeDraft = service
            .substringAfter("internal suspend fun saveNativeEntryDraft(")
            .substringBefore("private fun validateNativeFieldNames")
        assertTrue(nativeDraft.contains("mutateDatabase(databaseId)"))
        assertTrue(nativeDraft.contains("remoteChangeSets = pendingChanges"))
        assertTrue(nativeDraft.contains("KeePassWriteProjectionKind.ENTRY_COUNT"))

        val passkey = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/PasskeyBindingCoordinator.kt"
        ).readText()
        assertTrue(passkey.contains("syncUpdatedEntriesAndPasskey"))
        assertTrue(passkey.contains("sameDatabaseCombinedWrite"))

        val passwordViewModel = projectFile(
            "app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt"
        ).readText()
        assertTrue(passwordViewModel.contains("skipKeePassSync"))
        assertTrue(passwordViewModel.contains("KeePass custom field save failed"))
    }

    @Test
    fun legacyWritesRebaseTheLiveActiveVaultInsideTheReadGate() {
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val mutation = service
            .substringAfter("private suspend fun <T> mutateDatabase(")
            .substringBefore("private fun rebaseActiveVaultAfterLegacyWrite(")
        assertTrue(mutation.contains("ActiveVaultReadMutationGate.begin()"))
        assertTrue(mutation.contains("ActiveVaultReadMutationGate.end()"))
        assertTrue(mutation.contains("finally {"))
        assertTrue(mutation.contains("if (commit.outcome is KdbxWriteOutcome.Committed)"))
        assertTrue(mutation.contains("rebaseActiveVaultAfterLegacyWrite(databaseId, writtenDatabase)"))
        val mutationRebase = mutation.indexOf("rebaseActiveVaultAfterLegacyWrite(databaseId, writtenDatabase)")
        val mutationGateEnd = mutation.indexOf("ActiveVaultReadMutationGate.end()")
        assertTrue(mutationRebase in 0 until mutationGateEnd)

        val passkeyCreate = service
            .substringAfter("internal suspend fun createAndBindPasskeyInSameDatabase(")
            .substringBefore("suspend fun updateSecureItem(")
        assertTrue(passkeyCreate.contains("ActiveVaultReadMutationGate.begin()"))
        assertTrue(passkeyCreate.contains("ActiveVaultReadMutationGate.end()"))
        assertTrue(passkeyCreate.contains("finally {"))
        assertTrue(passkeyCreate.contains("rebaseActiveVaultAfterLegacyWrite(databaseId, writtenDatabase)"))
        val passkeyRebase = passkeyCreate.indexOf("rebaseActiveVaultAfterLegacyWrite(databaseId, writtenDatabase)")
        val passkeyGateEnd = passkeyCreate.indexOf("ActiveVaultReadMutationGate.end()")
        assertTrue(passkeyRebase in 0 until passkeyGateEnd)

        val restore = service
            .substringAfter("internal suspend fun restoreRecoveryCopy(")
            .substringBefore("internal suspend fun saveNativeDatabaseCopy(")
        assertTrue(restore.contains("ActiveVaultReadMutationGate.begin()"))
        assertTrue(restore.contains("ActiveVaultReadMutationGate.end()"))
        assertTrue(restore.contains("finally {"))
        val restoreRebase = restore.indexOf("rebaseActiveVaultAfterLegacyWrite(databaseId, restoredDatabase)")
        val restoreGateEnd = restore.indexOf("ActiveVaultReadMutationGate.end()")
        assertTrue(restoreRebase in 0 until restoreGateEnd)

        val passkeyDelete = service
            .substringAfter("suspend fun deletePasskeys(")
            .substringBefore("private fun rebaseActiveVaultAfterOwnedWrite(")
        assertFalse(passkeyDelete.contains("rebaseActiveVaultAfterOwnedWrite"))
    }

    @Test
    fun internalPromotionNeverFallsBackToTruncatingTheOnlyCopy() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val promotion = source.substringAfter("private fun writeInternalStaged")
        assertTrue(promotion.contains("Unable to promote KeePass temporary file"))
        assertFalse(promotion.contains("FileOutputStream(file).use"))
    }

    @Test
    fun steamAndBatchPathsRemainSingleMutationEntrypoints() {
        val steam = projectFile(
            "app/src/main/java/takagi/ru/monica/steam/data/SteamKeePassAccountStore.kt"
        ).readText()
        assertTrue(steam.contains("upsertPasswordEntriesWithAttachments"))
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        assertTrue(service.contains("suspend fun addOrUpdatePasswordEntries("))
        assertTrue(service.contains("requests.forEach"))
    }

    @Test
    fun durableReplacementDefersRemoteNetworkWorkToRevisionOutbox() {
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val replacement = service
            .substringAfter("private suspend fun writeDatabaseArtifact(")
            .substringBefore("private fun cachePersistedDatabase(")
        assertFalse(replacement.contains("syncRemoteWorkingCopy("))
        assertTrue(service.contains("KeePassRemoteUploadPayload"))
        assertTrue(service.contains("getRunnableOutboxForDatabase"))
        assertTrue(service.contains("remoteRevision != workingRevision"))
        assertTrue(service.contains("if (alreadyUploaded)"))

        val worker = projectFile(
            "app/src/main/java/takagi/ru/monica/workers/KeePassRemoteUploadWorker.kt"
        ).readText()
        assertTrue(worker.contains("KeePassWriteRecoveryRepository"))
        assertTrue(worker.contains("getRunnableOutboxes()"))

        val room = projectFile(
            "app/src/main/java/takagi/ru/monica/data/PasswordDatabase.kt"
        ).readText()
        assertTrue(room.contains("version = 86"))
        assertTrue(room.contains("MIGRATION_78_79"))
        assertTrue(room.contains("MIGRATION_79_80"))
        assertTrue(room.contains("MIGRATION_80_81"))
        assertTrue(room.contains("MIGRATION_81_82"))
        assertTrue(room.contains("KeePassWriteIntent::class"))
        assertTrue(room.contains("KeePassRemoteUploadOutbox::class"))
    }

    @Test
    fun safWritesReopenAndSemanticallyVerifyCandidateBeforeProviderMutation() {
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val replacement = service
            .substringAfter("private suspend fun writeDatabaseArtifact(")
            .substringBefore("private fun cachePersistedDatabase(")
        val safVerification = replacement.indexOf("database.sourceType == KeePassDatabaseSourceType.LOCAL_DOCUMENT_URI")
        val providerWrite = replacement.indexOf("writeExternal(")
        assertTrue("SAF candidate must be reopened before provider write", safVerification >= 0 && safVerification < providerWrite)
        assertTrue(replacement.contains("KeePassDatabaseSettingsEditor.verifyEquivalentCandidate"))
        assertTrue(replacement.contains("saf-candidate-verification"))

        val editor = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/KeePassDatabaseSettings.kt"
        ).readText()
        val verifier = editor
            .substringAfter("fun verifyEquivalentCandidate(")
            .substringBefore("fun snapshot(")
        assertTrue(verifier.contains("semanticContentEquals(expected, candidate)"))
        assertTrue(verifier.contains("workProfile(expected).semanticallyEquals(workProfile(candidate))"))
        assertTrue(verifier.contains("hasSameBinaries"))
        assertTrue(verifier.contains("publicCustomData"))
    }

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("../$path"))
        return candidates.firstOrNull(File::exists)
            ?: error("Unable to locate project file: $path")
    }
}
