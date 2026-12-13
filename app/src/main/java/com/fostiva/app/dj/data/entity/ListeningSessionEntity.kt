package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Page Statistiques : une session d'écoute continue, détectée par
 * com.fostiva.app.dj.stats.engine.StatsAggregationEngine à chaque événement
 * PLAYED_FULL/SKIPPED (voir §10 de la relecture externe — le seuil de "trou"
 * entre deux sessions est une décision produit, PAS une vérité universelle : voir
 * com.fostiva.app.dj.stats.SessionConfig.SESSION_GAP_MS, configurable).
 *
 * [startedAtMs] est estimé comme (timestamp de l'événement − position lue), donc
 * approximatif si des pauses ont eu lieu pendant la première piste de la session.
 * [endedAtMs] correspond au timestamp du DERNIER événement de la session — la fin
 * réelle de la dernière piste (quelques dizaines de secondes de plus) n'est pas
 * comptée, ce qui est un choix assumé de simplicité plutôt que d'exactitude
 * absolue sur une métrique déjà approximative par nature.
 */
@Entity(
    tableName = "listening_session",
    indices = [Index(value = ["ended_at_ms"])],
)
data class ListeningSessionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "started_at_ms")
    val startedAtMs: Long,

    @ColumnInfo(name = "ended_at_ms")
    val endedAtMs: Long,

    @ColumnInfo(name = "songs_played_count")
    val songsPlayedCount: Int = 1,
) {
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
}