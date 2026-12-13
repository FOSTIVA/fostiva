package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjEpisodeEntity

@Dao
interface DjEpisodeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(episode: DjEpisodeEntity)

    @Query("SELECT * FROM dj_episode WHERE status = 'DORMANT' ORDER BY affinity_score DESC LIMIT :limit")
    suspend fun getDormantCandidates(limit: Int = 10): List<DjEpisodeEntity>

    @Query("SELECT * FROM dj_episode WHERE entity_type = :type AND entity_value = :value LIMIT 1")
    suspend fun find(type: String, value: String): DjEpisodeEntity?

    @Query("UPDATE dj_episode SET status = :status, updated_at = :now WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM dj_episode")
    suspend fun getAll(): List<DjEpisodeEntity>
}
