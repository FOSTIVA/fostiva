package com.fostiva.app.util

import android.content.Context
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.ui.player.PlayerUiLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Rechargement des pochettes (point UNIQUE, partagé par tous les « tirer vers le bas »).
 *
 * Extrait de AudioViewModel.refreshLibrary (page Audio) pour être réutilisé par l'écran d'une playlist
 * ([com.fostiva.app.viewmodel.PlaylistViewModel.refreshArtwork]) sans dupliquer le code :
 *  1. répare les chemins de pochette dont le fichier du cache a disparu (ré-extraction depuis le fichier audio) ;
 *  2. vide les caches d'images Coil (mémoire seule pour une liste de morceaux, mémoire + disque pour toute la bibliothèque) ;
 *  3. émet le signal [ArtworkReload] : chaque vignette refait sa requête (la génération est dans sa clé de cache).
 *
 * Chaque étape est écrite dans le fichier de logs commun.
 */
@Singleton
class ArtworkReloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songRepository: SongRepository,
    private val artworkExtractor: ArtworkExtractor,
    private val log: PlayerUiLog,
) {
    /** Bilan d'un rechargement. */
    class Result(val checked: Int, val stale: Int, val repaired: Int, val lost: Int, val generation: Int, val durationMs: Long)

    /**
     * @param songs morceaux concernés (ex. ceux d'une playlist) ; null = toute la bibliothèque (vide aussi le cache disque).
     * @param reason origine du rechargement, pour les logs.
     */
    suspend fun reload(songs: Collection<Song>?, reason: String): Result {
        val t0 = System.currentTimeMillis()
        var checked = 0
        var stale = 0
        var repaired = 0
        var lost = 0
        withContext(Dispatchers.IO) {
            val byId = songRepository.getAllSongsByIdMap()
            // Version FRAÎCHE de chaque morceau (le chemin de pochette a pu changer depuis l'affichage).
            val targets = if (songs == null) byId.values else songs.mapNotNull { byId[it.id] }
            checked = targets.size
            val broken = targets.filter { s ->
                val p = s.artworkPath
                !p.isNullOrBlank() && !p.startsWith("content:") && !p.startsWith("http") && !File(p).exists()
            }
            stale = broken.size
            for (s in broken) {
                val newPath = artworkExtractor.extractAndCache(s)
                songRepository.updateArtworkPath(s.id, newPath)
                if (newPath != null) repaired++ else lost++
            }
            val loader = coil.Coil.imageLoader(context)
            loader.memoryCache?.clear()
            if (songs == null) loader.diskCache?.clear()
        }
        val gen = ArtworkReload.bump()
        val ms = System.currentTimeMillis() - t0
        log.i(
            TAG,
            "pochettes rechargées ($reason) en $ms ms — ${if (songs == null) "toute la bibliothèque" else "$checked morceau(x)"} : " +
                    "$stale fichier(s) de pochette manquant(s) ($repaired ré-extrait(s), $lost sans pochette dans le fichier audio), " +
                    "cache Coil mémoire${if (songs == null) " + disque" else ""} vidé, génération d'affichage n°$gen",
        )
        return Result(checked, stale, repaired, lost, gen, ms)
    }

    private companion object { const val TAG = "ArtworkReloader" }
}