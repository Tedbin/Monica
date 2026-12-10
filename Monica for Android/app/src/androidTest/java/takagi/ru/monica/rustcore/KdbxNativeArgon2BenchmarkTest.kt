package takagi.ru.monica.rustcore

import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.keemobile.kotpass.cryptography.format.Argon2Kdf
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import com.lambdapioneer.argon2kt.Argon2Version
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.UUID
import kotlin.math.ceil
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.utils.KeePassCodecSupport

@RunWith(AndroidJUnit4::class)
class KdbxNativeArgon2BenchmarkTest {
    private var providerInvocationCount = 0

    @Test
    fun benchmarkKdbxArgon2Backends() {
        val inputs = KdfInput(
            password = ByteArray(32) { (it + 1).toByte() },
            salt = ByteArray(32) { (it + 33).toByte() },
            secret = null,
            associatedData = null,
        )
        val nativeResults = mutableMapOf<String, ByteArray>()
        val kdfSamples = mutableMapOf<String, MutableList<Long>>()
        val encodeSamples = mutableMapOf<String, MutableList<Long>>()
        val encodeSizes = mutableMapOf<String, Long>()
        val database = syntheticDatabase()
        val databaseOutput = ByteArrayOutputStream()

        Log.i(TAG, "BEGIN device benchmark argon2d-v13 memoryBytes=$MEMORY_BYTES iterations=$ITERATIONS parallelism=$PARALLELISM dbFixture=synthetic-no-secret-no-ad")

        BACKENDS.forEach { backend ->
            installBackend(backend)
            val digest = deriveForBenchmark(backend, inputs)
            nativeResults[backend] = digest
            Log.i(TAG, "KNOWN_ANSWER backend=$backend digest=${digest.toHex()}")
        }
        BACKENDS.drop(1).forEach { backend ->
            assertArrayEquals("Argon2 output differs for $backend", nativeResults.getValue(BACKENDS.first()), nativeResults.getValue(backend))
        }

        try {
            BACKENDS.forEach { backend ->
                installBackend(backend)
                kdfSamples[backend] = mutableListOf()
                encodeSamples[backend] = mutableListOf()
                repeat(WARMUPS) {
                    deriveForBenchmark(backend, inputs)
                    databaseOutput.reset()
                    database.encode(databaseOutput, cipherProviders = KeePassCodecSupport.cipherProviders)
                }
            }

            repeat(SAMPLES) { index ->
                BACKENDS.forEach { backend ->
                    installBackend(backend)
                    val kdfStart = System.nanoTime()
                    val digest = deriveForBenchmark(backend, inputs)
                    val kdfElapsed = elapsedMillis(kdfStart)
                    assertArrayEquals("KDF output changed at sample $index for $backend", nativeResults.getValue(BACKENDS.first()), digest)
                    kdfSamples.getValue(backend).add(kdfElapsed)
                    Log.i(TAG, "SAMPLE phase=kdf backend=$backend index=$index elapsedMs=$kdfElapsed")

                    databaseOutput.reset()
                    providerInvocationCount = 0
                    val encodeStart = System.nanoTime()
                    database.encode(databaseOutput, cipherProviders = KeePassCodecSupport.cipherProviders)
                    val encodeElapsed = elapsedMillis(encodeStart)
                    encodeSamples.getValue(backend).add(encodeElapsed)
                    encodeSizes[backend] = databaseOutput.size().toLong()
                    Log.i(TAG, "SAMPLE phase=encode backend=$backend index=$index elapsedMs=$encodeElapsed bytes=${databaseOutput.size()} providerCalls=$providerInvocationCount")
                }
            }

            BACKENDS.forEach { backend ->
                Log.i(TAG, "SUMMARY phase=kdf backend=$backend rawMs=${kdfSamples.getValue(backend).joinToString(",")} medianMs=${median(kdfSamples.getValue(backend))} p95Ms=${p95(kdfSamples.getValue(backend))}")
                Log.i(TAG, "SUMMARY phase=encode backend=$backend rawMs=${encodeSamples.getValue(backend).joinToString(",")} medianMs=${median(encodeSamples.getValue(backend))} p95Ms=${p95(encodeSamples.getValue(backend))} bytes=${encodeSizes.getValue(backend)}")
            }
            assertTrue("Synthetic KDBX fixture unexpectedly empty", encodeSizes.values.all { it > 250_000L })
        } finally {
            Argon2Kdf.installProvider(null)
        }
    }

    private fun installBackend(backend: String) {
        when (backend) {
            BACKENDS[0] -> Argon2Kdf.installProvider { variant, version, password, salt, secret, additional, iterations, lanes, memory, outputLength ->
                providerInvocationCount++
                RustKeePassArgon2Core.derive(variant, version, password, salt, secret, additional, iterations, lanes, memory, outputLength)
            }
            BACKENDS[1] -> Argon2Kdf.installProvider { _, _, _, _, _, _, _, _, _, _ ->
                providerInvocationCount++
                null
            }
            BACKENDS[2] -> Argon2Kdf.installProvider { variant, version, password, salt, secret, additional, iterations, lanes, memory, outputLength ->
                providerInvocationCount++
                if (variant != 0 || version != VERSION || secret != null || additional != null || outputLength != 32) {
                    null
                } else {
                    Argon2Kt().hash(
                        mode = Argon2Mode.ARGON2_D,
                        password = password,
                        salt = salt,
                        tCostInIterations = iterations.toInt(),
                        mCostInKibibyte = (memory / 1024L).toInt(),
                        parallelism = lanes,
                        hashLengthInBytes = outputLength,
                        version = Argon2Version.V13,
                    ).rawHashAsByteArray()
                }
            }
            else -> error("Unknown backend: $backend")
        }
    }

    private fun deriveForBenchmark(backend: String, input: KdfInput): ByteArray = when (backend) {
        BACKENDS[0] -> requireNotNull(
            RustKeePassArgon2Core.derive(
                variant = VARIANT,
                version = VERSION,
                password = input.password,
                salt = input.salt,
                secretKey = input.secret,
                associatedData = input.associatedData,
                iterations = ITERATIONS.toLong(),
                parallelism = PARALLELISM,
                memoryBytes = MEMORY_BYTES,
                outputLength = OUTPUT_LENGTH,
            )
        ) { "Native Argon2 JNI did not return a result" }
        BACKENDS[1] -> invokeKotpassFallback(input)
        BACKENDS[2] -> {
            installBackend(backend)
            val method = transformKeyMethod()
            method.invoke(
                Argon2Kdf,
                enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Variant", "Argon2d"),
                enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Version", "Ver13"),
                input.password,
                input.secret,
                input.associatedData,
                input.salt,
                ITERATIONS.toLong(),
                PARALLELISM,
                MEMORY_BYTES,
            ) as ByteArray
        }
        else -> error("Unknown backend: $backend")
    }

    private fun invokeKotpassFallback(input: KdfInput): ByteArray {
        installBackend(BACKENDS[1])
        return transformKeyMethod().invoke(
            Argon2Kdf,
            enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Variant", "Argon2d"),
            enumValue("app.keemobile.kotpass.cryptography.engines.Argon2Engine\$Version", "Ver13"),
            input.password,
            input.secret,
            input.associatedData,
            input.salt,
            ITERATIONS.toLong(),
            PARALLELISM,
            MEMORY_BYTES,
        ) as ByteArray
    }

    private fun transformKeyMethod() = Argon2Kdf::class.java.declaredMethods
        .single { it.name.startsWith("transformKey-") }
        .apply { isAccessible = true }

    private fun enumValue(className: String, name: String): Any =
        requireNotNull(Class.forName(className).enumConstants).single { it.toString() == name }

    private fun syntheticDatabase(): KeePassDatabase {
        val credentials = Credentials.from(EncryptedValue.fromString("benchmark-only-password"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(generator = "Monica Android benchmark", name = "Synthetic KDBX benchmark"),
            credentials = credentials,
        )
        val kdf = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            salt = ByteArray(32) { (it + 33).toByte() }.toByteString(),
            parallelism = PARALLELISM.toUInt(),
            memory = MEMORY_BYTES.toULong(),
            iterations = ITERATIONS.toULong(),
            version = VERSION.toUInt(),
            secretKey = null,
            associatedData = null,
        )
        val randomBytes = ByteArray(350 * 1024).also { Random(20260927L).nextBytes(it) }
        val notes = Base64.encodeToString(randomBytes, Base64.NO_WRAP)
        return base.copy(header = base.header.copy(kdfParameters = kdf)).modifyParentGroup {
            copy(
                entries = entries + Entry(
                    uuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                    fields = EntryFields.of(
                        "Title" to EntryValue.Plain("Synthetic benchmark entry"),
                        "UserName" to EntryValue.Plain("synthetic"),
                        "Notes" to EntryValue.Plain(notes),
                    ),
                ),
            )
        }
    }

    private fun elapsedMillis(startNanos: Long) = (System.nanoTime() - startNanos) / 1_000_000L

    private fun median(samples: List<Long>): Long {
        val sorted = samples.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2L else sorted[middle]
    }

    private fun p95(samples: List<Long>): Long = samples.sorted()[(ceil(samples.size * 0.95).toInt() - 1).coerceAtLeast(0)]

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private data class KdfInput(
        val password: ByteArray,
        val salt: ByteArray,
        val secret: ByteArray?,
        val associatedData: ByteArray?,
    )

    private companion object {
        const val TAG = "KdbxArgonBenchmark"
        const val VARIANT = 0
        const val VERSION = 0x13
        const val ITERATIONS = 41
        const val PARALLELISM = 2
        const val MEMORY_BYTES = 64L * 1024L * 1024L
        const val OUTPUT_LENGTH = 32
        const val WARMUPS = 1
        const val SAMPLES = 10
        val BACKENDS = listOf("rust-jni", "kotpass-kotlin", "k2pa-argon2kt")
    }
}
