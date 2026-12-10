package takagi.ru.monica.keepass

import android.util.Log
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.passkey.PasskeyCredentialIdCodec

/**
 * Minimal KeePass seam for passkey deletion. The production bridge
 * ([takagi.ru.monica.repository.KeePassCompatibilityBridge]) implements it;
 * tests drive it with a fake.
 */
interface KeePassPasskeyDeleteBridge {
    suspend fun deleteLegacyPasskeys(
        databaseId: Long,
        passkeys: List<PasskeyEntry>
    ): Result<Int>

    suspend fun readLegacyPasskeys(databaseId: Long): Result<List<PasskeyEntry>>
}

class KeePassPasskeyDeleteExecutor(
    private val bridge: KeePassPasskeyDeleteBridge?
) {
    suspend fun delete(
        passkey: PasskeyEntry,
        deleteLocal: suspend (PasskeyEntry) -> Unit
    ): Result<Unit> {
        if (KeePassMonicaPasswordStore.isUiId(passkey.id)) return runCatching { deleteLocal(passkey) }
        val databaseId = passkey.keepassDatabaseId
        if (databaseId != null && passkey.passkeyMode == PasskeyEntry.MODE_KEEPASS_COMPAT) {
            val keepassBridge = bridge ?: return Result.failure(
                IllegalStateException("KeePass bridge unavailable")
            )
            val deletedCount = keepassBridge.deleteLegacyPasskeys(
                databaseId = databaseId,
                passkeys = listOf(passkey)
            ).getOrElse { return Result.failure(it) }
            if (deletedCount <= 0) {
                // A zero count also happens when the KDBX entry was already
                // removed (for example by another KeePass app). Keeping the
                // local row would make it undeletable: every retry reports a
                // failure while the entry stays visible. Prune it only after
                // confirming the credential is genuinely gone from the vault.
                if (!isAbsentFromVault(keepassBridge, databaseId, passkey)) {
                    Log.e(TAG, "KeePass passkey delete affected 0 entries for db=$databaseId")
                    return Result.failure(IllegalStateException("KeePass passkey delete affected 0 entries"))
                }
                Log.w(
                    TAG,
                    "KeePass passkey ${passkey.id} already absent from db=$databaseId; pruning local row"
                )
            }
        }

        deleteLocal(passkey)
        return Result.success(Unit)
    }

    private suspend fun isAbsentFromVault(
        bridge: KeePassPasskeyDeleteBridge,
        databaseId: Long,
        passkey: PasskeyEntry
    ): Boolean {
        val remaining = bridge.readLegacyPasskeys(databaseId).getOrElse { return false }
        return remaining.none { it.matchesCredentialOf(passkey) }
    }

    private fun PasskeyEntry.matchesCredentialOf(other: PasskeyEntry): Boolean {
        val left = PasskeyCredentialIdCodec.normalize(credentialId) ?: credentialId
        val right = PasskeyCredentialIdCodec.normalize(other.credentialId) ?: other.credentialId
        return left == right
    }

    private companion object {
        const val TAG = "KeePassPasskeyDelete"
    }
}
