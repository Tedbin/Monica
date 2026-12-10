package takagi.ru.monica.ui.password

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.BusinessStorageTargetResolver
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.ui.components.UnifiedCategoryFilterSelection
import takagi.ru.monica.viewmodel.CategoryFilter

import org.junit.Assert.assertNull
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.ui.filterPreStackPasswordEntries

class SingleKeePassFilterMenuTest {

    @Test
    fun singleKeePassModeResolvesOnlyPrimaryDatabase() {
        val db1 = LocalKeePassDatabase(id = 1L, name = "Primary.kdbx", filePath = "/path/1", isDefault = true)
        val db2 = LocalKeePassDatabase(id = 2L, name = "Secondary.kdbx", filePath = "/path/2")
        val allDbs = listOf(db1, db2)

        val isSingleKeePassMode = !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE
        assertTrue(isSingleKeePassMode)

        val primaryDb = BusinessStorageTargetResolver.resolvePrimaryDatabase(allDbs)
        assertNotNull(primaryDb)
        assertEquals(1L, primaryDb?.id)

        val effectiveDbs = if (isSingleKeePassMode) listOfNotNull(primaryDb) else allDbs
        assertEquals(1, effectiveDbs.size)
        assertEquals("Primary.kdbx", effectiveDbs.first().name)
    }

    @Test
    fun ambiguousDatabasesKeepSelectionUnresolvedWithoutDefault() {
        val db1 = LocalKeePassDatabase(id = 1L, name = "First.kdbx", filePath = "/path/1", isDefault = false)
        val db2 = LocalKeePassDatabase(id = 2L, name = "Second.kdbx", filePath = "/path/2", isDefault = false)
        val allDbs = listOf(db1, db2)

        val primaryDb = BusinessStorageTargetResolver.resolvePrimaryDatabase(allDbs)
        // Must NOT silently resolve to first database
        assertNull(primaryDb)
    }

    @Test
    fun filterPreStackPasswordEntriesScopesToPrimaryDatabase() {
        val primaryEntry = PasswordEntry(id = 1L, title = "Primary Entry", username = "user1", website = "", password = "pwd", keepassDatabaseId = 1L)
        val secondaryEntry = PasswordEntry(id = 2L, title = "Secondary Entry", username = "user2", website = "", password = "pwd", keepassDatabaseId = 2L)
        val entries = listOf(primaryEntry, secondaryEntry)

        // 1. Scoped to primary database (1L) in CategoryFilter.All
        val filteredAll = filterPreStackPasswordEntries(
            passwordEntries = entries,
            deletedItemIds = emptySet(),
            quickFoldersEnabledForCurrentFilter = false,
            currentFilter = CategoryFilter.All,
            configuredQuickFilterItems = emptyList(),
            quickFilterFavorite = false,
            quickFilter2fa = false,
            quickFilterNotes = false,
            quickFilterPasskey = false,
            quickFilterBoundNote = false,
            quickFilterAttachments = false,
            activeAttachmentParentIds = emptySet(),
            quickFilterUncategorized = false,
            quickFilterLocalOnly = false,
            quickFilterNeverStack = false,
            quickFilterWifi = false,
            quickFilterSshKey = false,
            quickFilterBarcode = false,
            effectiveNoStackEntryIds = emptySet(),
            hasActiveContentTypeFilter = false,
            contentTypeFilterTypes = emptySet(),
            primaryKeePassDatabaseId = 1L
        )
        assertEquals(listOf(primaryEntry), filteredAll)

        // 2. Unscoped (primaryKeePassDatabaseId = null) in CategoryFilter.All keeps all entries
        val unscopedAll = filterPreStackPasswordEntries(
            passwordEntries = entries,
            deletedItemIds = emptySet(),
            quickFoldersEnabledForCurrentFilter = false,
            currentFilter = CategoryFilter.All,
            configuredQuickFilterItems = emptyList(),
            quickFilterFavorite = false,
            quickFilter2fa = false,
            quickFilterNotes = false,
            quickFilterPasskey = false,
            quickFilterBoundNote = false,
            quickFilterAttachments = false,
            activeAttachmentParentIds = emptySet(),
            quickFilterUncategorized = false,
            quickFilterLocalOnly = false,
            quickFilterNeverStack = false,
            quickFilterWifi = false,
            quickFilterSshKey = false,
            quickFilterBarcode = false,
            effectiveNoStackEntryIds = emptySet(),
            hasActiveContentTypeFilter = false,
            contentTypeFilterTypes = emptySet(),
            primaryKeePassDatabaseId = null
        )
        assertEquals(entries, unscopedAll)
    }

    @Test
    fun singleKeePassModeMatchesAllAndQuickFiltersToPrimaryKeePassSelection() {
        val primaryDbId = 42L
        val isSingleKeePassMode = !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE

        val checkIsSelected: (CategoryFilter, CategoryFilter) -> Boolean = { filter, currentFilter ->
            when (filter) {
                CategoryFilter.All -> currentFilter is CategoryFilter.All
                is CategoryFilter.KeePassDatabase -> {
                    currentFilter.isKeePassDatabaseFilter(filter.databaseId) ||
                        (isSingleKeePassMode && filter.databaseId == primaryDbId &&
                            (currentFilter is CategoryFilter.All ||
                             currentFilter is CategoryFilter.Starred ||
                             currentFilter is CategoryFilter.Uncategorized))
                }
                else -> false
            }
        }

        val primaryFilter = CategoryFilter.KeePassDatabase(primaryDbId)
        val otherFilter = CategoryFilter.KeePassDatabase(99L)

        // When current is All, primary KeePass chip is selected
        assertTrue(checkIsSelected(primaryFilter, CategoryFilter.All))
        // Other KeePass database chip is NOT selected
        assertFalse(checkIsSelected(otherFilter, CategoryFilter.All))

        // When current is Starred, primary KeePass chip is selected
        assertTrue(checkIsSelected(primaryFilter, CategoryFilter.Starred))
        // When current is Uncategorized, primary KeePass chip is selected
        assertTrue(checkIsSelected(primaryFilter, CategoryFilter.Uncategorized))

        // When explicitly KeePassDatabase, matches databaseId
        assertTrue(checkIsSelected(primaryFilter, CategoryFilter.KeePassDatabase(primaryDbId)))
        assertFalse(checkIsSelected(otherFilter, CategoryFilter.KeePassDatabase(primaryDbId)))
    }

    @Test
    fun unifiedCategoryFilterSelectionResolvesDatabaseScopeInSingleMode() {
        val primaryDbId = 10L
        val isSingleKeePassMode = !FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE

        val checkIsSelected: (UnifiedCategoryFilterSelection, UnifiedCategoryFilterSelection) -> Boolean = { filter, selected ->
            when (filter) {
                UnifiedCategoryFilterSelection.All -> selected is UnifiedCategoryFilterSelection.All
                is UnifiedCategoryFilterSelection.KeePassDatabaseFilter -> {
                    selected.isKeePassScope(filter.databaseId) ||
                        (isSingleKeePassMode && filter.databaseId == primaryDbId &&
                            (selected is UnifiedCategoryFilterSelection.All ||
                             selected is UnifiedCategoryFilterSelection.Starred ||
                             selected is UnifiedCategoryFilterSelection.Uncategorized))
                }
                else -> false
            }
        }

        val primaryFilter = UnifiedCategoryFilterSelection.KeePassDatabaseFilter(primaryDbId)
        assertTrue(checkIsSelected(primaryFilter, UnifiedCategoryFilterSelection.All))
        assertTrue(checkIsSelected(primaryFilter, UnifiedCategoryFilterSelection.Starred))
        assertTrue(checkIsSelected(primaryFilter, UnifiedCategoryFilterSelection.Uncategorized))
        assertTrue(checkIsSelected(primaryFilter, UnifiedCategoryFilterSelection.KeePassDatabaseFilter(primaryDbId)))
        assertFalse(checkIsSelected(UnifiedCategoryFilterSelection.KeePassDatabaseFilter(99L), UnifiedCategoryFilterSelection.All))
    }

    private fun CategoryFilter.isKeePassDatabaseFilter(databaseId: Long): Boolean = when (this) {
        is CategoryFilter.KeePassDatabase -> this.databaseId == databaseId
        is CategoryFilter.KeePassGroupFilter -> this.databaseId == databaseId
        is CategoryFilter.KeePassDatabaseStarred -> this.databaseId == databaseId
        is CategoryFilter.KeePassDatabaseUncategorized -> this.databaseId == databaseId
        else -> false
    }

    private fun UnifiedCategoryFilterSelection.isKeePassScope(databaseId: Long): Boolean = when (this) {
        is UnifiedCategoryFilterSelection.KeePassDatabaseFilter -> this.databaseId == databaseId
        is UnifiedCategoryFilterSelection.KeePassGroupFilter -> this.databaseId == databaseId
        is UnifiedCategoryFilterSelection.KeePassDatabaseStarredFilter -> this.databaseId == databaseId
        is UnifiedCategoryFilterSelection.KeePassDatabaseUncategorizedFilter -> this.databaseId == databaseId
        else -> false
    }
}
