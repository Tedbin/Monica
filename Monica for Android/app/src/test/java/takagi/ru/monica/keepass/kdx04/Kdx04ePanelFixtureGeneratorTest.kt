package takagi.ru.monica.keepass.kdx04

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.TimeData
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentData
import takagi.ru.monica.data.model.DocumentType

/**
 * One-off generator for the committed fictional KDX-04-E panel fixture.
 *
 * The fixture contains only invented OTP seeds, card numbers and document
 * values. It is written to the JVM resources and the instrumentation assets so
 * the real IME tests exercise the same bytes as the unit tests.
 */
class Kdx04ePanelFixtureGeneratorTest {
    @Test
    fun generatePanelFixture() {
        val bytes = buildPanelDatabase()

        val jvmDir = projectDirectory("app/src/test/resources/kdx04")
        val deviceDir = projectDirectory("app/src/androidTest/assets/kdx04")
        File(jvmDir, FIXTURE_NAME).writeBytes(bytes)
        File(deviceDir, FIXTURE_NAME).writeBytes(bytes)

        assertTrue(File(jvmDir, FIXTURE_NAME).length() > 0L)
        assertTrue(File(deviceDir, FIXTURE_NAME).length() > 0L)
    }

    private fun buildPanelDatabase(): ByteArray {
        val random = FixtureRandom(seed = 0x4b4458303445L)
        val base = KeePassDatabase.Ver4x.create(
            rootName = "KDX02 Root",
            meta = Meta(
                generator = "Monica KDX-04-E2 fixture",
                name = "KDX02 panel fixture",
                settingsChanged = fixtureInstant,
                nameChanged = fixtureInstant,
                descriptionChanged = fixtureInstant,
                defaultUserChanged = fixtureInstant,
            ),
            credentials = Credentials.from(EncryptedValue.fromString(PASSWORD)),
            random = random,
        )
        val database = base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(
                    rounds = 100U,
                    seed = ByteArray(32) { index -> (index + 5).toByte() }.toByteString(),
                ),
            ),
            content = base.content.copy(
                group = base.content.group.copy(
                    uuid = UUID.nameUUIDFromBytes("kdx04e2-root".toByteArray()),
                    times = fixtureTime(),
                    entries = listOf(
                        otpEntry(
                            title = OTP_TITLE,
                            userName = "KDX02_OTP_USER_ALPHA",
                            seed = "JBSWY3DPEHPK3PXP",
                            favorite = true,
                        ),
                        otpEntry(
                            title = OTP_SECOND_TITLE,
                            userName = "KDX02_OTP_USER_BETA",
                            seed = "KRSXG5CTMVRXEZLUKN2XAZLSKNSWG4TFOQ",
                            favorite = false,
                        ),
                        hotpEntry(),
                        bankCardEntry(),
                        documentEntry(),
                        noteEntry(),
                    ),
                ),
            ),
        )
        return java.io.ByteArrayOutputStream().use { output ->
            database.encode(output, random = random)
            output.toByteArray()
        }
    }

    private fun otpEntry(
        title: String,
        userName: String,
        seed: String,
        favorite: Boolean,
    ): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx02:$title".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(title),
            "UserName" to EntryValue.Plain(userName),
            "URL" to EntryValue.Plain("https://example.invalid/kdx02-otp"),
            "TOTP Seed" to EntryValue.Encrypted(EncryptedValue.fromString(seed)),
            "TOTP Settings" to EntryValue.Plain("30;6"),
            "MonicaIsFavorite" to EntryValue.Plain(favorite.toString()),
        ),
    )

    private fun hotpEntry(): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx02:$HOTP_TITLE".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(HOTP_TITLE),
            "UserName" to EntryValue.Plain("KDX02_OTP_USER_HOTP"),
            "TOTP Seed" to EntryValue.Encrypted(EncryptedValue.fromString("JBSWY3DPEHPK3PXP")),
            "OTP Type" to EntryValue.Plain("HOTP"),
            "HOTP Counter" to EntryValue.Plain("0"),
        ),
    )

    private fun bankCardEntry(): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx02:$CARD_TITLE".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(CARD_TITLE),
            "MonicaItemType" to EntryValue.Plain("BANK_CARD"),
            "Card Number" to EntryValue.Encrypted(EncryptedValue.fromString(CARD_NUMBER)),
            "Card Holder" to EntryValue.Plain("KDX02 CARD HOLDER"),
            "Expiry Month" to EntryValue.Plain("12"),
            "Expiry Year" to EntryValue.Plain("2030"),
            "Card CVV" to EntryValue.Encrypted(EncryptedValue.fromString(CARD_CVV)),
            "Bank Name" to EntryValue.Plain("KDX02 Bank"),
            "Card Type" to EntryValue.Plain("CREDIT"),
        ),
    )

    private fun documentEntry(): Entry {
        val data = DocumentData(
            documentType = DocumentType.PASSPORT,
            documentNumber = DOCUMENT_NUMBER,
            fullName = "KDX02 DOC HOLDER",
            issuedBy = "KDX02 Authority",
            expiryDate = "2030-12-31",
            nationality = "KDX",
        )
        return Entry(
            uuid = UUID.nameUUIDFromBytes("kdx02:$DOCUMENT_TITLE".toByteArray()),
            times = fixtureTime(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(DOCUMENT_TITLE),
                "MonicaItemType" to EntryValue.Plain("DOCUMENT"),
                "MonicaItemData" to EntryValue.Encrypted(
                    EncryptedValue.fromString(CardWalletDataCodec.encodeDocumentData(data)),
                ),
            ),
        )
    }

    private fun noteEntry(): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx02:$NOTE_TITLE".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(NOTE_TITLE),
            "MonicaItemType" to EntryValue.Plain("NOTE"),
            "Notes" to EntryValue.Plain("KDX02_NOTE_BODY_MUST_NOT_APPEAR"),
        ),
    )

    private fun fixtureTime(): TimeData = TimeData(
        creationTime = fixtureInstant,
        lastAccessTime = fixtureInstant,
        lastModificationTime = fixtureInstant,
        locationChanged = fixtureInstant,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private class FixtureRandom(seed: Long) : SecureRandom() {
        private var state = seed

        override fun nextBytes(bytes: ByteArray) {
            for (index in bytes.indices) {
                state = state * 6364136223846793005L + 1442695040888963407L
                bytes[index] = (state ushr 56).toByte()
            }
        }
    }

    private fun projectDirectory(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project directory: $relativePath")
    }

    companion object {
        const val FIXTURE_NAME = "panels.kdbx"
        const val PASSWORD = "kdx02-password-fixture"
        const val OTP_TITLE = "KDX02_OTP_ALPHA"
        const val OTP_SECOND_TITLE = "KDX02_OTP_BETA"
        const val HOTP_TITLE = "KDX02_OTP_HOTP"
        const val CARD_TITLE = "KDX02_CARD_ALPHA"
        const val CARD_NUMBER = "4242424242424242"
        const val CARD_CVV = "123"
        const val DOCUMENT_TITLE = "KDX02_DOC_ALPHA"
        const val DOCUMENT_NUMBER = "P-KDX02-0001"
        const val NOTE_TITLE = "KDX02_NOTE_ONLY"

        private val fixtureInstant: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
