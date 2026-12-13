package com.fostiva.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Entité Room : Playlist
 *
 * Table : `playlists`
 *
 * Stocke les métadonnées d'une liste de lecture créée par l'utilisateur.
 * Les pistes associées sont dans la table de jointure [PlaylistSongCrossRef].
 *
 * Modèle domaine correspondant : [Playlist].
 * Les champs calculés ([Playlist.songCount], [Playlist.totalDurationMs])
 * sont obtenus via JOIN dans [PlaylistDao] et ne sont pas stockés ici.
 */
@Entity(tableName = "playlists")
data class PlaylistEntity(

    /** ID auto-généré par Room. */
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** Nom de la playlist affiché dans l'UI. */
    @ColumnInfo(name = "name")
    val name: String,

    /**
     * Chemin vers l'artwork de couverture (optionnel).
     * Généralement l'artworkPath de la première piste de la liste.
     * Null = fallback gradient généré par [ArtworkFallbackGenerator].
     */
    @ColumnInfo(name = "cover_path")
    val coverPath: String? = null,

    /** Timestamp Unix (ms) de création de la playlist. */
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    /** Timestamp Unix (ms) de la dernière modification (ajout/suppression/réordre). */
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)
