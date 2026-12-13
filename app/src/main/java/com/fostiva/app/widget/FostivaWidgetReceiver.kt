package com.fostiva.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.math.abs

/**
 * Receiver du widget Fostiva.
 *
 * ═══ CORRECTIONS ANTÉRIEURES (conservées) ═══
 *
 * 1. WIDGET JAMAIS MIS À JOUR : [buildTrackChangedIntent] cible EXPLICITEMENT cette classe (intent
 *    explicite → livraison garantie, sans dépendre des intent-filters) ; l'action est aussi déclarée
 *    au manifeste par cohérence. [onReceive] écrit ensuite l'état dans le DataStore de chaque
 *    glanceId, puis redessine.
 * 2. BROADCAST ÉTENDU : pochette, ▶/⏸, progression (envoyée ~1 fois par seconde pendant la lecture),
 *    id de la piste et état favori (fourni par FostivaMediaService, qui observe la base).
 *
 * ═══ CETTE VERSION ═══
 *
 * 3. FIABILITÉ AU DÉMARRAGE / APRÈS MISE À JOUR (« Impossible de charger le widget ») :
 *    • toute exception levée dans [onReceive] est désormais interceptée ET tracée (un receiver qui
 *      plante au démarrage du processus faisait afficher « Impossible de charger le widget ») ;
 *    • sur APPWIDGET_UPDATE (démarrage du téléphone, mise à jour de l'app, ajout d'un widget) l'état
 *      sauvegardé est assaini : après un redémarrage, le DataStore contient encore « ▶ en lecture »
 *      alors que plus rien ne joue → le widget affichait ⏸ à tort. Si le service de lecture n'est
 *      pas en train de jouer, on force isPlaying = false avant de redessiner.
 *    (Les autres causes — layout initial avec attributs de thème, bitmaps trop gros — sont corrigées
 *    dans les ressources XML et dans [WidgetBitmaps].)
 *
 * 4. ALBUM : le grand widget affiche « artiste • album ». Le broadcast du service ne transporte pas
 *    l'album : il est lu en base (SongRepository.findById) UNIQUEMENT quand la piste change, puis mémorisé
 *    dans l'état du widget — aucune requête pendant les mises à jour de progression. Le service de
 *    lecture n'est donc pas modifié.
 *
 * 5. PAS DE REDESSIN INUTILE : le service diffuse la progression chaque seconde ; si rien de visible
 *    n'a changé (même piste, même ▶/⏸, même favori, progression < 0,2 % d'écart) le redessin est
 *    ignoré (économie de batterie : chaque redessin Glance lance un Worker).
 *
 * 6. CRASH CORRIGÉ (injection Hilt) : les champs @Inject ne sont lus qu'APRÈS super.onReceive() (voir [onReceive]) ;
 *    de plus, [receiverScope] porte un CoroutineExceptionHandler : le widget ne peut plus faire planter l'app.
 *
 * 7. LOGS : tout est tracé dans le fichier de log commun (catégorie WIDGET) : réception des
 *    broadcasts système, changements de piste, de ▶/⏸, de favori, nombre de mises à jour de
 *    progression, erreurs.
 */
@AndroidEntryPoint
class FostivaWidgetReceiver : GlanceAppWidgetReceiver() {

    @Inject lateinit var songRepository: SongRepository
    @Inject lateinit var djLogger: DjLogger

    override val glanceAppWidget: GlanceAppWidget = FostivaWidgetContent()

    // Filet ultime : une exception non interceptée dans une coroutine du widget ne doit JAMAIS faire
    // planter l'application (le widget est accessoire, la lecture de musique ne doit pas en dépendre).
    private val receiverScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
                CoroutineExceptionHandler { _, t -> WidgetLog.e(null, TAG, "exception non interceptée dans une coroutine du widget", t) },
    )

    override fun onReceive(context: Context, intent: Intent) {
        // ORDRE IMPÉRATIF (correction du crash « l'app plante dès qu'un morceau démarre ») :
        // Hilt injecte les champs @Inject (djLogger, songRepository) dans Hilt_FostivaWidgetReceiver.onReceive,
        // c'est-à-dire À L'INTÉRIEUR de super.onReceive(). Lire ces champs AVANT cet appel (comme le faisait la
        // version précédente avec WidgetLog.attach(djLogger)) lève UninitializedPropertyAccessException au
        // premier broadcast — donc au démarrage du premier morceau — et tue le processus.
        try {
            super.onReceive(context, intent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WidgetLog.e(context, TAG, "exception dans GlanceAppWidgetReceiver.onReceive (action=${intent.action})", e)
        }

        // Garde-fou : si l'injection n'a pas eu lieu, on trace (via EntryPoint) et on abandonne proprement.
        if (!::djLogger.isInitialized || !::songRepository.isInitialized) {
            WidgetLog.e(context, TAG, "injection Hilt absente (djLogger/songRepository non initialisés) — broadcast ignoré, action=${intent.action}")
            return
        }
        WidgetLog.attach(djLogger)

        when (intent.action) {
            ACTION_TRACK_CHANGED               -> handleTrackChanged(context, intent)
            AppWidgetManager.ACTION_APPWIDGET_UPDATE -> handleSystemUpdate(context, intent)
        }
    }

    // ── APPWIDGET_UPDATE : démarrage du téléphone, mise à jour de l'app, ajout d'un widget ──────

    private fun handleSystemUpdate(context: Context, intent: Intent) {
        val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.toList().orEmpty()
        val serviceState = FostivaMediaService.playbackState.value
        WidgetLog.section(context, "Widget : APPWIDGET_UPDATE (démarrage / mise à jour / ajout)")
        WidgetLog.i(context, TAG, "APPWIDGET_UPDATE ids=$ids — état du service de lecture : ${serviceState::class.simpleName}")

        receiverScope.launch {
            try {
                val glanceIds = GlanceAppWidgetManager(context).getGlanceIds(FostivaWidgetContent::class.java)
                if (serviceState !is PlaybackState.Playing) {
                    glanceIds.forEach { glanceId ->
                        FostivaWidgetContent.resetPlayingFlag(context, glanceId)
                    }
                    WidgetLog.i(context, TAG, "état assaini : isPlaying=false sur ${glanceIds.size} widget(s) (rien ne joue)")
                }
                FostivaWidgetContent().updateAll(context)
                WidgetLog.i(context, TAG, "redessin demandé pour ${glanceIds.size} widget(s)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WidgetLog.e(context, TAG, "échec de l'assainissement / redessin après APPWIDGET_UPDATE", e)
            }
        }
    }

    // ── Broadcast du service de lecture ─────────────────────────────────────────────────────────

    private fun handleTrackChanged(context: Context, intent: Intent) {
        val title       = intent.getStringExtra(EXTRA_SONG_TITLE)   ?: return
        val artist      = intent.getStringExtra(EXTRA_SONG_ARTIST)  ?: ""
        val artworkPath = intent.getStringExtra(EXTRA_ARTWORK_PATH) ?: ""
        val isPlaying   = intent.getBooleanExtra(EXTRA_IS_PLAYING, false)
        val progress    = intent.getFloatExtra(EXTRA_PROGRESS, 0f)
        val songId      = intent.getLongExtra(EXTRA_SONG_ID, -1L)
        val isFavorite  = intent.getBooleanExtra(EXTRA_IS_FAVORITE, false)

        receiverScope.launch {
            try {
                val glanceIds = GlanceAppWidgetManager(context).getGlanceIds(FostivaWidgetContent::class.java)
                if (glanceIds.isEmpty()) {
                    WidgetLog.iOnChange(context, "$TAG-aucun", "vide", "aucun widget placé sur l'écran d'accueil : broadcast ignoré")
                    return@launch
                }

                val previous = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceIds.first())
                val prevSongId   = previous[FostivaWidgetContent.PREF_SONG_ID]
                val prevPlaying  = previous[FostivaWidgetContent.PREF_IS_PLAYING]
                val prevFavorite = previous[FostivaWidgetContent.PREF_IS_FAVORITE]
                val prevProgress = previous[FostivaWidgetContent.PREF_PROGRESS] ?: 0f
                val sameTrack    = prevSongId == songId &&
                        previous[FostivaWidgetContent.PREF_TITLE] == title &&
                        previous[FostivaWidgetContent.PREF_ARTWORK_PATH] == artworkPath

                // Rien de visible n'a changé (cas normal d'un tick de progression trop petit) → on ne redessine pas.
                if (sameTrack && prevPlaying == isPlaying && prevFavorite == isFavorite &&
                    abs(prevProgress - progress) < MIN_PROGRESS_DELTA
                ) {
                    return@launch
                }

                // Album : lu en base seulement quand la piste change.
                val album = if (sameTrack) previous[FostivaWidgetContent.PREF_ALBUM].orEmpty() else resolveAlbum(context, songId)

                // ── Logs : uniquement les vrais changements ────────────────────────────────────
                if (!sameTrack) {
                    WidgetLog.section(context, "Widget : nouvelle piste")
                    WidgetLog.i(
                        context, TAG,
                        "piste id=$songId '$title' — '$artist' — album='$album' artwork=" +
                                (if (artworkPath.isBlank()) "aucune (logo affiché)" else artworkPath) +
                                " favori=$isFavorite playing=$isPlaying widgets=${glanceIds.size}",
                    )
                } else {
                    if (prevPlaying != isPlaying) WidgetLog.i(context, TAG, "lecture ${if (isPlaying) "▶ reprise" else "⏸ pause"} (piste id=$songId)")
                    if (prevFavorite != isFavorite) WidgetLog.i(context, TAG, "favori → $isFavorite (piste id=$songId)")
                }
                if (tickCount.incrementAndGet() % PROGRESS_LOG_EVERY == 0) {
                    WidgetLog.i(
                        context, TAG,
                        "progression ${"%.1f".format(progress * 100)} % — ${tickCount.get()} mises à jour depuis le début du processus",
                    )
                }

                glanceIds.forEach { glanceId ->
                    FostivaWidgetContent.updateWidgetState(
                        context     = context,
                        glanceId    = glanceId,
                        title       = title,
                        artist      = artist,
                        album       = album,
                        isPlaying   = isPlaying,
                        progress    = progress,
                        artworkPath = artworkPath,
                        songId      = songId,
                        isFavorite  = isFavorite,
                    )
                }
                FostivaWidgetContent().updateAll(context)

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WidgetLog.e(context, TAG, "erreur de mise à jour du widget ('$title')", e)
            }
        }
    }

    /** Album de la piste (vide pour l'entrée externe, dont l'id est négatif et qui n'existe pas en base). */
    private suspend fun resolveAlbum(context: Context, songId: Long): String {
        if (songId < 0L) return ""
        return try {
            songRepository.findById(songId)?.album.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WidgetLog.e(context, TAG, "album introuvable en base (id=$songId)", e)
            ""
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetLog.i(context, TAG, "onEnabled : premier widget Fostiva ajouté à l'écran d'accueil")
        receiverScope.launch {
            runCatching { FostivaWidgetContent().updateAll(context) }
                .onFailure { WidgetLog.e(context, TAG, "onEnabled : redessin initial impossible", it) }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetLog.i(context, TAG, "onDisabled : dernier widget Fostiva retiré")
    }

    companion object {
        private const val TAG = "Receiver"

        /** Écart de progression minimal (0,2 % ≈ 0,5 s sur un morceau de 4 min) justifiant un redessin. */
        private const val MIN_PROGRESS_DELTA = 0.002f
        private const val PROGRESS_LOG_EVERY = 30

        private val tickCount = AtomicInteger(0)

        const val ACTION_TRACK_CHANGED = "com.fostiva.app.ACTION_TRACK_CHANGED"

        const val EXTRA_SONG_TITLE   = "extra_song_title"
        const val EXTRA_SONG_ARTIST  = "extra_song_artist"
        const val EXTRA_SONG_ID      = "extra_song_id"
        const val EXTRA_ARTWORK_PATH = "extra_artwork_path"
        const val EXTRA_IS_PLAYING   = "extra_is_playing"
        const val EXTRA_PROGRESS     = "extra_progress"
        const val EXTRA_IS_FAVORITE  = "extra_is_favorite"

        /**
         * Construit l'intent broadcast complet pour le widget.
         * Inclut toutes les données nécessaires pour le rendu sans accès DB.
         * (Signature inchangée : appelée par FostivaMediaService.)
         */
        fun buildTrackChangedIntent(
            context    : Context,
            songId     : Long,
            title      : String,
            artist     : String,
            artworkPath: String?,
            isPlaying  : Boolean,
            progress   : Float = 0f,
            isFavorite : Boolean = false,
        ): Intent = Intent(context, FostivaWidgetReceiver::class.java).apply {
            action = ACTION_TRACK_CHANGED
            putExtra(EXTRA_SONG_ID,     songId)
            putExtra(EXTRA_SONG_TITLE,  title)
            putExtra(EXTRA_SONG_ARTIST, artist)
            putExtra(EXTRA_ARTWORK_PATH, artworkPath ?: "")
            putExtra(EXTRA_IS_PLAYING,  isPlaying)
            putExtra(EXTRA_PROGRESS,    progress)
            putExtra(EXTRA_IS_FAVORITE, isFavorite)
        }
    }
}