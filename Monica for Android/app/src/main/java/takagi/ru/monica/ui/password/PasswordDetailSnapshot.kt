package takagi.ru.monica.ui.password

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.passwordProjectKey
import takagi.ru.monica.domain.provider.PasswordSource
import takagi.ru.monica.ui.model.SecretValueState

/**
 * The state consumed by the password detail renderer.
 *
 * The module deliberately keeps loading and failure semantics separate from a ready snapshot so
 * the screen does not have to infer them from an empty entry or an empty custom-field list.
 */
sealed interface PasswordDetailSnapshotState {
    data object Loading : PasswordDetailSnapshotState

    data class Ready(val snapshot: PasswordDetailSnapshot) : PasswordDetailSnapshotState

    data object NotFound : PasswordDetailSnapshotState

    data class Failed(val error: Throwable) : PasswordDetailSnapshotState
}

data class PasswordDetailSnapshot(
    val entry: PasswordEntry,
    val groupPasswords: List<PasswordEntry>,
    val secretStates: Map<Long, SecretValueState>,
    val customFields: List<CustomField>,
    val customFieldsError: Throwable? = null,
) {
    val displayPasswords: Map<Long, String> = secretStates.mapValues { (_, state) ->
        when (state) {
            is SecretValueState.Available -> state.value
            SecretValueState.Empty,
            SecretValueState.Hidden,
            is SecretValueState.Unreadable -> ""
        }
    }

    val unavailablePasswordSources: Map<Long, PasswordSource> = secretStates.mapNotNull { (id, state) ->
        (state as? SecretValueState.Unreadable)?.source?.let { id to it }
    }.toMap()
}

/**
 * Aggregates the entry projection, replica grouping, secret availability and custom fields.
 *
 * The interface is intentionally function-based: production supplies Room/provider adapters,
 * while tests can supply in-memory flows without constructing Compose or a ViewModel.
 */
class PasswordDetailSnapshotModule(
    private val observeEntries: () -> Flow<List<PasswordEntry>>,
    private val observeCustomFields: (Long) -> Flow<List<CustomField>>,
    private val loadEntry: suspend (Long) -> PasswordEntry?,
    private val inspectSecret: (PasswordEntry) -> SecretValueState,
    private val isEntryAllowed: (PasswordEntry) -> Boolean = { true },
) {
    fun observe(passwordId: Long): Flow<PasswordDetailSnapshotState> {
        if (passwordId <= 0L) return flowOf(PasswordDetailSnapshotState.NotFound)

        val fields: Flow<CustomFieldsResult> = observeCustomFields(passwordId)
            .map(::availableCustomFields)
            .catch { emit(CustomFieldsResult.Failed(it)) }

        return combine(observeEntries(), fields) { entries, customFieldsResult ->
            buildSnapshot(passwordId, entries, customFieldsResult)
        }
            .map { result ->
                when (result) {
                    is SnapshotBuildResult.Ready -> PasswordDetailSnapshotState.Ready(result.snapshot)
                    SnapshotBuildResult.NotFound -> PasswordDetailSnapshotState.NotFound
                }
            }
            .onStart { emit(PasswordDetailSnapshotState.Loading) }
            .catch { emit(PasswordDetailSnapshotState.Failed(it)) }
            .flowOn(Dispatchers.IO)
    }

    private fun availableCustomFields(fields: List<CustomField>): CustomFieldsResult =
        CustomFieldsResult.Available(fields)

    private suspend fun buildSnapshot(
        passwordId: Long,
        entries: List<PasswordEntry>,
        customFieldsResult: CustomFieldsResult,
    ): SnapshotBuildResult {
        val entry = (loadEntry(passwordId) ?: entries.firstOrNull { it.id == passwordId })
            ?.takeIf(isEntryAllowed)
            ?: return SnapshotBuildResult.NotFound
        val candidates = (if (entries.any { it.id == entry.id }) {
            entries.map { candidate -> if (candidate.id == entry.id) entry else candidate }
        } else {
            entries + entry
        }).filter(isEntryAllowed)
        val groupPasswords = resolvePasswordDetailGroup(candidates, entry)
            .ifEmpty { listOf(entry) }
        val secretStates = groupPasswords.associate { candidate ->
            candidate.id to inspectSecret(candidate)
        }
        return SnapshotBuildResult.Ready(
            PasswordDetailSnapshot(
                entry = entry,
                groupPasswords = groupPasswords,
                secretStates = secretStates,
                customFields = when (customFieldsResult) {
                    is CustomFieldsResult.Available -> customFieldsResult.fields
                    is CustomFieldsResult.Failed -> emptyList()
                },
                customFieldsError = (customFieldsResult as? CustomFieldsResult.Failed)?.error,
            )
        )
    }

    private sealed interface CustomFieldsResult {
        data class Available(val fields: List<CustomField>) : CustomFieldsResult
        data class Failed(val error: Throwable) : CustomFieldsResult
    }

    private sealed interface SnapshotBuildResult {
        data class Ready(val snapshot: PasswordDetailSnapshot) : SnapshotBuildResult
        data object NotFound : SnapshotBuildResult
    }
}

internal fun resolvePasswordDetailGroup(
    allPasswords: List<PasswordEntry>,
    entry: PasswordEntry,
): List<PasswordEntry> {
    val key = entry.passwordProjectKey()
    val candidates = if (allPasswords.isEmpty()) {
        listOf(entry)
    } else {
        allPasswords.map { candidate -> if (candidate.id == entry.id) entry else candidate }
    }
    return candidates.filter { it.passwordProjectKey() == key }
        .sortedWith(
            compareBy<PasswordEntry> {
                when {
                    it.isLocalOnlyEntry() -> 0
                    it.isKeePassEntry() -> 1
                    it.isMdbxEntry() -> 2
                    else -> 3
                }
            }
                .thenBy { it.keepassDatabaseId ?: Long.MAX_VALUE }
                .thenBy { it.mdbxDatabaseId ?: Long.MAX_VALUE }
                .thenBy { it.bitwardenVaultId ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )
}
