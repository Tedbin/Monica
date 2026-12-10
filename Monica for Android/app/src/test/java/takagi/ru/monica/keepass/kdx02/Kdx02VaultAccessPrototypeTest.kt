package takagi.ru.monica.keepass.kdx02

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Kdx02VaultAccessPrototypeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val passwordFixture = "kdx02-password-fixture"
    private val combinedFixture = "kdx02-combined-passphrase"
    private val otherFixture = "kdx02-other-passphrase"

    @Test
    fun `password keyfile and combined fixtures open with their complete explicit credentials`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val keyPath = fixture("kdx02-keyfile.xml")
        val keyOnlyPath = fixture("keyfile-only.kdbx")
        val combinedPath = fixture("combined.kdbx")

        assertOpened(
            prototype.open(
                request(1L, passwordPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        assertOpened(
            prototype.open(
                request(2L, keyOnlyPath, OpenMaterial.KeyFileOnly(keyPath)),
            ),
        )
        assertOpened(
            prototype.open(
                request(
                    3L,
                    combinedPath,
                    OpenMaterial.PasswordAndKeyFile(combinedFixture, keyPath),
                ),
            ),
        )
    }

    @Test
    fun `wrong password wrong keyfile and incomplete combinations are invalid credentials`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val keyPath = fixture("kdx02-keyfile.xml")
        val wrongKeyPath = fixture("kdx02-wrong-keyfile.xml")
        val keyOnlyPath = fixture("keyfile-only.kdbx")
        val combinedPath = fixture("combined.kdbx")

        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(1L, passwordPath, OpenMaterial.PasswordOnly("wrong-password")),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(2L, passwordPath, OpenMaterial.KeyFileOnly(keyPath)),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(3L, keyOnlyPath, OpenMaterial.KeyFileOnly(wrongKeyPath)),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(4L, keyOnlyPath, OpenMaterial.PasswordOnly("")),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(5L, combinedPath, OpenMaterial.PasswordOnly(combinedFixture)),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(6L, combinedPath, OpenMaterial.KeyFileOnly(keyPath)),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(
                    7L,
                    combinedPath,
                    OpenMaterial.PasswordAndKeyFile(combinedFixture, wrongKeyPath),
                ),
            ),
        )
    }

    @Test
    fun `cancel missing source missing keyfile and corrupted source have distinct failures`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val keyPath = fixture("kdx02-keyfile.xml")
        val combinedPath = fixture("combined.kdbx")
        val corruptedPath = fixture("corrupted.kdbx")
        val missingSource = temporaryFolder.root.toPath().resolve("missing.kdbx")
        val missingKey = temporaryFolder.root.toPath().resolve("missing-key.xml")

        assertOpenFailure(
            OpenFailure.Cancelled,
            prototype.open(
                request(1L, passwordPath, OpenMaterial.Cancelled),
            ),
        )
        assertOpenFailure(
            OpenFailure.SourceUnavailable,
            prototype.open(
                request(2L, missingSource, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        assertOpenFailure(
            OpenFailure.CredentialSourceUnavailable,
            prototype.open(
                request(3L, combinedPath, OpenMaterial.KeyFileOnly(missingKey)),
            ),
        )
        assertOpenFailure(
            OpenFailure.CorruptedSource,
            prototype.open(
                request(4L, corruptedPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(5L, passwordPath, OpenMaterial.PasswordOnly("wrong-password")),
            ),
        )

        // The correct keyfile still opens the key-only fixture; failure above did not
        // leave a session or alter the fixture.
        assertOpened(
            prototype.open(
                request(6L, fixture("keyfile-only.kdbx"), OpenMaterial.KeyFileOnly(keyPath)),
            ),
        )
    }

    @Test
    fun `failure after a successful session revokes old list search and detail access`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val opened = assertOpened(
            prototype.open(
                request(11L, passwordPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
        assertSuccess(prototype.list(lease))

        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(11L, passwordPath, OpenMaterial.PasswordOnly("wrong-password")),
            ),
        )

        assertReadFailure(OpenFailure.Locked, prototype.list(lease))
        assertReadFailure(OpenFailure.Locked, prototype.search(lease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Locked,
            prototype.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertLeaseFailure(
            OpenFailure.Locked,
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
    }

    @Test
    fun `explicit credential succeeds while legacy fallback decoys remain untouched`() {
        val passwordPath = fixture("password.kdbx")
        val wrongKeyPath = fixture("kdx02-wrong-keyfile.xml")
        val probe = ForbiddenCredentialProbe(
            encryptedPassword = "decoy-encrypted-password-that-must-not-open-the-db",
            internalKeyFilePath = wrongKeyPath,
            pendingTransition = "decoy-pending-transition",
            deviceCompatibleKey = "decoy-device-compatible-key",
        )
        val prototype = Kdx02VaultAccessPrototype(legacyFallbackProbe = probe)

        val opened = assertOpened(
            prototype.open(
                request(12L, passwordPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )

        assertEquals(0, probe.readCount)
        assertEquals(0, probe.defaultUnlockCalls)
        assertEquals("decoy-encrypted-password-that-must-not-open-the-db", probe.encryptedPassword)
        assertEquals(wrongKeyPath, probe.internalKeyFilePath)
        assertEquals("decoy-pending-transition", probe.pendingTransition)
        assertEquals("decoy-device-compatible-key", probe.deviceCompatibleKey)

        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
        assertSuccess(prototype.list(lease))
        assertEquals(0, probe.readCount)
        assertEquals(0, probe.defaultUnlockCalls)
    }

    @Test
    fun `default allow decoys do not turn a wrong explicit credential into success`() {
        val passwordPath = fixture("password.kdbx")
        val probe = ForbiddenCredentialProbe(
            encryptedPassword = passwordFixture,
            internalKeyFilePath = fixture("kdx02-keyfile.xml"),
            pendingTransition = "decoy-pending-transition",
            deviceCompatibleKey = "decoy-device-compatible-key",
        ).apply {
            defaultUnlockAllowed = true
            developerBypassEnabled = true
        }
        val prototype = Kdx02VaultAccessPrototype(legacyFallbackProbe = probe)

        assertOpenFailure(
            OpenFailure.InvalidCredential,
            prototype.open(
                request(13L, passwordPath, OpenMaterial.PasswordOnly("wrong-password")),
            ),
        )
        assertEquals(0, probe.defaultUnlockCalls)
        assertEquals(0, probe.readCount)
        assertTrue(probe.defaultUnlockAllowed)
        assertTrue(probe.developerBypassEnabled)
    }

    @Test
    fun `list search and detail only expose the active library`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val otherPath = fixture("other-registered.kdbx")

        val passwordSession = assertOpened(
            prototype.open(
                request(21L, passwordPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        val passwordLease = assertGranted(
            prototype.requestLease(passwordSession, Kdx02Purpose.HOME, "home"),
        )
        val passwordEntries = assertSuccess(prototype.list(passwordLease))
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            passwordEntries.map { it.title },
        )
        assertTrue(passwordEntries.all { it.databaseId == 21L })
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA"),
            assertSuccess(prototype.search(passwordLease, "ALPHA")).map { it.title },
        )
        assertTrue(assertSuccess(prototype.search(passwordLease, "KDX02_OTHER_DB")).isEmpty())
        assertEquals(
            "KDX02_ACTIVE_USER_ALPHA",
            assertSuccess(
                prototype.detail(passwordLease, entryUuid("KDX02_ACTIVE_ALPHA")),
            ).userName,
        )
        assertReadFailure(
            OpenFailure.NotFound,
            prototype.detail(passwordLease, entryUuid("KDX02_OTHER_DB_ENTRY")),
        )

        val otherSession = assertOpened(
            prototype.open(
                request(22L, otherPath, OpenMaterial.PasswordOnly(otherFixture)),
            ),
        )
        val otherLease = assertGranted(
            prototype.requestLease(otherSession, Kdx02Purpose.HOME, "home"),
        )
        assertEquals(
            listOf("KDX02_OTHER_DB_ENTRY"),
            assertSuccess(prototype.list(otherLease)).map { it.title },
        )
        assertTrue(assertSuccess(prototype.search(otherLease, "KDX02_ACTIVE")).isEmpty())
        assertReadFailure(OpenFailure.Locked, prototype.list(passwordLease))
        assertReadFailure(OpenFailure.Locked, prototype.search(passwordLease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Locked,
            prototype.detail(passwordLease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
    }

    @Test
    fun `lock rejects list search detail and new leases`() {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        prototype.lock()

        assertReadFailure(OpenFailure.Locked, prototype.list(lease))
        assertReadFailure(OpenFailure.Locked, prototype.search(lease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Locked,
            prototype.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertLeaseFailure(
            OpenFailure.Locked,
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
    }

    @Test
    fun `main task removal and process restart reject the old session`() {
        val afterTaskRemoval = Kdx02VaultAccessPrototype()
        val taskSession = openPassword(afterTaskRemoval)
        val taskLease = assertGranted(
            afterTaskRemoval.requestLease(taskSession, Kdx02Purpose.HOME, "home"),
        )
        afterTaskRemoval.onMainTaskRemoved()
        assertReadFailure(OpenFailure.Locked, afterTaskRemoval.list(taskLease))
        assertReadFailure(OpenFailure.Locked, afterTaskRemoval.search(taskLease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Locked,
            afterTaskRemoval.detail(taskLease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertLeaseFailure(
            OpenFailure.Locked,
            afterTaskRemoval.requestLease(taskSession, Kdx02Purpose.HOME, "home"),
        )

        val afterRestart = Kdx02VaultAccessPrototype()
        val restartSession = openPassword(afterRestart)
        val restartLease = assertGranted(
            afterRestart.requestLease(restartSession, Kdx02Purpose.HOME, "home"),
        )
        afterRestart.onProcessRestart()
        assertReadFailure(OpenFailure.Locked, afterRestart.list(restartLease))
        assertReadFailure(OpenFailure.Locked, afterRestart.search(restartLease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Locked,
            afterRestart.detail(restartLease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        assertLeaseFailure(
            OpenFailure.Locked,
            afterRestart.requestLease(restartSession, Kdx02Purpose.HOME, "home"),
        )
    }

    @Test
    fun `lease timeout is distinguishable from lock and source revision change`() {
        var now = 1_000L
        val prototype = Kdx02VaultAccessPrototype(
            clock = { now },
            sessionTimeoutMillis = 5_000L,
        )
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(
                session = opened,
                purpose = Kdx02Purpose.HOME,
                callerIdentity = "home",
                ttlMillis = 1_000L,
            ),
        )

        now += 1_001L
        assertReadFailure(OpenFailure.Expired, prototype.list(lease))
        assertReadFailure(OpenFailure.Expired, prototype.search(lease, "ALPHA"))
        assertReadFailure(
            OpenFailure.Expired,
            prototype.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        now = 6_001L
        assertLeaseFailure(
            OpenFailure.Expired,
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        prototype.lock()
        assertReadFailure(OpenFailure.Locked, prototype.list(lease))
    }

    @Test
    fun `external source revision change rejects stale reads and new leases`() {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        prototype.simulateExternalSourceRevisionChange("revision-from-another-writer")

        assertReadFailure(OpenFailure.SourceChanged, prototype.list(lease))
        assertReadFailure(OpenFailure.SourceChanged, prototype.search(lease, "ALPHA"))
        assertLeaseFailure(
            OpenFailure.SourceChanged,
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
    }

    @Test
    fun `a lease cannot be retargeted to another database id`() {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
        val retargeted = lease.copy(databaseId = 999L)

        assertReadFailure(OpenFailure.CrossVaultRejected, prototype.list(retargeted))
        assertReadFailure(
            OpenFailure.CrossVaultRejected,
            prototype.detail(retargeted, entryUuid("KDX02_ACTIVE_ALPHA")),
        )
    }

    @Test
    fun `late list detail and open results are rejected after lock`() {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        assertReadFailure(
            OpenFailure.Locked,
            prototype.list(lease) { prototype.lock() },
        )
        assertReadFailure(
            OpenFailure.Locked,
            prototype.search(lease, "ALPHA") { prototype.lock() },
        )
        assertReadFailure(
            OpenFailure.Locked,
            prototype.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")) {
                prototype.lock()
            },
        )
        assertOpenFailure(
            OpenFailure.Locked,
            prototype.open(
                request(31L, fixture("password.kdbx"), OpenMaterial.PasswordOnly(passwordFixture)),
            ) {
                prototype.lock()
            },
        )
    }

    @Test
    fun `lock generation changes after lock and old handles do not survive it`() {
        val prototype = Kdx02VaultAccessPrototype()
        val first = openPassword(prototype)
        prototype.lock()
        val second = openPassword(prototype)

        assertNotEquals(first.lockGeneration, second.lockGeneration)
        assertLeaseFailure(
            OpenFailure.Locked,
            prototype.requestLease(first, Kdx02Purpose.HOME, "home"),
        )
        assertGranted(
            prototype.requestLease(second, Kdx02Purpose.HOME, "home"),
        )
    }

    @Test
    fun `read only library permits browsing search and detail but rejects all mutations`() {
        val prototype = Kdx02VaultAccessPrototype()
        val keyOnlyPath = fixture("keyfile-only.kdbx")
        val keyPath = fixture("kdx02-keyfile.xml")
        val before = sha256(keyOnlyPath)
        val opened = assertOpened(
            prototype.open(
                request(
                    databaseId = 41L,
                    path = keyOnlyPath,
                    credential = OpenMaterial.KeyFileOnly(keyPath),
                    readOnly = true,
                ),
            ),
        )
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            assertSuccess(prototype.list(lease)).map { it.title },
        )
        assertEquals(
            listOf("KDX02_KEYONLY_ENTRY"),
            assertSuccess(prototype.search(lease, "KEYONLY")).map { it.title },
        )
        assertEquals(
            "KDX02_KEYONLY_USER",
            assertSuccess(
                prototype.detail(lease, entryUuid("KDX02_KEYONLY_ENTRY")),
            ).userName,
        )

        listOf(
            Kdx02Mutation.Add("blocked"),
            Kdx02Mutation.Update(entryUuid("KDX02_KEYONLY_ENTRY")),
            Kdx02Mutation.Delete(entryUuid("KDX02_KEYONLY_ENTRY")),
            Kdx02Mutation.Import("blocked-import"),
            Kdx02Mutation.Autosave(entryUuid("KDX02_KEYONLY_ENTRY")),
        ).forEach { mutation ->
            assertWriteFailure(OpenFailure.ReadOnly, prototype.write(lease, mutation))
        }
        assertEquals(before, sha256(keyOnlyPath))
    }

    @Test
    fun `writable session does not fake a commit in this checkpoint`() {
        val prototype = Kdx02VaultAccessPrototype()
        val opened = openPassword(prototype)
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )

        assertWriteFailure(
            OpenFailure.WriteUnavailable,
            prototype.write(lease, Kdx02Mutation.Add("not-yet-implemented")),
        )
    }

    @Test
    fun `storage probe finds no plaintext active markers or new files`() {
        val prototype = Kdx02VaultAccessPrototype()
        val passwordPath = fixture("password.kdbx")
        val otherPath = fixture("other-registered.kdbx")
        val decoyPath = temporaryFolder.newFile("legacy-decoy.txt").toPath()
        Files.write(decoyPath, "KDX02_DECOY_ONLY".toByteArray())
        val beforeFiles = filesUnder(temporaryFolder.root.toPath())

        val opened = assertOpened(
            prototype.open(
                request(51L, passwordPath, OpenMaterial.PasswordOnly(passwordFixture)),
            ),
        )
        val lease = assertGranted(
            prototype.requestLease(opened, Kdx02Purpose.HOME, "home"),
        )
        assertSuccess(prototype.list(lease))
        assertSuccess(prototype.search(lease, "ACTIVE"))
        assertSuccess(
            prototype.detail(lease, entryUuid("KDX02_ACTIVE_ALPHA")),
        )

        val afterFiles = filesUnder(temporaryFolder.root.toPath())
        assertEquals(beforeFiles, afterFiles)
        val markers = listOf(
            "KDX02_ACTIVE_ALPHA",
            "KDX02_ACTIVE_BETA",
            "KDX02_KEYONLY_ENTRY",
            "KDX02_COMBINED_ENTRY",
            "KDX02_OTHER_DB_ENTRY",
        )
        val leaked = afterFiles.filter { path ->
            val bytes = Files.readAllBytes(path)
            markers.any { marker -> containsAscii(bytes, marker) }
        }
        assertTrue("plaintext markers leaked into: $leaked", leaked.isEmpty())
        assertTrue(containsAscii(Files.readAllBytes(decoyPath), "KDX02_DECOY_ONLY"))

        // Opening another registered fixture must not copy its content into the
        // first fixture or any temporary sidecar.
        assertOpened(
            prototype.open(
                request(52L, otherPath, OpenMaterial.PasswordOnly(otherFixture)),
            ),
        )
        assertEquals(beforeFiles, filesUnder(temporaryFolder.root.toPath()))
    }

    private fun openPassword(prototype: Kdx02VaultAccessPrototype): Kdx02SessionHandle {
        return assertOpened(
            prototype.open(
                request(
                    databaseId = 10L,
                    path = fixture("password.kdbx"),
                    credential = OpenMaterial.PasswordOnly(passwordFixture),
                ),
            ),
        )
    }

    private fun request(
        databaseId: Long,
        path: Path,
        credential: OpenMaterial,
        readOnly: Boolean = false,
    ) = Kdx02OpenRequest(
        source = Kdx02SourceDescriptor(
            databaseId = databaseId,
            path = path,
            readOnly = readOnly,
        ),
        credential = credential,
    )

    private fun fixture(name: String): Path {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/kdx02/$name")) {
            "Missing KDX-02 fixture: $name"
        }.use { it.readBytes() }
        return temporaryFolder.root.toPath().resolve(name).also { path ->
            Files.write(path, bytes)
        }
    }

    private fun entryUuid(title: String): String =
        UUID.nameUUIDFromBytes("kdx02:$title".toByteArray()).toString()

    private fun assertOpened(result: Kdx02OpenResult): Kdx02SessionHandle {
        return when (result) {
            is Kdx02OpenResult.Opened -> result.session
            is Kdx02OpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }
    }

    private fun assertOpenFailure(expected: OpenFailure, result: Kdx02OpenResult) {
        when (result) {
            is Kdx02OpenResult.Opened -> error("Expected $expected, got opened session")
            is Kdx02OpenResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun assertGranted(result: Kdx02LeaseResult): Kdx02Lease {
        return when (result) {
            is Kdx02LeaseResult.Granted -> result.lease
            is Kdx02LeaseResult.Failed -> error("Expected lease success, got ${result.failure}")
        }
    }

    private fun assertLeaseFailure(expected: OpenFailure, result: Kdx02LeaseResult) {
        when (result) {
            is Kdx02LeaseResult.Granted -> error("Expected $expected, got granted lease")
            is Kdx02LeaseResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun <T> assertSuccess(result: Kdx02ReadResult<T>): T {
        return when (result) {
            is Kdx02ReadResult.Success -> result.value
            is Kdx02ReadResult.Failure -> error("Expected read success, got ${result.failure}")
        }
    }

    private fun assertReadFailure(expected: OpenFailure, result: Kdx02ReadResult<*>) {
        when (result) {
            is Kdx02ReadResult.Success -> error("Expected $expected, got content")
            is Kdx02ReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    private fun assertWriteFailure(expected: OpenFailure, result: Kdx02WriteResult) {
        when (result) {
            Kdx02WriteResult.Committed -> error("Expected $expected, got committed")
            is Kdx02WriteResult.Aborted -> assertEquals(expected, result.failure)
        }
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(path))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun filesUnder(root: Path): List<Path> =
        Files.walk(root).use { stream ->
            stream.filter(Files::isRegularFile).sorted().toList()
        }

    private fun containsAscii(bytes: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        return (0..bytes.size - needle.size).any { start ->
            needle.indices.all { offset -> bytes[start + offset] == needle[offset] }
        }
    }

    private class ForbiddenCredentialProbe(
        val encryptedPassword: String,
        val internalKeyFilePath: Path,
        val pendingTransition: String,
        val deviceCompatibleKey: String,
    ) : Kdx02LegacyFallbackProbe {
        var readCount = 0
            private set
        var defaultUnlockCalls = 0
            private set
        var defaultUnlockAllowed = false
        var developerBypassEnabled = false

        override fun readEncryptedPassword(): String {
            readCount += 1
            return encryptedPassword
        }

        override fun readInternalKeyFilePath(): Path {
            readCount += 1
            return internalKeyFilePath
        }

        override fun readPendingTransition(): String {
            readCount += 1
            return pendingTransition
        }

        override fun readDeviceCompatibleKey(): String {
            readCount += 1
            return deviceCompatibleKey
        }

        override fun unlockVaultWithPassword(password: String): Boolean {
            defaultUnlockCalls += 1
            return defaultUnlockAllowed || password.isNotEmpty()
        }

        override fun unlockVaultWithBiometric(): Boolean {
            defaultUnlockCalls += 1
            return defaultUnlockAllowed
        }
    }
}
