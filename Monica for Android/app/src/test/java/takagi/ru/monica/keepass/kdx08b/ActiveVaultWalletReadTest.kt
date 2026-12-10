package takagi.ru.monica.keepass.kdx08b

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeContentSession
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWalletProjection
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx08a.Kdx08aFixture
import takagi.ru.monica.keepass.kdx08a.Kdx08aHarness

class ActiveVaultWalletReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun everyWalletKindListsMetadataOnly() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        WALLET_KINDS.forEach { kind ->
            val rows = harness.rows(Kdx08bFixture.contentKind(kind))
            val row = rows.single { it.title == Kdx08bFixture.activeTitleFor(kind) }
            assertTrue("${kind.name} must expose a metadata subtitle", row.subtitle.isNotBlank())
            val rendered = rows.toString()
            Kdx08bFixture.secretSentinels(kind).forEach { secret ->
                assertFalse("${kind.name} list leaked $secret", rendered.contains(secret))
            }
            assertFalse(
                "${kind.name} list leaked the typed payload",
                rendered.contains(Kdx08bFixture.activeJsonFor(kind)),
            )
        }
    }

    @Test
    fun walletSearchMatchesMetadataButNeverSensitiveValues() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        WALLET_KINDS.forEach { kind ->
            val contentKind = Kdx08bFixture.contentKind(kind)
            assertTrue(
                "${kind.name} title must be searchable",
                harness.rows(contentKind, Kdx08bFixture.activeTitleFor(kind))
                    .any { it.title == Kdx08bFixture.activeTitleFor(kind) },
            )
            Kdx08bFixture.secretSentinels(kind).forEach { secret ->
                assertTrue(
                    "${kind.name} search matched secret $secret",
                    harness.rows(contentKind, secret).isEmpty(),
                )
            }
        }
    }

    @Test
    fun walletDetailsReturnTypedValuesOnlyOnExplicitRead() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        WALLET_KINDS.forEach { kind ->
            val entry = harness.entry(Kdx08aFixture.key(Kdx08bFixture.activeTitleFor(kind)))
            val view = ActiveVaultWalletProjection.view(entry)
            assertNotNull("${kind.name} detail projection missing", view)
            assertEquals(Kdx08bFixture.contentKind(kind), view!!.kind)
            val values = view.fields.map { it.value }
            when (kind) {
                ActiveVaultWritableKind.BANK_CARD -> {
                    assertTrue(values.contains(Kdx08bFixture.BANK_CARD_NUMBER))
                    assertTrue(values.contains(Kdx08bFixture.BANK_CARD_CVV))
                }
                ActiveVaultWritableKind.DOCUMENT -> {
                    assertTrue(values.contains(Kdx08bFixture.DOCUMENT_NUMBER))
                }
                ActiveVaultWritableKind.BILLING_ADDRESS -> {
                    assertTrue(values.contains(Kdx08bFixture.ADDRESS_STREET))
                }
                ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                    assertTrue(values.contains(Kdx08bFixture.PAYMENT_ACCOUNT_ID))
                }
                else -> error("unexpected kind $kind")
            }
        }
    }

    @Test
    fun embeddedWalletContentIsReadOnlyAndUsesParentChildIdentity() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val passwordKey = Kdx08aFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val detail = session.detailView(ActiveVaultPresentationIdentity.handleFor(passwordKey))
        assertTrue(detail is ActiveVaultReadResult.Success)
        val wallet = (detail as ActiveVaultReadResult.Success).value.embeddedWallet
        assertEquals(3, wallet.size)
        assertTrue(wallet.all { it.uiKey.startsWith("$passwordKey#") })
        assertEquals(
            setOf(
                ActiveVaultContentKind.BANK_CARD,
                ActiveVaultContentKind.DOCUMENT,
                ActiveVaultContentKind.BILLING_ADDRESS,
            ),
            wallet.map { it.kind }.toSet(),
        )
        assertTrue(
            wallet.flatMap { item -> item.fields.map { it.value } }
                .contains("4000000000000002"),
        )
    }

    @Test
    fun embeddedWalletChildKeysAreRejectedByTheWritePort() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val passwordKey = Kdx08aFixture.key(Kdx05aFixture.PASSWORD_TITLE)
        val detail = session.detailView(ActiveVaultPresentationIdentity.handleFor(passwordKey))
        val childKey = (detail as ActiveVaultReadResult.Success)
            .value.embeddedWallet.first().uiKey

        val result = kotlinx.coroutines.runBlocking {
            harness.update(childKey, Kdx08bFixture.bankCardDraft())
        }
        val rejected = result as takagi.ru.monica.keepass.VaultWriteOutcome.Rejected
        assertEquals(
            takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.InvalidRequest,
            rejected.failure,
        )
        assertEquals(0, harness.port.updateAttempts)
    }

    @Test
    fun legacyRoomHandlesAreRejected() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        listOf(42L, 7L, 0L, -1L).forEach { handle ->
            val result = session.detailByHandle(handle)
            assertTrue(result is ActiveVaultReadResult.Failure)
            assertEquals(
                ActiveVaultFailure.EntryNotFound,
                (result as ActiveVaultReadResult.Failure).failure,
            )
        }
    }

    @Test
    fun lockFailsClosedForEveryWalletKind() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE)
        )

        harness.authority.lock()

        WALLET_KINDS.forEach { kind ->
            val rows = session.rows(Kdx08bFixture.contentKind(kind))
            assertTrue(rows is ActiveVaultReadResult.Failure)
            assertTrue(
                (rows as ActiveVaultReadResult.Failure).failure in setOf(
                    ActiveVaultFailure.Locked,
                    ActiveVaultFailure.UnknownLease,
                )
            )
        }
        assertTrue(session.detailByHandle(handle) is ActiveVaultReadResult.Failure)
    }

    @Test
    fun sourceRevisionChangeFailsClosed() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        Files.write(harness.file.toPath(), byteArrayOf(1, 2, 3), StandardOpenOption.APPEND)

        val rows = session.rows(ActiveVaultContentKind.BANK_CARD)
        assertTrue(rows is ActiveVaultReadResult.Failure)
        assertEquals(
            ActiveVaultFailure.SourceChanged,
            (rows as ActiveVaultReadResult.Failure).failure,
        )
        assertTrue(
            session.detailByHandle(
                ActiveVaultPresentationIdentity.handleFor(
                    Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE)
                )
            ) is ActiveVaultReadResult.Failure
        )
    }

    @Test
    fun vaultSwitchInvalidatesOldWalletSession() {
        val fileA = Kdx08bFixture.writeActive(folder, "kdx08b-a.kdbx")
        val fileB = Kdx05aFixture.writeOther(folder, "kdx08b-b.kdbx")
        val authority = ActiveVaultAccessAuthority()
        val reader = ActiveVaultContentReader(authority)
        val leaseA = open(authority, fileA, Kdx08bFixture.DATABASE_ID, Kdx08bFixture.PASSWORD)
        val sessionA = Kdx08aFixture.session(reader, leaseA)
        val oldHandle = ActiveVaultPresentationIdentity.handleFor(
            Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE)
        )

        val leaseB = open(
            authority,
            fileB,
            Kdx08bFixture.OTHER_DATABASE_ID,
            Kdx08bFixture.OTHER_PASSWORD,
        )

        assertTrue(sessionA.rows(ActiveVaultContentKind.BANK_CARD) is ActiveVaultReadResult.Failure)
        assertTrue(sessionA.detailByHandle(oldHandle) is ActiveVaultReadResult.Failure)

        val sessionB = Kdx08aFixture.session(reader, leaseB)
        val rowsB = sessionB.rows(ActiveVaultContentKind.BANK_CARD)
        assertTrue(rowsB is ActiveVaultReadResult.Success && rowsB.value.isEmpty())
        assertTrue(sessionB.detailByHandle(oldHandle) is ActiveVaultReadResult.Failure)
    }

    @Test
    fun anotherVaultKeyIsRejectedEvenWithALiveSession() {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val session = Kdx08aFixture.session(harness.reader, harness.currentLease())
        val crossKey = Kdx08aFixture.key(
            Kdx08bFixture.BANK_CARD_TITLE,
            databaseId = Kdx08bFixture.OTHER_DATABASE_ID,
        )
        val result = session.detailByHandle(ActiveVaultPresentationIdentity.handleFor(crossKey))
        assertTrue(result is ActiveVaultReadResult.Failure)
        assertEquals(
            ActiveVaultFailure.EntryNotFound,
            (result as ActiveVaultReadResult.Failure).failure,
        )
    }

    private fun open(
        authority: ActiveVaultAccessAuthority,
        file: java.io.File,
        databaseId: Long,
        password: String,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx08b:${file.name}",
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
        )
        val opened = when (
            val result = authority.open(
                ActiveVaultOpenRequest(source, ActiveVaultCredential.Password(password))
            )
        ) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open, got ${result.failure}")
        }
        return when (
            val granted = authority.requestMainLease(
                opened,
                ActiveVaultCaller("kdx08b-read", "takagi.ru.monica"),
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
    }

    private companion object {
        val WALLET_KINDS = listOf(
            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT,
        )
    }
}
