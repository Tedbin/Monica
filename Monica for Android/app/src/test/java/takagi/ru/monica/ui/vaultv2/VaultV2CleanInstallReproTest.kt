package takagi.ru.monica.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.ui.unit.dp
import takagi.ru.monica.data.VaultOverviewConfig
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.ui.vaultv2.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class VaultV2CleanInstallReproTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun testProjectVaultOverviewDefaultAggregate() {
        val sources = listOf(VaultOverviewSource("local", "Monica", "Monica"))
        val projection = VaultOverviewProjection(VaultOverviewAggregator(::aggregateVaultOverviewKotlin))
        val prepared = projection.prepare(VaultOverviewInput(items = emptyList(), sources = sources))
        val snapshot = projection.project(prepared, VaultOverviewScope.Local)
        org.junit.Assert.assertNotNull(snapshot)
    }

    @Test
    fun testVaultOverviewScreenRendersOnCleanInstall() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val allocateInstanceMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val securityManager = allocateInstanceMethod.invoke(unsafe, SecurityManager::class.java) as SecurityManager

        val sources = listOf(VaultOverviewSource("local", "Monica", "Monica"))
        val projection = VaultOverviewProjection(VaultOverviewAggregator(::aggregateVaultOverviewKotlin))
        val snapshot = projection.project(
            projection.prepare(VaultOverviewInput(items = emptyList(), sources = sources)),
            VaultOverviewScope.Local,
        )

        composeTestRule.setContent {
            val listState = rememberLazyListState()
            VaultOverviewScreen(
                snapshot = snapshot,
                sources = sources,
                keepassDatabases = emptyList(),
                mdbxDatabases = emptyList(),
                bitwardenVaults = emptyList(),
                currentScope = VaultOverviewScope.Local,
                config = VaultOverviewConfig(),
                listState = listState,
                securityManager = securityManager,
                reduceAnimations = false,
                trashCount = 0,
                onConfigChange = {},
                onSelectScope = {},
                onOpenSource = {},
                onOpenItem = {},
                onOpenType = {},
                onOpenFolder = {},
                onFavorites = {},
                onArchive = {},
                onTrash = {},
                onAllItems = {},
                onSearch = {},
                onScanFidoQr = {},
                onUnlock = {},
            )
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun testVaultV2PaneRendersOnCleanInstall() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val database = androidx.room.Room.inMemoryDatabaseBuilder(app, takagi.ru.monica.data.PasswordDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        takagi.ru.monica.data.PasswordDatabase.setInstanceForTesting(database)
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val allocateInstanceMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val security = allocateInstanceMethod.invoke(unsafe, SecurityManager::class.java) as SecurityManager
        val passwords = takagi.ru.monica.repository.PasswordRepository(
            database.passwordEntryDao(),
            categoryDao = database.categoryDao(),
            bitwardenFolderDao = database.bitwardenFolderDao(),
            passwordArchiveSyncMetaDao = database.passwordArchiveSyncMetaDao()
        )
        val items = takagi.ru.monica.repository.SecureItemRepository(database.secureItemDao())
        val strings = takagi.ru.monica.utils.AppLocaleStringResolver(app)

        val passwordViewModel = takagi.ru.monica.viewmodel.PasswordViewModel(passwords, security, strings = strings).also { it.restoreAuthenticatedUiState() }
        val totpViewModel = takagi.ru.monica.viewmodel.TotpViewModel(items, passwords, strings = strings)
        val bankCardViewModel = takagi.ru.monica.viewmodel.BankCardViewModel(items, strings = strings)
        val documentViewModel = takagi.ru.monica.viewmodel.DocumentViewModel(items, strings = strings)
        val billingAddressViewModel = takagi.ru.monica.viewmodel.BillingAddressViewModel(items)
        val noteViewModel = takagi.ru.monica.viewmodel.NoteViewModel(items, strings = strings)
        val passkeyViewModel = takagi.ru.monica.viewmodel.PasskeyViewModel(takagi.ru.monica.repository.PasskeyRepository(database.passkeyDao()), strings = strings)
        val localKeePassViewModel = takagi.ru.monica.viewmodel.LocalKeePassViewModel(app, database.localKeePassDatabaseDao(), security)
        val mdbxViewModel = takagi.ru.monica.viewmodel.MdbxViewModel(
            app,
            database.localMdbxDatabaseDao(),
            database.mdbxRemoteSourceDao(),
            database.passwordEntryDao(),
            database.secureItemDao(),
            database.passkeyDao(),
            database.attachmentDao(),
            database.customFieldDao(),
            security
        )
        val settings = takagi.ru.monica.utils.SettingsManager(app)
        val settingsViewModel = takagi.ru.monica.viewmodel.SettingsViewModel(settings)

        composeTestRule.setContent {
            val state = rememberVaultV2PaneState(androidx.compose.runtime.remember { VaultV2RetainedState() })
            VaultV2Pane(
                passwordViewModel = passwordViewModel,
                totpViewModel = totpViewModel,
                bankCardViewModel = bankCardViewModel,
                documentViewModel = documentViewModel,
                billingAddressViewModel = billingAddressViewModel,
                noteViewModel = noteViewModel,
                passkeyViewModel = passkeyViewModel,
                keepassDatabases = emptyList(),
                mdbxDatabases = emptyList(),
                bitwardenVaults = emptyList(),
                localKeePassViewModel = localKeePassViewModel,
                mdbxViewModel = mdbxViewModel,
                database = database,
                settingsViewModel = settingsViewModel,
                state = state,
                onOpenPassword = {},
                onOpenTotp = {},
                onOpenBankCard = {},
                onOpenDocument = {},
                onOpenBillingAddress = {},
                onOpenNote = {},
                onOpenPasskey = {},
                onOpenMdbxCommitHistory = {},
                onOpenTrashPage = {},
                onOpenArchivePage = {},
                onOpenCommonAccountTemplates = {},
                securityManager = security,
                biometricEnabled = false,
            )
        }
        composeTestRule.waitForIdle()
    }

    @org.junit.After
    fun tearDown() {
        takagi.ru.monica.data.PasswordDatabase.setInstanceForTesting(null)
    }
}


