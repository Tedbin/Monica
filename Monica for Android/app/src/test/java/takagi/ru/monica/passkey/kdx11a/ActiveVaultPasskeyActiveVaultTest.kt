package takagi.ru.monica.passkey.kdx11a

import app.keemobile.kotpass.models.EntryValue
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.data.model.PasskeyBindingCodec
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.KeePassDxPasskeyCodec
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture
import takagi.ru.monica.keepass.retryable
import takagi.ru.monica.passkey.ActiveVaultPasskeyDiscoveryCandidate
import takagi.ru.monica.passkey.ActiveVaultPasskeyFields
import takagi.ru.monica.passkey.ActiveVaultPasskeyMaterial
import takagi.ru.monica.passkey.ActiveVaultPasskeyWriteResult
import takagi.ru.monica.passkey.PasskeyPrivateKeySupport

/**
 * KDX-11-A behaviour: metadata-only discovery, creation into the active KDBX,
 * explicit material reads, read-only rejection and fail-closed lock/revision
 * handling. Signing, RP/origin/UV and request-end publication are KDX-11-B.
 */
class ActiveVaultPasskeyActiveVaultTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun discoveryReturnsOnlyMetadataForTheRequestedRelyingParty() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val lease = harness.currentLease()

        val candidates = discover(harness, lease, Kdx11aFixture.LOGIN_RP)
        assertEquals(1, candidates.size)
        val candidate = candidates.single()
        assertEquals(Kdx11aFixture.credentialId("seed-discoverable"), candidate.credentialId)
        assertEquals(Kdx11aFixture.SEED_USER, candidate.userName)
        assertTrue(candidate.isDiscoverable)
        assertFalse(
            "metadata candidate must not carry private key material",
            candidate.toString().contains("PRIVATE KEY") ||
                candidate.toString().contains("privateKey") ||
                candidate.toString().contains("userId="),
        )

        val other = discover(harness, lease, Kdx11aFixture.OTHER_RP)
        assertEquals(1, other.size)
        assertEquals(Kdx11aFixture.credentialId("seed-other-rp"), other.single().credentialId)

        assertEquals(0, discover(harness, lease, "unknown.example.invalid").size)

        // allowCredentials may select a non-discoverable credential, but still
        // only one that exists in the active KDBX.
        val nonDiscoverableId = Kdx11aFixture.credentialId("seed-non-discoverable")
        val allowed = discover(
            harness,
            lease,
            Kdx11aFixture.LOGIN_RP,
            allowedCredentialIds = setOf(
                takagi.ru.monica.passkey.PasskeyCredentialIdCodec.normalize(nonDiscoverableId)!!
            ),
        )
        assertEquals(1, allowed.size)
        assertEquals(nonDiscoverableId, allowed.single().credentialId)
    }

    @Test
    fun createWritesPasskeyToTheActiveKdbxAndReopensWithUsableKey() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val draft = Kdx11aFixture.draft()
        val before = Kdx11aFixture.sha256(harness.file)

        val result = harness.create(draft)
        val created = result as? ActiveVaultPasskeyWriteResult.Created
            ?: error("Expected Created, got $result")
        assertTrue(created.sourceRevision != before)
        assertEquals(created.sourceRevision, Kdx11aFixture.sha256(harness.file))

        val committed = Kdx05bFixture.decodeBytes(harness.file.readBytes())
            .content.group.entries
            .first { entry ->
                entry.uuid.toString().equals(created.identity.nativeUuid, ignoreCase = true)
            }
        assertEquals(ActiveVaultPasskeyFields.ITEM_TYPE_VALUE, committed.fields["MonicaItemType"]?.content)
        assertEquals(draft.userName, committed.fields["UserName"]?.content)
        assertEquals("", committed.fields["Password"]?.content)
        assertTrue(
            "private key must be stored as encrypted KDBX material",
            committed.fields[KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY] is EntryValue.Encrypted,
        )
        assertTrue(
            "portable payload must be stored as encrypted KDBX material",
            committed.fields[ActiveVaultPasskeyFields.FIELD_MONICA_PASSKEY_DATA] is EntryValue.Encrypted,
        )
        assertFalse(
            "KDBX must not contain a device-protected reference",
            committed.fields[KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY]?.content.orEmpty()
                .startsWith("monica-passkey-key-ref-v1:"),
        )

        // A fresh process-like open must read the same credential back.
        val reopened = Kdx11aHarness(folder, file = harness.file)
        val material = material(reopened, created.identity.uiKey)
        assertEquals(draft.credentialId, material.credentialId)
        assertEquals(draft.rpId, material.rpId)
        assertEquals(draft.userId, material.userId)
        assertTrue(material.privateKeyPem.contains("BEGIN PRIVATE KEY"))
        assertUsableKeyPair(material.privateKeyPem, draft.publicKey)

        val discovered = discover(reopened, reopened.currentLease(), Kdx11aFixture.CREATED_RP)
        assertEquals(1, discovered.size)
        assertEquals(draft.credentialId, discovered.single().credentialId)
    }

    @Test
    fun createWithBoundPasswordWritesBindingIntoTheSameKdbxMutation() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val targetUuid = UUID.nameUUIDFromBytes(
            "kdx05a:${Kdx05aFixture.PASSWORD_TITLE}".toByteArray()
        )
        val draft = Kdx11aFixture.draft(label = "bound-create")
            .copy(boundPasswordEntryUuid = targetUuid.toString())

        val result = harness.create(draft)
        val created = result as? ActiveVaultPasskeyWriteResult.Created
            ?: error("Expected Created, got $result")

        val entries = ActiveVaultEntryMapper.flatten(
            Kdx05bFixture.decodeBytes(harness.file.readBytes()),
            Kdx11aFixture.DATABASE_ID,
        )
        val target = entries.single { it.uuid.equals(targetUuid.toString(), ignoreCase = true) }
        assertTrue(ActiveVaultPasskeyFields.verifyBinding(target, draft))
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, target.password)
        assertEquals(Kdx05aFixture.PASSWORD_USER, target.userName)
        assertTrue(entries.any { it.uuid.equals(created.identity.nativeUuid, ignoreCase = true) })
    }

    @Test
    fun bindingPatchAddsOncePreservesFieldsAndRejectsMissingTarget() {
        val database = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val targetUuid = UUID.nameUUIDFromBytes(
            "kdx05a:${Kdx05aFixture.PASSWORD_TITLE}".toByteArray()
        )
        val draft = Kdx11aFixture.draft(label = "bind-helper")
            .copy(boundPasswordEntryUuid = targetUuid.toString())

        val updated = ActiveVaultPasskeyFields.bindToPasswordEntry(database, draft)
        val target = ActiveVaultEntryMapper.flatten(updated, Kdx11aFixture.DATABASE_ID)
            .single { it.uuid.equals(targetUuid.toString(), ignoreCase = true) }
        assertTrue(ActiveVaultPasskeyFields.verifyBinding(target, draft))
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, target.title)
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, target.password)
        assertEquals(1, bindingsOf(updated, targetUuid).size)

        val repeated = ActiveVaultPasskeyFields.bindToPasswordEntry(updated, draft)
        assertEquals(1, bindingsOf(repeated, targetUuid).size)

        var rejectedMissingTarget = false
        try {
            ActiveVaultPasskeyFields.bindToPasswordEntry(
                database,
                draft.copy(boundPasswordEntryUuid = UUID.randomUUID().toString()),
            )
        } catch (_: IllegalArgumentException) {
            rejectedMissingTarget = true
        }
        assertTrue(rejectedMissingTarget)
    }

    private fun bindingsOf(database: app.keemobile.kotpass.database.KeePassDatabase, uuid: UUID) =
        PasskeyBindingCodec.decodeList(
            ActiveVaultEntryMapper.flatten(database, Kdx11aFixture.DATABASE_ID)
                .single { it.uuid.equals(uuid.toString(), ignoreCase = true) }
                .customFields[ActiveVaultPasskeyFields.FIELD_MONICA_PASSKEY_BINDINGS]
                .orEmpty()
        )

    @Test
    fun readOnlySourceRejectsCreationBeforeThePortAndLeavesTheSourceUnchanged() = runBlocking {
        val harness = Kdx11aHarness(folder, readOnly = true)
        val before = Kdx11aFixture.sha256(harness.file)

        val result = harness.create(Kdx11aFixture.draft())

        assertRejected(result, ActiveVaultWriteIdentityFailure.ReadOnly)
        assertEquals(0, harness.port.attempts)
        assertEquals(before, Kdx11aFixture.sha256(harness.file))
    }

    @Test
    fun lockAfterLeaseFailsClosedForDiscoveryAndMaterialReads() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val lease = harness.currentLease()
        val candidate = discover(harness, lease, Kdx11aFixture.LOGIN_RP).single()

        harness.authority.lock()

        assertFailure(
            harness.reader.discover(lease, Kdx11aFixture.LOGIN_RP, emptySet()),
            ActiveVaultFailure.Locked,
        )
        assertFailure(
            harness.reader.material(lease, candidate.uiKey),
            ActiveVaultFailure.Locked,
        )
    }

    @Test
    fun externalRevisionChangeFailsClosed() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val lease = harness.currentLease()
        val candidate = discover(harness, lease, Kdx11aFixture.LOGIN_RP).single()

        harness.file.appendBytes(byteArrayOf(0))

        assertFailure(
            harness.reader.discover(lease, Kdx11aFixture.LOGIN_RP, emptySet()),
            ActiveVaultFailure.SourceChanged,
        )
        assertFailure(
            harness.reader.material(lease, candidate.uiKey),
            ActiveVaultFailure.SourceChanged,
        )
    }

    @Test
    fun deviceBoundLegacyCredentialIsIsolatedAndNotReadable() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val lease = harness.currentLease()

        val discovered = discover(harness, lease, Kdx11aFixture.LOGIN_RP)
        assertFalse(
            "device-bound credential must not be discoverable",
            discovered.any { it.credentialId == Kdx11aFixture.credentialId("seed-device-bound") },
        )

        val deviceBoundKey = ActiveVaultContentId.of(
            Kdx11aFixture.DATABASE_ID,
            UUID.nameUUIDFromBytes("kdx11a:seed:device-bound".toByteArray()).toString(),
        )!!.uiKey
        assertFailure(
            harness.reader.material(lease, deviceBoundKey),
            ActiveVaultFailure.EntryNotFound,
        )
    }

    @Test
    fun duplicateCredentialIdsFailClosed() = runBlocking {
        val harness = Kdx11aHarness(
            folder,
            file = Kdx11aFixture.writeDuplicateCredentialSeed(folder),
        )

        assertFailure(
            harness.reader.discover(
                harness.currentLease(),
                Kdx11aFixture.LOGIN_RP,
                emptySet(),
            ),
            ActiveVaultFailure.CorruptedSource,
        )
    }

    @Test
    fun unverifiedOrStaleCommitNeverPublishesAnIdentity() = runBlocking {
        val stale = Kdx11aHarness(folder)
        stale.port.behavior = Kdx11aPortBehavior.StaleRevision
        assertRejected(
            stale.create(Kdx11aFixture.draft(label = "stale")),
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )

        val wrongFields = Kdx11aHarness(folder)
        wrongFields.port.behavior = Kdx11aPortBehavior.WrongCredentialId
        assertRejected(
            wrongFields.create(Kdx11aFixture.draft(label = "wrong-fields")),
            ActiveVaultWriteIdentityFailure.VerificationFailed,
        )

        val failing = Kdx11aHarness(folder)
        failing.port.behavior = Kdx11aPortBehavior.Fail
        assertRejected(
            failing.create(Kdx11aFixture.draft(label = "failure")),
            ActiveVaultWriteIdentityFailure.WriteFailed,
        )

        val refused = Kdx11aHarness(folder)
        refused.port.behavior = Kdx11aPortBehavior.Refuse(ActiveVaultFailure.ReadOnly)
        assertRejected(
            refused.create(Kdx11aFixture.draft(label = "refused")),
            ActiveVaultWriteIdentityFailure.ReadOnly,
        )
    }

    @Test
    fun invalidDraftIsRejectedBeforeThePort() = runBlocking {
        val harness = Kdx11aHarness(folder)
        val before = Kdx11aFixture.sha256(harness.file)

        assertRejected(
            harness.create(Kdx11aFixture.draft().copy(rpId = " ")),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )
        assertRejected(
            harness.create(Kdx11aFixture.draft().copy(privateKeyPkcs8Base64 = "not-a-key")),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )
        assertEquals(0, harness.port.attempts)
        assertEquals(before, Kdx11aFixture.sha256(harness.file))
    }

    @Test
    fun activeVaultPasskeySourcesHaveNoRoomStatisticsOrSigningBypass() {
        val pure = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskey.kt"
        ).readText()
        listOf(
            "PasswordDatabase",
            "passkeyDao",
            "PasskeyRepository",
            "SecurityManager",
            "updateUsage",
            "updateSignCount",
            "logAudit",
            "PasskeyPrivateKeyStore.resolve",
            "PasskeyPrivateKeyStore.exportPem",
            "PasskeyPrivateKeyStore.protect",
            "getProtectedString",
            "putProtectedString",
            "Signature.getInstance",
            "android.util.Log",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultPasskey.kt must not reference $forbidden",
                pure.contains(forbidden),
            )
        }

        val bridge = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeyBridge.kt"
        ).readText()
        listOf(
            "passkeyDao",
            "PasskeyRepository",
            "updateUsage",
            "updateSignCount",
            "logAudit",
            "PasskeyPrivateKeyStore",
            "Signature.getInstance",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultPasskeyBridge.kt must not reference $forbidden",
                bridge.contains(forbidden),
            )
        }

        val auth = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/PasskeyAuthActivity.kt"
        ).readText()
        assertTrue(auth.contains("EXTRA_ACTIVE_VAULT_UI_KEY"))
        assertTrue(auth.contains("ActiveVaultPasskeyBridge.beginSigning"))
        assertTrue(auth.contains("ActiveVaultPasskeyBridge.publish"))
        assertFalse(auth.contains("Active vault passkey signing is not enabled yet"))

        val provider = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/MonicaCredentialProviderService.kt"
        ).readText()
        assertTrue(provider.contains("ActiveVaultPasskeyBridge.isActiveVaultConfigured"))

        val create = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt"
        ).readText()
        assertTrue(create.contains("ActiveVaultPasskeyBridge.create"))
        assertTrue(create.contains("privateKeyPkcs8Base64 = privateKeyB64"))
    }

    private suspend fun discover(
        harness: Kdx11aHarness,
        lease: takagi.ru.monica.keepass.ActiveVaultLease = harness.currentLease(),
        rpId: String,
        allowedCredentialIds: Set<String> = emptySet(),
    ): List<ActiveVaultPasskeyDiscoveryCandidate> =
        when (val result = harness.reader.discover(lease, rpId, allowedCredentialIds)) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> error("Expected candidates, got ${result.failure}")
        }

    private fun material(
        harness: Kdx11aHarness,
        uiKey: String,
    ): ActiveVaultPasskeyMaterial =
        when (val result = harness.reader.material(harness.currentLease(), uiKey)) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> error("Expected material, got ${result.failure}")
        }

    private fun assertUsableKeyPair(privateKeyPem: String, publicKeyBase64: String) {
        val decoded = requireNotNull(
            PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(privateKeyPem)
        )
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64))
        )
        val message = "kdx11a-read-back-message".toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(decoded.privateKey)
            update(message)
        }.sign()
        Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(message)
        }.also { verifier ->
            assertTrue("reopened private key did not verify", verifier.verify(signature))
        }
    }

    private fun assertRejected(
        result: ActiveVaultPasskeyWriteResult,
        expected: ActiveVaultWriteIdentityFailure,
    ) {
        val rejected = result as? ActiveVaultPasskeyWriteResult.Rejected
            ?: error("Expected Rejected($expected), got $result")
        assertEquals(expected, rejected.failure)
        assertEquals(expected.retryable, rejected.retryable)
    }

    private fun assertFailure(
        result: ActiveVaultReadResult<*>,
        expected: ActiveVaultFailure,
    ) {
        val failure = result as? ActiveVaultReadResult.Failure
            ?: error("Expected Failure($expected), got $result")
        assertEquals(expected, failure.failure)
    }

    private fun projectFile(path: String): File {
        val moduleRoot = File(System.getProperty("user.dir"))
        val direct = File(moduleRoot, path)
        if (direct.isFile) return direct
        return File(moduleRoot.parentFile, path)
    }
}
