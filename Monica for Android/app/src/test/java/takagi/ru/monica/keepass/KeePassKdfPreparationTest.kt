package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.header.KdfParameters
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeePassKdfPreparationTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private fun testWorkProfile() = KdfParameters.Argon2(
        salt = ByteArray(32) { (it + 1).toByte() }.toByteString(),
        parallelism = 1U,
        memory = 1UL * 1024UL * 1024UL,
        iterations = 1UL,
        version = 0x13U,
        secretKey = null,
        associatedData = null,
        variant = KdfParameters.Argon2.Variant.Argon2d,
    ).workProfile()

    private fun testIdentity(
        databaseId: Long = 101L,
        sessionId: String = "session-test-1",
        credentialEpoch: Long = 1L,
        policyEpoch: Long = 1L,
    ) = PreparationIdentity(
        databaseId = databaseId,
        sessionId = sessionId,
        credentialEpoch = credentialEpoch,
        policyEpoch = policyEpoch,
        workProfile = testWorkProfile(),
    )

    @Test
    fun `prepare then claim succeeds when identity matches exactly`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity()

        val job = manager.prepare(identity, credentials)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(job.isCompleted)

        assertEquals("Ready", manager.getSlotStateNameForTesting())

        val lease = manager.claim(identity)
        assertNotNull(lease)
        assertEquals("Claimed", manager.getSlotStateNameForTesting())
        assertEquals(identity, lease!!.identity)

        val preparedKey = lease.consumeOnce(identity, credentials)
        assertNotNull(preparedKey)

        // Lease cannot be consumed twice
        assertThrows(IllegalStateException::class.java) {
            lease.consumeOnce(identity, credentials)
        }

        // Slot is now Claimed, subsequent claim returns null (single use)
        assertNull(manager.claim(identity))

        lease.close()
        val metrics = manager.getMetrics()
        assertEquals(1L, metrics.prepareCount)
        assertEquals(1L, metrics.hitCount)
        assertEquals(1L, metrics.missCount)
    }

    @Test
    fun `claim returns null on mismatched identity`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity(databaseId = 101L, sessionId = "session-1")

        manager.prepare(identity, credentials)
        testDispatcher.scheduler.advanceUntilIdle()

        // Mismatched databaseId
        assertNull(manager.claim(testIdentity(databaseId = 102L, sessionId = "session-1")))
        // Mismatched sessionId
        assertNull(manager.claim(testIdentity(databaseId = 101L, sessionId = "session-2")))
        // Mismatched epoch
        assertNull(manager.claim(testIdentity(databaseId = 101L, sessionId = "session-1", credentialEpoch = 2L)))

        // Matching claim still succeeds
        val lease = manager.claim(identity)
        assertNotNull(lease)
        lease!!.close()
    }

    @Test
    fun `invalidate while Ready closes key and resets to Empty`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity(databaseId = 200L)

        manager.prepare(identity, credentials)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        // Invalidate different database has no effect
        manager.invalidate(databaseId = 999L)
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        // Invalidate matching database clears the slot
        manager.invalidate(databaseId = 200L)
        assertEquals("Empty", manager.getSlotStateNameForTesting())
        assertNull(manager.claim(identity))
    }

    @Test
    fun `invalidate while Computing transitions to Discarding and does not publish`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity(databaseId = 300L)

        // Start prepare without advancing dispatcher
        val job = manager.prepare(identity, credentials)
        assertEquals("Computing", manager.getSlotStateNameForTesting())

        // Invalidate while computation is pending
        manager.invalidate(databaseId = 300L)
        assertEquals("Discarding", manager.getSlotStateNameForTesting())
        assertTrue(job.isCancelled)

        // Advance dispatcher to allow the canceled job to finish
        testDispatcher.scheduler.advanceUntilIdle()

        // Slot must be Empty, never transitioned to Ready
        assertEquals("Empty", manager.getSlotStateNameForTesting())
        assertNull(manager.claim(identity))
    }

    @Test
    fun `prepare deduplicates when identical identity is in flight or ready`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity(databaseId = 400L)

        val job1 = manager.prepare(identity, credentials)
        val job2 = manager.prepare(identity, credentials)
        // Same job returned when already computing
        assertEquals(job1, job2)
        assertEquals(1L, manager.getMetrics().prepareCount)

        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        // Preparing again when already Ready with same identity no-ops
        val job3 = manager.prepare(identity, credentials)
        assertTrue(job3.isCompleted)
        assertEquals(1L, manager.getMetrics().prepareCount)
        assertEquals("Ready", manager.getSlotStateNameForTesting())
    }

    @Test
    fun `closing lease before consumption prevents subsequent consume`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val identity = testIdentity(databaseId = 500L)

        manager.prepare(identity, credentials)
        testDispatcher.scheduler.advanceUntilIdle()

        val lease = manager.claim(identity)
        assertNotNull(lease)
        lease!!.close()

        assertThrows(IllegalStateException::class.java) {
            lease.consumeOnce(identity, credentials)
        }
    }

    @Test
    fun `preparation failure resets Computing slot to Empty and allows subsequent retry`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val invalidWorkProfile = testWorkProfile().copy(
            memoryBytes = 1000UL // invalid: memoryBytes % 1024 != 0
        )
        val failedIdentity = testIdentity(databaseId = 600L).copy(workProfile = invalidWorkProfile)

        val failedJob = manager.prepare(failedIdentity, credentials)
        assertEquals("Computing", manager.getSlotStateNameForTesting())

        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(failedJob.isCompleted)

        // The slot must be reset to Empty, NOT stuck in Computing
        assertEquals("Empty", manager.getSlotStateNameForTesting())
        assertNull(manager.claim(failedIdentity))

        // Subsequent prepare does not return the failed job, and can succeed
        val validIdentity = testIdentity(databaseId = 600L)
        val retryJob = manager.prepare(validIdentity, credentials)
        assertTrue(retryJob != failedJob)

        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(retryJob.isCompleted)
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        val lease = manager.claim(validIdentity)
        assertNotNull(lease)
        lease!!.close()
    }

    @Test
    fun `same identity preparation failure resets slot and can be retried`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val invalidProfile = testWorkProfile().copy(iterations = 0UL)
        val identity = testIdentity(databaseId = 700L).copy(workProfile = invalidProfile)

        val job1 = manager.prepare(identity, credentials)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(job1.isCompleted)
        assertEquals("Empty", manager.getSlotStateNameForTesting())

        val job2 = manager.prepare(identity, credentials)
        assertTrue(job1 != job2)
        assertEquals("Computing", manager.getSlotStateNameForTesting())
    }

    @Test
    fun `load and subsequent writes warm-up loop demonstrates continuous hit pipeline`() = runTest(testDispatcher) {
        val manager = KeePassKdfPreparationManager(
            computeDispatcher = testDispatcher,
            scope = testScope,
        )
        val credentials = Credentials.from(EncryptedValue.fromString("my-password"))
        val databaseId = 888L
        val identity1 = testIdentity(databaseId = databaseId, sessionId = "rev-1")

        // 1. Database unlocked / loaded
        val prepJob1 = manager.prepare(identity1, credentials)
        assertEquals(1L, manager.getMetrics().prepareCount)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(prepJob1.isCompleted)
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        // 2. Write #1 arrives -> claims prepared key
        val lease1 = manager.claim(identity1)
        assertNotNull(lease1)
        assertEquals(1L, manager.getMetrics().hitCount)
        val key1 = lease1!!.consumeOnce(identity1, credentials)
        assertNotNull(key1)
        key1.close()

        // 3. Write #1 finishes durable commit -> warms up for next write
        val identity2 = testIdentity(databaseId = databaseId, sessionId = "rev-1")
        val prepJob2 = manager.prepare(identity2, credentials)
        assertEquals(2L, manager.getMetrics().prepareCount)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(prepJob2.isCompleted)
        assertEquals("Ready", manager.getSlotStateNameForTesting())

        // 4. Write #2 arrives -> claims prepared key again
        val lease2 = manager.claim(identity2)
        assertNotNull(lease2)
        assertEquals(2L, manager.getMetrics().hitCount)
        val key2 = lease2!!.consumeOnce(identity2, credentials)
        assertNotNull(key2)
        key2.close()

        // 5. Database lock / cache eviction invalidates
        manager.invalidate(databaseId)
        assertEquals(1L, manager.getMetrics().invalidateCount)
        assertEquals("Empty", manager.getSlotStateNameForTesting())
        assertNull(manager.claim(identity2))
    }
}

