package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Fostiva — DJ IA : statistique "cet enchaînement A→B a-t-il bien marché chez cet
 * utilisateur ?". Alimente un petit bonus sur l'arête correspondante du graphe.
 */
@Entity(tableName = "dj_transition_outcome", primaryKeys = ["song_id_a", "song_id_b"])
data class DjTransitionOutcomeEntity(
    @ColumnInfo(name = "song_id_a")
    val songIdA: Long,

    @ColumnInfo(name = "song_id_b")
    val songIdB: Long,

    @ColumnInfo(name = "good_count")
    val goodCount: Int = 0,

    @ColumnInfo(name = "bad_count")
    val badCount: Int = 0,

    @ColumnInfo(name = "last_updated_at")
    val lastUpdatedAt: Long = System.currentTimeMillis(),
)
