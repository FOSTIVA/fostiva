package com.fostiva.app.share.protocol

/** Une ligne du manifeste : l'essentiel pour afficher la proposition et dédupliquer côté récepteur. */
data class ManifestEntry(
    val index: Int,
    val title: String,
    val artist: String,
    val album: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val sha256: String,
    val ext: String,
)