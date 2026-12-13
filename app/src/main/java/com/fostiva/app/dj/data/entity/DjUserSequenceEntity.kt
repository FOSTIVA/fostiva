package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Fostiva — DJ IA : enchaînement A→B CHOISI PAR L'UTILISATEUR (NOUVEAU).
 *
 * Alimenté quand l'utilisateur place lui-même B après A dans la file (ordre respecté) et l'écoute vraiment ;
 * remis à zéro s'il passe B trop vite ou le retire de la file. [strength] ∈ [0,1] est la force COURANTE
 * (avant décroissance temporelle) ; le boost réellement appliqué au ranking vaut
 * strength × décroissance × MAX_SEQUENCE_BOOST (voir UserSequenceModel / DjLookaheadConfig).
 * Distinct de [DjTransitionOutcomeEntity] (bon/mauvais sur les propositions du DJ IA) : ici c'est un signal
 * EXPLICITE de l'utilisateur, avec sa propre échelle et sa propre réversibilité.
 */
@Entity(tableName = "dj_user_sequence", primaryKeys = ["song_id_a", "song_id_b"])
data class DjUserSequenceEntity(
    @ColumnInfo(name = "song_id_a") val songIdA: Long,
    @ColumnInfo(name = "song_id_b") val songIdB: Long,
    @ColumnInfo(name = "strength") val strength: Float,
    @ColumnInfo(name = "confirms") val confirms: Int,
    @ColumnInfo(name = "rejects") val rejects: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)