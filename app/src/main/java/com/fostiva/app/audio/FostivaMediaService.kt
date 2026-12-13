package com.fostiva.app.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import com.fostiva.app.auto.startAutoLayoutObserver
import com.fostiva.app.R
import com.fostiva.app.cast.CastBridge
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.transition.ClassicFader
import com.fostiva.app.dj.transition.MixCapabilityGuard
import com.fostiva.app.dj.transition.MixLoadGate
import com.fostiva.app.dj.transition.TransitionManager
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.widget.FostivaWidgetContent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject

/**
 * Fostiva — FostivaMediaService v4
 *
 * Service de lecture audio foreground (Media3 / ExoPlayer).
 *
 * NOUVEAUTÉ v4 — Pont vers la diffusion Wi-Fi ([CastBridge]) :
 *
 *  Le problème "l'application fait semblant d'être connectée" venait du fait
 *  que RIEN ne reliait le lecteur local à la diffusion Wi-Fi. ExoPlayer jouait
 *  la musique sur le haut-parleur local, et CastViewModel maintenait un état
 *  "connecté" sans jamais démarrer le stream ni envoyer les commandes UPnP.
 *
 *  Fix :
 *  - [CastBridge] est injecté dans ce service.
 *  - À chaque changement de chanson → [CastBridge.onSongChanged] :
 *      - Démarre [LocalHttpServer] si pas déjà démarré.
 *      - Pointe vers le bon fichier.
 *      - Envoie SetAVTransportURI + Play à l'enceinte.
 *  - À chaque play/pause/stop → hooks correspondants dans [CastBridge].
 *
 *  NOTE IMPORTANTE sur l'architecture de lecture Wi-Fi :
 *  Quand une enceinte Wi-Fi est active, ExoPlayer continue de jouer localement
 *  (pour garder la gestion de file, les transitions, l'égaliseur etc.)
 *  MAIS le volume ExoPlayer est réduit à 0 et c'est l'enceinte distante qui
 *  produit le son via le stream HTTP local.
 *
 *  Alternative : couper ExoPlayer et faire jouer uniquement l'enceinte.
 *  Ce choix est laissé à l'UX — voir [CastBridge.isCasting] pour le state.
 *  Pour l'instant : ExoPlayer continue (volume normal) + enceinte reçoit le stream.
 *  Si vous voulez couper le son local, ajoutez player.volume = 0f quand isCasting.
 *
 * NOUVEAUTÉ v8 — NOTIFICATION DE LECTURE FIABLE (voir FostivaServiceNotification.kt) :
 *
 *  Symptôme : une fois sur deux, la notification système affichait « Fostiva est en cours d'exécution » au lieu du titre.
 *  Cause : les MediaItem ne portaient AUCUNE métadonnée (titre, artiste, pochette) ; Media3 dépendait de la relecture
 *  asynchrone des tags du fichier par ExoPlayer (course), et les WAV du mix F-Mix n'ont aucun tag.
 *  Correctif : métadonnées de la bibliothèque dans chaque MediaItem + QueueAwarePlayer.getMediaMetadata(), notification Media3
 *  et notification du service sur le MÊME canal / identifiant (installMediaNotificationProvider), notification de secours
 *  Fostiva (titre, artiste, boutons, ouverture de l'app) et vérification après chaque changement de morceau.
 *
 * NOUVEAUTÉ v7 — TRANSITIONS : F-MIX À PCM EXACT + FONDU CLASSIQUE (voir dj/transition/) :
 *
 *  Réglage « Transitions » à trois états (MixMode) : Sans transitions / Fondu classique / F-Mix (+ intensité Doux/Normal/Audacieux).
 *
 *  FONDU CLASSIQUE (ClassicFader) : sans chevauchement — le morceau baisse (3 s) puis le suivant démarre à volume 0 et monte (3 s) ;
 *  sur un changement manuel : 300 ms + 300 ms. Uniquement le volume du lecteur, piloté par la position réelle : le plus fiable.
 *
 *  F-MIX : en mode DJ IA (morceaux DJ ou ajoutés à la file manuelle), un PONT WAV pré-rendu mêle la fin de A et le début de B
 *  (tempo rapproché symétriquement, échange de basses, keep de basse, sortie filtre+écho, coupe sur phrase, fondu court — choisis
 *  par score de risque et intensité). Les morceaux mixés sont décodés SÉQUENTIELLEMENT en WAV PCM16 44,1 kHz (cache temporaire) :
 *  tous les temps sont des numéros d'échantillons. Playlist de 3 éléments gapless, tous des WAV :
 *      [ A.wav : 0 → cutA ] [ pont ] [ B.wav : resumeB → … ]      (cutA et resumeB : multiples de 100 ms = blocs du WAV)
 *  Le morceau « logique » (file, stats, widget, cast) bascule de A à B à l'entrée du pont ; position/durée sont recalculées
 *  ([logicalPositionMs], [logicalDurationMs]). Pourquoi cette refonte : sur MP3, le temps du planificateur (MediaExtractor après
 *  seek) et celui d'ExoPlayer divergeaient de −1 004 à +618 ms → bégaiement rythmique aux raccords.
 *  Repli : pas de pont prêt à temps (première transition, ajout / réordonnancement, appareil trop lent, cast, répétition…)
 *  → fondu classique. Garde appareil (MixCapabilityGuard) : si le téléphone ne tient pas, F-Mix est désactivé et signalé.
 *
 *  MESURE : chaque raccord est mesuré à l'exécution (« RACCORD mesuré ») et le lecteur est instrumenté (MixDiagnostics :
 *  underruns, formats, discontinuités) — tout est dans le fichier de logs commun (catégories TRANSITION / PLAYBACK).
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class FostivaMediaService : MediaLibraryService() {

    // ANDROID AUTO (voir auto/FostivaLibraryCallback) : le service est un MediaLibraryService — une seule session Media3 sert le
    // téléphone (notification, écran verrouillé, Bluetooth) ET la voiture (navigation, lecture, boutons). L'ancien second service
    // (FostivaAutoMusicService, sans session) est supprimé.

    // ════════════════════════════════════════════════════════════════════════════════════════════
    // DÉCOUPAGE (voir discussion — « FostivaMediaService devient trop gros ») : cette classe garde
    //  • les dépendances injectées, l'état (champs `internal`), le companion (playbackState, trackEvents, instance) ;
    //  • le cycle de vie, la notification et l'API publique (play, pause, next, file d'attente, purgeSongs…).
    // Le reste vit dans des fichiers voisins, sous forme de fonctions d'extension de cette classe :
    //  FostivaServiceTracking (suivi d'écoute) · FostivaServiceMix (mixage) · FostivaServiceState (position, emitState)
    //  FostivaServiceCast (enceintes) · FostivaServiceFade (fondu) · FostivaServiceLoader (chargement d'un morceau)
    //  FostivaServiceBroadcast (widget, progression, historique) · FostivaServiceLineIn (entrée externe)
    //  FostivaServicePlayer (ExoPlayer, MediaSession, écouteur) · TrackEvent.
    // ════════════════════════════════════════════════════════════════════════════════════════════

    @Inject lateinit var queueManager         : QueueManager
    @Inject lateinit var libraryCallback      : com.fostiva.app.auto.FostivaLibraryCallback   // Android Auto : navigation + lecture + boutons
    @Inject lateinit var autoLog              : com.fostiva.app.auto.AutoLog
    @Inject lateinit var djTopUpCoordinator   : com.fostiva.app.dj.playback.DjTopUpCoordinator // DJ IA côté service (fonctionne sans interface)
    @Inject lateinit var equalizerManager      : EqualizerManager
    @Inject lateinit var playHistoryRepository : PlayHistoryRepository
    @Inject lateinit var castBridge            : CastBridge           // ← NOUVEAU
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    // Fostiva — Widget (bouton favori) : la base de données est la source de vérité de l'état favori
    // joint au broadcast du widget — voir [startFavoritesObserver].
    @Inject lateinit var songRepository       : SongRepository

    // Fostiva — DJ IA v3 : capture d'événements PERMANENTE (voir PLAN_DJ_AI_Fostiva.md §0.1) —
    // observation seule, ne modifie jamais le comportement de lecture des modes non-DJ.
    @Inject lateinit var djSkipDetector       : com.fostiva.app.dj.session.SkipDetector
    @Inject lateinit var djPlaybackController : com.fostiva.app.dj.playback.DjPlaybackController
    @Inject lateinit var danglingTrackStore   : com.fostiva.app.dj.stats.engine.DanglingTrackStore
    @Inject lateinit var djLogger             : com.fostiva.app.dj.util.DjLogger
    @Inject lateinit var transitionManager    : TransitionManager
    @Inject lateinit var userPreferences      : UserPreferences      // réglage « Mixage entre les morceaux »
    @Inject lateinit var mixGuard             : MixCapabilityGuard   // garde appareil F-Mix (disponibilité, anti-plantage, notification)
    @Inject lateinit var resumePlanner        : PlaybackResumePlanner // reprise au ▶ (morceau mémorisé / favori / aléatoire)

    // ── Reprise de la lecture (voir FostivaServiceResume.kt) ──
    internal var rememberListenModePref  = true
    internal var rememberLastSongPref    = false
    internal var resumeObserverReady     = false
    internal var lastPersistedMode       : ShuffleMode? = null
    internal var lastPersistedSongId     : Long? = null
    internal var lastPersistedPositionMs = 0L
    internal var lastPersistedPositionAtMs = 0L
    internal var resumeInProgress        = false

    // ══════════════════════════════════════════════════════════════════
    // Fostiva — Page Statistiques : SUIVI DU MORCEAU EN COURS (réécriture)
    //
    // CAUSE RACINE du temps d'écoute presque toujours enregistré à 0 (confirmée
    // par les logs : chaque position=0 arrive à un intervalle égal à la durée du
    // morceau précédent, donc une FIN NATURELLE) :
    //  - Le lecteur ne contient jamais qu'UN item. La fin naturelle passe donc
    //    par STATE_ENDED -> next() -> loadAndPlay(), jamais par une transition
    //    AUTO d'ExoPlayer : la raison reçue était PLAYLIST_CHANGED, donc la fin
    //    naturelle n'était jamais reconnue comme telle (-> "SKIPPED").
    //  - ExoPlayer appelle les listeners de façon différée quand un callback
    //    déclenche lui-même une autre commande : onMediaItemTransition() ne
    //    s'exécutait qu'APRÈS la fin complète de loadAndPlay(), dont le dernier
    //    emitState() avait déjà remis la position "live" à 0 (nouveau morceau).
    //    La position lue dans le callback était donc celle du morceau SUIVANT.
    //  - Les vrais skips semblaient corrects uniquement parce que player.stop()
    //    rafraîchit la position avant que loadAndPlay() ne l'écrase.
    //
    // NOUVEAU PRINCIPE : on n'infère plus rien depuis les callbacks ExoPlayer.
    // Le service est le SEUL à changer de morceau (loadAndPlay) et à savoir qu'un
    // morceau s'est terminé (STATE_ENDED). Il clôture donc explicitement le
    // morceau en cours AU MOMENT où il le quitte, avant toute modification du
    // lecteur, avec la position exacte lue à cet instant. [closeCurrentTrack]
    // est idempotent : il consomme [currentTrackSongId], donc une clôture ne
    // peut jamais être comptée deux fois.
    // ══════════════════════════════════════════════════════════════════
    internal var currentTrackSongId: Long? = null
    /** v5.1 : dernier morceau clôturé (reste disponible quand la fin naturelle a déjà remis currentTrackSongId à null). */
    internal var lastClosedSongId: Long? = null
    internal var currentTrackDurationMs: Long = 0L
    internal var currentTickPositionMs: Long = 0L   // uniquement pour DanglingTrackStore
    internal var lastDanglingPersistAtMs: Long = 0L

    // TEMPS D'ÉCOUTE RÉEL du morceau en cours (voir DjEventEntity.listenedMs) : temps de
    // lecture effectivement écoulé, pauses exclues, indépendant de la position du curseur
    // (une avance manuelle de 0:05 à 1:45 ne compte pas 100 s). Cumul des intervalles
    // [isPlaying=true → isPlaying=false] sur l'horloge monotone du système.
    internal var trackListenedAccumMs: Long = 0L
    internal var trackPlayingSinceMs: Long? = null






    internal lateinit var player        : ExoPlayer
    internal lateinit var wrappedPlayer : QueueAwarePlayer
    internal lateinit var mediaSession  : MediaLibrarySession

    // ══════════════════════════════════════════════════════════════════
    // TRANSITIONS ENTRE LES MORCEAUX — v7 : F-Mix à PCM exact + fondu classique
    //
    // Trois modes (réglage « Transitions », voir MixMode) :
    //  - OFF     : enchaînement brut ;
    //  - CLASSIC : fondu classique SANS chevauchement (A baisse, puis B monte — ClassicFader), le plus simple et le plus fiable ;
    //  - FMIX    : en mode DJ IA (morceaux DJ IA ou ajoutés à la file manuelle), pont pré-rendu entre A et B ; partout ailleurs et
    //              dès qu'un pont n'est pas prêt (première transition, ajout / réordonnancement, appareil trop faible…) → fondu classique.
    //
    // Constat des logs : l'écart « coupe planifiée / coupe jouée » variait de −1 004 à +618 ms (MP3 : pas de temps absolu après un seek).
    // Désormais le lecteur ne joue que des WAV exacts pendant un mix : [A.wav : 0 → cutA] [pont] [B.wav : resumeB → …], avec cutA et
    // resumeB multiples de 100 ms (blocs de lecture du WAV) → raccords continus à l'échantillon près. Chaque raccord est en plus
    // MESURÉ à l'exécution (voir « RACCORD » dans les logs) et le lecteur est instrumenté (MixDiagnostics : underruns, formats…).
    // ══════════════════════════════════════════════════════════════════

    internal val mixLinks = HashMap<String, MixLink>()
    /** Lien dont le pont est À VENIR (le morceau logique courant est songA). */
    internal var armedLink: MixLink? = null
    /** Lien suivant, déjà ajouté à la playlist après le segment de B. */
    internal var queuedLink: MixLink? = null
    /** Le segment de B après le pont n'est pas encore dans la playlist. */
    internal var pendingTail = false
    internal var mismatchTicks = 0
    internal var lastPrepareKey: String? = null
    /** Pont actuellement lu : son fichier reste protégé jusqu'à la sortie du pont. */
    internal var bridgeInUse: MixLink? = null
    internal var lastBridgeExitAtMs = 0L
    /** Réglage utilisateur « Transitions » — suivi en continu par [startMixPreferenceObserver]. */
    @Volatile internal var mixModePref: MixMode = MixMode.CLASSIC
    @Volatile internal var fmixIntensity: FMixIntensity = FMixIntensity.NORMAL
    /** Dernier changement de morceau logique (chargement ou entrée dans un pont) : les préparations attendent [DjModelConstants.MIX_RENDER_QUIET_MS]. */
    internal var lastTrackChangeAtMs = 0L
    /** Fin naturelle en cours de traitement : le morceau suivant démarre avec un fondu d'entrée (pas de fondu de sortie, A est fini). */
    internal var naturalEndPending = false

    /** Morceaux introuvables ignorés D'AFFILÉE (garde-fou anti-boucle — voir FostivaServiceMissing.kt). Remis à 0 dès qu'un morceau se charge. */
    internal var consecutiveUnavailableSkips = 0
    internal var windowOpen = false
    internal var lastProtectedIds: Set<Long> = emptySet()

    // Horloge de raccord : temps de lecture RÉEL de chaque élément comparé à sa durée attendue (voir seamTransition).
    internal var seamLabel: String? = null
    internal var seamExpectedMs = -1L
    internal var seamAccumMs = 0L
    internal var seamSince: Long? = null
    internal var seamTainted = false

    internal val classicFader: ClassicFader by lazy {
        ClassicFader(
            scope = mainScope, logger = djLogger,
            setVolume = { v -> if (!castActive()) player.volume = v },
            getVolume = { player.volume },
        )
    }





































    companion object {
        internal val _playbackState = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

        /**
         * Mode d'écoute courant (Linéaire / Shuffle / DJ IA), publié à TOUS les états de lecture — y compris « rien de chargé »
         * (au lancement, le mode mémorisé est restauré avant tout morceau : l'interface doit déjà l'afficher).
         */
        internal val _listenMode = MutableStateFlow(ShuffleMode.OFF)
        val listenMode: StateFlow<ShuffleMode> = _listenMode.asStateFlow()

        /**
         * Événements de changement de morceau, destinés au minuteur d'arrêt « par nombre de morceaux »
         * (SleepTimerManager) : un [TrackEvent.SongStarted] à CHAQUE démarrage de morceau (enchaînement naturel,
         * suivant/précédent, saut dans la file, répétition d'un morceau), un [TrackEvent.QueueEnded] quand la
         * lecture s'arrête faute de morceau suivant. Pas de rejeu : seuls les abonnés présents l'entendent.
         */
        internal val _trackEvents = MutableSharedFlow<TrackEvent>(extraBufferCapacity = 16)
        val trackEvents: SharedFlow<TrackEvent> = _trackEvents.asSharedFlow()

        @Volatile var instance: FostivaMediaService? = null
            private set

        /** v12 : durée pendant laquelle les callbacks ExoPlayer ne sont pas répercutés vers l'enceinte après une action silencieuse de CastBridge. */
        internal const val CAST_SILENT_WINDOW_MS = 1_500L

        internal const val CHANNEL_ID      = "fostiva_playback_channel"
        internal const val NOTIFICATION_ID = 1001
        internal const val MIX_ID_PREFIX   = "mix:"
    }

    internal val mainScope   = CoroutineScope(Dispatchers.Main.immediate + Job())
    internal var progressJob : Job? = null
    internal var historyJob  : Job? = null

    /** Ids des morceaux favoris, tenus à jour depuis la base ([startFavoritesObserver]). */
    @Volatile internal var favoriteIds: Set<Long> = emptySet()

    /** Vérification différée de la notification de lecture (voir FostivaServiceNotification.scheduleNotificationCheck). */
    internal var notifCheckJob: Job? = null

    /** Vrai pendant la relance de Media3 faite par la vérification elle-même : évite qu'elle ne s'annule en reprogrammant la sienne. */
    @Volatile internal var notifRelaunching = false

    // ── Cycle de vie ──────────────────────────────────────────────────

    /** INTERNATIONALISATION : le service utilise la langue choisie (notification, canal). */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleManager.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        installMediaNotificationProvider()   // même canal / identifiant que la notification de secours (voir ci-dessous)
        startFallbackForeground("création du service")   // « Prêt à jouer » en attendant la notification de Media3

        // Fostiva — Page Statistiques : CORRECTIF D'ORIGINE (voir discussion —
        // "beaucoup de fichiers de logs comme si chaque entrée dans l'app était
        // un redémarrage complet"). Ce log apparaît en TOUTE PREMIÈRE ligne d'un
        // futur fichier — s'il apparaît sans qu'un "onDestroy() propre" ait
        // clôturé le fichier PRÉCÉDENT, c'est la preuve directe que le
        // processus a été tué par le système (pas un arrêt normal de l'app).
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "=== FostivaMediaService.onCreate() — nouveau processus — recherche d'un morceau orphelin ===",
        )
        recoverDanglingTrackIfAny()

        initPlayer()
        initMediaSession()
        startAutoLayoutObserver()     // boutons personnalisés de la voiture (mode / répétition / favori), republiés à chaque changement
        djTopUpCoordinator.start()    // tampon du DJ IA maintenu par le service : actif même sans interface (Android Auto, écran éteint)
        autoLog.i("Service", "FostivaMediaService créé en MediaLibraryService — session unique téléphone + voiture")
        // v5 : EqualizerManager restaure lui-même les préférences à sa création (EQ logiciel).
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.EQUALIZER,
            "FostivaMediaService.onCreate : EQ logiciel branché dans le pipeline audio (voir initPlayer) — ${equalizerManager.settings.value.describe()}",
        )


        setupCastHooks()   // liens avec les enceintes réseau (voir FostivaServiceCast.kt)

        startFavoritesObserver()
        startLineInObserver()
        startMixPreferenceObserver()
        startResumePreferenceObserver()   // mode d'écoute / dernier morceau mémorisés

        Timber.i("FostivaMediaService démarré")
    }


    /**
     * Fostiva — Page Statistiques : se déclenche quand l'utilisateur retire
     * explicitement l'app du multitâche (swipe). Permet de distinguer dans les
     * logs un arrêt VOULU par l'utilisateur d'un kill silencieux par le système
     * (qui ne déclenche NI onTaskRemoved NI onDestroy proprement — voir
     * recoverDanglingTrackIfAny() côté prochain démarrage pour ce dernier cas).
     *
     * CORRECTIF D'ORIGINE (voir discussion + AndroidManifest.xml —
     * stopWithTask="false") : l'implémentation par défaut de
     * MediaSessionService.onTaskRemoved() peut elle-même décider d'arrêter le
     * service selon son propre jugement. On n'appelle donc `super()` QUE si
     * rien n'est activement en train de jouer — si la musique tourne, le
     * service doit survivre au retrait du multitâche, point final.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val isPlaying = runCatching { player.isPlaying }.getOrDefault(false)
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "onTaskRemoved() — app retirée du multitâche par l'utilisateur (isPlaying=$isPlaying).",
        )
        if (isPlaying) {
            djLogger.log(
                com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
                "Lecture active — le service N'appelle PAS super.onTaskRemoved() pour éviter tout arrêt intempestif.",
            )
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    override fun onDestroy() {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "=== FostivaMediaService.onDestroy() — arrêt PROPRE du service ===",
        )
        // Fostiva — Page Statistiques : CORRECTIF (voir discussion — "récupération
        // fictive avec des heures d'ancienneté à chaque réouverture normale de
        // l'app"). Un arrêt PROPRE signifie qu'on SAIT qu'il n'y a rien à
        // récupérer — le morceau en cours n'a pas été coupé par surprise, la
        // session s'est juste terminée normalement (utilisateur qui ferme l'app,
        // ou service arrêté proprement par le système faute d'activité). Sans ce
        // clear(), l'instantané persistant restait en place et se faisait
        // "récupérer" à la PROCHAINE ouverture — même des heures plus tard —
        // créant un dj_event fictif à partir d'une position qui ne correspond à
        // aucune écoute réelle interrompue. La récupération ne doit se
        // déclencher QUE lorsque ce clear() n'a jamais eu l'occasion de
        // s'exécuter (processus tué sans passer par onDestroy — le vrai cas
        // d'usage de DanglingTrackStore).
        // Arrêt propre en cours de morceau : on enregistre la portion réellement
        // écoutée (sans influencer l'apprentissage du DJ IA), puis on vide le store.
        runCatching { closeCurrentTrack(logicalPositionMs(), naturalEnd = false, notifyDj = false) }
        danglingTrackStore.clear()
        savePlaybackPosition()
        progressJob?.cancel()
        historyJob?.cancel()
        mainScope.coroutineContext[Job]?.cancel()
        equalizerManager.release()
        mediaSession.release()
        player.release()
        classicFader.cancelAll(restore = false, reason = "arrêt du service")
        MixLoadGate.setHot(false, "arrêt du service")
        transitionManager.clearAll("arrêt du service")
        // Informer CastBridge de l'arrêt
        castBridge.onPlaybackStopped()
        instance = null
        super.onDestroy()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.getStringExtra(FostivaWidgetContent.ACTION_KEY)) {
            // Widget ▶ : si rien n'est chargé (lancement à froid), on REPREND (morceau mémorisé, sinon favori / aléatoire).
            FostivaWidgetContent.ACTION_PLAY_PAUSE -> when {
                player.isPlaying     -> pause()
                isNothingLoaded()    -> resumeOrStartSession("widget")
                else                 -> play()
            }
            FostivaWidgetContent.ACTION_SKIP_NEXT  -> next()
            FostivaWidgetContent.ACTION_SKIP_PREV  -> previous()
            // NOUVEAU — tap sur la barre de progression du widget : la
            // fraction (0..1) est convertie en position absolue à partir
            // de la durée réelle connue du player.
            FostivaWidgetContent.ACTION_SEEK -> {
                val fraction = intent.getFloatExtra(FostivaWidgetContent.EXTRA_SEEK_FRACTION, -1f)
                if (fraction in 0f..1f && logicalDurationMs() > 0) {
                    seekTo((logicalDurationMs() * fraction).toLong())
                }
            }
        }
        return START_STICKY
    }

    // ── Notification ──────────────────────────────────────────────────

    internal fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_playback_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_playback_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    /**
     * Notification de Fostiva affichée tant que Media3 n'a pas publié la sienne (« Prêt à jouer »). Contrairement à l'ancienne
     * version : un appui ouvre l'application, le titre vient des chaînes (traduisible) et elle est « en cours » (non balayable).
     */
    internal fun buildInitialNotification() = buildFallbackNotification(song = null, playing = false)

    /**
     * Notification de Media3 : MÊME identifiant ([NOTIFICATION_ID]) et MÊME canal ([CHANNEL_ID]) que celle du service.
     * Avant : Media3 utilisait son propre canal (« default_channel_id », nom en anglais côté Media3) et le même identifiant 1001
     * que notre notification initiale mais dans un AUTRE canal → deux canaux dans les réglages Android et des remplacements
     * incohérents. Désormais l'une remplace l'autre sur place. L'icône est celle de Fostiva.
     */
    private fun installMediaNotificationProvider() {
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(NOTIFICATION_ID)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notification_channel_playback_name)
            .build()
        provider.setSmallIcon(R.drawable.ic_stat_fostiva)
        setMediaNotificationProvider(provider)
        notifLog("Fournisseur de notification Media3 installé — id=$NOTIFICATION_ID, canal='$CHANNEL_ID', icône=ic_stat_fostiva")
    }

    /**
     * Media3 (re)fabrique la notification : on trace chaque demande (état du lecteur, morceau, métadonnées) et on programme la
     * vérification différée. Ne modifie jamais le comportement de Media3 (appel à super en premier).
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        super.onUpdateNotification(session, startInForegroundRequired)
        runCatching {
            notifLog(
                "Media3 met à jour la notification — premier plan requis=$startInForegroundRequired, lecture=${player.isPlaying}, " +
                        "état=${player.playbackState}, éléments=${player.mediaItemCount}, métadonnées du lecteur : titre='${wrappedPlayer.mediaMetadata.title}', artiste='${wrappedPlayer.mediaMetadata.artist}'",
            )
        }
        if (!notifRelaunching) scheduleNotificationCheck("mise à jour Media3")
    }

    // ── Init ──────────────────────────────────────────────────────────



    fun play() {
        cancelFade("play()")                   // NOUVEAU — un fondu du minuteur en cours est abandonné
        player.play()
        castBridge.onPlaybackStarted()         // ← HOOK CAST
    }

    fun pause() {
        cancelFade("pause()")                  // NOUVEAU — pause manuelle pendant un fondu : volume restauré
        player.pause()
        cancelHistoryJob()
        savePlaybackPosition()                 // Reprise : position exacte mémorisée à chaque pause
        castBridge.onPlaybackPaused(immediate = true)   // ← HOOK CAST (geste utilisateur : envoyé tout de suite ; le callback ExoPlayer, lui, est débouncé)
    }

    // ── Fondu de sortie (minuteur d'arrêt) ─────────────────────────────

    /** Fondu en cours (null = aucun). Ne vit que sur le thread principal ([mainScope]). */
    internal var fadeJob: Job? = null

    /** Volume ExoPlayer AVANT le fondu — restauré après la pause pour que la prochaine lecture soit audible. */
    internal var fadeBaseVolume: Float = 1f





    // ── Fondu de sortie : implémentation dans FostivaServiceFade.kt (API inchangée pour les appelants) ──

    fun fadeOutAndPause(durationMs: Long = 3_000L): Boolean = doFadeOutAndPause(durationMs)

    fun currentSongRemainingMs(): Long = remainingMsOfCurrentSong()

    fun songEndCutLeadMs(fadeMs: Long): Long = endCutLeadMs(fadeMs)

    /**
     * Morceau suivant.
     *
     * RÉPÉTITION « UNE FOIS » (RepeatMode.ONE — CORRECTIF) : ce mode signifie « rejouer ce morceau UNE fois puis revenir au mode normal ».
     * Avant, ExoPlayer bouclait le morceau indéfiniment et le bouton ne revenait jamais à l'état normal. Maintenant :
     *  - [natural] = true (fin naturelle du morceau, ou suivi d'une enceinte réseau) : le morceau est rejoué une fois et le mode
     *    repasse à OFF aussitôt ;
     *  - [natural] = false (appui sur « Suivant », notification, Android Auto…) : la répétition est annulée (mode OFF) et on passe au
     *    vrai morceau suivant — l'utilisateur ne veut pas forcément répéter aussi le suivant.
     * Le cas de la boucle faite par ExoPlayer lui-même est traité dans onMediaItemTransition (voir FostivaServicePlayer).
     */
    fun next(natural: Boolean = false) {
        if (ignoreInLineIn("next()")) return
        cancelHistoryJob()
        val repeatOnce = queueManager.currentRepeatMode == RepeatMode.ONE
        if (repeatOnce && !natural) endRepeatOnce("appui manuel sur « Suivant » : répétition annulée, passage au vrai morceau suivant")
        val next = queueManager.next()                      // en mode ONE, renvoie le morceau courant (la répétition)
        if (repeatOnce && natural) endRepeatOnce("fin naturelle du morceau : il est rejoué une seule fois")
        if (next != null) loadAndPlay(next) else {
            closeCurrentTrack(logicalPositionMs(), naturalEnd = false)
            player.stop()
            castBridge.onPlaybackStopped()     // ← HOOK CAST
            _trackEvents.tryEmit(TrackEvent.QueueEnded)   // minuteur « par morceaux » : plus rien à lire
            emitState()
        }
    }

    fun previous(positionMs: Long = logicalPositionMs()) {
        if (ignoreInLineIn("previous()")) return
        cancelHistoryJob()
        if (positionMs > 3_000L) { seekTo(0); return }
        learnSequences = false
        try { queueManager.previous(positionMs)?.let { loadAndPlay(it) } } finally { learnSequences = true }
    }

    fun seekTo(positionMs: Long) {
        if (ignoreInLineIn("seekTo($positionMs)")) return
        if (armedLink != null || currentItemIsPartial()) seekInMixContext(positionMs) else player.seekTo(positionMs)
        castBridge.onLocalSeek(positionMs)   // v12 : seul un Seek de l'UTILISATEUR est répercuté sur l'enceinte (les recalages de CastBridge passent par player.seekTo directement)
        emitState()
        // NOUVEAU — rafraîchit immédiatement le widget après un seek
        // (déplacement de la barre de progression, dans l'app ou depuis
        // le widget lui-même) au lieu d'attendre le prochain tick du
        // progressJob (jusqu'à ~1s de latence sinon).
        broadcastPlaybackStateChanged(player.isPlaying)
    }

    fun setShuffleMode(m: ShuffleMode) {
        if (ignoreInLineIn("setShuffleMode($m)")) return
        queueManager.setShuffleMode(m); emitState()
    }
    /**
     * Fin de la répétition « une fois » : le mode repasse à OFF (lecteur ET file) et l'état est publié, donc le bouton de
     * l'écran Lecture, la notification, Android Auto et le widget reviennent tout de suite à l'état normal.
     */
    internal fun endRepeatOnce(reason: String) {
        player.repeatMode = PlaybackStateMapper.toExoRepeatMode(RepeatMode.OFF)
        queueManager.setRepeatMode(RepeatMode.OFF)
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "[Répétition] « une fois » terminée → mode OFF — $reason (morceau='${queueManager.currentSong?.title}')",
        )
        emitState()
    }

    fun setRepeatMode(m: RepeatMode) {
        if (ignoreInLineIn("setRepeatMode($m)")) return
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "[Répétition] mode demandé : ${queueManager.currentRepeatMode} → $m",
        )
        if (armedLink != null && m != RepeatMode.OFF) abandonArmedLink("mode répétition modifié")
        player.repeatMode = PlaybackStateMapper.toExoRepeatMode(m)
        queueManager.setRepeatMode(m)
        emitState()
    }

    fun skipToQueueIndex(i: Int) {
        leaveLineInForPhoneMusic("skipToQueueIndex($i)")
        cancelHistoryJob()
        queueManager.skipToIndex(i)?.let { loadAndPlay(it) }
    }

    /**
     * DJ IA : toute modification de la file située AVANT les prédictions (morceau ajouté/retiré/déplacé, proposition
     * rejetée) rend celles-ci périmées — elles ont été chaînées (n+2 d'après n et n+1…) sur une file qui n'existe plus.
     * On les supprime : le tampon se recomplète tout seul (PlayerViewModel) en recalculant la chaîne depuis la modification,
     * avec la file manuelle comptée dans la fenêtre. Le morceau retiré n'y figure évidemment plus.
     */
    internal fun invalidateDjPredictions(reason: String) {
        if (!djPlaybackController.isActive.value) return
        val n = queueManager.invalidateDjLookaheadFrom(0, reason)
        if (n > 0) {
            djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "DJ IA : $n prédiction(s) invalidée(s) ($reason) — recalcul de la chaîne depuis la modification")
        }
    }

    fun playNext(song: Song)    { queueManager.playNext(song);   invalidateDjPredictions("« lire ensuite » : '${song.title}'");   emitState() }
    fun addToQueue(song: Song)  { queueManager.addToQueue(song); invalidateDjPredictions("ajout à la file : '${song.title}'"); emitState() }
    fun removeFromQueue(i: Int) {
        val removed = queueManager.removeAt(i)
        // v5.1 : retirer le morceau AUTO visible = rejet explicite d'une proposition (annule un éventuel boost d'enchaînement,
        // apprend un négatif, et empêche de le reproposer). PlayerViewModel détecte le tampon DJ réduit et le recomplète.
        if (removed != null) djPlaybackController.onAutoSongRejected(removed.predecessor?.id, removed.song.id, "retiré de la file par l'utilisateur")
        invalidateDjPredictions(if (removed != null) "proposition '${removed.song.title}' rejetée" else "morceau retiré de la file manuelle (index $i)")
        emitState()
    }
    fun moveQueueItem(from: Int, to: Int) { queueManager.moveItem(from, to); invalidateDjPredictions("file réordonnée ($from→$to)"); emitState() }

    /**
     * AJOUT (suppression de fichiers audio — voir SongDeletionManager) : retire [ids] de la lecture.
     *
     *  1. les morceaux supprimés quittent la file (manuelle, aléatoire, tampon DJ, historique) ;
     *  2. si le morceau EN COURS fait partie des suppressions → on passe directement au suivant, ou la lecture
     *     s'arrête (et la file est vidée) s'il n'y en a pas ;
     *  3. DJ IA : les prédictions sont recalculées ; l'état est republié pour l'interface.
     * À appeler sur le thread principal.
     */
    fun purgeSongs(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val cur = queueManager.currentSong
        val currentDeleted = cur != null && cur.id in ids
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "[Retrait] purgeSongs(${ids.size} morceau(x) supprimé(s) ou introuvable(s)) — morceau en cours " +
                    if (currentDeleted) "'${cur?.title}' RETIRÉ → passage au suivant ou arrêt" else "conservé",
        )
        queueManager.removeSongs(ids)
        if (currentDeleted) {
            val hadNext = queueManager.hasNext
            next()                                    // suivant s'il existe, sinon arrêt propre (clôture, stop, événement de fin de file)
            if (hadNext) queueManager.removeSongs(ids) // 2e passe : le morceau supprimé était passé dans l'historique
            else {
                queueManager.clear()                  // plus rien à lire : on n'affiche pas un morceau supprimé
                djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "[Retrait] plus aucun morceau à lire → file vidée, lecture arrêtée")
            }
        }
        invalidateDjPredictions("suppression de ${ids.size} fichier(s)")
        emitState()
    }

    /** [curated] : [songs] est une playlist choisie par l'utilisateur (ses enchaînements sont mixés en lecture linéaire). */
    fun playSongs(songs: List<Song>, startIndex: Int = 0, shuffleMode: ShuffleMode? = null, curated: Boolean = false) {
        leaveLineInForPhoneMusic("playSongs(${songs.size} morceaux)")
        queueManager.load(songs, startIndex, shuffleMode ?: queueManager.currentShuffleMode, curated)
        val song = queueManager.currentSong ?: return
        loadAndPlay(song)
    }

    fun playSmartQueue(songs: List<Song>, startSong: Song?) {
        leaveLineInForPhoneMusic("playSmartQueue(${songs.size} morceaux)")
        queueManager.loadSmartQueue(songs, startSong)
        val song = queueManager.currentSong ?: return
        loadAndPlay(song)
    }

    // ── Lecture effective ─────────────────────────────────────────────

    /**
     * Charge [song] dans ExoPlayer et informe [CastBridge] du changement.
     *
     * CastBridge prend en charge :
     *  - Pointer LocalHttpServer vers le bon fichier.
     *  - Envoyer SetAVTransportURI + Play à l'enceinte active.
     * Ce service n'a pas besoin de connaître l'état de la diffusion.
     */
    /** Faux pendant un "précédent" : revenir en arrière n'est pas un enchaînement A→B choisi par l'utilisateur. */
    internal var learnSequences = true

    // v12 : actions silencieuses demandées par CastBridge (recalage / réparation / pause-reprise du lecteur local).
    // Pendant cette fenêtre, les callbacks ExoPlayer ne sont PAS répercutés vers l'enceinte et le Seek n'est pas compté comme un geste utilisateur.
    @Volatile internal var castHooksMutedUntil = 0L
    @Volatile internal var suppressCastSeekStatsUntil = 0L

    fun emitStatePublic() = emitState()


}