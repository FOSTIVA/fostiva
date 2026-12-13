package com.fostiva.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Entité Room : Table `songs`
 *
 * Index sur [filePath] : lookup O(1) lors du diff de scan ([ScanDiffEngine]).
 * Index sur [isFavorite] : filtre rapide pour l'onglet Favoris.
 * Index sur [artist], [album] : tri et groupement dans les DAOs.
 * Index sur [fileHash], [fileSizeBytes] : déduplication du partage de musique (taille d'abord, hash ensuite).
 *
 * [fileHash] : SHA-256 du fichier complet, calculé À LA DEMANDE par le partage (null tant qu'il n'a pas
 * été nécessaire). Le scan réécrit la ligne si le fichier change, ce qui remet le hash à null.
 *
 * Conversions domaine : [SongEntity.toDomain()] / [Song.toEntity()]
 * définies dans [EntityMapper.kt].
 */
@Entity(
    tableName = "songs",
    indices = [
        Index(value = ["file_path"], unique = true),
        Index(value = ["artist"]),
        Index(value = ["album"]),
        Index(value = ["is_favorite"]),
        Index(value = ["added_at"]),
        Index(value = ["file_hash"]),
        Index(value = ["file_size_bytes"]),
    ],
)
data class SongEntity(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "media_store_uri")
    val mediaStoreUri: String,

    @ColumnInfo(name = "file_path")
    val filePath: String,

    // ── Métadonnées ───────────────────────────────────────────────────
    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "artist")
    val artist: String,

    @ColumnInfo(name = "album_artist")
    val albumArtist: String = "",

    @ColumnInfo(name = "album")
    val album: String,

    @ColumnInfo(name = "genre")
    val genre: String = "",

    @ColumnInfo(name = "track_number")
    val trackNumber: Int = 0,

    @ColumnInfo(name = "disc_number")
    val discNumber: Int = 1,

    @ColumnInfo(name = "year")
    val year: Int = 0,

    @ColumnInfo(name = "isrc")
    val isrc: String = "",

    // ── Données techniques ────────────────────────────────────────────
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long,

    @ColumnInfo(name = "file_size_bytes")
    val fileSizeBytes: Long = 0,

    @ColumnInfo(name = "format")
    val format: String = "",

    @ColumnInfo(name = "bitrate")
    val bitrate: Int = 0,

    @ColumnInfo(name = "sample_rate")
    val sampleRate: Int = 0,

    // ── Artwork ───────────────────────────────────────────────────────
    @ColumnInfo(name = "artwork_path")
    val artworkPath: String? = null,

    // ── État utilisateur ──────────────────────────────────────────────
    @ColumnInfo(name = "is_favorite")
    val isFavorite: Boolean = false,

    @ColumnInfo(name = "is_missing")
    val isMissing: Boolean = false,

    // ── Smart Shuffle ─────────────────────────────────────────────────
    @ColumnInfo(name = "is_smart_shuffle_analyzed")
    val isSmartShuffleAnalyzed: Boolean = false,

    @ColumnInfo(name = "bpm")
    val bpm: Float = 0f,

    // ── Horodatages ───────────────────────────────────────────────────
    @ColumnInfo(name = "added_at")
    val addedAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "last_modified_at")
    val lastModifiedAt: Long = 0,

    // ── Partage de musique ────────────────────────────────────────────
    @ColumnInfo(name = "file_hash")
    val fileHash: String? = null,
)