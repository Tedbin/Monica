package takagi.ru.monica.keepass

import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.Argon2Kdf
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.UUID
import kotlin.math.ceil
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.BuildConfig
import takagi.ru.monica.data.KeePassCipherAlgorithm
import takagi.ru.monica.rustcore.RustKeePassArgon2Core
import takagi.ru.monica.utils.KeePassCodecSupport

@RunWith(AndroidJUnit4::class)
class Task04cKdfCipherBenchmarkTest {
    private var providerCalls = 0
    private var nativeHits = 0

    @Test
    fun benchmarkRequiredKdfAndCipherProfilesOnPhysicalArm64() {
        assertEquals("arm64-v8a", Build.SUPPORTED_ABIS.first())
        assertTrue("Emulator model is not physical evidence", !Build.MODEL.contains("sdk_gphone"))
        Log.i(TAG, "BEGIN git=${BuildConfig.GIT_SHA} model=${Build.MODEL} abi=${Build.SUPPORTED_ABIS.first()} sdk=${Build.VERSION.SDK_INT} samples=$SAMPLES")

        val password = ByteArray(32) { (it + 1).toByte() }
        val salt = ByteArray(32) { (it + 33).toByte() }
        try {
            profiles().forEach { profile ->
                val expected = derive(profile, password, salt, Backend.FORCED_FALLBACK)
                val production = derive(profile, password, salt, Backend.PRODUCTION)
                assertArrayEquals("Production/fallback mismatch for ${profile.name}", expected, production)
                Log.i(
                    TAG,
                    "PARAMETER_CHECK profile=${profile.name} backend=${profile.expectedBackend} " +
                        "nativeCalls=$providerCalls nativeHits=$nativeHits digest=${production.toHex()}",
                )

                derive(profile, password, salt, Backend.PRODUCTION)
                val kdfSamples = List(SAMPLES) { index ->
                    val start = System.nanoTime()
                    val actual = derive(profile, password, salt, Backend.PRODUCTION)
                    val elapsed = elapsedMillis(start)
                    assertArrayEquals(expected, actual)
                    Log.i(TAG, "SAMPLE phase=kdf profile=${profile.name} index=$index elapsedMs=$elapsed backend=${profile.expectedBackend}")
                    elapsed
                }
                logSummary("kdf", profile.name, profile.expectedBackend, kdfSamples)

                val encodeDatabase = database(profile, KeePassCipherAlgorithm.AES)
                encode(encodeDatabase)
                val encodeSamples = List(SAMPLES) { index ->
                    providerCalls = 0
                    nativeHits = 0
                    val start = System.nanoTime()
                    val bytes = encode(encodeDatabase)
                    val elapsed = elapsedMillis(start)
                    if (profile.isArgon2d) {
                        assertEquals("Argon2d encode did not use native", 1, nativeHits)
                    }
                    Log.i(
                        TAG,
                        "SAMPLE phase=encode profile=${profile.name} cipher=AES index=$index " +
                            "elapsedMs=$elapsed bytes=${bytes.size} nativeCalls=$providerCalls nativeHits=$nativeHits",
                    )
                    elapsed
                }
                logSummary("encode", profile.name, profile.expectedBackend, encodeSamples, "cipher=AES")
            }

            val cipherProfile = profiles().single { it.name == "argon2d-v13-64m-t3-p4" }
            listOf(KeePassCipherAlgorithm.CHACHA20, KeePassCipherAlgorithm.TWOFISH).forEach { cipher ->
                val database = database(cipherProfile, cipher)
                encode(database)
                val samples = List(SAMPLES) { index ->
                    val start = System.nanoTime()
                    val bytes = encode(database)
                    val elapsed = elapsedMillis(start)
                    Log.i(TAG, "SAMPLE phase=encode profile=${cipherProfile.name} cipher=$cipher index=$index elapsedMs=$elapsed bytes=${bytes.size}")
                    elapsed
                }
                logSummary("encode", cipherProfile.name, "rust-jni", samples, "cipher=$cipher")
            }
        } finally {
            Argon2Kdf.installProvider(null)
        }
    }

    private fun profiles() = listOf(
        Profile("aes-kdf-r600000", aesRounds = 600_000UL),
        Profile("argon2d-v10-64m-t3-p4", variant = 0, version = 0x10, memory = MEMORY, iterations = 3UL, lanes = 4U),
        Profile("argon2d-v13-64m-t3-p4", variant = 0, version = 0x13, memory = MEMORY, iterations = 3UL, lanes = 4U),
        Profile("argon2id-v13-64m-t3-p4", variant = 2, version = 0x13, memory = MEMORY, iterations = 3UL, lanes = 4U),
        Profile(
            "argon2d-v13-64m-t3-p4-secret-ad",
            variant = 0,
            version = 0x13,
            memory = MEMORY,
            iterations = 3UL,
            lanes = 4U,
            secret = "task04c-secret".toByteArray(),
            associatedData = "task04c-associated-data".toByteArray(),
        ),
    )

    private fun derive(profile: Profile, password: ByteArray, salt: ByteArray, backend: Backend): ByteArray {
        providerCalls = 0
        nativeHits = 0
        if (profile.aesRounds != null) {
            val method = Class.forName("app.keemobile.kotpass.cryptography.format.AesKdf")
                .declaredMethods.single { it.name.startsWith("transformKey-") }
                .apply { isAccessible = true }
            val instance = Class.forName("app.keemobile.kotpass.cryptography.format.AesKdf")
                .getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            return method.invoke(instance, password.copyOf(), salt, profile.aesRounds.toLong()) as ByteArray
        }
        Argon2Kdf.installProvider { variant, version, input, inputSalt, secret, ad, iterations, lanes, memory, outputLength ->
            providerCalls++
            if (backend == Backend.FORCED_FALLBACK) return@installProvider null
            RustKeePassArgon2Core.derive(
                variant,
                version,
                input,
                inputSalt,
                secret,
                ad,
                iterations,
                lanes,
                memory,
                outputLength,
            )?.also { nativeHits++ }
        }
        val method = Argon2Kdf::class.java.declaredMethods
            .single { it.name.startsWith("transformKey-") }
            .apply { isAccessible = true }
        return method.invoke(
            Argon2Kdf,
            enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Variant", if (profile.variant == 0) "Argon2d" else "Argon2id"),
            enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Version", if (profile.version == 0x10) "Ver10" else "Ver13"),
            password.copyOf(),
            profile.secret,
            profile.associatedData,
            salt,
            profile.iterations!!.toLong(),
            profile.lanes!!.toInt(),
            profile.memory!!.toLong(),
        ) as ByteArray
    }

    private fun database(profile: Profile, cipher: KeePassCipherAlgorithm): KeePassDatabase {
        val credentials = Credentials.from(EncryptedValue.fromString("task04c-benchmark-only"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(generator = "Monica TASK-04C", name = profile.name),
            credentials = credentials,
        ).modifyParentGroup {
            val randomBytes = ByteArray(350 * 1024).also { Random(20260927L).nextBytes(it) }
            copy(
                entries = entries + Entry(
                    uuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                    fields = EntryFields.of(
                        "Title" to EntryValue.Plain("TASK-04C benchmark"),
                        "Notes" to EntryValue.Plain(Base64.encodeToString(randomBytes, Base64.NO_WRAP)),
                    ),
                ),
            )
        }
        val target = if (profile.aesRounds != null) {
            KdfParameters.Aes(profile.aesRounds, ByteArray(32).toByteString()).workProfile()
        } else {
            KdfParameters.Argon2(
                variant = if (profile.variant == 0) KdfParameters.Argon2.Variant.Argon2d else KdfParameters.Argon2.Variant.Argon2id,
                salt = ByteArray(32).toByteString(),
                parallelism = profile.lanes!!,
                memory = profile.memory!!,
                iterations = profile.iterations!!,
                version = profile.version!!.toUInt(),
                secretKey = profile.secret?.toByteString(),
                associatedData = profile.associatedData?.toByteString(),
            ).workProfile()
        }
        installProductionProvider()
        return KeePassDatabaseSettingsEditor.retune(
            base,
            KeePassDatabaseRetuningRequest(
                baseRevision = KeePassSourceRevision("benchmark", 0),
                cipherAlgorithm = cipher,
                targetKdfWorkProfile = target,
                credentials = credentials,
            ),
        )
    }

    private fun installProductionProvider() {
        Argon2Kdf.installProvider { variant, version, password, salt, secret, ad, iterations, lanes, memory, outputLength ->
            providerCalls++
            RustKeePassArgon2Core.derive(variant, version, password, salt, secret, ad, iterations, lanes, memory, outputLength)
                ?.also { nativeHits++ }
        }
    }

    private fun encode(database: KeePassDatabase): ByteArray {
        installProductionProvider()
        val output = ByteArrayOutputStream()
        database.encode(output, cipherProviders = KeePassCodecSupport.cipherProviders)
        return output.toByteArray().also { assertTrue(it.size > 250_000) }
    }

    private fun logSummary(phase: String, profile: String, backend: String, samples: List<Long>, extra: String = "") {
        Log.i(
            TAG,
            "SUMMARY phase=$phase profile=$profile backend=$backend $extra rawMs=${samples.joinToString(",")} " +
                "medianMs=${median(samples)} p95Ms=${p95(samples)} minMs=${samples.min()} maxMs=${samples.max()} failures=0",
        )
    }

    private fun enumValue(className: String, name: String): Any =
        requireNotNull(Class.forName(className).enumConstants).single { it.toString() == name }

    private fun elapsedMillis(start: Long) = (System.nanoTime() - start) / 1_000_000L
    private fun median(values: List<Long>): Long = values.sorted().let { sorted ->
        val middle = sorted.size / 2
        if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
    }
    private fun p95(values: List<Long>) = values.sorted()[(ceil(values.size * 0.95).toInt() - 1).coerceAtLeast(0)]
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private data class Profile(
        val name: String,
        val aesRounds: ULong? = null,
        val variant: Int? = null,
        val version: Int? = null,
        val memory: ULong? = null,
        val iterations: ULong? = null,
        val lanes: UInt? = null,
        val secret: ByteArray? = null,
        val associatedData: ByteArray? = null,
    ) {
        val isArgon2d: Boolean get() = variant == 0
        val expectedBackend: String get() = when {
            aesRounds != null -> "aes"
            isArgon2d -> "rust-jni"
            else -> "kotpass-kotlin"
        }
    }

    private enum class Backend { PRODUCTION, FORCED_FALLBACK }

    private companion object {
        const val TAG = "Task04cBenchmark"
        const val SAMPLES = 20
        val MEMORY = 64UL * 1024UL * 1024UL
    }
}
