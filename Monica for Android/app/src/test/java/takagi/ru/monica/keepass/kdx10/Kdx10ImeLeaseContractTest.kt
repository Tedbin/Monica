package takagi.ru.monica.keepass.kdx10

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.ime.ImeFillAttempt
import takagi.ru.monica.ime.ImeVaultFillPolicy
import takagi.ru.monica.ime.ImeVaultLeaseState
import takagi.ru.monica.ime.MonicaImePanel
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultIpcCallerPolicy
import takagi.ru.monica.keepass.ActiveVaultMutation
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.kdx04.Kdx04

/**
 * KDX-10-A: the real IME surfaces (passwords, OTP, wallet and custom fields)
 * are served only by a panel-scoped lease over the single active KDBX. Request
 * end, lock/switch/revision/restart, target generations and IPC identity are
 * all revalidated; no legacy session, Room row or global secondary grace can
 * authorize a fill.
 */
class Kdx10ImeLeaseContractTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password panel lease exposes metadata and reads password and custom field on demand`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)
        val lease = imeLease(authority, session, "ime-passwords", ActiveVaultPanel.PASSWORDS)

        val rows = Kdx04.assertSuccess(authority.list(lease))
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            rows.map { it.title },
        )
        val alpha = rows.single { it.title == "KDX02_ACTIVE_ALPHA" }
        assertEquals("KDX02_ACTIVE_USER_ALPHA", alpha.userName)
        assertEquals("https://example.invalid/kdx02", alpha.url)

        val detail = Kdx04.assertSuccess(
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertEquals("kdx02-entry-secret-alpha", detail.password)
        assertEquals("KDX02_ACTIVE_CUSTOM_ALPHA", detail.customFields.getValue("KDX02_CUSTOM"))
        assertTrue(Kdx04.assertSuccess(authority.leaseStatus(lease)) > 0L)

        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelList(lease, ActiveVaultPanel.AUTHENTICATORS, ""),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelOtp(lease, ActiveVaultPanel.AUTHENTICATORS, "otp:any"),
        )
    }

    @Test
    fun `otp and document panel leases serve on demand values only for their own panel`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPanels(authority)

        val authLease = imeLease(
            authority,
            session,
            "ime-otp",
            ActiveVaultPanel.AUTHENTICATORS,
        )
        val otpRows = Kdx04.assertSuccess(
            authority.panelList(authLease, ActiveVaultPanel.AUTHENTICATORS, ""),
        )
        val otpRow = otpRows.first { it.title == "KDX02_OTP_ALPHA" }
        assertTrue(otpRow.otpAvailable)
        val otp = Kdx04.assertSuccess(
            authority.panelOtp(authLease, ActiveVaultPanel.AUTHENTICATORS, otpRow.panelId),
        )
        assertTrue(otp.code.matches(Regex("\\d{6}")))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.list(authLease),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelFields(authLease, ActiveVaultPanel.DOCUMENTS, "doc:x", emptyList()),
        )

        val documentLease = imeLease(
            authority,
            session,
            "ime-documents",
            ActiveVaultPanel.DOCUMENTS,
        )
        val documentRows = Kdx04.assertSuccess(
            authority.panelList(documentLease, ActiveVaultPanel.DOCUMENTS, ""),
        )
        val card = documentRows.first { it.title == "KDX02_CARD_ALPHA" }
        val metadata = documentRows.joinToString("|") { row ->
            listOf(row.title, row.subtitle, row.typeLabel, row.groupPath)
                .plus(row.fieldLabels)
                .joinToString("|")
        }
        assertFalse("panel metadata leaked the card number", metadata.contains("4242424242424242"))
        val values = Kdx04.assertSuccess(
            authority.panelFields(
                documentLease,
                ActiveVaultPanel.DOCUMENTS,
                card.panelId,
                listOf("Card Number"),
            ),
        )
        assertEquals(listOf("Card Number" to "4242424242424242"), values.map { it.label to it.value })
        Kdx04.assertReadFailure(
            ActiveVaultFailure.WrongPanel,
            authority.panelOtp(documentLease, ActiveVaultPanel.AUTHENTICATORS, otpRow.panelId),
        )
    }

    @Test
    fun `completed panel request rejects late reads and cannot be reused`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)
        val lease = imeLease(authority, session, "ime-complete", ActiveVaultPanel.PASSWORDS)
        Kdx04.assertSuccess(authority.list(lease))

        Kdx04.assertEnded(authority.completeRequest(lease))
        Kdx04.assertReadFailure(ActiveVaultFailure.RequestCompleted, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCompleted,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCompleted,
            authority.leaseStatus(lease),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                session,
                requestId = "ime-complete",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller("ime"),
                panel = ActiveVaultPanel.PASSWORDS,
            ),
        )
        val fresh = imeLease(authority, session, "ime-next", ActiveVaultPanel.PASSWORDS)
        Kdx04.assertSuccess(authority.list(fresh))
    }

    @Test
    fun `cancelled handshake never authorizes a panel`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority)
        val lease = imeLease(authority, session, "ime-cancel", ActiveVaultPanel.PASSWORDS)

        Kdx04.assertEnded(authority.cancelRequest(lease))
        Kdx04.assertReadFailure(ActiveVaultFailure.RequestCancelled, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.RequestCancelled,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
    }

    @Test
    fun `lock vault switch source revision and restart invalidate panel leases`() {
        val authority = ActiveVaultAccessAuthority()
        val first = openPassword(authority)
        val lease = imeLease(authority, first, "ime-lock", ActiveVaultPanel.PASSWORDS)
        Kdx04.assertSuccess(authority.list(lease))

        authority.lock()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )

        val switched = openPassword(authority, databaseId = 2L)
        val oldLease = imeLease(authority, switched, "ime-switch", ActiveVaultPanel.PASSWORDS)
        val otherSession = openOther(authority)
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(oldLease))
        val otherLease = imeLease(authority, otherSession, "ime-other", ActiveVaultPanel.PASSWORDS)
        assertEquals(
            listOf("KDX02_OTHER_DB_ENTRY"),
            Kdx04.assertSuccess(authority.list(otherLease)).map { it.title },
        )

        var revision = "revision-1"
        val revisionAuthority = ActiveVaultAccessAuthority()
        val revisionSession = openPassword(
            revisionAuthority,
            databaseId = 3L,
            revisionProbe = { revision },
        )
        val revisionLease = imeLease(
            revisionAuthority,
            revisionSession,
            "ime-revision",
            ActiveVaultPanel.PASSWORDS,
        )
        Kdx04.assertSuccess(revisionAuthority.list(revisionLease))
        revision = "revision-2"
        Kdx04.assertReadFailure(
            ActiveVaultFailure.SourceChanged,
            revisionAuthority.list(revisionLease),
        )

        val restartAuthority = ActiveVaultAccessAuthority()
        val restartSession = openPassword(restartAuthority, databaseId = 4L)
        val restartLease = imeLease(
            restartAuthority,
            restartSession,
            "ime-restart",
            ActiveVaultPanel.PASSWORDS,
        )
        restartAuthority.onProcessRestart()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, restartAuthority.list(restartLease))
    }

    @Test
    fun `read only source fills but rejects writes before persistence`() {
        val authority = ActiveVaultAccessAuthority()
        val keyPath = Kdx04.writeFixture(temporaryFolder, "kdx02-keyfile.xml")
        val path = Kdx04.writeFixture(temporaryFolder, "keyfile-only.kdbx")
        val before = Kdx04.sha256(path)
        val session = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 41L,
                    path = path,
                    credential = ActiveVaultCredential.KeyFileOnly(Kdx04.keyFile(keyPath)),
                    readOnly = true,
                ),
            ),
        )
        val lease = imeLease(authority, session, "ime-readonly", ActiveVaultPanel.PASSWORDS)
        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            Kdx04.assertSuccess(authority.list(lease)).map { it.title },
        )
        assertEquals(
            "kdx02-entry-secret-keyonly",
            Kdx04.assertSuccess(
                authority.detail(lease, Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ).password,
        )

        listOf(
            ActiveVaultMutation.Add("blocked"),
            ActiveVaultMutation.Update(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Delete(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
            ActiveVaultMutation.Import("blocked-import"),
            ActiveVaultMutation.Autosave(Kdx04.entryUuid("KDX02_KEYONLY_ENTRY")),
        ).forEach { mutation ->
            Kdx04.assertWriteFailure(ActiveVaultFailure.ReadOnly, authority.write(lease, mutation))
        }
        assertEquals(before, Kdx04.sha256(path))
    }

    @Test
    fun `ipc caller policy accepts only the real ime process of this uid`() {
        val packageName = "takagi.ru.monica"
        assertTrue(
            ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = 10123,
                ownerUid = 10123,
                callerPid = 4242,
                ownerPid = 1000,
                callerProcessName = "$packageName:ime",
                packageName = packageName,
            ),
        )
        assertFalse(
            "another uid must be rejected",
            ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = 10124,
                ownerUid = 10123,
                callerPid = 4242,
                ownerPid = 1000,
                callerProcessName = "$packageName:ime",
                packageName = packageName,
            ),
        )
        assertFalse(
            "the owner process must be rejected",
            ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = 10123,
                ownerUid = 10123,
                callerPid = 1000,
                ownerPid = 1000,
                callerProcessName = packageName,
                packageName = packageName,
            ),
        )
        assertFalse(
            "a non-ime process name must be rejected",
            ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = 10123,
                ownerUid = 10123,
                callerPid = 4242,
                ownerPid = 1000,
                callerProcessName = "$packageName:autofill",
                packageName = packageName,
            ),
        )
        assertFalse(
            "an unknown process must be rejected",
            ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = 10123,
                ownerUid = 10123,
                callerPid = 4242,
                ownerPid = 1000,
                callerProcessName = null,
                packageName = packageName,
            ),
        )
    }

    @Test
    fun `fill policy revalidates target panel authorization and lease`() {
        val allowed = ImeFillAttempt(
            expectedPanel = MonicaImePanel.PASSWORDS,
            activePanel = MonicaImePanel.PASSWORDS,
            panelAuthorized = true,
            inputViewVisible = true,
            targetUnchanged = true,
            connectionUnchanged = true,
            requestStillCurrent = true,
            searchEditing = false,
        )
        assertTrue(ImeVaultFillPolicy.allowsCommit(allowed))

        listOf(
            allowed.copy(targetUnchanged = false),
            allowed.copy(connectionUnchanged = false),
            allowed.copy(inputViewVisible = false),
            allowed.copy(panelAuthorized = false),
            allowed.copy(requestStillCurrent = false),
            allowed.copy(searchEditing = true),
            allowed.copy(activePanel = MonicaImePanel.AUTHENTICATORS),
            allowed.copy(expectedPanel = MonicaImePanel.KEYBOARD),
        ).forEach { attempt ->
            assertFalse("unexpected commit for $attempt", ImeVaultFillPolicy.allowsCommit(attempt))
        }

        // Sequential fill moves focus, so only the connection identity is exempt.
        assertTrue(
            ImeVaultFillPolicy.allowsNextStep(
                allowed.copy(connectionUnchanged = false, expectedPanel = MonicaImePanel.DOCUMENTS)
                    .copy(activePanel = MonicaImePanel.DOCUMENTS),
            ),
        )
        assertFalse(
            ImeVaultFillPolicy.allowsNextStep(allowed.copy(targetUnchanged = false)),
        )
    }

    @Test
    fun `late lease results are discarded after request end and expiry`() {
        var now = 1_000L
        val state = ImeVaultLeaseState(clock = { now })
        val generation = state.beginRequest()
        assertTrue(publish(state, generation, expiresAtMillis = 2_000L, now = now))
        assertEquals(generation, state.snapshot(now = now)?.generation)

        val nextGeneration = state.beginRequest()
        assertNotEquals(generation, nextGeneration)
        assertNull("a new request drops the previous metadata", state.snapshot(now = now))
        assertFalse(publish(state, generation, expiresAtMillis = 2_000L, now = now))
        assertNull(state.snapshot(now = now))

        assertTrue(publish(state, nextGeneration, expiresAtMillis = 2_000L, now = now))
        now = 2_000L
        assertNull("the lease deadline is enforced on read", state.snapshot(now = now))
        assertFalse(state.hasActiveLease(now = now))
        assertFalse(publish(state, nextGeneration, expiresAtMillis = 5_000L, now = now))

        val ended = state.beginRequest()
        assertTrue(publish(state, ended, expiresAtMillis = 9_000L, now = now))
        state.clear()
        assertNull(state.snapshot(now = now))
        assertFalse(state.hasActiveLease(now = now))
        assertFalse(publish(state, ended, expiresAtMillis = 9_000L, now = now))
    }

    @Test
    fun `locally expired lease is reported so stale metadata is dropped`() {
        val serviceSource = projectFile(
            "app/src/main/java/takagi/ru/monica/ime/MonicaInputMethodService.kt",
        ).readText()
        val clientSource = projectFile(
            "app/src/main/java/takagi/ru/monica/ime/ImeVaultLeaseClient.kt",
        ).readText()
        val statusPoll = serviceSource
            .substringAfter("private fun observeLeaseStatus()")
            .substringBefore("private fun handleDatabaseScopeSelected(")
        assertTrue(statusPoll.contains("vaultLeaseClient.expireIfNeeded()"))
        assertTrue(
            clientSource.contains("fun expireIfNeeded(): Boolean") &&
                clientSource.contains("if (leaseId == null || state.snapshot() != null) return false"),
        )
    }

    private fun publish(
        state: ImeVaultLeaseState,
        generation: Long,
        expiresAtMillis: Long,
        now: Long,
    ): Boolean = state.publish(
        generationAtStart = generation,
        databaseId = 1L,
        databaseName = "KDX10 fixture",
        leaseId = "lease-$generation",
        panel = ActiveVaultPanel.PASSWORDS,
        expiresAtMillis = expiresAtMillis,
        entries = emptyList(),
        panelEntries = emptyList<ActiveVaultPanelEntry>(),
        now = now,
    )

    private fun imeLease(
        authority: ActiveVaultAccessAuthority,
        session: ActiveVaultSession,
        requestId: String,
        panel: ActiveVaultPanel,
    ) = Kdx04.assertGranted(
        authority.requestScopedLease(
            session,
            requestId = requestId,
            purpose = ActiveVaultPurpose.IME,
            caller = Kdx04.caller("ime"),
            panel = panel,
        ),
    )

    private fun openPassword(
        authority: ActiveVaultAccessAuthority,
        databaseId: Long = 1L,
        revisionProbe: (() -> String?)? = null,
    ): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = databaseId,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                    revisionProbe = revisionProbe,
                ),
            ),
        )
    }

    private fun openOther(authority: ActiveVaultAccessAuthority): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, "other-registered.kdbx")
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 2L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.OTHER),
                ),
            ),
        )
    }

    private fun openPanels(authority: ActiveVaultAccessAuthority): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, "panels.kdbx")
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = 42L,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
    }

    private fun projectFile(relativePath: String): java.io.File {
        var dir: java.io.File? = java.io.File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
