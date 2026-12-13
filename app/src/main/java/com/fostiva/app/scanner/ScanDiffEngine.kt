package com.fostiva.app.scanner

import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.util.ArtworkExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Scanner : Moteur de diff
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTIONS APPLIQUÉES
 * ════════════════════════════════════════════════════════════════════
 *
 * FIX ICÔNES IDENTIQUES (suite) :
 *
 * [applyDiff] commence maintenant par :
 *   1. Appeler [ArtworkExtractor.purgeBadCacheEntries] → supprime "0.jpg".
 *   2. Identifier toutes les chansons en DB dont artworkPath pointe vers
 *      le fichier "0.jpg" corrompu ([findCorruptedArtworkSongs]).
 *   3. Forcer le recalcul de l'artwork pour ces chansons avec leur vrai ID.
 *      ([rebuildArtworkForCorrupted]).
 *
 * Cette réparation se fait UNE SEULE FOIS : dès que "0.jpg" est supprimé
 * et les artworkPath recalculés, les scans suivants ne touchent plus ces chansons.
 *
 * FIX RACE CONDITION id=0 (inchangé depuis round 2) :
 *   insertSongs d'abord → IDs Room réels → extractAndCache avec vrais IDs.
 */
@Singleton
class ScanDiffEngine @Inject constructor(
    private val songRepository   : SongRepository,
    private val mediaStoreScanner: MediaStoreScanner,
    private val artworkExtractor : ArtworkExtractor,
) {
    data class DiffResult(
        val newSongs    : Int,
        val updatedSongs: Int,
        val missingSongs: Int,
        val repairedArtwork: Int,
    )

    suspend fun applyDiff(
        scannedSongs: List<Song>,
        onProgress  : (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): DiffResult = withContext(Dispatchers.IO) {

        // ── ÉTAPE 0 : Purge du cache corrompu "0.jpg" ─────────────────────────
        artworkExtractor.purgeBadCacheEntries()

        // ── ÉTAPE 1 : Réparer les artworks corrompus existants ────────────────
        val repairedCount = rebuildCorruptedArtwork()

        // ── ÉTAPE 2 : Diff normal ─────────────────────────────────────────────
        val total = scannedSongs.size
        Timber.d("ScanDiff: $total pistes scannées")

        val existingByPath: Map<String, Song> = songRepository.getAllSongsAsMap()
        val scannedPaths     = scannedSongs.map { it.filePath }.toSet()
        val existingPathsSet = existingByPath.keys

        val toInsert = mutableListOf<Song>()
        val toUpdate = mutableListOf<Song>()

        scannedSongs.forEachIndexed { index, scanned ->
            onProgress(index + 1, total)
            val existing = existingByPath[scanned.filePath]

            if (existing == null) {
                // Nouvelle chanson — enrichir metadata, artwork APRÈS insert
                val enriched = mediaStoreScanner.enrichWithMetadataRetriever(scanned)
                toInsert.add(enriched)
            } else {
                // Chanson existante — mettre à jour si modifiée
                if (scanned.lastModifiedAt > existing.lastModifiedAt) {
                    val enriched    = mediaStoreScanner.enrichWithMetadataRetriever(scanned)
                    val artworkPath = artworkExtractor.extractAndCache(
                        enriched.copy(id = existing.id)
                    )
                    toUpdate.add(
                        enriched.copy(
                            id                     = existing.id,
                            artworkPath            = artworkPath,
                            isFavorite             = existing.isFavorite,
                            isSmartShuffleAnalyzed = existing.isSmartShuffleAnalyzed,
                            bpm                    = existing.bpm,
                            addedAt                = existing.addedAt,
                        )
                    )
                }
            }
        }

        // Insérer les nouvelles chansons → Room assigne les IDs
        if (toInsert.isNotEmpty()) {
            val insertedIds: List<Long> = songRepository.insertSongs(toInsert)
            Timber.d("ScanDiff: ${toInsert.size} insérées → IDs: ${insertedIds.take(5)}…")

            // Extraire artwork APRÈS insert (vrais IDs Room)
            toInsert.forEachIndexed { index, song ->
                val realId = insertedIds.getOrNull(index) ?: return@forEachIndexed
                if (realId == -1L) return@forEachIndexed  // IGNORE conflict
                val artworkPath = artworkExtractor.extractAndCache(song.copy(id = realId))
                if (artworkPath != null) {
                    songRepository.updateArtworkPath(realId, artworkPath)
                }
            }
        }

        if (toUpdate.isNotEmpty()) {
            songRepository.updateSongs(toUpdate)
            Timber.d("ScanDiff: ${toUpdate.size} mises à jour")
        }

        // Pistes manquantes
        val missingPaths = existingPathsSet - scannedPaths
        if (missingPaths.isNotEmpty()) {
            songRepository.markMissingByPaths(missingPaths.toList())
            Timber.d("ScanDiff: ${missingPaths.size} pistes manquantes")
        }

        DiffResult(
            newSongs       = toInsert.size,
            updatedSongs   = toUpdate.size,
            missingSongs   = missingPaths.size,
            repairedArtwork = repairedCount,
        )
    }

    /**
     * Identifie et répare les chansons dont artworkPath pointe vers "0.jpg".
     *
     * Ce fichier est maintenant supprimé par purgeBadCacheEntries().
     * On force le recalcul de l'artwork pour chaque chanson corrompue
     * en utilisant son vrai ID Room (déjà dans la DB).
     *
     * @return Nombre de chansons réparées.
     */
    private suspend fun rebuildCorruptedArtwork(): Int {
        val badPath = artworkExtractor.badCachePath()
        val allSongs = songRepository.getAllSongsAsMap().values.toList()

        // Trouver les chansons avec artworkPath = ".../0.jpg" (exact ou se terminant par /0.jpg)
        val corrupted = allSongs.filter { song ->
            val ap = song.artworkPath
            ap != null && (ap == badPath || ap.endsWith("/0.jpg") || ap.endsWith("\\0.jpg"))
        }

        if (corrupted.isEmpty()) return 0
        Timber.i("ScanDiff: ${corrupted.size} chansons avec artwork corrompu → recalcul")

        var repaired = 0
        corrupted.forEach { song ->
            // Effacer l'ancienne valeur corrompue en DB d'abord
            songRepository.updateArtworkPath(song.id, null)

            // Recalculer avec le vrai ID
            val newPath = artworkExtractor.extractAndCache(song)
            songRepository.updateArtworkPath(song.id, newPath)

            if (newPath != null) repaired++
        }

        Timber.i("ScanDiff: $repaired artworks réparés sur ${corrupted.size}")
        return repaired
    }
}
