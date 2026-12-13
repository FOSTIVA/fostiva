package com.fostiva.app.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import com.fostiva.app.R
import com.fostiva.app.audio.EqSettings
import com.fostiva.app.audio.EqualizerManager
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.data.model.SpeakerGroup
import com.fostiva.app.i18n.UiText
import com.fostiva.app.util.AppForegroundTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — CastBridge v12 (SONOS = HORLOGE DE RÉFÉRENCE)
 *
 * ════════════════════════════════════════════════════════════════════
 * v12 — DIAGNOSTIC DU LOG DU 26/10 (16:29 → 18:06) ET CORRECTIFS
 * ════════════════════════════════════════════════════════════════════
 * 1) LECTEUR LOCAL QUI SE FIGE EN ARRIÈRE-PLAN (cause racine des morceaux « qui tournent en rond »)
 *    En cast le lecteur du téléphone joue MUET : il ne sert que d'horloge et de file d'attente. Or 14 morceaux sur 16
 *    ont vu ce lecteur se bloquer à ≈ 61 s (336 « UNDERRUN audio » dans le log, à 60760–63440 ms) — uniquement
 *    application en arrière-plan (jamais entre 17:23 et 17:27, au premier plan), c'est-à-dire pendant que
 *    l'analyse DJ IA tourne (elle ne travaille QU'en arrière-plan, voir AppForegroundTracker). Conséquences :
 *      - la surveillance v10 constatait une « dérive » (Sonos à 71 s, téléphone figé à 61,8 s) et faisait un Seek de
 *        l'enceinte EN ARRIÈRE → le morceau repartait de 61 s = « tourne en rond » (17:29:38, 17:44:36, 17:47:30…) ;
 *      - Sonos finissait le morceau, le téléphone restait figé → STOPPED/pos=0 → ré-envoi du MÊME morceau, ou attente
 *        de plusieurs minutes avant d'enchaîner (17:32 → 17:35, 16:40 → 16:44).
 *    Correctif : SONOS EST L'HORLOGE. Le téléphone suit (Seek local silencieux vers la position Sonos, réparation du
 *    lecteur figé), on ne fait plus JAMAIS reculer l'enceinte automatiquement (seul un Seek de l'utilisateur sur
 *    le téléphone est répercuté), et quand Sonos finit un morceau c'est le téléphone qui est invité à avancer.
 *
 * 2) SILENCE ENTRE DEUX MORCEAUX (≈ 4 s) — 3 causes
 *    a. Le téléphone finit ≈ 1,7 s AVANT Sonos (démarrage côté Sonos plus tardif) ; ExoPlayer passe alors en pause
 *       une fraction de seconde → CastBridge envoyait Pause (qui COUPAIT la fin du morceau, ou échouait en 701),
 *       puis la prise de contrôle complète : 4 requêtes d'état, PlayMode, SetAVTransportURI, 800 ms d'attente,
 *       Play, vérification… Correctif : Pause DÉBOUNCÉE (annulée si un morceau suit), plus de coupure de la fin.
 *    b. Chaque changement de morceau refaisait la prise de contrôle COMPLÈTE. Correctif : BASCULE RAPIDE
 *       (SetAVTransportURI + Play immédiats) quand l'enceinte joue déjà notre flux.
 *    c. Rechargement du flux par l'enceinte. Correctif : PRÉCHARGEMENT — le morceau suivant est annoncé par
 *       SetNextAVTransportURI et servi par [LocalHttpServer] (désormais multi-fichiers). Sonos ENCHAÎNE SEUL.
 *       ⚠ Non vérifié sur ce firmware au moment de l'écriture : tout est contrôlé à l'exécution et loggé
 *       (NextURI relu, enchaînement observé). Si l'enceinte ne s'y plie pas → repli automatique : attente de la fin
 *       réelle du morceau côté Sonos puis bascule rapide (silence réduit à ≈ 1 s).
 *
 * 3) QUELQU'UN D'AUTRE PREND LES ENCEINTES (nouveau comportement demandé)
 *    Avant : la source était « ré-imposée » jusqu'à 3 fois (on se battait avec l'autre personne). Maintenant :
 *    source étrangère confirmée (2 contrôles à 1,2 s d'intervalle) → [handOverToPhone] : la diffusion s'arrête
 *    PROPREMENT (aucun Stop envoyé : on ne coupe pas ce que l'autre joue), le lecteur du téléphone est
 *    dé-muté et reprend à la position réelle, un message l'explique. Même chose si l'enceinte est arrêtée
 *    par un tiers ; une PAUSE faite depuis l'app Sonos est répercutée sur le téléphone (il se met aussi en pause).
 *
 * 4) DIVERS
 *    - Passage premier plan ↔ arrière-plan loggué et réveil immédiat de la surveillance (réparation sans attendre).
 *    - Mute du lecteur local dédoublonné (plus de setAudioAttributes à chaque morceau).
 *    - Tous les états utiles sont loggués avec le préfixe « [v12] » pour relire un cast uniquement avec le fichier txt.
 *
 * Historique (résumé) : v11 entrée Aux = le Port coordonne ; v10 surveillance + lecteur figé + volume ; v9 prise de
 * contrôle Sonos en 7 étapes (instantané, sortie de groupe, PlayMode, stratégies de repli, vérification, resynchro,
 * surveillance) ; v8 égaliseur appliqué au flux (rendu WAV + préchargement EQ) ; v7 logs complets via DjLogger.
 */
@Singleton
class CastBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localHttpServer: LocalHttpServer,
    private val upnpController : UPnPController,
    private val djLogger        : com.fostiva.app.dj.util.DjLogger,
    private val equalizerManager: EqualizerManager,
    private val eqRenderer      : EqCastRenderer,
    private val castVolumeController: CastVolumeController,
) {
    private val TAG    = "CastBridge"
    private val netLog = CastLog(djLogger, TAG)
    private val scope  = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var activeSpeaker : Speaker?      = null
    @Volatile private var activeGroup   : SpeakerGroup? = null
    @Volatile private var currentSong   : Song?         = null
    @Volatile private var currentFile   : File?         = null
    @Volatile private var isCasting     : Boolean       = false

    private val _castStatus = MutableStateFlow<CastStatus>(CastStatus.Idle)
    val castStatus: StateFlow<CastStatus> = _castStatus.asStateFlow()

    private var castJob: Job? = null

    /** Enregistré par FostivaMediaService — mute (true) / unmute (false) ExoPlayer. */
    private var muteCallback: ((Boolean) -> Unit)? = null
    fun setMuteCallback(cb: (Boolean) -> Unit) { muteCallback = cb }

    /** v12 : dernier état de mute demandé au lecteur local (null = inconnu) — évite de reconfigurer ExoPlayer pour rien. */
    @Volatile private var localMuted: Boolean? = null
    private fun applyLocalMute(mute: Boolean) {
        if (localMuted == mute) return
        localMuted = mute
        muteCallback?.invoke(mute)
    }

    /** Enregistrés par FostivaMediaService — position (ms) et état lecture du lecteur local. */
    private var positionProvider: (() -> Long)? = null
    private var playingProvider : (() -> Boolean)? = null
    fun setPlayerStateProviders(position: () -> Long, playing: () -> Boolean) {
        positionProvider = position; playingProvider = playing
    }

    /**
     * v12 — Actions que CastBridge demande au lecteur local (le téléphone SUIT Sonos). Implémenté par
     * FostivaMediaService ; toutes les méthodes sont silencieuses (aucune statistique d'écoute faussée,
     * aucun écho vers l'enceinte).
     */
    interface LocalPlayerControl {
        /** Place le lecteur local à [positionMs] sans le signaler comme un Seek de l'utilisateur. [hard] = redémarre aussi la sortie audio (lecteur figé). */
        fun seekLocal(positionMs: Long, hard: Boolean)
        /** Met le lecteur local en pause (pause faite sur l'enceinte par un tiers). */
        fun pauseLocal()
        /** Relance le lecteur local (reprise faite sur l'enceinte). */
        fun playLocal()
        /** Passe au morceau suivant de la file parce que Sonos a fini/enchaîné [expectedSongId]. */
        fun advanceLocal(expectedSongId: Long)
    }
    @Volatile private var localControl: LocalPlayerControl? = null
    fun setLocalPlayerControl(c: LocalPlayerControl) { localControl = c }

    /** Signature EQ du fichier actuellement servi ("flat" = fichier original). */
    @Volatile private var servedSignature: String = "flat"
    private var eqJob: Job? = null
    private var prefetchJob: Job? = null
    @Volatile private var prefetchSongId: Long = -1L
    @Volatile private var lastPrefetchSong: Song? = null

    private var watchJob: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var castSongId: Long = -1L
    @Volatile private var resumeCount: Int = 0

    // ── v12 : état de la diffusion de morceaux (Sonos = horloge) ─────────────────────────────
    /** Morceau courant du TÉLÉPHONE (file d'attente). */
    @Volatile private var expectedSongId: Long = -1L
    /** Morceau (à nous) que Sonos joue, d'après l'URI de sa piste ; -1 = inconnu. */
    @Volatile private var sonosSongId: Long = -1L
    /** true = l'enceinte joue déjà NOTRE flux (prise de contrôle complète faite) → les changements de morceau peuvent être rapides. */
    @Volatile private var takenOver: Boolean = false
    private val takenOverIds: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    /** Un changement de morceau est en cours : la surveillance et le volume attendent. */
    @Volatile private var switching: Boolean = false
    private val switchGen = AtomicInteger(0)
    @Volatile private var naturalEndAtMs: Long = 0L
    @Volatile private var ignoreForeignUntil: Long = 0L
    @Volatile private var lastUserSeekAt: Long = 0L
    @Volatile private var lastSwitchDoneAt: Long = 0L

    /** Morceau suivant annoncé à l'enceinte (SetNextAVTransportURI) et relu dans NextURI. */
    private data class Preloaded(val songId: Long, val token: String, val url: String, val durationMs: Long)
    @Volatile private var preloaded: Preloaded? = null
    @Volatile private var awaitingGaplessId: Long = -1L
    @Volatile private var gaplessWaitSince: Long = 0L
    @Volatile private var nextUriRejections: Int = 0
    @Volatile private var nextUriBroken: Boolean = false
    @Volatile private var nextUriVerified: Boolean = false

    // Pause débouncée (voir onPlaybackPaused)
    private var pauseJob: Job? = null
    @Volatile private var pauseSent: Boolean = false
    @Volatile private var lastOwnPauseAt: Long = 0L
    /** true = nous avons mis le téléphone en pause parce que quelqu'un a mis l'enceinte en pause. */
    @Volatile private var mirroredPause: Boolean = false

    // Dernière observation de Sonos (pour estimer sa position si la surveillance est interrompue)
    @Volatile private var lastSonosPos: Long = 0L
    @Volatile private var lastSonosDur: Long = 0L
    @Volatile private var lastSonosPosAt: Long = 0L
    @Volatile private var lastSonosSongId: Long = -1L

    /** Réveille la surveillance tout de suite (retour au premier plan, Seek utilisateur, enchaînement…). */
    private val watchWake = Channel<Unit>(Channel.CONFLATED)

    /** v10 : ENTRÉE AUX — coordinateur qui joue l'entrée ligne d'un Port (null = mode téléphone). */
    @Volatile private var lineInCoordinator: Speaker? = null
    @Volatile private var lineInVolumeTarget: CastVolumeController.VolumeTarget? = null
    @Volatile private var lineInReimpose: Int = 0
    @Volatile private var lineInUserPaused: Boolean = false
    private val _lineInPlaying = MutableStateFlow(false)
    /** true = l'entrée Aux joue côté Sonos ; false = en pause / arrêtée (pilote l'icône ▶/⏸ du lecteur). */
    val lineInPlaying: StateFlow<Boolean> = _lineInPlaying.asStateFlow()
    private val _lineInPort = MutableStateFlow<Speaker?>(null)
    /** Port dont l'entrée Aux est actuellement diffusée (null = aucun). */
    val lineInPort: StateFlow<Speaker?> = _lineInPort.asStateFlow()

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startEqObserver() {
        scope.launch {
            // drop(1) : ignore la valeur courante rejouée à la souscription ; debounce : un slider
            // déplacé produit des dizaines de valeurs — on ne re-rend qu'une fois qu'il s'arrête.
            equalizerManager.settings.drop(1).debounce(900).collect { onEqChanged(it) }
        }
    }

    /** v12 : trace chaque passage premier plan ↔ arrière-plan pendant une diffusion et réveille la surveillance. */
    private fun startForegroundObserver() {
        scope.launch {
            var first = true
            AppForegroundTracker.isForeground.collect { fg ->
                if (first) { first = false; return@collect }
                if (!isCasting) return@collect
                val phonePos = positionProvider?.invoke() ?: -1L
                netLog.i(TAG, "[v12] Application passée ${if (fg) "AU PREMIER PLAN" else "EN ARRIÈRE-PLAN"} pendant la diffusion " +
                        "(téléphone : playing=${playingProvider?.invoke()} pos=${phonePos}ms ; dernier état Sonos : pos=${lastSonosPos}ms " +
                        "morceau=${sonosSongId} il y a ${System.currentTimeMillis() - lastSonosPosAt}ms) → contrôle immédiat")
                watchWake.trySend(Unit)
            }
        }
    }

    init {
        netLog.i(TAG, "CastBridge v12 initialisé — Sonos = horloge de référence, bascule rapide, préchargement du morceau suivant, " +
                "reprise sur le téléphone si un tiers prend les enceintes ; observation de l'égaliseur et du premier plan active")
        // Les touches volume règlent la cible courante (enceinte, groupe ou groupe en entrée Aux)
        castVolumeController.setTargetProvider {
            if (!isCasting) null
            else if (lineInCoordinator != null) lineInVolumeTarget
            else activeGroup?.let { g ->
                CastVolumeController.VolumeTarget(g.coordinator, true, g.groupId, g.allSpeakers.map { it.ipAddress })
            } ?: activeSpeaker?.let { sp ->
                CastVolumeController.VolumeTarget(sp, false, null, listOf(sp.ipAddress))
            }
        }
        castVolumeController.setBusyProvider { switching }
        startEqObserver()
        startForegroundObserver()
    }

    private companion object {
        const val WATCH_INTERVAL_MS   = 4_000L   // contrôle normal de l'enceinte
        const val WATCH_NEAR_END_MS   = 1_000L   // contrôle serré quand Sonos approche de la fin d'un morceau
        const val FOREIGN_RECHECK_MS  = 1_200L   // 2e contrôle avant de conclure « source prise par un tiers »
        const val MAX_RESUME          = 3
        const val MAX_REIMPOSE        = 3        // entrée Aux uniquement
        const val FREEZE_TICKS        = 2        // 2 contrôles consécutifs sans avancer = lecteur local figé
        const val MAX_HEAL            = 3        // tentatives de réparation du lecteur local par morceau
        const val RESYNC_TOL_MS       = 2_500L   // écart toléré entre Sonos et le téléphone (le téléphone suit Sonos au-delà)
        const val PAUSE_DEBOUNCE_MS   = 700L     // une pause suivie d'un morceau dans ce délai = simple transition
        const val NATURAL_END_WINDOW_MS = 2_500L // un changement de morceau dans ce délai après STATE_ENDED = fin naturelle
        const val TAIL_WAIT_MAX_MS    = 8_000L   // on attend au plus ce temps la fin du morceau côté Sonos
        const val TAIL_SWITCH_LEAD_MS = 500L     // on lance la bascule ce temps avant la fin réelle côté Sonos
        const val NATURAL_END_MARGIN_MS = 9_000L // STOPPED à moins de ce temps de la fin = fin naturelle
        const val GAPLESS_GRACE_MS    = 7_000L   // délai de grâce après la fin prévue avant de conclure « Sonos n'enchaîne pas seul »
        const val MAX_NEXT_REJECTIONS = 2
    }

    // ── API → CastViewModel ───────────────────────────────────────────

    /** Remet à zéro l'état « Sonos joue notre flux » (nouvelle sortie choisie, échec, fin de diffusion). */
    private fun resetTakeoverState(why: String) {
        takenOver = false; takenOverIds.clear()
        preloaded = null; awaitingGaplessId = -1L
        sonosSongId = -1L; lastSonosSongId = -1L
        pauseSent = false; mirroredPause = false
        netLog.d(TAG, "[v12] état de prise de contrôle remis à zéro ($why)")
    }

    /**
     * Choisit UNE enceinte comme sortie. [groupMembers] = toutes les enceintes du groupe auquel elle appartient (vide si elle
     * est seule) : le groupe est alors DISSOUS (voir [dissolveGroup]) pour que le terrain soit propre.
     */
    fun setActiveSpeaker(speaker: Speaker, groupMembers: List<Speaker> = emptyList()) {
        netLog.banner("setActiveSpeaker('${speaker.name}')")
        netLog.i(TAG, "Détail enceinte : id=${speaker.id} ip=${speaker.ipAddress}:${speaker.port} " +
                "protocol=${speaker.protocol} isGrouped=${speaker.isGrouped} isGroupMaster=${speaker.isGroupMaster} " +
                "groupId=${speaker.groupId} volume=${speaker.volume}%")

        if (speaker.ipAddress.isBlank()) {
            netLog.e(TAG, "Abandon : '${speaker.name}' n'a pas d'adresse IP. Rafraîchissez la découverte.")
            _castStatus.value = CastStatus.Error(UiText.res(R.string.cast_err_no_ip, speaker.name))
            return
        }

        // v12 : une enceinte choisie INDIVIDUELLEMENT joue SEULE → son groupe est dissous (aucun demi-groupe laissé derrière)
        val dissolving = speaker.isGrouped || groupMembers.size > 1
        if (dissolving) {
            netLog.w(TAG, "'${speaker.name}' fait partie d'un groupe (coordinator=${speaker.isGroupMaster}, " +
                    "${groupMembers.size} enceinte(s) connue(s)) : le groupe va être DISSOUS avant la diffusion.")
        }

        val previousTargets = getCoordinators()
        leaveLineInMode("sélection de l'enceinte '${speaker.name}'")
        activeSpeaker = if (dissolving) speaker.copy(isGrouped = false, isGroupMaster = true) else speaker   // elle sera seule une fois le groupe dissous
        activeGroup   = null
        isCasting     = true
        resetTakeoverState("nouvelle enceinte '${speaker.name}'")
        nextUriRejections = 0; nextUriBroken = false
        castVolumeController.activate()
        stopPreviousOutputs(previousTargets, listOf(speaker.ipAddress))
        if (dissolving) dissolveGroup(speaker, groupMembers)

        val song = currentSong; val file = currentFile
        if (song != null && file != null) {
            netLog.i(TAG, "Chanson déjà en cours ('${song.title}') → lancement immédiat du cast")
            startCastTo(listOf(activeSpeaker ?: speaker), song, file, allowFast = false)   // copie « seule » si le groupe est dissous
        } else {
            netLog.i(TAG, "Aucune chanson en cours → statut 'Ready', en attente de la prochaine lecture")
            applyLocalMute(true)
            _castStatus.value = CastStatus.Ready(speaker.name)
        }
    }

    fun setActiveGroup(group: SpeakerGroup) {
        netLog.banner("setActiveGroup('${group.displayName}')")
        netLog.i(TAG, "Coordinator=${group.coordinator.name}@${group.coordinator.ipAddress} " +
                "membres=${group.members.map { "${it.name}@${it.ipAddress}" }}")
        val previousTargets = getCoordinators()
        leaveLineInMode("sélection du groupe '${group.displayName}'")
        activeGroup   = group
        activeSpeaker = null
        isCasting     = true
        resetTakeoverState("nouveau groupe '${group.displayName}'")
        nextUriRejections = 0; nextUriBroken = false
        castVolumeController.activate()
        stopPreviousOutputs(previousTargets, group.allSpeakers.map { it.ipAddress })

        // FIX 1 : pour un groupe, on envoie UNIQUEMENT au coordinator
        val coordinator = group.coordinator
        if (coordinator.ipAddress.isBlank()) {
            netLog.e(TAG, "Abandon : le coordinator '${coordinator.name}' n'a pas d'IP.")
            _castStatus.value = CastStatus.Error(UiText.res(R.string.cast_err_coordinator_no_ip, coordinator.name))
            return
        }

        val song = currentSong; val file = currentFile
        if (song != null && file != null) {
            netLog.i(TAG, "Chanson déjà en cours ('${song.title}') → envoi au coordinator uniquement")
            // On envoie seulement au coordinator — il redistribue aux membres via SonosNet
            startCastTo(listOf(coordinator), song, file, allowFast = false)
        } else {
            netLog.i(TAG, "Aucune chanson en cours → statut 'Ready'")
            applyLocalMute(true)
            _castStatus.value = CastStatus.Ready(group.displayName)
        }
    }

    fun clearOutput() {
        netLog.banner("clearOutput() → retour haut-parleur téléphone")
        // v10 : on capture les cibles AVANT de les effacer (bug : Stop n'était jamais envoyé, l'enceinte continuait)
        val toStop = getCoordinators()
        netLog.i(TAG, "clearOutput : enceintes à arrêter = ${toStop.map { it.name }} (entrée Aux=${lineInCoordinator != null})")
        isCasting = false; activeSpeaker = null; activeGroup = null
        lineInCoordinator = null; lineInVolumeTarget = null; _lineInPort.value = null
        _lineInPlaying.value = false; lineInUserPaused = false
        castJob?.cancel(); watchJob?.cancel(); pauseJob?.cancel()
        eqJob?.cancel(); prefetchJob?.cancel()
        switching = false
        resetTakeoverState("clearOutput")
        releaseWifiLock()
        castVolumeController.deactivate()
        scope.launch { eqRenderer.clearCache() }
        applyLocalMute(false)  // FIX 2 : unmute avant arrêt enceintes
        scope.launch {
            stopRemoteSpeakers(toStop)
            localHttpServer.stopServer()
        }
        _castStatus.value = CastStatus.Idle
    }

    /** v10 : quitte le mode entrée Aux (si actif) et arrête l'ancien coordinateur de l'entrée Aux. */
    private fun leaveLineInMode(reason: String) {
        val old = lineInCoordinator ?: return
        netLog.i(TAG, "Sortie du mode entrée Aux ($reason) — '${old.name}' sera arrêtée si elle n'est pas la nouvelle cible")
        lineInCoordinator = null; lineInVolumeTarget = null; _lineInPort.value = null
        _lineInPlaying.value = false; lineInUserPaused = false
        watchJob?.cancel()
    }

    /** v10 : arrête les enceintes de l'ancienne sortie qui ne font pas partie de la nouvelle (sinon elles joueraient encore). */
    private fun stopPreviousOutputs(previous: List<Speaker>, keepIps: List<String>) {
        val toStop = previous.filter { it.ipAddress !in keepIps }
        if (toStop.isEmpty()) return
        netLog.i(TAG, "Ancienne sortie remplacée → arrêt de ${toStop.map { it.name }}")
        scope.launch { stopRemoteSpeakers(toStop) }
    }

    // ── v12 : dissolution d'un groupe quand UNE enceinte est choisie ────────────────────────────

    private var dissolveJob: Job? = null

    /** À attendre avant de rafraîchir la topologie affichée (le ViewModel s'en sert). */
    suspend fun awaitGroupDissolved() { dissolveJob?.join() }

    /**
     * Dissout le groupe de [chosen] : chaque membre redevient SON propre groupe (BecomeCoordinatorOfStandaloneGroup),
     * les esclaves d'abord puis l'ancien coordinateur ; toutes les enceintes autres que [chosen] sont ensuite arrêtées
     * (sinon l'ancien coordinateur continuerait à jouer l'ancien contenu seul). [chosen] n'est pas arrêtée : la diffusion
     * du téléphone remplace directement ce qu'elle joue. Aucune autre enceinte du réseau n'est touchée.
     * (Cette dissolution est VOLONTAIRE, demandée par l'utilisateur ; une prise de contrôle par un tiers ne touche jamais aux groupes.)
     */
    private fun dissolveGroup(chosen: Speaker, members: List<Speaker>) {
        val all = (members.ifEmpty { listOf(chosen) } + chosen).distinctBy { it.id }
        dissolveJob?.cancel()
        dissolveJob = scope.launch {
            netLog.banner("DISSOLUTION DU GROUPE de '${chosen.name}' — ${all.map { it.name }}")
            for (m in all.sortedBy { it.isGroupMaster }) {   // esclaves d'abord, coordinateur en dernier
                if (m.ipAddress.isBlank()) { netLog.w(TAG, "  '${m.name}' sans IP : ignorée"); continue }
                val ok = upnpController.becomeStandaloneCoordinator(m.ipAddress, m.port)
                netLog.i(TAG, "  '${m.name}' redevient seule : ${if (ok) "OK" else "ÉCHEC (non bloquant)"}")
                if (m.id != chosen.id) {
                    runCatching { upnpController.stop(m.ipAddress, m.port) }
                        .onFailure { netLog.w(TAG, "  Stop '${m.name}' a échoué (non bloquant) : ${it.message}") }
                }
            }
            delay(700)   // laisse Sonos recomposer la topologie
            netLog.i(TAG, "Groupe dissous : '${chosen.name}' est seule, les autres membres sont autonomes et à l'arrêt")
        }
    }

    // ── v12 : quelqu'un d'autre a pris les enceintes → on rend le son au téléphone ─────────────

    /**
     * Arrête PROPREMENT la diffusion et reprend sur le téléphone, SANS rien envoyer aux enceintes (ce qu'un tiers
     * y joue ne nous appartient plus). Le lecteur local est dé-muté, replacé à la position réelle de Sonos s'il
     * avait dérivé/s'était figé, et relancé si c'est nous qui l'avions mis en pause pour suivre l'enceinte.
     */
    private fun handOverToPhone(reason: String, userMessage: UiText) {
        if (!isCasting) return
        val names = getCoordinators().map { it.name }
        val estSonosPos = if (lastSonosPosAt > 0L && lastSonosDur > 0L)
            (lastSonosPos + (System.currentTimeMillis() - lastSonosPosAt)).coerceAtMost(lastSonosDur) else -1L
        val phonePos = positionProvider?.invoke() ?: 0L
        netLog.banner("REPRISE SUR LE TÉLÉPHONE — $reason")
        netLog.w(TAG, "[v12] Diffusion interrompue sur $names : $reason. Aucune commande Stop/Pause envoyée aux enceintes. " +
                "Téléphone : pos=${phonePos}ms playing=${playingProvider?.invoke()} ; estimation position Sonos=${estSonosPos}ms ; " +
                "pause répercutée=$mirroredPause ; morceau téléphone=$expectedSongId morceau Sonos=$sonosSongId")
        isCasting = false
        val wasMirroredPause = mirroredPause
        castJob?.cancel(); pauseJob?.cancel(); eqJob?.cancel(); prefetchJob?.cancel()
        // watchJob : on ne l'annule pas ici (l'appelant EST peut-être la surveillance) — sa boucle s'arrête seule (isCasting=false)
        switching = false
        activeSpeaker = null; activeGroup = null
        resetTakeoverState("reprise sur le téléphone")
        releaseWifiLock()
        castVolumeController.deactivate()
        applyLocalMute(false)
        scope.launch {
            eqRenderer.clearCache()
            localHttpServer.stopServer()
        }
        // Le lecteur local a pu se figer : on le remet à la position réelle si l'écart est net
        if (estSonosPos >= 0L && kotlin.math.abs(phonePos - estSonosPos) > RESYNC_TOL_MS * 2) {
            netLog.i(TAG, "[v12] Lecteur local replacé à ${estSonosPos}ms (il était à ${phonePos}ms)")
            localControl?.seekLocal(estSonosPos, hard = true)
        }
        if (wasMirroredPause) localControl?.playLocal()
        // Message (UI) puis retour à Idle : le ViewModel retire alors la sélection d'enceinte affichée
        _castStatus.value = CastStatus.Error(userMessage)
        scope.launch {
            delay(400)
            if (!isCasting) _castStatus.value = CastStatus.Idle
        }
    }

    /** Version AFFICHÉE (traduite) de [describeForeignSource]. */
    private fun describeForeignSourceUi(uri: String): UiText = UiText.res(
        when {
            uri.isBlank() -> R.string.cast_foreign_none
            uri.startsWith("x-rincon:") -> R.string.cast_foreign_other_group
            uri.startsWith("x-rincon-queue:") -> R.string.cast_foreign_queue
            uri.startsWith("x-rincon-stream:") -> R.string.cast_foreign_line_in
            uri.startsWith("x-sonos-htastream:") -> R.string.cast_foreign_tv
            uri.startsWith("x-sonos-spotify:") -> R.string.cast_foreign_spotify
            uri.startsWith("x-sonosapi-") -> R.string.cast_foreign_streaming
            else -> R.string.cast_foreign_other
        },
    )

    private fun describeForeignSource(uri: String): String = when {
        uri.isBlank()                      -> "plus aucune source"
        uri.startsWith("x-rincon:")        -> "rejointe à un autre groupe"
        uri.startsWith("x-rincon-queue:")  -> "file d'attente Sonos"
        uri.startsWith("x-rincon-stream:") -> "entrée ligne"
        uri.startsWith("x-sonos-htastream:") -> "TV"
        uri.startsWith("x-sonos-spotify:") -> "Spotify"
        uri.startsWith("x-sonosapi-")      -> "service de streaming / radio"
        else                               -> "une autre source"
    }

    // ── API → FostivaMediaService ──────────────────────────────────────

    /** v12 : appelé par le service quand ExoPlayer atteint la fin naturelle d'un morceau (STATE_ENDED), AVANT l'enchaînement. */
    fun onNaturalEnd() {
        naturalEndAtMs = System.currentTimeMillis()
        if (isCasting && lineInCoordinator == null) {
            netLog.d(TAG, "[v12] fin naturelle du morceau côté téléphone (Sonos a encore ≈ ${
                if (lastSonosDur > 0) (lastSonosDur - (lastSonosPos + System.currentTimeMillis() - lastSonosPosAt)).coerceAtLeast(0) else -1}ms à jouer)")
        }
    }

    /** v12 : appelé par le service quand l'UTILISATEUR déplace la barre de progression du téléphone → l'enceinte suit immédiatement. */
    fun onLocalSeek(positionMs: Long) {
        if (!isCasting || lineInCoordinator != null || !takenOver || switching) return
        lastUserSeekAt = System.currentTimeMillis()
        val targets = getCoordinators()
        netLog.i(TAG, "[v12] Seek utilisateur sur le téléphone → ${positionMs}ms : l'enceinte suit")
        scope.launch {
            targets.forEach { sp ->
                if (upnpController.seek(sp.ipAddress, sp.port, positionMs + 300L)) {
                    lastSonosPos = positionMs; lastSonosPosAt = System.currentTimeMillis()
                }
            }
            watchWake.trySend(Unit)
        }
    }

    /** v12 : le service n'a pas pu avancer sur le morceau que Sonos joue (file modifiée) → on remet Sonos sur le morceau du téléphone. */
    fun onLocalAdvanceRefused(songId: Long) {
        val song = currentSong; val file = currentFile
        if (!isCasting || song == null || file == null) return
        netLog.w(TAG, "[v12] Le téléphone n'a pas pu avancer sur le morceau $songId joué par Sonos (file modifiée) → l'enceinte est remise sur '${song.title}'")
        startCastTo(getCoordinators(), song, file)
    }

    fun onSongChanged(song: Song) {
        val naturalEnd = System.currentTimeMillis() - naturalEndAtMs < NATURAL_END_WINDOW_MS
        netLog.i(TAG, "onSongChanged('${song.title}') id=${song.id} filePath='${song.filePath}' fin naturelle=$naturalEnd")
        pauseJob?.cancel()   // un morceau suit : la pause de transition n'a plus lieu d'être
        val file    = resolveFile(song)
        currentFile = file
        currentSong = song
        expectedSongId = song.id
        if (!isCasting) {
            netLog.d(TAG, "  → isCasting=false, pas de relance de cast")
            return
        }
        if (lineInCoordinator != null) {
            netLog.d(TAG, "  → entrée Aux active : le changement de morceau du téléphone est ignoré")
            return
        }
        if (file == null) {
            netLog.e(TAG, "  → resolveFile() a retourné null pour '${song.title}' " +
                    "(filePath='${song.filePath}') — IMPOSSIBLE de diffuser cette piste, cast abandonné silencieusement.")
            return
        }
        // Sonos joue déjà ce morceau (il a enchaîné seul, ou le service a avancé sur notre demande) : rien à envoyer
        if (takenOver && sonosSongId == song.id) {
            netLog.i(TAG, "  → [v12] Sonos joue déjà '${song.title}' : aucune commande envoyée")
            updateCastTitle(song)
            return
        }
        // Fin naturelle + morceau suivant déjà annoncé à l'enceinte : elle enchaîne seule, sans silence
        val pre = preloaded
        if (takenOver && naturalEnd && !nextUriBroken && pre != null && pre.songId == song.id) {
            awaitingGaplessId = song.id; gaplessWaitSince = System.currentTimeMillis()
            netLog.i(TAG, "  → [v12] ENCHAÎNEMENT SANS SILENCE : '${song.title}' est déjà préchargé sur l'enceinte (NextURI), elle enchaîne seule — aucune commande")
            updateCastTitle(song)
            watchWake.trySend(Unit)
            return
        }
        netLog.i(TAG, "  → relance du cast avec le nouveau fichier : ${file.absolutePath}")
        startCastTo(getCoordinators(), song, file, naturalEnd = naturalEnd)
    }

    private fun updateCastTitle(song: Song) {
        val st = _castStatus.value
        if (st is CastStatus.Casting && st.songTitle != song.title) _castStatus.value = st.copy(songTitle = song.title)
    }

    fun onPlaybackStarted() {
        if (!isCasting || lineInCoordinator != null) return
        val hadPendingPause = pauseJob?.isActive == true
        pauseJob?.cancel()
        netLog.d(TAG, "onPlaybackStarted() — castStatus actuel = ${_castStatus.value} ; pause en attente annulée=$hadPendingPause ; Pause déjà envoyée=$pauseSent")
        when (_castStatus.value) {
            is CastStatus.Casting -> {
                if (!pauseSent) { netLog.d(TAG, "  → l'enceinte n'a jamais été mise en pause : pas de Play à renvoyer"); return }
                pauseSent = false
                scope.launch {
                    getCoordinators().forEach { s ->
                        runCatching { upnpController.play(s.ipAddress, s.port) }
                            .onFailure { netLog.e(TAG, "Play (relance) ${s.name} a échoué", it) }
                    }
                }
            }
            is CastStatus.Ready -> {
                val song = currentSong; val file = currentFile
                if (song != null && file != null) {
                    startCastTo(getCoordinators(), song, file, allowFast = false)
                } else {
                    netLog.w(TAG, "onPlaybackStarted() en état Ready mais song/file null — rien à diffuser")
                }
            }
            else -> netLog.d(TAG, "onPlaybackStarted() ignoré (état ${_castStatus.value})")
        }
    }

    /**
     * Pause du lecteur local. [immediate] = geste de l'utilisateur (bouton ⏸) → envoyée tout de suite. Sinon (callback
     * ExoPlayer) elle est DÉBOUNCÉE de [PAUSE_DEBOUNCE_MS] : à la fin d'un morceau ExoPlayer passe en pause une fraction
     * de seconde avant le morceau suivant ; l'envoyer coupait la fin du morceau sur Sonos (log 17:28:03 et 17:35:14).
     */
    fun onPlaybackPaused(immediate: Boolean = false) {
        if (!isCasting || lineInCoordinator != null) return
        pauseJob?.cancel()
        if (immediate) {
            netLog.i(TAG, "onPlaybackPaused(immédiate) — pause demandée par l'utilisateur")
            scope.launch { sendPauseToSpeakers() }
            return
        }
        netLog.d(TAG, "onPlaybackPaused() — envoi différé de ${PAUSE_DEBOUNCE_MS}ms (annulé si un morceau suit)")
        pauseJob = scope.launch {
            delay(PAUSE_DEBOUNCE_MS)
            netLog.i(TAG, "onPlaybackPaused() — aucun morceau n'a suivi en ${PAUSE_DEBOUNCE_MS}ms : vraie pause")
            sendPauseToSpeakers()
        }
    }

    private suspend fun sendPauseToSpeakers() {
        pauseSent = true; lastOwnPauseAt = System.currentTimeMillis()
        getCoordinators().forEach { s ->
            runCatching { upnpController.pause(s.ipAddress, s.port) }
                .onFailure { netLog.e(TAG, "Pause ${s.name} a échoué", it) }
        }
    }

    fun onPlaybackStopped() {
        if (!isCasting || lineInCoordinator != null) return
        val natural = System.currentTimeMillis() - naturalEndAtMs < NATURAL_END_WINDOW_MS
        netLog.i(TAG, "onPlaybackStopped() — fin naturelle de la file=$natural")
        watchJob?.cancel() // la surveillance ne doit pas relancer ce qu'on vient d'arrêter volontairement
        pauseJob?.cancel()
        scope.launch {
            val coords = getCoordinators()
            // v12 : fin de file naturelle → on laisse Sonos finir SON morceau (le téléphone finit ≈ 2 s avant lui) avant le Stop
            if (natural) coords.forEach { waitForSonosTail(it, "fin de file") }
            stopRemoteSpeakers(coords)
            pauseSent = true
        }
    }

    // ── Diffusion ─────────────────────────────────────────────────────

    /**
     * Lance (ou relance) la diffusion de [song] vers [targets].
     *  - [allowFast] : autorise la BASCULE RAPIDE (l'enceinte joue déjà notre flux) ; sinon prise de contrôle complète.
     *  - [naturalEnd] : le changement vient de la fin naturelle du morceau précédent → on attend la fin RÉELLE de
     *    celui-ci côté Sonos (le téléphone a ≈ 2 s d'avance) au lieu de la couper.
     */
    private fun startCastTo(targets: List<Speaker>, song: Song, file: File, naturalEnd: Boolean = false, allowFast: Boolean = true) {
        castJob?.cancel()
        watchJob?.cancel() // sera relancée à la fin d'un cast réussi
        eqJob?.cancel() // un re-rendu EQ en cours serait obsolète : on repart de zéro pour ce morceau
        pauseJob?.cancel()
        if (prefetchSongId != song.id) prefetchJob?.cancel() // ne pas bloquer le rendu courant derrière un préchargement d'un autre morceau
        preloaded = null; awaitingGaplessId = -1L
        val gen = switchGen.incrementAndGet()
        switching = true
        castJob = scope.launch {
            try {
                runCast(targets, song, file, naturalEnd, allowFast)
            } finally {
                // Un cast plus récent a pu démarrer entre-temps (switchGen différent) : lui seul remet « switching » à false
                if (switchGen.get() == gen) switching = false
            }
        }
    }

    private suspend fun runCast(targets: List<Speaker>, song: Song, file: File, naturalEnd: Boolean, allowFast: Boolean) {
        dissolveJob?.join()   // v12 : le groupe doit être dissous AVANT la prise de contrôle de l'enceinte choisie
        val fast = allowFast && takenOver && targets.isNotEmpty() && targets.all { it.id in takenOverIds }
        netLog.banner("startCastTo() — '${song.title}' vers ${targets.map { it.name }} (${if (fast) "BASCULE RAPIDE" else "prise de contrôle complète"}, fin naturelle=$naturalEnd)")

        if (targets.isEmpty()) {
            netLog.e(TAG, "Abandon : liste de cibles vide (resolveCoordinator a tout filtré ?)")
            _castStatus.value = CastStatus.Error(UiText.res(R.string.cast_err_no_target))
            applyLocalMute(false)
            return
        }

        expectedSongId = song.id
        if (!fast) {
            _castStatus.value = CastStatus.Connecting(targets.map { it.name })
            takenOver = false; takenOverIds.clear()
        }

        // v9 : compteur de relances remis à zéro à chaque nouveau morceau
        if (castSongId != song.id) { castSongId = song.id; resumeCount = 0 }
        acquireWifiLock()
        castVolumeController.activate()

        val localIp = getLocalIpAddress(targets.firstOrNull()?.ipAddress)
        netLog.i(TAG, "IP locale résolue pour le serveur de streaming : ${localIp ?: "❌ INTROUVABLE"}")
        if (localIp == null) {
            netLog.e(TAG, "Abandon : impossible de déterminer l'IP Wi-Fi du téléphone " +
                    "(WifiManager ET NetworkInterface ont échoué)")
            _castStatus.value = CastStatus.Error(UiText.res(R.string.cast_err_no_phone_ip))
            applyLocalMute(false)
            return
        }

        // v8 : rendu EQ (ou fichier original si EQ neutre / rendu impossible)
        val eq = equalizerManager.settings.value
        val streamFile = resolveStreamFile(song, file, eq)
        servedSignature = if (streamFile == file) "flat" else eq.signature
        netLog.i(TAG, "Fichier servi : ${streamFile.name} (signatureEQ=$servedSignature, original=${streamFile == file})")

        // Démarrer le serveur HTTP
        localHttpServer.setCurrentFile(streamFile)
        val serverWasUp = localHttpServer.isAlive
        localHttpServer.startServer()
        if (!serverWasUp) delay(200)

        val (streamUrl, _) = newStream(localIp, song, servedSignature, streamFile)
        netLog.i(TAG, "URL de streaming exposée aux enceintes : $streamUrl")
        netLog.i(TAG, "Fichier source : ${file.absolutePath} " +
                "(existe=${file.exists()}, taille=${file.length()} octets) — fichier servi : ${streamFile.absolutePath} (${streamFile.length()} octets)")
        netLog.i(TAG, "Cibles à contacter : ${targets.map { "${it.name}@${it.ipAddress}:${it.port}" }}")

        // FIX 2 : muter le téléphone AVANT de lancer le cast (dédoublonné en v12)
        applyLocalMute(true)

        if (fast) {
            val ok = try {
                fastSwitch(targets, streamUrl, song, streamFile, naturalEnd)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                netLog.e(TAG, "[v12] Bascule rapide ÉCHOUÉE : ${UPnPController.describeError(e)}", e)
                false
            }
            if (ok) { startWatchdog(targets, song); return }
            netLog.w(TAG, "[v12] Bascule rapide impossible → prise de contrôle complète")
            _castStatus.value = CastStatus.Connecting(targets.map { it.name })
            takenOver = false; takenOverIds.clear()
        }

        // Envoyer vers chaque coordinator
        var anySuccess = false
        var lastFailure: String? = null
        targets.forEach { speaker ->
            try {
                if (castToOneSpeaker(speaker, streamUrl, song, streamFile)) anySuccess = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // cast remplacé par un plus récent (changement de morceau) : normal
            } catch (e: Exception) {
                // v9 : l'exception n'est PLUS avalée — elle devient une erreur visible dans l'UI.
                lastFailure = UPnPController.describeError(e)
                netLog.e(TAG, "✗✗✗ Cast vers '${speaker.name}' (${speaker.ipAddress}:${speaker.port}) " +
                        "a ÉCHOUÉ : $lastFailure — détail complet ci-dessous :", e)
                if (_castStatus.value !is CastStatus.Casting) {
                    _castStatus.value = CastStatus.Error(UiText.res(R.string.cast_err_speaker_failed, speaker.name, UPnPController.describeErrorUi(e)))
                    applyLocalMute(false)
                }
            }
        }
        if (anySuccess) startWatchdog(targets, song)
        else netLog.w(TAG, "Aucune cible n'a démarré la lecture — surveillance non lancée (dernière erreur : ${lastFailure ?: "voir logs ci-dessus"})")
    }

    /**
     * v12 — Nouvelle URL de flux : enregistre [file] dans le serveur sous un jeton unique `v` (force aussi l'enceinte à
     * recharger la ressource, y compris après un re-rendu EQ) et retourne (URL, jeton).
     */
    private fun newStream(localIp: String, song: Song, signature: String, file: File): Pair<String, String> {
        val token = "${song.id}-${signature.hashCode().toUInt().toString(16)}-${System.currentTimeMillis()}"
        localHttpServer.registerStream(token, file)
        return (localHttpServer.streamUrl(localIp) + "?v=$token") to token
    }

    /** Identifiant de morceau contenu dans l'URL de flux (« …/stream?v=<songId>-<sig>-<ts> »), ou -1. */
    private fun parseSongId(uri: String): Long =
        Regex("[?&]v=(\\d+)-").find(uri)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L

    /** Fichier à servir : WAV égalisé si EQ actif, sinon (ou en cas d'échec du rendu) le fichier original. */
    private suspend fun resolveStreamFile(song: Song, file: File, eq: EqSettings): File {
        if (eq.isNeutral) {
            netLog.i(TAG, "EQ neutre (${eq.describe()}) → diffusion du fichier original")
            return file
        }
        netLog.i(TAG, "EQ actif (${eq.describe()}) → rendu de '${song.title}' avant diffusion…")
        val t0 = System.currentTimeMillis()
        val rendered = eqRenderer.getOrRender(song.id, song.title, file, eq)
        netLog.i(TAG, "Rendu EQ terminé en ${System.currentTimeMillis() - t0}ms → " +
                (rendered?.let { "WAV égalisé ${it.name}" } ?: "ÉCHEC, repli sur le fichier original SANS EQ"))
        return rendered ?: file
    }

    // ── v12 : bascule rapide ──────────────────────────────────────────

    /**
     * Attend que Sonos arrive à la fin de son morceau (au plus [TAIL_WAIT_MAX_MS]) : le téléphone finit ≈ 2 s avant
     * l'enceinte ; basculer tout de suite couperait la fin du morceau. Retourne dès que Sonos n'est plus en lecture,
     * que la durée est inconnue, ou qu'il reste moins de [TAIL_SWITCH_LEAD_MS] (le temps du SetAVTransportURI).
     */
    private suspend fun waitForSonosTail(sp: Speaker, why: String) {
        val t0 = System.currentTimeMillis()
        var lastRemaining = -1L
        while (System.currentTimeMillis() - t0 < TAIL_WAIT_MAX_MS) {
            val ti = upnpController.getTransportInfo(sp.ipAddress, sp.port, verbose = false)
            val pi = upnpController.getPositionInfo(sp.ipAddress, sp.port, verbose = false)
            val dur = lastSonosDur   // durée du morceau d'après le téléphone : Sonos renvoie TrackDuration=0:00:00 pour nos flux (log du 26/10)
            if (ti?.state != "PLAYING" || pi == null || dur <= 0L) break
            val remaining = dur - pi.relTimeMs
            lastRemaining = remaining
            if (remaining > TAIL_WAIT_MAX_MS) break
            if (remaining <= TAIL_SWITCH_LEAD_MS) break
            delay((remaining - TAIL_SWITCH_LEAD_MS).coerceIn(150L, 800L))
        }
        netLog.i(TAG, "[v12] Attente de la fin du morceau côté '${sp.name}' ($why) : ${System.currentTimeMillis() - t0}ms (reste ${lastRemaining}ms au dernier contrôle)")
    }

    /**
     * Bascule rapide : l'enceinte joue déjà notre flux (instantané, sortie de groupe et PlayMode déjà faits) → on envoie
     * directement la nouvelle ressource puis Play. Le téléphone, lui, est replacé sur la position de Sonos.
     * @return true si Sonos joue le nouveau morceau.
     */
    private suspend fun fastSwitch(targets: List<Speaker>, streamUrl: String, song: Song, streamFile: File, naturalEnd: Boolean): Boolean {
        val tStart = System.currentTimeMillis()
        var sonosPos = 0L
        for (sp in targets) {
            val ip = sp.ipAddress; val port = sp.port
            if (naturalEnd) waitForSonosTail(sp, "fin naturelle, pas de morceau préchargé")
            val tSwitch = System.currentTimeMillis()
            setSource(sp, streamUrl, song, streamFile)
            var played = false
            for (attempt in 1..6) {
                try {
                    upnpController.play(ip, port); played = true; break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    netLog.w(TAG, "[v12] '${sp.name}' Play (bascule rapide) tentative $attempt/6 échouée : ${UPnPController.describeError(e)}")
                    delay(250L)
                }
            }
            if (!played) return false
            var ok = false
            for (i in 1..32) {            // ≈ 8 s maximum
                delay(250)
                val ti = upnpController.getTransportInfo(ip, port, verbose = false)
                val pi = upnpController.getPositionInfo(ip, port, verbose = false)
                val onId = parseSongId(pi?.trackUri.orEmpty())
                if (ti?.state == "PLAYING" && onId == song.id) { ok = true; sonosPos = pi?.relTimeMs ?: 0L; break }
                if (i % 8 == 0) netLog.d(TAG, "[v12] Bascule rapide : attente de la lecture sur '${sp.name}' ($i/32) état=${ti?.state} morceau=$onId")
            }
            if (!ok) { netLog.w(TAG, "[v12] '${sp.name}' ne joue pas '${song.title}' après 8 s de bascule rapide"); return false }
            netLog.i(TAG, "[v12] ⚡ '${sp.name}' joue '${song.title}' — bascule rapide en ${System.currentTimeMillis() - tSwitch}ms (attente de fin comprise : ${System.currentTimeMillis() - tStart}ms)")
            if (!(playingProvider?.invoke() ?: true)) runCatching { upnpController.pause(ip, port) }
        }
        val phonePos = positionProvider?.invoke() ?: 0L
        markTakeoverDone(targets.map { it.id }, song, sonosPos)
        if (kotlin.math.abs(phonePos - sonosPos) > RESYNC_TOL_MS) {
            netLog.i(TAG, "[v12] Le téléphone (${phonePos}ms) n'est pas calé sur Sonos (${sonosPos}ms) → le téléphone suit Sonos")
            localControl?.seekLocal(sonosPos + 400L, hard = false)
        }
        val names = targets.map { it.name }
        _castStatus.value = CastStatus.Casting(speakerNames = names, streamUrl = streamUrl, songTitle = song.title)
        return true
    }

    /** Enregistre qu'une prise de contrôle (complète ou rapide) vient de réussir. */
    private fun markTakeoverDone(speakerIds: List<String>, song: Song, sonosPos: Long) {
        takenOverIds.addAll(speakerIds); takenOver = true
        sonosSongId = song.id; lastSonosSongId = song.id; expectedSongId = song.id
        lastSonosPos = sonosPos; lastSonosPosAt = System.currentTimeMillis(); lastSonosDur = song.durationMs
        lastSwitchDoneAt = System.currentTimeMillis()
        ignoreForeignUntil = System.currentTimeMillis() + 6_000L   // pas de fausse alerte « source étrangère » pendant que Sonos se stabilise
        pauseSent = false
    }

    // ── v12 : préchargement du morceau suivant ────────────────────────

    /**
     * Appelé par FostivaMediaService après le démarrage d'un morceau avec le morceau SUIVANT de la file :
     *  1. pré-rend l'EQ si actif (v8) ;
     *  2. attend que Sonos joue bien le morceau courant, puis lui ANNONCE le suivant (SetNextAVTransportURI) ;
     *  3. relit NextURI pour vérifier que l'enceinte l'a retenu (sinon : refus loggué, repli sur la bascule rapide).
     * Si Sonos refuse deux fois, ou accepte sans enchaîner (constaté à la fin d'un morceau), le préchargement est
     * désactivé pour la session et le repli « bascule rapide » prend le relais.
     */
    fun prefetchNext(song: Song) {
        if (!isCasting || lineInCoordinator != null) return
        lastPrefetchSong = song
        val eq = equalizerManager.settings.value
        prefetchJob?.cancel()
        prefetchSongId = song.id
        prefetchJob = scope.launch {
            netLog.i(TAG, "Préchargement du morceau suivant '${song.title}' (songId=${song.id}, EQ ${if (eq.isNeutral) "neutre" else "actif"})")
            val f = resolveFile(song) ?: return@launch
            val streamFile = if (eq.isNeutral) f else (eqRenderer.getOrRender(song.id, song.title, f, eq) ?: f)
            if (nextUriBroken) { netLog.d(TAG, "[v12] SetNextAVTransportURI désactivé pour la session : fichier prêt, pas d'annonce à l'enceinte"); return@launch }

            // Sonos doit d'abord jouer le morceau courant (SetAVTransportURI efface le « suivant »)
            var ready = false
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 25_000L) {
                if (!isCasting || lineInCoordinator != null) return@launch
                if (takenOver && !switching && sonosSongId == expectedSongId && expectedSongId != song.id) { ready = true; break }
                delay(300)
            }
            if (!ready) { netLog.w(TAG, "[v12] Préchargement de '${song.title}' abandonné : Sonos ne joue pas encore le morceau courant (25 s)"); return@launch }

            val coord = getCoordinators().firstOrNull() ?: return@launch
            val localIp = getLocalIpAddress(coord.ipAddress) ?: run { netLog.w(TAG, "[v12] Préchargement : IP locale introuvable"); return@launch }
            val sig = if (streamFile == f) "flat" else eq.signature
            val (url, token) = newStream(localIp, song, sig, streamFile)
            val didl = UPnPController.buildDidl(song.title, song.artist, localHttpServer.mimeFor(streamFile), url)
            try {
                upnpController.setNextAvTransportUri(coord.ipAddress, coord.port, url, didl)
                val relu = upnpController.getMediaInfo(coord.ipAddress, coord.port, verbose = false)?.nextUri.orEmpty()
                if (relu.contains(token)) {
                    preloaded = Preloaded(song.id, token, url, song.durationMs)
                    nextUriRejections = 0
                    netLog.i(TAG, "[v12] ✓ Morceau suivant PRÉCHARGÉ sur '${coord.name}' : '${song.title}' (NextURI relu = notre URL). Enchaînement automatique attendu.")
                } else {
                    preloaded = null
                    nextUriRejections++
                    netLog.w(TAG, "[v12] SetNextAVTransportURI accepté mais NextURI relu='${relu.ifBlank { "(vide)" }}' ≠ attendu ($token) — l'enceinte ne retient pas le morceau suivant ($nextUriRejections/$MAX_NEXT_REJECTIONS)")
                    if (nextUriRejections >= MAX_NEXT_REJECTIONS) disableNextUri("NextURI jamais retenu par l'enceinte")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: UPnPController.SoapException) {
                preloaded = null
                nextUriRejections++
                netLog.w(TAG, "[v12] SetNextAVTransportURI REFUSÉ par '${coord.name}' : ${UPnPController.describeError(e)} ($nextUriRejections/$MAX_NEXT_REJECTIONS)")
                if (nextUriRejections >= MAX_NEXT_REJECTIONS) disableNextUri("action refusée par l'enceinte")
            } catch (e: Exception) {
                netLog.w(TAG, "[v12] Préchargement de '${song.title}' : ${UPnPController.describeError(e)}")
            }
        }
    }

    private fun disableNextUri(why: String) {
        nextUriBroken = true; preloaded = null
        netLog.w(TAG, "[v12] ⚠ Enchaînement automatique DÉSACTIVÉ pour cette session ($why). Repli : attente de la fin réelle du morceau côté Sonos puis bascule rapide (silence ≈ 1 s).")
    }

    /** v8 — Changement d'EQ pendant une diffusion : re-rendu du morceau courant + resynchronisation de l'enceinte. */
    private fun onEqChanged(s: EqSettings) {
        if (!isCasting || lineInCoordinator != null) {
            netLog.d(TAG, "onEqChanged(${s.describe()}) ignoré — pas de diffusion en cours (l'EQ local s'applique déjà via le pipeline ExoPlayer)")
            return
        }
        val song = currentSong; val file = currentFile
        if (song == null || file == null) {
            netLog.d(TAG, "onEqChanged ignoré — aucun morceau courant")
            return
        }
        val newSig = if (s.isNeutral) "flat" else s.signature
        if (newSig == servedSignature) {
            netLog.d(TAG, "onEqChanged : signature identique à celle servie ($newSig) → rien à refaire")
            return
        }
        netLog.banner("EQ modifié pendant la diffusion de '${song.title}' : $servedSignature → $newSig")
        eqJob?.cancel()
        eqJob = scope.launch {
            val streamFile = resolveStreamFile(song, file, s)
            if (!isCasting || currentSong?.id != song.id) {
                netLog.w(TAG, "re-rendu EQ terminé mais le contexte a changé (isCasting=$isCasting, morceau courant=${currentSong?.title}) → abandon")
                return@launch
            }
            val localIp = getLocalIpAddress(getCoordinators().firstOrNull()?.ipAddress) ?: run {
                netLog.e(TAG, "re-rendu EQ : IP locale introuvable → impossible de basculer le flux")
                return@launch
            }
            servedSignature = if (streamFile == file) "flat" else s.signature
            localHttpServer.setCurrentFile(streamFile)
            val (url, _) = newStream(localIp, song, servedSignature, streamFile)
            val pos = positionProvider?.invoke() ?: 0L
            val wasPlaying = playingProvider?.invoke() ?: true
            val t0 = System.currentTimeMillis()
            switching = true
            preloaded = null; awaitingGaplessId = -1L   // le morceau annoncé avait été rendu avec l'ancien EQ
            ignoreForeignUntil = System.currentTimeMillis() + 8_000L
            netLog.i(TAG, "Bascule du flux vers le fichier égalisé : url=$url position=${pos}ms wasPlaying=$wasPlaying")
            try {
                getCoordinators().forEach { sp ->
                    try {
                        setSource(sp, url, song, streamFile)   // v10 : repli DIDL (la variante sans métadonnées est refusée en 714)
                        delay(600)
                        upnpController.play(sp.ipAddress, sp.port)
                        if (pos > 1_500L) {
                            for (attempt in 1..3) {
                                delay(700)
                                val target = pos + (if (wasPlaying) System.currentTimeMillis() - t0 else 0L)
                                if (upnpController.seek(sp.ipAddress, sp.port, target)) {
                                    netLog.i(TAG, "'${sp.name}' resynchronisé à ${target}ms (tentative $attempt)")
                                    break
                                }
                                netLog.w(TAG, "'${sp.name}' Seek tentative $attempt/3 refusée")
                            }
                        }
                        if (!wasPlaying) upnpController.pause(sp.ipAddress, sp.port)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        netLog.e(TAG, "Bascule du flux EQ vers '${sp.name}' a échoué (l'enceinte continue avec l'ancien rendu)", e)
                    }
                }
            } finally {
                switching = false
            }
            // Le morceau suivant doit être re-préchargé avec le nouvel EQ
            lastPrefetchSong?.let { prefetchNext(it) }
        }
    }

    /**
     * v10 — Envoie la source à l'enceinte avec des stratégies de repli successives, chacune loggée :
     *  (a) http:// + métadonnées DIDL (titre/artiste) — la variante nue est refusée en 714 par ce firmware ;
     *  (b) http:// direct sans métadonnées ; (c) x-rincon-mp3radio:// (MP3 uniquement).
     * On ne bascule que sur un refus SOAP (pas sur un souci réseau). Lève la dernière erreur si tout échoue.
     */
    private suspend fun setSource(speaker: Speaker, streamUrl: String, song: Song, streamFile: File) {
        val ip = speaker.ipAddress; val port = speaker.port
        val mime = localHttpServer.mimeFor(streamFile)
        val attempts = buildList {
            add(SourceAttempt("http:// direct + métadonnées DIDL", streamUrl,
                UPnPController.buildDidl(song.title, song.artist, mime, streamUrl)))
            add(SourceAttempt("http:// direct, sans métadonnées", streamUrl, ""))
            if (mime == "audio/mpeg") {
                add(SourceAttempt("x-rincon-mp3radio://", streamUrl.replaceFirst("http://", "x-rincon-mp3radio://"), ""))
            }
        }
        var lastError: Exception? = null
        for ((i, att) in attempts.withIndex()) {
            netLog.i(TAG, "Stratégie ${i + 1}/${attempts.size} : ${att.label} → ${att.uri}")
            val t0 = System.currentTimeMillis()
            try {
                upnpController.setAvTransportUri(ip, port, att.uri, att.meta)
                netLog.i(TAG, "'${speaker.name}' SetAVTransportURI OK en ${System.currentTimeMillis() - t0}ms (stratégie « ${att.label} »)")
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: UPnPController.SoapException) {
                lastError = e
                netLog.w(TAG, "Stratégie « ${att.label} » REFUSÉE : ${UPnPController.describeError(e)}")
                delay(300)
            }
            // Autre exception (réseau) : propagée telle quelle — changer de format ne la résoudrait pas
        }
        throw lastError ?: IllegalStateException("SetAVTransportURI refusé (aucune stratégie)")
    }

    /** Une tentative de « source » à envoyer à l'enceinte (URI + métadonnées). */
    private data class SourceAttempt(val label: String, val uri: String, val meta: String)

    /**
     * v9 — Impose NOTRE flux à l'enceinte [speaker] : prise de contrôle COMPLÈTE (séquence en 7 étapes : instantané « avant »,
     * sortie de groupe, PlayMode, SetAVTransportURI avec repli, Play + vérification, resynchro, surveillance).
     * Les changements de morceau suivants passent par [fastSwitch] tant que l'enceinte joue notre flux.
     * @return true si l'enceinte lit (ou est en transition vers la lecture de) notre flux.
     * Les erreurs SOAP/réseau de SetAVTransportURI sont relancées à l'appelant (→ statut Error).
     */
    private suspend fun castToOneSpeaker(speaker: Speaker, streamUrl: String, song: Song, streamFile: File): Boolean {
        val ip = speaker.ipAddress; val port = speaker.port
        netLog.i(TAG, "→ Diffusion vers '${speaker.name}' @ $ip:$port")
        val tStart = System.currentTimeMillis()

        // 1. Instantané « avant » : que joue l'enceinte en ce moment ?
        val before = snapshotSpeaker(speaker, "AVANT prise de contrôle")
        val currentUri = before.first
        val slaved = currentUri?.startsWith("x-rincon:") == true

        // 2. Sortie de groupe
        val individual = activeSpeaker?.id == speaker.id
        if ((individual && speaker.isGrouped) || slaved) {
            netLog.w(TAG, "'${speaker.name}' doit jouer SEULE : individual=$individual isGrouped=${speaker.isGrouped} " +
                    "esclave=$slaved (CurrentURI='${currentUri ?: "?"}') → sortie du groupe")
            if (activeGroup != null && slaved) {
                netLog.w(TAG, "  ⚠ Mode GROUPE mais le coordinateur supposé est esclave d'un autre : la topologie " +
                        "mémorisée est périmée (rafraîchir la découverte). On le sort du groupe pour imposer le flux.")
            }
            if (upnpController.becomeStandaloneCoordinator(ip, port)) {
                if (individual) activeSpeaker = speaker.copy(isGrouped = false, isGroupMaster = true)
                delay(700) // laisse Sonos recomposer la topologie
                snapshotSpeaker(speaker, "APRÈS sortie du groupe")
            } else {
                netLog.e(TAG, "  ✗ Sortie du groupe refusée — on tente quand même SetAVTransportURI")
            }
        }

        // 3. Lecture normale (ni répétition ni aléatoire hérités)
        upnpController.setPlayMode(ip, port, "NORMAL")

        // 4. SetAVTransportURI — stratégies de repli, chacune loggée (voir setSource)
        val getsBefore = localHttpServer.getCount
        setSource(speaker, streamUrl, song, streamFile)

        // 5. Play + vérification active
        netLog.d(TAG, "Attente de 800ms avant Play (laisse le temps à Sonos de résoudre l'URL)")
        delay(800)
        var played = false
        var backoff = 500L
        for (attempt in 1..5) {
            try {
                val playStart = System.currentTimeMillis()
                upnpController.play(ip, port)
                played = true
                netLog.i(TAG, "✓ '${speaker.name}' Play OK (tentative $attempt/5, ${System.currentTimeMillis() - playStart}ms)")
                break
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                netLog.w(TAG, "'${speaker.name}' Play tentative $attempt/5 échouée : ${UPnPController.describeError(e)}")
                if (attempt < 5) { netLog.d(TAG, "  → nouvel essai dans ${backoff}ms"); delay(backoff); backoff = (backoff * 2).coerceAtMost(3_000) }
            }
        }
        if (!played) {
            netLog.e(TAG, "✗ '${speaker.name}' Play a échoué après 5 tentatives — abandon pour cette enceinte")
            failCast(UiText.res(R.string.cast_err_not_started, speaker.name))
            return false
        }

        var lastState = "?"
        var playing = false
        for (i in 1..12) {            // ≈ 8 s maximum
            delay(700)
            val ti = upnpController.getTransportInfo(ip, port)
            val pi = upnpController.getPositionInfo(ip, port)
            lastState = ti?.state ?: "?"
            netLog.i(TAG, "Vérification $i/12 : état=$lastState (status=${ti?.status ?: "?"}) piste='${pi?.trackUri ?: "?"}' " +
                    "pos=${pi?.relTimeMs ?: -1}ms — GET reçus par le téléphone depuis le début de ce cast : ${localHttpServer.getCount - getsBefore}")
            if (lastState == "PLAYING") { playing = true; break }
            if ((lastState == "PAUSED_PLAYBACK" || lastState == "STOPPED") && (i == 3 || i == 7)) {
                netLog.w(TAG, "  état=$lastState alors que Play a été accepté → nouveau Play")
                runCatching { upnpController.play(ip, port) }
            }
        }

        val gets = localHttpServer.getCount - getsBefore
        if (!playing && lastState != "TRANSITIONING") {
            val why = if (gets == 0)
                "L'enceinte n'a JAMAIS contacté le téléphone (aucun GET reçu) : pare-feu, isolation Wi-Fi/réseau invité, ou mauvaise IP annoncée (${streamUrl.substringAfter("://").substringBefore("/")})."
            else
                "L'enceinte a contacté le téléphone ($gets requête(s)) mais ne lit pas le flux (état=$lastState) : format ou en-têtes refusés ?"
            netLog.e(TAG, "✗ '${speaker.name}' ne lit PAS notre flux après 8 s — $why")
            val whyUi = if (gets == 0) UiText.res(R.string.cast_err_never_contacted, streamUrl.substringAfter("://").substringBefore("/"))
            else UiText.res(R.string.cast_err_contacted_not_playing, gets, lastState)
            failCast(UiText.res(R.string.cast_err_not_playing, speaker.name, lastState, whyUi))
            return false
        }
        if (!playing) netLog.w(TAG, "'${speaker.name}' toujours en TRANSITIONING après 8 s (gets=$gets) — on considère le cast actif, la surveillance contrôlera")
        else netLog.i(TAG, "✓ '${speaker.name}' JOUE notre flux (GET reçus : $gets)")

        // 6. Resynchro de position (bascule en cours de morceau)
        val wasPlaying = playingProvider?.invoke() ?: true
        val phonePos   = positionProvider?.invoke() ?: 0L
        if (phonePos > 2_000L) {
            for (attempt in 1..3) {
                val target = phonePos + (if (wasPlaying) System.currentTimeMillis() - tStart else 0L)
                if (upnpController.seek(ip, port, target)) {
                    netLog.i(TAG, "'${speaker.name}' resynchronisé à ${target}ms (tentative $attempt)")
                    break
                }
                netLog.w(TAG, "'${speaker.name}' Seek tentative $attempt/3 refusée")
                delay(700)
            }
        }
        if (!wasPlaying) upnpController.pause(ip, port)
        // v12 : position Sonos réelle = horloge de référence de la surveillance
        val relAfter = upnpController.getPositionInfo(ip, port, verbose = false)?.relTimeMs

        val prev  = _castStatus.value
        val names = ((if (prev is CastStatus.Casting) prev.speakerNames else emptyList()) + speaker.name).distinct()
        _castStatus.value = CastStatus.Casting(speakerNames = names, streamUrl = streamUrl, songTitle = currentSong?.title ?: "")
        markTakeoverDone(listOf(speaker.id), song, relAfter ?: 0L)
        netLog.i(TAG, "'${speaker.name}' → castStatus = Casting (durée totale de prise de contrôle ${System.currentTimeMillis() - tStart}ms)")
        snapshotSpeaker(speaker, "APRÈS prise de contrôle")
        return true
    }

    /** Statut Error + son rendu au téléphone (sauf si une autre enceinte joue déjà). */
    private fun failCast(message: UiText) {
        if (_castStatus.value !is CastStatus.Casting) {
            _castStatus.value = CastStatus.Error(message)
            applyLocalMute(false)
        }
    }

    /**
     * Interroge l'enceinte et logge ce qu'elle joue (transport, ressource chargée, piste, mute).
     * @return (CurrentURI ou null, état de transport ou null)
     */
    private suspend fun snapshotSpeaker(speaker: Speaker, label: String): Pair<String?, String?> {
        val ip = speaker.ipAddress; val port = speaker.port
        val ti = upnpController.getTransportInfo(ip, port, verbose = false)
        val mi = upnpController.getMediaInfo(ip, port, verbose = false)
        val pi = upnpController.getPositionInfo(ip, port, verbose = false)
        val mute = upnpController.getMute(ip, port)
        netLog.i(TAG, "📋 État de '${speaker.name}' [$label] : transport=${ti?.state ?: "?"} (status=${ti?.status ?: "?"}) " +
                "| CurrentURI='${mi?.currentUri ?: "?"}' | piste='${pi?.trackUri ?: "?"}' pos=${pi?.relTimeMs ?: -1}ms/${pi?.durationMs ?: -1}ms " +
                "| muette=${mute ?: "?"}")
        if (mute == true) netLog.w(TAG, "  ⚠ '${speaker.name}' est MUETTE côté Sonos : même en lecture, aucun son ne sortira.")
        return (mi?.currentUri) to (ti?.state)
    }


    // ── Surveillance de la source (v12 : Sonos = horloge de référence) ─────────

    /** Intervalle de contrôle : serré (1 s) à l'approche de la fin du morceau côté Sonos, sinon 4 s. */
    private fun normalWatchInterval(): Long {
        val dur = lastSonosDur
        if (dur <= 0L || lastSonosPosAt == 0L) return WATCH_INTERVAL_MS
        val est = lastSonosPos + (System.currentTimeMillis() - lastSonosPosAt)
        return if (dur - est < 12_000L) WATCH_NEAR_END_MS else WATCH_INTERVAL_MS
    }

    /**
     * Surveille l'enceinte pendant la diffusion. Principes v12 :
     *  - Sonos est l'HORLOGE : le téléphone le suit (Seek local silencieux, réparation du lecteur figé). Sonos n'est
     *    JAMAIS ramené en arrière automatiquement (c'était la cause des morceaux « qui tournent en rond »).
     *  - Un tiers prend la main (autre source, autre groupe, arrêt) → [handOverToPhone], sans se battre.
     *  - Une pause faite depuis l'app Sonos est répercutée sur le téléphone.
     *  - Sonos a fini/enchaîné un morceau → le téléphone avance à son tour (ou, si Sonos n'a pas enchaîné, bascule rapide).
     * NB : Sonos renvoie TrackDuration=0:00:00 pour nos flux ; la durée vient donc du morceau (téléphone).
     */
    private fun startWatchdog(targets: List<Speaker>, song: Song) {
        watchJob?.cancel()
        watchJob = scope.launch {
            netLog.i(TAG, "👁 Surveillance v12 démarrée pour ${targets.map { it.name }} — morceau '${song.title}' " +
                    "(contrôle toutes les ${WATCH_INTERVAL_MS / 1000}s, ${WATCH_NEAR_END_MS / 1000}s près de la fin d'un morceau, immédiat au changement premier plan/arrière-plan)")
            val ourMarker = ":${LocalHttpServer.PORT}${LocalHttpServer.STREAM_PATH}"
            val misses = HashMap<String, Int>()
            var trackedSong = expectedSongId
            var prevPhonePos = positionProvider?.invoke() ?: 0L
            var prevTickAt = System.currentTimeMillis()
            var slowTicks = 0; var driftTicks = 0; var healAttempts = 0; var foreignTicks = 0
            var ignorePhoneUntil = 0L; var lastAdvanceReqAt = 0L; var errorResends = 0
            var healLoggedGiveUp = false
            var interval = WATCH_INTERVAL_MS

            while (isActive && isCasting && lineInCoordinator == null) {
                withTimeoutOrNull(interval) { watchWake.receive() }
                if (!isActive || !isCasting || lineInCoordinator != null) break
                if (switching) { interval = 500L; continue }
                interval = normalWatchInterval()

                val now = System.currentTimeMillis()
                val providerPlaying = playingProvider?.invoke() ?: true
                val phonePos = positionProvider?.invoke() ?: 0L

                // ── Horloge du téléphone : avance-t-il ? (la fenêtre est remise à zéro à chaque saut volontaire de position)
                if (trackedSong != expectedSongId || lastUserSeekAt >= prevTickAt) {
                    trackedSong = expectedSongId; prevPhonePos = phonePos; prevTickAt = now
                    slowTicks = 0; driftTicks = 0; healAttempts = 0; healLoggedGiveUp = false
                }
                val dt = now - prevTickAt
                if (dt >= 2_500L) {
                    val dPhone = phonePos - prevPhonePos
                    val slow = providerPlaying && now > ignorePhoneUntil && dPhone < dt * 0.3
                    slowTicks = if (slow) slowTicks + 1 else 0
                    if (providerPlaying && dPhone >= dt * 0.7) { healAttempts = 0; healLoggedGiveUp = false }
                    prevPhonePos = phonePos; prevTickAt = now
                }
                val phoneFrozen = slowTicks >= FREEZE_TICKS

                for (sp in targets) {
                    val ti = upnpController.getTransportInfo(sp.ipAddress, sp.port, verbose = false)
                    val pi = upnpController.getPositionInfo(sp.ipAddress, sp.port, verbose = false)
                    val polledAt = System.currentTimeMillis()
                    if (ti == null || pi == null) {
                        val n = (misses[sp.id] ?: 0) + 1; misses[sp.id] = n
                        netLog.w(TAG, "👁 '${sp.name}' injoignable ($n/3)")
                        if (n >= 3) {
                            handOverToPhone("enceinte '${sp.name}' injoignable 3 fois de suite",
                                UiText.res(R.string.cast_err_speaker_unreachable, sp.name))
                            return@launch
                        }
                        interval = 1_500L
                        continue
                    }
                    misses[sp.id] = 0
                    val state = ti.state
                    val ours = pi.trackUri.contains(ourMarker)
                    val onId = if (ours) parseSongId(pi.trackUri) else -1L
                    val expected = expectedSongId
                    netLog.d(TAG, "👁 '${sp.name}' état=$state ${if (ours) "NOTRE flux (morceau $onId, attendu $expected)" else "piste='${pi.trackUri}'"} " +
                            "pos=${pi.relTimeMs}ms | téléphone : playing=$providerPlaying pos=${phonePos}ms lent=$slowTicks figé=$phoneFrozen" +
                            (if (awaitingGaplessId >= 0) " | enchaînement attendu vers $awaitingGaplessId" else ""))

                    // ═══ 1. SOURCE ÉTRANGÈRE : un tiers a pris l'enceinte ═══
                    if (!ours) {
                        if (state == "TRANSITIONING" || now < ignoreForeignUntil) { foreignTicks = 0; continue }
                        foreignTicks++
                        if (foreignTicks < 2) {
                            netLog.w(TAG, "👁 [v12] '${sp.name}' ne joue plus notre flux (piste='${pi.trackUri}', état=$state) — nouveau contrôle dans ${FOREIGN_RECHECK_MS}ms avant de conclure")
                            interval = FOREIGN_RECHECK_MS
                            continue
                        }
                        val what = describeForeignSource(pi.trackUri)
                        handOverToPhone("source de '${sp.name}' prise par un tiers : $what (piste='${pi.trackUri}', état=$state)",
                            UiText.res(R.string.cast_err_speaker_taken, sp.name, describeForeignSourceUi(pi.trackUri)))
                        return@launch
                    }
                    foreignTicks = 0
                    if (onId >= 0) sonosSongId = onId

                    when (state) {
                        // ═══ 2. SONOS JOUE ═══
                        "PLAYING" -> {
                            lastSonosPos = pi.relTimeMs; lastSonosPosAt = polledAt; lastSonosSongId = onId
                            if (mirroredPause) {
                                mirroredPause = false
                                netLog.i(TAG, "👁 [v12] '${sp.name}' a été relancée depuis l'app Sonos → le téléphone reprend aussi")
                                localControl?.playLocal()
                            }
                            when {
                                // 2a. Sonos joue le morceau du téléphone : cas normal
                                onId == expected || onId < 0 -> {
                                    if (awaitingGaplessId == expected) {
                                        nextUriVerified = true; awaitingGaplessId = -1L
                                        netLog.i(TAG, "👁 [v12] ✓ ENCHAÎNEMENT SANS SILENCE CONFIRMÉ : Sonos joue '${currentSong?.title}' sans commande de notre part (pos=${pi.relTimeMs}ms)")
                                    }
                                    if (preloaded?.songId == onId) preloaded = null
                                    syncPhoneToSonos(pi.relTimeMs, phonePos, providerPlaying, phoneFrozen) { t ->
                                        // callbacks de réparation : réinitialisent la fenêtre de mesure du téléphone
                                        prevPhonePos = t; prevTickAt = System.currentTimeMillis(); slowTicks = 0
                                        ignorePhoneUntil = System.currentTimeMillis() + 2_500L
                                    }.let { r ->
                                        healAttempts += r.healAttemptsDelta
                                        if (r.healAttemptsDelta > 0) healLoggedGiveUp = false
                                        if (r.drift) driftTicks++ else driftTicks = 0
                                        if (r.driftFixed) driftTicks = 0
                                        if (r.gaveUp && !healLoggedGiveUp) {
                                            healLoggedGiveUp = true
                                            netLog.w(TAG, "👁 [v12] Lecteur local TOUJOURS figé après $healAttempts réparations : Sonos reste l'horloge, " +
                                                    "le téléphone avancera quand Sonos aura fini le morceau")
                                        }
                                    }
                                }
                                // 2b. Sonos a enchaîné SEUL sur le morceau préchargé alors que le téléphone est encore sur le précédent
                                onId == preloaded?.songId -> {
                                    nextUriVerified = true
                                    lastSonosDur = preloaded?.durationMs ?: lastSonosDur
                                    netLog.i(TAG, "👁 [v12] ✓ Sonos a ENCHAÎNÉ SEUL sur le morceau $onId (préchargé) alors que le téléphone est sur $expected → le téléphone avance")
                                    preloaded = null
                                    if (now - lastAdvanceReqAt > 3_000L) { lastAdvanceReqAt = now; localControl?.advanceLocal(onId) }
                                }
                                // 2c. Le téléphone a déjà changé de morceau, Sonos termine le précédent : enchaînement attendu
                                awaitingGaplessId == expected -> {
                                    val remaining = (lastSonosDur - pi.relTimeMs).coerceAtLeast(0L)
                                    if (now - gaplessWaitSince > remaining + GAPLESS_GRACE_MS) {
                                        netLog.w(TAG, "👁 [v12] Sonos n'a PAS enchaîné seul ${(now - gaplessWaitSince) / 1000}s après la fin prévue du morceau → préchargement désactivé, bascule rapide")
                                        disableNextUri("Sonos accepte NextURI mais n'enchaîne pas")
                                        awaitingGaplessId = -1L
                                        val s = currentSong; val f = currentFile
                                        if (s != null && f != null) { startCastTo(targets, s, f); return@launch }
                                    } else interval = WATCH_NEAR_END_MS
                                }
                                // 2d. Sonos joue un autre de NOS morceaux, sans raison connue (bascule ratée, NextURI périmé…)
                                else -> {
                                    if (now - lastSwitchDoneAt > 6_000L) {
                                        netLog.w(TAG, "👁 [v12] Sonos joue le morceau $onId alors que le téléphone est sur $expected (rien d'attendu) → l'enceinte est remise sur le morceau du téléphone")
                                        val s = currentSong; val f = currentFile
                                        if (s != null && f != null) { startCastTo(targets, s, f); return@launch }
                                    }
                                }
                            }
                        }

                        // ═══ 3. SONOS EN PAUSE ═══
                        "PAUSED_PLAYBACK" -> {
                            val ownPause = pauseSent || now - lastOwnPauseAt < 6_000L || pauseJob?.isActive == true
                            if (providerPlaying && !ownPause && !mirroredPause) {
                                mirroredPause = true
                                netLog.i(TAG, "👁 [v12] '${sp.name}' a été mise en PAUSE depuis l'app Sonos (pas par nous) → le téléphone se met aussi en pause, sans se battre")
                                localControl?.pauseLocal()
                            }
                        }

                        // ═══ 4. SONOS ARRÊTÉ ═══
                        "STOPPED" -> {
                            val finishedId = lastSonosSongId
                            val sinceStart = now - lastSwitchDoneAt
                            val estPos = lastSonosPos + (now - lastSonosPosAt)
                            val naturalFinish = lastSonosDur > 0L && lastSonosPosAt > 0L &&
                                    lastSonosPos >= lastSonosDur - NATURAL_END_MARGIN_MS
                            if (naturalFinish) {
                                netLog.i(TAG, "👁 [v12] '${sp.name}' a FINI le morceau $finishedId (dernière position ${lastSonosPos}ms / ${lastSonosDur}ms) ; téléphone sur $expected à ${phonePos}ms")
                                if (awaitingGaplessId == expected && expected != finishedId) {
                                    disableNextUri("Sonos s'est arrêté à la fin du morceau sans enchaîner sur le suivant annoncé")
                                    awaitingGaplessId = -1L
                                }
                                val s = currentSong; val f = currentFile
                                if (expected == finishedId) {
                                    // Le téléphone n'a pas encore fini (lent/figé) : c'est à lui d'avancer
                                    netLog.i(TAG, "👁 [v12] Le téléphone est resté sur le morceau terminé → il avance au suivant")
                                    lastSonosPosAt = 0L
                                    if (now - lastAdvanceReqAt > 3_000L) { lastAdvanceReqAt = now; localControl?.advanceLocal(-1L) }
                                } else if (s != null && f != null) {
                                    netLog.i(TAG, "👁 [v12] Le téléphone est déjà sur '${s.title}' → bascule rapide de l'enceinte")
                                    startCastTo(targets, s, f); return@launch
                                }
                            } else if (ti.status != "OK" && errorResends < 1 && sinceStart > 4_000L) {
                                errorResends++
                                netLog.w(TAG, "👁 [v12] '${sp.name}' arrêtée sur ERREUR (status=${ti.status}) à ≈ ${estPos}ms → un seul ré-envoi")
                                val s = currentSong; val f = currentFile
                                if (s != null && f != null) { startCastTo(targets, s, f, allowFast = true); return@launch }
                            } else if (sinceStart > 4_000L) {
                                handOverToPhone("'${sp.name}' arrêtée avant la fin du morceau (position ≈ ${estPos}ms sur ${lastSonosDur}ms) — arrêt par un tiers",
                                    UiText.res(R.string.cast_err_speaker_stopped, sp.name))
                                return@launch
                            }
                        }
                        else -> { /* TRANSITIONING, NO_MEDIA_PRESENT… : on attend le prochain contrôle */ }
                    }
                }
            }
            netLog.d(TAG, "👁 Surveillance terminée (isCasting=$isCasting)")
        }
    }

    private data class SyncResult(val healAttemptsDelta: Int, val drift: Boolean, val driftFixed: Boolean, val gaveUp: Boolean)

    /**
     * Le téléphone SUIT Sonos : lecteur figé → réparation (Seek local, puis redémarrage de la sortie audio) ;
     * écart durable > [RESYNC_TOL_MS] → Seek local silencieux. Un Seek de l'utilisateur est respecté (8 s sans correction).
     * [onSeek] reçoit la position visée pour réinitialiser la mesure de vitesse du téléphone.
     */
    private fun syncPhoneToSonos(sonosPos: Long, phonePos: Long, phonePlaying: Boolean, frozen: Boolean, onSeek: (Long) -> Unit): SyncResult {
        val lc = localControl ?: return SyncResult(0, false, false, false)
        val target = sonosPos + 400L
        if (frozen && phonePlaying) {
            val attempt = healAttemptCounter.incrementAndGet()
            if (attempt > MAX_HEAL) return SyncResult(0, false, false, true)
            val hard = attempt >= 2
            netLog.w(TAG, "👁 [v12] LECTEUR LOCAL FIGÉ (téléphone ${phonePos}ms, Sonos ${sonosPos}ms) → réparation $attempt/$MAX_HEAL (${if (hard) "redémarrage de la sortie audio" else "Seek local silencieux"}) vers ${target}ms")
            lc.seekLocal(target, hard)
            onSeek(target)
            return SyncResult(1, false, false, false)
        }
        healAttemptCounter.set(0)
        if (!phonePlaying) return SyncResult(0, false, false, false)
        val diff = phonePos - sonosPos
        if (kotlin.math.abs(diff) > RESYNC_TOL_MS && System.currentTimeMillis() - lastUserSeekAt > 8_000L) {
            driftSeen++
            if (driftSeen >= 2) {
                driftSeen = 0
                netLog.i(TAG, "👁 [v12] Écart durable téléphone/Sonos : ${diff}ms (téléphone ${phonePos}ms, Sonos ${sonosPos}ms) → le TÉLÉPHONE se recale sur Sonos (l'enceinte n'est pas touchée)")
                lc.seekLocal(target, false)
                onSeek(target)
                return SyncResult(0, false, true, false)
            }
            return SyncResult(0, true, false, false)
        }
        driftSeen = 0
        return SyncResult(0, false, false, false)
    }
    private val healAttemptCounter = AtomicInteger(0)
    @Volatile private var driftSeen = 0

    // ── Entrée Aux d'un Port ──────────────────────────────────────────

    /**
     * v10 — Joue l'entrée ligne (Aux) du Port [portSpeaker] sur [coordinator] (enceinte seule, ou
     * coordinateur d'un groupe déjà constitué par SonosGroupManager.prepareTargets).
     * Arrête le cast du téléphone (le lecteur local reste muet, comme en mode cast).
     */
    fun startLineIn(portSpeaker: Speaker, coordinator: Speaker, target: CastVolumeController.VolumeTarget) {
        netLog.banner("ENTRÉE AUX — Port '${portSpeaker.name}' (${portSpeaker.id}) → '${coordinator.name}' @ ${coordinator.ipAddress}")
        LineInSong.newLaunch(portSpeaker.name)   // v12 : nouvelles couleurs de rubans à chaque lancement
        val previousTargets = getCoordinators()
        castJob?.cancel(); watchJob?.cancel(); eqJob?.cancel(); prefetchJob?.cancel()
        scope.launch { eqRenderer.clearCache() }
        activeSpeaker = null; activeGroup = null
        lineInCoordinator = coordinator; lineInVolumeTarget = target; lineInReimpose = 0
        lineInUserPaused = false
        isCasting = true
        resetTakeoverState("entrée Aux")
        ignoreForeignUntil = System.currentTimeMillis() + 20_000L   // l'enceinte change de source de notre fait pendant le démarrage
        castVolumeController.activate()
        stopPreviousOutputs(previousTargets, target.memberIps)
        applyLocalMute(true)
        _castStatus.value = CastStatus.Connecting(listOf(coordinator.name))
        castJob = scope.launch {
            if (imposeLineIn(portSpeaker, coordinator)) startLineInWatchdog(portSpeaker, coordinator)
        }
    }

    /** Envoie « x-rincon-stream:<Port> » + Play au coordinateur, puis vérifie que l'entrée Aux joue. */
    private suspend fun imposeLineIn(portSpeaker: Speaker, coordinator: Speaker): Boolean {
        val ip = coordinator.ipAddress; val cport = coordinator.port
        val uri = "x-rincon-stream:${portSpeaker.id}"
        val t0 = System.currentTimeMillis()
        try {
            if (coordinator.id != portSpeaker.id) {
                netLog.w(TAG, "⚠ Le coordinateur '${coordinator.name}' n'est PAS le Port '${portSpeaker.name}' : Sonos ne sait pas " +
                        "jouer l'entrée ligne d'un non-coordinateur comme source (échec constaté le 25/10). Le Port devrait coordonner le groupe.")
            }
            val before = snapshotSpeaker(coordinator, "AVANT entrée Aux")
            if (before.first?.startsWith("x-rincon:") == true) {
                netLog.w(TAG, "'${coordinator.name}' est esclave (CurrentURI='${before.first}') → sortie du groupe avant l'entrée Aux")
                upnpController.becomeStandaloneCoordinator(ip, cport)
                delay(700)
            }
            upnpController.setPlayMode(ip, cport, "NORMAL")
            netLog.i(TAG, "SetAVTransportURI entrée Aux → $uri")
            upnpController.setAvTransportUri(ip, cport, uri, "")
            delay(600)

            // Contrôle immédiat : l'enceinte a-t-elle VRAIMENT chargé l'entrée ? (échec du 25/10 : CurrentURI vidé)
            val loaded = upnpController.getMediaInfo(ip, cport, verbose = false)?.currentUri
            netLog.i(TAG, "Après SetAVTransportURI : CurrentURI='${loaded ?: "?"}' (attendu '$uri')")
            if (loaded != null && !loaded.startsWith("x-rincon-stream:")) {
                netLog.e(TAG, "✗ '${coordinator.name}' a REFUSÉ l'entrée Aux (CurrentURI='$loaded'). " +
                        "Causes possibles : le coordinateur n'est pas le Port, entrée ligne indisponible sur le Port.")
                failLineIn(UiText.res(R.string.cast_err_linein_switch, coordinator.name, portSpeaker.name))
                return false
            }

            var played = false
            for (attempt in 1..3) {
                try {
                    upnpController.play(ip, cport)
                    played = true
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    netLog.w(TAG, "Play (entrée Aux) tentative $attempt/3 échouée : ${UPnPController.describeError(e)}")
                    delay(600L * attempt)
                }
            }
            if (!played) { failLineIn(UiText.res(R.string.cast_err_linein_not_started, coordinator.name)); return false }

            var lastState = "?"; var playing = false
            for (i in 1..10) {
                delay(700)
                val ti = upnpController.getTransportInfo(ip, cport)
                val pi = upnpController.getPositionInfo(ip, cport)
                lastState = ti?.state ?: "?"
                val onLineIn = pi?.trackUri?.startsWith("x-rincon-stream:") == true
                netLog.i(TAG, "Vérification entrée Aux $i/10 : état=$lastState piste='${pi?.trackUri ?: "?"}' entréeAux=$onLineIn")
                if (lastState == "PLAYING" && onLineIn) { playing = true; break }
                if ((lastState == "STOPPED" || lastState == "PAUSED_PLAYBACK") && i == 4) runCatching { upnpController.play(ip, cport) }
            }
            if (!playing && lastState != "TRANSITIONING") {
                netLog.e(TAG, "✗ L'entrée Aux de '${portSpeaker.name}' ne joue pas sur '${coordinator.name}' (état=$lastState). " +
                        "Vérifier : câble branché au Port, source qui émet un signal, entrée ligne activée dans l'app Sonos.")
                failLineIn(UiText.res(R.string.cast_err_linein_silent, portSpeaker.name, lastState))
                return false
            }
            lineInUserPaused = false
            _lineInPlaying.value = true
            _lineInPort.value = portSpeaker
            _castStatus.value = CastStatus.Casting(listOf(coordinator.name), uri, "Entrée Aux · ${portSpeaker.name}")
            netLog.i(TAG, "✓ Entrée Aux de '${portSpeaker.name}' jouée sur '${coordinator.name}' en ${System.currentTimeMillis() - t0}ms")
            snapshotSpeaker(coordinator, "APRÈS entrée Aux")
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            netLog.e(TAG, "✗ Entrée Aux vers '${coordinator.name}' a échoué : ${UPnPController.describeError(e)}", e)
            failLineIn(UiText.res(R.string.cast_err_linein_failed, UPnPController.describeErrorUi(e)))
            return false
        }
    }

    /** Échec de l'entrée Aux : on quitte le mode, le son revient au téléphone. */
    private fun failLineIn(message: UiText) {
        lineInCoordinator = null; lineInVolumeTarget = null; _lineInPort.value = null
        _lineInPlaying.value = false; lineInUserPaused = false
        isCasting = false
        castVolumeController.deactivate()
        applyLocalMute(false)
        _castStatus.value = CastStatus.Error(message)
    }

    /** Bouton ⏸ du lecteur en mode entrée Aux : met la diffusion en pause (Stop si le flux ne supporte pas la pause). */
    fun pauseLineIn() {
        val c = lineInCoordinator ?: return
        netLog.i(TAG, "pauseLineIn() → '${c.name}'")
        lineInUserPaused = true
        _lineInPlaying.value = false
        scope.launch {
            upnpController.pause(c.ipAddress, c.port)
            delay(400)
            val ti = upnpController.getTransportInfo(c.ipAddress, c.port, verbose = false)
            if (ti?.state == "PLAYING") {
                netLog.w(TAG, "pauseLineIn : '${c.name}' joue encore après Pause (flux non pausable) → Stop")
                upnpController.stop(c.ipAddress, c.port)
            }
        }
    }

    /** Bouton ▶ du lecteur en mode entrée Aux : reprend la diffusion. */
    fun resumeLineIn() {
        val c = lineInCoordinator ?: return
        netLog.i(TAG, "resumeLineIn() → '${c.name}'")
        lineInUserPaused = false
        _lineInPlaying.value = true
        scope.launch {
            try {
                upnpController.play(c.ipAddress, c.port)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                netLog.w(TAG, "resumeLineIn : Play refusé par '${c.name}' : ${UPnPController.describeError(e)}")
                _lineInPlaying.value = false
            }
        }
    }

    /** La composition du groupe diffusant l'entrée Aux a changé : on met à jour la cible du volume sans relancer l'entrée. */
    fun updateLineInTarget(target: CastVolumeController.VolumeTarget) {
        if (lineInCoordinator == null) return
        netLog.i(TAG, "updateLineInTarget → groupe=${target.isGroup} membres=${target.memberIps}")
        lineInVolumeTarget = target
    }

    /** Surveillance de l'entrée Aux : source changée par un tiers → entrée Aux arrêtée proprement (v12, plus de ré-imposition) ; STOPPED → Play (max 3). */
    private fun startLineInWatchdog(portSpeaker: Speaker, coordinator: Speaker) {
        watchJob?.cancel()
        watchJob = scope.launch {
            netLog.i(TAG, "👁 Surveillance entrée Aux démarrée pour '${coordinator.name}'")
            var misses = 0; var plays = 0; var foreignSeen = 0
            while (isActive && isCasting && lineInCoordinator != null) {
                delay(WATCH_INTERVAL_MS)
                val ti = upnpController.getTransportInfo(coordinator.ipAddress, coordinator.port, verbose = false)
                val pi = upnpController.getPositionInfo(coordinator.ipAddress, coordinator.port, verbose = false)
                if (ti == null || pi == null) {
                    misses++
                    netLog.w(TAG, "👁 '${coordinator.name}' injoignable ($misses/3)")
                    if (misses >= 3) { failLineIn(UiText.res(R.string.cast_err_linein_no_reply, coordinator.name)); return@launch }
                    continue
                }
                misses = 0
                val onLineIn = pi.trackUri.startsWith("x-rincon-stream:")
                if (onLineIn) foreignSeen = 0
                netLog.d(TAG, "👁 entrée Aux '${coordinator.name}' état=${ti.state} entréeAux=$onLineIn piste='${pi.trackUri}' pauseVolontaire=$lineInUserPaused")
                // Resynchronise l'icône ▶/⏸ du lecteur (reprise ou pause faites depuis l'app Sonos incluses)
                val playingNow = ti.state == "PLAYING" || ti.state == "TRANSITIONING"
                if (playingNow) lineInUserPaused = false
                _lineInPlaying.value = playingNow
                when {
                    !onLineIn -> {
                        // v12 : quelqu'un d'autre a pris l'enceinte → on ne se bat plus (avant : 3 ré-impositions).
                        // Deux contrôles à ≈ 1,2 s d'écart avant de conclure (un état transitoire n'est pas une prise de contrôle).
                        if (ti.state == "TRANSITIONING" || System.currentTimeMillis() < ignoreForeignUntil) { foreignSeen = 0; continue }
                        foreignSeen++
                        if (foreignSeen < 2) {
                            netLog.w(TAG, "👁 [v12] '${coordinator.name}' ne joue plus l'entrée Aux (piste='${pi.trackUri}', état=${ti.state}) — nouveau contrôle dans ${FOREIGN_RECHECK_MS}ms")
                            delay(FOREIGN_RECHECK_MS)
                            continue
                        }
                        val what = describeForeignSource(pi.trackUri)
                        netLog.w(TAG, "👁 [v12] SOURCE PRISE PAR UN TIERS sur '${coordinator.name}' ($what, piste='${pi.trackUri}') → entrée Aux arrêtée sans rien envoyer à l'enceinte")
                        failLineIn(UiText.res(R.string.cast_err_linein_taken, coordinator.name, describeForeignSourceUi(pi.trackUri)))
                        return@launch
                    }
                    ti.state == "STOPPED" && !lineInUserPaused && plays < 3 -> {
                        plays++
                        netLog.w(TAG, "👁 entrée Aux STOPPED sur '${coordinator.name}' → Play ($plays/3)")
                        runCatching { upnpController.play(coordinator.ipAddress, coordinator.port) }
                    }
                }
            }
            netLog.d(TAG, "👁 Surveillance entrée Aux terminée")
        }
    }

    // ── Verrou Wi-Fi ──────────────────────────────────────────────────

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "fostiva_cast").apply { setReferenceCounted(false); acquire() }
            netLog.i(TAG, "WifiLock acquis (mode=$mode, SDK=${Build.VERSION.SDK_INT}) : ${wifiLock?.isHeld}")
        } catch (e: Exception) {
            netLog.w(TAG, "WifiLock non acquis : ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) { wifiLock?.release(); netLog.i(TAG, "WifiLock relâché") }
        } catch (e: Exception) {
            netLog.w(TAG, "WifiLock : échec du relâchement : ${e.message}")
        }
        wifiLock = null
    }

    private suspend fun stopRemoteSpeakers(coords: List<Speaker> = getCoordinators()) {
        netLog.i(TAG, "stopRemoteSpeakers() → ${coords.map { it.name }}")
        coords.forEach { s ->
            runCatching { upnpController.stop(s.ipAddress, s.port) }
                .onFailure { netLog.w(TAG, "Stop ${s.name} a échoué (non-bloquant) : ${it.message}") }
        }
    }

    // ── Résolution coordinator ────────────────────────────────────────

    /**
     * FIX 1 : retourne les coordinators effectifs.
     * - Groupe actif → coordinator du groupe
     * - Enceinte seule → elle-même (elle est son propre coordinator)
     */
    private fun getCoordinators(): List<Speaker> {
        lineInCoordinator?.let { return if (it.ipAddress.isNotBlank()) listOf(it) else emptyList() }
        activeGroup?.let { g ->
            val coord = g.coordinator
            return if (coord.ipAddress.isNotBlank()) listOf(coord) else emptyList()
        }
        activeSpeaker?.let { s ->
            return if (s.ipAddress.isNotBlank()) listOf(s) else emptyList()
        }
        return emptyList()
    }

    // ── Fichier local ─────────────────────────────────────────────────

    private fun resolveFile(song: Song): File? {
        if (song.filePath.startsWith("content://")) {
            // v9 : branche de copie supprimée (code mort : filePath est toujours un chemin absolu MediaStore.DATA)
            netLog.e(TAG, "resolveFile('${song.title}') : filePath est un content:// URI (${song.filePath}) — non pris en charge, " +
                    "le modèle Song doit fournir un chemin absolu.")
            return null
        }
        val file = File(song.filePath)
        val exists = file.exists()
        val canRead = file.canRead()
        netLog.d(TAG, "resolveFile('${song.title}') : chemin absolu '${song.filePath}' " +
                "exists=$exists canRead=$canRead")
        if (!exists || !canRead) {
            netLog.e(TAG, "resolveFile('${song.title}') : fichier introuvable ou illisible — " +
                    "vérifier la permission READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE accordée au runtime, " +
                    "et que le fichier n'a pas été déplacé/supprimé depuis le dernier scan.")
            return null
        }
        return file
    }

    // ── IP locale ─────────────────────────────────────────────────────

    /**
     * IP du téléphone à annoncer à l'enceinte. Priorité : adresse d'une interface qui est dans le
     * MÊME sous-réseau que [targetIp] (l'enceinte pourra forcément la joindre) ; sinon IP Wi-Fi ;
     * sinon première IPv4 non locale.
     */
    fun getLocalIpAddress(targetIp: String? = null): String? {
        if (!targetIp.isNullOrBlank()) {
            try {
                val target = InetAddress.getByName(targetIp).address
                val match = NetworkInterface.getNetworkInterfaces()?.toList()
                    ?.filter { !it.isLoopback && it.isUp }
                    ?.flatMap { it.interfaceAddresses }
                    ?.firstOrNull { ia ->
                        val a = ia.address
                        a is Inet4Address && !a.isLoopbackAddress && sameSubnet(a.address, target, ia.networkPrefixLength.toInt())
                    }?.address?.hostAddress
                if (!match.isNullOrBlank()) {
                    netLog.d(TAG, "getLocalIpAddress() : $match est dans le sous-réseau de la cible $targetIp")
                    return match
                }
                netLog.w(TAG, "getLocalIpAddress() : aucune interface dans le sous-réseau de $targetIp → repli Wi-Fi")
            } catch (e: Exception) {
                netLog.w(TAG, "getLocalIpAddress() : recherche par sous-réseau échouée (${e.message}) → repli Wi-Fi")
            }
        }
        try {
            val wm  = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val raw = wm?.connectionInfo?.ipAddress ?: 0
            if (raw != 0) {
                val ip = InetAddress.getByAddress(byteArrayOf(
                    (raw        and 0xFF).toByte(),
                    (raw shr 8  and 0xFF).toByte(),
                    (raw shr 16 and 0xFF).toByte(),
                    (raw shr 24 and 0xFF).toByte(),
                )).hostAddress
                if (!ip.isNullOrBlank() && ip != "0.0.0.0") {
                    netLog.d(TAG, "getLocalIpAddress() via WifiManager.connectionInfo : $ip")
                    return ip
                }
            }
            netLog.w(TAG, "getLocalIpAddress() : WifiManager.connectionInfo.ipAddress invalide (raw=$raw), fallback NetworkInterface")
        } catch (e: Exception) {
            netLog.w(TAG, "getLocalIpAddress() : exception WifiManager (${e.message}), fallback NetworkInterface")
        }
        return try {
            val ip = NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { !it.isLoopback && it.isUp }
                ?.flatMap { it.inetAddresses.toList() }
                ?.firstOrNull {
                    !it.isLoopbackAddress &&
                            !it.isLinkLocalAddress &&
                            it is java.net.Inet4Address
                }?.hostAddress
            netLog.d(TAG, "getLocalIpAddress() via NetworkInterface (fallback) : ${ip ?: "aucune trouvée"}")
            ip
        } catch (e: Exception) {
            netLog.e(TAG, "getLocalIpAddress() : échec total (WifiManager ET NetworkInterface)", e)
            null
        }
    }
}

private fun sameSubnet(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
    if (a.size != b.size || prefix <= 0) return false
    var bits = prefix
    for (i in a.indices) {
        if (bits <= 0) break
        val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
        if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
        bits -= 8
    }
    return true
}

// ── Statuts ───────────────────────────────────────────────────────────────────

sealed class CastStatus {
    object Idle : CastStatus()
    data class Ready(val outputName: String) : CastStatus()
    data class Connecting(val speakerNames: List<String>) : CastStatus()
    data class Casting(
        val speakerNames: List<String>,
        val streamUrl   : String,
        val songTitle   : String,
    ) : CastStatus()
    data class Error(val message: UiText) : CastStatus()
}