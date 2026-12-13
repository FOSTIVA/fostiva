package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import com.fostiva.app.util.DeviceCapability
import androidx.lifecycle.viewModelScope
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.MediaServiceConnection
import com.fostiva.app.audio.QueueManager
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.i18n.UiText
import com.fostiva.app.ui.background.BackgroundLog
import com.fostiva.app.ui.background.SceneTraits
import com.fostiva.app.ui.background.ScenePalettes
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.session.DjLookaheadConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

/**
 * Fostiva — ViewModel : Page de lecture
 *
 * CORRECTION MAJEURE (voir discussion de conception) : l'ancien "DJ IA"/Smart Shuffle
 * (shuffle/SmartShuffleEngine + toute sa logique de session/refill) est SUPPRIMÉ.
 * Il n'existe plus que TROIS modes : Linéaire (OFF), Shuffle (ON, aléatoire simple,
 * géré entièrement par QueueManager), et DJ IA (SMART — nom d'enum conservé pour ne
 * pas casser tout le reste du code qui le référence, mais sa signification a changé :
 * ce n'est plus "Smart Shuffle", c'est exclusivement le nouveau module dj/).
 *
 * Tant que le DJ IA n'est pas encore prêt (analyse en cours — voir
 * [com.fostiva.app.dj.playback.DjPlaybackController.isReady]), le mode SMART
 * retombe temporairement sur un tirage aléatoire simple (voir [pickRandomFallback])
 * pour ne jamais laisser l'utilisateur sans musique — puis bascule automatiquement
 * sur le DJ IA dès qu'il devient prêt, sans action supplémentaire de l'utilisateur
 * (l'utilisateur est prévenu par notification — voir DjReadinessNotifier — et par
 * toast au moment de la bascule réelle).
 *
 * ════════════════════════════════════════════════════════════════════
 * v5 — DJ IA PRÉDICTIF (voir discussion) — le tampon est maintenant géré par DjTopUpCoordinator (côté service, pour Android Auto)
 * ════════════════════════════════════════════════════════════════════
 * Le DJ IA ne choisit plus UN morceau à la fois : [DjTopUpCoordinator.runPass] maintient un TAMPON de
 * [DjLookaheadConfig.LOOKAHEAD_SIZE] (5) prédictions dans QueueManager (DÉPLACÉ dans le service : voir DjTopUpCoordinator). Chaque prédiction est
 * faite sur la moyenne roulante des 7 derniers morceaux de la séance (jouées + déjà prédites —
 * voir DjPlaybackController.predictNext) et ajoutée DÈS qu'elle est prête : la 1re apparaît
 * en quelques instants, l'utilisateur peut donc skipper sans attendre que les 5 soient calculées.
 * L'UI ne voit que la 1re (QueueManager.queue), les autres restent cachées (anti-surcharge).
 * La file MANUELLE de l'utilisateur n'est jamais touchée par le DJ IA.
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val connection               : MediaServiceConnection,
    private val songRepository           : SongRepository,
    private val queueManager             : QueueManager,
    private val userPreferences          : UserPreferences,
    private val favoritesPlaylistManager : FavoritesPlaylistManager,
    private val djPlaybackController     : com.fostiva.app.dj.playback.DjPlaybackController,
    private val djSkipDetector           : com.fostiva.app.dj.session.SkipDetector,
    // CORRECTIF (voir discussion — "je ne vois jamais le DJ IA prendre la main") :
    // nécessaire pour tracer le remplacement de file dans le même fichier de log que le
    // reste du module DJ IA (avant, seul Timber/logcat le voyait — invisible dans les
    // logs consultables par l'utilisateur).
    private val djLogger                 : com.fostiva.app.dj.util.DjLogger,
    // AJOUT (fonds sans pochette) : tempo/énergie déjà analysés → mouvement de la scène « spotlights » ; journal des fonds.
    private val songFeaturesRepository   : SongFeaturesRepository,
    private val backgroundLog            : BackgroundLog,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContextForCapability: android.content.Context,
) : ViewModel() {

    // ── État de lecture ───────────────────────────────────────────────

    val playbackState: StateFlow<PlaybackState> = FostivaMediaService.playbackState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaybackState.Idle)

    val currentSong: StateFlow<Song?> = playbackState
        .map { it.currentSong }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val isPlaying: StateFlow<Boolean> = playbackState
        .map { it.isPlaying }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val positionMs: StateFlow<Long> = playbackState
        .map { it.positionMs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val durationMs: StateFlow<Long> = playbackState
        .map { it.durationMs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    // NOUVEAU — favoris sur la page de lecture (bouton cœur sous ▶/⏸).
    // Même source de vérité que le menu ⋮ de la page Audio
    // (AudioViewModel.favouriteIds / toggleFavourite) : songRepository.
    // observeFavorites()/setFavorite() — pas de logique dupliquée, juste
    // le même repository exposé ici pour que la page de lecture reste
    // toujours en phase avec le reste de l'app (favori depuis le menu ⋮
    // OU depuis le cœur → même état, mis à jour partout instantanément).
    val favouriteIds: StateFlow<Set<Long>> = songRepository.observeFavorites()
        .map { favs -> favs.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /**
     * Mode d'écoute (Linéaire / Shuffle / DJ IA) publié par le SERVICE à tous les états, y compris « rien de chargé » :
     * au lancement, le mode mémorisé (Préférences › Reprise de la lecture) est restauré avant tout morceau, l'interface
     * doit donc l'afficher dès l'état Idle (avant, il retombait sur « Linéaire » tant qu'aucun morceau ne jouait).
     */
    val shuffleMode: StateFlow<ShuffleMode> = FostivaMediaService.listenMode

    val repeatMode: StateFlow<RepeatMode> = playbackState
        .map { state ->
            when (state) {
                is PlaybackState.Playing -> state.repeatMode
                is PlaybackState.Paused  -> state.repeatMode
                else                     -> queueManager.currentRepeatMode
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RepeatMode.OFF)

    /** true = le mode "DJ IA" est sélectionné (qu'il soit déjà actif ou en attente de disponibilité). */
    val isDjModeSelected: StateFlow<Boolean> = shuffleMode
        .map { it == ShuffleMode.SMART }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val currentIndex: StateFlow<Int> = playbackState
        .map { queueManager.index }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val queue: StateFlow<List<Song>> = playbackState
        .map { queueManager.queue }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ── Fonds de la page Lecture (voir Préférences › Apparence) ───────

    /** Mode de fond (dynamique complet / pochettes seules / fond perso seul / aucun). */
    val backgroundMode: StateFlow<BackgroundMode> = userPreferences.backgroundMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackgroundMode.DYNAMIC_FULL)

    /**
     * Faisceaux (spotlights) de la scène animée sans pochette (Préférences › Apparence) — désactivés par défaut.
     * Forcés à false sur un appareil trop limité (voir [DeviceCapability]), même si la préférence a été activée.
     */
    val showSpotlights: StateFlow<Boolean> = userPreferences.showSpotlights
        .map { it && DeviceCapability.isSupported(appContextForCapability, DeviceCapability.Feature.SPOTLIGHTS) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Fond d'écran personnalisé (chemin privé), null = aucun. */
    val wallpaperPath: StateFlow<String?> = userPreferences.wallpaperPath
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val wallpaperVeil: StateFlow<Float> = userPreferences.wallpaperVeil
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0.55f)

    /** Niveau de flou du fond personnalisé (0 = image nette, défaut). */
    val wallpaperBlur: StateFlow<Float> = userPreferences.wallpaperBlur
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0f)

    /**
     * Tempo et énergie de la chanson en cours, réutilisés depuis l'analyse existante (aucun calcul de plus) :
     * le BPM de la chanson est disponible tout de suite ; l'énergie arrive avec les caractéristiques DJ IA si
     * le morceau a été analysé (sinon valeur moyenne). La scène « spotlights » s'en sert pour son rythme.
     */
    private val _sceneTraits = MutableStateFlow(SceneTraits.Default)
    val sceneTraits: StateFlow<SceneTraits> = _sceneTraits.asStateFlow()

    init {
        viewModelScope.launch {
            currentSong.collectLatest { song ->
                if (song == null) {
                    _sceneTraits.value = SceneTraits.Default
                    return@collectLatest
                }
                _sceneTraits.value = SceneTraits(bpm = song.bpm)
                val f = runCatching { songFeaturesRepository.getFeatures(song.id) }.getOrNull()
                if (f != null) {
                    val bpm = if (f.bpm > 0f) f.bpm else song.bpm
                    // energyRms : niveau RMS linéaire (valeurs typiques 0,05–0,30) → échelle 0–1 de la scène
                    val energy = (f.energyRms * 4f).coerceIn(0.25f, 1f)
                    _sceneTraits.value = SceneTraits(bpm = bpm, energy = energy)
                    backgroundLog.i("Scène", "traits de « ${song.displayTitle} » : bpm=${"%.0f".format(bpm)} (effectif ${"%.0f".format(ScenePalettes.effectiveBpm(bpm, ScenePalettes.seedOf(song)))}), énergie=${"%.2f".format(energy)} (RMS ${"%.3f".format(f.energyRms)})")
                } else {
                    backgroundLog.i("Scène", "traits de « ${song.displayTitle} » : pas d'analyse → bpm chanson=${"%.0f".format(song.bpm)}, énergie moyenne")
                }
            }
        }
    }

    /** Journal des fonds (appelé par PlayerScreen et la scène). */
    fun logBackground(tag: String, message: String) = backgroundLog.i(tag, message)

    /**
     * v5 : morceaux AUTO (non ajoutés par l'utilisateur) visibles dans la file — l'UI s'en sert pour
     * le badge « DJ IA » : les morceaux ajoutés à la main n'en reçoivent plus. Au plus 1 élément.
     */
    val smartProposals: StateFlow<List<Song>> = playbackState
        .map { queueManager.visibleAutoSongs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ── Toast ─────────────────────────────────────────────────────────

    private val _smartShuffleToastMessage = MutableStateFlow<UiText?>(null)
    val smartShuffleToastMessage: StateFlow<UiText?> = _smartShuffleToastMessage.asStateFlow()
    fun consumeToast() { _smartShuffleToastMessage.value = null }

    // ── Garde-fous anti-boucle ────────────────────────────────────────

    /** Identifiant court de CETTE instance (le ViewModel est créé plusieurs fois : lecture, détail playlist, FostivaApp) — pour les logs. */
    private val vmId = Integer.toHexString(System.identityHashCode(this))

    // ── Init ──────────────────────────────────────────────────────────

    init {
        logP("PlayerViewModel créé (instance #$vmId) — plusieurs instances peuvent coexister (le DJ est géré par le service)")
        // Toasts du module DJ (prise de relais) — seul système de toast restant.
        viewModelScope.launch {
            djPlaybackController.toastEvents.collect { event ->
                if (event != null) {
                    _smartShuffleToastMessage.value = event.message
                    djPlaybackController.consumeToast()
                }
            }
        }

        // DÉPLACÉ (Android Auto) : le maintien du tampon DJ vit maintenant dans le service (dj/playback/DjTopUpCoordinator) pour
        // fonctionner sans interface. Ici ne reste que l'affichage du message « DJ IA indisponible » lors de la sélection du mode.
        viewModelScope.launch {
            isDjModeSelected.collect { selected ->
                if (selected) {
                    val readiness = djPlaybackController.readiness()
                    if (!readiness.ready) {
                        // Message explicite : progression + seuil (70 % de la bibliothèque ou 4 000 morceaux analysés).
                        _smartShuffleToastMessage.value = readiness.userMessage()
                        logP("DJ IA sélectionné mais NON disponible — ${readiness.logLine()}")
                    }
                }
            }
        }
    }

    // ── DJ IA : tampon de prédictions ────────────────────────────────

    private fun emitState() { FostivaMediaService.instance?.emitStatePublic() }

    private fun logP(msg: String) = djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "[VM#$vmId] $msg")

    override fun onCleared() {
        logP("PlayerViewModel détruit (instance #$vmId)")
        super.onCleared()
    }

    // ── Commandes ─────────────────────────────────────────────────────

    // ── Bouton ▶/⏸ principal de la page Lecture ───────────────────────
    //
    // Ce bouton a DEUX rôles qui ne doivent jamais se marcher dessus :
    //  1. Rien en cours (PlaybackState.Idle : aucune piste chargée, ou file terminée) → REPRISE
    //     ([FostivaMediaService.resumeOrStartSession], même logique que le ▶ du widget) : le dernier morceau mémorisé à sa
    //     position si le réglage est activé, sinon un favori au hasard, sinon un morceau au hasard — dans le mode d'écoute
    //     courant. Le service ignore un 2e appui tant que la reprise est en cours (anti double-tap).
    //  2. Une piste est chargée (lecture ou pause) → bascule lecture/pause, comme avant.
    //
    // L'état est lu au moment du clic directement sur la source (FostivaMediaService.playbackState).
    fun togglePlayPause() {
        if (FostivaMediaService.playbackState.value is PlaybackState.Idle) {
            logP("▶ avec rien de chargé → reprise (morceau mémorisé / favori / aléatoire)")
            connection.resumeOrStart("page Lecture")
            return
        }
        if (isPlaying.value) connection.pause() else connection.play()
    }

    fun play()            = connection.play()
    fun pause()           = connection.pause()
    fun next()            = connection.next()
    fun previous()        = connection.previous()
    fun seekTo(positionMs: Long) = connection.seekTo(positionMs)
    fun playAt(index: Int)       = connection.skipToQueueIndex(index)

    /**
     * NOUVEAU — avance/recule la position de lecture de [deltaMs] (utilisé
     * par les boutons -10s/+10s de PlayerControls). Bornée pour ne jamais
     * repartir en négatif (retour à 0 si on est à moins de |deltaMs| du
     * début) ni dépasser la durée réelle du morceau (arrêt à la fin, pas
     * au-delà — sans skip automatique vers la piste suivante).
     */
    fun skipBy(deltaMs: Long) {
        val duration = durationMs.value
        val target   = positionMs.value + deltaMs
        val clamped  = if (duration > 0) target.coerceIn(0L, duration) else target.coerceAtLeast(0L)
        connection.seekTo(clamped)
    }

    /**
     * NOUVEAU — bouton cœur sous ▶/⏸ sur la page de lecture. Délègue à
     * [toggleFavorite] avec la chanson en cours.
     */
    fun toggleCurrentSongFavourite() {
        currentSong.value?.let { toggleFavorite(it) }
    }

    fun moveQueueItem(from: Int, to: Int) {
        if (from == to) return
        FostivaMediaService.instance?.moveQueueItem(from, to)
    }

    fun removeQueueItem(index: Int) {
        connection.removeFromQueue(index)
    }

    fun playSongs(songs: List<Song>, startIndex: Int = 0, shuffleMode: ShuffleMode? = null, curated: Boolean = false) {
        if (songs.isEmpty()) return
        // v5 : la file MANUELLE est conservée par QueueManager.load(). La séance d'écoute (fenêtre du DJ IA)
        // aussi : choisir un autre morceau ne coupe pas la séance, seule une pause > 20 min le fait.
        djPlaybackController.stop()
        connection.playSongs(songs, startIndex, shuffleMode ?: this.shuffleMode.value, curated)
    }

    fun playSmartQueue(songs: List<Song>, startSong: Song?) {
        connection.playSmartQueue(songs, startSong)
    }

    // ── Modes ─────────────────────────────────────────────────────────

    fun setShuffleMode(mode: ShuffleMode) = connection.setShuffleMode(mode)
    fun setRepeatMode(mode: RepeatMode)   = connection.setRepeatMode(mode)

    fun cycleShuffle() {
        // Ordre : Linéaire -> DJ IA (ou aléatoire simple en attendant qu'il soit prêt) -> Shuffle -> Linéaire.
        val next = when (shuffleMode.value) {
            ShuffleMode.OFF   -> ShuffleMode.SMART
            ShuffleMode.SMART -> ShuffleMode.ON
            ShuffleMode.ON    -> ShuffleMode.OFF
        }
        connection.setShuffleMode(next)
    }

    fun cycleRepeat() {
        val next = when (repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        connection.setRepeatMode(next)
    }

    // ── Favori ────────────────────────────────────────────────────────

    /**
     * CORRIGÉ — utilisait `song.isFavorite`, un champ figé au moment où la
     * piste a été chargée en lecture : si la chanson était mise en/hors
     * favoris depuis un autre écran (ex. le menu ⋮ de la page Audio)
     * PENDANT qu'elle continue de jouer, `song.isFavorite` restait
     * obsolète et le prochain appui sur le cœur pouvait "l'annuler" au
     * lieu de basculer réellement l'état. FIX : on lit l'état courant
     * depuis [favouriteIds] (source réactive, toujours à jour via
     * observeFavorites()) au lieu du champ figé sur l'objet `song`.
     *
     * [favoritesPlaylistManager.syncFavorite] bascule le flag ET
     * ajoute/retire la chanson de la playlist "❤ Favoris" en temps réel —
     * plus besoin d'attendre un redémarrage de l'app pour que la playlist
     * reflète le changement (avant, seul MainActivity.rebuildFavoritesPlaylist()
     * au démarrage la recalculait).
     */
    fun toggleFavorite(song: Song) {
        val isFav = favouriteIds.value.contains(song.id)
        viewModelScope.launch {
            favoritesPlaylistManager.syncFavorite(song.id, isFav)
        }
        // Capture PERMANENTE, quel que soit le mode de lecture actif — n'influence
        // jamais la lecture, juste un log pour la personnalisation future.
        if (!isFav) {
            // Valeurs propres au morceau favorisé : la position live n'a de sens que s'il est
            // le morceau en cours (le cœur peut aussi être touché depuis une liste), et la
            // durée vient du morceau lui-même (durationMs.value valait 0 hors lecture).
            val isCurrent = currentSong.value?.id == song.id
            djSkipDetector.recordFavorite(
                songId = song.id,
                positionMs = if (isCurrent) positionMs.value else 0L,
                durationMs = song.durationMs,
                playbackMode = if (djPlaybackController.isActive.value) "DJ_AI" else shuffleMode.value.name,
                audioOutput = "unknown",
            )
        }
    }
}