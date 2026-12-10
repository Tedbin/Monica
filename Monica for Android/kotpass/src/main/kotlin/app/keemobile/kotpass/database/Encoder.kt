package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptionSaltGenerator
import app.keemobile.kotpass.cryptography.KeyTransform
import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.cryptography.format.CipherProvider
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.regenerateVectors
import app.keemobile.kotpass.database.modifiers.regenerateVectorsWithKdfParameters
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.models.XmlContext
import app.keemobile.kotpass.xml.DefaultXmlContentParser
import app.keemobile.kotpass.xml.XmlContentParser
import okio.Buffer
import okio.BufferedSink
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.sink
import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream

fun KeePassDatabase.encode(
    outputStream: OutputStream,
    contentParser: XmlContentParser = DefaultXmlContentParser,
    cipherProviders: List<CipherProvider> = BaseCiphers.entries,
    random: SecureRandom = SecureRandom(),
    diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
) = regenerateVectors(random, cipherProviders)
    .encodeAsBinary(outputStream, contentParser, cipherProviders, diagnostics)

public fun KeePassDatabase.encodeCandidate(
    outputStream: OutputStream,
    contentParser: XmlContentParser = DefaultXmlContentParser,
    cipherProviders: List<CipherProvider> = BaseCiphers.entries,
    random: SecureRandom = SecureRandom(),
    diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp,
    preparedKey: PreparedKey? = null
): CandidateEncodingLease {
    if (this !is KeePassDatabase.Ver4x) {
        throw UnsupportedOperationException("Candidate encoding lease is only supported for KDBX 4.x databases")
    }
    val newDb: KeePassDatabase.Ver4x
    val precomputedKey: ByteArray?
    if (preparedKey != null) {
        val preparedProfile = preparedKey.kdfParameters.workProfile()
        val headerProfile = header.kdfParameters.workProfile()
        require(preparedProfile.semanticallyEquals(headerProfile)) {
            "Prepared key KDF profile ($preparedProfile) does not match database header KDF profile ($headerProfile)"
        }
        val (kdfParams, key) = preparedKey.consumeOnce(credentials)
        precomputedKey = key
        newDb = regenerateVectorsWithKdfParameters(random, cipherProviders, kdfParams)
    } else {
        precomputedKey = null
        newDb = regenerateVectors(random, cipherProviders) as KeePassDatabase.Ver4x
    }

    val digest = MessageDigest.getInstance("SHA-256")
    val countingStream = CountingDigestOutputStream(outputStream, digest)
    val candidateData = try {
        newDb.encodeVer4xBinary(
            outputStream = countingStream,
            contentParser = contentParser,
            cipherProviders = cipherProviders,
            diagnostics = diagnostics,
            precomputedTransformedKey = precomputedKey
        )
    } finally {
        precomputedKey?.fill(0)
    }
    countingStream.flush()
    return CandidateEncodingLease.create(
        headerBytes = candidateData.rawHeaderBytes,
        credentialHash = newDb.credentials.computeIdentityFingerprint(),
        artifactSha256 = digest.digest(),
        artifactLength = countingStream.bytesWritten,
        transformedKey = candidateData.transformedKey
    )
}

internal class EncodedVer4xCandidateData(
    val rawHeaderBytes: ByteArray,
    val transformedKey: ByteArray
)

private fun KeePassDatabase.Ver4x.encodeVer4xBinary(
    outputStream: OutputStream,
    contentParser: XmlContentParser,
    cipherProviders: List<CipherProvider>,
    diagnostics: CodecDiagnostics,
    precomputedTransformedKey: ByteArray? = null
): EncodedVer4xCandidateData {
    val transformedKey = precomputedTransformedKey?.copyOf() ?: KeyTransform.transformedKey(
        header = header,
        credentials = credentials,
        diagnostics = diagnostics
    )
    val headerBuffer = Buffer().apply {
        header.writeTo(this)
    }
    val rawHeaderBytes = headerBuffer.snapshot().toByteArray()
    val headerHash = headerBuffer.sha256()

    val saltGenerator = EncryptionSaltGenerator.create(
        id = innerHeader.randomStreamId,
        key = innerHeader.randomStreamKey
    )
    val context = XmlContext.Encode(
        version = header.version,
        encryption = saltGenerator,
        binaries = binaries,
        isXmlExport = false
    )
    val hmacKey = KeyTransform.hmacKey(
        masterSeed = header.masterSeed.toByteArray(),
        transformedKey = transformedKey
    )
    val hmacSha256 = headerBuffer.hmacSha256(hmacKey.toByteString())
    headerBuffer.write(headerHash)
    headerBuffer.write(hmacSha256)

    val rawContent = contentParser
        .marshalContent(context, content)
        .toByteArray(Charsets.UTF_8)

    val contentBuffer = Buffer()
    innerHeader.writeTo(contentBuffer)
    contentBuffer.write(rawContent)

    var finalContent = contentBuffer.readByteArray()
    if (header.compression == DatabaseHeader.Compression.GZip) {
        val gzipStream = ByteArrayOutputStream()
        GZIPOutputStream(gzipStream).use { it.write(finalContent) }
        finalContent = gzipStream.toByteArray()
    }

    outputStream.sink().buffer().use { sink ->
        sink.write(headerBuffer.snapshot().toByteArray())
        sink.writeEncryptedContent(header, finalContent, transformedKey, cipherProviders)
    }

    return EncodedVer4xCandidateData(
        rawHeaderBytes = rawHeaderBytes,
        transformedKey = transformedKey
    )
}

private fun KeePassDatabase.encodeAsBinary(
    outputStream: OutputStream,
    contentParser: XmlContentParser = DefaultXmlContentParser,
    cipherProviders: List<CipherProvider>,
    diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
) = apply {
    when (this) {
        is KeePassDatabase.Ver3x -> {
            val transformedKey = KeyTransform.transformedKey(
                header = header,
                credentials = credentials,
                diagnostics = diagnostics
            )
            val headerBuffer = Buffer().apply {
                header.writeTo(this)
            }
            val headerHash = headerBuffer.sha256()

            val saltGenerator = EncryptionSaltGenerator.create(
                id = header.innerRandomStreamId,
                key = header.innerRandomStreamKey
            )
            val context = XmlContext.Encode(
                version = header.version,
                encryption = saltGenerator,
                binaries = binaries,
                isXmlExport = false
            )
            val newMeta = content.meta.copy(headerHash = headerHash)

            var rawContent = contentParser
                .marshalContent(context, content.copy(meta = newMeta))
                .toByteArray(Charsets.UTF_8)

            if (header.compression == DatabaseHeader.Compression.GZip) {
                val gzipStream = ByteArrayOutputStream()
                GZIPOutputStream(gzipStream).use { it.write(rawContent) }
                rawContent = gzipStream.toByteArray()
            }

            outputStream.sink().buffer().use { sink ->
                sink.write(headerBuffer.snapshot().toByteArray())
                sink.writeEncryptedContent(header, rawContent, transformedKey, cipherProviders)
            }
        }
        is KeePassDatabase.Ver4x -> {
            encodeVer4xBinary(outputStream, contentParser, cipherProviders, diagnostics)
        }
    }
}

fun KeePassDatabase.encodeAsXml(
    contentParser: XmlContentParser = DefaultXmlContentParser
): String {
    val saltGenerator = when (this) {
        is KeePassDatabase.Ver3x -> {
            EncryptionSaltGenerator.create(
                id = header.innerRandomStreamId,
                key = header.innerRandomStreamKey
            )
        }
        is KeePassDatabase.Ver4x -> {
            EncryptionSaltGenerator.create(
                id = innerHeader.randomStreamId,
                key = innerHeader.randomStreamKey
            )
        }
    }

    return contentParser.marshalContent(
        context = XmlContext.Encode(
            version = header.version,
            encryption = saltGenerator,
            binaries = binaries,
            isXmlExport = true
        ),
        content = content,
        pretty = true
    )
}

private fun BufferedSink.writeEncryptedContent(
    header: DatabaseHeader,
    rawContent: ByteArray,
    transformedKey: ByteArray,
    cipherProviders: List<CipherProvider>
) {
    val cipher = cipherProviders
        .firstOrNull { it.uuid == header.cipherId }
        ?: throw FormatError.InvalidHeader("Unsupported cipher ID (${header.cipherId}).")
    val masterSeed = header.masterSeed.toByteArray()

    when (header) {
        is DatabaseHeader.Ver3x -> {
            val contentBuffer = Buffer()
            contentBuffer.write(header.streamStartBytes)
            ContentBlocks.writeContentBlocksVer3x(contentBuffer, rawContent)

            val encryptedContent = cipher.encrypt(
                key = KeyTransform.masterKey(masterSeed, transformedKey),
                iv = header.encryptionIV.toByteArray(),
                data = contentBuffer.readByteArray()
            )
            write(encryptedContent)
        }
        is DatabaseHeader.Ver4x -> {
            val encryptedContent = cipher.encrypt(
                key = KeyTransform.masterKey(masterSeed, transformedKey),
                iv = header.encryptionIV.toByteArray(),
                data = rawContent
            )
            ContentBlocks.writeContentBlocksVer4x(
                sink = this,
                contentData = encryptedContent,
                masterSeed = masterSeed,
                transformedKey = transformedKey
            )
        }
    }
}
