package takagi.ru.monica.ui.password

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.domain.provider.PasswordSource
import takagi.ru.monica.ui.model.SecretValueState

class PasswordDetailSnapshotModuleTest {
    @Test
    fun readySnapshotResolvesTheGroupAndReadsTheSelectedEntryOnlyOnce() = runBlocking {
        val groupId = UUID.randomUUID().toString()
        val entries = listOf(
            entry(1, groupId, "first-cipher"),
            entry(2, groupId, "second-cipher"),
            entry(3, UUID.randomUUID().toString(), "other-cipher"),
        )
        var selectedEntryReads = 0
        var secretInspections = 0
        val module = PasswordDetailSnapshotModule(
            observeEntries = { flowOf(entries) },
            observeCustomFields = { flowOf(listOf(CustomField(entryId = 1, title = "OTP", value = "123"))) },
            loadEntry = { id ->
                selectedEntryReads++
                entries.firstOrNull { it.id == id }
            },
            inspectSecret = { candidate ->
                secretInspections++
                if (candidate.id == 2L) {
                    SecretValueState.Unreadable(PasswordSource.KeePass(7L, "uuid-2"))
                } else {
                    SecretValueState.Available("plain-${candidate.id}")
                }
            },
        )

        val state = module.observe(1).filterIsInstance<PasswordDetailSnapshotState.Ready>().first()

        assertEquals(listOf(1L, 2L), state.snapshot.groupPasswords.map { it.id })
        assertEquals(mapOf(1L to "plain-1", 2L to ""), state.snapshot.displayPasswords)
        assertEquals(PasswordSource.KeePass(7L, "uuid-2"), state.snapshot.unavailablePasswordSources[2L])
        assertEquals(listOf("OTP"), state.snapshot.customFields.map { it.title })
        assertEquals(1, selectedEntryReads)
        assertEquals(2, secretInspections)
    }

    @Test
    fun customFieldFailureKeepsTheEntryReadyAndExposesPartialFailure() = runBlocking {
        val error = IllegalStateException("fields unavailable")
        val entry = entry(1, UUID.randomUUID().toString(), "cipher")
        val module = PasswordDetailSnapshotModule(
            observeEntries = { flowOf(listOf(entry)) },
            observeCustomFields = { flow { throw error } },
            loadEntry = { entry },
            inspectSecret = { SecretValueState.Empty },
        )

        val ready = module.observe(1).filterIsInstance<PasswordDetailSnapshotState.Ready>().first()

        assertTrue(ready.snapshot.customFields.isEmpty())
        assertEquals(error, ready.snapshot.customFieldsError)
        assertEquals(1L, ready.snapshot.entry.id)
    }

    @Test
    fun entryRemovalTransitionsTheContinuousSnapshotToNotFound() = runBlocking {
        val entry = entry(1, UUID.randomUUID().toString(), "cipher")
        val entries = MutableStateFlow(listOf(entry))
        val module = PasswordDetailSnapshotModule(
            observeEntries = { entries },
            observeCustomFields = { flowOf(emptyList()) },
            loadEntry = { id -> entries.value.firstOrNull { it.id == id } },
            inspectSecret = { SecretValueState.Empty },
        )

        val ready = CompletableDeferred<Unit>()
        val notFound = CompletableDeferred<PasswordDetailSnapshotState.NotFound>()
        val job = launch {
            module.observe(1).collect { state ->
                when (state) {
                    is PasswordDetailSnapshotState.Ready -> ready.complete(Unit)
                    is PasswordDetailSnapshotState.NotFound -> {
                        notFound.complete(state)
                        currentCoroutineContext().cancel()
                    }
                    else -> Unit
                }
            }
        }
        withTimeout(5_000) { ready.await() }
        entries.value = emptyList()
        val terminalState = withTimeout(5_000) { notFound.await() }
        job.cancelAndJoin()

        assertEquals(PasswordDetailSnapshotState.NotFound, terminalState)
    }

    private fun entry(id: Long, groupId: String, password: String) = PasswordEntry(
        id = id,
        title = "Entry $id",
        website = "",
        username = "user$id",
        password = password,
        passwordGroupId = groupId,
    )
}
