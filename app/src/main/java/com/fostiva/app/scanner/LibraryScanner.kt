package com.fostiva.app.scanner

import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Scanner : Orchestrateur principal
 *
 * Pipeline complet :
 *   1. [MediaStoreScanner.scanAll]         → liste brute des fichiers audio (durée minimale appliquée)
 *   2. filtre des dossiers exclus          → Préférences › Bibliothèque › Dossiers exclus
 *   3. [ScanDiffEngine.applyDiff]          → diff + insert/update/missing en DB
 *   4. [SongRepository.deleteStaleMissingSongs] → nettoyage des pistes absentes
 *      depuis plus de 30 jours
 *
 * FIX CYCLE HILT :
 *   SettingsRepository a été retiré du constructeur car il dépend lui-même de
 *   LibraryScanner → cycle circulaire Hilt. Les réglages sont lus directement depuis
 *   UserPreferences (déjà injecté ici).
 *
 * REFONTE PRÉFÉRENCES :
 *  - plus de « dossiers inclus » : le scan explore tout le stockage, seule l'exclusion existe ;
 *  - la durée minimale (réglable, 30 s par défaut) est réellement transmise au scanner MediaStore ;
 *  - correction du filtre d'exclusion : « /Music » excluait aussi « /Music2 » (simple préfixe de texte) —
 *    la comparaison se fait maintenant sur des frontières de dossier ;
 *  - les réglages effectivement appliqués sont écrits dans le fichier de logs commun (catégorie SETTINGS).
 */
@Singleton
class LibraryScanner @Inject constructor(
    private val mediaStoreScanner: MediaStoreScanner,
    private val scanDiffEngine: ScanDiffEngine,
    private val songRepository: SongRepository,
    private val userPreferences: UserPreferences,
    private val djLogger: DjLogger,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    companion object {
        private const val STALE_MISSING_THRESHOLD_MS = 30L * 24 * 60 * 60 * 1000
        private const val LOG_TAG = "[Scan]"
    }

    // ── État du scan ──────────────────────────────────────────────────

    private val _scanResults = MutableSharedFlow<ScanResult>(replay = 1)

    val scanResults: SharedFlow<ScanResult> = _scanResults.asSharedFlow()

    @Volatile
    var isScanning: Boolean = false
        private set

    private fun log(message: String) = djLogger.log(DjLogger.Category.SETTINGS, "$LOG_TAG $message")

    // ── Lancement ─────────────────────────────────────────────────────

    fun scan(force: Boolean = false) {
        if (isScanning) {
            Timber.d("Scan ignoré — déjà en cours")
            log("Demande ignorée : un scan est déjà en cours (force=$force).")
            return
        }
        appScope.launch {
            val autoScan    = userPreferences.autoScan.first()
            val lastScan    = userPreferences.lastScanTimestamp.first()
            val firstLaunch = lastScan == 0L

            val shouldScan = force || autoScan || firstLaunch

            if (!shouldScan) {
                Timber.d("Scan ignoré — autoScan désactivé, force=false, déjà scanné")
                log("Scan ignoré : analyse au démarrage désactivée, pas de demande forcée, bibliothèque déjà analysée.")
                return@launch
            }

            Timber.i("Lancement scan — force=$force, autoScan=$autoScan, firstLaunch=$firstLaunch")
            log("Lancement : force=$force, analyseAuDémarrage=$autoScan, premierLancement=$firstLaunch.")
            runScan()
        }
    }

    // ── Pipeline interne ──────────────────────────────────────────────

    private suspend fun runScan() {
        isScanning = true
        val startTime = System.currentTimeMillis()

        try {
            _scanResults.emit(ScanResult.Started)
            Timber.i("Scan bibliothèque : démarrage")

            // ── Réglages appliqués à CE scan ───────────────────────────
            val minDurationSec = userPreferences.minTrackDurationSec.first()
            val excludedJson = userPreferences.excludedFoldersJson.first()
            val excludedFolders = if (excludedJson.isBlank()) emptyList()
            else excludedJson.split("|").filter { it.isNotBlank() }
            log(
                "Réglages appliqués : durée minimale=${minDurationSec}s · ${excludedFolders.size} dossier(s) exclu(s)" +
                        if (excludedFolders.isEmpty()) "." else " : ${excludedFolders.joinToString(" | ")}"
            )

            // ── Étape 1 : MediaStore ───────────────────────────────────
            val allScannedSongs = mediaStoreScanner.scanAll(minDurationMs = minDurationSec * 1000L)

            // ── Étape 2 : dossiers exclus ──────────────────────────────
            val scannedSongs = if (excludedFolders.isEmpty()) allScannedSongs
            else allScannedSongs.filterNot { song -> excludedFolders.any { isInsideFolder(song.filePath, it) } }
            val total = scannedSongs.size
            if (excludedFolders.isNotEmpty()) {
                Timber.i("Filtre dossiers : ${allScannedSongs.size} scannes -> $total apres filtrage")
            }
            log(
                "MediaStore : ${allScannedSongs.size} piste(s) ≥ ${minDurationSec}s" +
                        if (excludedFolders.isNotEmpty()) " → ${allScannedSongs.size - total} écartée(s) par les exclusions → $total retenue(s)." else " → $total retenue(s)."
            )

            Timber.i("MediaStore : $total pistes trouvées")

            if (total == 0) {
                Timber.w("Aucune piste trouvée — vérifier la permission READ_MEDIA_AUDIO")
                log("⚠ Aucune piste retenue — vérifier l'autorisation audio, la durée minimale et les exclusions.")
                _scanResults.emit(
                    ScanResult.Completed(
                        newSongs     = 0,
                        updatedSongs = 0,
                        missingSongs = 0,
                        totalSongs   = 0,
                        durationMs   = System.currentTimeMillis() - startTime,
                    )
                )
                return
            }

            // ── Étape 3 : Diff + persistance ───────────────────────────
            val diffResult = scanDiffEngine.applyDiff(scannedSongs) { processed, totalCount ->
                appScope.launch {
                    _scanResults.emit(ScanResult.Progress(processed, totalCount))
                }
            }

            // ── Étape 4 : Nettoyage des pistes périmées ────────────────
            val threshold = System.currentTimeMillis() - STALE_MISSING_THRESHOLD_MS
            songRepository.deleteStaleMissingSongs(threshold)

            // ── Étape 5 : Mise à jour du timestamp de scan ─────────────
            userPreferences.setLastScanTimestamp(System.currentTimeMillis())

            val durationMs = System.currentTimeMillis() - startTime
            Timber.i("Scan terminé en ${durationMs}ms : +${diffResult.newSongs} / ~${diffResult.updatedSongs} / !${diffResult.missingSongs}")
            log("Terminé en ${durationMs}ms : +${diffResult.newSongs} nouvelle(s), ~${diffResult.updatedSongs} mise(s) à jour, !${diffResult.missingSongs} manquante(s), total=$total.")

            _scanResults.emit(
                ScanResult.Completed(
                    newSongs     = diffResult.newSongs,
                    updatedSongs = diffResult.updatedSongs,
                    missingSongs = diffResult.missingSongs,
                    totalSongs   = total,
                    durationMs   = durationMs,
                )
            )

        } catch (e: Exception) {
            Timber.e(e, "Scan échoué")
            djLogger.logError(DjLogger.Category.SETTINGS, "$LOG_TAG Scan échoué", e)
            _scanResults.emit(ScanResult.Failed(e.localizedMessage ?: "Erreur inconnue"))
        } finally {
            isScanning = false
        }
    }

    /** « /storage/emulated/0/Music » contient « …/Music/x.mp3 » mais PAS « …/Music2/x.mp3 ». */
    private fun isInsideFolder(filePath: String, folder: String): Boolean {
        val root = folder.trimEnd('/')
        return filePath == root || filePath.startsWith("$root/")
    }
}