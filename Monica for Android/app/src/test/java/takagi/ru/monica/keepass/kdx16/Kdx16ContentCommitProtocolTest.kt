package takagi.ru.monica.keepass.kdx16

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.KdbxContentBinding
import takagi.ru.monica.keepass.KdbxContentCommitClassifier
import takagi.ru.monica.keepass.KdbxContentCommitDescriptor
import takagi.ru.monica.keepass.KdbxContentCommitProtocol
import takagi.ru.monica.keepass.KdbxContentKind
import takagi.ru.monica.keepass.KdbxContentOperation
import takagi.ru.monica.keepass.KdbxContentProtocolViolation
import takagi.ru.monica.keepass.KeePassProjectionState
import takagi.ru.monica.keepass.KeePassRemoteOutboxState
import takagi.ru.monica.keepass.KeePassWriteIntent
import takagi.ru.monica.keepass.WriteRecoveryDescriptor
import takagi.ru.monica.keepass.WriteRecoveryDescriptorCodec
import takagi.ru.monica.keepass.toKdbxRecoveryRecord

class Kdx16ContentCommitProtocolTest {
    @Test
    fun `generic content kinds are classified from KDBX content`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)

        val password = classify(
            session,
            Kdx16Fixture.plan(
                updatedDatabase = Kdx16Fixture.updateEntryFields(
                    base,
                    Kdx16Fixture.PASSWORD_TITLE,
                    mapOf("Password" to app.keemobile.kotpass.models.EntryValue.Plain("kdx16-new")),
                ),
                result = Kdx16Fixture.existingEntryUuid(Kdx16Fixture.PASSWORD_TITLE),
            ),
        )
        assertEquals(KdbxContentKind.PASSWORD, password.kind)
        assertEquals(KdbxContentOperation.UPDATE, password.operation)

        val otp = classify(
            session,
            Kdx16Fixture.plan(
                updatedDatabase = Kdx16Fixture.newEntry(
                    base,
                    "KDX16_OTP",
                    mapOf(
                        "MonicaItemType" to app.keemobile.kotpass.models.EntryValue.Plain("TOTP"),
                        "TOTP Seed" to app.keemobile.kotpass.models.EntryValue.Plain("JBSWY3DPEHPK3PXP"),
                    ),
                ),
                result = Kdx16Fixture.entryUuid("KDX16_OTP"),
            ),
        )
        assertEquals(KdbxContentKind.OTP, otp.kind)
        assertEquals(KdbxContentOperation.CREATE, otp.operation)

        val note = classify(
            session,
            Kdx16Fixture.plan(
                updatedDatabase = Kdx16Fixture.newEntry(
                    base,
                    "KDX16_NOTE",
                    mapOf("MonicaItemType" to app.keemobile.kotpass.models.EntryValue.Plain("NOTE")),
                ),
                result = Kdx16Fixture.entryUuid("KDX16_NOTE"),
            ),
        )
        assertEquals(KdbxContentKind.NOTE, note.kind)

        val card = classify(
            session,
            Kdx16Fixture.plan(Kdx16Fixture.cardDatabase(), Kdx16Fixture.entryUuid(Kdx16Fixture.CARD_TITLE)),
        )
        assertEquals(KdbxContentKind.CARD_WALLET, card.kind)
        assertEquals(KdbxContentOperation.CREATE, card.operation)
    }

    @Test
    fun `passkey attachment and steam carry their special bindings`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)

        val passkey = classify(
            session,
            Kdx16Fixture.plan(
                Kdx16Fixture.passkeyDatabase(),
                Kdx16Fixture.entryUuid(Kdx16Fixture.PASSKEY_TITLE),
            ),
        )
        assertEquals(KdbxContentKind.PASSKEY, passkey.kind)
        val passkeyBinding = passkey.binding as KdbxContentBinding.Passkey
        assertEquals(Kdx16Fixture.PASSKEY_CREDENTIAL_ID, passkeyBinding.credentialId)

        val attachment = classify(
            session,
            Kdx16Fixture.plan(
                Kdx16Fixture.attach(base, Kdx16Fixture.PASSWORD_TITLE),
                Unit,
            ),
        )
        assertEquals(KdbxContentKind.ATTACHMENT, attachment.kind)
        assertEquals(KdbxContentOperation.UPDATE, attachment.operation)
        val attachmentBinding = attachment.binding as KdbxContentBinding.Attachment
        assertTrue(attachmentBinding.attachmentIds.single().startsWith("v1:"))

        val steam = classify(
            session,
            Kdx16Fixture.plan(
                Kdx16Fixture.steamDatabase(),
                Kdx16Fixture.entryUuid(Kdx16Fixture.STEAM_TITLE),
            ),
        )
        assertEquals(KdbxContentKind.STEAM, steam.kind)
        val steamBinding = steam.binding as KdbxContentBinding.Steam
        assertNotNull(steamBinding.maFileAttachmentId)
    }

    @Test
    fun `delete is classified from the base revision`() {
        val base = Kdx16Fixture.baseDatabase()
        val classification = classify(
            Kdx16Fixture.session(base),
            Kdx16Fixture.plan(
                updatedDatabase = Kdx16Fixture.removeEntry(base, Kdx16Fixture.NOTE_TITLE),
                result = true,
            ),
        )
        assertEquals(KdbxContentKind.NOTE, classification.kind)
        assertEquals(KdbxContentOperation.DELETE, classification.operation)
        assertEquals(
            Kdx16Fixture.existingEntryUuid(Kdx16Fixture.NOTE_TITLE).toString(),
            classification.identity.nativeUuid,
        )
    }

    @Test
    fun `descriptor rejects room ids and malformed native identities`() {
        val roomId = runCatching {
            KdbxContentCommitDescriptor.create(
                kind = KdbxContentKind.PASSWORD,
                databaseId = Kdx16Fixture.DATABASE_ID,
                nativeUuid = "42",
            )
        }.exceptionOrNull()
        assertTrue(roomId is KdbxContentProtocolViolation)
        assertEquals("identity-native-uuid", (roomId as KdbxContentProtocolViolation).code)

        val alias = runCatching {
            KdbxContentCommitDescriptor.create(
                kind = KdbxContentKind.PASSWORD,
                databaseId = Kdx16Fixture.DATABASE_ID,
                nativeUuid = "room:42",
            )
        }.exceptionOrNull()
        assertTrue(alias is KdbxContentProtocolViolation)

        val missingAttachment = runCatching {
            KdbxContentCommitDescriptor.create(
                kind = KdbxContentKind.ATTACHMENT,
                databaseId = Kdx16Fixture.DATABASE_ID,
                nativeUuid = Kdx16Fixture.entryUuid("KDX16_ATTACHMENT").toString(),
                binding = KdbxContentBinding.Attachment(emptyList()),
            )
        }.exceptionOrNull()
        assertTrue(missingAttachment is KdbxContentProtocolViolation)
        assertEquals(
            "attachment-id-required",
            (missingAttachment as KdbxContentProtocolViolation).code,
        )
    }

    @Test
    fun `coordinate enriches plans and round trips the durable identity`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)
        val plan = Kdx16Fixture.plan(
            updatedDatabase = Kdx16Fixture.steamDatabase(),
            result = Kdx16Fixture.entryUuid(Kdx16Fixture.STEAM_TITLE),
        )

        val coordinated = KdbxContentCommitProtocol.coordinate(session, plan)
        assertNotNull(coordinated.contentCommit)
        val descriptor = requireNotNull(coordinated.contentCommit)
        assertEquals(KdbxContentKind.STEAM, descriptor.kind)
        assertEquals(KdbxContentOperation.CREATE, descriptor.operation)
        assertTrue(descriptor.projectionKey.startsWith("kdbx:${Kdx16Fixture.DATABASE_ID}:"))
        assertTrue(coordinated.recoveryDescriptor is WriteRecoveryDescriptor.ContentCommit)

        val encoded = WriteRecoveryDescriptorCodec.encode(descriptor.toRecoveryDescriptor())
        val decoded = KdbxContentCommitDescriptor.fromRecoveryDescriptor(
            WriteRecoveryDescriptorCodec.decode(encoded),
        )
        assertEquals(descriptor, decoded)
        assertEquals(descriptor.projectionKey, decoded?.projectionKey)
    }

    @Test
    fun `coordinate rejects a create plan for an existing native entry`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)
        val descriptor = KdbxContentCommitDescriptor.create(
            kind = KdbxContentKind.PASSWORD,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = Kdx16Fixture.existingEntryUuid(Kdx16Fixture.PASSWORD_TITLE).toString(),
        )
        val plan = Kdx16Fixture.plan(
            updatedDatabase = Kdx16Fixture.updateEntryFields(
                base,
                Kdx16Fixture.PASSWORD_TITLE,
                mapOf("Password" to app.keemobile.kotpass.models.EntryValue.Plain("kdx16-new")),
            ),
            result = Kdx16Fixture.existingEntryUuid(Kdx16Fixture.PASSWORD_TITLE),
        ).copy(contentCommit = descriptor)

        val violation = runCatching {
            KdbxContentCommitProtocol.coordinate(session, plan)
        }.exceptionOrNull() as? KdbxContentProtocolViolation
        assertEquals("content-already-exists", violation?.code)
    }

    @Test
    fun `coordinate rejects an identity or kind mismatch`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)
        val wrongIdentity = KdbxContentCommitDescriptor.create(
            kind = KdbxContentKind.NOTE,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = Kdx16Fixture.entryUuid("KDX16_OTHER_NOTE").toString(),
        )
        val notePlan = Kdx16Fixture.plan(
            updatedDatabase = Kdx16Fixture.newEntry(
                base,
                "KDX16_NOTE",
                mapOf("MonicaItemType" to app.keemobile.kotpass.models.EntryValue.Plain("NOTE")),
            ),
            result = Kdx16Fixture.entryUuid("KDX16_NOTE"),
        ).copy(contentCommit = wrongIdentity)

        val identityViolation = runCatching {
            KdbxContentCommitProtocol.coordinate(session, notePlan)
        }.exceptionOrNull() as? KdbxContentProtocolViolation
        assertEquals("content-identity-mismatch", identityViolation?.code)

        val wrongKind = KdbxContentCommitDescriptor.create(
            kind = KdbxContentKind.PASSWORD,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = Kdx16Fixture.entryUuid("KDX16_NOTE").toString(),
        )
        val kindViolation = runCatching {
            KdbxContentCommitProtocol.coordinate(
                session,
                notePlan.copy(contentCommit = wrongKind),
            )
        }.exceptionOrNull() as? KdbxContentProtocolViolation
        assertEquals("content-kind-mismatch", kindViolation?.code)
    }

    @Test
    fun `password with an accompanying otp keeps its declared kind`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)
        val title = "KDX16_PASSWORD_WITH_OTP"
        val uuid = Kdx16Fixture.entryUuid(title)
        val updated = Kdx16Fixture.newEntry(
            base,
            title,
            mapOf(
                "URL" to app.keemobile.kotpass.models.EntryValue.Plain("https://example.com"),
                "TOTP Seed" to app.keemobile.kotpass.models.EntryValue.Plain("JBSWY3DPEHPK3PXP"),
                "TOTP Settings" to app.keemobile.kotpass.models.EntryValue.Plain("30;6"),
            ),
            uuid = uuid,
        )
        val plan = Kdx16Fixture.plan(updated, uuid).copy(
            contentCommit = KdbxContentCommitDescriptor.create(
                kind = KdbxContentKind.PASSWORD,
                databaseId = Kdx16Fixture.DATABASE_ID,
                nativeUuid = uuid.toString(),
            ),
        )

        val coordinated = KdbxContentCommitProtocol.coordinate(session, plan)
        assertEquals(KdbxContentKind.PASSWORD, coordinated.contentCommit?.kind)
    }

    @Test
    fun `ambiguous password otp without an explicit marker accepts the declared kind`() {
        val base = Kdx16Fixture.baseDatabase()
        val session = Kdx16Fixture.session(base)
        val title = "KDX16_AMBIGUOUS_PASSWORD_OTP"
        val uuid = Kdx16Fixture.entryUuid(title)
        val updated = Kdx16Fixture.newEntry(
            base,
            title,
            mapOf(
                "Password" to app.keemobile.kotpass.models.EntryValue.Plain("kdx16-secret"),
                "TOTP Seed" to app.keemobile.kotpass.models.EntryValue.Plain("JBSWY3DPEHPK3PXP"),
                "TOTP Settings" to app.keemobile.kotpass.models.EntryValue.Plain("30;6"),
            ),
            uuid = uuid,
        )
        val plan = Kdx16Fixture.plan(updated, uuid).copy(
            contentCommit = KdbxContentCommitDescriptor.create(
                kind = KdbxContentKind.PASSWORD,
                databaseId = Kdx16Fixture.DATABASE_ID,
                nativeUuid = uuid.toString(),
            ),
        )

        val coordinated = KdbxContentCommitProtocol.coordinate(session, plan)
        assertEquals(KdbxContentKind.PASSWORD, coordinated.contentCommit?.kind)
    }

    @Test
    fun `metadata only plan is left untouched`() {
        val session = Kdx16Fixture.session(Kdx16Fixture.baseDatabase())
        val plan = Kdx16Fixture.plan(Kdx16Fixture.metadataOnlyDatabase(), Unit)

        val coordinated = KdbxContentCommitProtocol.coordinate(session, plan)
        assertSame(plan, coordinated)
        assertNull(coordinated.contentCommit)
        assertNull(coordinated.recoveryDescriptor)
    }

    @Test
    fun `persisted intent decodes the content identity after restart`() {
        val descriptor = KdbxContentCommitDescriptor.update(
            kind = KdbxContentKind.ATTACHMENT,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = Kdx16Fixture.existingEntryUuid(Kdx16Fixture.PASSWORD_TITLE).toString(),
            binding = KdbxContentBinding.Attachment(listOf("v1:kdx16-hash:kdx16-receipt.txt")),
        )
        val intent = KeePassWriteIntent(
            transactionId = "kdx16-tx",
            databaseId = Kdx16Fixture.DATABASE_ID,
            baseRevisionHash = "base",
            baseRevisionSize = 10L,
            candidateRevisionHash = "candidate",
            candidateRevisionSize = 20L,
            projectionKind = "ENTRY_COUNT",
            projectionState = KeePassProjectionState.PENDING.name,
            remoteState = KeePassRemoteOutboxState.NONE.name,
            idempotencyKey = "kdx16-idempotency",
            recoveryPayloadJson = WriteRecoveryDescriptorCodec.encode(
                descriptor.toRecoveryDescriptor(),
            ),
        )

        val record = intent.toKdbxRecoveryRecord()
        assertEquals(descriptor, record.content)
        assertEquals("kdx16-idempotency", record.idempotencyKey)
    }

    @Test
    fun `duplicate Steam special binding is rejected before encode`() {
        val base = Kdx16Fixture.steamDatabase()
        val duplicateTitle = "KDX16_STEAM_DUPLICATE"
        val duplicateUuid = Kdx16Fixture.entryUuid(duplicateTitle)
        val updated = Kdx16Fixture.newEntry(
            database = base,
            title = duplicateTitle,
            fields = mapOf(
                "Monica.Type" to app.keemobile.kotpass.models.EntryValue.Plain(
                    "steam_mafile_v1",
                ),
            ),
        ).let { database ->
            Kdx16Fixture.attach(
                database = database,
                title = duplicateTitle,
                fileName = Kdx16Fixture.STEAM_ATTACHMENT_NAME,
                bytes = "{\"fictional\":true}".toByteArray(),
            )
        }

        val violation = runCatching {
            KdbxContentCommitProtocol.coordinate(
                Kdx16Fixture.session(base),
                Kdx16Fixture.plan(updated, duplicateUuid),
            )
        }.exceptionOrNull() as? KdbxContentProtocolViolation

        assertEquals("content-already-exists", violation?.code)
    }

    @Test
    fun `duplicate encrypted Passkey credential is rejected before encode`() {
        val encryptedCredential = app.keemobile.kotpass.models.EntryValue.Encrypted(
            app.keemobile.kotpass.cryptography.EncryptedValue.fromString(
                Kdx16Fixture.PASSKEY_CREDENTIAL_ID,
            ),
        )
        val base = Kdx16Fixture.newEntry(
            database = Kdx16Fixture.baseDatabase(),
            title = Kdx16Fixture.PASSKEY_TITLE,
            fields = mapOf(
                "KPEX_PASSKEY_CREDENTIAL_ID" to encryptedCredential,
                "KPEX_PASSKEY_PRIVATE_KEY_PEM" to
                    app.keemobile.kotpass.models.EntryValue.Plain("kdx16-fictional"),
            ),
        )
        val duplicateTitle = "KDX16_PASSKEY_DUPLICATE"
        val updated = Kdx16Fixture.newEntry(
            database = base,
            title = duplicateTitle,
            fields = mapOf("KPEX_PASSKEY_CREDENTIAL_ID" to encryptedCredential),
        )

        val violation = runCatching {
            KdbxContentCommitProtocol.coordinate(
                Kdx16Fixture.session(base),
                Kdx16Fixture.plan(updated, Kdx16Fixture.entryUuid(duplicateTitle)),
            )
        }.exceptionOrNull() as? KdbxContentProtocolViolation

        assertEquals("content-already-exists", violation?.code)
    }

    private fun classify(
        session: takagi.ru.monica.keepass.KdbxLoadedSession,
        plan: takagi.ru.monica.keepass.KdbxMutationPlan<*>,
    ): takagi.ru.monica.keepass.KdbxContentClassification {
        val classification = KdbxContentCommitClassifier.classify(session, plan)
        assertNotNull(classification)
        return requireNotNull(classification)
    }
}
