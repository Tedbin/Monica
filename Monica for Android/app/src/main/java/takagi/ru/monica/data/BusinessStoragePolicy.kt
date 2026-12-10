package takagi.ru.monica.data

import takagi.ru.monica.data.model.StorageTarget

/**
 * 统一业务存储策略。
 *
 * 规范普通业务流程（查看、搜索、收藏、编辑、自动填充、Credential Provider等）中允许读写的目标与归属。
 * 在 KeePass-Only 业务存储模式下（FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE == false）：
 * 1. 普通业务条目仅允许已登记且归属于可用 KeePass 数据库的条目；
 * 2. 严禁多后端冲突归属与未登记的废弃投影；
 * 3. 隔离 Monica 本地库条目，但保留维护、登记、查询投影恢复以及受限的旧数据迁移/导出读取。
 */
object BusinessStoragePolicy {

    /**
     * 判断密码条目是否符合当前允许的普通业务流程归属。
     */
    fun isAllowedBusinessEntry(entry: PasswordEntry): Boolean {
        if (entry.hasOwnershipConflict()) return false
        val ownership = entry.resolveOwnership()
        return when (ownership) {
            is PasswordOwnership.KeePass -> true
            is PasswordOwnership.MonicaLocal -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE
            is PasswordOwnership.Bitwarden -> FeatureFlags.ENABLE_BITWARDEN
            is PasswordOwnership.Mdbx -> FeatureFlags.ENABLE_MDBX
            is PasswordOwnership.Conflict -> false
        }
    }

    /**
     * 判断安全项（TOTP、笔记、卡包、证件等）是否符合当前允许的普通业务流程归属。
     */
    fun isAllowedBusinessItem(item: SecureItem): Boolean {
        if (item.hasOwnershipConflict()) return false
        val ownership = item.resolveOwnership()
        return when (ownership) {
            is SecureItemOwnership.KeePass -> true
            is SecureItemOwnership.MonicaLocal -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE
            is SecureItemOwnership.Bitwarden -> FeatureFlags.ENABLE_BITWARDEN
            is SecureItemOwnership.Mdbx -> FeatureFlags.ENABLE_MDBX
            is SecureItemOwnership.Conflict -> false
        }
    }

    /**
     * 判断通行密钥（Passkey）是否符合当前允许的普通业务流程归属。
     */
    fun isAllowedBusinessPasskey(passkey: PasskeyEntry): Boolean {
        if (passkey.hasOwnershipConflict()) return false
        val ownership = passkey.resolveOwnership()
        return when (ownership) {
            is PasskeyOwnership.KeePass -> true
            is PasskeyOwnership.MonicaLocal -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE
            is PasskeyOwnership.Bitwarden -> FeatureFlags.ENABLE_BITWARDEN
            is PasskeyOwnership.Mdbx -> FeatureFlags.ENABLE_MDBX
            is PasskeyOwnership.Conflict -> false
        }
    }

    /**
     * 校验存储目标是否可作为新业务内容的有效保存目标。
     */
    fun isAllowedBusinessStorageTarget(target: StorageTarget): Boolean {
        return when (target) {
            is StorageTarget.KeePass -> true
            is StorageTarget.MonicaLocal -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE
            is StorageTarget.Bitwarden -> FeatureFlags.ENABLE_BITWARDEN
            is StorageTarget.Mdbx -> FeatureFlags.ENABLE_MDBX
        }
    }

    fun isAllowedTarget(target: StorageTarget): Boolean = isAllowedBusinessStorageTarget(target)

    /**
     * 过滤存储目标列表中符合业务策略的目标。
     */
    fun filterAllowedStorageTargets(targets: List<StorageTarget>): List<StorageTarget> {
        return targets.filter(::isAllowedBusinessStorageTarget)
    }

    /**
     * 针对所有目标进行严格前置校验，若包含非法或已被禁用的后端，拒绝全部保存。
     */
    fun validateBusinessStorageTargets(targets: List<StorageTarget>): Result<Unit> {
        if (targets.isEmpty()) {
            return Result.failure(IllegalStateException("No storage target specified"))
        }
        val disallowed = targets.filterNot(::isAllowedBusinessStorageTarget)
        if (disallowed.isNotEmpty()) {
            return Result.failure(
                IllegalStateException("Storage targets contain disabled backend: ${disallowed.map { it.stableKey }}")
            )
        }
        return Result.success(Unit)
    }
}

/**
 * Room SQL 业务过滤谓词：用于普通业务查询。
 * 仅返回合法登记在 local_keepass_databases 中的 KeePass 密码条目，排除本地库、已禁用后端及冲突归属。
 * 不改变共享表底层结构，不添加全局 0=1。
 */
internal const val KEEPASS_BUSINESS_PASSWORD_FILTER =
    "(keepassDatabaseId IS NOT NULL AND keepassDatabaseId IN (SELECT id FROM local_keepass_databases) AND bitwarden_vault_id IS NULL AND mdbx_database_id IS NULL)"

/**
 * Room SQL 业务过滤谓词：用于普通业务查询 secure_items。
 */
internal const val KEEPASS_BUSINESS_SECURE_ITEM_FILTER =
    "(keepass_database_id IS NOT NULL AND keepass_database_id IN (SELECT id FROM local_keepass_databases) AND bitwarden_vault_id IS NULL AND mdbx_database_id IS NULL)"

/**
 * Room SQL 业务过滤谓词：用于普通业务查询 passkeys。
 */
internal const val KEEPASS_BUSINESS_PASSKEY_FILTER =
    "(keepass_database_id IS NOT NULL AND keepass_database_id IN (SELECT id FROM local_keepass_databases) AND bitwarden_vault_id IS NULL AND mdbx_database_id IS NULL)"
