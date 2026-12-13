package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Fostiva — Page Statistiques : AGRÉGATS PRÉCALCULÉS (quatre petites tables, tenues à jour à chaque événement).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — CORRECTIF PERFORMANCE (historique d'écoute volumineux)
 * ════════════════════════════════════════════════════════════════════
 * AVANT : chaque ouverture de l'écran Statistiques relisait et regroupait TOUS les événements `dj_event` de la période
 * (jusqu'à plusieurs centaines de milliers de lignes après des années d'usage) : le temps de chargement croissait avec
 * l'ancienneté de l'utilisateur.
 * MAINTENANT : chaque événement met à jour, au moment où il est enregistré (voir [com.fostiva.app.dj.stats.engine.StatsAggregateWriter]),
 * de petits compteurs regroupés par JOUR LOCAL. L'écran lit ces compteurs : au pire un enregistrement par jour (ou par
 * couple jour/morceau), quel que soit le nombre d'écoutes. `dj_event` reste la source de vérité (jamais purgé) : les
 * agrégats sont reconstruits automatiquement s'ils sont vides ou incohérents (voir StatsRepository.ensureAggregates).
 *
 * Le « jour » est le numéro de jour LOCAL : (horodatage + décalage du fuseau) / 86 400 000.
 * Les colonnes ont une valeur par défaut 0 pour permettre « INSERT OR IGNORE puis UPDATE +n » (l'UPSERT SQL n'existe pas
 * avant Android 9 et l'application vise Android 8.0+).
 */

/** Totaux d'un jour : un enregistrement par jour où il y a eu au moins un événement. */
@Entity(tableName = "stats_daily")
data class StatsDailyEntity(
    @PrimaryKey @ColumnInfo(name = "day") val day: Long,
    @ColumnInfo(name = "played_full", defaultValue = "0") val playedFull: Int = 0,
    @ColumnInfo(name = "skipped", defaultValue = "0") val skipped: Int = 0,
    @ColumnInfo(name = "seek_back", defaultValue = "0") val seekBack: Int = 0,
    @ColumnInfo(name = "paused_long", defaultValue = "0") val pausedLong: Int = 0,
    @ColumnInfo(name = "favorited", defaultValue = "0") val favorited: Int = 0,
    @ColumnInfo(name = "immediate_replays", defaultValue = "0") val immediateReplays: Int = 0,
    @ColumnInfo(name = "listened_ms", defaultValue = "0") val listenedMs: Long = 0,
)

/** Nombre de lectures par jour ET par heure de la journée (au plus 24 enregistrements par jour). */
@Entity(tableName = "stats_day_hour", primaryKeys = ["day", "hour"])
data class StatsDayHourEntity(
    @ColumnInfo(name = "day") val day: Long,
    @ColumnInfo(name = "hour") val hour: Int,
    @ColumnInfo(name = "plays", defaultValue = "0") val plays: Int = 0,
)

/** Lectures et temps écouté par jour ET par morceau : sert aux classements, artistes, genres, favoris. */
@Entity(tableName = "stats_song_day", primaryKeys = ["day", "song_id"])
data class StatsSongDayEntity(
    @ColumnInfo(name = "day") val day: Long,
    @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "plays", defaultValue = "0") val plays: Int = 0,
    @ColumnInfo(name = "listened_ms", defaultValue = "0") val listenedMs: Long = 0,
)

/** Données « à vie » d'un morceau : première lecture (0 = jamais lu), nombre de lectures, replays immédiats. */
@Entity(tableName = "stats_song")
data class StatsSongEntity(
    @PrimaryKey @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "first_played_at", defaultValue = "0") val firstPlayedAt: Long = 0,
    @ColumnInfo(name = "plays", defaultValue = "0") val plays: Int = 0,
    @ColumnInfo(name = "immediate_replays", defaultValue = "0") val immediateReplays: Int = 0,
)