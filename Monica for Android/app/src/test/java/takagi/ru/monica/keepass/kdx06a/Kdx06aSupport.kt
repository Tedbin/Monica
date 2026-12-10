package takagi.ru.monica.keepass.kdx06a

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultHomeContentSession
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

internal object Kdx06aSupport {
    fun open(
        authority: ActiveVaultAccessAuthority,
        file: File,
        databaseId: Long = Kdx05aFixture.DATABASE_ID,
        revision: AtomicReference<String>? = null,
        password: String = Kdx05aFixture.PASSWORD,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx06a:${file.name}:$databaseId",
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
            revisionProbe = revision?.let { probe -> { probe.get() } },
        )
        val session = when (val opened = authority.open(
            ActiveVaultOpenRequest(
                source = source,
                credential = ActiveVaultCredential.Password(password),
            ),
        )) {
            is ActiveVaultOpenResult.Opened -> opened.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${opened.failure}")
        }
        return when (val granted = authority.requestMainLease(session, caller())) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
    }

    fun session(
        authority: ActiveVaultAccessAuthority,
        file: File,
        databaseName: String = "KDX06A fixture",
        databaseId: Long = Kdx05aFixture.DATABASE_ID,
        revision: AtomicReference<String>? = null,
        password: String = Kdx05aFixture.PASSWORD,
    ): ActiveVaultHomeContentSession {
        val lease = open(authority, file, databaseId, revision, password)
        val reader = ActiveVaultContentReader(authority)
        return success(
            ActiveVaultHomeContentSession.create(reader, lease, databaseName)
        )
    }

    fun caller(): ActiveVaultCaller =
        ActiveVaultCaller(callerId = "kdx06a-home", processName = "takagi.ru.monica")

    fun key(
        title: String,
        databaseId: Long = Kdx05aFixture.DATABASE_ID,
    ): String = requireNotNull(
        ActiveVaultContentId.of(databaseId, Kdx05aFixture.uuid(title))
    ).uiKey

    fun <T> success(result: ActiveVaultReadResult<T>): T = when (result) {
        is ActiveVaultReadResult.Success -> result.value
        is ActiveVaultReadResult.Failure -> error("Expected success, got ${result.failure}")
    }

    fun assertFailure(expected: takagi.ru.monica.keepass.ActiveVaultFailure, result: ActiveVaultReadResult<*>) {
        when (result) {
            is ActiveVaultReadResult.Success -> error("Expected $expected, got content")
            is ActiveVaultReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }
}

internal class MutableTestClock(start: Long = 1_000L) : () -> Long {
    private val now = AtomicLong(start)

    override fun invoke(): Long = now.get()

    fun advanceBy(millis: Long) {
        now.addAndGet(millis)
    }
}
