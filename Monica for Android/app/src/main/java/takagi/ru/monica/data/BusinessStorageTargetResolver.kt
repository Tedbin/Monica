package takagi.ru.monica.data

import takagi.ru.monica.data.model.StorageTarget
import takagi.ru.monica.security.SessionManager

enum class BusinessStorageIntent {
    CREATE,
    EDIT,
    IMPORT_BATCH,
}

enum class BusinessStorageUnavailableReason {
    MISSING_DATABASE,
    NON_PRIMARY_DATABASE,
    READ_ONLY,
    WRITE_UNAVAILABLE,
    DISABLED_BACKEND,
    INVALID_TARGET,
    NO_TARGET,
}

data class BusinessStorageDatabase(
    val databaseId: Long,
    val isDefault: Boolean = false,
    val isUnlocked: Boolean = true,
    val writeAvailability: KeePassOperationAvailability = KeePassOperationAvailability(canOperate = true),
)

data class BusinessStorageCatalog(
    val databases: List<BusinessStorageDatabase>,
) {
    val isEmpty: Boolean get() = databases.isEmpty()

    fun database(databaseId: Long): BusinessStorageDatabase? =
        databases.firstOrNull { it.databaseId == databaseId }
}

data class BusinessStorageCandidate(
    val target: StorageTarget.KeePass,
    val isUnlocked: Boolean,
    val writeAvailability: KeePassOperationAvailability,
)

data class BusinessStorageRequest(
    val intent: BusinessStorageIntent,
    val catalog: BusinessStorageCatalog,
    val explicitTargets: List<StorageTarget> = emptyList(),
    val activeFilterTarget: StorageTarget? = null,
    val rememberedDatabaseId: Long? = null,
    val allowFallback: Boolean = false,
) {
    companion object {
        fun create(
            catalog: BusinessStorageCatalog,
            explicitTargets: List<StorageTarget> = emptyList(),
            activeFilterTarget: StorageTarget? = null,
            rememberedDatabaseId: Long? = null,
            allowFallback: Boolean = false,
        ) = BusinessStorageRequest(
            intent = BusinessStorageIntent.CREATE,
            catalog = catalog,
            explicitTargets = explicitTargets,
            activeFilterTarget = activeFilterTarget,
            rememberedDatabaseId = rememberedDatabaseId,
            allowFallback = allowFallback,
        )

        fun edit(
            catalog: BusinessStorageCatalog,
            explicitTargets: List<StorageTarget>,
            rememberedDatabaseId: Long? = null,
            allowFallback: Boolean = false,
        ) = BusinessStorageRequest(
            intent = BusinessStorageIntent.EDIT,
            catalog = catalog,
            explicitTargets = explicitTargets,
            rememberedDatabaseId = rememberedDatabaseId,
            allowFallback = allowFallback,
        )

        fun importBatch(
            catalog: BusinessStorageCatalog,
            explicitTargets: List<StorageTarget> = emptyList(),
            activeFilterTarget: StorageTarget? = null,
            rememberedDatabaseId: Long? = null,
            allowFallback: Boolean = false,
        ) = BusinessStorageRequest(
            intent = BusinessStorageIntent.IMPORT_BATCH,
            catalog = catalog,
            explicitTargets = explicitTargets,
            activeFilterTarget = activeFilterTarget,
            rememberedDatabaseId = rememberedDatabaseId,
            allowFallback = allowFallback,
        )
    }
}

sealed interface BusinessStorageTargetResolution {
    data class Ready(
        val targets: List<StorageTarget.KeePass>,
        val primary: StorageTarget.KeePass,
    ) : BusinessStorageTargetResolution {
        val target: StorageTarget.KeePass get() = primary
    }

    data object NeedsDatabaseCreation : BusinessStorageTargetResolution

    data class NeedsDatabaseSelection(
        val candidates: List<BusinessStorageCandidate>,
    ) : BusinessStorageTargetResolution

    data class NeedsUnlock(val databaseId: Long) : BusinessStorageTargetResolution

    data class Unavailable(
        val databaseId: Long?,
        val reason: BusinessStorageUnavailableReason,
        val writeBlockReason: KeePassOperationBlockReason? = null,
    ) : BusinessStorageTargetResolution
}

fun List<LocalKeePassDatabase>.toBusinessStorageCatalog(
    isUnlocked: (LocalKeePassDatabase) -> Boolean = {
        it.encryptedPassword != null || SessionManager.isUnlocked.value
    },
): BusinessStorageCatalog = BusinessStorageCatalog(
    databases = map { database ->
        BusinessStorageDatabase(
            databaseId = database.id,
            isDefault = database.isDefault,
            isUnlocked = isUnlocked(database),
            writeAvailability = database.writeOperationAvailability(),
        )
    }
)

/**
 * Resolves one business write request into a typed storage decision.
 *
 * Explicit targets are all-or-nothing. Create requests may deliberately fall back when an
 * explicit target fails; edit requests never fall back because they must preserve ownership.
 * Filter, remembered and default targets are considered only after explicit-target handling.
 */
object BusinessStorageTargetResolver {

    fun resolve(request: BusinessStorageRequest): BusinessStorageTargetResolution {
        val explicitTargets = request.explicitTargets.distinctBy(StorageTarget::stableKey)
        if (explicitTargets.isNotEmpty()) {
            val explicitResolution = resolveTargets(
                targets = explicitTargets,
                catalog = request.catalog,
                rememberedDatabaseId = request.rememberedDatabaseId,
            )
            if (
                request.intent == BusinessStorageIntent.EDIT ||
                explicitResolution is BusinessStorageTargetResolution.Ready ||
                !request.allowFallback
            ) {
                return explicitResolution
            }
        } else if (request.intent == BusinessStorageIntent.EDIT) {
            return BusinessStorageTargetResolution.Unavailable(
                databaseId = null,
                reason = BusinessStorageUnavailableReason.NO_TARGET,
            )
        }

        if (request.catalog.isEmpty) {
            return BusinessStorageTargetResolution.NeedsDatabaseCreation
        }

        val activeFilterTarget = request.activeFilterTarget
        if (
            activeFilterTarget is StorageTarget.KeePass &&
            request.catalog.database(activeFilterTarget.databaseId) != null
        ) {
            return resolveTargets(
                targets = listOf(activeFilterTarget),
                catalog = request.catalog,
                rememberedDatabaseId = request.rememberedDatabaseId,
            )
        }

        val primary = primaryDatabase(request.catalog, request.rememberedDatabaseId)
        if (primary != null) {
            return resolveTargets(
                targets = listOf(StorageTarget.KeePass(primary.databaseId, null)),
                catalog = request.catalog,
                rememberedDatabaseId = request.rememberedDatabaseId,
            )
        }

        return BusinessStorageTargetResolution.NeedsDatabaseSelection(
            candidates = request.catalog.databases.map { database ->
                BusinessStorageCandidate(
                    target = StorageTarget.KeePass(database.databaseId, null),
                    isUnlocked = database.isUnlocked,
                    writeAvailability = database.writeAvailability,
                )
            }
        )
    }

    fun primaryDatabase(
        catalog: BusinessStorageCatalog,
        rememberedDatabaseId: Long? = null,
    ): BusinessStorageDatabase? {
        if (rememberedDatabaseId != null) {
            catalog.database(rememberedDatabaseId)?.let { return it }
        }
        catalog.databases.firstOrNull { it.isDefault }?.let { return it }
        return catalog.databases.singleOrNull()
    }

    fun resolvePrimaryDatabase(
        availableDatabases: List<LocalKeePassDatabase>,
        rememberedDatabaseId: Long? = null,
    ): LocalKeePassDatabase? {
        val primary = primaryDatabase(
            catalog = availableDatabases.toBusinessStorageCatalog(isUnlocked = { true }),
            rememberedDatabaseId = rememberedDatabaseId,
        ) ?: return null
        return availableDatabases.firstOrNull { it.id == primary.databaseId }
    }

    private fun resolveTargets(
        targets: List<StorageTarget>,
        catalog: BusinessStorageCatalog,
        rememberedDatabaseId: Long?,
    ): BusinessStorageTargetResolution {
        if (targets.isEmpty()) {
            return BusinessStorageTargetResolution.Unavailable(
                databaseId = null,
                reason = BusinessStorageUnavailableReason.NO_TARGET,
            )
        }

        val primary = primaryDatabase(catalog, rememberedDatabaseId)
        val resolvedTargets = ArrayList<StorageTarget.KeePass>(targets.size)
        for (target in targets) {
            if (target !is StorageTarget.KeePass) {
                return BusinessStorageTargetResolution.Unavailable(
                    databaseId = null,
                    reason = if (BusinessStoragePolicy.isAllowedBusinessStorageTarget(target)) {
                        BusinessStorageUnavailableReason.INVALID_TARGET
                    } else {
                        BusinessStorageUnavailableReason.DISABLED_BACKEND
                    },
                )
            }

            val database = catalog.database(target.databaseId)
                ?: return BusinessStorageTargetResolution.Unavailable(
                    databaseId = target.databaseId,
                    reason = BusinessStorageUnavailableReason.MISSING_DATABASE,
                )
            if (primary != null && target.databaseId != primary.databaseId) {
                return BusinessStorageTargetResolution.Unavailable(
                    databaseId = target.databaseId,
                    reason = BusinessStorageUnavailableReason.NON_PRIMARY_DATABASE,
                )
            }
            if (!database.writeAvailability.canOperate) {
                return BusinessStorageTargetResolution.Unavailable(
                    databaseId = database.databaseId,
                    reason = BusinessStorageUnavailableReason.WRITE_UNAVAILABLE,
                    writeBlockReason = database.writeAvailability.reason,
                )
            }
            if (!database.isUnlocked) {
                return BusinessStorageTargetResolution.NeedsUnlock(database.databaseId)
            }
            resolvedTargets += target
        }

        return BusinessStorageTargetResolution.Ready(
            targets = resolvedTargets,
            primary = resolvedTargets.first(),
        )
    }
}
