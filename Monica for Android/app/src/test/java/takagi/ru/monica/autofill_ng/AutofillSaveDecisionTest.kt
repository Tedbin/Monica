package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.BusinessStorageCandidate
import takagi.ru.monica.data.BusinessStorageTargetResolution
import takagi.ru.monica.data.BusinessStorageUnavailableReason
import takagi.ru.monica.data.KeePassOperationAvailability
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.StorageTarget

class AutofillSaveDecisionTest {
    private val target = BusinessStorageTargetResolution.Ready(
        targets = listOf(StorageTarget.KeePass(1, "Login")),
        primary = StorageTarget.KeePass(1, "Login"),
    )
    private val proposal = AutofillSaveProposal(
        username = "alice",
        password = "new-secret",
        origin = AutofillSaveOrigin("browser.test", "https", "login.example.test"),
        formPurpose = AutofillFormPurpose.LOGIN,
    )
    private fun entry(
        id: Long = 1,
        account: String = "alice",
        website: String = "https://login.example.test",
        packageName: String = "browser.test",
        deleted: Boolean = false,
        archived: Boolean = false,
        conflict: Boolean = false,
        loginType: String = "PASSWORD",
        source: AutofillSaveSource = AutofillSaveSource.KeePass("Vault", "Login"),
    ) = AutofillSaveExistingEntry(
        entryId = id,
        title = "Fixture",
        account = account,
        website = website,
        appPackageName = packageName,
        isDeleted = deleted,
        isArchived = archived,
        hasOwnershipConflict = conflict,
        loginType = loginType,
        source = source,
    )

    @Test fun blankPasswordNeverSaves() {
        assertEquals(
            AutofillSaveDecision.NoSave,
            AutofillSaveDecisionModule.decide(proposal.copy(password = ""), emptyList(), target),
        )
    }

    @Test fun noCandidatesCreatesAtTheResolvedTarget() {
        val decision = AutofillSaveDecisionModule.decide(proposal, emptyList(), target)
        assertTrue(decision is AutofillSaveDecision.Create)
        assertEquals(target, (decision as AutofillSaveDecision.Create).target)
    }

    @Test fun matchingCandidatesAlwaysRequireReview() {
        val decision = AutofillSaveDecisionModule.decide(proposal, listOf(entry()), target)
        assertTrue(decision is AutofillSaveDecision.Review)
        assertEquals(1, (decision as AutofillSaveDecision.Review).candidates.size)
    }

    @Test fun reviewedExistingChoiceUpdatesThatCandidate() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry(id = 7)),
            target,
            AutofillSaveChoice.Existing(7),
        )
        assertTrue(decision is AutofillSaveDecision.Update)
        assertEquals(7, (decision as AutofillSaveDecision.Update).candidate.entryId)
    }

    @Test fun reviewedNewChoiceCreates() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry()),
            target,
            AutofillSaveChoice.NewEntry,
        )
        assertTrue(decision is AutofillSaveDecision.Create)
        assertEquals(target, (decision as AutofillSaveDecision.Create).target)
    }

    @Test fun reviewedNewChoiceWithUnresolvedTargetNeedsTarget() {
        val needsCreation = BusinessStorageTargetResolution.NeedsDatabaseCreation
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry()),
            needsCreation,
            AutofillSaveChoice.NewEntry,
        )
        assertEquals(
            needsCreation,
            (decision as AutofillSaveDecision.NeedsTarget).target,
        )
    }

    @Test fun missingReviewedCandidateIsUnavailable() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry(id = 7)),
            target,
            AutofillSaveChoice.Existing(99),
        )
        assertEquals(
            AutofillSaveUnavailableReason.CANDIDATE_GONE,
            (decision as AutofillSaveDecision.Unavailable).reason,
        )
    }

    @Test fun unresolvedTargetNeedsTargetInsteadOfFallingBack() {
        val needsUnlock = BusinessStorageTargetResolution.NeedsUnlock(1)
        val decision = AutofillSaveDecisionModule.decide(proposal, emptyList(), needsUnlock)
        assertTrue(decision is AutofillSaveDecision.NeedsTarget)
        assertEquals(needsUnlock, (decision as AutofillSaveDecision.NeedsTarget).target)
    }

    @Test fun selectionTargetIsPreservedAsNeedsTarget() {
        val selection = BusinessStorageTargetResolution.NeedsDatabaseSelection(
            listOf(
                BusinessStorageCandidate(
                    target = StorageTarget.KeePass(1, null),
                    isUnlocked = true,
                    writeAvailability = KeePassOperationAvailability(canOperate = true),
                ),
            ),
        )
        val decision = AutofillSaveDecisionModule.decide(proposal, emptyList(), selection)
        assertTrue(decision is AutofillSaveDecision.NeedsTarget)
    }

    @Test fun unavailableTargetIsPreservedAsNeedsTarget() {
        val unavailable = BusinessStorageTargetResolution.Unavailable(
            databaseId = 1,
            reason = BusinessStorageUnavailableReason.READ_ONLY,
        )
        val decision = AutofillSaveDecisionModule.decide(proposal, emptyList(), unavailable)
        assertEquals(unavailable, (decision as AutofillSaveDecision.NeedsTarget).target)
    }

    @Test fun exactHostIsRequiredInsteadOfParentDomainOrBrowserPackage() {
        val candidates = listOf(
            entry(id = 1, website = "https://login.example.test/path"),
            entry(id = 2, website = "https://second.test"),
            entry(id = 3, website = "https://example.test"),
            entry(id = 4, website = "https://evil.test"),
            entry(id = 5, website = "https://login.example.test@evil.test"),
        )
        val decision = AutofillSaveDecisionModule.decide(proposal, candidates, target)
        assertEquals(
            listOf(1L),
            (decision as AutofillSaveDecision.Review).candidates.map { it.entryId },
        )
    }

    @Test fun packageMatchAppliesOnlyWhenNoWebsiteIsCaptured() {
        val appProposal = proposal.copy(
            origin = AutofillSaveOrigin("fixture.test", null, null),
        )
        val decision = AutofillSaveDecisionModule.decide(
            appProposal,
            listOf(
                entry(id = 1, packageName = "fixture.test"),
                entry(id = 2, packageName = "other.test"),
            ),
            target,
        )
        assertEquals(
            listOf(1L),
            (decision as AutofillSaveDecision.Review).candidates.map { it.entryId },
        )
    }

    @Test fun malformedWebsiteNeverFallsBackToPackageMatch() {
        for (site in listOf(
            "https://login.example.test@evil.test",
            "javascript://login.example.test",
            "file://login.example.test",
            "https://login.example.test%00.evil.test",
            "https://login.example.test\\@evil.test",
        )) {
            val malformed = proposal.copy(
                origin = proposal.origin.copy(host = site),
            )
            val decision = AutofillSaveDecisionModule.decide(
                malformed,
                listOf(entry(id = 1, packageName = "browser.test")),
                target,
            )
            assertTrue("site=$site", decision is AutofillSaveDecision.Create)
        }
    }

    @Test fun inactiveConflictingAndNonPasswordEntriesAreNotCandidates() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(
                entry(id = 1, deleted = true),
                entry(id = 2, archived = true),
                entry(id = 3, conflict = true),
                entry(id = 4, loginType = "WIFI"),
                entry(id = 5, account = ""),
            ),
            target,
        )
        assertTrue(decision is AutofillSaveDecision.Create)
    }

    @Test fun accountComparisonIsExact() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry(account = "ALICE")),
            target,
        )
        assertTrue(decision is AutofillSaveDecision.Create)
    }

    @Test fun targetPrefilterRejectsUnrelatedAndInactiveEntriesBeforeAccountResolution() {
        val matching = PasswordEntry(
            id = 1,
            title = "Fixture",
            website = "https://login.example.test",
            username = "encrypted-account",
            password = "encrypted-password",
        )
        assertTrue(AutofillSaveDecisionModule.matchesTarget(matching, proposal))
        assertFalse(AutofillSaveDecisionModule.matchesTarget(
            matching.copy(website = "https://other.test"), proposal))
        assertFalse(AutofillSaveDecisionModule.matchesTarget(
            matching.copy(isDeleted = true), proposal))
        assertFalse(AutofillSaveDecisionModule.matchesTarget(
            matching.copy(loginType = "WIFI"), proposal))
    }

    @Test fun targetPrefilterUsesPackageOnlyWhenNoWebsiteWasCaptured() {
        val appProposal = proposal.copy(
            origin = AutofillSaveOrigin("fixture.test", null, null),
        )
        val matching = PasswordEntry(
            id = 1,
            title = "Fixture",
            website = "",
            username = "encrypted-account",
            password = "encrypted-password",
            appPackageName = "fixture.test",
        )
        assertTrue(AutofillSaveDecisionModule.matchesTarget(matching, appProposal))
        assertFalse(AutofillSaveDecisionModule.matchesTarget(
            matching.copy(appPackageName = "other.test"), appProposal))
    }

    @Test fun duplicateCandidatesReceiveStableNumbersWithinTheirSource() {
        val decision = AutofillSaveDecisionModule.decide(
            proposal,
            listOf(entry(id = 3), entry(id = 1), entry(id = 2)),
            target,
        )
        val candidates = (decision as AutofillSaveDecision.Review).candidates
        assertEquals(listOf(1L, 2L, 3L), candidates.map { it.entryId })
        assertEquals(listOf(1, 2, 3), candidates.map { it.duplicateNumber })
    }
}
