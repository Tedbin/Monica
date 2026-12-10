package takagi.ru.monica.ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.AutofillPreferences
import takagi.ru.monica.autofill_ng.fixture.AutofillFormFixtureActivity
import takagi.ru.monica.keepass.ActiveVaultReaderService
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault
import takagi.ru.monica.keepass.kdx04.Kdx04eUiDriver
import takagi.ru.monica.security.SecondarySessionManager
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.utils.AppLocaleStringResolver

/**
 * KDX-10 device coverage for main-process lock invalidation.
 *
 * The IME runs in its own process and holds a lease minted by the main-process
 * broker. Locking the main vault must invalidate that lease: the next liveness
 * probe clears the leased rows in `:ime`, and the panel demands a fresh grant.
 * No Room row or cached metadata may survive the lock.
 */
@RunWith(AndroidJUnit4::class)
class Kdx10RealImeMainLockDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private val strings = AppLocaleStringResolver(targetContext)
    private val unlockTitle: String get() = strings.get(R.string.ime_unlock_title)
    private lateinit var automation: UiAutomation
    private val testUser = Process.myUid() / 100_000

    private lateinit var driver: Kdx04eUiDriver
    private lateinit var vault: Kdx04eRegisteredVault
    private lateinit var serviceComponent: ComponentName
    private lateinit var preferences: AutofillPreferences
    private var previousIme: String = ""
    private var wasEnabled = false
    private var oldFlags = 0
    private var keyboardOptions: ImeKeyboardOptions? = null
    private var showImeWithHardwareKeyboard = "0"

    @Before
    fun setUp() = runBlocking {
        assertTrue(ActiveVaultRuntime.isInitialized)
        assertTrue(ActiveVaultRuntime.isVaultOwnerProcess)
        assertTrue(ActiveVaultRuntime.lifecycleReady)
        ActiveVaultRuntime.lock()
        SessionManager.markLocked()
        SecondarySessionManager.markLocked()

        automation = obtainUiAutomation()
        driver = Kdx04eUiDriver(instrumentation, automation)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        driver.shell("input keyevent KEYCODE_SLEEP")
        SystemClock.sleep(1_000L)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        SystemClock.sleep(500L)

        vault = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = context.assets,
            fixture = "password.kdbx",
            name = VAULT_NAME,
        )

        serviceComponent = ComponentName(targetContext, MonicaInputMethodService::class.java)
        val component = serviceComponent.flattenToShortString()
        previousIme = driver.shell(
            "settings --user $testUser get secure default_input_method"
        )
        require(previousIme.matches(Regex("[A-Za-z0-9_./]+"))) {
            "unexpected default IME: $previousIme"
        }
        wasEnabled = driver.shell(
            "settings --user $testUser get secure enabled_input_methods"
        ).split(':').any { entry ->
            ComponentName.unflattenFromString(entry.substringBefore(';')) == serviceComponent
        }

        preferences = AutofillPreferences(targetContext)
        val options = preferences.imeKeyboardOptions.first()
        keyboardOptions = options
        preferences.setImeScramblePin(options.scramblePin)
        preferences.setImeHidePinPreview(options.hidePinPreview)

        oldFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        showImeWithHardwareKeyboard = driver.shell(
            "settings --user $testUser get secure show_ime_with_hard_keyboard"
        ).trim()
        driver.shell(
            "settings --user $testUser put secure show_ime_with_hard_keyboard 1"
        )
        driver.shell("ime enable --user $testUser $component")
        driver.shell("ime set --user $testUser $component")
        assertEquals(
            component,
            driver.shell("settings --user $testUser get secure default_input_method"),
        )
    }

    @After
    fun tearDown() = runBlocking {
        val options = keyboardOptions
        if (options != null) {
            runCatching {
                preferences.setImeScramblePin(options.scramblePin)
                preferences.setImeHidePinPreview(options.hidePinPreview)
            }
        }
        runCatching { driver.shell("input keyevent KEYCODE_BACK") }
        runCatching { driver.shell("input keyevent KEYCODE_BACK") }
        runCatching {
            driver.shell(
                "ime set --user $testUser ${serviceComponent.flattenToShortString()}"
            )
        }
        runCatching {
            driver.shell("ime set --user $testUser $previousIme")
        }
        runCatching {
            driver.shell(
                "ime disable --user $testUser ${serviceComponent.flattenToShortString()}"
            )
        }
        SystemClock.sleep(1_000L)
        if (wasEnabled) {
            runCatching {
                driver.shell(
                    "ime enable --user $testUser ${serviceComponent.flattenToShortString()}"
                )
            }
        }
        runCatching {
            driver.shell(
                "settings --user $testUser put secure show_ime_with_hard_keyboard " +
                    showImeWithHardwareKeyboard
            )
        }
        runCatching {
            automation.serviceInfo = automation.serviceInfo.apply { flags = oldFlags }
        }
        ActiveVaultRuntime.lock()
        SessionManager.markLocked()
        SecondarySessionManager.markLocked()
        vault.restore(targetContext)
    }

    @Test
    fun mainProcessLockInvalidatesTheRealImeLeaseAndClearsTheList() {
        openFixture()
        focusField(0)
        lockPasswordPanel()
        requestUnlockFromIme()
        submitMasterPassword()
        awaitPasswordList()
        captureScreen("01-unlocked-list")
        saveAutomationDump("10-unlocked-list.xml")

        // Lock the main process while the real :ime still holds the lease.
        ActiveVaultRuntime.lock()

        // The IME probes the main-process lease every second. Wait for the
        // positive "unlock required" state instead of an absent node, which
        // can be transient while the panel recomposes.
        val unlockRequired = waitForUnlockRequired()
        captureScreen(if (unlockRequired) "02-main-lock-cleared" else "02-main-lock-observing")
        saveAutomationDump("11-main-lock.xml")
        assertTrue(
            "main-process lock did not reach the real :ime; " +
                "windows=${windowCount()} flags=${automationFlags()} ui=${driver.describeUi()}",
            unlockRequired,
        )
        assertFalse(
            "main-process lock left a leased row visible in :ime",
            containsText(ALPHA_TITLE) || containsText(BETA_TITLE),
        )
        assertTrue(
            "main-process lock left a reader lease behind",
            waitForReaderLeaseCount(0, 15_000L),
        )

        // A fresh grant is required before the panel can list rows again.
        focusField(0)
        requestUnlockFromIme(awaitEditableActivity = false)
        captureScreen("03-main-lock-fresh-grant")
        driver.shell("input keyevent KEYCODE_BACK")
    }

    @Test
    fun keyboardPanelEndCompletesTheRequestAndRequiresAFreshGrant() {
        openFixture()
        focusField(0)
        lockPasswordPanel()
        requestUnlockFromIme()
        submitMasterPassword()
        awaitPasswordList()
        captureScreen("04-panel-end-before")
        saveAutomationDump("14-panel-end-before.xml")
        assertTrue(
            "panel was not authorized before the panel-end tap",
            ActiveVaultReaderService.debugLeaseCount() > 0,
        )
        tapImeToolbarItem(TOOLBAR_KEYBOARD)
        SystemClock.sleep(1_000L)
        captureScreen("05-panel-end-after-tap")
        saveAutomationDump("15-panel-end-after.xml")
        assertTrue(
            "completed panel request did not release its reader lease",
            waitForReaderLeaseCount(0, 15_000L),
        )
        assertFalse(
            "completed panel request left leased rows in :ime",
            driver.hasText(ALPHA_TITLE) || driver.hasText(BETA_TITLE),
        )
        captureScreen("05-panel-end-after")

        // The same panel must not inherit the completed request.
        requestUnlockFromIme(
            captureName = "06-second-unlock-tap",
            awaitEditableActivity = false,
        )
        captureScreen("06-second-unlock-activity")
        saveAutomationDump("16-fresh-grant.xml")
        driver.shell("input keyevent KEYCODE_BACK")
    }

    private fun waitForActivityResumed(activityName: String, timeoutMillis: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.isActivityResumed(activityName)) return true
            SystemClock.sleep(200L)
        }
        return driver.isActivityResumed(activityName)
    }

    /**
     * Waits for the panel-level "unlock required" message.
     *
     * This emulator drops the UiAutomation service info (and with it the
     * interactive-window list) while the main process locks, even though
     * screenshots and the IME keep working. Re-applying the flags restores
     * observation instead of reporting a false miss; the observed windows
     * are counted in the failure message so a genuine miss stays diagnosable.
     */
    private fun waitForUnlockRequired(timeoutMillis: Long = 30_000L): Boolean {
        val text = strings.get(R.string.ime_unlock_required)
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.automation !== instrumentation.uiAutomation) {
                driver = Kdx04eUiDriver(instrumentation, instrumentation.uiAutomation)
            }
            if (windowCount() == 0) {
                restoreWindowFlags()
            }
            if (driver.findNodeOrNull { it.text?.toString()?.contains(text) == true } != null) {
                return true
            }
            SystemClock.sleep(100L)
        }
        return false
    }

    private fun saveAutomationDump(name: String) {
        runCatching {
            val dir = File(targetContext.getExternalFilesDir(null), "kdx10-evidence")
                .apply { mkdirs() }
            val xml = buildString {
                append("<?xml version='1.0' encoding='UTF-8'?>\n<hierarchy>\n")
                for (window in instrumentation.uiAutomation.windows) {
                    val root = runCatching { window.root }.getOrNull() ?: continue
                    append("<window title=\"")
                    append(xmlEscape(window.title?.toString().orEmpty()))
                    append("\" type=\"")
                    append(window.type)
                    append("\">\n")
                    appendNode(root, this, 1)
                    append("</window>\n")
                }
                append("</hierarchy>\n")
            }
            File(dir, name).writeText(xml)
        }
    }

    private fun appendNode(
        node: AccessibilityNodeInfo,
        output: StringBuilder,
        depth: Int,
    ) {
        val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        output.append("  ".repeat(depth))
        output.append("<node text=\"")
        output.append(xmlEscape(node.text?.toString().orEmpty()))
        output.append("\" content-desc=\"")
        output.append(xmlEscape(node.contentDescription?.toString().orEmpty()))
        output.append("\" class=\"")
        output.append(xmlEscape(node.className?.toString().orEmpty()))
        output.append("\" package=\"")
        output.append(xmlEscape(node.packageName?.toString().orEmpty()))
        output.append("\" editable=\"")
        output.append(node.isEditable)
        output.append("\" bounds=\"[")
        output.append(bounds.left)
        output.append(',')
        output.append(bounds.top)
        output.append("][")
        output.append(bounds.right)
        output.append(',')
        output.append(bounds.bottom)
        output.append("]\" />\n")
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            appendNode(child, output, depth + 1)
        }
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun waitForReaderLeaseCount(expected: Int, timeoutMillis: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (ActiveVaultReaderService.debugLeaseCount() == expected) return true
            SystemClock.sleep(100L)
        }
        return ActiveVaultReaderService.debugLeaseCount() == expected
    }

    private fun containsText(text: String): Boolean = driver.hasText(text)

    private fun windowCount(): Int =
        runCatching { instrumentation.uiAutomation.windows.size }.getOrDefault(0)

    private fun automationFlags(): String =
        runCatching { instrumentation.uiAutomation.serviceInfo.flags.toString() }
            .getOrElse { "unavailable" }

    private fun restoreWindowFlags() {
        runCatching {
            val live = instrumentation.uiAutomation
            live.serviceInfo = live.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
            if (driver.automation !== live) {
                driver = Kdx04eUiDriver(instrumentation, live)
            }
        }
    }

    private fun obtainUiAutomation(): UiAutomation {
        var last: IllegalStateException? = null
        repeat(10) {
            try {
                return instrumentation.getUiAutomation(
                    UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                )
            } catch (error: IllegalStateException) {
                // A previous test's UiAutomation may still be connecting.
                last = error
                SystemClock.sleep(500L)
            }
        }
        throw requireNotNull(last)
    }

    private fun openFixture() {
        val instance = UUID.randomUUID().toString()
        targetContext.startActivity(
            Intent().apply {
                component = ComponentName(context, AutofillFormFixtureActivity::class.java)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra("scenario", "login")
                putExtra("accessibilityOnly", true)
                putExtra("fixtureInstance", instance)
            }
        )
        driver.waitForDescription("fixture-instance-$instance", 20_000L)
    }

    /** Switching to KEYBOARD releases any lease kept by a previous test. */
    private fun lockPasswordPanel() {
        tapImeToolbarItem(TOOLBAR_KEYBOARD)
        SystemClock.sleep(500L)
    }

    /**
     * The emulator occasionally drops the IME's accessibility window after the
     * main-process unlock Activity closes. Fall back to the toolbar's fixed
     * first-cell position in that case; the password panel keeps the same
     * toolbar geometry.
     */
    private fun tapImeToolbarItem(index: Int) {
        val description = when (index) {
            TOOLBAR_KEYBOARD -> strings.get(R.string.ime_toolbar_keyboard)
            TOOLBAR_AUTOFILL -> strings.get(R.string.ime_toolbar_autofill)
            else -> null
        }
        // The toolbar geometry is stable; a shell tap keeps this test working
        // when the emulator drops the IME's accessibility window.
        val size = Regex("(\\d+)x(\\d+)")
            .find(driver.shell("wm size"))
            ?.groupValues
            ?.drop(1)
            ?.mapNotNull(String::toIntOrNull)
        if (size?.size == 2 && index in TOOLBAR_X_PERCENT.indices) {
            driver.shell(
                "input tap ${size[0] * TOOLBAR_X_PERCENT[index] / 100} " +
                    "${size[1] * TOOLBAR_Y_PERCENT / 100}"
            )
            return
        }
        if (description != null) {
            // Only the Monica IME window may own this label; the navigation
            // bar's input-method switcher can expose a similarly named node.
            findImeToolbarNode(description)?.let { node ->
                runCatching { driver.tapNode(node) }.onSuccess { return }
            }
            driver.tapDescription(description)
        }
    }

    private fun findImeToolbarNode(description: String): AccessibilityNodeInfo? {
        for (window in instrumentation.uiAutomation.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() != targetContext.packageName) continue
            driver.findNodeWithin(root) {
                it.contentDescription?.toString() == description
            }?.let { return it }
        }
        return null
    }

    private fun focusField(index: Int) {
        val toolbar = strings.get(R.string.ime_toolbar_autofill)
        // A cold `:ime` process initializes security storage and Room before
        // the toolbar can render.
        val deadline = SystemClock.uptimeMillis() + 90_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val field = driver.findNodeOrNull {
                it.contentDescription?.toString() == "fixture-field-$index"
            }
            if (field != null) driver.tapNode(field)
            if (driver.findNodeOrNull {
                    it.text?.toString() == toolbar ||
                        it.contentDescription?.toString() == toolbar
                } != null
            ) {
                return
            }
            SystemClock.sleep(300L)
        }
        error("IME toolbar did not appear for fixture-field-$index")
    }

    /** Taps PASSWORDS; the broker launches the main-process unlock Activity. */
    private fun requestUnlockFromIme(
        captureName: String? = null,
        awaitEditableActivity: Boolean = true,
    ) {
        tapImeToolbarItem(TOOLBAR_AUTOFILL)
        SystemClock.sleep(800L)
        if (captureName != null) captureScreen(captureName)
        if (!awaitEditableActivity) {
            assertTrue(
                "panel did not require a fresh main-process grant",
                waitForActivityResumed("ActiveVaultUnlockActivity", 20_000L),
            )
            return
        }
        val started = SystemClock.uptimeMillis()
        val deadline = started + 30_000L
        var fallbackTried = false
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.findEditableWindowContainingText(unlockTitle) != null) return
            if (!fallbackTried && SystemClock.uptimeMillis() - started > 3_000L) {
                val fallback = driver.findNodeOrNull {
                    it.text?.toString() == strings.get(R.string.ime_unlock_open_app)
                }
                if (fallback != null) {
                    driver.tapNode(fallback)
                    fallbackTried = true
                }
            }
            SystemClock.sleep(50)
        }
        driver.waitForEditableWindowContainingText(unlockTitle, 30_000L)
    }

    /**
     * Types the fixture password and submits it.
     *
     * Injected keys are occasionally dropped or reordered by this emulator,
     * and a length check cannot tell the fixture password from a permutation
     * of it. The field is revealed once (fictional credential) so the exact
     * value is verified before submitting, and a rejected submission is
     * retyped once.
     */
    private fun submitMasterPassword() {
        assertTrue(
            "main-process unlock Activity is not resumed",
            driver.isActivityResumed("ActiveVaultUnlockActivity"),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 30_000L)
        var detail = "unlock Activity did not finish after the lease was minted"
        repeat(2) { attempt ->
            typeMasterPassword()
            driver.tapLabelledControl(strings.get(R.string.unlock))
            if (driver.waitForEditableWindowContainingTextGone(unlockTitle, 15_000L)) {
                return
            }
            captureScreen("03-unlock-stuck-${attempt + 1}")
            detail = "unlock Activity did not finish after attempt ${attempt + 1}: " +
                driver.describeUi()
            SystemClock.sleep(1_000L)
            driver.waitForEditableWindowContainingText(unlockTitle, 10_000L)
        }
        fail(detail)
    }

    private fun typeMasterPassword() {
        repeat(3) {
            clearPasswordField()
            driver.enterTextInEditableField(PASSWORD, windowText = unlockTitle)
            if (!ensurePasswordVisible()) {
                // Without the visibility toggle the masked text can only be
                // checked by length; accept it rather than fail on an
                // observation limitation.
                if (passwordFieldText()?.length == PASSWORD.length) return
                return@repeat
            }
            if (passwordFieldText() == PASSWORD) {
                hidePassword()
                return
            }
        }
        fail("could not type the fictional master password exactly: '${passwordFieldText()}'")
    }

    private fun clearPasswordField() {
        val root = driver.waitForEditableWindowContainingText(unlockTitle, 30_000L)
        val field = requireNotNull(driver.findEditableNodeWithin(root)) {
            "missing password field"
        }
        if (driver.setText(field, "")) {
            SystemClock.sleep(200L)
            if (passwordFieldText().isNullOrEmpty()) return
        }
        driver.tapNode(field)
        driver.sendKey(KeyEvent.KEYCODE_MOVE_END)
        val length = passwordFieldText()?.length ?: PASSWORD.length
        repeat(length + 4) { driver.sendKey(KeyEvent.KEYCODE_DEL) }
        SystemClock.sleep(200L)
    }

    private fun ensurePasswordVisible(): Boolean {
        val hide = strings.get(R.string.hide_password)
        val show = strings.get(R.string.show_password)
        if (driver.findNodeWithin(unlockWindow()) {
                it.contentDescription?.toString() == hide
            } != null
        ) {
            return true
        }
        val toggle = driver.findNodeWithin(unlockWindow()) {
            it.contentDescription?.toString() == show
        } ?: return false
        driver.clickNode(toggle)
        SystemClock.sleep(400L)
        return driver.findNodeWithin(unlockWindow()) {
            it.contentDescription?.toString() == hide
        } != null
    }

    private fun hidePassword() {
        val hide = strings.get(R.string.hide_password)
        val toggle = driver.findNodeWithin(unlockWindow()) {
            it.contentDescription?.toString() == hide
        } ?: return
        driver.clickNode(toggle)
        SystemClock.sleep(200L)
    }

    private fun unlockWindow(): AccessibilityNodeInfo =
        driver.waitForEditableWindowContainingText(unlockTitle, 30_000L)

    private fun passwordFieldText(): String? =
        driver.findEditableNodeWithin(unlockWindow())?.text?.toString()

    private fun awaitPasswordList() {
        driver.waitForText(ALPHA_TITLE, 40_000L)
        driver.waitForText(BETA_TITLE, 20_000L)
    }

    private fun captureScreen(name: String) {
        runCatching {
            val dir = File(targetContext.getExternalFilesDir(null), "kdx10-evidence")
                .apply { mkdirs() }
            val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return@runCatching
            File(dir, "$name.png").outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    private companion object {
        // Toolbar cells: keyboard, passwords, authenticators, documents,
        // generator, autofill settings, hide.
        const val TOOLBAR_KEYBOARD = 0
        const val TOOLBAR_AUTOFILL = 1
        const val TOOLBAR_Y_PERCENT = 65
        val TOOLBAR_X_PERCENT = intArrayOf(7, 22, 37, 52, 67, 82, 97)

        // The device test fixture uses a fictional master password.
        const val PASSWORD = "kdx02-password-fixture"
        const val ALPHA_TITLE = "KDX02_ACTIVE_ALPHA"
        const val BETA_TITLE = "KDX02_ACTIVE_BETA"
        const val VAULT_NAME = "KDX10 Real IME Lock"
    }
}
