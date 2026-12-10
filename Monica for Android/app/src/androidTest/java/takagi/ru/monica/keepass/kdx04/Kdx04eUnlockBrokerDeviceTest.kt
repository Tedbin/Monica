package takagi.ru.monica.keepass.kdx04

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.kdx04c.Kdx04cClientService
import takagi.ru.monica.security.SecondarySessionManager
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.utils.AppLocaleStringResolver

/**
 * KDX-04-E-1 device coverage for the production unlock broker mechanism.
 *
 * The instrumentation runs in the main process (the vault owner). The debug
 * [Kdx04cClientService] runs in the real `:ime` process and is used only to
 * exercise the Binder handshake; the real PASSWORDS panel is covered by
 * [Kdx04eRealImePasswordDeviceTest].
 */
@RunWith(AndroidJUnit4::class)
class Kdx04eUnlockBrokerDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private val strings = AppLocaleStringResolver(targetContext)
    private val automation: UiAutomation = instrumentation.getUiAutomation(
        UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    )
    private lateinit var driver: Kdx04eUiDriver
    private lateinit var vault: Kdx04eRegisteredVault
    private val links = mutableListOf<Kdx04eClientLink>()
    private var oldFlags = 0

    @Before
    fun setUp() {
        assertTrue("runtime was not initialized", ActiveVaultRuntime.isInitialized)
        assertTrue(
            "instrumentation is not running in the vault owner process",
            ActiveVaultRuntime.isVaultOwnerProcess,
        )
        assertTrue("lifecycle wiring is not ready", ActiveVaultRuntime.lifecycleReady)
        ActiveVaultRuntime.lock()
        SessionManager.markLocked()
        SecondarySessionManager.markLocked()

        driver = Kdx04eUiDriver(instrumentation, automation)
        driver.shell("input keyevent KEYCODE_HOME")
        driver.waitForNoEditableWindow(5_000L)
        oldFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        vault = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = context.assets,
            fixture = "password.kdbx",
            name = VAULT_NAME,
        )
    }

    @After
    fun tearDown() {
        links.forEach { link ->
            runCatching { link.call(Kdx04cClientService.CMD_BROKER_RESET) }
            link.close()
        }
        links.clear()
        runCatching { driver.shell("input keyevent KEYCODE_BACK") }
        runCatching { driver.waitForNoEditableWindow(3_000L) }
        runCatching { automation.serviceInfo = automation.serviceInfo.apply { flags = oldFlags } }
        ActiveVaultRuntime.lock()
        SessionManager.markLocked()
        SecondarySessionManager.markLocked()
        vault.restore(targetContext)
    }

    @Test
    fun wrongPurposeAndUnknownDatabaseAreRejectedBeforeUserPresence() {
        val link = newLink()

        val wrongPurpose = link.requestUnlock(ActiveVaultPurpose.AUTOFILL.name, vault.id)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_WRONG_PURPOSE,
            code(wrongPurpose),
        )
        assertEquals(0, link.brokerCallbackCount())

        val zeroId = link.requestUnlock(ActiveVaultPurpose.IME.name, 0L)
        assertEquals(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST, code(zeroId))

        val unknownId = link.requestUnlock(ActiveVaultPurpose.IME.name, Long.MAX_VALUE)
        assertEquals(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST, code(unknownId))
        assertEquals(0, link.brokerCallbackCount())
        assertTrue(
            "rejected requests must not launch the unlock Activity",
            driver.waitForNoEditableWindow(2_000L),
        )
    }

    @Test
    fun forgedIdentityIsIgnoredAndTheGrantBindsToTheRealImeProcess() {
        val link = newLink()
        val forged = Bundle().apply {
            putInt("clientPid", 1)
            putInt("clientUid", 1)
            putString(ActiveVaultIpcProtocol.KEY_REQUEST_ID, "forged-request")
            putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, "forged-grant")
        }
        val accepted = link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id, forged)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(accepted))
        val serverRequestId =
            requireNotNull(accepted.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID))
        assertNotEquals("forged-request", serverRequestId)
        assertEquals(vault.id, accepted.getLong(ActiveVaultIpcProtocol.KEY_DATABASE_ID))
        assertEquals(
            VAULT_NAME,
            accepted.getString(ActiveVaultIpcProtocol.KEY_DATABASE_NAME),
        )

        val duplicate = link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id, forged)
        assertEquals(ActiveVaultIpcProtocol.CODE_TOO_MANY_REQUESTS, code(duplicate))

        enterPasswordAndSubmit(PASSWORD)
        val callback = link.awaitBrokerCallback(previousCount = 0)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            callback.getInt(Kdx04eClientLink.CALLBACK_CODE),
        )
        val callbackKeys = callback.getStringArrayList(Kdx04eClientLink.CALLBACK_KEYS)
            .orEmpty()
        assertFalse(callbackKeys.contains(ActiveVaultIpcProtocol.KEY_PASSWORD))
        assertFalse(callbackKeys.contains(ActiveVaultIpcProtocol.KEY_ENTRIES))
        assertFalse(callbackKeys.contains(ActiveVaultIpcProtocol.KEY_ENTRY))
        val grant = requireNotNull(callback.getString(Kdx04eClientLink.CALLBACK_GRANT))

        val lease = requestLease(link, grant)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(lease))
        val leaseId = requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        assertTrue(
            "the grant was not bound to the real :ime pid",
            link.awaitStatus().getInt(Kdx04cClientService.KEY_CLIENT_PID) !=
                Process.myPid(),
        )

        val listed = link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(listed))
        val entries = entriesOf(listed)
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            entries.map { it.getString(ActiveVaultIpcProtocol.KEY_TITLE) },
        )
        assertNull(
            "metadata list must not expose passwords",
            entries.first().getString(ActiveVaultIpcProtocol.KEY_PASSWORD),
        )

        val alpha = requireNotNull(
            entries.firstOrNull {
                it.getString(ActiveVaultIpcProtocol.KEY_TITLE) == "KDX02_ACTIVE_ALPHA"
            },
        )
        val detail = link.call(
            Kdx04cClientService.CMD_DETAIL,
            leaseArgs(leaseId).apply {
                putString(
                    ActiveVaultIpcProtocol.KEY_ENTRY_UUID,
                    alpha.getString(ActiveVaultIpcProtocol.KEY_UUID),
                )
            },
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(detail))
        assertEquals(
            "kdx02-entry-secret-alpha",
            requireNotNull(detail.getBundle(ActiveVaultIpcProtocol.KEY_ENTRY))
                .getString(ActiveVaultIpcProtocol.KEY_PASSWORD),
        )

        val replay = requestLease(link, grant)
        assertEquals(ActiveVaultIpcProtocol.CODE_GRANT_INVALID, code(replay))
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_COMPLETE, leaseArgs(leaseId))),
        )
        assertTrue(driver.waitForNoEditableWindow(10_000L))
    }

    @Test
    fun cancelBeforeVerificationDeliversOneCancelledCallbackAndFreesTheCallerSlot() {
        val link = newLink()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        cancelUnlockActivity()
        val first = link.awaitBrokerCallback(previousCount = 0)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_UNLOCK_CANCELLED,
            first.getInt(Kdx04eClientLink.CALLBACK_CODE),
        )
        assertEquals(
            "UnlockCancelled",
            first.getString(Kdx04eClientLink.CALLBACK_FAILURE),
        )
        assertEquals(1, first.getInt(Kdx04cClientService.KEY_CALLBACK_COUNT))
        assertNull(first.getString(Kdx04eClientLink.CALLBACK_GRANT))
        assertTrue(driver.waitForNoEditableWindow(10_000L))

        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        cancelUnlockActivity()
        val second = link.awaitBrokerCallback(previousCount = 1)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_UNLOCK_CANCELLED,
            second.getInt(Kdx04eClientLink.CALLBACK_CODE),
        )
        assertEquals(2, second.getInt(Kdx04cClientService.KEY_CALLBACK_COUNT))
    }

    @Test
    fun wrongMasterPasswordMintsNoGrantAndARetryCanStillUnlock() {
        val link = newLink()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        enterPasswordAndExpectError(WRONG_PASSWORD)
        driver.waitForText(strings.get(R.string.ime_unlock_error), 20_000L)
        assertEquals(
            "a failed verification must not deliver a grant",
            0,
            link.brokerCallbackCount(),
        )

        clearFocusedField(WRONG_PASSWORD.length)
        enterPasswordAndSubmit(PASSWORD)
        val callback = link.awaitBrokerCallback(previousCount = 0)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            callback.getInt(Kdx04eClientLink.CALLBACK_CODE),
        )
        val grant = requireNotNull(callback.getString(Kdx04eClientLink.CALLBACK_GRANT))
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(requestLease(link, grant)),
        )
        assertTrue(driver.waitForNoEditableWindow(10_000L))
    }

    @Test
    fun callerDeathWhilePendingCannotCompleteAndANewImeProcessCanRequestAgain() {
        val link = newLink()
        val firstPid = link.awaitStatus().getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        driver.waitForEditableWindow()

        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_DIE)),
        )
        assertTrue(":ime death was not observed", link.awaitDisconnected(15_000L))
        link.close()
        links.remove(link)

        driver.shell("input keyevent KEYCODE_BACK")
        assertTrue(driver.waitForNoEditableWindow(10_000L))
        assertFalse(
            "a dead caller must not leave an authorization",
            ActiveVaultRuntime.hasActiveSession(),
        )

        val restarted = newLink()
        val restartedPid = restarted.awaitStatus().getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNotEquals(firstPid, restartedPid)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(restarted.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        cancelUnlockActivity()
        val callback = restarted.awaitBrokerCallback(previousCount = 0)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_UNLOCK_CANCELLED,
            callback.getInt(Kdx04eClientLink.CALLBACK_CODE),
        )
    }

    @Test
    fun legacySessionManagersNeverMintGrantsOrAuthorizeTheImeReader() {
        SessionManager.markUnlocked()
        SecondarySessionManager.markUnlocked()
        assertTrue(SessionManager.isUnlocked.value)
        assertTrue(SecondarySessionManager.isUnlocked.value)
        assertFalse(
            "legacy session flags must not create a vault authorization",
            ActiveVaultRuntime.hasActiveSession(),
        )

        val link = newLink()
        val clientPid = link.awaitStatus().getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNull(
            "legacy session flags must not mint a grant",
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val lease = link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(
                    ActiveVaultIpcProtocol.KEY_GRANT_HANDLE,
                    "legacy-session-token",
                )
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_GRANT_INVALID, code(lease))
        assertNull(
            "the reader must not fall back to Room or session state",
            lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID),
        )
    }

    @Test
    fun grantedLeaseExpiresAndLateReadsFailClosed() {
        val link = newLink()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)),
        )
        enterPasswordAndSubmit(PASSWORD)
        val callback = link.awaitBrokerCallback(previousCount = 0)
        val grant = requireNotNull(callback.getString(Kdx04eClientLink.CALLBACK_GRANT))
        val lease = requestLease(link, grant)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(lease))
        val leaseId = requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        val expiresIn = lease.getLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS)
        assertTrue("unexpected lease lifetime: $expiresIn", expiresIn in 30_000L..61_000L)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(driver.waitForNoEditableWindow(10_000L))

        Thread.sleep(expiresIn + 2_000L)
        val late = link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))
        assertEquals(ActiveVaultIpcProtocol.CODE_EXPIRED, code(late))
        val secondLate = link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))
        assertEquals(ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE, code(secondLate))
    }

    private fun newLink(): Kdx04eClientLink {
        val link = Kdx04eClientLink(targetContext).bind()
        link.awaitStatus()
        links += link
        return link
    }

    private fun requestLease(link: Kdx04eClientLink, grant: String): Bundle =
        link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )

    private fun leaseArgs(leaseId: String): Bundle =
        Bundle().apply { putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId) }

    private fun enterPasswordAndSubmit(password: String) {
        val field = enterPassword(password)
        val deadline = SystemClock.uptimeMillis() + 20_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.findEditableWindowOrNull() == null) return
            if (driver.hasText(strings.get(R.string.ime_unlock_error))) break
            SystemClock.sleep(100L)
        }
        throw AssertionError(
            "unlock did not close; passwordError=${driver.hasText(strings.get(R.string.ime_unlock_error))}" +
                " fieldText='${field.text}' focused=${field.isFocused}" +
                " submitEnabled=${driver.findNodeOrNull { it.text?.toString() == strings.get(R.string.unlock) }?.isEnabled}" +
                " unlockVisible=${driver.hasText(strings.get(R.string.unlock))}" +
                " ui=${driver.describeUi()}",
        )
    }

    private fun enterPasswordAndExpectError(password: String) {
        enterPassword(password)
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (driver.hasText(strings.get(R.string.ime_unlock_error))) return
            if (driver.findEditableWindowOrNull() == null) {
                throw AssertionError("unlock closed without an error for a wrong password")
            }
            SystemClock.sleep(100L)
        }
        throw AssertionError("no unlock error for a wrong password; ui=${driver.describeUi()}")
    }

    private fun enterPassword(password: String): android.view.accessibility.AccessibilityNodeInfo {
        val field = driver.enterTextInEditableField(password)
        assertEquals(
            "typed password length mismatch: '${field.text}'",
            password.length,
            field.text?.length,
        )
        driver.tapLabelledControl(strings.get(R.string.unlock))
        return field
    }

    private fun clearFocusedField(expectedChars: Int) {
        val root = driver.waitForEditableWindow()
        val field = requireNotNull(driver.findEditableNodeWithin(root)) {
            "missing password field to clear"
        }
        driver.tapNode(field)
        SystemClock.sleep(600L)
        // Select-all + delete instead of one key per character; re-reading the
        // accessibility tree between keys outlives the broker's 60s TTL.
        driver.sendKey(android.view.KeyEvent.KEYCODE_A, android.view.KeyEvent.META_CTRL_ON)
        SystemClock.sleep(200L)
        driver.sendKey(android.view.KeyEvent.KEYCODE_DEL)
        SystemClock.sleep(300L)
        val clearedRoot = driver.waitForEditableWindow()
        val cleared = requireNotNull(driver.findEditableNodeWithin(clearedRoot)) {
            "password field disappeared while clearing"
        }
        if (cleared.text.isNullOrEmpty()) return
        repeat(expectedChars + 8) {
            driver.sendKey(android.view.KeyEvent.KEYCODE_DEL)
        }
        val finalRoot = driver.waitForEditableWindow()
        val final = requireNotNull(driver.findEditableNodeWithin(finalRoot)) {
            "password field disappeared while clearing"
        }
        if (!final.text.isNullOrEmpty()) {
            throw AssertionError("could not clear the password field")
        }
    }

    private fun cancelUnlockActivity() {
        driver.waitForEditableWindow()
        driver.tapLabelledControl(strings.get(R.string.cancel))
    }

    private fun code(bundle: Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun entriesOf(bundle: Bundle): List<Bundle> {
        @Suppress("DEPRECATION")
        return bundle.getParcelableArrayList<Bundle>(ActiveVaultIpcProtocol.KEY_ENTRIES)
            .orEmpty()
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val WRONG_PASSWORD = "wrongpass"
        const val VAULT_NAME = "KDX04E Broker"
    }
}
