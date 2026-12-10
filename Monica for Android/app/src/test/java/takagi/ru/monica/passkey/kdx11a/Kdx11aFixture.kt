package takagi.ru.monica.passkey.kdx11a

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.EntryValue
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.KeePassDxPasskeyCodec
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bLegacyStateSource
import takagi.ru.monica.passkey.ActiveVaultPasskeyCreateCommit
import takagi.ru.monica.passkey.ActiveVaultPasskeyCreatePort
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft
import takagi.ru.monica.passkey.ActiveVaultPasskeyFields
import takagi.ru.monica.passkey.ActiveVaultPasskeyReader
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteResult
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteService

/**
 * KDX-11-A fictional fixtures.
 *
 * Every RP, user and key material below is generated at test runtime. No binary
 * KDBX sample, private key or real user credential is committed.
 */
internal object Kdx11aFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID

    const val LOGIN_RP = "login.example.invalid"
    const val OTHER_RP = "other.example.invalid"
    const val CREATED_RP = "created.example.invalid"

    const val SEED_USER = "KDX11A_SEED_USER@example.invalid"
    const val SEED_USER_ID = "kdx11a-seed-user-handle"
    const val OTHER_USER = "KDX11A_OTHER_USER@example.invalid"
    const val OTHER_USER_ID = "kdx11a-other-user-handle"
    const val CREATED_USER = "KDX11A_CREATED_USER@example.invalid"
    const val CREATED_USER_ID = "kdx11a-created-user-handle"

    const val DEVICE_BOUND_REF = "monica-passkey-key-ref-v1:kdx11a-legacy-device-key"

    fun credentialId(label: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("kdx11a:$label".toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun webAuthnId(credentialId: String): String =
        takagi.ru.monica.passkey.PasskeyCredentialIdCodec.toWebAuthnId(credentialId)
            ?: credentialId

    fun newKeyMaterial(): Pair<String, String> {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(256)
        val pair = generator.generateKeyPair()
        val privateKey = Base64.getEncoder().encodeToString(pair.private.encoded)
        val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        return privateKey to publicKey
    }

    fun draft(
        label: String = "created",
        rpId: String = CREATED_RP,
        userName: String = CREATED_USER,
        userId: String = CREATED_USER_ID,
        discoverable: Boolean = true,
    ): ActiveVaultPasskeyDraft {
        val (privateKey, publicKey) = newKeyMaterial()
        return ActiveVaultPasskeyDraft(
            credentialId = credentialId(label),
            rpId = rpId,
            rpName = rpId,
            userId = userId,
            userName = userName,
            userDisplayName = userName,
            publicKeyAlgorithm = PasskeyEntry.ALGORITHM_ES256,
            publicKey = publicKey,
            privateKeyPkcs8Base64 = privateKey,
            isDiscoverable = discoverable,
            backupEligible = true,
            backupState = true,
        )
    }

    fun seedDiscoverable(): ActiveVaultPasskeyDraft = draft(
        label = "seed-discoverable",
        rpId = LOGIN_RP,
        userName = SEED_USER,
        userId = SEED_USER_ID,
        discoverable = true,
    )

    fun seedOtherRp(): ActiveVaultPasskeyDraft = draft(
        label = "seed-other-rp",
        rpId = OTHER_RP,
        userName = OTHER_USER,
        userId = OTHER_USER_ID,
        discoverable = true,
    )

    fun seedNonDiscoverable(): ActiveVaultPasskeyDraft = draft(
        label = "seed-non-discoverable",
        rpId = LOGIN_RP,
        userName = OTHER_USER,
        userId = OTHER_USER_ID,
        discoverable = false,
    )

    fun writeSeed(folder: TemporaryFolder, name: String = "kdx11a-active.kdbx"): File {
        val database = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val groupUuid = database.content.group.uuid
        var updated: KeePassDatabase = database
        listOf(seedDiscoverable(), seedOtherRp(), seedNonDiscoverable()).forEachIndexed { index, draft ->
            updated = KeePassNativeManagement.createEntry(
                database = updated,
                targetGroupUuid = groupUuid,
                fields = ActiveVaultPasskeyFields.create(draft),
                entryUuid = UUID.nameUUIDFromBytes("kdx11a:seed:$index".toByteArray()),
            )
        }
        updated = KeePassNativeManagement.createEntry(
            database = updated,
            targetGroupUuid = groupUuid,
            fields = deviceBoundFields(credentialId("seed-device-bound")),
            entryUuid = UUID.nameUUIDFromBytes("kdx11a:seed:device-bound".toByteArray()),
        )
        val encoded = Kdx05bFixture.encodeDatabase(updated)
        return File(folder.root, name).also { file -> file.writeBytes(encoded) }
    }

    fun writeDuplicateCredentialSeed(
        folder: TemporaryFolder,
        name: String = "kdx11a-duplicate.kdbx",
    ): File {
        val database = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val groupUuid = database.content.group.uuid
        val draft = seedDiscoverable()
        var updated: KeePassDatabase = KeePassNativeManagement.createEntry(
            database = database,
            targetGroupUuid = groupUuid,
            fields = ActiveVaultPasskeyFields.create(draft),
            entryUuid = UUID.nameUUIDFromBytes("kdx11a:duplicate:first".toByteArray()),
        )
        updated = KeePassNativeManagement.createEntry(
            database = updated,
            targetGroupUuid = groupUuid,
            fields = ActiveVaultPasskeyFields.create(draft),
            entryUuid = UUID.nameUUIDFromBytes("kdx11a:duplicate:second".toByteArray()),
        )
        return File(folder.root, name).also { file ->
            file.writeBytes(Kdx05bFixture.encodeDatabase(updated))
        }
    }

    fun deviceBoundFields(credentialId: String): List<Pair<String, EntryValue>> = listOf(
        "Title" to EntryValue.Plain("Legacy Device Bound [Passkey]"),
        "UserName" to EntryValue.Plain("legacy@example.invalid"),
        "Password" to EntryValue.Encrypted(EncryptedValue.fromString("")),
        "URL" to EntryValue.Plain("https://$LOGIN_RP"),
        "Notes" to EntryValue.Plain(""),
        ActiveVaultPasskeyFields.FIELD_ITEM_TYPE to
            EntryValue.Plain(ActiveVaultPasskeyFields.ITEM_TYPE_VALUE),
        ActiveVaultPasskeyFields.FIELD_MONICA_PASSKEY_CREDENTIAL_ID to
            EntryValue.Plain(credentialId),
        ActiveVaultPasskeyFields.FIELD_MONICA_PASSKEY_MODE to
            EntryValue.Plain(PasskeyEntry.MODE_KEEPASS_COMPAT),
        KeePassDxPasskeyCodec.FIELD_USERNAME to EntryValue.Plain("legacy@example.invalid"),
        KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY to
            EntryValue.Encrypted(EncryptedValue.fromString(DEVICE_BOUND_REF)),
        KeePassDxPasskeyCodec.FIELD_CREDENTIAL_ID to
            EntryValue.Encrypted(EncryptedValue.fromString(webAuthnId(credentialId))),
        KeePassDxPasskeyCodec.FIELD_USER_HANDLE to
            EntryValue.Encrypted(EncryptedValue.fromString("kdx11a-legacy-handle")),
        KeePassDxPasskeyCodec.FIELD_RELYING_PARTY to EntryValue.Plain(LOGIN_RP),
    )

    fun sha256(file: File): String = Kdx05bFixture.sha256(file)
    fun sha256(bytes: ByteArray): String = Kdx05bFixture.sha256(bytes)
}

internal class Kdx11aHarness(
    folder: TemporaryFolder,
    val file: File = Kdx11aFixture.writeSeed(folder),
    readOnly: Boolean = false,
) {
    val authority = ActiveVaultAccessAuthority(
        clock = { 1_000L },
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )
    val legacyState = Kdx05bLegacyStateSource()
    val port = Kdx11aWritePort(file)
    val service = ActiveVaultPasskeyWriteService(
        authority = authority,
        legacyStateSource = legacyState,
        createPort = port,
    )
    val reader = ActiveVaultPasskeyReader(authority)

    private var lease: ActiveVaultLease? = null

    init {
        open(readOnly = readOnly)
    }

    fun currentLease(): ActiveVaultLease =
        lease ?: error("KDX-11-A harness has no live lease")

    fun open(readOnly: Boolean = false): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = Kdx11aFixture.DATABASE_ID,
            sourceId = "kdx11a:${file.name}",
            readOnly = readOnly,
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
        )
        val opened = when (
            val result = authority.open(
                ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(Kdx11aFixture.PASSWORD),
                )
            )
        ) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }
        val granted = when (
            val result = authority.requestMainLease(opened, caller())
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${result.failure}")
        }
        lease = granted
        return granted
    }

    suspend fun create(
        draft: ActiveVaultPasskeyDraft,
        rebase: Boolean = true,
    ): ActiveVaultPasskeyWriteResult {
        val current = currentLease()
        return service.create(current, draft) { revision, entries ->
            if (!rebase) {
                null
            } else {
                when (val rebased = authority.rebaseAfterCommittedWrite(current, revision, entries)) {
                    is ActiveVaultOpenResult.Opened -> {
                        lease = when (
                            val granted = authority.requestMainLease(rebased.session, caller())
                        ) {
                            is ActiveVaultLeaseResult.Granted -> granted.lease
                            is ActiveVaultLeaseResult.Failed ->
                                error("Expected post-rebase lease, got ${granted.failure}")
                        }
                        null
                    }
                    is ActiveVaultOpenResult.Failed -> error("Rebase failed: ${rebased.failure}")
                }
            }
        }
    }

    fun caller(): ActiveVaultCaller =
        ActiveVaultCaller(callerId = "kdx11a-home", processName = "takagi.ru.monica")
}

internal sealed interface Kdx11aPortBehavior {
    data object Normal : Kdx11aPortBehavior
    data object Fail : Kdx11aPortBehavior
    data object StaleRevision : Kdx11aPortBehavior
    data object WrongCredentialId : Kdx11aPortBehavior
    data class Refuse(val failure: ActiveVaultFailure) : Kdx11aPortBehavior
}

/** Test-only KDBX passkey port using the real kotpass codec and an atomic replace. */
internal class Kdx11aWritePort(
    private val file: File,
    var behavior: Kdx11aPortBehavior = Kdx11aPortBehavior.Normal,
) : ActiveVaultPasskeyCreatePort {
    var attempts: Int = 0
        private set
    var lastCreatedUuid: String? = null
        private set

    override suspend fun createPasskey(
        lease: ActiveVaultLease,
        draft: ActiveVaultPasskeyDraft,
    ): ActiveVaultPasskeyCreateCommit {
        attempts += 1
        val currentBytes = Files.readAllBytes(file.toPath())
        if (Kdx11aFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultPasskeyCreateCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        when (val mode = behavior) {
            is Kdx11aPortBehavior.Refuse ->
                return ActiveVaultPasskeyCreateCommit.NotCommitted(mode.failure, "injected")
            Kdx11aPortBehavior.Fail ->
                throw IllegalStateException("KDX11A_INJECTED_COMMIT_FAILURE")
            Kdx11aPortBehavior.StaleRevision ->
                return ActiveVaultPasskeyCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = UUID.randomUUID().toString(),
                    sourceRevision = lease.sourceRevision,
                    entries = ActiveVaultEntryMapper.flatten(
                        Kdx05bFixture.decodeBytes(currentBytes),
                        lease.databaseId,
                    ),
                )
            Kdx11aPortBehavior.Normal,
            Kdx11aPortBehavior.WrongCredentialId -> Unit
        }

        val uuid = UUID.randomUUID()
        val database = Kdx05bFixture.decodeBytes(currentBytes)
        val fields = if (behavior == Kdx11aPortBehavior.WrongCredentialId) {
            ActiveVaultPasskeyFields.create(
                draft.copy(credentialId = Kdx11aFixture.credentialId("wrong-committed-id"))
            )
        } else {
            ActiveVaultPasskeyFields.create(draft)
        }
        val updated = KeePassNativeManagement.createEntry(
            database = database,
            targetGroupUuid = database.content.group.uuid,
            fields = fields,
            entryUuid = uuid,
        )
        val bound = ActiveVaultPasskeyFields.bindToPasswordEntry(updated, draft)
        val encoded = Kdx05bFixture.encodeDatabase(bound)
        writeAtomically(encoded)
        lastCreatedUuid = uuid.toString()
        return ActiveVaultPasskeyCreateCommit.Committed(
            databaseId = lease.databaseId,
            nativeUuid = uuid.toString(),
            sourceRevision = Kdx11aFixture.sha256(encoded),
            entries = ActiveVaultEntryMapper.flatten(
                Kdx05bFixture.decodeBytes(encoded),
                lease.databaseId,
            ),
        )
    }

    private fun writeAtomically(bytes: ByteArray) {
        val parent = file.parentFile ?: error("Fixture file has no parent directory")
        val temp = File.createTempFile("${file.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
