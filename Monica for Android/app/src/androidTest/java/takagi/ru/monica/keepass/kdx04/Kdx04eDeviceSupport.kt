package takagi.ru.monica.keepass.kdx04

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.AssetManager
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.kdx04c.Kdx04cClientService

/** Registers a fictional KDX-02 KDBX as the current default internal database. */
internal class Kdx04eRegisteredVault private constructor(
    val id: Long,
    val name: String,
    val file: File,
    private val previousDefaultId: Long?,
) {
    fun restore(context: Context) {
        val dao = PasswordDatabase.getDatabase(context).localKeePassDatabaseDao()
        runBlocking {
            dao.clearDefaultDatabase()
            previousDefaultId?.let { dao.setDefaultDatabase(it) }
            dao.deleteDatabaseById(id)
        }
        file.parentFile?.deleteRecursively()
    }

    companion object {
        fun install(
            context: Context,
            assets: AssetManager,
            fixture: String,
            name: String,
        ): Kdx04eRegisteredVault {
            val directory = File(context.filesDir, "kdx04e/${UUID.randomUUID()}")
            assertTrue(directory.mkdirs())
            val file = File(directory, fixture)
            assets.open("kdx04/$fixture").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            val relativePath = file.relativeTo(context.filesDir).path
            val dao = PasswordDatabase.getDatabase(context).localKeePassDatabaseDao()
            val previousDefaultId = runBlocking { dao.getDefaultDatabase()?.id }
            val id = runBlocking {
                dao.clearDefaultDatabase()
                dao.insertDatabase(
                    LocalKeePassDatabase(
                        name = name,
                        filePath = relativePath,
                        storageLocation = KeePassStorageLocation.INTERNAL,
                        sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                        isOfflineAvailable = true,
                        isDefault = true,
                    )
                )
            }
            check(id > 0L) { "registered database row was not inserted" }
            return Kdx04eRegisteredVault(
                id = id,
                name = name,
                file = file,
                previousDefaultId = previousDefaultId,
            )
        }
    }
}

/** Small UiAutomation driver shared by the KDX-04-E-1 device tests. */
internal class Kdx04eUiDriver(
    private val instrumentation: Instrumentation,
    val automation: UiAutomation = instrumentation.uiAutomation,
) {

    fun shell(command: String): String =
        automation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader()
                .readText()
                .trim()
        }

    fun isActivityResumed(activityName: String): Boolean =
        shell("dumpsys activity activities").lineSequence()
            .filter { it.contains("mResumedActivity") || it.contains("topResumedActivity") }
            .any { it.contains(activityName) }

    fun findNode(
        timeoutMillis: Long = 15_000L,
        description: String,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            findNodeOrNull(predicate)?.let { return it }
            SystemClock.sleep(40)
        }
        error("No matching accessibility node: $description")
    }

    fun findNodeOrNull(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        for (window in automation.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            visit(root, predicate)?.let { return it }
        }
        return null
    }

    fun findNodeWithin(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? = visit(root, predicate)

    fun findEditableNodeWithin(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        visit(root, ::isEditableNode)

    /**
     * Finds a window that contains [text] and an editable field. This skips the
     * IME's own unlock fallback panel, which repeats the same title.
     */
    fun findEditableWindowContainingText(text: String): AccessibilityNodeInfo? {
        for (window in automation.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val hasText = visit(root) { node ->
                node.text?.toString()?.let { it == text || it.contains(text) } == true
            } != null
            if (hasText && visit(root, ::isEditableNode) != null) return root
        }
        return null
    }

    fun waitForEditableWindowContainingText(
        text: String,
        timeoutMillis: Long = 20_000L,
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            findEditableWindowContainingText(text)?.let { return it }
            SystemClock.sleep(50L)
        }
        error("No editable window containing '$text': ${describeWindows()}")
    }

    fun waitForEditableWindowContainingTextGone(
        text: String,
        timeoutMillis: Long = 20_000L,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (findEditableWindowContainingText(text) == null) return true
            SystemClock.sleep(50L)
        }
        return false
    }

    fun waitForText(text: String, timeoutMillis: Long = 15_000L): AccessibilityNodeInfo =
        findNode(timeoutMillis, "text=$text") { it.text?.toString()?.contains(text) == true }

    fun waitForExactText(text: String, timeoutMillis: Long = 15_000L): AccessibilityNodeInfo =
        findNode(timeoutMillis, "exactText=$text") { it.text?.toString() == text }

    fun tapExactText(text: String, timeoutMillis: Long = 15_000L) {
        tapNode(waitForExactText(text, timeoutMillis))
    }

    fun hasText(text: String): Boolean =
        findNodeOrNull { it.text?.toString()?.contains(text) == true } != null

    fun waitForTextGone(text: String, timeoutMillis: Long = 15_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            val present = findNodeOrNull { it.text?.toString()?.contains(text) == true } != null
            if (!present) return true
            SystemClock.sleep(50)
        }
        return false
    }

    fun waitForDescription(description: String, timeoutMillis: Long = 15_000L): AccessibilityNodeInfo =
        findNode(timeoutMillis, "description=$description") {
            it.contentDescription?.toString() == description
        }

    /** Returns the window that contains an editable field, if any. */
    fun findEditableWindowOrNull(): AccessibilityNodeInfo? {
        for (window in automation.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (visit(root, ::isEditableNode) != null) return root
        }
        return null
    }

    /** Waits for the unlock Activity: the only surface with an editable field. */
    fun waitForEditableWindow(timeoutMillis: Long = 40_000L): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            findEditableWindowOrNull()?.let { return it }
            SystemClock.sleep(50)
        }
        error("No editable window for the main-process unlock Activity: ${describeWindows()}")
    }

    fun waitForNoEditableWindow(timeoutMillis: Long = 20_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            val present = automation.windows.any { window ->
                val root = runCatching { window.root }.getOrNull()
                root != null && visit(root, ::isEditableNode) != null
            }
            if (!present) return true
            SystemClock.sleep(50)
        }
        return false
    }

    fun setText(node: AccessibilityNodeInfo, value: String): Boolean {
        val arguments = Bundle().apply {
            putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    /** Injects one key press without a shell round trip. */
    fun sendKey(keyCode: Int, metaState: Int = 0) {
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
        val up = KeyEvent(
            downTime,
            SystemClock.uptimeMillis(),
            KeyEvent.ACTION_UP,
            keyCode,
            0,
            metaState,
        )
        val injected = automation.injectInputEvent(down, true) &&
            automation.injectInputEvent(up, true)
        if (!injected) shell("input keyevent $keyCode")
    }

    /** Queues one key press; returns without waiting for the app to consume it. */
    fun sendKeyAsync(keyCode: Int) {
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0)
        val injected = automation.injectInputEvent(down, false) &&
            automation.injectInputEvent(up, false)
        if (!injected) shell("input keyevent $keyCode")
        // The app drops keys when they are queued faster than it recomposes.
        SystemClock.sleep(120L)
    }

    /**
     * Compose accepts ACTION_SET_TEXT without applying it on this screen, so
     * text is typed into the focused field as key events.
     *
     * Keys are queued rather than awaited: a stalled main thread makes a
     * synchronous injection take seconds per character and outlive the
     * broker's request TTL.
     */
    fun typeKeyText(value: String) {
        for (char in value) {
            val keyCode = when (char) {
                in 'a'..'z' -> KeyEvent.KEYCODE_A + (char - 'a')
                in '0'..'9' -> KeyEvent.KEYCODE_0 + (char - '0')
                '-' -> KeyEvent.KEYCODE_MINUS
                else -> error("unsupported test character: $char")
            }
            sendKeyAsync(keyCode)
        }
    }

    /**
     * Focuses the single editable field and types [value] into it. When
     * [windowText] is set, only the window containing that label is used, which
     * avoids picking up host-app fields behind the unlock Activity.
     */
    fun enterTextInEditableField(
        value: String,
        windowText: String? = null,
    ): AccessibilityNodeInfo {
        val root = if (windowText == null) {
            waitForEditableWindow()
        } else {
            waitForEditableWindowContainingText(windowText)
        }
        val field = requireNotNull(findEditableNodeWithin(root)) {
            "missing editable field"
        }
        tapNode(field)
        SystemClock.sleep(900L)
        typeKeyText(value)
        // The IME resize animation moves the surrounding layout.
        SystemClock.sleep(900L)
        val typedRoot = if (windowText == null) {
            waitForEditableWindow()
        } else {
            waitForEditableWindowContainingText(windowText)
        }
        return requireNotNull(findEditableNodeWithin(typedRoot)) {
            "editable field disappeared after typing"
        }
    }

    /** Taps a labelled button whether it is one merged node or a text child. */
    fun tapLabelledControl(label: String) {
        val clickable = findNodeOrNull { node ->
            node.text?.toString() == label && node.isClickable
        }
        val node = clickable ?: findNode(5_000L, label) { node ->
            node.text?.toString() == label
        }
        // Prefer the semantics click action so an overlapping IME window
        // cannot swallow the injected touch.
        clickNode(node)
    }

    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        var parent = runCatching { node.parent }.getOrNull()
        while (parent != null) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            parent = runCatching { parent?.parent }.getOrNull()
        }
        tapNode(node)
        return true
    }

    fun tapNode(node: AccessibilityNodeInfo) {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        assertTrue("node has no tappable bounds", bounds.width() > 0 && bounds.height() > 0)
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime,
            downTime,
            MotionEvent.ACTION_DOWN,
            bounds.exactCenterX(),
            bounds.exactCenterY(),
            0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val up = MotionEvent.obtain(
            downTime,
            SystemClock.uptimeMillis(),
            MotionEvent.ACTION_UP,
            bounds.exactCenterX(),
            bounds.exactCenterY(),
            0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        try {
            assertTrue(
                "touch was not delivered to the UI",
                automation.injectInputEvent(down, true),
            )
            SystemClock.sleep(30)
            assertTrue(
                "touch was not delivered to the UI",
                automation.injectInputEvent(up, true),
            )
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    fun tapText(text: String) {
        tapNode(waitForText(text))
    }

    fun tapTextWithin(root: AccessibilityNodeInfo, text: String) {
        val node = findNodeWithin(root) { it.text?.toString() == text }
            ?: findNodeWithin(root) { it.text?.toString()?.contains(text) == true }
        requireNotNull(node) { "Missing text in window: $text" }
        tapNode(node)
    }

    fun tapDescription(description: String) {
        tapNode(waitForDescription(description))
    }

    /** Compact hierarchy of visible text, for failure diagnostics only. */
    fun describeUi(limit: Int = 120): String {
        val lines = mutableListOf<String>()
        for (window in automation.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            lines += "window=${window.title}"
            collectDescription(root, lines, limit)
        }
        return lines.joinToString(separator = " | ")
    }

    private fun collectDescription(
        node: AccessibilityNodeInfo,
        lines: MutableList<String>,
        limit: Int,
    ) {
        if (lines.size >= limit) return
        val text = node.text?.toString()
        val description = node.contentDescription?.toString()
        val editable = node.isEditable ||
            node.className?.toString()?.contains("EditText") == true
        if (!text.isNullOrEmpty() || !description.isNullOrEmpty() || editable) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            lines += "text='${text.orEmpty()}' desc='${description.orEmpty()}' " +
                "class=${node.className} enabled=${node.isEnabled} editable=${node.isEditable} " +
                "focused=${node.isFocused} bounds=$bounds"
        }
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            collectDescription(child, lines, limit)
        }
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        if (node.className?.toString()?.contains("EditText") == true) return true
        return runCatching {
            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        }.getOrDefault(false)
    }

    private fun describeWindows(): String = runCatching {
        automation.windows.joinToString(separator = "; ") { window ->
            val root = runCatching { window.root }.getOrNull()
            "${window.title}/${window.root?.packageName ?: "?"}" +
                " nodes=${root?.let { countNodes(it) } ?: 0}"
        }
    }.getOrElse { "windows unavailable: $it" }

    private fun countNodes(node: AccessibilityNodeInfo): Int {
        var total = 1
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            total += countNodes(child)
        }
        return total
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        // refresh() can fail for freshly fetched roots; the node is still valid.
        runCatching { node.refresh() }
        if (predicate(node)) return node
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            visit(child, predicate)?.let { return it }
        }
        return null
    }

    private companion object {
        const val ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE =
            "android.view.accessibility.action.ARGUMENT_TEXT_CHARSEQUENCE"
    }
}

/** Binds the debug client that runs in the real `:ime` process. */
internal class Kdx04eClientLink(
    private val context: Context,
) {
    private val replies = LinkedBlockingQueue<Bundle>()
    private val connected = CountDownLatch(1)
    private val disconnected = CountDownLatch(1)
    private val replyHandler = Handler(Looper.getMainLooper()) { message ->
        replies.offer(message.data ?: Bundle())
        true
    }
    private val replyMessenger = Messenger(replyHandler)

    @Volatile
    private var messenger: Messenger? = null

    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            messenger = Messenger(service)
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            messenger = null
            disconnected.countDown()
        }

        override fun onBindingDied(name: ComponentName?) {
            messenger = null
        }

        override fun onNullBinding(name: ComponentName?) {
            messenger = null
        }
    }

    fun bind(): Kdx04eClientLink {
        bound = context.bindService(
            Intent(context, Kdx04cClientService::class.java),
            connection,
            Context.BIND_AUTO_CREATE,
        )
        check(bound) { "could not bind the debug :ime client service" }
        check(connected.await(15_000L, TimeUnit.MILLISECONDS)) {
            "debug :ime client did not connect"
        }
        return this
    }

    fun awaitConnected(timeoutMillis: Long): Boolean =
        connected.await(timeoutMillis, TimeUnit.MILLISECONDS)

    fun awaitDisconnected(timeoutMillis: Long): Boolean =
        disconnected.await(timeoutMillis, TimeUnit.MILLISECONDS)

    fun awaitStatus(timeoutMillis: Long = 15_000L): Bundle {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        var last: Bundle? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val status = call(Kdx04cClientService.CMD_STATUS, timeoutMillis = 2_000L)
            last = status
            if (status.getInt(KEY_CODE, -1) == CODE_OK &&
                status.getBoolean(Kdx04cClientService.KEY_CLIENT_CONNECTED) &&
                status.getBoolean(Kdx04cClientService.KEY_CLIENT_BROKER_CONNECTED)
            ) {
                return status
            }
            SystemClock.sleep(50)
        }
        error(":ime client did not connect to the reader and unlock broker: $last")
    }

    fun call(
        what: Int,
        args: Bundle = Bundle(),
        timeoutMillis: Long = 15_000L,
    ): Bundle {
        val target = messenger ?: error("client messenger is not connected")
        val message = Message.obtain(null, what).apply {
            data = args
            replyTo = replyMessenger
        }
        target.send(message)
        return requireNotNull(replies.poll(timeoutMillis, TimeUnit.MILLISECONDS)) {
            "no reply for client command $what"
        }
    }

    fun requestUnlock(
        purpose: String,
        databaseId: Long,
        extra: Bundle = Bundle(),
    ): Bundle = call(
        Kdx04cClientService.CMD_BROKER_REQUEST,
        Bundle().apply {
            putAll(extra)
            putString(KEY_PURPOSE, purpose)
            putLong(KEY_DATABASE_ID, databaseId)
        },
    )

    fun awaitBrokerCallback(
        previousCount: Int,
        timeoutMillis: Long = 20_000L,
    ): Bundle {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            val status = call(Kdx04cClientService.CMD_BROKER_CALLBACK, timeoutMillis = 2_000L)
            if (status.getInt(Kdx04cClientService.KEY_CALLBACK_COUNT) > previousCount) {
                return status
            }
            SystemClock.sleep(50)
        }
        error("no broker callback after count $previousCount")
    }

    fun brokerCallbackCount(): Int = call(
        Kdx04cClientService.CMD_BROKER_CALLBACK,
        timeoutMillis = 2_000L,
    ).getInt(Kdx04cClientService.KEY_CALLBACK_COUNT)

    fun close() {
        if (!bound) return
        bound = false
        runCatching { context.unbindService(connection) }
    }

    companion object {
        private const val KEY_CODE = takagi.ru.monica.keepass.ActiveVaultIpcProtocol.KEY_CODE
        private const val CODE_OK = takagi.ru.monica.keepass.ActiveVaultIpcProtocol.CODE_OK
        private const val KEY_PURPOSE = takagi.ru.monica.keepass.ActiveVaultIpcProtocol.KEY_PURPOSE
        private const val KEY_DATABASE_ID =
            takagi.ru.monica.keepass.ActiveVaultIpcProtocol.KEY_DATABASE_ID

        const val CALLBACK_CODE = Kdx04cClientService.KEY_CALLBACK_CODE
        const val CALLBACK_FAILURE = Kdx04cClientService.KEY_CALLBACK_FAILURE
        const val CALLBACK_GRANT =
            takagi.ru.monica.keepass.ActiveVaultIpcProtocol.KEY_GRANT_HANDLE
        const val CALLBACK_KEYS = Kdx04cClientService.KEY_CALLBACK_KEYS
    }
}
