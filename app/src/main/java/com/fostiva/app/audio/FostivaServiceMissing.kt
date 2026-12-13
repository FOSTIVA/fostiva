package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.Song
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileNotFoundException

/**
 * Fostiva — Service de lecture : fichiers audio introuvables (supprimés hors de l'app, carte SD retirée, etc.).
 *
 * NOUVEAU FICHIER. Règle générale : un morceau dont le fichier n'existe plus n'est JAMAIS un blocage. Le lecteur
 *  1. le détecte AVANT de le charger ([isSongFileAvailable]) ou quand ExoPlayer signale « fichier introuvable » ;
 *  2. l'écrit clairement dans les logs (catégorie PLAYBACK : « FICHIER INTROUVABLE … passage au suivant ») ;
 *  3. le marque « manquant » en base (la bibliothèque et le DJ IA ne le proposent plus ; un scan le rétablit
 *     si le fichier revient) ;
 *  4. le retire de la file et passe directement au suivant, comme un skip ([skipUnavailableSong]).
 * Garde-fou : au-delà de [MAX_CONSECUTIVE_UNAVAILABLE_SKIPS] morceaux introuvables d'affilée, on cesse d'enchaîner
 * (l'erreur habituelle s'affiche) pour ne jamais boucler.
 */

internal const val MAX_CONSECUTIVE_UNAVAILABLE_SKIPS = 25

/**
 * true si le fichier de [song] est lisible. Pour une URI MediaStore, on ouvre réellement le fichier (la seule
 * vérification fiable avec le stockage cloisonné d'Android) ; seule une « FileNotFoundException » prouve
 * l'absence — tout autre doute (permission, erreur du fournisseur) laisse le lecteur tenter la lecture.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.isSongFileAvailable(song: Song): Boolean {
    val uri = resolveUri(song)
    return try {
        when (uri.scheme) {
            "content" -> { contentResolver.openFileDescriptor(uri, "r")?.close(); true }
            "file", null -> File(uri.path ?: song.filePath).exists()
            else -> true
        }
    } catch (e: FileNotFoundException) {
        false
    } catch (e: Exception) {
        djLogger.logWarn(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "contrôle de présence impossible pour #${song.id} '${song.title}' (${e.javaClass.simpleName} : ${e.message}) — lecture tentée quand même",
        )
        true
    }
}

/**
 * Ignore [song] (le morceau EN COURS, introuvable) : journal clair, marquage « manquant », retrait de la file et
 * passage au suivant (ou arrêt s'il n'y en a pas). Retourne false si le garde-fou d'enchaînement est atteint
 * (rien n'a alors été ignoré : l'appelant garde son comportement d'erreur habituel).
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.skipUnavailableSong(song: Song, reason: String): Boolean {
    val cat = com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK
    consecutiveUnavailableSkips++
    if (consecutiveUnavailableSkips > MAX_CONSECUTIVE_UNAVAILABLE_SKIPS) {
        djLogger.logError(cat, "⛔ $MAX_CONSECUTIVE_UNAVAILABLE_SKIPS fichiers introuvables d'affilée — on arrête d'enchaîner (dernier : #${song.id} '${song.title}')", null)
        consecutiveUnavailableSkips = 0
        return false
    }
    djLogger.logWarn(
        cat,
        "⚠ FICHIER INTROUVABLE : #${song.id} '${song.title}' — ${song.artist} (${song.filePath}) — $reason → " +
                "morceau ignoré, passage au suivant (introuvables d'affilée : $consecutiveUnavailableSkips/$MAX_CONSECUTIVE_UNAVAILABLE_SKIPS)",
    )
    appScope.launch {
        runCatching { songRepository.markMissingByPaths(listOf(song.filePath)) }
            .onSuccess { djLogger.log(cat, "#${song.id} '${song.title}' marqué « manquant » en base (retiré des listes et des propositions du DJ IA ; un scan le rétablira si le fichier revient)") }
            .onFailure { djLogger.logWarn(cat, "marquage « manquant » impossible pour #${song.id} : ${it.message}") }
    }
    purgeSongs(setOf(song.id))
    return true
}