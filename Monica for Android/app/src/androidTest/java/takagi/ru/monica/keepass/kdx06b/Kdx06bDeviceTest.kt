package takagi.ru.monica.keepass.kdx06b

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultContentWrites
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault
import takagi.ru.monica.keepass.kdx06a.Kdx06aHostActivity
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.utils.KeePassCodecSupport
import takagi.ru.monica.utils.KeePassCredentialTransitionStore

/**
 * KDX-06-B device acceptance on the Debug-only active-vault host.
 *
 * A fictional internal KDBX is registered with a synthetic stored credential so
 * the production KeePassKdbxService write path can decode it. The test drives
 * the production Compose pane for create/edit/delete, then reopens the source
 * file with the real codec. Read-only, revision-change, lock and legacy-state
 * paths are exercised through the production write bridge.
 */
@RunWith(AndroidJUnit4::class)
class Kdx06bDeviceTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testContext = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private var vault: Kdx04eRegisteredVault? = null
    private var externalRowId: Long? = null
    private var externalFile: File? = null

    @Before
    fun setUp() {
        ActiveVaultRuntime.lock()
        VaultContentReads.active.resetForTesting()
        vault = installWritableVault()
    }

    @After
    fun tearDown() {
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.lock()
        externalRowId?.let { id ->
            runBlocking {
                PasswordDatabase.getDatabase(targetContext)
                    .localKeePassDatabaseDao()
                    .deleteDatabaseById(id)
            }
        }
        externalFile?.parentFile?.deleteRecursively()
        vault?.restore(targetContext)
    }

    @Test
    fun createEditDeleteRoundTripsThroughTheCommittedKdbx() {
        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)

            // Create
            compose.onNodeWithTag(TAG_ADD).performClick()
            waitForTag(TAG_EDITOR)
            fillEditor(
                title = CREATED_TITLE,
                userName = CREATED_USER,
                password = CREATED_SECRET,
                url = "https://example.invalid/kdx06b",
                notes = CREATED_NOTE,
            )
            compose.onNodeWithTag(TAG_SAVE).performScrollTo().performClick()
            waitForTag(TAG_DETAIL, timeoutMillis = 30_000L)
            assertTrue(textVisible(CREATED_TITLE))
            saveText("create-detail-semantics.txt", dumpSemantics())
            saveScreenshot("create-detail.png")

            val created = requireNotNull(findEntry(vaultFile(), CREATED_TITLE)) {
                "created entry missing from the committed KDBX"
            }
            assertEquals(CREATED_USER, created.fields["UserName"]?.content)
            assertEquals(CREATED_SECRET, created.fields["Password"]?.content)
            assertEquals(CREATED_NOTE, created.fields["Notes"]?.content)

            compose.onNodeWithTag(TAG_BACK).performClick()
            waitForTag(TAG_LIST)
            assertTrue(textVisible(CREATED_TITLE))

            // Edit the fixture entry
            compose.onNode(hasText(ALPHA) and hasClickAction()).performClick()
            waitForTag(TAG_DETAIL)
            compose.onNodeWithTag(TAG_EDIT).performClick()
            waitForTag(TAG_EDITOR)
            compose.onNodeWithTag(TAG_EDITOR_USERNAME)
                .performScrollTo()
                .performTextClearance()
            compose.onNodeWithTag(TAG_EDITOR_USERNAME).performTextInput(EDITED_USER)
            compose.onNodeWithTag(TAG_EDITOR_PASSWORD)
                .performScrollTo()
                .performTextClearance()
            compose.onNodeWithTag(TAG_EDITOR_PASSWORD).performTextInput(EDITED_SECRET)
            compose.onNodeWithTag(TAG_SAVE).performScrollTo().performClick()
            waitForTag(TAG_DETAIL, timeoutMillis = 30_000L)
            assertTrue(textVisible(EDITED_USER))
            assertFalse(
                "detail still exposes the old username",
                dumpSemantics().contains(ALPHA_USER),
            )
            saveText("edit-detail-semantics.txt", dumpSemantics())
            saveScreenshot("edit-detail.png")

            val edited = requireNotNull(findEntry(vaultFile(), ALPHA)) {
                "edited entry missing from the committed KDBX"
            }
            assertEquals(EDITED_USER, edited.fields["UserName"]?.content)
            assertEquals(EDITED_SECRET, edited.fields["Password"]?.content)

            // Delete
            compose.onNodeWithTag(TAG_DELETE).performClick()
            waitForTag(TAG_CONFIRM_DELETE)
            compose.onNodeWithTag(TAG_CONFIRM_DELETE).performClick()
            waitForTag(TAG_LIST, timeoutMillis = 30_000L)
            assertFalse("deleted entry still visible", textVisible(ALPHA))
            assertNull(findEntry(vaultFile(), ALPHA))
            saveText("delete-list-semantics.txt", dumpSemantics())
            saveScreenshot("delete-list.png")
        }
    }

    @Test
    fun readOnlyVaultShowsAnExplicitRejectionAndLeavesTheFileUnchanged() {
        val readOnlyFile = installExternalReadOnlyVault()
        val before = readOnlyFile.readBytes()
        // Switching to another vault must not revalidate the previous session;
        // the read coordinator is recreated for the explicit new open.
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.lock()
        val opened = VaultContentReads.active.openForHome(
            databaseId = requireNotNull(externalRowId),
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("external fixture did not open: $opened", opened is ActiveVaultOpenResult.Opened)
        assertTrue(
            "external fixture did not publish an active read session",
            VaultContentReads.active.state.value is ActiveVaultHomeReadState.Active,
        )

        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)
            compose.onNodeWithTag(TAG_ADD).performClick()
            waitForTag(TAG_EDITOR)
            fillEditor(
                title = READ_ONLY_TITLE,
                userName = READ_ONLY_USER,
                password = READ_ONLY_SECRET,
                url = "",
                notes = "",
            )
            compose.onNodeWithTag(TAG_SAVE).performScrollTo().performClick()
            waitForTag(TAG_FEEDBACK, timeoutMillis = 30_000L)
            compose.onNodeWithTag(TAG_FEEDBACK).assertTextContains(
                targetContext.getString(R.string.kdx06b_read_only)
            )
            saveText("read-only-feedback-semantics.txt", dumpSemantics())
            saveScreenshot("read-only-feedback.png")
            compose.onNodeWithTag(TAG_DISMISS).performClick()
            waitForTag(TAG_LIST)
        }

        assertTrue("read-only write changed the source", before.contentEquals(readOnlyFile.readBytes()))
        assertNull(findEntry(readOnlyFile, READ_ONLY_TITLE))
    }

    @Test
    fun sourceRevisionChangeRejectsTheWriteAndClearsTheSurface() {
        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)
            val file = vaultFile()
            file.appendBytes(byteArrayOf(0))

            val result = runBlocking {
                VaultContentWrites.active.create(
                    VaultWriteIntent.Create.Entry(
                        ActiveVaultPasswordDraft(
                            title = REVISION_TITLE,
                            userName = REVISION_USER,
                            password = REVISION_SECRET,
                        ),
                    ),
                )
            }
            assertRejected(result, ActiveVaultWriteIdentityFailure.SourceChanged)

            waitForTag(TAG_LOCKED, timeoutMillis = 15_000L)
            assertFalse(textVisible(ALPHA))
            saveText("revision-locked-semantics.txt", dumpSemantics())
            saveScreenshot("revision-locked.png")
        }
    }

    @Test
    fun lockClearsTheEditorAndRejectsTheWriteBridge() {
        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)
            compose.onNodeWithTag(TAG_ADD).performClick()
            waitForTag(TAG_EDITOR)
            fillEditor(
                title = LOCKED_TITLE,
                userName = LOCKED_USER,
                password = LOCKED_SECRET,
                url = "",
                notes = "",
            )

            ActiveVaultRuntime.lock()

            waitForTag(TAG_LOCKED, timeoutMillis = 15_000L)
            assertTrue(
                "editor survived a lock",
                compose.onAllNodesWithTag(TAG_EDITOR).fetchSemanticsNodes().isEmpty(),
            )
            assertFalse(
                "locked surface still exposes the draft",
                dumpSemantics().contains(LOCKED_SECRET),
            )
            val result = runBlocking {
                VaultContentWrites.active.create(
                    VaultWriteIntent.Create.Entry(
                        ActiveVaultPasswordDraft(
                            title = LOCKED_TITLE,
                            userName = LOCKED_USER,
                            password = LOCKED_SECRET,
                        ),
                    ),
                )
            }
            assertRejected(result, ActiveVaultWriteIdentityFailure.Locked)
            saveText("lock-cleared-semantics.txt", dumpSemantics())
            saveScreenshot("lock-cleared.png")
        }
    }

    @Test
    fun pendingCredentialTransitionBlocksTheWrite() {
        val transitionStore = KeePassCredentialTransitionStore(targetContext)
        val databaseId = requireNotNull(vault).id
        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)
            transitionStore.prepare(
                databaseId = databaseId,
                password = "kdx06b-pending-transition",
                keyFileBytes = null,
                keyFileName = null,
            )
            try {
                val result = runBlocking {
                    VaultContentWrites.active.create(
                        VaultWriteIntent.Create.Entry(
                            ActiveVaultPasswordDraft(
                                title = LEGACY_TITLE,
                                userName = LEGACY_USER,
                                password = LEGACY_SECRET,
                            ),
                        ),
                    )
                }
                assertRejected(
                    result,
                    ActiveVaultWriteIdentityFailure.LegacyStateBlocked,
                )
                assertNull(findEntry(vaultFile(), LEGACY_TITLE))
            } finally {
                transitionStore.clear(databaseId)
            }
        }
    }

    private fun installWritableVault(): Kdx04eRegisteredVault {
        val installed = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = testContext.assets,
            fixture = FIXTURE,
            name = VAULT_NAME,
        )
        runBlocking {
            val dao = PasswordDatabase.getDatabase(targetContext).localKeePassDatabaseDao()
            val row = requireNotNull(dao.getDatabaseById(installed.id))
            dao.updateDatabase(
                row.copy(
                    encryptedPassword = SecurityManager(targetContext)
                        .encryptData(FIXTURE_PASSWORD),
                )
            )
        }
        val opened = VaultContentReads.active.openForHome(
            databaseId = installed.id,
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("writable fixture did not open: $opened", opened is ActiveVaultOpenResult.Opened)
        assertTrue(VaultContentReads.active.state.value is ActiveVaultHomeReadState.Active)
        return installed
    }

    private fun installExternalReadOnlyVault(): File {
        val directory = File(targetContext.filesDir, "kdx06b-readonly/${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val file = File(directory, FIXTURE)
        testContext.assets.open("kdx04/$FIXTURE").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val dao = PasswordDatabase.getDatabase(targetContext).localKeePassDatabaseDao()
        val id = runBlocking {
            dao.insertDatabase(
                LocalKeePassDatabase(
                    name = "KDX06B read-only fixture",
                    filePath = Uri.fromFile(file).toString(),
                    storageLocation = KeePassStorageLocation.EXTERNAL,
                    sourceType = KeePassDatabaseSourceType.LOCAL_DOCUMENT_URI,
                    isOfflineAvailable = true,
                )
            )
        }
        check(id > 0L) { "external read-only row was not inserted" }
        externalRowId = id
        externalFile = file
        return file
    }

    private fun vaultFile(): File {
        val installed = requireNotNull(vault)
        return installed.file
    }

    private fun fillEditor(
        title: String,
        userName: String,
        password: String,
        url: String,
        notes: String,
    ) {
        compose.onNodeWithTag(TAG_EDITOR_TITLE)
            .performScrollTo()
            .performTextClearance()
        compose.onNodeWithTag(TAG_EDITOR_TITLE).performTextInput(title)
        compose.onNodeWithTag(TAG_EDITOR_USERNAME)
            .performScrollTo()
            .performTextClearance()
        compose.onNodeWithTag(TAG_EDITOR_USERNAME).performTextInput(userName)
        compose.onNodeWithTag(TAG_EDITOR_PASSWORD)
            .performScrollTo()
            .performTextClearance()
        compose.onNodeWithTag(TAG_EDITOR_PASSWORD).performTextInput(password)
        compose.onNodeWithTag(TAG_EDITOR_URL)
            .performScrollTo()
            .performTextClearance()
        compose.onNodeWithTag(TAG_EDITOR_URL).performTextInput(url)
        compose.onNodeWithTag(TAG_EDITOR_NOTES)
            .performScrollTo()
            .performTextClearance()
        compose.onNodeWithTag(TAG_EDITOR_NOTES).performTextInput(notes)
    }

    private fun assertRejected(
        result: VaultWriteOutcome,
        expected: ActiveVaultWriteIdentityFailure,
    ) {
        val rejected = result as? VaultWriteOutcome.Rejected
            ?: error("Expected Rejected($expected), got $result")
        assertEquals(expected, rejected.failure)
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 20_000L) {
        try {
            compose.waitUntil(timeoutMillis) {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            saveText("timeout-$tag.txt", dumpSemantics())
            runCatching { saveScreenshot("timeout-$tag.png") }
            throw error
        }
    }

    /** Dialogues are separate Compose roots; dump every root for evidence. */
    private fun dumpSemantics(): String {
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
        return (0 until roots.fetchSemanticsNodes().size).joinToString("\n--- root ---\n") { index ->
            roots[index].printToString()
        }
    }

    private fun textVisible(value: String): Boolean =
        compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()

    private fun findEntry(file: File, title: String): Entry? {
        val database = decode(file)
        return findEntry(database.content.group, title)
    }

    private fun findEntry(group: Group, title: String): Entry? {
        group.entries.firstOrNull { entry -> entry.fields["Title"]?.content == title }
            ?.let { return it }
        group.groups.forEach { child ->
            findEntry(child, title)?.let { return it }
        }
        return null
    }

    private fun decode(file: File): KeePassDatabase = KeePassDatabase.decode(
        ByteArrayInputStream(file.readBytes()),
        Credentials.from(EncryptedValue.fromString(FIXTURE_PASSWORD)),
        contentParser = KeePassCodecSupport.contentParser,
        cipherProviders = KeePassCodecSupport.cipherProviders,
    )

    private fun saveText(name: String, value: String) {
        evidenceDir().resolve(name).writeText(value)
    }

    private fun saveScreenshot(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        evidenceDir().resolve(name).outputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    private fun evidenceDir(): File =
        File(targetContext.getExternalFilesDir("kdx06b") ?: targetContext.filesDir, "kdx06b")
            .apply { mkdirs() }

    private companion object {
        const val FIXTURE = "password.kdbx"
        const val FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX06B device fixture"
        const val ALPHA = "KDX02_ACTIVE_ALPHA"
        const val ALPHA_USER = "KDX02_ACTIVE_USER_ALPHA"
        const val CREATED_TITLE = "KDX06B_DEVICE_CREATED"
        const val CREATED_USER = "KDX06B_DEVICE_CREATED_USER"
        const val CREATED_SECRET = "kdx06b-device-created-secret"
        const val CREATED_NOTE = "KDX06B_DEVICE_CREATED_NOTE"
        const val EDITED_USER = "KDX06B_DEVICE_EDITED_USER"
        const val EDITED_SECRET = "kdx06b-device-edited-secret"
        const val READ_ONLY_TITLE = "KDX06B_READONLY_ATTEMPT"
        const val READ_ONLY_USER = "KDX06B_READONLY_USER"
        const val READ_ONLY_SECRET = "kdx06b-readonly-secret"
        const val REVISION_TITLE = "KDX06B_REVISION_ATTEMPT"
        const val REVISION_USER = "KDX06B_REVISION_USER"
        const val REVISION_SECRET = "kdx06b-revision-secret"
        const val LOCKED_TITLE = "KDX06B_LOCKED_ATTEMPT"
        const val LOCKED_USER = "KDX06B_LOCKED_USER"
        const val LOCKED_SECRET = "kdx06b-locked-secret"
        const val LEGACY_TITLE = "KDX06B_LEGACY_ATTEMPT"
        const val LEGACY_USER = "KDX06B_LEGACY_USER"
        const val LEGACY_SECRET = "kdx06b-legacy-secret"

        const val TAG_LIST = "kdx06a_active_list"
        const val TAG_DETAIL = "kdx06a_active_detail"
        const val TAG_BACK = "kdx06a_active_back"
        const val TAG_LOCKED = "kdx06a_active_locked"
        const val TAG_ADD = "kdx06b_add"
        const val TAG_EDIT = "kdx06b_edit"
        const val TAG_DELETE = "kdx06b_delete"
        const val TAG_EDITOR = "kdx06b_editor"
        const val TAG_EDITOR_TITLE = "kdx06b_editor_title"
        const val TAG_EDITOR_USERNAME = "kdx06b_editor_username"
        const val TAG_EDITOR_PASSWORD = "kdx06b_editor_password"
        const val TAG_EDITOR_URL = "kdx06b_editor_url"
        const val TAG_EDITOR_NOTES = "kdx06b_editor_notes"
        const val TAG_SAVE = "kdx06b_save"
        const val TAG_CONFIRM_DELETE = "kdx06b_confirm_delete"
        const val TAG_FEEDBACK = "kdx06b_feedback"
        const val TAG_DISMISS = "kdx06b_dismiss"
    }
}
