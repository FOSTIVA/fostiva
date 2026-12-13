package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjUserSequenceEntity

@Dao
interface DjUserSequenceDao {

    @Query("SELECT * FROM dj_user_sequence")
    suspend fun getAll(): List<DjUserSequenceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DjUserSequenceEntity)

    /** Hygiène : supprime les enchaînements anciens et sans force (jamais confirmés depuis longtemps). */
    @Query("DELETE FROM dj_user_sequence WHERE updated_at < :cutoffMs AND strength < 0.05")
    suspend fun purgeStale(cutoffMs: Long): Int
}