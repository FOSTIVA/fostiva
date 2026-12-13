package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.dj.data.entity.NormalizedArtistEntity

@Dao
interface NormalizedArtistDao {

    @Query("SELECT * FROM normalized_artist WHERE folded_key = :foldedKey LIMIT 1")
    suspend fun find(foldedKey: String): NormalizedArtistEntity?

    /** Toutes les clés pliées déjà connues — utilisé pour le clustering flou d'une nouvelle variante. */
    @Query("SELECT * FROM normalized_artist")
    suspend fun getAll(): List<NormalizedArtistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: NormalizedArtistEntity)
}