package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjClusterEntity

@Dao
interface DjClusterDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(clusters: List<DjClusterEntity>)

    @Query("SELECT * FROM dj_cluster")
    suspend fun getAll(): List<DjClusterEntity>

    @Query("DELETE FROM dj_cluster")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM dj_cluster")
    suspend fun count(): Int
}
