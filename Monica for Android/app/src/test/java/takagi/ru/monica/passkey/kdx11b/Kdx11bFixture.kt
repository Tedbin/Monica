package takagi.ru.monica.passkey.kdx11b

import app.keemobile.kotpass.database.KeePassDatabase
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultLeaseKind
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft
import takagi.ru.monica.passkey.ActiveVaultPasskeyFields
import takagi.ru.monica.passkey.ActiveVaultPasskeySignContext
import takagi.ru.monica.passkey.ActiveVaultPasskeySignRequest
import takagi.ru.monica.passkey.ActiveVaultPasskeySigningService

/**
 * KDX-11-B fictional fixtures.
 *
 * Private keys, RP IDs and users are generated at test runtime. No real secret,
 * KDBX sample or key file is committed.
 */
internal object Kdx11bFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val RP_ID = "kdx11b.example.invalid"
    const val OTHER_RP_ID = "other.kdx11b.example.invalid"
    const val USER_NAME = "KDX11B_USER@example.invalid"
    const val USER_ID = "kdx11b-user-handle"
    const val SEED_LABEL = "kdx11b-seed"

    val seedDraft: ActiveVaultPasskeyDraft = draft(
        label = SEED_LABEL,
        rpId = RP_ID,
        userName = USER_NAME,
        userId = USER_ID,
    )

    val seedUuid: UUID = UUID.nameUUIDFromBytes("kdx11b:seed".toByteArray())

    val seedUiKey: String = requireNotNull(
        ActiveVaultContentId.of(DATABASE_ID, seedUuid.toString())
    ).uiKey

    fun draft(
        label: String,
        rpId: String = RP_ID,
        userName: String = USER_NAME,
        userId: String = USER_ID,
    ): ActiveVaultPasskeyDraft {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(256)
        val pair = generator.generateKeyPair()
        return ActiveVaultPasskeyDraft(
            credentialId = credentialId(label),
            rpId = rpId,
            rpName = "KDX11B $rpId",
            userId = userId,
            userName = userName,
            userDisplayName = userName,
            publicKeyAlgorithm = PasskeyEntry.ALGORITHM_ES256,
            publicKey = Base64.getEncoder().encodeToString(pair.public.encoded),
            privateKeyPkcs8Base64 = Base64.getEncoder().encodeToString(pair.private.encoded),
            isDiscoverable = true,
            isUserVerificationRequired = true,
            backupEligible = true,
            backupState = true,
        )
    }

    fun credentialId(label: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("kdx11b:$label".toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun writeSeed(folder: TemporaryFolder, name: String = "kdx11b-active.kdbx"): File {
        val database: KeePassDatabase = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val updated = KeePassNativeManagement.createEntry(
            database = database,
            targetGroupUuid = database.content.group.uuid,
            fields = ActiveVaultPasskeyFields.create(seedDraft),
            entryUuid = seedUuid,
        )
        val encoded = Kdx05bFixture.encodeDatabase(updated)
        return File(folder.root, name).also { it.writeBytes(encoded) }
    }

    fun sha256(file: File): String = Kdx05bFixture.sha256(file)
}

internal class Kdx11bMutableClock(var now: Long = 1_000L)

internal class Kdx11bHarness(
    folder: TemporaryFolder,
    val clock: Kdx11bMutableClock = Kdx11bMutableClock(),
    readOnly: Boolean = false,
    val file: File = Kdx11bFixture.writeSeed(folder),
) {
    val authority = ActiveVaultAccessAuthority(
        clock = { clock.now },
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )
    val service = ActiveVaultPasskeySigningService(authority)
    private var session: ActiveVaultSession
    private var requestCounter = 0

    init {
        session = open(readOnly = readOnly)
    }

    fun open(readOnly: Boolean = false, sourceFile: File = file): ActiveVaultSession {
        val source = ActiveVaultSource(
            databaseId = Kdx11bFixture.DATABASE_ID,
            sourceId = "kdx11b:${sourceFile.absolutePath}",
            readOnly = readOnly,
            bytesReader = { runCatching { Files.readAllBytes(sourceFile.toPath()) }.getOrNull() },
        )
        return when (
            val result = authority.open(
                ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(Kdx11bFixture.PASSWORD),
                )
            )
        ) {
            is ActiveVaultOpenResult.Opened -> result.session.also { session = it }
            is ActiveVaultOpenResult.Failed ->
                error("Expected open success, got ${result.failure}")
        }
    }

    fun begin(
        ttlMillis: Long = 60_000L,
        uiKey: String = Kdx11bFixture.seedUiKey,
    ): ActiveVaultPasskeySignContext {
        requestCounter += 1
        val lease = when (
            val result = authority.requestScopedLease(
                session = session,
                requestId = "kdx11b-request-$requestCounter",
                purpose = ActiveVaultPurpose.PASSKEY,
                caller = caller(),
                ttlMillis = ttlMillis,
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${result.failure}")
        }
        if (lease.kind != ActiveVaultLeaseKind.SCOPED_REQUEST) {
            error("KDX-11-B signing requires a request-scoped lease")
        }
        return when (val begun = service.begin(lease, uiKey)) {
            is ActiveVaultReadResult.Success -> begun.value
            is ActiveVaultReadResult.Failure -> error("Expected signing context, got ${begun.failure}")
        }
    }

    fun caller(): ActiveVaultCaller =
        ActiveVaultCaller(callerId = "kdx11b-main", processName = "takagi.ru.monica")
}

internal fun request(
    rpId: String = Kdx11bFixture.RP_ID,
    challenge: String = "kdx11b-challenge",
    origin: String = "https://${Kdx11bFixture.RP_ID}",
    requestOrigin: String? = origin,
    callingOrigin: String? = null,
    clientDataHash: ByteArray? = null,
    androidPackageName: String? = null,
    userVerification: String? = "required",
    userVerified: Boolean = true,
): ActiveVaultPasskeySignRequest = ActiveVaultPasskeySignRequest(
    rpId = rpId,
    challenge = challenge,
    origin = origin,
    requestOrigin = requestOrigin,
    callingOrigin = callingOrigin,
    clientDataHash = clientDataHash,
    androidPackageName = androidPackageName,
    userVerification = userVerification,
    userVerified = userVerified,
)
