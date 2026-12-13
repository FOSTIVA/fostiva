package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Fostiva — DJ IA : centroïde d'un cluster (voir com.fostiva.app.dj.index.ClusterBuilder). */
@Entity(tableName = "dj_cluster")
data class DjClusterEntity(
    @PrimaryKey
    @ColumnInfo(name = "cluster_id")
    val clusterId: Int,

    /** Centroïde EffNet (1280 floats), sérialisé JSON. */
    @ColumnInfo(name = "centroid_json")
    val centroidJson: String,

    @ColumnInfo(name = "song_count")
    val songCount: Int,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
)
