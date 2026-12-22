package com.opensource.i2pradio.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.opensource.i2pradio.recording.ScheduleTiming
import kotlinx.coroutines.flow.Flow

/**
 * What the user planned. How the recordings went is not kept here: they run while an
 * encrypted library is locked, see [com.opensource.i2pradio.recording.ScheduleStore].
 *
 * There is no foreign key on purpose. An import that replaces the library, or a
 * station that is deleted and brought back, must not take the plans along.
 */
@Entity(tableName = "scheduled_recordings")
data class ScheduledRecording(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val stationId: Long,
    /** For the list, when the station is gone. */
    val stationName: String,
    @Embedded
    val timing: ScheduleTiming,
    val isEnabled: Boolean = true
)

@Dao
interface ScheduledRecordingDao {
    @Query("SELECT * FROM scheduled_recordings ORDER BY startMinute, id")
    fun observeAll(): Flow<List<ScheduledRecording>>

    @Query("SELECT * FROM scheduled_recordings WHERE isEnabled = 1")
    suspend fun getEnabled(): List<ScheduledRecording>

    @Query("SELECT * FROM scheduled_recordings WHERE id = :id")
    suspend fun getById(id: Long): ScheduledRecording?

    /** Returns the id of a new schedule, or -1 if it was there already. */
    @Upsert
    suspend fun upsert(schedule: ScheduledRecording): Long

    @Query("UPDATE scheduled_recordings SET isEnabled = :isEnabled WHERE id = :id")
    suspend fun setEnabled(id: Long, isEnabled: Boolean)

    @Query("DELETE FROM scheduled_recordings WHERE id = :id")
    suspend fun delete(id: Long)
}
