package takagi.ru.monica.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.StorageTarget
import takagi.ru.monica.viewmodel.TotpCategoryFilter

class TotpQuickScanStorageTargetTest {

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

    private fun resolve(
        filter: TotpCategoryFilter? = null,
        catalog: BusinessStorageCatalog,
        explicitTargets: List<StorageTarget> = emptyList(),
        rememberedDatabaseId: Long? = null,
    ) = BusinessStorageTargetResolver.resolve(
        BusinessStorageRequest.create(
            catalog = catalog,
            explicitTargets = explicitTargets,
            activeFilterTarget = TotpStorageTargetResolver.activeFilterTarget(filter),
            rememberedDatabaseId = rememberedDatabaseId,
        )
    )

    @Test
    fun activeFilterTarget_mapsKeePassFilters() {
        val groupFilter = TotpCategoryFilter.KeePassGroupFilter(databaseId = 1L, groupPath = "Personal/2FA")
        assertEquals(StorageTarget.KeePass(1L, "Personal/2FA"), TotpStorageTargetResolver.activeFilterTarget(groupFilter))

        val dbFilter = TotpCategoryFilter.KeePassDatabase(databaseId = 2L)
        assertEquals(StorageTarget.KeePass(2L, null), TotpStorageTargetResolver.activeFilterTarget(dbFilter))

        val starredDb = TotpCategoryFilter.KeePassDatabaseStarred(databaseId = 3L)
        assertEquals(StorageTarget.KeePass(3L, null), TotpStorageTargetResolver.activeFilterTarget(starredDb))

        val uncategorizedDb = TotpCategoryFilter.KeePassDatabaseUncategorized(databaseId = 4L)
        assertEquals(StorageTarget.KeePass(4L, null), TotpStorageTargetResolver.activeFilterTarget(uncategorizedDb))
    }

    @Test
    fun activeFilterTarget_normalizesDisabledAndAggregatedFiltersToNull() {
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.All))
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.Starred))
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.Uncategorized))
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.Local))
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.BitwardenVault(10L)))
        assertNull(TotpStorageTargetResolver.activeFilterTarget(TotpCategoryFilter.MdbxDatabase(20L)))
    }

    @Test
    fun singleDatabase_allFilter_resolvesToKeePassTarget() {
        val resolution = resolve(filter = TotpCategoryFilter.All, catalog = catalog(createDb(1L)))
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(StorageTarget.KeePass(1L, null), (resolution as BusinessStorageTargetResolution.Ready).primary)
    }

    @Test
    fun singleDatabase_starredAndUncategorized_neverGeneratesMonicaLocal() {
        val dbs = catalog(createDb(42L))

        val starredRes = resolve(filter = TotpCategoryFilter.Starred, catalog = dbs)
        assertTrue(starredRes is BusinessStorageTargetResolution.Ready)
        val starredTarget = (starredRes as BusinessStorageTargetResolution.Ready).primary
        assertEquals(42L, starredTarget.databaseId)
        assertTrue(starredTarget is StorageTarget.KeePass)

        val uncategorizedRes = resolve(filter = TotpCategoryFilter.Uncategorized, catalog = dbs)
        assertTrue(uncategorizedRes is BusinessStorageTargetResolution.Ready)
        val uncatTarget = (uncategorizedRes as BusinessStorageTargetResolution.Ready).primary
        assertEquals(42L, uncatTarget.databaseId)
        assertTrue(uncatTarget is StorageTarget.KeePass)
    }

    @Test
    fun legacyDisabledFilters_normalizedToPrimaryKeePassDatabase() {
        val dbs = catalog(createDb(100L))

        val localFilterRes = resolve(filter = TotpCategoryFilter.Local, catalog = dbs)
        assertTrue(localFilterRes is BusinessStorageTargetResolution.Ready)
        assertEquals(StorageTarget.KeePass(100L, null), (localFilterRes as BusinessStorageTargetResolution.Ready).primary)

        val bwFilterRes = resolve(filter = TotpCategoryFilter.BitwardenVault(1L), catalog = dbs)
        assertTrue(bwFilterRes is BusinessStorageTargetResolution.Ready)
        assertEquals(StorageTarget.KeePass(100L, null), (bwFilterRes as BusinessStorageTargetResolution.Ready).primary)

        val mdbxFilterRes = resolve(filter = TotpCategoryFilter.MdbxDatabase(1L), catalog = dbs)
        assertTrue(mdbxFilterRes is BusinessStorageTargetResolution.Ready)
        assertEquals(StorageTarget.KeePass(100L, null), (mdbxFilterRes as BusinessStorageTargetResolution.Ready).primary)
    }

    @Test
    fun keepassGroupFilter_preservesDatabaseIdAndGroupPath() {
        val resolution = resolve(
            filter = TotpCategoryFilter.KeePassGroupFilter(1L, "Root/Security/2FA"),
            catalog = catalog(createDb(1L)),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        val ready = resolution as BusinessStorageTargetResolution.Ready
        assertEquals(1L, ready.primary.databaseId)
        assertEquals("Root/Security/2FA", ready.primary.groupPath)
    }

    @Test
    fun multipleDatabases_withoutDefaultDb_returnsNeedsDatabaseSelection() {
        val resolution = resolve(
            filter = TotpCategoryFilter.All,
            catalog = catalog(createDb(1L), createDb(2L)),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.NeedsDatabaseSelection)
        val selection = resolution as BusinessStorageTargetResolution.NeedsDatabaseSelection
        assertEquals(2, selection.candidates.size)
    }

    @Test
    fun multipleDatabases_withDefaultDb_resolvesToDefaultDb() {
        val resolution = resolve(
            filter = TotpCategoryFilter.All,
            catalog = catalog(createDb(1L), createDb(2L, isDefault = true)),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun emptyDatabases_returnsNeedsDatabaseCreation_neverFallsBackToMonicaLocal() {
        val resolution = resolve(filter = TotpCategoryFilter.All, catalog = BusinessStorageCatalog(emptyList()))
        assertEquals(BusinessStorageTargetResolution.NeedsDatabaseCreation, resolution)
    }

    @Test
    fun lockedDatabase_returnsNeedsUnlock() {
        val resolution = resolve(
            filter = TotpCategoryFilter.All,
            catalog = catalog(createDb(5L, unlocked = false)),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.NeedsUnlock)
        assertEquals(5L, (resolution as BusinessStorageTargetResolution.NeedsUnlock).databaseId)
    }

    @Test
    fun readOnlyDatabase_returnsUnavailable() {
        val resolution = resolve(
            filter = TotpCategoryFilter.All,
            catalog = catalog(createDb(7L, writable = false)),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Unavailable)
        assertEquals(7L, (resolution as BusinessStorageTargetResolution.Unavailable).databaseId)
        assertEquals(
            BusinessStorageUnavailableReason.WRITE_UNAVAILABLE,
            (resolution as BusinessStorageTargetResolution.Unavailable).reason,
        )
    }

    @Test
    fun selectedTargets_rejectMonicaLocalAndDisabledTargets() {
        val dbs = catalog(createDb(1L))

        val localRes = resolve(
            catalog = dbs,
            explicitTargets = listOf(StorageTarget.MonicaLocal(null)),
        )
        assertTrue(localRes is BusinessStorageTargetResolution.Unavailable)

        val bwRes = resolve(
            catalog = dbs,
            explicitTargets = listOf(StorageTarget.Bitwarden(1L, null)),
        )
        assertTrue(bwRes is BusinessStorageTargetResolution.Unavailable)

        val mdbxRes = resolve(
            catalog = dbs,
            explicitTargets = listOf(StorageTarget.Mdbx(1L)),
        )
        assertTrue(mdbxRes is BusinessStorageTargetResolution.Unavailable)
    }

    @Test
    fun selectedTargets_resolvesValidKeePassTarget() {
        val resolution = resolve(
            catalog = catalog(createDb(1L)),
            explicitTargets = listOf(StorageTarget.KeePass(1L, "Work")),
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        val ready = resolution as BusinessStorageTargetResolution.Ready
        assertEquals(1L, ready.primary.databaseId)
        assertEquals("Work", ready.primary.groupPath)
    }

    @Test
    fun emptySelection_fallsBackToPrimaryDatabase() {
        val resolution = resolve(catalog = catalog(createDb(10L)))
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(10L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }

    @Test
    fun rememberedTargetIsPreferredOverDefault() {
        val resolution = resolve(
            catalog = catalog(createDb(1L, isDefault = true), createDb(2L)),
            rememberedDatabaseId = 2L,
        )
        assertTrue(resolution is BusinessStorageTargetResolution.Ready)
        assertEquals(2L, (resolution as BusinessStorageTargetResolution.Ready).primary.databaseId)
    }
}
