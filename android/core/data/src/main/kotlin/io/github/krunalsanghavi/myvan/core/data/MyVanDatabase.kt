package io.github.krunalsanghavi.myvan.core.data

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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** One saved drive, keyed by its start time, stored as the same JSON the web app keeps in `odx:drives`. */
@Entity(tableName = "drive")
data class DriveEntity(@PrimaryKey val t: Long, val json: String)

/**
 * The web app's other `odx:` keys that sync (settings, service records, other cars' data), kept as the
 * same JSON so nothing is lost on the way through this phone. Sync's own bookkeeping uses `odxsync:` keys.
 */
@Entity(tableName = "kv")
data class KvEntity(@PrimaryKey val key: String, val json: String)

/** The drive in progress (one row at most). */
@Entity(tableName = "checkpoint")
data class CheckpointEntity(@PrimaryKey val id: Int = 0, val json: String, val at: Long)

@Dao
interface DriveDao {
    @Query("SELECT * FROM drive ORDER BY t DESC")
    fun all(): Flow<List<DriveEntity>>

    @Query("SELECT * FROM drive ORDER BY t")
    suspend fun allOnce(): List<DriveEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(drive: DriveEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(drives: List<DriveEntity>)
}

@Dao
interface KvDao {
    @Query("SELECT * FROM kv")
    suspend fun all(): List<KvEntity>

    @Query("SELECT * FROM kv WHERE `key` = :key")
    suspend fun get(key: String): KvEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(rows: List<KvEntity>)

    @Query("DELETE FROM kv WHERE `key` = :key")
    suspend fun remove(key: String)
}

@Dao
interface CheckpointDao {
    @Query("SELECT * FROM checkpoint WHERE id = 0")
    suspend fun get(): CheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(cp: CheckpointEntity)

    @Query("DELETE FROM checkpoint")
    suspend fun clear()
}

// Schema export and migration tests come with the hardening PR (section B, Reliability).
@Database(entities = [DriveEntity::class, CheckpointEntity::class, KvEntity::class], version = 2, exportSchema = false)
abstract class MyVanDatabase : RoomDatabase() {
    abstract fun drives(): DriveDao
    abstract fun checkpoint(): CheckpointDao
    abstract fun kv(): KvDao

    companion object {
        fun open(context: Context): MyVanDatabase =
            Room.databaseBuilder(context.applicationContext, MyVanDatabase::class.java, "myvan.db")
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2)
                .build()

        /** PR 4 adds the key-value table for sync. Drives and the checkpoint are untouched. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `kv` (`key` TEXT NOT NULL, `json` TEXT NOT NULL, PRIMARY KEY(`key`))")
            }
        }
    }
}
