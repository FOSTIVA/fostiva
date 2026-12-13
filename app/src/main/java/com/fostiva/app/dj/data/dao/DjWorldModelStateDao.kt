package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjWorldModelStateEntity

@Dao
interface DjWorldModelStateDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(state: DjWorldModelStateEntity)

    @Query("SELECT * FROM dj_world_model_state WHERE id = 0")
    suspend fun get(): DjWorldModelStateEntity?
}
