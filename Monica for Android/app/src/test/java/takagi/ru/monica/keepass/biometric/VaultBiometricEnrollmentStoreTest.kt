package takagi.ru.monica.keepass.biometric

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VaultBiometricEnrollmentStoreTest {

    private val application get() = RuntimeEnvironment.getApplication()
    private lateinit var store: VaultBiometricEnrollmentStore

    @Before
    fun setUp() {
        store = VaultBiometricEnrollmentStore(application)
        store.clearAll()
    }

    @Test
    fun unEnrolledDatabase_returnsFalse() {
        assertFalse(store.isEnrolled(100L))
        assertNull(store.getEnrollment(100L))
    }

    @Test
    fun saveAndGetEnrollment_storesCiphertextAndIv() {
        val dbId = 42L
        val iv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val ciphertext = byteArrayOf(99, 98, 97, 96, 95)
        val alias = "test_key_alias_42"

        store.saveEnrollment(
            databaseId = dbId,
            keyAlias = alias,
            iv = iv,
            ciphertext = ciphertext,
        )

        assertTrue(store.isEnrolled(dbId))
        val retrieved = store.getEnrollment(dbId)
        assertNotNull(retrieved)
        assertEquals(dbId, retrieved!!.databaseId)
        assertEquals(alias, retrieved.keyAlias)
        assertArrayEquals(iv, retrieved.iv)
        assertArrayEquals(ciphertext, retrieved.ciphertext)
        assertTrue(retrieved.enrolledAtMillis > 0L)
    }

    @Test
    fun saveAndGetEnrollment_withSourceIdAndVersion() {
        val dbId = 43L
        val iv = byteArrayOf(1, 2, 3)
        val ciphertext = byteArrayOf(4, 5, 6)
        val alias = "test_alias_43"
        val sourceId = "content://com.android.providers.media.documents/document/1234"

        store.saveEnrollment(
            databaseId = dbId,
            keyAlias = alias,
            iv = iv,
            ciphertext = ciphertext,
            sourceId = sourceId,
            version = VaultBiometricEnrollmentStore.VERSION_CURRENT,
        )

        val retrieved = store.getEnrollment(dbId)
        assertNotNull(retrieved)
        assertEquals(dbId, retrieved!!.databaseId)
        assertEquals(sourceId, retrieved.sourceId)
        assertEquals(VaultBiometricEnrollmentStore.VERSION_CURRENT, retrieved.version)
        assertEquals(alias, retrieved.keyAlias)
    }

    @Test
    fun clearEnrollment_removesOnlyTargetDatabase() {
        val db1 = 1L
        val db2 = 2L
        store.saveEnrollment(db1, "alias1", byteArrayOf(1), byteArrayOf(2))
        store.saveEnrollment(db2, "alias2", byteArrayOf(3), byteArrayOf(4))

        store.clearEnrollment(db1)

        assertFalse(store.isEnrolled(db1))
        assertNull(store.getEnrollment(db1))
        assertTrue(store.isEnrolled(db2))
        assertNotNull(store.getEnrollment(db2))
    }

    @Test
    fun clearAll_removesEverything() {
        store.saveEnrollment(1L, "a1", byteArrayOf(1), byteArrayOf(2))
        store.saveEnrollment(2L, "a2", byteArrayOf(3), byteArrayOf(4))

        store.clearAll()

        assertFalse(store.isEnrolled(1L))
        assertFalse(store.isEnrolled(2L))
    }
}
