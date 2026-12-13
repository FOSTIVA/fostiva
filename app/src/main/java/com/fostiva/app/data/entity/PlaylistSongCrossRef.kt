package com.fostiva.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Fostiva — Entité Room : Table de jointure Playlist ↔ Song (M2M)
 *
 * Table : `playlist_songs`
 *
 * Relation many-to-many entre [PlaylistEntity] et [SongEntity].
 * Une piste peut appartenir à plusieurs playlists ; une playlist contient
 * plusieurs pistes dans un ordre défini par [position].
 *
 * Clé primaire composite : (playlist_id, song_id) — une piste ne peut
 * apparaître qu'une seule fois dans une même playlist.
 *
 * Cascade :
 *   - Suppression d'une playlist → suppression de toutes ses entrées de jointure.
 *   - Suppression d'une piste → suppression de ses entrées dans toutes les playlists.
 *     (Les pistes manquantes [SongEntity.isMissing] sont conservées en DB
 *      jusqu'à suppression explicite par l'utilisateur.)
 */
@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlist_id", "song_id"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["id"],
            childColumns = ["song_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["playlist_id"]),
        Index(value = ["song_id"]),
    ],
)
data class PlaylistSongCrossRef(

    /** FK vers playlists(id). */
    @ColumnInfo(name = "playlist_id")
    val playlistId: Long,

    /** FK vers songs(id). */
    @ColumnInfo(name = "song_id")
    val songId: Long,

    /**
     * Position de la piste dans la playlist (base 0).
     * Mis à jour lors du drag & drop dans [PlaylistDetailScreen].
     * [PlaylistDao] trie les pistes par ce champ via ORDER BY.
     */
    @ColumnInfo(name = "position")
    val position: Int,

    /** Timestamp Unix (ms) d'ajout de la piste à cette playlist. */
    @ColumnInfo(name = "added_at")
    val addedAt: Long = System.currentTimeMillis(),
)
