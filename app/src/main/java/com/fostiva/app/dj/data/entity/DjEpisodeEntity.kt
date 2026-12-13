package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Fostiva — DJ IA : mémoire épisodique ("tu adorais tel artiste il y a plusieurs mois").
 * Détecté périodiquement par com.fostiva.app.dj.memory.EpisodicMemory à partir de
 * l'agrégation de dj_event par artiste/genre/semaine — pas de calcul temps réel.
 */
@Entity(tableName = "dj_episode")
data class DjEpisodeEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** "artist" ou "genre". */
    @ColumnInfo(name = "entity_type")
    val entityType: String,

    @ColumnInfo(name = "entity_value")
    val entityValue: String,

    @ColumnInfo(name = "affinity_score")
    val affinityScore: Float,

    @ColumnInfo(name = "last_seen_at")
    val lastSeenAt: Long,

    /** ACTIVE / DORMANT (candidat à la résurgence) / RESURFACED. */
    @ColumnInfo(name = "status")
    val status: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)
