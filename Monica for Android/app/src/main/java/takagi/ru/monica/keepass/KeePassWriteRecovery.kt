package takagi.ru.monica.keepass

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase

internal enum class KeePassWriteProjectionKind {
    NONE,
    ENTRY_COUNT,
    DATABASE_METADATA,
    PASSKEY_CREATE_AND_BIND,
}

internal enum class KeePassWriteCommitState {
    INTENT,
    DURABLE,
    ABORTED,
    CONFLICT,
}

internal enum class KeePassProjectionState {
    NONE,
    PENDING,
    APPLIED,
    ABORTED,
    CONFLICT,
}

internal enum class KeePassRemoteOutboxState {
    NONE,
    WAITING_COMMIT,
    PENDING,
    IN_PROGRESS,
    RETRY,
    CONFLICT,
    COMPLETED,
    CANCELLED,
    SUPERSEDED,
}

@Entity(
    tableName = "keepass_write_intents",
    foreignKeys = [
        ForeignKey(
            entity = LocalKeePassDatabase::class,
            parentColumns = ["id"],
            childColumns = ["database_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["database_id"]),
        Index(value = ["database_id", "commit_state", "projection_state"]),
        Index(value = ["candidate_revision_hash", "candidate_revision_size"]),
        Index(value = ["idempotency_key"], unique = true),
    ],
)
internal data class KeePassWriteIntent(
    @PrimaryKey
    @ColumnInfo(name = "transaction_id")
    val transactionId: String,
    @ColumnInfo(name = "database_id")
    val databaseId: Long,
    @ColumnInfo(name = "base_revision_hash")
    val baseRevisionHash: String,
    @ColumnInfo(name = "base_revision_size")
    val baseRevisionSize: Long,
    @ColumnInfo(name = "candidate_revision_hash")
    val candidateRevisionHash: String,
    @ColumnInfo(name = "candidate_revision_size")
    val candidateRevisionSize: Long,
    @ColumnInfo(name = "projection_kind")
    val projectionKind: String,
    @ColumnInfo(name = "projection_state")
    val projectionState: String,
    @ColumnInfo(name = "remote_state")
    val remoteState: String,
    @ColumnInfo(name = "commit_state")
    val commitState: String = KeePassWriteCommitState.INTENT.name,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "recovery_payload_json")
    val recoveryPayloadJson: String? = null,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = createdAt,
    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null,
) {
    val baseRevision: KeePassSourceRevision
        get() = KeePassSourceRevision(baseRevisionHash, baseRevisionSize)

    val candidateRevision: KeePassSourceRevision
        get() = KeePassSourceRevision(candidateRevisionHash, candidateRevisionSize)

    val resolvedProjectionKind: KeePassWriteProjectionKind
        get() = runCatching { KeePassWriteProjectionKind.valueOf(projectionKind) }
            .getOrDefault(KeePassWriteProjectionKind.NONE)

    val recoveryDescriptor: WriteRecoveryDescriptor?
        get() = recoveryPayloadJson?.let {
            runCatching { WriteRecoveryDescriptorCodec.decode(it) }.getOrNull()
        }
}

@Entity(
    tableName = "keepass_remote_upload_outbox",
    foreignKeys = [
        ForeignKey(
            entity = KeePassWriteIntent::class,
            parentColumns = ["transaction_id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LocalKeePassDatabase::class,
            parentColumns = ["id"],
            childColumns = ["database_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["transaction_id"], unique = true),
        Index(value = ["database_id"]),
        Index(value = ["database_id", "state", "next_attempt_at"]),
        Index(value = ["candidate_revision_hash", "candidate_revision_size"]),
    ],
)
internal data class KeePassRemoteUploadOutbox(
    @PrimaryKey
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "transaction_id")
    val transactionId: String,
    @ColumnInfo(name = "database_id")
    val databaseId: Long,
    @ColumnInfo(name = "base_revision_hash")
    val baseRevisionHash: String,
    @ColumnInfo(name = "base_revision_size")
    val baseRevisionSize: Long,
    @ColumnInfo(name = "candidate_revision_hash")
    val candidateRevisionHash: String,
    @ColumnInfo(name = "candidate_revision_size")
    val candidateRevisionSize: Long,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "state")
    val state: String = KeePassRemoteOutboxState.WAITING_COMMIT.name,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int = 0,
    @ColumnInfo(name = "next_attempt_at")
    val nextAttemptAt: Long? = null,
    @ColumnInfo(name = "last_attempt_at")
    val lastAttemptAt: Long? = null,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = createdAt,
    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null,
) {
    val candidateRevision: KeePassSourceRevision
        get() = KeePassSourceRevision(candidateRevisionHash, candidateRevisionSize)
}

@Dao
internal interface KeePassWriteRecoveryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIntent(intent: KeePassWriteIntent): Long

    @Update
    suspend fun updateIntent(intent: KeePassWriteIntent)

    @Query("SELECT * FROM keepass_write_intents WHERE transaction_id = :transactionId")
    suspend fun getIntent(transactionId: String): KeePassWriteIntent?

    @Query(
        """
        SELECT * FROM keepass_write_intents
        WHERE database_id = :databaseId
          AND (
            commit_state = 'INTENT'
            OR projection_state = 'PENDING'
            OR remote_state = 'WAITING_COMMIT'
          )
        ORDER BY created_at ASC, transaction_id ASC
        """,
    )
    suspend fun getRecoverableIntents(databaseId: Long): List<KeePassWriteIntent>

    @Query(
        """
        SELECT * FROM keepass_write_intents
        WHERE database_id = :databaseId
        ORDER BY created_at ASC, transaction_id ASC
        """,
    )
    suspend fun getIntentsForDatabase(databaseId: Long): List<KeePassWriteIntent>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOutbox(item: KeePassRemoteUploadOutbox): Long

    @Update
    suspend fun updateOutbox(item: KeePassRemoteUploadOutbox)

    @Query("SELECT * FROM keepass_remote_upload_outbox WHERE idempotency_key = :idempotencyKey")
    suspend fun getOutbox(idempotencyKey: String): KeePassRemoteUploadOutbox?

    @Query("SELECT * FROM keepass_remote_upload_outbox WHERE transaction_id = :transactionId")
    suspend fun getOutboxByTransaction(transactionId: String): KeePassRemoteUploadOutbox?

    @Query(
        """
        SELECT * FROM keepass_remote_upload_outbox
        WHERE database_id = :databaseId
          AND candidate_revision_hash = :revisionHash
          AND candidate_revision_size = :revisionSize
        LIMIT 1
        """,
    )
    suspend fun getOutboxByRevision(
        databaseId: Long,
        revisionHash: String,
        revisionSize: Long,
    ): KeePassRemoteUploadOutbox?

    @Query(
        """
        SELECT * FROM keepass_remote_upload_outbox
        WHERE database_id = :databaseId
          AND state IN ('WAITING_COMMIT', 'PENDING', 'IN_PROGRESS', 'RETRY')
          AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
        ORDER BY created_at ASC, idempotency_key ASC
        LIMIT 1
        """,
    )
    suspend fun getRunnableOutboxForDatabase(
        databaseId: Long,
        now: Long = System.currentTimeMillis(),
    ): KeePassRemoteUploadOutbox?

    @Query(
        """
        SELECT * FROM keepass_remote_upload_outbox
        WHERE state IN ('WAITING_COMMIT', 'PENDING', 'IN_PROGRESS', 'RETRY')
          AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
        ORDER BY created_at ASC, idempotency_key ASC
        LIMIT 1
        """,
    )
    suspend fun getNextRunnableOutbox(
        now: Long = System.currentTimeMillis(),
    ): KeePassRemoteUploadOutbox?

    @Query(
        """
        SELECT * FROM keepass_remote_upload_outbox
        WHERE state IN ('WAITING_COMMIT', 'PENDING', 'IN_PROGRESS', 'RETRY')
          AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
        ORDER BY created_at ASC, idempotency_key ASC
        LIMIT :limit
        """,
    )
    suspend fun getRunnableOutboxes(
        now: Long = System.currentTimeMillis(),
        limit: Int = 100,
    ): List<KeePassRemoteUploadOutbox>

    @Query(
        """
        UPDATE keepass_remote_upload_outbox
        SET state = 'SUPERSEDED', completed_at = :now, updated_at = :now,
            next_attempt_at = NULL, last_error = NULL
        WHERE database_id = :databaseId
          AND idempotency_key != :retainedIdempotencyKey
          AND state IN ('WAITING_COMMIT', 'PENDING', 'RETRY')
        """,
    )
    suspend fun supersedeQueuedOutbox(
        databaseId: Long,
        retainedIdempotencyKey: String,
        now: Long,
    )
}

@Serializable
internal data class KeePassRemoteUploadPayload(
    val changeSets: List<KeePassChangeSet> = emptyList(),
    val remoteVersionToken: String? = null,
    val remoteEtag: String? = null,
    val remoteLastModified: Long? = null,
    val baseHash: String? = null,
    val workingHashAtChange: String? = null,
)

internal object KeePassRemoteUploadPayloadCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(payload: KeePassRemoteUploadPayload): String =
        json.encodeToString(KeePassRemoteUploadPayload.serializer(), payload)

    fun decode(raw: String): KeePassRemoteUploadPayload =
        json.decodeFromString(KeePassRemoteUploadPayload.serializer(), raw)
}

@Serializable
internal sealed interface WriteRecoveryDescriptor {
    @Serializable
    data class PasskeyCreateBind(
        val databaseId: Long,
        val passkeyCredentialId: String,
        val passkeyNativeUuid: String? = null,
        val targetPasswordRecordId: Long,
        val targetPasswordNativeUuid: String,
    ) : WriteRecoveryDescriptor

    /**
     * Durable content identity for idempotent projection replay after restart.
     *
     * It contains no secret material: a native entry UUID, a content kind, a
     * stable projection key and non-secret binding references (public passkey
     * credential id or attachment hashes/names).
     */
    @Serializable
    data class ContentCommit(
        val contentKind: String,
        val databaseId: Long,
        val nativeUuid: String,
        val subKey: String? = null,
        val operation: String,
        val projectionKey: String,
        val credentialId: String? = null,
        val targetPasswordNativeUuid: String? = null,
        val attachmentIds: List<String> = emptyList(),
        val maFileAttachmentId: String? = null,
    ) : WriteRecoveryDescriptor

    /**
     * Durable, secret-free marker for a credential change.
     *
     * It records that the candidate source was re-encrypted with a different
     * composite credential. It deliberately stores no password, key-file bytes,
     * key-file URI, fingerprint or any material that could reopen the vault.
     * After an interruption the user must supply the new credential again.
     */
    @Serializable
    data class CredentialChange(
        val databaseId: Long,
        val keyFileMode: String,
        val passwordPresent: Boolean,
        val keyFilePresent: Boolean,
        val historicalCopiesRetained: Boolean = true,
        val newCredentialReentryRequired: Boolean = true,
    ) : WriteRecoveryDescriptor
}

internal object WriteRecoveryDescriptorCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(descriptor: WriteRecoveryDescriptor): String =
        json.encodeToString(WriteRecoveryDescriptor.serializer(), descriptor)

    fun decode(raw: String): WriteRecoveryDescriptor =
        json.decodeFromString(WriteRecoveryDescriptor.serializer(), raw)
}

internal enum class KeePassWriteRecoveryDecision {
    ABORT_BASE,
    REPLAY_CANDIDATE,
    CONFLICT_UNKNOWN,
    ;

    companion object {
        fun decide(
            currentRevision: KeePassSourceRevision,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
        ): KeePassWriteRecoveryDecision = when (currentRevision) {
            baseRevision -> ABORT_BASE
            candidateRevision -> REPLAY_CANDIDATE
            else -> CONFLICT_UNKNOWN
        }
    }
}

internal class KeePassWriteRecoveryRepository(
    private val database: PasswordDatabase,
) {
    private val dao = database.keepassWriteRecoveryDao()
    private val pendingChangeDao = database.keepassPendingChangeDao()

    suspend fun beginIntent(
        transactionId: String,
        databaseId: Long,
        baseRevision: KeePassSourceRevision,
        candidateRevision: KeePassSourceRevision,
        projectionKind: KeePassWriteProjectionKind,
        remotePayload: KeePassRemoteUploadPayload?,
        recoveryDescriptor: WriteRecoveryDescriptor? = null,
        now: Long = System.currentTimeMillis(),
    ): KeePassWriteIntent = database.withTransaction {
        val idempotencyKey = idempotencyKey(databaseId, candidateRevision)
        val intent = KeePassWriteIntent(
            transactionId = transactionId,
            databaseId = databaseId,
            baseRevisionHash = baseRevision.sha256,
            baseRevisionSize = baseRevision.sizeBytes,
            candidateRevisionHash = candidateRevision.sha256,
            candidateRevisionSize = candidateRevision.sizeBytes,
            projectionKind = projectionKind.name,
            projectionState = if (projectionKind == KeePassWriteProjectionKind.NONE) {
                KeePassProjectionState.NONE.name
            } else {
                KeePassProjectionState.PENDING.name
            },
            remoteState = if (remotePayload == null) {
                KeePassRemoteOutboxState.NONE.name
            } else {
                KeePassRemoteOutboxState.WAITING_COMMIT.name
            },
            idempotencyKey = idempotencyKey,
            recoveryPayloadJson = recoveryDescriptor?.let(WriteRecoveryDescriptorCodec::encode),
            createdAt = now,
            updatedAt = now,
        )
        dao.insertIntent(intent)
        remotePayload?.let { payload ->
            dao.insertOutbox(
                KeePassRemoteUploadOutbox(
                    idempotencyKey = idempotencyKey,
                    transactionId = transactionId,
                    databaseId = databaseId,
                    baseRevisionHash = baseRevision.sha256,
                    baseRevisionSize = baseRevision.sizeBytes,
                    candidateRevisionHash = candidateRevision.sha256,
                    candidateRevisionSize = candidateRevision.sizeBytes,
                    payloadJson = KeePassRemoteUploadPayloadCodec.encode(payload),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        dao.getIntent(transactionId) ?: error("KeePass write intent was not persisted")
    }

    suspend fun getIntent(transactionId: String): KeePassWriteIntent? = dao.getIntent(transactionId)

    suspend fun isTransactionCandidateDurable(transactionId: String): Boolean {
        val intent = dao.getIntent(transactionId) ?: return false
        return intent.commitState == KeePassWriteCommitState.DURABLE.name
    }

    suspend fun getOutboxByTransaction(transactionId: String): KeePassRemoteUploadOutbox? =
        dao.getOutboxByTransaction(transactionId)

    suspend fun getRecoverableIntents(databaseId: Long): List<KeePassWriteIntent> =
        dao.getRecoverableIntents(databaseId)

    suspend fun getIntentsForDatabase(databaseId: Long): List<KeePassWriteIntent> =
        dao.getIntentsForDatabase(databaseId)

    suspend fun markCandidateDurable(
        transactionId: String,
        now: Long = System.currentTimeMillis(),
    ): KeePassWriteIntent = database.withTransaction {
        val current = dao.getIntent(transactionId) ?: error("KeePass write intent not found: $transactionId")
        if (current.commitState == KeePassWriteCommitState.ABORTED.name ||
            current.commitState == KeePassWriteCommitState.CONFLICT.name
        ) {
            return@withTransaction current
        }
        val outbox = dao.getOutboxByTransaction(transactionId)
        var activatedOutbox = outbox
        if (outbox != null) {
            val payload = KeePassRemoteUploadPayloadCodec.decode(outbox.payloadJson)
            val baseSnapshot = KeePassPendingChangeBaseSnapshot(
                remoteVersionToken = payload.remoteVersionToken,
                remoteEtag = payload.remoteEtag,
                remoteLastModified = payload.remoteLastModified,
                baseHash = payload.baseHash,
                workingHashAtChange = payload.workingHashAtChange,
            )
            payload.changeSets.forEach { changeSet ->
                pendingChangeDao.insertIgnore(
                    KeePassPendingChange.fromChangeSet(
                        changeSet = changeSet,
                        baseSnapshot = baseSnapshot,
                        now = now,
                    ),
                )
            }
            dao.supersedeQueuedOutbox(current.databaseId, current.idempotencyKey, now)
            if (outbox.state == KeePassRemoteOutboxState.WAITING_COMMIT.name) {
                activatedOutbox = outbox.copy(
                    state = KeePassRemoteOutboxState.PENDING.name,
                    updatedAt = now,
                )
                dao.updateOutbox(requireNotNull(activatedOutbox))
            }
        }
        val updated = current.copy(
            commitState = KeePassWriteCommitState.DURABLE.name,
            remoteState = activatedOutbox?.state ?: KeePassRemoteOutboxState.NONE.name,
            lastError = null,
            updatedAt = now,
            completedAt = if (
                activatedOutbox == null &&
                current.projectionState == KeePassProjectionState.NONE.name
            ) now else current.completedAt,
        )
        dao.updateIntent(updated)
        updated
    }

    suspend fun markProjectionApplied(
        transactionId: String,
        now: Long = System.currentTimeMillis(),
    ) {
        val current = dao.getIntent(transactionId) ?: return
        if (current.projectionState == KeePassProjectionState.APPLIED.name ||
            current.projectionState == KeePassProjectionState.NONE.name
        ) {
            return
        }
        dao.updateIntent(
            current.copy(
                projectionState = KeePassProjectionState.APPLIED.name,
                updatedAt = now,
                completedAt = if (current.remoteState in TERMINAL_REMOTE_STATES) now else current.completedAt,
            ),
        )
    }

    suspend fun markAborted(
        transactionId: String,
        now: Long = System.currentTimeMillis(),
    ) = database.withTransaction {
        val current = dao.getIntent(transactionId) ?: return@withTransaction
        dao.getOutboxByTransaction(transactionId)?.let { outbox ->
            dao.updateOutbox(
                outbox.copy(
                    state = KeePassRemoteOutboxState.CANCELLED.name,
                    nextAttemptAt = null,
                    lastError = null,
                    updatedAt = now,
                    completedAt = now,
                ),
            )
        }
        dao.updateIntent(
            current.copy(
                commitState = KeePassWriteCommitState.ABORTED.name,
                projectionState = if (current.projectionState == KeePassProjectionState.NONE.name) {
                    KeePassProjectionState.NONE.name
                } else {
                    KeePassProjectionState.ABORTED.name
                },
                remoteState = if (current.remoteState == KeePassRemoteOutboxState.NONE.name) {
                    KeePassRemoteOutboxState.NONE.name
                } else {
                    KeePassRemoteOutboxState.CANCELLED.name
                },
                lastError = null,
                updatedAt = now,
                completedAt = now,
            ),
        )
    }

    suspend fun markConflict(
        transactionId: String,
        currentRevision: KeePassSourceRevision,
        now: Long = System.currentTimeMillis(),
    ) = database.withTransaction {
        val current = dao.getIntent(transactionId) ?: return@withTransaction
        val message = "Unknown KDBX revision ${currentRevision.sha256}:${currentRevision.sizeBytes}"
        dao.getOutboxByTransaction(transactionId)?.let { outbox ->
            dao.updateOutbox(
                outbox.copy(
                    state = KeePassRemoteOutboxState.CONFLICT.name,
                    nextAttemptAt = null,
                    lastError = message,
                    updatedAt = now,
                ),
            )
        }
        dao.updateIntent(
            current.copy(
                commitState = KeePassWriteCommitState.CONFLICT.name,
                projectionState = if (current.projectionState == KeePassProjectionState.NONE.name) {
                    KeePassProjectionState.NONE.name
                } else {
                    KeePassProjectionState.CONFLICT.name
                },
                remoteState = if (current.remoteState == KeePassRemoteOutboxState.NONE.name) {
                    KeePassRemoteOutboxState.NONE.name
                } else {
                    KeePassRemoteOutboxState.CONFLICT.name
                },
                lastError = message,
                updatedAt = now,
            ),
        )
    }

    suspend fun getRunnableOutboxForDatabase(databaseId: Long): KeePassRemoteUploadOutbox? =
        dao.getRunnableOutboxForDatabase(databaseId)

    suspend fun getOutboxByRevision(
        databaseId: Long,
        revision: KeePassSourceRevision,
    ): KeePassRemoteUploadOutbox? = dao.getOutboxByRevision(
        databaseId = databaseId,
        revisionHash = revision.sha256,
        revisionSize = revision.sizeBytes,
    )

    suspend fun getNextRunnableOutbox(): KeePassRemoteUploadOutbox? = dao.getNextRunnableOutbox()

    suspend fun getRunnableOutboxes(limit: Int = 100): List<KeePassRemoteUploadOutbox> =
        dao.getRunnableOutboxes(limit = limit)

    suspend fun markOutboxInProgress(item: KeePassRemoteUploadOutbox, now: Long = System.currentTimeMillis()) =
        updateOutboxState(item, KeePassRemoteOutboxState.IN_PROGRESS, now = now, incrementAttempt = true)

    suspend fun markOutboxRetry(
        item: KeePassRemoteUploadOutbox,
        error: Throwable,
        retryDelayMillis: Long,
        now: Long = System.currentTimeMillis(),
    ) = updateOutboxState(
        item = item,
        state = KeePassRemoteOutboxState.RETRY,
        error = error.message ?: error.javaClass.simpleName,
        nextAttemptAt = now + retryDelayMillis.coerceAtLeast(0L),
        now = now,
    )

    suspend fun markOutboxConflict(
        item: KeePassRemoteUploadOutbox,
        error: Throwable,
        now: Long = System.currentTimeMillis(),
    ) = updateOutboxState(
        item = item,
        state = KeePassRemoteOutboxState.CONFLICT,
        error = error.message ?: error.javaClass.simpleName,
        now = now,
    )

    suspend fun markOutboxCompleted(
        item: KeePassRemoteUploadOutbox,
        now: Long = System.currentTimeMillis(),
    ) = updateOutboxState(
        item = item,
        state = KeePassRemoteOutboxState.COMPLETED,
        now = now,
    )

    suspend fun markOutboxSuperseded(
        item: KeePassRemoteUploadOutbox,
        now: Long = System.currentTimeMillis(),
    ) = updateOutboxState(
        item = item,
        state = KeePassRemoteOutboxState.SUPERSEDED,
        now = now,
    )

    private suspend fun updateOutboxState(
        item: KeePassRemoteUploadOutbox,
        state: KeePassRemoteOutboxState,
        error: String? = null,
        nextAttemptAt: Long? = null,
        now: Long,
        incrementAttempt: Boolean = false,
    ) = database.withTransaction {
        val current = dao.getOutbox(item.idempotencyKey) ?: return@withTransaction
        val completedAt = if (state.name in TERMINAL_REMOTE_STATES) now else null
        dao.updateOutbox(
            current.copy(
                state = state.name,
                attemptCount = current.attemptCount + if (incrementAttempt) 1 else 0,
                nextAttemptAt = nextAttemptAt,
                lastAttemptAt = if (incrementAttempt) now else current.lastAttemptAt,
                lastError = error,
                updatedAt = now,
                completedAt = completedAt,
            ),
        )
        val intent = dao.getIntent(current.transactionId) ?: return@withTransaction
        dao.updateIntent(
            intent.copy(
                remoteState = state.name,
                lastError = error,
                updatedAt = now,
                completedAt = if (
                    completedAt != null &&
                    intent.projectionState in setOf(
                        KeePassProjectionState.NONE.name,
                        KeePassProjectionState.APPLIED.name,
                    )
                ) now else intent.completedAt,
            ),
        )
    }

    companion object {
        private val TERMINAL_REMOTE_STATES = setOf(
            KeePassRemoteOutboxState.NONE.name,
            KeePassRemoteOutboxState.COMPLETED.name,
            KeePassRemoteOutboxState.CANCELLED.name,
            KeePassRemoteOutboxState.SUPERSEDED.name,
        )

        fun idempotencyKey(databaseId: Long, revision: KeePassSourceRevision): String =
            "keepass-upload:$databaseId:${revision.sha256}:${revision.sizeBytes}"
    }
}
