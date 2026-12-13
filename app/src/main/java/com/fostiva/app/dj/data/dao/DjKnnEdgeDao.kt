package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjKnnEdgeEntity

@Dao
interface DjKnnEdgeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(edges: List<DjKnnEdgeEntity>)

    @Query("DELETE FROM dj_knn_edge WHERE song_id = :songId")
    suspend fun clearForSong(songId: Long)

    @Query(
        "SELECT * FROM dj_knn_edge WHERE song_id = :songId AND is_direct = 1 " +
        "ORDER BY rank ASC LIMIT :limit",
    )
    suspend fun getDirectNeighbors(songId: Long, limit: Int): List<DjKnnEdgeEntity>

    @Query(
        "SELECT * FROM dj_knn_edge WHERE song_id = :songId AND is_direct = 0 " +
        "ORDER BY rank ASC LIMIT :limit",
    )
    suspend fun getSecondPassNeighbors(songId: Long, limit: Int): List<DjKnnEdgeEntity>

    @Query("SELECT COUNT(DISTINCT song_id) FROM dj_knn_edge")
    suspend fun countIndexedSongs(): Int
}
