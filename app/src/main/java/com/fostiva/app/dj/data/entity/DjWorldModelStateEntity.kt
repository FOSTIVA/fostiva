package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Fostiva — DJ IA : état de session persistant (ligne unique, id fixe = 0).
 * Permet de reprendre une session après un kill de l'app / redémarrage du téléphone.
 */
@Entity(tableName = "dj_world_model_state")
data class DjWorldModelStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = 0,

    /** Sérialisation JSON complète de com.fostiva.app.dj.worldmodel.WorldModelState. */
    @ColumnInfo(name = "state_json")
    val stateJson: String,

    @ColumnInfo(name = "session_started_at")
    val sessionStartedAt: Long,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)
