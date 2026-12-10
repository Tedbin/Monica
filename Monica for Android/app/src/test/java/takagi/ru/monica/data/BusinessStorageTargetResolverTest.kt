package takagi.ru.monica.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.StorageTarget

class BusinessStorageTargetResolverTest {

    private fun createDb(
        id: Long,
        name: String = "Test-$id",
        isDefault: Boolean = false,
        unlocked: Boolean = true,
        writable: Boolean = true,
    ): BusinessStorageDatabase {
        return BusinessStorageDatabase(
            databaseId = id,
            isDefault = isDefault,
            isUnlocked = unlocked,
            writeAvailability = KeePassOperationAvailability(
                canOperate = writable,
                reason = if (writable) null else KeePassOperationBlockReason.NEEDS_REFRESH,
            ),
        )
    }

    private fun catalog(vararg databases: BusinessStorageDatabase) = BusinessStorageCatalog(databases.toList())

    @Test
    fun resolveWithExplicitTargetWhenReady() {
        val dbs = catalog(createDb(1), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(1, "Group")),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(listOf(StorageTarget.KeePass(1, "Group")), (resolution as BusinessStorageTargetResolution.Ready).targets)
        assertEquals(StorageTarget.KeePass(1, "Group"), resolution.primary)
    }

    @Test
    fun resolveWithExplicitTargetWhenLocked() {
        val dbs = catalog(createDb(1, unlocked = false))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(1, null)),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.NeedsUnlock)
        assertEquals(1L, (resolution as BusinessStorageTargetResolution.NeedsUnlock).databaseId)
    }

    @Test
    fun resolveWithExplicitTargetWhenReadOnly() {
        val dbs = catalog(createDb(1, writable = false))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(1, null)),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.WRITE_UNAVAILABLE,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun resolveWithExplicitMonicaLocalWhenDisabled() {
        val dbs = catalog(createDb(1))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.MonicaLocal(null)),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.DISABLED_BACKEND,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun resolveWithActiveFilterTarget() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                activeFilterTarget = StorageTarget.KeePass(1, "Folder"),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(StorageTarget.KeePass(1, "Folder"), (resolution as BusinessStorageTargetResolution.Ready).primary)
    }

    @Test
    fun missingActiveFilterTargetFallsBackToDefaultDatabase() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                activeFilterTarget = StorageTarget.KeePass(99, "Deleted"),
            )
        )

        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(1L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun resolveWithDefaultDatabase() {
        val dbs = catalog(createDb(1), createDb(2, isDefault = true))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(catalog = dbs)
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun resolveWithSingleDatabaseAutoSelect() {
        val dbs = catalog(createDb(5))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(catalog = dbs)
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(5L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun resolveWithMultipleDatabasesRequestsSelection() {
        val dbs = catalog(createDb(1), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(catalog = dbs)
        )
        assertTrue(resolution is BusinessStorageTargetResolution.NeedsDatabaseSelection)
        assertEquals(2, (resolution as BusinessStorageTargetResolution.NeedsDatabaseSelection).candidates.size)
    }

    @Test
    fun resolveWithNoDatabasesRequestsCreation() {
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(catalog = BusinessStorageCatalog(emptyList()))
        )
        assertEquals(BusinessStorageTargetResolution.NeedsDatabaseCreation, resolution)
    }

    @Test
    fun resolvePrimaryDatabasePrioritizesRememberedThenDefaultThenSingle() {
        val db1 = createDb(1)
        val db2 = createDb(2, isDefault = true)
        val db3 = createDb(3)

        // 1. Remembered takes priority over isDefault
        val primary1 = BusinessStorageTargetResolver.primaryDatabase(catalog(db1, db2, db3), rememberedDatabaseId = 3)
        assertEquals(3L, primary1?.databaseId)

        // 2. isDefault used when no remembered
        val primary2 = BusinessStorageTargetResolver.primaryDatabase(catalog(db1, db2, db3))
        assertEquals(2L, primary2?.databaseId)

        // 3. Single database auto-selected
        val primary3 = BusinessStorageTargetResolver.primaryDatabase(catalog(db1))
        assertEquals(1L, primary3?.databaseId)

        // 4. Multiple databases with no default returns null
        val primary4 = BusinessStorageTargetResolver.primaryDatabase(catalog(db1, db3))
        assertEquals(null, primary4)
    }

    @Test
    fun resolveWithExplicitTargetRejectsNonPrimaryDatabase() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(2, "Subfolder")),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Unavailable).databaseId)
        assertEquals(
            BusinessStorageUnavailableReason.NON_PRIMARY_DATABASE,
            resolution.reason,
        )
    }

    @Test
    fun resolveWithExplicitTargetPreservesGroupPathOnPrimaryDatabase() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(1, "Important/Work")),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        val ready = resolution as BusinessStorageTargetResolution.Ready
        assertEquals(1L, ready.primary.databaseId)
        assertEquals("Important/Work", ready.primary.groupPath)
    }

    @Test
    fun resolveWithActiveFilterRejectsNonPrimaryDatabase() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                activeFilterTarget = StorageTarget.KeePass(2, "Subfolder"),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
    }

    @Test
    fun resolveWithRememberedNonPrimaryDatabaseReturnsUnavailable() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(2, null)),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Unavailable).databaseId)

        val fallback = BusinessStorageTargetResolver.resolve(BusinessStorageRequest.create(catalog = dbs))
        assertTrue(fallback is BusinessStorageTargetResolution.Ready)
        assertEquals(1L, (fallback as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun explicitFailureDoesNotFallbackUnlessRequested() {
        val dbs = catalog(createDb(1, isDefault = true))
        val request = BusinessStorageRequest.create(
            catalog = dbs,
            explicitTargets = listOf(StorageTarget.KeePass(99, "Folder")),
        )
        val resolution = BusinessStorageTargetResolver.resolve(request)
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.MISSING_DATABASE,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )

        val allowed = BusinessStorageTargetResolver.resolve(request.copy(allowFallback = true))
        assertTrue(allowed is BusinessStorageTargetResolution.Ready)
        assertEquals(1L, (allowed as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun rememberedDatabaseIsThePrimaryForExplicitTargetValidation() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(2, "Work")),
                rememberedDatabaseId = 2,
            )
        )

        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun multipleTargetsAreAllOrNothing() {
        val dbs = catalog(createDb(1, isDefault = true), createDb(2))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = listOf(
                    StorageTarget.KeePass(1, "Work"),
                    StorageTarget.KeePass(2, "Other"),
                ),
            )
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.NON_PRIMARY_DATABASE,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun multipleTargetsInPrimaryDatabasePreserveOrder() {
        val dbs = catalog(createDb(1, isDefault = true))
        val targets = listOf(
            StorageTarget.KeePass(1, "Work"),
            StorageTarget.KeePass(1, "Personal"),
        )
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(
                catalog = dbs,
                explicitTargets = targets,
            )
        )

        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        val ready = resolution as BusinessStorageTargetResolution.Ready
        assertEquals(targets, ready.targets)
        assertEquals(targets.first(), ready.primary)
    }

    @Test
    fun editWithoutTargetDoesNotFallback() {
        val dbs = catalog(createDb(1, isDefault = true))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.edit(catalog = dbs, explicitTargets = emptyList())
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.NO_TARGET,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun editWithInvalidTargetDoesNotFallbackEvenWhenRequested() {
        val dbs = catalog(createDb(1, isDefault = true))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.edit(
                catalog = dbs,
                explicitTargets = listOf(StorageTarget.KeePass(99, null)),
                allowFallback = true,
            )
        )

        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(
            BusinessStorageUnavailableReason.MISSING_DATABASE,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun selectionCandidatesCarryReadiness() {
        val dbs = catalog(createDb(1, unlocked = false), createDb(2, writable = false))
        val resolution = BusinessStorageTargetResolver.resolve(
            BusinessStorageRequest.create(catalog = dbs)
        )
        assertTrue(resolution is BusinessStorageTargetResolution.NeedsDatabaseSelection)
        val candidates = (resolution as BusinessStorageTargetResolution.NeedsDatabaseSelection).candidates
        assertEquals(2, candidates.size)
        assertFalse(candidates[0].isUnlocked)
        assertFalse(candidates[1].writeAvailability.canOperate)
    }
}
