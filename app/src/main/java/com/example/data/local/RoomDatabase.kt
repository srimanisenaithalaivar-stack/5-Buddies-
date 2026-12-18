package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "pending_messages")
data class PendingMessageEntity(
    @PrimaryKey val localId: String,
    val senderId: String,
    val senderName: String,
    val senderPhotoUrl: String,
    val type: String,
    val plaintext: String,
    val replyToId: String = "",
    val replyToSender: String = "",
    val replyToPreview: String = "",
    val forwardedFrom: String = "",
    val localAttachmentUri: String = "",
    val attachmentName: String = "",
    val attachmentMime: String = "",
    val attachmentSize: Long = 0L,
    val attachmentDurationMs: Long = 0L,
    val status: String = "QUEUED", // QUEUED, SENDING, FAILED
    val errorMessage: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_media")
data class LocalMediaEntity(
    @PrimaryKey val attachmentId: String,
    val messageId: String,
    val fileName: String,
    val mimeType: String,
    val category: String, // IMAGE, VIDEO, DOCUMENT, AUDIO, VOICE
    val sizeBytes: Long,
    val localPath: String,
    val sha256: String,
    val downloadedAtMs: Long = System.currentTimeMillis(),
    val lastAccessedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "hidden_messages")
data class HiddenMessageEntity(
    @PrimaryKey val messageId: String,
    val userId: String,
    val hiddenAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "cached_messages")
data class CachedMessageEntity(
    @PrimaryKey val messageId: String,
    val groupId: String,
    val senderId: String,
    val senderName: String,
    val decryptedText: String,
    val type: String,
    val createdAtMs: Long
)

@Dao
interface PendingMessageDao {
    @Query("SELECT * FROM pending_messages WHERE senderId = :userId ORDER BY createdAtMs ASC")
    fun observePending(userId: String): Flow<List<PendingMessageEntity>>

    @Query("SELECT * FROM pending_messages WHERE senderId = :userId AND status IN ('QUEUED', 'FAILED') ORDER BY createdAtMs ASC")
    suspend fun getQueuedOnce(userId: String): List<PendingMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PendingMessageEntity)

    @Query("DELETE FROM pending_messages WHERE localId = :localId")
    suspend fun deleteById(localId: String)
}

@Dao
interface LocalMediaDao {
    @Query("SELECT * FROM local_media ORDER BY downloadedAtMs DESC")
    fun observeAll(): Flow<List<LocalMediaEntity>>

    @Query("SELECT * FROM local_media WHERE attachmentId = :attachmentId LIMIT 1")
    suspend fun getByAttachmentId(attachmentId: String): LocalMediaEntity?

    @Query("SELECT * FROM local_media WHERE messageId = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): LocalMediaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LocalMediaEntity)

    @Query("DELETE FROM local_media WHERE attachmentId = :attachmentId")
    suspend fun deleteById(attachmentId: String)

    @Query("DELETE FROM local_media WHERE category = :category")
    suspend fun deleteByCategory(category: String)

    @Query("DELETE FROM local_media")
    suspend fun clearAll()
}

@Dao
interface HiddenMessageDao {
    @Query("SELECT messageId FROM hidden_messages WHERE userId = :userId")
    fun observeHiddenIds(userId: String): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun hideMessage(entity: HiddenMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun hideMessages(entities: List<HiddenMessageEntity>)
}

@Dao
interface CachedMessageDao {
    @Query("SELECT * FROM cached_messages WHERE groupId = 'our_gang' ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<CachedMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CachedMessageEntity>)

    @Query("DELETE FROM cached_messages")
    suspend fun clearAll()
}

@Database(
    entities = [
        PendingMessageEntity::class,
        LocalMediaEntity::class,
        HiddenMessageEntity::class,
        CachedMessageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class BuddiesDatabase : RoomDatabase() {
    abstract fun pendingMessageDao(): PendingMessageDao
    abstract fun localMediaDao(): LocalMediaDao
    abstract fun hiddenMessageDao(): HiddenMessageDao
    abstract fun cachedMessageDao(): CachedMessageDao

    companion object {
        @Volatile
        private var INSTANCE: BuddiesDatabase? = null

        fun getInstance(context: Context): BuddiesDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    BuddiesDatabase::class.java,
                    "buddies_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
