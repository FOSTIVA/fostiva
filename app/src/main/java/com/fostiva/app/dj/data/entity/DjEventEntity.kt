package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — DJ IA : événement d'écoute riche.
 * Capturé en PERMANENCE par com.fostiva.app.dj.session.SkipDetector, quel que soit
 * le mode de lecture actif — voir FostivaMediaService (hook permanent, observation seule).
 *
 * PAGE STATISTIQUES — index ajoutés pour les requêtes d'agrégation (par date, par
 * type d'événement, par morceau) qui n'existaient pas quand cette table ne servait
 * qu'au moteur DJ IA (lectures ponctuelles par songId). [extraMs] porte une valeur
 * dépendant du type d'événement : amplitude du saut en arrière pour SEEK_BACK,
 * durée de la pause pour PAUSED_LONG, 0 sinon.
 */
@Entity(
    tableName = "dj_event",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["song_id"]),
        Index(value = ["event_type"]),
        Index(value = ["event_type", "timestamp"]),
    ],
)
data class DjEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "song_id")
    val songId: Long,

    /** PLAYED_FULL / SKIPPED / PAUSED_LONG / SEEK_BACK / FAVORITED. */
    @ColumnInfo(name = "event_type")
    val eventType: String,

    @ColumnInfo(name = "position_ms")
    val positionMs: Long,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long,

    /** Mode de lecture actif au moment de l'événement (OFF/ON/SMART/DJ_AI). */
    @ColumnInfo(name = "playback_mode")
    val playbackMode: String,

    @ColumnInfo(name = "audio_output")
    val audioOutput: String = "unknown",

    @ColumnInfo(name = "hour_of_day")
    val hourOfDay: Int,

    @ColumnInfo(name = "is_weekend")
    val isWeekend: Boolean,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long = System.currentTimeMillis(),

    /**
     * PAGE STATISTIQUES — valeur additionnelle dépendant de [eventType] :
     * amplitude du saut en arrière (ms) pour SEEK_BACK, durée de la pause (ms)
     * pour PAUSED_LONG. 0 pour les autres types d'événements.
     */
    @ColumnInfo(name = "extra_ms", defaultValue = "0")
    val extraMs: Long = 0,

    /**
     * PAGE STATISTIQUES — temps d'écoute RÉEL du morceau (ms) : temps de lecture
     * effectivement écoulé (pauses exclues, avances/retours du curseur sans effet),
     * pour les événements PLAYED_FULL / SKIPPED. 0 pour les autres types.
     * Distinct de [positionMs] (position au moment de la sortie, utilisée par le
     * moteur DJ IA pour calculer le ratio d'écoute) : avancer le curseur de 0:05 à
     * 1:45 puis passer le morceau donne position = 105 s mais listened = 5 s.
     */
    @ColumnInfo(name = "listened_ms", defaultValue = "0")
    val listenedMs: Long = 0,
)