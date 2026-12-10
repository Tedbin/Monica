package takagi.ru.monica.keepass

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why a registered KDBX cannot be opened right now. */
internal enum class ActiveVaultStartSourceAccess {
    AVAILABLE,

    /** The persisted external URI grant is gone; the file must be re-selected. */
    PERMISSION_LOST,

    /** The local file no longer exists or the row is otherwise unusable. */
    UNAVAILABLE,
}

/**
 * One registered KDBX as shown on the single-vault start surface.
 *
 * It carries no credential material: a password or key file is only ever part
 * of one explicit open attempt.
 */
internal data class ActiveVaultStartDatabase(
    val databaseId: Long,
    val name: String,
    val readOnly: Boolean,
    val requiresKeyFile: Boolean,
    val sourceAccess: ActiveVaultStartSourceAccess = ActiveVaultStartSourceAccess.AVAILABLE,
)

/**
 * Startup surface state for the single active vault.
 *
 * [NoVault] is the first-run state. [Ready] means a registered database is
 * selected but locked. [Opened] is a one-shot navigation signal: the caller
 * must acknowledge it with [ActiveVaultStartCoordinator.consumeOpened].
 */
internal sealed interface ActiveVaultStartState {
    data object NoVault : ActiveVaultStartState

    data class Ready(
        val database: ActiveVaultStartDatabase,
        val databases: List<ActiveVaultStartDatabase>,
    ) : ActiveVaultStartState

    data class Opening(val database: ActiveVaultStartDatabase) : ActiveVaultStartState

    data class OpenFailed(
        val database: ActiveVaultStartDatabase,
        val failure: ActiveVaultFailure,
        val databases: List<ActiveVaultStartDatabase>,
    ) : ActiveVaultStartState

    /** Explicit failure state for a lost URI grant or a missing source file. */
    data class Unavailable(
        val database: ActiveVaultStartDatabase,
        val failure: ActiveVaultFailure,
        val databases: List<ActiveVaultStartDatabase>,
    ) : ActiveVaultStartState

    data class Opened(val database: ActiveVaultStartDatabase) : ActiveVaultStartState
}

/**
 * Side effects the start surface needs. Implementations must not supply a
 * stored credential: [open] is only called with the attempt's explicit
 * credential, and [lock] must revoke the runtime session and clear the active
 * read surface without restoring anything.
 */
internal interface ActiveVaultStartEnvironment {
    fun listDatabases(): List<ActiveVaultStartDatabase>

    fun open(databaseId: Long, credential: ActiveVaultCredential): ActiveVaultOpenResult

    fun lock()
}

/**
 * Fail-closed state machine behind the KDX-07 startup surface.
 *
 * A switch always locks the previous session before the new database becomes
 * selectable. A failed or cancelled open leaves the runtime locked; the old
 * session, lease and list are never restored. Late results from a superseded
 * attempt are discarded and force a lock as well.
 */
internal class ActiveVaultStartCoordinator(
    private val environment: ActiveVaultStartEnvironment,
    initialDatabaseId: Long? = null,
) {
    private val _state = MutableStateFlow<ActiveVaultStartState>(ActiveVaultStartState.NoVault)
    val state: StateFlow<ActiveVaultStartState> = _state.asStateFlow()

    private var selectedDatabaseId: Long? = initialDatabaseId
    private var knownDatabases: List<ActiveVaultStartDatabase> = emptyList()
    private var generation: Long = 0L

    @Synchronized
    fun selectedDatabase(): ActiveVaultStartDatabase? = when (val current = _state.value) {
        ActiveVaultStartState.NoVault -> null
        is ActiveVaultStartState.Ready -> current.database
        is ActiveVaultStartState.Opening -> current.database
        is ActiveVaultStartState.OpenFailed -> current.database
        is ActiveVaultStartState.Unavailable -> current.database
        is ActiveVaultStartState.Opened -> current.database
    }

    /**
     * Re-reads the registered database list. It never opens or unlocks
     * anything and is ignored while an open attempt is in flight.
     */
    @Synchronized
    fun refresh(): ActiveVaultStartState {
        val current = _state.value
        if (current is ActiveVaultStartState.Opening) return current
        val databases = environment.listDatabases()
        knownDatabases = databases
        if (databases.isEmpty()) {
            selectedDatabaseId = null
            return publish(ActiveVaultStartState.NoVault)
        }
        val selected = databases.firstOrNull { it.databaseId == selectedDatabaseId }
            ?: databases.first()
        selectedDatabaseId = selected.databaseId
        return publish(selectedState(selected, databases))
    }

    /**
     * Selects a database for the next open attempt.
     *
     * This is the explicit switch entry: the runtime is locked and the active
     * read surface cleared before the new database is selected, so a failure or
     * cancellation cannot fall back to the previous vault.
     */
    @Synchronized
    fun switchTo(databaseId: Long): ActiveVaultStartState {
        generation += 1L
        environment.lock()
        selectedDatabaseId = databaseId
        val databases = environment.listDatabases()
        knownDatabases = databases
        val selected = databases.firstOrNull { it.databaseId == databaseId }
            ?: return publish(ActiveVaultStartState.NoVault)
        return publish(selectedState(selected, databases))
    }

    /**
     * One explicit open attempt. The credential must come from the current
     * user input; there is no stored-credential or bypass variant.
     *
     * It accepts both [ActiveVaultStartState.Ready] and a recoverable
     * [ActiveVaultStartState.OpenFailed], so an incorrect or empty submission
     * does not block subsequent attempts or require leaving the screen.
     */
    fun open(
        credential: ActiveVaultCredential,
        postSync: (() -> Boolean)? = null,
    ): ActiveVaultStartState {
        val database: ActiveVaultStartDatabase
        val databases: List<ActiveVaultStartDatabase>
        val token: Long
        synchronized(this) {
            val current = _state.value
            val selection = when (current) {
                is ActiveVaultStartState.Ready -> current.database to current.databases
                is ActiveVaultStartState.OpenFailed -> current.database to current.databases
                else -> return current
            }
            database = selection.first
            databases = selection.second
            when (database.sourceAccess) {
                ActiveVaultStartSourceAccess.PERMISSION_LOST,
                ActiveVaultStartSourceAccess.UNAVAILABLE ->
                    return publish(ActiveVaultStartState.Unavailable(
                        database,
                        ActiveVaultFailure.SourceUnavailable,
                        databases,
                    ))
                ActiveVaultStartSourceAccess.AVAILABLE -> Unit
            }
            token = ++generation
            _state.value = ActiveVaultStartState.Opening(database)
        }

        val result = try {
            environment.open(database.databaseId, credential)
        } catch (_: Exception) {
            ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceUnavailable)
        }

        if (result is ActiveVaultOpenResult.Opened && postSync != null) {
            val syncSuccess = try {
                postSync()
            } catch (_: Exception) {
                false
            }
            if (!syncSuccess) {
                synchronized(this) {
                    if (token == generation) {
                        environment.lock()
                        return publish(failureState(database, ActiveVaultFailure.Locked))
                    }
                }
            }
        }

        synchronized(this) {
            if (token != generation) {
                // A cancel or switch superseded this attempt. The authority may
                // already have published a session, so revoke it unconditionally.
                environment.lock()
                return _state.value
            }
            return publish(
                when (result) {
                    is ActiveVaultOpenResult.Opened ->
                        ActiveVaultStartState.Opened(database)
                    is ActiveVaultOpenResult.Failed ->
                        failureState(database, result.failure)
                }
            )
        }
    }

    /** Cancels an in-flight attempt and guarantees the runtime stays locked. */
    @Synchronized
    fun cancelOpen(): ActiveVaultStartState {
        val current = _state.value
        if (current !is ActiveVaultStartState.Opening) return current
        generation += 1L
        environment.lock()
        return publish(readyState(current.database))
    }

    /** Records a failure produced before the open call (credential building). */
    @Synchronized
    fun failCredential(failure: ActiveVaultFailure): ActiveVaultStartState {
        val current = _state.value
        val database = when (current) {
            is ActiveVaultStartState.Ready -> current.database
            is ActiveVaultStartState.OpenFailed -> current.database
            is ActiveVaultStartState.Opening -> current.database
            else -> return current
        }
        generation += 1L
        return publish(failureState(database, failure))
    }

    /**
     * Records a failure that happened after the authority published a session
     * (for example the read surface could not build its index). The runtime is
     * revoked so no half-open surface survives.
     */
    @Synchronized
    fun reportFailure(failure: ActiveVaultFailure): ActiveVaultStartState {
        val database = when (val current = _state.value) {
            is ActiveVaultStartState.Ready -> current.database
            is ActiveVaultStartState.Opening -> current.database
            is ActiveVaultStartState.Opened -> current.database
            else -> return _state.value
        }
        generation += 1L
        environment.lock()
        return publish(failureState(database, failure))
    }

    /** Dismisses a failure and returns to the locked selection. */
    @Synchronized
    fun dismissFailure(): ActiveVaultStartState {
        val current = _state.value
        return when (current) {
            is ActiveVaultStartState.OpenFailed -> publish(readyState(current.database))
            is ActiveVaultStartState.Unavailable -> publish(readyState(current.database))
            else -> current
        }
    }

    /** Acknowledges the navigation signal emitted by a successful open. */
    @Synchronized
    fun consumeOpened(): ActiveVaultStartState {
        val current = _state.value
        if (current !is ActiveVaultStartState.Opened) return current
        return publish(readyState(current.database))
    }

    @Synchronized
    @VisibleForTesting
    fun resetForTesting(): ActiveVaultStartState {
        generation += 1L
        selectedDatabaseId = null
        knownDatabases = emptyList()
        _state.value = ActiveVaultStartState.NoVault
        return _state.value
    }

    private fun selectedState(
        selected: ActiveVaultStartDatabase,
        databases: List<ActiveVaultStartDatabase>,
    ): ActiveVaultStartState = when (selected.sourceAccess) {
        ActiveVaultStartSourceAccess.PERMISSION_LOST,
        ActiveVaultStartSourceAccess.UNAVAILABLE -> ActiveVaultStartState.Unavailable(
            database = selected,
            failure = ActiveVaultFailure.SourceUnavailable,
            databases = databases,
        )
        ActiveVaultStartSourceAccess.AVAILABLE -> ActiveVaultStartState.Ready(
            database = selected,
            databases = databases,
        )
    }

    private fun failureState(
        database: ActiveVaultStartDatabase,
        failure: ActiveVaultFailure,
    ): ActiveVaultStartState = when (failure) {
        ActiveVaultFailure.Cancelled -> readyState(database)
        ActiveVaultFailure.SourceUnavailable,
        ActiveVaultFailure.CredentialSourceUnavailable -> ActiveVaultStartState.Unavailable(
            database = database,
            failure = failure,
            databases = knownDatabases,
        )
        else -> ActiveVaultStartState.OpenFailed(
            database = database,
            failure = failure,
            databases = knownDatabases,
        )
    }

    private fun readyState(database: ActiveVaultStartDatabase): ActiveVaultStartState {
        val databases = if (knownDatabases.any { it.databaseId == database.databaseId }) {
            knownDatabases
        } else {
            knownDatabases + database
        }
        return ActiveVaultStartState.Ready(database = database, databases = databases)
    }

    private fun publish(next: ActiveVaultStartState): ActiveVaultStartState {
        _state.value = next
        return next
    }
}
