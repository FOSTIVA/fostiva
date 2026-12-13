package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Fostiva — DJ IA : vecteur de personnalisation (ligne unique, id fixe = 0).
 * Voir com.fostiva.app.dj.ranking.PersonalizationEngine pour la structure des
 * poids et les règles de bornage/régularisation.
 */
@Entity(tableName = "dj_personalization")
data class DjPersonalizationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Int = 0,

    /** Sérialisation JSON de la map <nom_feature, poids>. */
    @ColumnInfo(name = "weights_json")
    val weightsJson: String,

    @ColumnInfo(name = "update_count")
    val updateCount: Int = 0,

    @ColumnInfo(name = "last_updated_at")
    val lastUpdatedAt: Long = System.currentTimeMillis(),
)
