package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Page Statistiques : cache du clustering de genres réalisé par
 * com.fostiva.app.dj.stats.normalize.GenreNormalizer (dictionnaire
 * multilingue + repli sur similarité de tokens/Levenshtein pour les variantes
 * non répertoriées). Même principe que [NormalizedArtistEntity], appliqué à
 * `songs.genre`. N'affecte jamais l'affichage de l'onglet Genres existant.
 */
@Entity(
    tableName = "normalized_genre",
    indices = [Index(value = ["canonical_key"])],
)
data class NormalizedGenreEntity(
    @PrimaryKey
    @ColumnInfo(name = "folded_key")
    val foldedKey: String,

    @ColumnInfo(name = "canonical_key")
    val canonicalKey: String,

    @ColumnInfo(name = "canonical_display_name")
    val canonicalDisplayName: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)