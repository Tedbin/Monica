package takagi.ru.monica.ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
 * KDX-04-E-2 acceptance with the real [MonicaInputMethodService].
 *
 * AUTHENTICATORS and DOCUMENTS are unlocked through the production main-process
 * broker; the IME receives metadata only and fetches the OTP/card value on an
 * explicit tap. No debug `:ime` client participates in these tests.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04eRealImePanelDeviceTest {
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
        driver.shell("input keyevent KEYCODE_SLEEP")
        SystemClock.sleep(1_000L)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        SystemClock.sleep(500L)

        vault = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = context.assets,
            fixture = FIXTURE_NAME,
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
    fun authenticatorPanelGrantsAFreshLeaseAndFetchesTheCodeOnTap() {
        openFixture("otp")
        focusField(1)
        selectPanelAndAwaitUnlock(strings.get(R.string.authenticator))
        submitMasterPassword()
        awaitAuthenticatorList()

        assertTrue(
            "a lease row must not display an OTP before the explicit tap",
            driver.hasText(strings.get(R.string.ime_otp_tap_to_fetch)),
        )
        assertTrue(
            "HOTP must be listed without a usable code",
            driver.hasText(strings.get(R.string.ime_otp_unavailable_short)),
        )
        assertTrue(
            "the focused field must stay empty while the list is metadata-only; " +
                "actual='${fieldText(1)}' ui=${driver.describeUi()}",
            fieldText(1).isNullOrEmpty(),
        )

        driver.tapLabelledControl(OTP_TITLE)
        val code = awaitFieldText(1) { it.matches(Regex("\\d{6}")) }
        assertEquals("unexpected OTP length", 6, code.length)

        // Switching to DOCUMENTS drops the authenticator lease and asks again.
        selectPanelAndAwaitUnlock(strings.get(R.string.nav_card_wallet))
        assertFalse(
            "the authenticator list survived a panel switch",
            driver.hasText(OTP_TITLE),
        )
        cancelUnlockActivity()
    }

    @Test
    fun documentPanelListsMetadataAndFillsOnlyTheSelectedCardField() {
        openFixture("wallet_card")
        focusField(0)
        selectPanelAndAwaitUnlock(strings.get(R.string.nav_card_wallet))
        submitMasterPassword()
        awaitDocumentList()

        assertFalse("the card number leaked into the list", driver.hasText(CARD_NUMBER))
        assertFalse("the cvv leaked into the list", driver.hasText(CARD_CVV))
        assertTrue(
            "the document metadata row is missing",
            driver.hasText(DOCUMENT_TITLE),
        )

        driver.tapLabelledControl(CARD_TITLE)
        driver.tapLabelledControl("Card Number")
        awaitFieldText(0) { it == CARD_NUMBER }
        assertTrue(
            "an unselected wallet value must not be filled; " +
                "actual='${fieldText(1)}' ui=${driver.describeUi()}",
            fieldText(1).isNullOrEmpty(),
        )

        selectPanelAndAwaitUnlock(strings.get(R.string.authenticator))
        assertFalse(
            "the document list survived a panel switch",
            driver.hasText(CARD_TITLE),
        )
        cancelUnlockActivity()
    }

    @Test
    fun legacySessionFlagsDoNotAuthorizePanelContent() {
        SessionManager.markUnlocked()
        SecondarySessionManager.markUnlocked()
        assertTrue(SessionManager.isUnlocked.value)
        assertTrue(SecondarySessionManager.isUnlocked.value)

        openFixture("otp")
        focusField(1)
        selectPanelAndAwaitUnlock(strings.get(R.string.authenticator))
        assertFalse(
            "legacy session flags exposed authenticator entries",
            driver.hasText(OTP_TITLE) || driver.hasText(OTP_SECOND_TITLE),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        cancelUnlockActivity()

        focusField(1)
        selectPanelAndAwaitUnlock(strings.get(R.string.nav_card_wallet))
        assertFalse(
            "legacy session flags exposed wallet entries",
            driver.hasText(CARD_TITLE) || driver.hasText(DOCUMENT_TITLE),
        )
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        cancelUnlockActivity()
    }

    @Test
    fun screenOffClearsTheAuthenticatorLease() {
        openFixture("otp")
        focusField(1)
        selectPanelAndAwaitUnlock(strings.get(R.string.authenticator))
        submitMasterPassword()
        awaitAuthenticatorList()

        driver.shell("input keyevent KEYCODE_SLEEP")
        SystemClock.sleep(2_000L)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        SystemClock.sleep(1_000L)

        focusField(1)
        selectPanelAndAwaitUnlock(strings.get(R.string.authenticator))
        assertFalse(
            "screen-off must clear the authenticator lease and rows",
            driver.hasText(OTP_TITLE) || driver.hasText(OTP_SECOND_TITLE),
        )
        cancelUnlockActivity()
    }

    private fun openFixture(scenario: String) {
        val instance = UUID.randomUUID().toString()
        targetContext.startActivity(
            Intent().apply {
                component = ComponentName(context, AutofillFormFixtureActivity::class.java)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra("scenario", scenario)
                putExtra("accessibilityOnly", true)
                putExtra("fixtureInstance", instance)
            }
        )
        driver.waitForDescription("fixture-instance-$instance", 20_000L)
    }

    /** Taps a vault panel; the broker launches the main-process unlock Activity. */
    private fun selectPanelAndAwaitUnlock(toolbarDescription: String) {
        driver.tapDescription(toolbarDescription)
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

    private fun awaitAuthenticatorList() {
        driver.waitForText(OTP_TITLE, 40_000L)
        driver.waitForText(OTP_SECOND_TITLE, 20_000L)
        driver.waitForText(HOTP_TITLE, 20_000L)
    }

    private fun awaitDocumentList() {
        driver.waitForText(CARD_TITLE, 40_000L)
        driver.waitForText(DOCUMENT_TITLE, 20_000L)
    }

    private fun cancelUnlockActivity() {
        driver.waitForEditableWindowContainingText(unlockTitle, 20_000L)
        driver.tapLabelledControl(strings.get(R.string.cancel))
        assertTrue(driver.waitForEditableWindowContainingTextGone(unlockTitle, 20_000L))
    }

    /**
     * API 37 reports an empty EditText's hint as its accessibility text, so the
     * hint must not be mistaken for a filled value.
     */
    private fun fieldText(index: Int): String? =
        driver.findNodeOrNull {
            it.contentDescription?.toString() == "fixture-field-$index"
        }?.let { node ->
            val text = node.text?.toString()
            if (text != null && text == node.hintText?.toString()) "" else text
        }

    private fun awaitFieldText(index: Int, predicate: (String) -> Boolean): String {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        var last: String? = null
        while (SystemClock.uptimeMillis() < deadline) {
            last = fieldText(index)
            if (last != null && predicate(last)) return last
            SystemClock.sleep(100L)
        }
        throw AssertionError(
            "field $index did not reach the expected value; last='$last' ui=${driver.describeUi()}",
        )
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val FIXTURE_NAME = "panels.kdbx"
        const val OTP_TITLE = "KDX02_OTP_ALPHA"
        const val OTP_SECOND_TITLE = "KDX02_OTP_BETA"
        const val HOTP_TITLE = "KDX02_OTP_HOTP"
        const val CARD_TITLE = "KDX02_CARD_ALPHA"
        const val CARD_NUMBER = "4242424242424242"
        const val CARD_CVV = "123"
        const val DOCUMENT_TITLE = "KDX02_DOC_ALPHA"
        const val VAULT_NAME = "KDX04E2 Real IME"
    }
}
