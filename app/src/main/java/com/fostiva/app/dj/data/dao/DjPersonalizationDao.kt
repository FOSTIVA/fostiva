package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjPersonalizationEntity

@Dao
interface DjPersonalizationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: DjPersonalizationEntity)

    @Query("SELECT * FROM dj_personalization WHERE id = 0")
    suspend fun get(): DjPersonalizationEntity?

    @Query("DELETE FROM dj_personalization WHERE id = 0")
    suspend fun reset()
}
