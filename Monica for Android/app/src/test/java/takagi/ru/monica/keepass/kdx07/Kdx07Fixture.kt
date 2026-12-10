package takagi.ru.monica.keepass.kdx07

import java.io.File
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultStartDatabase
import takagi.ru.monica.keepass.ActiveVaultStartEnvironment
import takagi.ru.monica.keepass.ActiveVaultStartSourceAccess
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

/**
 * KDX-07 fictional fixture runtime.
 *
 * Two invented KDBX files are generated through the real kotpass codec at test
 * runtime. The runtime wraps the production [ActiveVaultAccessAuthority] so
 * lock, lease and revision behaviour is not re-implemented in the test.
 */
internal class Kdx07Runtime(folder: TemporaryFolder) : ActiveVaultStartEnvironment {
    val activeFile: File = Kdx05aFixture.writeActive(folder)
    val otherFile: File = Kdx05aFixture.writeOther(folder)

    var now: Long = 1_000L

    val authority = ActiveVaultAccessAuthority(
        clock = { now },
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )

    var databases: MutableList<ActiveVaultStartDatabase> = mutableListOf(
        ActiveVaultStartDatabase(
            databaseId = ACTIVE_ID,
            name = "KDX07 active",
            readOnly = false,
            requiresKeyFile = false,
        ),
        ActiveVaultStartDatabase(
            databaseId = OTHER_ID,
            name = "KDX07 other",
            readOnly = true,
            requiresKeyFile = false,
        ),
    )

    val files: MutableMap<Long, File> = mutableMapOf(
        ACTIVE_ID to activeFile,
        OTHER_ID to otherFile,
    )

    val readOnlyIds: MutableSet<Long> = mutableSetOf(OTHER_ID)

    var lockCalls: Int = 0
        private set
    val openCalls: MutableList<Long> = mutableListOf()
    var readSurface: ActiveVaultHomeReadState = ActiveVaultHomeReadState.Inactive
        private set
    var session: ActiveVaultSession? = null
        private set
    var onOpenStarted: (() -> Unit)? = null

    override fun listDatabases(): List<ActiveVaultStartDatabase> = databases.toList()

    override fun open(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultOpenResult {
        openCalls += databaseId
        onOpenStarted?.invoke()
        val file = files[databaseId]
            ?: return ActiveVaultOpenResult.Failed(ActiveVaultFailure.SourceUnavailable)
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx07:$databaseId",
            readOnly = databaseId in readOnlyIds,
            bytesReader = { runCatching { file.readBytes() }.getOrNull() },
        )
        val result = authority.open(ActiveVaultOpenRequest(source = source, credential = credential))
        if (result is ActiveVaultOpenResult.Opened) {
            session = result.session
        }
        return result
    }

    override fun lock() {
        lockCalls += 1
        authority.lock()
        session = null
        readSurface = ActiveVaultHomeReadState.Locked(ActiveVaultFailure.Locked)
    }

    fun mainLease(): ActiveVaultLease? {
        val current = session ?: return null
        val caller = ActiveVaultCaller(callerId = "kdx07-test", processName = "takagi.ru.monica")
        return (authority.requestMainLease(current, caller) as? ActiveVaultLeaseResult.Granted)?.lease
    }

    fun setReadOnly(databaseId: Long, readOnly: Boolean) {
        if (readOnly) readOnlyIds += databaseId else readOnlyIds -= databaseId
        databases = databases.map { database ->
            if (database.databaseId == databaseId) {
                database.copy(readOnly = readOnly)
            } else {
                database
            }
        }.toMutableList()
    }

    fun setAccess(databaseId: Long, access: ActiveVaultStartSourceAccess) {
        databases = databases.map { database ->
            if (database.databaseId == databaseId) {
                database.copy(sourceAccess = access)
            } else {
                database
            }
        }.toMutableList()
    }

    companion object {
        const val ACTIVE_ID = 701L
        const val OTHER_ID = 702L
        const val PASSWORD: String = Kdx05aFixture.PASSWORD
        const val OTHER_PASSWORD: String = Kdx05aFixture.OTHER_PASSWORD
        const val ACTIVE_TITLE: String = Kdx05aFixture.PASSWORD_TITLE
    }
}
