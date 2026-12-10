package takagi.ru.monica.keepass

import kotlinx.coroutines.CancellationException
import takagi.ru.monica.passkey.PasskeyMoveSourceCleanupException
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.passkey.PasskeyCredentialIdCodec
import takagi.ru.monica.repository.KeePassCompatibilityBridge

class KeePassPasskeyUpdateExecutor(
    private val bridge: KeePassCompatibilityBridge?
) {
    suspend fun validateCredentialUpdate(
        existing: PasskeyEntry,
        updated: PasskeyEntry,
    ): Result<Unit> {
        val keepassBridge = bridge ?: return Result.success(Unit)
        val databaseId = updated.keepassDatabaseId
            ?: return Result.success(Unit)
        if (updated.passkeyMode != PasskeyEntry.MODE_KEEPASS_COMPAT) return Result.success(Unit)
        val conflict = hasTargetCredentialConflict(
            bridge = keepassBridge,
            existing = existing,
            oldDatabaseId = existing.keepassDatabaseId,
            newDatabaseId = databaseId,
            updated = updated,
        ).getOrElse { return Result.failure(it) }
        return if (conflict) {
            Result.failure(KeePassPasskeyCredentialConflictException(updated.credentialId))
        } else {
            Result.success(Unit)
        }
    }

    suspend fun update(
        existing: PasskeyEntry,
        updated: PasskeyEntry,
        persistUpdate: suspend (PasskeyEntry) -> Unit
    ): Result<PasskeyEntry> {
        if (KeePassMonicaPasswordStore.isUiId(updated.id)) return runCatching {
            check(existing.keepassDatabaseId == updated.keepassDatabaseId) { "Use a copy to change original-vault ownership" }
            persistUpdate(updated)
            updated
        }
        val keepassBridge = bridge
        val oldDatabaseId = existing.keepassDatabaseId
        val newDatabaseId = updated.keepassDatabaseId
        val oldManaged = oldDatabaseId != null && existing.passkeyMode == PasskeyEntry.MODE_KEEPASS_COMPAT
        val newManaged = newDatabaseId != null && updated.passkeyMode == PasskeyEntry.MODE_KEEPASS_COMPAT

        if (!takagi.ru.monica.data.FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE) {
            if (!newManaged || keepassBridge == null) {
                return Result.failure(IllegalStateException("KeePass target and bridge required for passkey update"))
            }
        }

        if (keepassBridge == null) {
            persistUpdate(updated)
            return Result.success(updated)
        }

        if (newManaged) {
            val conflictCheck = hasTargetCredentialConflict(
                bridge = keepassBridge,
                existing = existing,
                oldDatabaseId = oldDatabaseId,
                newDatabaseId = newDatabaseId!!,
                updated = updated
            )
            if (conflictCheck.isFailure) {
                return Result.failure(
                    conflictCheck.exceptionOrNull()
                        ?: IllegalStateException("KeePass passkey credential conflict check failed")
                )
            }
            if (conflictCheck.getOrDefault(false)) {
                return Result.failure(KeePassPasskeyCredentialConflictException(updated.credentialId))
            }
            keepassBridge.upsertLegacyPasskeys(
                databaseId = newDatabaseId,
                passkeys = listOf(updated)
            ).getOrElse { return Result.failure(it) }
        }

        val shouldDeleteOld = oldManaged && (
            !newManaged ||
                oldDatabaseId != newDatabaseId
            )

        // Cross-store moves must never delete the KDBX source before the target
        // store and Room projection have accepted the passkey. If source cleanup
        // fails afterwards the caller can retry from a duplicated-but-safe state.
        if (shouldDeleteOld) {
            persistUpdate(updated)
            keepassBridge.deleteLegacyPasskeys(
                databaseId = oldDatabaseId!!,
                passkeys = listOf(existing)
            ).getOrElse { error ->
                if (error is CancellationException) throw error
                return Result.failure(PasskeyMoveSourceCleanupException(error))
            }
            return Result.success(updated)
        }

        persistUpdate(updated)
        return Result.success(updated)
    }

    private suspend fun hasTargetCredentialConflict(
        bridge: KeePassCompatibilityBridge,
        existing: PasskeyEntry,
        oldDatabaseId: Long?,
        newDatabaseId: Long,
        updated: PasskeyEntry
    ): Result<Boolean> {
        val targetCredentialId = normalizedCredentialId(updated.credentialId)
            ?: return Result.success(false)
        val sourceCredentialId = normalizedCredentialId(existing.credentialId)

        val targetPasskeys = bridge.readLegacyPasskeys(newDatabaseId)
            .getOrElse { return Result.failure(it) }
        val hasConflict = targetPasskeys.any { target ->
            if (target.passkeyMode != PasskeyEntry.MODE_KEEPASS_COMPAT) return@any false
            val existingTargetCredentialId = normalizedCredentialId(target.credentialId)
            val isSameSourceCredential = oldDatabaseId == newDatabaseId &&
                sourceCredentialId != null &&
                existingTargetCredentialId == sourceCredentialId
            !isSameSourceCredential && existingTargetCredentialId == targetCredentialId
        }
        return Result.success(hasConflict)
    }

    private fun normalizedCredentialId(value: String?): String? {
        return PasskeyCredentialIdCodec.normalize(value)
            ?: value?.trim()?.takeIf { it.isNotBlank() }
    }
}

class KeePassPasskeyCredentialConflictException(
    credentialId: String
) : IllegalStateException(
    "KeePass target already contains passkey credentialId=${credentialId.takeLast(10)}"
)
