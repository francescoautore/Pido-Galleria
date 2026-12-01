package it.pidogalleria.app

import android.content.Context
import androidx.room.Database
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    val scanToken: Long = 0,
    // Solo per i video: impronte di tre fotogrammi ("h1,h2,h3") e risoluzione.
    val videoHashes: String? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null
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

    @Query("UPDATE media SET uri = :newUri, displayName = :displayName WHERE uri = :oldUri")
    suspend fun moveUri(oldUri: String, newUri: String, displayName: String)

    @Query("DELETE FROM media WHERE uri IN (:uris)")
    suspend fun deleteUris(uris: List<String>)
}

/**
 * Qualità e volti delle foto nei gruppi "visivamente simili". Sta in una tabella separata:
 * aggiornarla non fa rileggere né raggruppare di nuovo l'intero catalogo.
 * sizeBytes e dateModified servono a capire se il file è cambiato dopo l'analisi.
 */
@Entity(tableName = "photo_stats")
data class PhotoStats(
    @PrimaryKey val uri: String,
    val width: Int,
    val height: Int,
    val sharpness: Double,
    val faces: Int,
    /** Volti che sorridono guardando la fotocamera. */
    val engagedFaces: Int,
    val facesAnalyzed: Boolean,
    val sizeBytes: Long,
    val dateModified: Long,
    /** Volti rivolti verso la fotocamera con gli occhi aperti (criterio principale). */
    @ColumnInfo(defaultValue = "0") val lookingFaces: Int = 0
) {
    val pixels: Long get() = width.toLong() * height.toLong()
    fun matches(file: MediaFile): Boolean = sizeBytes == file.sizeBytes && dateModified == file.dateAdded
}

@Dao
interface PhotoStatsDao {
    @Query("SELECT * FROM photo_stats")
    fun observeAll(): Flow<List<PhotoStats>>

    @Query("SELECT * FROM photo_stats")
    suspend fun getAll(): List<PhotoStats>

    @Upsert
    suspend fun upsertAll(items: List<PhotoStats>)

    @Query("DELETE FROM photo_stats WHERE uri NOT IN (SELECT uri FROM media)")
    suspend fun deleteOrphans()
}

@Database(entities = [MediaFile::class, PhotoStats::class], version = 3, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun photoStatsDao(): PhotoStatsDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "pido-galleria.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
        }

        // Campi per i video simili e conteggio di chi guarda la fotocamera. Le foto già analizzate
        // vengono rianalizzate per i volti; il catalogo resta.
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `media` ADD COLUMN `videoHashes` TEXT")
                db.execSQL("ALTER TABLE `media` ADD COLUMN `videoWidth` INTEGER")
                db.execSQL("ALTER TABLE `media` ADD COLUMN `videoHeight` INTEGER")
                db.execSQL("ALTER TABLE `photo_stats` ADD COLUMN `lookingFaces` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `photo_stats` SET `facesAnalyzed` = 0")
            }
        }

        // Aggiunge solo la nuova tabella: il catalogo esistente resta, niente nuova scansione.
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photo_stats` (`uri` TEXT NOT NULL, `width` INTEGER NOT NULL, " +
                        "`height` INTEGER NOT NULL, `sharpness` REAL NOT NULL, `faces` INTEGER NOT NULL, " +
                        "`engagedFaces` INTEGER NOT NULL, `facesAnalyzed` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                        "`dateModified` INTEGER NOT NULL, PRIMARY KEY(`uri`))"
                )
            }
        }
    }
}
