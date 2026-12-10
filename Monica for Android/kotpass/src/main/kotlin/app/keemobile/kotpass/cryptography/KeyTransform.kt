package app.keemobile.kotpass.cryptography

import app.keemobile.kotpass.cryptography.engines.Argon2Engine
import app.keemobile.kotpass.cryptography.format.AesKdf
import app.keemobile.kotpass.cryptography.format.Argon2Kdf
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.KdfParameters.Aes
import app.keemobile.kotpass.database.header.KdfParameters.Argon2
import app.keemobile.kotpass.extensions.clear
import app.keemobile.kotpass.extensions.sha256
import app.keemobile.kotpass.extensions.sha512

internal object KeyTransform {
    fun compositeKey(credentials: Credentials): ByteArray {
        val items = listOfNotNull(
            credentials.passphrase?.getBinary(),
            credentials.key?.getBinary()
        )
        val composite = when {
            items.isNotEmpty() -> items.reduce { a, b -> a + b }
            else -> ByteArray(0)
        }

        return composite
            .sha256()
            .also { composite.clear() }
    }

    fun transformedKey(
        header: DatabaseHeader,
        credentials: Credentials,
        diagnostics: app.keemobile.kotpass.diagnostics.CodecDiagnostics = app.keemobile.kotpass.diagnostics.CodecDiagnostics.NoOp
    ): ByteArray {
        return when (header) {
            is DatabaseHeader.Ver3x -> {
                AesKdf.transformKey(
                    key = compositeKey(credentials),
                    seed = header.transformSeed.toByteArray(),
                    rounds = header.transformRounds,
                    diagnostics = diagnostics
                )
            }
            is DatabaseHeader.Ver4x -> {
                transformedKey(
                    kdfParameters = header.kdfParameters,
                    credentials = credentials,
                    diagnostics = diagnostics
                )
            }
        }
    }

    fun transformedKey(
        kdfParameters: app.keemobile.kotpass.database.header.KdfParameters,
        credentials: Credentials,
        diagnostics: app.keemobile.kotpass.diagnostics.CodecDiagnostics = app.keemobile.kotpass.diagnostics.CodecDiagnostics.NoOp
    ): ByteArray {
        return when (kdfParameters) {
            is Aes -> {
                AesKdf.transformKey(
                    key = compositeKey(credentials),
                    seed = kdfParameters.seed.toByteArray(),
                    rounds = kdfParameters.rounds,
                    diagnostics = diagnostics
                )
            }
            is Argon2 -> {
                Argon2Kdf.transformKey(
                    variant = when (kdfParameters.variant) {
                        Argon2.Variant.Argon2d -> Argon2Engine.Variant.Argon2d
                        Argon2.Variant.Argon2id -> Argon2Engine.Variant.Argon2id
                    },
                    version = Argon2Engine.Version.from(kdfParameters.version),
                    password = compositeKey(credentials),
                    salt = kdfParameters.salt.toByteArray(),
                    secretKey = kdfParameters.secretKey?.toByteArray(),
                    additional = kdfParameters.associatedData?.toByteArray(),
                    iterations = kdfParameters.iterations,
                    parallelism = kdfParameters.parallelism,
                    memory = kdfParameters.memory,
                    diagnostics = diagnostics
                )
            }
        }
    }

    fun masterKey(
        masterSeed: ByteArray,
        transformedKey: ByteArray
    ) = (masterSeed + transformedKey).sha256()

    fun hmacKey(
        masterSeed: ByteArray,
        transformedKey: ByteArray
    ): ByteArray {
        val combined = byteArrayOf(*masterSeed, *transformedKey, 0x01)
        return (ByteArray(8) { 0xFF.toByte() } + combined.sha512())
            .sha512()
            .also { combined.clear() }
    }
}
