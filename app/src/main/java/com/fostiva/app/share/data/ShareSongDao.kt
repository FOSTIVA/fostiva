package com.fostiva.app.share.data

import androidx.room.Dao
import androidx.room.Query
import com.fostiva.app.data.entity.SongEntity

/** Requêtes propres au partage (hash, recherche par taille, titres par identifiants). SongDao existant reste intact. */
@Dao
interface ShareSongDao {

    @Query("SELECT * FROM songs WHERE id IN (:ids) AND is_missing = 0")
    suspend fun getByIds(ids: List<Long>): List<SongEntity>

    @Query("UPDATE songs SET file_hash = :hash WHERE id = :id")
    suspend fun setHash(id: Long, hash: String)

    @Query("SELECT * FROM songs WHERE file_size_bytes = :size AND is_missing = 0")
    suspend fun findBySize(size: Long): List<SongEntity>

    @Query("SELECT id, title, artist, duration_ms, file_size_bytes FROM songs WHERE is_missing = 0")
    suspend fun getSongKeys(): List<SongKeyRow>

    @Query("SELECT id FROM songs WHERE file_path = :path LIMIT 1")
    suspend fun idByPath(path: String): Long?
}