package com.fostiva.app.auto

import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.resumeOrStartSession
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.dj.playback.DjPlaybackController
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Android Auto : CALLBACK de la session média (navigation, lecture, boutons, recherche vocale).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER (remplace FostivaAutoMusicService)
 * ════════════════════════════════════════════════════════════════════
 * ARCHITECTURE : FostivaMediaService est désormais un MediaLibraryService (Media3) : UNE seule session sert le téléphone
 * (notification, écran verrouillé, Bluetooth) ET la voiture. Media3 expose automatiquement le service aux clients historiques
 * (Android Auto) : plus de second service, plus de session fantôme. Ce callback :
 *  - répond à la navigation de la voiture ([onGetLibraryRoot], [onGetChildren], [onGetItem], [onSearch]) via [AutoLibrary] ;
 *  - transforme « jouer cet élément » ([onSetMediaItems]) en lecture dans le moteur Fostiva (file, modes, DJ IA) — le lecteur
 *    ExoPlayer ne reçoit JAMAIS la liste de la voiture (voir QueueAwarePlayer) ;
 *  - traite les 3 boutons personnalisés ([onCustomCommand]) ;
 *  - ne démarre JAMAIS la lecture tout seul à la connexion (exigence Android Auto).
 * Tout est journalisé (catégorie AUTO, préfixe de chaque étape) dans le fichier de logs commun.
 */
@UnstableApi
@Singleton
class FostivaLibraryCallback @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: AutoLibrary,
    private val favoritesPlaylistManager: FavoritesPlaylistManager,
    private val djPlaybackController: DjPlaybackController,
    private val log: AutoLog,
    @ApplicationScope private val scope: CoroutineScope,
) : MediaLibraryService.MediaLibrarySession.Callback {

    // ── Connexion ───────────────────────────────────────────────────────────────────────────────────────────────────

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val svc = FostivaMediaService.instance
        val song = svc?.queueManager?.currentSong
        log.i("Connexion", "client connecté : ${controller.packageName} (uid=${controller.uid})")
        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .add(AutoCustomActions.CMD_MODE).add(AutoCustomActions.CMD_REPEAT).add(AutoCustomActions.CMD_FAVORITE)
            .build()
        val players = Player.Commands.Builder().addAllCommands().build()
        val layout = AutoCustomActions.buildLayout(
            context,
            FostivaMediaService.listenMode.value,
            svc?.queueManager?.currentRepeatMode ?: com.fostiva.app.data.model.RepeatMode.OFF,
            svc != null && song != null && svc.favoriteIds.contains(song.id),
        )
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(players)
            .setCustomLayout(ImmutableList.copyOf(layout))
            .build()
    }

    // ── Boutons personnalisés ───────────────────────────────────────────────────────────────────────────────────────

    override fun onCustomCommand(
        session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
    ): ListenableFuture<SessionResult> {
        val svc = FostivaMediaService.instance
        if (svc == null) {
            log.w("Boutons", "commande ${customCommand.customAction} ignorée : service indisponible")
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_UNKNOWN))
        }
        when (customCommand.customAction) {
            AutoCustomActions.ACTION_MODE -> {
                val from = FostivaMediaService.listenMode.value
                val to = AutoCustomActions.nextMode(from)
                log.i("Boutons", "mode d'écoute : $from → $to (demandé par ${controller.packageName})")
                svc.setShuffleMode(to)
            }
            AutoCustomActions.ACTION_REPEAT -> {
                val from = svc.queueManager.currentRepeatMode
                val to = AutoCustomActions.nextRepeat(from)
                log.i("Boutons", "répétition : $from → $to")
                svc.setRepeatMode(to)
            }
            AutoCustomActions.ACTION_FAVORITE -> {
                val song = svc.queueManager.currentSong
                if (song == null) {
                    log.w("Boutons", "favori ignoré : aucun morceau en cours")
                } else {
                    val make = !svc.favoriteIds.contains(song.id)
                    log.i("Boutons", "favori « ${song.title} » : ${!make} → $make")
                    scope.launch { runCatching { favoritesPlaylistManager.syncFavorite(song.id, !make) }.onFailure { log.e("Boutons", "favori impossible", it) } }
                }
            }
            else -> {
                log.w("Boutons", "commande inconnue : ${customCommand.customAction}")
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    // ── Navigation ──────────────────────────────────────────────────────────────────────────────────────────────────

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val recent = params?.isRecent == true
        log.i("Navigation", "racine demandée par ${browser.packageName} (recent=$recent offline=${params?.isOffline} suggested=${params?.isSuggested})")
        // Indications d'affichage : dossiers en grille (pochettes), morceaux en liste.
        val extras = Bundle().apply {
            putInt(CONTENT_STYLE_BROWSABLE, STYLE_GRID)
            putInt(CONTENT_STYLE_PLAYABLE, STYLE_LIST)
        }
        val rootParams = MediaLibraryService.LibraryParams.Builder().setExtras(extras).build()
        val root = if (recent) library.recentRootItem() else library.rootItem()
        return Futures.immediateFuture(LibraryResult.ofItem(root, rootParams))
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
        page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        scope.launch(Dispatchers.IO) {
            try {
                val all = library.children(parentId)
                if (all == null) {
                    log.w("Navigation", "dossier inconnu : « $parentId »")
                    future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                } else {
                    val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
                    val slice = if (pageSize <= 0 || pageSize == Int.MAX_VALUE) all else all.drop(from).take(pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(slice), params))
                }
            } catch (e: Exception) {
                log.e("Navigation", "onGetChildren(« $parentId ») a échoué", e)
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val future = SettableFuture.create<LibraryResult<MediaItem>>()
        scope.launch(Dispatchers.IO) {
            try {
                val item = library.item(mediaId)
                if (item == null) {
                    log.w("Navigation", "élément inconnu : « $mediaId »")
                    future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                } else future.set(LibraryResult.ofItem(item, null))
            } catch (e: Exception) {
                log.e("Navigation", "onGetItem(« $mediaId ») a échoué", e)
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    // ── Recherche ───────────────────────────────────────────────────────────────────────────────────────────────────

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        scope.launch(Dispatchers.IO) {
            val n = runCatching { library.searchSongs(query).size }.getOrDefault(0)
            log.i("Recherche", "« $query » → $n résultat(s)")
            session.notifySearchResultChanged(browser, query, n, params)
        }
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
        page: Int, pageSize: Int, params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        scope.launch(Dispatchers.IO) {
            try {
                val items = library.searchItems(query)
                val from = (page.toLong() * pageSize).coerceAtMost(items.size.toLong()).toInt()
                val slice = if (pageSize <= 0 || pageSize == Int.MAX_VALUE) items else items.drop(from).take(pageSize)
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(slice), params))
            } catch (e: Exception) {
                log.e("Recherche", "résultats de « $query » impossibles", e)
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    // ── Lecture ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * « Jouer cet élément » (toucher dans la voiture, commande vocale). On exécute NOUS-MÊMES la lecture dans le moteur Fostiva
     * (file, mode courant Linéaire / DJ IA / Aléatoire, tampon DJ), puis on répond une liste VIDE : QueueAwarePlayer ignore
     * l'injection d'éléments, le lecteur garde donc la piste que le moteur vient de charger.
     */
    override fun onSetMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val empty = MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
        val first = mediaItems.getOrNull(if (startIndex in mediaItems.indices) startIndex else 0)
        val mediaId = first?.mediaId.orEmpty()
        val query = first?.requestMetadata?.searchQuery
        log.i("Lecture", "demande de ${controller.packageName} : mediaId=« $mediaId » recherche=« ${query ?: ""} » (${mediaItems.size} élément(s))")
        scope.launch(Dispatchers.IO) {
            try {
                val request: AutoPlayRequest? = when {
                    mediaId.contains(AutoIds.SONG_SEP) && mediaId.substringBeforeLast(AutoIds.SONG_SEP) == AutoLibrary.SEARCH ->
                        // Résultat de recherche touché : on joue tous les résultats à partir de celui-ci.
                        library.searchSongs(lastSearchQuery).let { hits ->
                            val id = mediaId.substringAfterLast(AutoIds.SONG_SEP).toLongOrNull()
                            val idx = hits.indexOfFirst { it.id == id }.coerceAtLeast(0)
                            if (hits.isEmpty()) null else AutoPlayRequest(hits, idx, "recherche « $lastSearchQuery »", false)
                        }
                    mediaId.isNotEmpty() -> library.resolvePlay(mediaId)
                    !query.isNullOrBlank() -> {
                        lastSearchQuery = query
                        library.searchSongs(query).takeIf { it.isNotEmpty() }?.let { AutoPlayRequest(it, 0, "voix « $query »", false) }
                    }
                    else -> null
                }
                withContext(Dispatchers.Main) {
                    val svc = FostivaMediaService.instance
                    when {
                        svc == null -> log.w("Lecture", "service indisponible, rien à lire")
                        request != null -> {
                            log.i("Lecture", "lecture de « ${request.label} » : ${request.songs.size} morceau(x), départ n°${request.startIndex + 1}, mode=${FostivaMediaService.listenMode.value}")
                            djPlaybackController.stop()   // même geste que sur le téléphone : une nouvelle liste réinitialise la séance DJ
                            svc.playSongs(request.songs, request.startIndex, null, request.curated)
                        }
                        mediaId.isEmpty() && query.isNullOrBlank() -> {
                            log.i("Lecture", "« lecture » sans élément précis → reprise (morceau mémorisé / favori / aléatoire)")
                            svc.resumeOrStartSession("Android Auto / assistant vocal")
                        }
                        else -> log.w("Lecture", "aucune piste trouvée pour mediaId=« $mediaId » recherche=« ${query ?: ""} »")
                    }
                }
            } catch (e: Exception) {
                log.e("Lecture", "onSetMediaItems a échoué", e)
            } finally {
                future.set(empty)
            }
        }
        return future
    }

    @Volatile private var lastSearchQuery: String = ""

    private companion object {
        const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val STYLE_LIST = 1
        const val STYLE_GRID = 2
    }
}