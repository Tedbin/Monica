package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.cryptography.format.CipherProvider
import app.keemobile.kotpass.cryptography.format.TwofishCipher
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.header.KdfWorkProfile
import app.keemobile.kotpass.database.modifiers.regenerateVectors
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import takagi.ru.monica.data.KeePassCipherAlgorithm
import takagi.ru.monica.data.KeePassFormatVersion
import takagi.ru.monica.data.KeePassKdfAlgorithm

internal enum class KeePassDatabaseCompression {
    NONE,
    GZIP
}

internal data class KeePassDatabaseGroupOption(
    val uuid: UUID,
    val name: String,
    val path: String,
    val isRoot: Boolean,
    val isRecycleBin: Boolean
)

internal data class KeePassDatabaseSettingsSnapshot(
    val databaseId: Long,
    val formatVersion: KeePassFormatVersion,
    val name: String,
    val description: String,
    val defaultUsername: String,
    val color: String?,
    val maintenanceHistoryDays: Int,
    val historyMaxItems: Int,
    val historyMaxSizeBytes: Int,
    val masterKeyChangedAt: Instant?,
    val masterKeyChangeRecommendationDays: Int,
    val masterKeyChangeForceDays: Int,
    val recycleBinEnabled: Boolean,
    val recycleBinGroupUuid: UUID?,
    val templateGroupUuid: UUID?,
    val compression: KeePassDatabaseCompression,
    val cipherAlgorithm: KeePassCipherAlgorithm,
    val kdfAlgorithm: KeePassKdfAlgorithm,
    val transformRounds: Long,
    val memoryBytes: Long,
    val parallelism: Int,
    val kdfWorkProfile: KdfWorkProfile,
    val readOnly: Boolean,
    val groups: List<KeePassDatabaseGroupOption>
) {
    fun toMetadataUpdate(): KeePassDatabaseMetadataUpdate = KeePassDatabaseMetadataUpdate(
        name = name,
        description = description,
        defaultUsername = defaultUsername,
        color = color,
        maintenanceHistoryDays = maintenanceHistoryDays,
        historyMaxItems = historyMaxItems,
        historyMaxSizeBytes = historyMaxSizeBytes,
        masterKeyChangeRecommendationDays = masterKeyChangeRecommendationDays,
        masterKeyChangeForceDays = masterKeyChangeForceDays,
        recycleBinEnabled = recycleBinEnabled,
        recycleBinGroupUuid = recycleBinGroupUuid,
        templateGroupUuid = templateGroupUuid,
        compression = compression
    )

    /** Compatibility alias for callers that only persist ordinary settings. */
    fun toUpdate(): KeePassDatabaseMetadataUpdate = toMetadataUpdate()
}

internal data class KeePassDatabaseMetadataUpdate(
    val name: String,
    val description: String,
    val defaultUsername: String,
    val color: String?,
    val maintenanceHistoryDays: Int,
    val historyMaxItems: Int,
    val historyMaxSizeBytes: Int,
    val masterKeyChangeRecommendationDays: Int,
    val masterKeyChangeForceDays: Int,
    val recycleBinEnabled: Boolean,
    val recycleBinGroupUuid: UUID?,
    val templateGroupUuid: UUID?,
    val compression: KeePassDatabaseCompression
)

/**
 * Reserved for a future explicit, authenticated full re-encryption flow.
 * Generic settings updates intentionally cannot carry these fields.
 */
internal data class KeePassDatabaseRetuningRequest(
    val baseRevision: KeePassSourceRevision,
    val cipherAlgorithm: KeePassCipherAlgorithm,
    val targetKdfWorkProfile: KdfWorkProfile,
    val credentials: Credentials,
)

internal object KeePassDatabaseSettingsEditor {
    fun retune(
        database: KeePassDatabase,
        request: KeePassDatabaseRetuningRequest,
        random: SecureRandom = SecureRandom(),
        cipherProviders: List<CipherProvider> =
            takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
    ): KeePassDatabase {
        val targetCipher = request.cipherAlgorithm.toCipherUuid()
        val targetKdf = request.targetKdfWorkProfile.toKdfParameters(random)
        val configured = when (database) {
            is KeePassDatabase.Ver3x -> {
                require(targetKdf is KdfParameters.Aes) { "KDBX3 retuning requires AES-KDF" }
                require(request.cipherAlgorithm != KeePassCipherAlgorithm.CHACHA20) {
                    "KDBX3 does not support ChaCha20"
                }
                database.copy(
                    credentials = request.credentials,
                    header = database.header.copy(
                        cipherId = targetCipher,
                        transformRounds = targetKdf.rounds,
                    ),
                )
            }
            is KeePassDatabase.Ver4x -> database.copy(
                credentials = request.credentials,
                header = database.header.copy(
                    cipherId = targetCipher,
                    kdfParameters = targetKdf,
                ),
            )
        }
        return configured.regenerateVectors(
            random = random,
            cipherProviders = cipherProviders,
        )
    }

    fun verifyRetunedCandidate(
        base: KeePassDatabase,
        candidate: KeePassDatabase,
        request: KeePassDatabaseRetuningRequest,
    ) {
        require(base::class == candidate::class) {
            "Retuned KDBX candidate changed the format version"
        }
        require(base.header.compression == candidate.header.compression) {
            "Retuned KDBX candidate changed compression"
        }
        when {
            base is KeePassDatabase.Ver3x && candidate is KeePassDatabase.Ver3x -> {
                require(base.header.innerRandomStreamId == candidate.header.innerRandomStreamId) {
                    "Retuned KDBX candidate changed the inner stream algorithm"
                }
            }
            base is KeePassDatabase.Ver4x && candidate is KeePassDatabase.Ver4x -> {
                require(base.header.publicCustomData == candidate.header.publicCustomData) {
                    "Retuned KDBX candidate dropped public custom data"
                }
                require(base.innerHeader.randomStreamId == candidate.innerHeader.randomStreamId) {
                    "Retuned KDBX candidate changed the inner stream algorithm"
                }
                require(base.innerHeader.hasSameBinaries(candidate.innerHeader)) {
                    "Retuned KDBX candidate dropped binary data"
                }
            }
        }
        require(semanticContentEquals(base, candidate)) {
            "Retuned KDBX candidate content is not semantically equivalent"
        }
        require(candidate.header.cipherId == request.cipherAlgorithm.toCipherUuid()) {
            "Retuned KDBX candidate cipher does not match the request"
        }
        require(workProfile(candidate).semanticallyEquals(request.targetKdfWorkProfile)) {
            "Retuned KDBX candidate KDF profile does not match the request"
        }
    }

    fun verifyEquivalentCandidate(expected: KeePassDatabase, candidate: KeePassDatabase) {
        require(expected::class == candidate::class) {
            "KDBX candidate changed the format version"
        }
        require(expected.header.cipherId == candidate.header.cipherId) {
            "KDBX candidate changed the cipher"
        }
        require(expected.header.compression == candidate.header.compression) {
            "KDBX candidate changed compression"
        }
        require(workProfile(expected).semanticallyEquals(workProfile(candidate))) {
            "KDBX candidate changed the KDF work profile"
        }
        if (expected is KeePassDatabase.Ver4x && candidate is KeePassDatabase.Ver4x) {
            require(expected.header.publicCustomData == candidate.header.publicCustomData) {
                "KDBX candidate dropped public custom data"
            }
            require(expected.innerHeader.randomStreamId == candidate.innerHeader.randomStreamId) {
                "KDBX candidate changed the inner stream algorithm"
            }
            require(expected.innerHeader.hasSameBinaries(candidate.innerHeader)) {
                "KDBX candidate dropped binary data"
            }
        }
        require(semanticContentEquals(expected, candidate)) {
            "KDBX candidate content is not semantically equivalent"
        }
    }

    fun snapshot(
        databaseId: Long,
        database: KeePassDatabase,
        readOnly: Boolean
    ): KeePassDatabaseSettingsSnapshot {
        val meta = database.content.meta
        val formatVersion = when (database) {
            is KeePassDatabase.Ver3x -> KeePassFormatVersion.KDBX3
            is KeePassDatabase.Ver4x -> KeePassFormatVersion.KDBX4
        }
        val kdf = when (database) {
            is KeePassDatabase.Ver3x -> KdfSnapshot(
                algorithm = KeePassKdfAlgorithm.AES_KDF,
                rounds = database.header.transformRounds.toLong(),
                memoryBytes = 0L,
                parallelism = 0,
                workProfile = KdfParameters.Aes(
                    rounds = database.header.transformRounds,
                    seed = ByteArray(0).toByteString()
                ).workProfile()
            )
            is KeePassDatabase.Ver4x -> when (val parameters = database.header.kdfParameters) {
                is KdfParameters.Aes -> KdfSnapshot(
                    algorithm = KeePassKdfAlgorithm.AES_KDF,
                    rounds = parameters.rounds.toLong(),
                    memoryBytes = 0L,
                    parallelism = 0,
                    workProfile = parameters.workProfile()
                )
                is KdfParameters.Argon2 -> KdfSnapshot(
                    algorithm = if (parameters.variant == KdfParameters.Argon2.Variant.Argon2id) {
                        KeePassKdfAlgorithm.ARGON2ID
                    } else {
                        KeePassKdfAlgorithm.ARGON2D
                    },
                    rounds = parameters.iterations.toLong(),
                    memoryBytes = parameters.memory.toLong(),
                    parallelism = parameters.parallelism.toInt(),
                    workProfile = parameters.workProfile()
                )
            }
        }

        return KeePassDatabaseSettingsSnapshot(
            databaseId = databaseId,
            formatVersion = formatVersion,
            name = meta.name,
            description = meta.description,
            defaultUsername = meta.defaultUser,
            color = meta.color,
            maintenanceHistoryDays = meta.maintenanceHistoryDays,
            historyMaxItems = meta.historyMaxItems,
            historyMaxSizeBytes = meta.historyMaxSize,
            masterKeyChangedAt = meta.masterKeyChanged,
            masterKeyChangeRecommendationDays = meta.masterKeyChangeRec,
            masterKeyChangeForceDays = meta.masterKeyChangeForce,
            recycleBinEnabled = meta.recycleBinEnabled,
            recycleBinGroupUuid = meta.recycleBinUuid,
            templateGroupUuid = meta.entryTemplatesGroup,
            compression = database.header.compression.toPublicCompression(),
            cipherAlgorithm = database.header.cipherId.toCipherAlgorithm(),
            kdfAlgorithm = kdf.algorithm,
            transformRounds = kdf.rounds,
            memoryBytes = kdf.memoryBytes,
            parallelism = kdf.parallelism,
            kdfWorkProfile = kdf.workProfile,
            readOnly = readOnly,
            groups = buildGroupOptions(database.content.group, meta.recycleBinUuid)
        )
    }

    fun applyMetadata(
        database: KeePassDatabase,
        update: KeePassDatabaseMetadataUpdate,
        nowProvider: () -> Instant = Instant::now
    ): KeePassDatabase {
        validate(update)
        val now = nowProvider()
        val originalMeta = database.content.meta
        val selectedRecycleUuid = update.recycleBinGroupUuid
        val selectedTemplateUuid = update.templateGroupUuid

        selectedRecycleUuid?.let { uuid ->
            require(findGroup(database.content.group, uuid) != null) {
                "Selected recycle-bin group does not exist"
            }
        }
        selectedTemplateUuid?.let { uuid ->
            require(findGroup(database.content.group, uuid) != null) {
                "Selected template group does not exist"
            }
        }

        val normalizedColor = update.color?.trim()?.takeIf { it.isNotEmpty() }
        val metaChanged = originalMeta.name != update.name.trim() ||
            originalMeta.description != update.description ||
            originalMeta.defaultUser != update.defaultUsername ||
            originalMeta.color != normalizedColor ||
            originalMeta.maintenanceHistoryDays != update.maintenanceHistoryDays ||
            originalMeta.historyMaxItems != update.historyMaxItems ||
            originalMeta.historyMaxSize != update.historyMaxSizeBytes ||
            originalMeta.masterKeyChangeRec != update.masterKeyChangeRecommendationDays ||
            originalMeta.masterKeyChangeForce != update.masterKeyChangeForceDays ||
            originalMeta.recycleBinEnabled != update.recycleBinEnabled ||
            originalMeta.recycleBinUuid != selectedRecycleUuid ||
            originalMeta.entryTemplatesGroup != selectedTemplateUuid

        val updatedMeta = originalMeta.copy(
            settingsChanged = if (metaChanged) now else originalMeta.settingsChanged,
            name = update.name.trim(),
            nameChanged = if (originalMeta.name != update.name.trim()) now else originalMeta.nameChanged,
            description = update.description,
            descriptionChanged = if (originalMeta.description != update.description) now else originalMeta.descriptionChanged,
            defaultUser = update.defaultUsername,
            defaultUserChanged = if (originalMeta.defaultUser != update.defaultUsername) now else originalMeta.defaultUserChanged,
            maintenanceHistoryDays = update.maintenanceHistoryDays,
            color = normalizedColor,
            masterKeyChangeRec = update.masterKeyChangeRecommendationDays,
            masterKeyChangeForce = update.masterKeyChangeForceDays,
            recycleBinEnabled = update.recycleBinEnabled,
            recycleBinUuid = selectedRecycleUuid,
            recycleBinChanged = if (
                originalMeta.recycleBinEnabled != update.recycleBinEnabled ||
                originalMeta.recycleBinUuid != selectedRecycleUuid
            ) now else originalMeta.recycleBinChanged,
            entryTemplatesGroup = selectedTemplateUuid,
            entryTemplatesGroupChanged = if (originalMeta.entryTemplatesGroup != selectedTemplateUuid) {
                now
            } else {
                originalMeta.entryTemplatesGroupChanged
            },
            historyMaxItems = update.historyMaxItems,
            historyMaxSize = update.historyMaxSizeBytes
        )

        var updated = database.withMeta(updatedMeta)
        if (update.recycleBinEnabled && selectedRecycleUuid == null) {
            updated = KeePassRecycleBinPolicy(nowProvider = { now }).ensure(updated).database
        }

        updated = when (updated) {
            is KeePassDatabase.Ver3x -> updated.copy(
                header = updated.header.copy(
                    compression = update.compression.toNativeCompression()
                )
            )
            is KeePassDatabase.Ver4x -> {
                updated.copy(
                    header = updated.header.copy(
                        compression = update.compression.toNativeCompression()
                    )
                )
            }
        }
        return updated
    }

    private fun validate(update: KeePassDatabaseMetadataUpdate) {
        require(update.name.trim().isNotEmpty()) { "Database name cannot be empty" }
        require(update.maintenanceHistoryDays >= -1) { "History maintenance days must be -1 or greater" }
        require(update.historyMaxItems >= -1) { "History item limit must be -1 or greater" }
        require(update.historyMaxSizeBytes >= -1) { "History size limit must be -1 or greater" }
        require(update.masterKeyChangeRecommendationDays >= -1) { "Master-key recommendation must be -1 or greater" }
        require(update.masterKeyChangeForceDays >= -1) { "Master-key force interval must be -1 or greater" }
    }

    fun workProfile(database: KeePassDatabase): KdfWorkProfile = when (database) {
        is KeePassDatabase.Ver3x -> KdfParameters.Aes(
            rounds = database.header.transformRounds,
            seed = ByteArray(0).toByteString()
        ).workProfile()
        is KeePassDatabase.Ver4x -> when (val parameters = database.header.kdfParameters) {
            is KdfParameters.Aes -> parameters.workProfile()
            is KdfParameters.Argon2 -> parameters.workProfile()
        }
    }

    private fun KeePassDatabase.withMeta(meta: app.keemobile.kotpass.models.Meta): KeePassDatabase = when (this) {
        is KeePassDatabase.Ver3x -> copy(content = content.copy(meta = meta))
        is KeePassDatabase.Ver4x -> copy(content = content.copy(meta = meta))
    }

    private fun buildGroupOptions(root: Group, recycleBinUuid: UUID?): List<KeePassDatabaseGroupOption> {
        val result = mutableListOf<KeePassDatabaseGroupOption>()
        fun visit(group: Group, parentPath: String?, rootNode: Boolean) {
            val path = if (parentPath.isNullOrBlank()) group.name else "$parentPath / ${group.name}"
            result += KeePassDatabaseGroupOption(
                uuid = group.uuid,
                name = group.name,
                path = path,
                isRoot = rootNode,
                isRecycleBin = group.uuid == recycleBinUuid
            )
            group.groups.forEach { child -> visit(child, path, false) }
        }
        visit(root, null, true)
        return result
    }

    private fun findGroup(group: Group, uuid: UUID): Group? {
        if (group.uuid == uuid) return group
        group.groups.forEach { child -> findGroup(child, uuid)?.let { return it } }
        return null
    }

    private fun DatabaseHeader.Compression.toPublicCompression(): KeePassDatabaseCompression = when (this) {
        DatabaseHeader.Compression.None -> KeePassDatabaseCompression.NONE
        DatabaseHeader.Compression.GZip -> KeePassDatabaseCompression.GZIP
    }

    private fun KeePassDatabaseCompression.toNativeCompression(): DatabaseHeader.Compression = when (this) {
        KeePassDatabaseCompression.NONE -> DatabaseHeader.Compression.None
        KeePassDatabaseCompression.GZIP -> DatabaseHeader.Compression.GZip
    }

    private fun UUID.toCipherAlgorithm(): KeePassCipherAlgorithm = when (this) {
        BaseCiphers.Aes.uuid -> KeePassCipherAlgorithm.AES
        BaseCiphers.ChaCha20.uuid -> KeePassCipherAlgorithm.CHACHA20
        TwofishCipher.uuid -> KeePassCipherAlgorithm.TWOFISH
        else -> throw IllegalArgumentException("Unsupported KeePass cipher: $this")
    }

    private fun KeePassCipherAlgorithm.toCipherUuid(): UUID = when (this) {
        KeePassCipherAlgorithm.AES -> BaseCiphers.Aes.uuid
        KeePassCipherAlgorithm.CHACHA20 -> BaseCiphers.ChaCha20.uuid
        KeePassCipherAlgorithm.TWOFISH -> TwofishCipher.uuid
    }

    private fun semanticContentEquals(left: KeePassDatabase, right: KeePassDatabase): Boolean {
        if (normalizeMeta(left.content.meta).copy(headerHash = null) !=
            normalizeMeta(right.content.meta).copy(headerHash = null)
        ) {
            return false
        }
        if (normalizeDeletedObjects(left.content.deletedObjects) !=
            normalizeDeletedObjects(right.content.deletedObjects)
        ) {
            return false
        }
        return semanticGroupEquals(left.content.group, right.content.group)
    }

    private fun semanticGroupEquals(left: Group, right: Group): Boolean {
        if (normalizeGroup(left).copy(groups = emptyList(), entries = emptyList()) !=
            normalizeGroup(right).copy(groups = emptyList(), entries = emptyList())
        ) {
            return false
        }
        if (left.entries.size != right.entries.size) return false
        if (!left.entries.zip(right.entries).all { (a, b) -> semanticEntryEquals(a, b) }) return false
        return left.groups.size == right.groups.size &&
            left.groups.zip(right.groups).all { (a, b) -> semanticGroupEquals(a, b) }
    }

    private fun semanticEntryEquals(left: Entry, right: Entry): Boolean {
        if (normalizeEntry(left).copy(fields = EntryFields.of(), history = emptyList()) !=
            normalizeEntry(right).copy(fields = EntryFields.of(), history = emptyList())
        ) {
            return false
        }
        if (left.fields.size != right.fields.size) return false
        if (!left.fields.entries.zip(right.fields.entries).all { (a, b) ->
                a.key == b.key &&
                    a.value.content == b.value.content &&
                    (a.value is EntryValue.Encrypted) ==
                    (b.value is EntryValue.Encrypted)
            }
        ) {
            return false
        }
        return left.history.size == right.history.size &&
            left.history.zip(right.history).all { (a, b) -> semanticEntryEquals(a, b) }
    }

    /**
     * KDBX stores timestamps at whole-second precision. A mutation may carry an Instant with
     * sub-second precision until it is encoded, so candidate verification must compare the
     * durable representation rather than JVM-only nanoseconds.
     */
    private fun normalizeInstant(value: Instant?): Instant? = value?.let { Instant.ofEpochSecond(it.epochSecond) }

    private fun normalizeTimeData(value: app.keemobile.kotpass.models.TimeData?): app.keemobile.kotpass.models.TimeData? =
        value?.copy(
            creationTime = normalizeInstant(value.creationTime),
            lastAccessTime = normalizeInstant(value.lastAccessTime),
            lastModificationTime = normalizeInstant(value.lastModificationTime),
            locationChanged = normalizeInstant(value.locationChanged),
            expiryTime = normalizeInstant(value.expiryTime),
        )

    private fun normalizeCustomData(
        values: Map<String, app.keemobile.kotpass.models.CustomDataValue>,
    ): Map<String, app.keemobile.kotpass.models.CustomDataValue> =
        values.mapValues { (_, value) -> value.copy(lastModified = normalizeInstant(value.lastModified)) }

    private fun normalizeMeta(value: app.keemobile.kotpass.models.Meta): app.keemobile.kotpass.models.Meta =
        value.copy(
            settingsChanged = normalizeInstant(value.settingsChanged),
            nameChanged = normalizeInstant(value.nameChanged),
            descriptionChanged = normalizeInstant(value.descriptionChanged),
            defaultUserChanged = normalizeInstant(value.defaultUserChanged),
            masterKeyChanged = normalizeInstant(value.masterKeyChanged),
            recycleBinChanged = normalizeInstant(value.recycleBinChanged),
            entryTemplatesGroupChanged = normalizeInstant(value.entryTemplatesGroupChanged),
            customIcons = value.customIcons.mapValues { (_, icon) ->
                icon.copy(lastModified = normalizeInstant(icon.lastModified))
            },
            customData = normalizeCustomData(value.customData),
        )

    private fun normalizeDeletedObjects(
        values: List<app.keemobile.kotpass.models.DeletedObject>,
    ): List<app.keemobile.kotpass.models.DeletedObject> =
        values.map { value -> value.copy(deletionTime = normalizeInstant(value.deletionTime)!!) }

    private fun normalizeGroup(value: Group): Group = value.copy(
        times = normalizeTimeData(value.times),
        customData = normalizeCustomData(value.customData),
    )

    private fun normalizeEntry(value: Entry): Entry = value.copy(
        times = normalizeTimeData(value.times),
        customData = normalizeCustomData(value.customData),
    )

    private data class KdfSnapshot(
        val algorithm: KeePassKdfAlgorithm,
        val rounds: Long,
        val memoryBytes: Long,
        val parallelism: Int,
        val workProfile: KdfWorkProfile
    )
}
