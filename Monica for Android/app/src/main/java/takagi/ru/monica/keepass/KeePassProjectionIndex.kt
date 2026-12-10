package takagi.ru.monica.keepass

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import takagi.ru.monica.data.LocalKeePassDatabase

/**
 * Durable freshness marker for the Room compatibility projection of one KDBX database.
 * It is written only after the projection transaction commits, so a crash can only cause
 * a redundant projection, never a skipped one.
 */
@Entity(
    tableName = "keepass_projection_index",
    foreignKeys = [
        ForeignKey(
            entity = LocalKeePassDatabase::class,
            parentColumns = ["id"],
            childColumns = ["databaseId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class KeePassProjectionIndex(
    @PrimaryKey val databaseId: Long,
    val revisionToken: String,
    val kinds: String,
    val schemaVersion: Int,
    val updatedAt: Long
) {
    companion object {
        /** Bump when the projection row shape or semantics change. */
        const val SCHEMA_VERSION = 3
    }
}

@Dao
interface KeePassProjectionIndexDao {
    @Query("SELECT * FROM keepass_projection_index WHERE databaseId = :databaseId")
    suspend fun get(databaseId: Long): KeePassProjectionIndex?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(index: KeePassProjectionIndex)

    /**
     * One-sided refreshes (only PASSWORD or only TOTP) must not erase the other
     * kind from the marker, otherwise every restart re-projects that kind.
     */
    @Transaction
    suspend fun merge(index: KeePassProjectionIndex) {
        val existing = get(index.databaseId)
        val merged = if (existing != null &&
            existing.revisionToken == index.revisionToken &&
            existing.schemaVersion == index.schemaVersion
        ) {
            existing.copy(
                kinds = (existing.kinds.decodeProjectionKinds() +
                    index.kinds.decodeProjectionKinds()).encodeProjectionKinds(),
                updatedAt = index.updatedAt
            )
        } else {
            index
        }
        upsert(merged)
    }

    @Query("DELETE FROM keepass_projection_index WHERE databaseId = :databaseId")
    suspend fun delete(databaseId: Long)
}

internal fun Set<KeePassProjectionKind>.encodeProjectionKinds(): String =
    joinToString(",") { it.name }

internal fun String.decodeProjectionKinds(): Set<KeePassProjectionKind> =
    split(',')
        .mapNotNull { runCatching { KeePassProjectionKind.valueOf(it) }.getOrNull() }
        .toSet()
