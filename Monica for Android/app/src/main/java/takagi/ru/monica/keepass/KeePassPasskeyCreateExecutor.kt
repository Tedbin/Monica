package takagi.ru.monica.keepass

import android.util.Log
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.repository.KeePassCompatibilityBridge

internal data class PasskeyCreateAndBindRequest(
    val actionId: String,
    val passkey: PasskeyEntry,
    val passwordRecordId: Long,
    val expectedPasswordUuid: String,
) {
    val databaseId: Long
        get() = requireNotNull(passkey.keepassDatabaseId) { "Passkey keepassDatabaseId must not be null" }
}

internal sealed interface PasskeyCreationOutcome {
    data class Ready(val transactionId: String, val revision: KeePassSourceRevision) : PasskeyCreationOutcome
    data class CommittedNeedsRecovery(val transactionId: String) : PasskeyCreationOutcome
    data class NotCommitted(val cause: Throwable) : PasskeyCreationOutcome
}

class KeePassPasskeyCreateExecutor(
    private val bridge: KeePassCompatibilityBridge?
) {
    suspend fun create(
        passkey: PasskeyEntry,
        insertPasskey: suspend (PasskeyEntry) -> Unit,
        rollbackPasskey: suspend (String) -> Unit
    ): Boolean {
        val databaseId = passkey.keepassDatabaseId
        val keepassBridge = bridge

        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            if (databaseId == null || keepassBridge == null || passkey.passkeyMode != PasskeyEntry.MODE_KEEPASS_COMPAT) {
                Log.e(TAG, "Create passkey rejected: KeePass target, bridge and compat mode required (databaseId=$databaseId, bridge=${keepassBridge != null}, mode=${passkey.passkeyMode})")
                return false
            }
        }

        insertPasskey(passkey)
        if (databaseId == null || passkey.passkeyMode != PasskeyEntry.MODE_KEEPASS_COMPAT) {
            return true
        }

        if (keepassBridge == null) {
            Log.w(TAG, "Create passkey skipped KeePass sync because bridge is unavailable")
            rollbackPasskey(passkey.credentialId)
            return false
        }

        val syncResult = keepassBridge.upsertLegacyPasskeys(
            databaseId = databaseId,
            passkeys = listOf(passkey)
        )
        if (syncResult.isFailure) {
            rollbackPasskey(passkey.credentialId)
            Log.e(TAG, "KeePass passkey write failed: ${syncResult.exceptionOrNull()?.message}")
            return false
        }

        return true
    }

    internal suspend fun createAndBindInSameDatabase(
        request: PasskeyCreateAndBindRequest,
        insertPasskey: (suspend (PasskeyEntry) -> Unit)? = null,
        rollbackPasskey: (suspend (String) -> Unit)? = null,
    ): PasskeyCreationOutcome {
        val databaseId = request.passkey.keepassDatabaseId
        val keepassBridge = bridge

        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            if (databaseId == null || keepassBridge == null || request.passkey.passkeyMode != PasskeyEntry.MODE_KEEPASS_COMPAT) {
                val errorMsg = "Create and bind passkey rejected: KeePass target, bridge and compat mode required (databaseId=$databaseId, bridge=${keepassBridge != null}, mode=${request.passkey.passkeyMode})"
                Log.e(TAG, errorMsg)
                val ex = IllegalStateException(errorMsg)
                rollbackPasskey?.invoke(request.passkey.credentialId)
                return PasskeyCreationOutcome.NotCommitted(ex)
            }
        }

        if (keepassBridge == null) {
            Log.w(TAG, "Create and bind passkey skipped KeePass sync because bridge is unavailable")
            val ex = IllegalStateException("KeePass bridge unavailable")
            rollbackPasskey?.invoke(request.passkey.credentialId)
            return PasskeyCreationOutcome.NotCommitted(ex)
        }

        return try {
            val commit = keepassBridge.createAndBindPasskeyInSameDatabase(request)
            when (val outcome = commit.outcome) {
                is KdbxWriteOutcome.Committed -> {
                    if (outcome.projectionPending) {
                        Log.w(TAG, "Passkey create and bind candidate durable but projection pending tx=${commit.transactionId}")
                        PasskeyCreationOutcome.CommittedNeedsRecovery(commit.transactionId)
                    } else {
                        insertPasskey?.invoke(request.passkey.copy(boundPasswordId = request.passwordRecordId))
                        PasskeyCreationOutcome.Ready(commit.transactionId, outcome.revision)
                    }
                }
                is KdbxWriteOutcome.DurableNeedsRecovery -> {
                    Log.w(TAG, "Passkey create and bind candidate durable despite failure tx=${commit.transactionId}", outcome.cause)
                    PasskeyCreationOutcome.CommittedNeedsRecovery(commit.transactionId)
                }
                is KdbxWriteOutcome.NotCommitted -> {
                    rollbackPasskey?.invoke(request.passkey.credentialId)
                    PasskeyCreationOutcome.NotCommitted(outcome.cause)
                }
                is KdbxWriteOutcome.Conflict -> {
                    val ex = KeePassChangeConflictException(
                        changeId = request.actionId,
                        entryUuid = request.expectedPasswordUuid,
                        reason = "KeePass write session revision conflict: expected=${outcome.expected}, actual=${outcome.actual}"
                    )
                    rollbackPasskey?.invoke(request.passkey.credentialId)
                    PasskeyCreationOutcome.NotCommitted(ex)
                }
                KdbxWriteOutcome.NoChange -> {
                    val ex = IllegalStateException("KeePass write session made no changes for passkey create and bind")
                    rollbackPasskey?.invoke(request.passkey.credentialId)
                    PasskeyCreationOutcome.NotCommitted(ex)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Exception during createAndBindInSameDatabase", t)
            rollbackPasskey?.invoke(request.passkey.credentialId)
            PasskeyCreationOutcome.NotCommitted(t)
        }
    }

    private companion object {
        const val TAG = "KeePassPasskeyCreate"
    }
}
