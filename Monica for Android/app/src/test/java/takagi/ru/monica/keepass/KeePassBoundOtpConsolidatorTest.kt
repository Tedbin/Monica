package takagi.ru.monica.keepass

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.*
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.repository.PasswordRepository
import takagi.ru.monica.repository.SecureItemRepository
import takagi.ru.monica.util.TotpDataResolver
import java.lang.reflect.Proxy

/** Runs the real repositories and consolidation algorithm; only the DAO and file writer are substituted. */
class KeePassBoundOtpConsolidatorTest {
    private val otp = TotpData(secret = "JBSWY3DPEHPK3PXP", boundPasswordId = 8)
    private val password = PasswordEntry(id = 8, title = "Login", username = "alice", password = "password",
        website = "https://example.com", keepassDatabaseId = 1, keepassEntryUuid = "login")
    private val source = SecureItem(id = 3, itemType = ItemType.TOTP, title = "Legacy OTP",
        itemData = Json.encodeToString(TotpData.serializer(), otp), keepassDatabaseId = 1, keepassEntryUuid = "source")

    private class Store(password: PasswordEntry, source: SecureItem) {
        val passwords = mutableMapOf(password.id to password)
        val items = mutableMapOf(source.id to source)
        val events = mutableListOf<String>()
        val passwordRepository = PasswordRepository(dao(PasswordEntryDao::class.java) { name, args ->
            when (name) {
                "getActiveEntries" -> flowOf(passwords.values.toList())
                "getActiveAuthenticatorEntries" -> flowOf(passwords.values.toList())
                "getPasswordEntryById" -> passwords[args[0] as Long]
                "updatePasswordEntry" -> { val entry = args[0] as PasswordEntry; passwords[entry.id] = entry; events += "room-target"; Unit }
                else -> error("Unexpected password DAO call $name")
            }
        })
        val itemRepository = SecureItemRepository(dao(SecureItemDao::class.java) { name, args ->
            when (name) {
                "getItemsByType" -> flowOf(items.values.filter { !it.isDeleted })
                "getItemById" -> items[args[0] as Long]
                "deleteItem" -> { items.remove((args[0] as SecureItem).id); events += "room-delete-source"; Unit }
                "updateItem" -> { val item = args[0] as SecureItem; items[item.id] = item; events += "room-unlink-source"; Unit }
                else -> error("Unexpected item DAO call $name")
            }
        })
        companion object {
            @Suppress("UNCHECKED_CAST")
            private fun <T> dao(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
                Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args -> call(method.name, args ?: emptyArray()) } as T
        }
    }

    private fun engine(store: Store, extra: Boolean = false, nativeOtp: TotpData? = null,
                       finish: (suspend (ConsolidationCandidate, SecureItem, Boolean) -> Boolean)? = null,
                       write: suspend (ConsolidationCandidate, TotpData, SecureItem, Boolean) -> Boolean): KeePassBoundOtpConsolidator =
        KeePassBoundOtpConsolidator(store.passwordRepository, store.itemRepository, null,
            inspectNative = { _, uuid -> NativeOtpInspection(uuid, uuid == "source" && extra, if (uuid == "login") nativeOtp else otp) },
            consolidateNative = write, finishNativeSource = finish)

    @Test fun pureSameDatabaseSourceIsRemovedOnlyAfterDurableNativeSuccess() = runBlocking {
        val store = Store(password, source)
        val engine = engine(store) { _, data, _, remove ->
            assertEquals(otp.secret, data.secret)
            assertTrue(remove)
            assertTrue(store.items.containsKey(source.id))
            assertTrue(store.passwords.getValue(password.id).authenticatorKey.isBlank())
            store.events += "native-commit"
            true
        }
        val plan = engine.planConsolidation(1)
        assertEquals(ConsolidationConflictStatus.TARGET_EMPTY, plan.candidates.single().conflictStatus)
        assertTrue(engine.applyCandidate(plan.candidates.single()).getOrThrow().sourceRemoved)
        assertEquals(listOf("native-commit", "room-target", "room-delete-source"), store.events)
        assertTrue(store.items.isEmpty())
        assertEquals(otp.secret, TotpDataResolver.fromAuthenticatorKey(store.passwords.getValue(8).authenticatorKey)!!.secret)
        assertTrue(engine.planConsolidation().candidates.isEmpty())
    }

    @Test fun failedNativeWritePreservesBothRoomRows() = runBlocking {
        val store = Store(password, source)
        val engine = engine(store) { _, _, _, _ -> error("write rejected") }
        val result = engine.applyCandidate(engine.planConsolidation().candidates.single())
        assertTrue(result.isFailure)
        assertEquals(password, store.passwords[8])
        assertEquals(source, store.items[3])
        assertTrue(store.events.isEmpty())
    }

    @Test fun nativeAttachmentsOrUnknownFieldsPreventSourceDeletionAndKeepOtp() = runBlocking {
        val store = Store(password, source.copy(notes = "Recovery information"))
        val engine = engine(store, extra = true) { _, _, unlinked, remove ->
            assertFalse(remove)
            assertEquals("Recovery information", unlinked.notes)
            false
        }
        val outcome = engine.applyCandidate(engine.planConsolidation().candidates.single()).getOrThrow()
        assertTrue(outcome.sourceRetained)
        val retained = store.items.getValue(3)
        val data = Json.decodeFromString(TotpData.serializer(), retained.itemData)
        assertNull(data.boundPasswordId)
        assertEquals(otp.secret, data.secret)
        assertEquals(source.keepassEntryUuid, retained.keepassEntryUuid)
    }

    @Test fun conflictCanKeepNativeTargetOtpEvenWhenRoomTargetIsStale() = runBlocking {
        val targetOtp = otp.copy(secret = "GEZDGNBVGY3TQOJQ")
        val store = Store(password, source)
        val engine = engine(store, nativeOtp = targetOtp) { _, chosen, _, _ ->
            assertEquals(targetOtp.secret, chosen.secret)
            false
        }
        val candidate = engine.planConsolidation().candidates.single()
        assertEquals(ConsolidationConflictStatus.CONFLICT, candidate.conflictStatus)
        engine.applyCandidate(candidate, useSourceOtp = false, removeSourceIfPure = false).getOrThrow()
        assertEquals(targetOtp.secret, TotpDataResolver.fromAuthenticatorKey(store.passwords.getValue(8).authenticatorKey)!!.secret)
        assertEquals(otp.secret, Json.decodeFromString(TotpData.serializer(), store.items.getValue(3).itemData).secret)
    }

    @Test fun nativeLoginProjectionAndNonKeePassTargetAreNotMigrationCandidates() = runBlocking {
        val store = Store(password, source.copy(keepassEntryUuid = "LOGIN"))
        val engine = engine(store) { _, _, _, _ -> error("must not write") }
        assertTrue(engine.planConsolidation().candidates.isEmpty())
        store.passwords[8] = password.copy(keepassDatabaseId = null)
        assertTrue(engine.planConsolidation().candidates.isEmpty())
    }

    @Test fun perDatabaseScanUsesLegacySourceDatabaseForCrossDatabaseCandidates() = runBlocking {
        val store = Store(password, source.copy(keepassDatabaseId = 2))
        val engine = engine(store) { _, _, _, _ -> error("preview must not write") }
        assertEquals(listOf(source.id), engine.planConsolidation(2).candidates.map { it.sourceItem.id })
        assertTrue(engine.planConsolidation(1).candidates.isEmpty())
        assertEquals(listOf(source.id), engine.planConsolidation().candidates.map { it.sourceItem.id })
        assertTrue(store.events.isEmpty())
    }

    @Test fun crossDatabaseCopyCommitsTargetBeforeUnlinkingAndKeepsSource() = runBlocking {
        val store = Store(password, source.copy(keepassDatabaseId = 2))
        val engine = engine(store, finish = { _, _, remove ->
            assertFalse(remove)
            assertTrue(store.passwords.getValue(8).authenticatorKey.isNotBlank())
            store.events += "native-source-unlink"
            false
        }) { candidate, _, _, remove ->
            assertNull(candidate.sourceItem.keepassDatabaseId)
            assertFalse(remove)
            store.events += "native-target-commit"
            false
        }
        val candidate = engine.planConsolidation().candidates.single()
        assertFalse(candidate.isSameDatabase)
        assertTrue(engine.applyCandidate(candidate, removeSourceIfPure = false).getOrThrow().sourceRetained)
        assertEquals(listOf("native-target-commit", "room-target", "native-source-unlink", "room-unlink-source"), store.events)
        assertNull(Json.decodeFromString(TotpData.serializer(), store.items.getValue(3).itemData).boundPasswordId)
    }

    @Test fun crossDatabaseSourceFailureReportsPartialFailureWithoutRemovingSource() = runBlocking {
        val store = Store(password, source.copy(keepassDatabaseId = 2))
        val engine = engine(store, finish = { _, _, _ -> error("source changed") }) { _, _, _, _ -> false }
        val result = engine.applyCandidate(engine.planConsolidation().candidates.single())
        assertTrue(result.isFailure)
        assertTrue(store.passwords.getValue(8).authenticatorKey.isNotBlank())
        assertEquals(source.copy(keepassDatabaseId = 2), store.items[3])
        assertEquals(listOf("room-target"), store.events)
    }

    @Test fun retainedPayloadPreservesUnknownJsonFields() = runBlocking {
        val payload = source.itemData.dropLast(1) + ",\"futureRecoveryField\":\"preserve\"}"
        val store = Store(password, source.copy(itemData = payload))
        val engine = engine(store, extra = true) { _, _, _, _ -> false }
        engine.applyCandidate(engine.planConsolidation().candidates.single()).getOrThrow()
        assertTrue(store.items.getValue(3).itemData.contains("\"futureRecoveryField\":\"preserve\""))
    }

    @Test fun changedPreviewFailsBeforeAnyNativeWrite() = runBlocking {
        val store = Store(password, source)
        val engine = engine(store) { _, _, _, _ -> error("must not write") }
        val candidate = engine.planConsolidation().candidates.single()
        store.items[3] = source.copy(notes = "Changed after preview")
        assertTrue(engine.applyCandidate(candidate).isFailure)
        assertTrue(store.events.isEmpty())
    }

    @Test fun sourceWithAssociatedAppIsMigratedAndRemovedAsPureSource() = runBlocking {
        val appOtp = otp.copy(associatedApp = "com.example.testapp")
        val appSource = source.copy(itemData = Json.encodeToString(TotpData.serializer(), appOtp))
        val store = Store(password, appSource)
        val engine = KeePassBoundOtpConsolidator(store.passwordRepository, store.itemRepository, null,
            inspectNative = { _, uuid -> NativeOtpInspection(uuid, false, if (uuid == "login") null else appOtp) },
            consolidateNative = { _, data, _, remove ->
                assertEquals(appOtp.secret, data.secret)
                assertEquals("com.example.testapp", data.associatedApp)
                assertTrue(remove)
                true
            }, finishNativeSource = null)
        val plan = engine.planConsolidation(1)
        val candidate = plan.candidates.single()
        assertFalse(candidate.hasExtraContent)
        val outcome = engine.applyCandidate(candidate).getOrThrow()
        assertTrue(outcome.sourceRemoved)
        assertTrue(store.items.isEmpty())
        val target = store.passwords.getValue(8)
        assertEquals("com.example.testapp", target.appPackageName)
    }

    @Test fun sourceWithNotesIsMigratedAndRemovedAsPureSource() = runBlocking {
        val noteSource = source.copy(notes = "important authenticator note")
        val store = Store(password, noteSource)
        val engine = KeePassBoundOtpConsolidator(store.passwordRepository, store.itemRepository, null,
            inspectNative = { _, uuid -> NativeOtpInspection(uuid, false, if (uuid == "login") null else otp, notes = if (uuid == "login") null else "important authenticator note") },
            consolidateNative = { _, data, _, remove ->
                assertEquals(otp.secret, data.secret)
                assertTrue(remove)
                true
            }, finishNativeSource = null)
        val plan = engine.planConsolidation(1)
        val candidate = plan.candidates.single()
        assertFalse(candidate.hasExtraContent)
        val outcome = engine.applyCandidate(candidate).getOrThrow()
        assertTrue(outcome.sourceRemoved)
        assertTrue(store.items.isEmpty())
        val target = store.passwords.getValue(8)
        assertEquals("important authenticator note", target.notes)
    }

    @Test fun sourceWithNotesAndTargetWithNotesAreMergedProperly() = runBlocking {
        val existingPassword = password.copy(notes = "existing login remarks")
        val noteSource = source.copy(notes = "2FA recovery info")
        val store = Store(existingPassword, noteSource)
        val engine = KeePassBoundOtpConsolidator(store.passwordRepository, store.itemRepository, null,
            inspectNative = { _, uuid -> NativeOtpInspection(uuid, false, if (uuid == "login") null else otp, notes = if (uuid == "login") "existing login remarks" else "2FA recovery info") },
            consolidateNative = { _, data, _, remove ->
                assertEquals(otp.secret, data.secret)
                assertTrue(remove)
                true
            }, finishNativeSource = null)
        val plan = engine.planConsolidation(1)
        val candidate = plan.candidates.single()
        assertFalse(candidate.hasExtraContent)
        val outcome = engine.applyCandidate(candidate).getOrThrow()
        assertTrue(outcome.sourceRemoved)
        assertTrue(store.items.isEmpty())
        val target = store.passwords.getValue(8)
        assertEquals("existing login remarks\n\n2FA recovery info", target.notes)
    }

    @Test fun sourceWithLinkIsMigratedToTargetWebsite() = runBlocking {
        val linkOtp = otp.copy(link = "https://example.com/2fa")
        val linkSource = source.copy(itemData = Json.encodeToString(TotpData.serializer(), linkOtp))
        val store = Store(password.copy(website = ""), linkSource)
        val engine = KeePassBoundOtpConsolidator(store.passwordRepository, store.itemRepository, null,
            inspectNative = { _, uuid -> NativeOtpInspection(uuid, false, if (uuid == "login") null else linkOtp) },
            consolidateNative = { _, data, _, remove ->
                assertEquals(linkOtp.secret, data.secret)
                assertTrue(remove)
                true
            }, finishNativeSource = null)
        val plan = engine.planConsolidation(1)
        val candidate = plan.candidates.single()
        assertFalse(candidate.hasExtraContent)
        val outcome = engine.applyCandidate(candidate).getOrThrow()
        assertTrue(outcome.sourceRemoved)
        assertTrue(store.items.isEmpty())
        val target = store.passwords.getValue(8)
        assertEquals("https://example.com/2fa", target.website)
    }

    @Test fun failedNativeWriteWithNotesPreservesBothRoomRows() = runBlocking {
        val store = Store(password, source.copy(notes = "important authenticator note"))
        val engine = engine(store) { _, _, _, _ -> error("write rejected") }
        val candidate = engine.planConsolidation().candidates.single()
        val result = engine.applyCandidate(candidate)
        assertTrue(result.isFailure)
        assertEquals(password, store.passwords[8])
        assertEquals("important authenticator note", store.items[3]?.notes)
        assertTrue(store.events.isEmpty())
    }

    @Test fun conflictKeepingTargetOtpPreservesSourceMetadataWhenTargetEmpty() = runBlocking {
        val targetOtp = otp.copy(secret = "TARGETSECRET1234")
        val sourceOtpWithMeta = otp.copy(
            secret = "SOURCESECRET1234",
            associatedApp = "com.example.testapp",
            link = "https://example.com/source-link",
            customIconType = "SIMPLE_ICON",
            customIconValue = "github",
            customIconUpdatedAt = 12345L
        )
        val sourceWithMeta = source.copy(itemData = Json.encodeToString(TotpData.serializer(), sourceOtpWithMeta))
        val store = Store(password.copy(appPackageName = "", website = ""), sourceWithMeta)
        val engine = engine(store, nativeOtp = targetOtp) { _, chosen, _, remove ->
            assertEquals(targetOtp.secret, chosen.secret)
            assertEquals("com.example.testapp", chosen.associatedApp)
            assertEquals("https://example.com/source-link", chosen.link)
            assertEquals("github", chosen.customIconValue)
            assertTrue(remove)
            true
        }
        val candidate = engine.planConsolidation().candidates.single()
        val outcome = engine.applyCandidate(candidate, useSourceOtp = false, removeSourceIfPure = true).getOrThrow()
        assertTrue(outcome.sourceRemoved)
        assertTrue(store.items.isEmpty())
        val updatedPassword = store.passwords.getValue(8)
        assertEquals("com.example.testapp", updatedPassword.appPackageName)
        assertEquals("https://example.com/source-link", updatedPassword.website)
        assertEquals("github", updatedPassword.customIconValue)
        assertEquals(targetOtp.secret, TotpDataResolver.fromAuthenticatorKey(updatedPassword.authenticatorKey)!!.secret)
    }

    @Test fun conflictKeepingTargetOtpRetainsSourceWhenMetadataCannotBePreserved() = runBlocking {
        val targetOtp = otp.copy(secret = "TARGETSECRET1234")
        val sourceOtpWithMeta = otp.copy(
            secret = "SOURCESECRET1234",
            associatedApp = "com.example.sourceapp"
        )
        val sourceWithMeta = source.copy(itemData = Json.encodeToString(TotpData.serializer(), sourceOtpWithMeta))
        val store = Store(password.copy(appPackageName = "com.example.targetapp"), sourceWithMeta)
        val engine = engine(store, nativeOtp = targetOtp) { _, chosen, _, remove ->
            assertEquals(targetOtp.secret, chosen.secret)
            assertEquals("com.example.targetapp", chosen.associatedApp)
            assertFalse(remove)
            false
        }
        val candidate = engine.planConsolidation().candidates.single()
        val outcome = engine.applyCandidate(candidate, useSourceOtp = false, removeSourceIfPure = true).getOrThrow()
        assertTrue(outcome.sourceRetained)
        assertFalse(outcome.sourceRemoved)
        assertTrue(store.items.containsKey(3))
        val updatedPassword = store.passwords.getValue(8)
        assertEquals("com.example.targetapp", updatedPassword.appPackageName)
    }
}
