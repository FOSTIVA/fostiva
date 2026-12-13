package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.NormalizedGenreEntity

@Dao
interface NormalizedGenreDao {

    @Query("SELECT * FROM normalized_genre WHERE folded_key = :foldedKey LIMIT 1")
    suspend fun find(foldedKey: String): NormalizedGenreEntity?

    @Query("SELECT * FROM normalized_genre")
    suspend fun getAll(): List<NormalizedGenreEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: NormalizedGenreEntity)
}