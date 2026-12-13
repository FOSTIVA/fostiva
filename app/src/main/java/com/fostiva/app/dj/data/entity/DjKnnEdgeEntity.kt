package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Fostiva — DJ IA : arête du graphe de voisins précalculé.
 * Une ligne = "depuis [songId], le voisin [neighborSongId] a un score [score]".
 * [componentsJson] détaille la décomposition du score (audio/artiste/camelot/mood/
 * historique utilisateur) — utile pour le logging/debug (voir DjLogger, catégorie RANKING).
 */
@Entity(tableName = "dj_knn_edge", primaryKeys = ["song_id", "neighbor_song_id"])
data class DjKnnEdgeEntity(
    @ColumnInfo(name = "song_id")
    val songId: Long,

    @ColumnInfo(name = "neighbor_song_id")
    val neighborSongId: Long,

    @ColumnInfo(name = "score")
    val score: Float,

    @ColumnInfo(name = "rank")
    val rank: Int,

    /** true = voisin direct (passe 1), false = voisin-de-voisin (passe 2, exploration uniquement). */
    @ColumnInfo(name = "is_direct")
    val isDirect: Boolean = true,

    @ColumnInfo(name = "components_json")
    val componentsJson: String = "{}",
)
