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
import kotlinx.coroutines.flow.Flow

/** One saved drive, keyed by its start time, stored as the same JSON the web app keeps in `odx:drives`. */
@Entity(tableName = "drive")
data class DriveEntity(@PrimaryKey val t: Long, val json: String)

/** The drive in progress (one row at most). */
@Entity(tableName = "checkpoint")
data class CheckpointEntity(@PrimaryKey val id: Int = 0, val json: String, val at: Long)

@Dao
interface DriveDao {
    @Query("SELECT * FROM drive ORDER BY t DESC")
    fun all(): Flow<List<DriveEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(drive: DriveEntity)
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
@Database(entities = [DriveEntity::class, CheckpointEntity::class], version = 1, exportSchema = false)
abstract class MyVanDatabase : RoomDatabase() {
    abstract fun drives(): DriveDao
    abstract fun checkpoint(): CheckpointDao

    companion object {
        fun open(context: Context): MyVanDatabase =
            Room.databaseBuilder(context.applicationContext, MyVanDatabase::class.java, "myvan.db")
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }
}
