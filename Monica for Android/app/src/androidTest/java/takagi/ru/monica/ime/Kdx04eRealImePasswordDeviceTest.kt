package takagi.ru.monica.ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.os.Process
import android.os.SystemClock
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.autofill_ng.AutofillPreferences
import takagi.ru.monica.autofill_ng.fixture.AutofillFormFixtureActivity
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault
import takagi.ru.monica.keepass.kdx04.Kdx04eUiDriver
import takagi.ru.monica.security.SecondarySessionManager
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.utils.AppLocaleStringResolver

/**
 * KDX-04-E-1 acceptance with the real [MonicaInputMethodService] in `:ime`.
 *
 * The unlock screen is the production main-process Activity, reached through
 * the non-exported broker service. The fixture application runs in its own
 * process; no debug `:ime` client or direct runtime call participates here.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04eRealImePasswordDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private val strings = AppLocaleStringResolver(targetContext)
    private val unlockTitle: String get() = strings.get(R.string.ime_unlock_title)
    private val automation: UiAutomation = instrumentation.getUiAutomation(
        UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    )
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

        driver = Kdx04eUiDriver(instrumentation, automation)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        // A screen-off cycle releases any lease left by a previous test that
        // shared this IME process, so every test starts in "needs unlock".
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
        // Destroy the IME service so a later test in the same instrumentation
        // does not inherit its in-memory lease cache.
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
    fun realImeUnlocksTheRegisteredKdbxAndFillsThePasswordOnlyOnDemand() {
        openFixture()
        focusField(0)
        lockPasswordPanel()
        requestUnlockFromIme()
        submitMasterPassword()
        awaitPasswordList()

        expandPasswordActions()
        driver.tapExactText(strings.get(R.string.password), 20_000L)
        assertTrue(
            "the password action did not insert the on-demand secret; ui=${driver.describeUi()}",
            driver.waitForText(SECRET, 15_000L) != null,
        )

        driver.tapExactText(strings.get(R.string.search), 15_000L)
        typeSearchQuery("alpha")
        driver.waitForText("alpha", 15_000L)
        // The result list is intentionally replaced by the keyboard while the
        // query is being edited; leave search editing to inspect the filtered list.
        driver.tapDescription(strings.get(R.string.back))
        assertTrue(
            "search did not narrow the leased list; ui=${driver.describeUi()}",
            driver.waitForTextGone(BETA_TITLE, 15_000L),
        )
        val alphaVisible = try {
            driver.waitForText(ALPHA_TITLE, 15_000L) != null
        } catch (error: IllegalStateException) {
            throw AssertionError(
                "the matching leased entry disappeared after filtering; ui=${driver.describeUi()}",
                error,
            )
        }
        assertTrue("the matching leased entry disappeared after filtering", alphaVisible)
    }

    @Test
    fun legacySessionFlagsDoNotAuthorizeTheRealPasswordPanel() {
        SessionManager.markUnlocked()
        SecondarySessionManager.markUnlocked()
        assertTrue(SessionManager.isUnlocked.value)
        assertTrue(SecondarySessionManager.isUnlocked.value)

        openFixture()
        focusField(0)
        lockPasswordPanel()
        requestUnlockFromIme()
        assertFalse(
            "legacy session flags exposed KDBX entries",
            driver.hasText(ALPHA_TITLE) || driver.hasText(BETA_TITLE),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        cancelUnlockActivity()
    }

    @Test
    fun panelSwitchAndScreenOffBothClearTheAuthorizedPasswordCache() {
        openFixture()
        focusField(0)
        lockPasswordPanel()
        requestUnlockFromIme()
        submitMasterPassword()
        awaitPasswordList()

        driver.tapDescription(strings.get(R.string.ime_toolbar_keyboard))
        driver.waitForDescription(strings.get(R.string.ime_toolbar_autofill), 15_000L)
        focusField(0)
        requestUnlockFromIme()
        assertFalse(
            "switching panels must not keep the leased list",
            driver.hasText(ALPHA_TITLE),
        )
        cancelUnlockActivity()

        focusField(0)
        requestUnlockFromIme()
        submitMasterPassword()
        awaitPasswordList()

        driver.shell("input keyevent KEYCODE_SLEEP")
        SystemClock.sleep(2_000L)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        SystemClock.sleep(1_000L)

        focusField(0)
        requestUnlockFromIme()
        assertFalse(
            "screen-off must clear the cached lease and entries",
            driver.hasText(ALPHA_TITLE) || driver.hasText(BETA_TITLE),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        cancelUnlockActivity()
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
        driver.tapDescription(strings.get(R.string.ime_toolbar_keyboard))
        driver.waitForDescription(strings.get(R.string.ime_toolbar_autofill), 15_000L)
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

    /**
     * Taps the PASSWORDS toolbar. The broker launches the main-process Activity
     * immediately; the in-IME unlock panel is only a fallback when that launch
     * did not surface.
     */
    private fun requestUnlockFromIme() {
        driver.tapDescription(strings.get(R.string.ime_toolbar_autofill))
        val started = SystemClock.uptimeMillis()
        val deadline = started + 30_000L
        var fallbackTried = false
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.findEditableWindowContainingText(unlockTitle) != null) return
            // Give the broker-launched Activity time to surface. Tapping the
            // IME fallback during the transition can land on the Activity and
            // dismiss it.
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

    private fun submitMasterPassword() {
        assertTrue(
            "main-process unlock Activity is not resumed",
            driver.isActivityResumed("ActiveVaultUnlockActivity"),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 30_000L)
        val field = driver.enterTextInEditableField(PASSWORD, windowText = unlockTitle)
        assertEquals(
            "typed password length mismatch: '${field.text}'",
            PASSWORD.length,
            field.text?.length,
        )
        driver.tapLabelledControl(strings.get(R.string.unlock))
        assertTrue(
            "unlock Activity did not finish after the lease was minted",
            driver.waitForEditableWindowContainingTextGone(unlockTitle, 30_000L),
        )
    }

    private fun awaitPasswordList() {
        driver.waitForText(ALPHA_TITLE, 40_000L)
        driver.waitForText(BETA_TITLE, 20_000L)
    }

    /** The row tap can land while the restored list is still settling. */
    private fun expandPasswordActions() {
        val password = strings.get(R.string.password)
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            driver.tapExactText(ALPHA_TITLE, 10_000L)
            if (driver.findNodeOrNull { it.text?.toString() == password } != null) return
            SystemClock.sleep(250L)
        }
        throw AssertionError("password actions did not expand; ui=${driver.describeUi()}")
    }

    private fun typeSearchQuery(query: String) {
        for (letter in query) {
            val node = driver.findNode(15_000L, "keyboard key $letter") { node ->
                val description = node.contentDescription?.toString()
                description == letter.toString() ||
                    description == letter.uppercaseChar().toString()
            }
            driver.tapNode(node)
        }
    }

    private fun cancelUnlockActivity() {
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        driver.tapLabelledControl(strings.get(R.string.cancel))
        assertTrue(driver.waitForEditableWindowContainingTextGone(unlockTitle, 20_000L))
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val SECRET = "kdx02-entry-secret-alpha"
        const val ALPHA_TITLE = "KDX02_ACTIVE_ALPHA"
        const val BETA_TITLE = "KDX02_ACTIVE_BETA"
        const val VAULT_NAME = "KDX04E Real IME"
    }
}
