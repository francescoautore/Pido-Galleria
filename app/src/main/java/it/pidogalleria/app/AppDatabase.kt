package it.pidogalleria.app

import android.content.Context
import androidx.room.Database
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "media")
data class MediaFile(
    @PrimaryKey val uri: String,
    val displayName: String,
    val kind: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateAdded: Long,
    val durationMs: Long = 0,
    val sha256: String,
    val perceptualHash: Long? = null,
    val audioTitleKey: String = "",
    val keepForNow: Boolean? = null,
    val scanToken: Long = 0
)

data class KeepFlag(val uri: String, val keepForNow: Boolean)

@Dao
interface MediaDao {
    @Query("SELECT * FROM media ORDER BY kind, displayName COLLATE NOCASE")
    fun observeAll(): Flow<List<MediaFile>>

    @Query("SELECT uri, keepForNow FROM media WHERE keepForNow IS NOT NULL")
    fun observeKeepFlags(): Flow<List<KeepFlag>>

    @Query("SELECT * FROM media")
    suspend fun getAll(): List<MediaFile>

    @Upsert
    suspend fun upsertAll(items: List<MediaFile>)

    @Query("DELETE FROM media WHERE scanToken != :token")
    suspend fun deleteNotSeen(token: Long)

    @Query("UPDATE media SET keepForNow = :keep WHERE uri = :uri")
    suspend fun setKeep(uri: String, keep: Boolean)

    @Query("UPDATE media SET keepForNow = NULL WHERE uri = :uri")
    suspend fun clearKeep(uri: String)

    @Query("DELETE FROM media WHERE uri IN (:uris)")
    suspend fun deleteUris(uris: List<String>)
}

@Database(entities = [MediaFile::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "pido-galleria.db"
            ).build().also { instance = it }
        }
    }
}
