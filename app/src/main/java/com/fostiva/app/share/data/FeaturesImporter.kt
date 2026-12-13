package com.fostiva.app.share.data

import android.database.sqlite.SQLiteDatabase
import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.db.FostivaDatabase
import com.fostiva.app.dj.data.DjDatabase
import com.fostiva.app.share.log.ShareLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

class FeaturesImportResult(val features: Boolean, val dj: Boolean)

/**
 * Importe les analyses reçues pour un titre déjà présent en base (id local). Chaque bloc n'est importé
 * que si sa version d'analyse est identique à celle de CE téléphone ; sinon on ne fait rien et les workers
 * existants ré-analysent le titre (décision produit : « le récepteur ré-analyse »).
 */
@Singleton
class FeaturesImporter @Inject constructor(
    private val db: FostivaDatabase,
    private val djDb: DjDatabase,
    private val songDao: SongDao,
    private val log: ShareLog,
) {
    suspend fun import(songId: Long, featuresJson: String?, djJson: String?): FeaturesImportResult =
        withContext(Dispatchers.IO) {
            var f = false
            var d = false
            if (featuresJson != null) f = importFeatures(songId, featuresJson)
            if (djJson != null) d = importDj(songId, djJson)
            if (f) db.invalidationTracker.refreshVersionsAsync()
            if (d) djDb.invalidationTracker.refreshVersionsAsync()
            FeaturesImportResult(f, d)
        }

    private suspend fun importFeatures(songId: Long, text: String): Boolean {
        val json = JSONObject(text)
        val version = json.optInt("version")
        if (version != AnalysisVersions.FEATURES) {
            log.w("IMPORT", "id=$songId song_features version $version != locale ${AnalysisVersions.FEATURES} → ré-analyse locale")
            return false
        }
        val database = db.openHelper.writableDatabase
        val cv = RowJson.toContentValues(json, RowJson.columns(database, "song_features"), emptySet(), mapOf("song_id" to songId))
        database.insert("song_features", SQLiteDatabase.CONFLICT_REPLACE, cv)
        songDao.markSmartShuffleAnalyzed(songId, json.optDouble("bpm", 0.0).toFloat())
        log.i("IMPORT", "id=$songId song_features importé (${cv.size()} colonnes) bpm=${json.optDouble("bpm", 0.0)}")
        return true
    }

    private fun importDj(songId: Long, text: String): Boolean {
        val json = JSONObject(text)
        val version = json.optInt("analysis_version")
        if (version != AnalysisVersions.DJ) {
            log.w("IMPORT", "id=$songId dj_song_features version $version != locale ${AnalysisVersions.DJ} → ré-analyse locale")
            return false
        }
        val database = djDb.openHelper.writableDatabase
        // cluster_id est relatif à l'index DJ de l'émetteur : on l'exclut, l'index local le recalculera.
        val cv = RowJson.toContentValues(json, RowJson.columns(database, "dj_song_features"), setOf("cluster_id"), mapOf("song_id" to songId))
        database.insert("dj_song_features", SQLiteDatabase.CONFLICT_REPLACE, cv)
        log.i("IMPORT", "id=$songId dj_song_features importé (${cv.size()} colonnes)")
        return true
    }
}