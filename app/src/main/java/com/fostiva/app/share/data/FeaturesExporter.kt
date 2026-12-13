package com.fostiva.app.share.data

import com.fostiva.app.data.db.FostivaDatabase
import com.fostiva.app.dj.data.DjDatabase
import com.fostiva.app.share.log.ShareLog
import javax.inject.Inject
import javax.inject.Singleton

/** Lignes d'analyse d'un titre, exportées en JSON opaque (null = rien à envoyer). */
class ExportedFeatures(val featuresJson: String?, val djJson: String?)

/**
 * Exporte song_features (base Fostiva) et dj_song_features (base DJ) pour un titre.
 * Les analyses DJ « poison » (confiance de grille = -1 : l'analyse avait planté sur ce fichier) ne sont
 * jamais envoyées : le récepteur analysera lui-même. cluster_id n'est pas exclu ici mais ignoré à l'import.
 */
@Singleton
class FeaturesExporter @Inject constructor(
    private val db: FostivaDatabase,
    private val djDb: DjDatabase,
    private val log: ShareLog,
) {
    fun export(songId: Long): ExportedFeatures {
        val features = runCatching { RowJson.querySingle(db.openHelper.readableDatabase, "song_features", songId) }
            .onFailure { log.w("EXPORT", "song_features illisible id=$songId: ${it.message}") }.getOrNull()
        val dj = runCatching { RowJson.querySingle(djDb.openHelper.readableDatabase, "dj_song_features", songId) }
            .onFailure { log.w("EXPORT", "dj_song_features illisible id=$songId: ${it.message}") }.getOrNull()
        val djSafe = dj?.takeIf { it.optDouble("beat_grid_confidence", 0.0) != POISON }
        if (dj != null && djSafe == null) log.w("EXPORT", "analyse DJ « poison » ignorée id=$songId")
        log.i("EXPORT", "id=$songId features=${features != null} (v=${features?.optInt("version")}) dj=${djSafe != null} (v=${djSafe?.optInt("analysis_version")})")
        return ExportedFeatures(features?.toString(), djSafe?.toString())
    }

    private companion object {
        const val POISON = -1.0
    }
}