package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.fostiva.app.dj.data.entity.ListeningSessionEntity

@Dao
interface ListeningSessionDao {

    @Insert
    suspend fun insert(session: ListeningSessionEntity): Long

    @Update
    suspend fun update(session: ListeningSessionEntity)

    @Query("SELECT * FROM listening_session ORDER BY ended_at_ms DESC LIMIT 1")
    suspend fun getMostRecent(): ListeningSessionEntity?

    @Query("SELECT * FROM listening_session WHERE started_at_ms >= :sinceMs ORDER BY started_at_ms DESC")
    suspend fun getSince(sinceMs: Long): List<ListeningSessionEntity>

    @Query("SELECT * FROM listening_session ORDER BY (ended_at_ms - started_at_ms) DESC LIMIT 1")
    suspend fun getLongest(): ListeningSessionEntity?

    @Query("SELECT COUNT(*) FROM listening_session")
    suspend fun count(): Int

    @Query("SELECT AVG(ended_at_ms - started_at_ms) FROM listening_session")
    suspend fun getAverageDurationMs(): Double?
}