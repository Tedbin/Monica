package takagi.ru.monica.passkey.kdx11b

import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.passkey.ActiveVaultPasskeyAssertion
import takagi.ru.monica.passkey.ActiveVaultPasskeyReader
import takagi.ru.monica.passkey.ActiveVaultPasskeySignContext
import takagi.ru.monica.passkey.ActiveVaultPasskeySignFailure
import takagi.ru.monica.passkey.ActiveVaultPasskeySignResult
import takagi.ru.monica.passkey.ActiveVaultPasskeySigningService
import takagi.ru.monica.passkey.ActiveVaultPasskeySignRequest

/**
 * KDX-11-B behaviour: a valid signature over the active KDBX, RP/origin/UV
 * enforcement independent of the unlocked state, read-only signing without
 * side effects, and fail-closed revocation before publication.
 */
class ActiveVaultPasskeySigningTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun signsWithValidRpOriginAndUserVerification() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        val request = request()

        val signed = harness.service.sign(context, request)
        val assertion = (signed as? ActiveVaultPasskeySignResult.Signed)?.assertion
            ?: error("Expected Signed, got $signed")

        assertSignatureVerifies(assertion, Kdx11bFixture.seedDraft.publicKey)
        assertEquals(Kdx11bFixture.RP_ID, assertion.rpId)
        assertEquals(
            Kdx11bFixture.seedDraft.credentialId,
            assertion.credentialId,
        )
        assertEquals(37, assertion.authenticatorData.size)
        assertArrayEquals(
            MessageDigest.getInstance("SHA-256")
                .digest(Kdx11bFixture.RP_ID.toByteArray(Charsets.UTF_8)),
            assertion.authenticatorData.copyOfRange(0, 32),
        )
        val flags = assertion.authenticatorData[32].toInt() and 0xff
        assertEquals("user presence must be set", 0x01, flags and 0x01)
        assertEquals("user verification must be set", 0x04, flags and 0x04)
        assertArrayEquals(
            "this authenticator always reports a zero counter",
            byteArrayOf(0, 0, 0, 0),
            assertion.authenticatorData.copyOfRange(33, 37),
        )
        assertFalse(assertion.toString().contains("PRIVATE KEY"))
        assertFalse(assertion.toString().contains(Kdx11bFixture.USER_ID))
        assertFalse(assertion.toWebAuthnResponseJson().contains("PRIVATE KEY"))

        var delivered = false
        val publishFailure = harness.service.publish(context, assertion.credentialId) {
            delivered = true
        }
        assertNull(publishFailure)
        assertTrue(delivered)
    }

    @Test
    fun browserClientDataHashIsSignedWhileNativeFlowBuildsClientDataJson() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        val browserHash = MessageDigest.getInstance("SHA-256")
            .digest("kdx11b-browser-client-data".toByteArray())

        val browserRequest = request(
            clientDataHash = browserHash,
            androidPackageName = "com.example.browser",
        )
        val browserResult = harness.service.sign(context, browserRequest)
        val browser = browserResult as? ActiveVaultPasskeySignResult.Signed
            ?: error("Expected browser Signed, got $browserResult")
        assertArrayEquals(browserHash, browser.assertion.clientDataHash)
        assertSignatureVerifies(browser.assertion, Kdx11bFixture.seedDraft.publicKey)
        assertFalse(
            "browser-supplied hash must not be replaced by a provider-built clientDataJSON",
            browser.assertion.clientDataJson.contains("androidPackageName"),
        )

        val nativeRequest = request(
            androidPackageName = "com.example.native",
            clientDataHash = null,
        )
        val nativeResult = harness.service.sign(context, nativeRequest)
        val native = nativeResult as? ActiveVaultPasskeySignResult.Signed
            ?: error("Expected native Signed, got $nativeResult")
        assertTrue(native.assertion.clientDataJson.contains("androidPackageName"))
        assertTrue(native.assertion.clientDataJson.contains("crossOrigin"))
        assertArrayEquals(
            MessageDigest.getInstance("SHA-256")
                .digest(native.assertion.clientDataJson.toByteArray(Charsets.UTF_8)),
            native.assertion.clientDataHash,
        )
        assertSignatureVerifies(native.assertion, Kdx11bFixture.seedDraft.publicKey)
    }

    @Test
    fun rejectsRpIdOriginAndUserVerificationIndependentlyOfTheUnlockedVault() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()

        assertRejected(
            harness.service.sign(context, request(rpId = Kdx11bFixture.OTHER_RP_ID)),
            ActiveVaultPasskeySignFailure.RpIdMismatch,
        )
        assertRejected(
            harness.service.sign(
                context,
                request(
                    origin = "https://evil.example.invalid",
                    requestOrigin = "https://evil.example.invalid",
                ),
            ),
            ActiveVaultPasskeySignFailure.OriginRejected,
        )
        assertRejected(
            harness.service.sign(
                context,
                request(callingOrigin = "https://evil.example.invalid"),
            ),
            ActiveVaultPasskeySignFailure.OriginRejected,
        )
        assertRejected(
            harness.service.sign(
                context,
                request(origin = "http://insecure.example.invalid"),
            ),
            ActiveVaultPasskeySignFailure.OriginRejected,
        )
        assertRejected(
            harness.service.sign(context, request(userVerified = false)),
            ActiveVaultPasskeySignFailure.UserVerificationRequired,
        )
        assertRejected(
            harness.service.sign(
                context,
                request(userVerification = "required", userVerified = false),
            ),
            ActiveVaultPasskeySignFailure.UserVerificationRequired,
        )

        var delivered = false
        val failure = harness.service.publish(context, Kdx11bFixture.seedDraft.credentialId) {
            delivered = true
        }
        assertNull("the lease is still valid even though signing was rejected", failure)
        assertTrue(delivered)
    }

    @Test
    fun lockAfterBeginFailsClosedAndLatePublicationIsNotDelivered() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        harness.authority.lock()

        assertRejected(
            harness.service.sign(context, request()),
            ActiveVaultPasskeySignFailure.Locked,
        )
        assertNotDelivered(harness, context)
    }

    @Test
    fun vaultSwitchAfterBeginFailsClosed() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        val other = File(folder.root, "kdx11b-other.kdbx")
        other.writeBytes(Kdx11bFixture.writeSeed(folder, "kdx11b-source-other.kdbx").readBytes())
        harness.open(sourceFile = other)

        assertRejected(
            harness.service.sign(context, request()),
            ActiveVaultPasskeySignFailure.Locked,
        )
        assertNotDelivered(harness, context)
    }

    @Test
    fun requestCompletionCancellationAndTimeoutRejectLateSignatures() {
        val harness = Kdx11bHarness(folder)

        val completed = harness.begin()
        assertEquals(
            takagi.ru.monica.keepass.ActiveVaultRequestEndResult.Ended,
            harness.authority.completeRequest(completed.lease),
        )
        assertRejected(
            harness.service.sign(completed, request()),
            ActiveVaultPasskeySignFailure.RequestCompleted,
        )
        assertNotDelivered(harness, completed)

        val cancelled = harness.begin()
        assertEquals(
            takagi.ru.monica.keepass.ActiveVaultRequestEndResult.Ended,
            harness.authority.cancelRequest(cancelled.lease),
        )
        assertRejected(
            harness.service.sign(cancelled, request()),
            ActiveVaultPasskeySignFailure.RequestCancelled,
        )
        assertNotDelivered(harness, cancelled)

        val timedOut = harness.begin(ttlMillis = 1_000L)
        harness.clock.now += 60_000L
        assertRejected(
            harness.service.sign(timedOut, request()),
            ActiveVaultPasskeySignFailure.Expired,
        )
        assertNotDelivered(harness, timedOut)
    }

    @Test
    fun externalSourceRevisionChangeFailsClosed() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        harness.file.appendBytes(byteArrayOf(0))

        assertRejected(
            harness.service.sign(context, request()),
            ActiveVaultPasskeySignFailure.SourceChanged,
        )
        assertNotDelivered(harness, context)
    }

    @Test
    fun credentialIdentityMismatchIsRejected() {
        val harness = Kdx11bHarness(folder)
        val context = harness.begin()
        val wrongContext = ActiveVaultPasskeySignContext(
            lease = context.lease,
            descriptor = context.descriptor.copy(
                credentialId = Kdx11bFixture.credentialId("another-credential")
            ),
        )

        assertRejected(
            harness.service.sign(wrongContext, request()),
            ActiveVaultPasskeySignFailure.CredentialMismatch,
        )
        assertEquals(
            ActiveVaultPasskeySignFailure.CredentialMismatch,
            harness.service.revalidateBeforePublish(
                context,
                Kdx11bFixture.credentialId("another-credential"),
            ),
        )
        var delivered = false
        val failure = harness.service.publish(
            context,
            Kdx11bFixture.credentialId("another-credential"),
        ) {
            delivered = true
        }
        assertEquals(ActiveVaultPasskeySignFailure.CredentialMismatch, failure)
        assertFalse(delivered)
    }

    @Test
    fun readOnlySourceSignsWithoutChangingTheSourceOrStatistics() {
        val harness = Kdx11bHarness(folder, readOnly = true)
        val before = Kdx11bFixture.sha256(harness.file)
        val context = harness.begin()

        val beforeMaterial = readerMaterial(harness, context)
        assertEquals(0L, beforeMaterial.signCount)

        val signed = harness.service.sign(context, request())
            as? ActiveVaultPasskeySignResult.Signed
            ?: error("Expected Signed on a read-only source")
        assertSignatureVerifies(signed.assertion, Kdx11bFixture.seedDraft.publicKey)

        var delivered = false
        assertNull(harness.service.publish(context, signed.assertion.credentialId) {
            delivered = true
        })
        assertTrue(delivered)

        assertEquals(before, Kdx11bFixture.sha256(harness.file))
        val afterMaterial = readerMaterial(harness, context)
        assertEquals(0L, afterMaterial.signCount)
        assertEquals(beforeMaterial.credentialId, afterMaterial.credentialId)
        assertEquals(beforeMaterial.userId, afterMaterial.userId)
    }

    @Test
    fun signingSurfaceHasNoRoomStatisticsOrPrivateKeyPersistence() {
        val signing = projectFile(
            "app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeySigning.kt"
        ).readText()
        listOf(
            "PasswordDatabase",
            "passkeyDao",
            "PasskeyRepository",
            "PasskeyPrivateKeyStore",
            "SecurityManager",
            "updateUsage",
            "updateSignCount",
            "logAudit",
            "PasskeyValidationDiagnostics",
            "putProtectedString",
            "getProtectedString",
            "FileOutputStream",
            "Files.write",
            "android.util.Log",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultPasskeySigning.kt must not reference $forbidden",
                signing.contains(forbidden),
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
        assertTrue(auth.contains("ActiveVaultPasskeyBridge.beginSigning"))
        assertTrue(auth.contains("ActiveVaultPasskeyBridge.publish"))
        assertFalse(auth.contains("Active vault passkey signing is not enabled yet"))
        val activeBody = auth.substringAfter("private fun initializeActiveVaultAuthentication(")
            .substringBefore("private fun openMasterPassword(")
        listOf(
            "protectPasskey",
            "updateUsage",
            "logAudit",
            "recordPasskeyEvent",
            "PasskeyPrivateKeyStore",
            "passkeyDao",
            "PasskeyValidationDiagnostics",
        ).forEach { forbidden ->
            assertFalse(
                "active-vault authentication must not reference $forbidden",
                activeBody.contains(forbidden),
            )
        }
    }

    private fun readerMaterial(
        harness: Kdx11bHarness,
        context: ActiveVaultPasskeySignContext,
    ) = when (
        val read = ActiveVaultPasskeyReader(harness.authority)
            .material(context.lease, context.descriptor.uiKey)
    ) {
        is ActiveVaultReadResult.Success -> read.value
        is ActiveVaultReadResult.Failure -> error("Expected material, got ${read.failure}")
    }

    private fun assertRejected(
        result: ActiveVaultPasskeySignResult,
        expected: ActiveVaultPasskeySignFailure,
    ) {
        val rejected = result as? ActiveVaultPasskeySignResult.Rejected
            ?: error("Expected Rejected($expected), got $result")
        assertEquals(expected, rejected.failure)
    }

    private fun assertNotDelivered(
        harness: Kdx11bHarness,
        context: ActiveVaultPasskeySignContext,
    ) {
        var delivered = false
        val failure = harness.service.publish(context, context.descriptor.credentialId) {
            delivered = true
        }
        assertNotNull("late publication must fail closed", failure)
        assertFalse("late assertion must not be published", delivered)
    }

    private fun assertSignatureVerifies(
        assertion: ActiveVaultPasskeyAssertion,
        publicKeyBase64: String,
    ) {
        val publicKey = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64))
        )
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(assertion.authenticatorData + assertion.clientDataHash)
        }
        assertTrue("signature did not verify with the credential public key", verifier.verify(assertion.signature))
    }

    private fun projectFile(path: String): File {
        val moduleRoot = File(System.getProperty("user.dir"))
        val direct = File(moduleRoot, path)
        if (direct.isFile) return direct
        return File(moduleRoot.parentFile, path)
    }
}
