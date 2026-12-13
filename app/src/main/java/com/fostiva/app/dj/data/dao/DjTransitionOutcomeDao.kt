package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjTransitionOutcomeEntity

@Dao
interface DjTransitionOutcomeDao {

    @Query("SELECT * FROM dj_transition_outcome WHERE song_id_a = :songIdA AND song_id_b = :songIdB")
    suspend fun get(songIdA: Long, songIdB: Long): DjTransitionOutcomeEntity?

    @Query(
        "INSERT INTO dj_transition_outcome (song_id_a, song_id_b, good_count, bad_count, last_updated_at) " +
        "VALUES (:songIdA, :songIdB, :good, :bad, :now) " +
        "ON CONFLICT(song_id_a, song_id_b) DO UPDATE SET " +
        "good_count = good_count + :good, bad_count = bad_count + :bad, last_updated_at = :now",
    )
    suspend fun incrementOutcome(songIdA: Long, songIdB: Long, good: Int, bad: Int, now: Long = System.currentTimeMillis())
}
