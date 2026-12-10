package takagi.ru.monica.passkey

import android.content.Context
import android.util.Log
import takagi.ru.monica.data.PasskeyDao
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.PasswordEntryDao
import takagi.ru.monica.data.model.PasskeyBinding
import takagi.ru.monica.data.model.PasskeyBindingCodec
import takagi.ru.monica.keepass.KeePassPasskeyUpdateExecutor
import takagi.ru.monica.keepass.KeePassPasswordUpdateExecutor
import takagi.ru.monica.repository.MdbxRepository

/**
 * 通行密钥与密码条目的双向绑定协同门面 (Coordinator)。
 *
 * 核心职责：
 * 1. 保证绑定、解绑、换绑时，PasskeyEntry (bound_password_id) 与 PasswordEntry (passkey_bindings JSON)
 *    双向原子更新，杜绝单向遗漏。
 * 2. 在密码删除前清空对应关联，杜绝悬空指针 (Dangling Pointer)。
 * 3. 在通行密钥删除前从关联密码中移除元数据，杜绝脏残留。
 * 4. 同步联动 KeePass / MDBX 底层存储，杜绝 Room-only 伪同步。
 */
class PasskeyBindingCoordinator(
    private val passkeyDao: PasskeyDao,
    private val passwordEntryDao: PasswordEntryDao,
    private val keepassPasskeyUpdateExecutor: KeePassPasskeyUpdateExecutor? = null,
    private val mdbxRepository: MdbxRepository? = null,
    private val keepassPasswordUpdateExecutor: KeePassPasswordUpdateExecutor? = null,
    private val resolvePassword: ((PasswordEntry) -> String)? = null
) {
    companion object {
        private const val TAG = "PasskeyBindingCoordinator"

        fun create(
            context: Context,
            keepassPasskeyUpdateExecutor: KeePassPasskeyUpdateExecutor? = null,
            mdbxRepository: MdbxRepository? = null
        ): PasskeyBindingCoordinator {
            val db = PasswordDatabase.getDatabase(context.applicationContext)
            return PasskeyBindingCoordinator(
                passkeyDao = db.passkeyDao(),
                passwordEntryDao = db.passwordEntryDao(),
                keepassPasskeyUpdateExecutor = keepassPasskeyUpdateExecutor,
                mdbxRepository = mdbxRepository
            )
        }
    }

    /**
     * 将 Passkey 绑定到指定的目标密码条目
     */
    suspend fun bindPasskey(
        passkey: PasskeyEntry,
        targetPassword: PasswordEntry
    ): Result<PasskeyEntry> {
        return runCatching {
            val previousPasswordId = passkey.boundPasswordId

            // 1. 更新目标密码的 passkeyBindings
            val newBinding = PasskeyBinding(
                credentialId = passkey.credentialId,
                rpId = passkey.rpId,
                rpName = passkey.rpName,
                userName = passkey.userName,
                userDisplayName = passkey.userDisplayName
            )
            val currentTarget = passwordEntryDao.getPasswordEntryById(targetPassword.id) ?: targetPassword
            val updatedTargetBindings = PasskeyBindingCodec.addBinding(currentTarget.passkeyBindings, newBinding)

            // 2. 若存在原绑定密码且不同于目标密码，从原密码解绑
            val previous = if (previousPasswordId != null && previousPasswordId != targetPassword.id) {
                passwordEntryDao.getPasswordEntryById(previousPasswordId)
            } else {
                null
            }
            val updatedPrevious = previous?.let {
                it to PasskeyBindingCodec.removeBinding(it.passkeyBindings, passkey.credentialId)
            }

            val resolvedMode = when {
                targetPassword.keepassDatabaseId != null -> PasskeyEntry.MODE_KEEPASS_COMPAT
                passkey.isKeePassCompatible() -> PasskeyEntry.MODE_KEEPASS_COMPAT
                else -> passkey.passkeyMode
            }
            val updatedPasskey = passkey.copy(
                boundPasswordId = targetPassword.id,
                categoryId = targetPassword.categoryId,
                keepassDatabaseId = targetPassword.keepassDatabaseId,
                keepassGroupPath = targetPassword.keepassGroupPath,
                mdbxDatabaseId = targetPassword.mdbxDatabaseId,
                mdbxFolderId = targetPassword.mdbxFolderId,
                passkeyMode = resolvedMode
            )
            val keepassUpdates = buildList {
                updatedPrevious?.let { (entry, bindings) ->
                    add(entry to entry.copy(passkeyBindings = bindings))
                }
                add(currentTarget to currentTarget.copy(passkeyBindings = updatedTargetBindings))
            }
            val sameDatabaseCombinedWrite = keepassPasswordUpdateExecutor != null &&
                resolvePassword != null &&
                updatedPasskey.keepassDatabaseId != null &&
                keepassUpdates.all { it.second.keepassDatabaseId == updatedPasskey.keepassDatabaseId }

            // Write KDBX first. A failed backend write must not leave a Room-only binding.
            try {
                if (sameDatabaseCombinedWrite) {
                    keepassPasskeyUpdateExecutor!!.validateCredentialUpdate(
                        existing = passkey,
                        updated = updatedPasskey,
                    ).getOrThrow()
                    keepassPasswordUpdateExecutor!!.syncUpdatedEntriesAndPasskey(
                        updates = keepassUpdates,
                        passkey = updatedPasskey,
                        resolvePassword = resolvePassword!!,
                    ).getOrThrow()
                } else {
                    syncKeePassPasswords(keepassUpdates)
                }
            } catch (error: Throwable) {
                runCatching {
                    syncKeePassPasswords(buildList {
                        updatedPrevious?.let { (entry, _) -> add(entry to entry) }
                        add(currentTarget to currentTarget)
                    })
                }
                throw error
            }

            // 3. 若目标在 KeePass，同步成功后提交 Passkey Room 行。
            val executor = keepassPasskeyUpdateExecutor
            try {
                if (sameDatabaseCombinedWrite) {
                    if (updatedPasskey.hasPersistentId()) passkeyDao.update(updatedPasskey)
                    else passkeyDao.updateBoundPasswordId(updatedPasskey.credentialId, targetPassword.id)
                } else if (executor != null && targetPassword.keepassDatabaseId != null) {
                    executor.update(
                        existing = passkey,
                        updated = updatedPasskey,
                        persistUpdate = { entry ->
                            if (entry.hasPersistentId()) {
                                passkeyDao.update(entry)
                            } else {
                                passkeyDao.updateBoundPasswordId(entry.credentialId, targetPassword.id)
                            }
                        }
                    ).getOrThrow()
                } else if (updatedPasskey.hasPersistentId()) {
                    passkeyDao.update(updatedPasskey)
                } else {
                    passkeyDao.updateBoundPasswordId(updatedPasskey.credentialId, targetPassword.id)
                }
            } catch (error: Throwable) {
                runCatching {
                    syncKeePassPasswords(buildList {
                        updatedPrevious?.let { (entry, _) -> add(entry to entry) }
                        add(currentTarget to currentTarget)
                    })
                }
                throw error
            }

            passwordEntryDao.updatePasskeyBindings(targetPassword.id, updatedTargetBindings)
            if (previousPasswordId != null && previousPasswordId != targetPassword.id) {
                updatedPrevious?.let { (_, updatedPrevBindings) ->
                    passwordEntryDao.updatePasskeyBindings(previousPasswordId, updatedPrevBindings)
                }
            }

            Log.d(TAG, "Successfully bound passkey ${passkey.credentialId} to password ${targetPassword.id}")
            updatedPasskey
        }
    }

    /**
     * 解除 Passkey 的密码绑定
     */
    suspend fun unbindPasskey(
        passkeyRecordId: Long,
        credentialId: String,
        boundPasswordId: Long?
    ): Result<Unit> {
        return runCatching {
            // Read both records before mutating either side so backend writes keep the old snapshot.
            val existing = if (passkeyRecordId > 0L) {
                passkeyDao.getPasskeyByRecordId(passkeyRecordId)
            } else {
                passkeyDao.getPasskeyById(credentialId)
            }

            // 1. Prepare the password-side change and write its KeePass mirror first.
            val boundEntry = boundPasswordId?.let { passwordEntryDao.getPasswordEntryById(it) }
            val updatedBindings = boundEntry?.let {
                PasskeyBindingCodec.removeBinding(it.passkeyBindings, credentialId)
            }
            val updatedPasskey = existing?.copy(boundPasswordId = null)
            val combinedUnbindWrite = existing != null &&
                boundEntry?.keepassDatabaseId != null &&
                existing.keepassDatabaseId == boundEntry.keepassDatabaseId &&
                keepassPasswordUpdateExecutor != null &&
                resolvePassword != null
            if (boundEntry != null && updatedBindings != null) {
                if (combinedUnbindWrite) {
                    keepassPasswordUpdateExecutor!!.syncUpdatedEntriesAndPasskey(
                        updates = listOf(boundEntry to boundEntry.copy(passkeyBindings = updatedBindings)),
                        passkey = updatedPasskey!!,
                        resolvePassword = resolvePassword!!,
                    ).getOrThrow()
                } else {
                    syncKeePassPassword(boundEntry, updatedBindings)
                }
            }

            // 2. Clear the passkey only after its KeePass mirror accepts the change.
            try {
                val executor = keepassPasskeyUpdateExecutor
                if (combinedUnbindWrite) {
                    if (updatedPasskey!!.hasPersistentId()) passkeyDao.update(updatedPasskey)
                    else passkeyDao.updateBoundPasswordId(updatedPasskey.credentialId, null)
                } else if (existing != null && executor != null && existing.keepassDatabaseId != null) {
                    executor.update(
                        existing = existing,
                        updated = existing.copy(boundPasswordId = null),
                        persistUpdate = { entry -> passkeyDao.update(entry) }
                    ).getOrThrow()
                } else if (passkeyRecordId > 0L) {
                    passkeyDao.updateBoundPasswordIdByRecordId(passkeyRecordId, null)
                } else if (credentialId.isNotBlank()) {
                    passkeyDao.updateBoundPasswordId(credentialId, null)
                }
            } catch (error: Throwable) {
                if (boundEntry != null) {
                    runCatching { syncKeePassPassword(boundEntry, boundEntry.passkeyBindings) }
                }
                throw error
            }

            if (boundPasswordId != null && updatedBindings != null) {
                try {
                    passwordEntryDao.updatePasskeyBindings(boundPasswordId, updatedBindings)
                } catch (error: Throwable) {
                    runCatching {
                        boundEntry?.let { entry ->
                            syncKeePassPassword(entry, entry.passkeyBindings)
                        }
                    }
                    runCatching {
                        if (existing != null && keepassPasskeyUpdateExecutor != null && existing.keepassDatabaseId != null) {
                            keepassPasskeyUpdateExecutor.update(
                                existing = existing.copy(boundPasswordId = null),
                                updated = existing,
                                persistUpdate = { entry -> passkeyDao.update(entry) }
                            )?.getOrThrow()
                        } else if (existing != null && passkeyRecordId > 0L) {
                            passkeyDao.updateBoundPasswordIdByRecordId(passkeyRecordId, existing.boundPasswordId)
                        } else if (existing != null && credentialId.isNotBlank()) {
                            passkeyDao.updateBoundPasswordId(credentialId, existing.boundPasswordId)
                        }
                    }
                    throw error
                }
            }

            Log.d(TAG, "Successfully unbound passkey record=$passkeyRecordId cred=$credentialId from password=$boundPasswordId")
        }
    }

    private suspend fun syncKeePassPassword(entry: PasswordEntry, bindings: String) {
        if (keepassPasswordUpdateExecutor == null || resolvePassword == null || entry.keepassDatabaseId == null) return
        keepassPasswordUpdateExecutor.syncUpdatedEntry(
            existingEntry = entry,
            updatedEntry = entry.copy(passkeyBindings = bindings),
            resolvePassword = resolvePassword
        ).getOrThrow()
    }

    private suspend fun syncKeePassPasswords(
        updates: List<Pair<PasswordEntry, PasswordEntry>>
    ) {
        if (updates.isEmpty() || keepassPasswordUpdateExecutor == null || resolvePassword == null) return
        keepassPasswordUpdateExecutor.syncUpdatedEntries(
            updates = updates,
            resolvePassword = resolvePassword
        ).getOrThrow()
    }

    /**
     * 密码条目删除前的生命周期钩子：清理所有指向该密码的 Passkey 关联，防止悬空指针
     */
    suspend fun onPasswordDeleting(passwordId: Long): Result<Int> {
        return runCatching {
            val count = passkeyDao.unlinkPasskeysByPasswordId(passwordId)
            if (count > 0) {
                Log.d(TAG, "Unlinked $count passkeys pointing to deleted password $passwordId")
            }
            count
        }
    }

    /**
     * 批量密码条目删除前的生命周期钩子
     */
    suspend fun onPasswordsDeleting(passwordIds: List<Long>): Result<Int> {
        return runCatching {
            if (passwordIds.isEmpty()) return@runCatching 0
            val count = passkeyDao.unlinkPasskeysByPasswordIds(passwordIds)
            if (count > 0) {
                Log.d(TAG, "Unlinked $count passkeys pointing to ${passwordIds.size} deleted passwords")
            }
            count
        }
    }

    /**
     * Passkey 删除前的生命周期钩子：清理关联密码中的 passkeyBindings 元数据
     */
    suspend fun onPasskeyDeleting(passkey: PasskeyEntry): Result<Unit> {
        return runCatching {
            val boundId = passkey.boundPasswordId ?: return@runCatching
            passwordEntryDao.getPasswordEntryById(boundId)?.let { boundPassword ->
                val updatedBindings = PasskeyBindingCodec.removeBinding(boundPassword.passkeyBindings, passkey.credentialId)
                syncKeePassPassword(boundPassword, updatedBindings)
                try {
                    passwordEntryDao.updatePasskeyBindings(boundId, updatedBindings)
                } catch (error: Throwable) {
                    runCatching { syncKeePassPassword(boundPassword, boundPassword.passkeyBindings) }
                    throw error
                }
                Log.d(TAG, "Removed passkey ${passkey.credentialId} metadata from bound password $boundId")
            }
        }
    }
}
