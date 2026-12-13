package com.fostiva.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.view.KeyEvent
import android.provider.Settings
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.fostiva.app.audio.MediaServiceConnection
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.i18n.AppLanguage
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.scanner.LibraryScanner
import com.fostiva.app.share.intent.ShareIntentRouter
import com.fostiva.app.shuffle.ShuffleAnalysisWorker
import com.fostiva.app.ui.FostivaApp
import com.fostiva.app.ui.tutorial.TutorialController
import com.fostiva.app.ui.onboarding.LanguageSelectionScreen
import com.fostiva.app.ui.theme.FostivaTheme
import com.fostiva.app.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Fostiva — Activité principale (Single-Activity)
 *
 * ════════════════════════════════════════════════════════════════════
 * SIMPLIFICATION — SUPPRESSION DU DOUBLE BINDING
 * ════════════════════════════════════════════════════════════════════
 *
 * L'ancienne version avait DEUX mécanismes de communication avec le service :
 *   1. MediaController (via mediaConnection.connect())
 *   2. ServiceConnection manuelle (bindToMediaService()) assignant
 *      mediaConnection.service = svc depuis onServiceConnected
 *
 * Ce double mécanisme causait :
 *   a) Des race conditions (quel binding arrive en premier ?)
 *   b) mediaConnection.service pouvait être null si onServiceConnected
 *      arrivait après le tap utilisateur
 *   c) startForegroundService() depuis onStart() pouvait recréer le service
 *      et vider FostivaMediaService.instance avant que onServiceConnected
 *      ne le réassigne
 *
 * CORRECTION :
 *   - Plus de bindToMediaService() ni de ServiceConnection dans MainActivity.
 *   - On ne fait QUE mediaConnection.connect() dans onStart().
 *   - Le service est démarré automatiquement par Media3 lors de la première
 *     connexion du MediaController (MediaSession.Builder démarre le service).
 *   - Les commandes métier complexes (playSongs) passent par
 *     FostivaMediaService.pendingPlayRequest (AtomicReference thread-safe).
 *   - Les commandes simples (play/pause/next) passent par MediaController
 *     standard (les plus fiables).
 *
 * FIX #7 — Permissions WiFi demandées au premier démarrage (inchangé).
 *
 * ════════════════════════════════════════════════════════════════════
 * INTERNATIONALISATION — CHOIX DE LA LANGUE AU PREMIER DÉMARRAGE
 * ════════════════════════════════════════════════════════════════════
 *   - attachBaseContext enveloppe le contexte avec [LocaleManager.wrap] (langue choisie, anglais avant le choix).
 *   - Tant que la langue n'est pas choisie, on affiche [LanguageSelectionScreen] (en anglais, icône de globe)
 *     À LA PLACE de l'application, et AUCUNE autorisation n'est demandée (voir onStart).
 *   - Après « Continue » : la langue est enregistrée puis l'activité est recréée ; onStart enchaîne alors
 *     sur la demande de toutes les autorisations, dans la langue choisie.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var mediaConnection        : MediaServiceConnection
    @Inject lateinit var libraryScanner         : LibraryScanner
    @Inject lateinit var userPreferences        : UserPreferences
    @Inject lateinit var favoritesPlaylistManager: com.fostiva.app.data.repository.FavoritesPlaylistManager
    @Inject lateinit var djPlaybackController   : com.fostiva.app.dj.playback.DjPlaybackController
    @Inject lateinit var djLogger               : com.fostiva.app.dj.util.DjLogger
    @Inject lateinit var castVolumeController   : com.fostiva.app.cast.CastVolumeController
    // PARTAGE DE MUSIQUE : reçoit les jetons QR (App Link) et NFC (NDEF_DISCOVERED).
    @Inject lateinit var shareIntentRouter      : ShareIntentRouter
    // PORTABILITÉ DES PLAYLISTS : « Ouvrir avec Fostiva » / « Partager vers Fostiva » sur un .zip, .m3u8, .pls ou .xspf.
    @Inject lateinit var playlistImportRouter   : com.fostiva.app.portability.PlaylistImportRouter
    @Inject lateinit var tutorialController       : TutorialController

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    /** Appelé par l'écran de choix initial : enregistre la langue puis recrée l'activité pour l'appliquer. */
    private fun onLanguageConfirmed(language: AppLanguage) {
        LocaleManager.info("Premier démarrage : langue « ${language.code} » validée — recréation de l'activité, puis demande des autorisations.")
        LocaleManager.setLanguage(this, language)
        recreate()
    }

    // ── Folder picker (SAF) ──────────────────────────────────────────────────

    private val _folderPickerEvents = MutableSharedFlow<Uri?>(extraBufferCapacity = 1)
    val folderPickerEvents = _folderPickerEvents.asSharedFlow()

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? -> _folderPickerEvents.tryEmit(uri) }

    fun openFolderPicker() { folderPickerLauncher.launch(null) }

    // ── Permissions ──────────────────────────────────────────────────────────

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val audioGranted = results[PermissionHelper.AUDIO_PERMISSION] == true
        if (audioGranted) triggerScanIfNeeded()
        Timber.d("Permissions: $results")
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "Permissions runtime (premier lancement) : " + results.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" },
        )
        // Les boîtes de dialogue système ne peuvent pas s'empiler : l'exemption batterie n'est
        // demandée qu'APRÈS la fin de la demande groupée ci-dessus (voir requestBatteryExemptionIfNeeded).
        onPermissionsStepFinished("retour de la demande groupée")
    }

    // ── Exemption d'optimisation batterie ────────────────────────────────────
    //
    // Sans elle, certains systèmes (Samsung, Xiaomi, etc.) tuent le processus en arrière-plan
    // malgré le service de lecture au premier plan : lecture coupée, statistiques d'écoute
    // tronquées (voir DanglingTrackStore). Demandée UNE SEULE fois, juste après les autres
    // autorisations du premier lancement ; si l'utilisateur refuse, on ne le harcèle pas à
    // chaque ouverture — le bouton reste disponible dans Réglages > Autorisations.
    private val batteryExemptionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "Exemption batterie — retour de la boîte de dialogue système : accordée=${isIgnoringBatteryOptimizations()}",
        )
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestBatteryExemptionIfNeeded() {
        val prefs = getSharedPreferences("fostiva_onboarding", MODE_PRIVATE)
        val log = { msg: String ->
            djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "Exemption batterie : $msg")
        }
        // TOUR DE L'APP : les fenêtres système ne s'empilent pas. Tant que l'offre du tour (premier lancement) n'a pas reçu de réponse,
        // ou qu'un parcours est en cours, cette demande attend ; elle reprend toute seule à la fin (voir onCreate).
        if (tutorialController.promptsBlocked.value) {
            systemPromptsDeferred = true
            log("différée : offre du tour ou parcours en cours (reprise automatique à la réponse / à la fin).")
            return
        }
        if (isIgnoringBatteryOptimizations()) { log("déjà accordée — rien à demander."); return }
        if (prefs.getBoolean("battery_prompt_shown", false)) { log("déjà demandée une fois — pas de nouvelle sollicitation."); return }

        // Marqué AVANT le lancement : un onStart() déclenché pendant la boîte de dialogue ne la relancera pas.
        prefs.edit().putBoolean("battery_prompt_shown", true).apply()
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { batteryExemptionLauncher.launch(intent) }
            .onSuccess { log("boîte de dialogue système affichée.") }
            .onFailure { log("ÉCHEC d'affichage de la boîte de dialogue : ${it.message}") }
    }

    // ── Tour de l'application (premier lancement) ────────────────────────────
    //
    // Ordre des écrans au tout premier lancement : choix de la langue → autorisations système (le scan de la bibliothèque et
    // l'analyse DJ démarrent DÈS l'octroi de l'autorisation audio : voir triggerScanIfNeeded) → OFFRE DU TOUR (TutorialHost) →
    // exemption batterie. Cette dernière demande attend la réponse à l'offre (ou la fin du tour).

    /** Vrai quand l'étape « autorisations » est terminée : l'offre du tour peut alors s'afficher. */
    private var tourOfferReady by mutableStateOf(false)

    /** Vrai si l'exemption batterie a été repoussée à cause de l'offre du tour ou d'un parcours. */
    private var systemPromptsDeferred = false

    private fun onPermissionsStepFinished(reason: String) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.TUTORIAL,
            "Étape autorisations terminée ($reason) — offre du tour autorisée ; exemption batterie : " +
                    if (tutorialController.promptsBlocked.value) "en attente de la réponse à l'offre." else "aucune attente (offre déjà répondue).",
        )
        tourOfferReady = true
        requestBatteryExemptionIfNeeded() // se met en attente toute seule si l'offre / le tour est en cours
    }

    private val singlePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) triggerScanIfNeeded() }

    // ── Cycle de vie ─────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // PARTAGE DE MUSIQUE : lancement par QR/NFC (uniquement au vrai démarrage, pas à la recréation).
        // Si ce n'est pas un jeton de partage, ce peut être un fichier de playlist reçu de l'extérieur.
        if (savedInstanceState == null && !shareIntentRouter.handle(intent)) playlistImportRouter.handle(intent)
        // FIX PLAYLIST FAVORIS : reconstruire la playlist au premier lancement
        lifecycleScope.launch {
            runCatching { favoritesPlaylistManager.rebuildFavoritesPlaylist() }
        }
        val languageChosen = LocaleManager.isLanguageChosen(this)
        LocaleManager.info(
            "MainActivity.onCreate — langue choisie : $languageChosen" +
                    (if (languageChosen) " (${LocaleManager.effectiveLanguage(this).code})" else " → affichage de l'écran de choix de langue"),
        )
        // TOUR DE L'APP : dès que l'offre a reçu sa réponse (ou que le parcours est terminé), les demandes système repoussées reprennent.
        lifecycleScope.launch {
            tutorialController.promptsBlocked.collect { blocked ->
                if (!blocked && systemPromptsDeferred) {
                    systemPromptsDeferred = false
                    djLogger.log(
                        com.fostiva.app.dj.util.DjLogger.Category.TUTORIAL,
                        "Offre du tour répondue / parcours terminé — reprise des demandes système (exemption batterie, puis accès aux fichiers).",
                    )
                    requestBatteryExemptionIfNeeded()
                }
            }
        }
        setContent {
            if (!languageChosen) {
                // Premier démarrage : choix de la langue AVANT toute autorisation (écran en anglais).
                val themeMode by userPreferences.themeMode.collectAsState(initial = ThemeMode.SYSTEM)
                val useSystemColors by userPreferences.useSystemColors.collectAsState(initial = false)
                FostivaTheme(themeMode = themeMode, useSystemColors = useSystemColors) {
                    LanguageSelectionScreen(
                        initial   = LocaleManager.suggestedLanguage(),
                        onConfirm = ::onLanguageConfirmed,
                    )
                }
            } else {
                FostivaApp(
                    mediaConnection                 = mediaConnection,
                    onRequestAudioPermission        = { requestAudioPermission() },
                    onRequestNotificationPermission = { requestNotificationPermission() },
                    onRequestWifiPermission         = { requestWifiPermission() },
                    onOpenFolderPicker              = { openFolderPicker() },
                    folderPickerEvents              = folderPickerEvents,
                    tourOfferReady                  = tourOfferReady,
                )
            }
        }
    }

    /**
     * v10 — En diffusion Sonos (enceinte, groupe, entrée Aux), les touches volume règlent la cible
     * Sonos et non le volume du téléphone : on consomme la touche et on délègue à
     * [com.fostiva.app.cast.CastVolumeController]. Hors diffusion : comportement normal.
     *
     * On surcharge onKeyDown / onKeyUp et NON dispatchKeyEvent : cette dernière est restreinte
     * (@RestrictTo) dans androidx.core et refusée à la compilation. Activity.onKeyDown n'est appelée
     * que si aucune vue n'a traité la touche ; la renvoyer à true empêche le système d'ajuster le
     * volume du téléphone (et d'afficher son panneau de volume). L'appui long génère des onKeyDown
     * répétés, ce qui répète les pas de volume.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            castVolumeController.isActive()
        ) {
            castVolumeController.onVolumeKey(if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            castVolumeController.isActive()
        ) {
            return true   // consommée : le système ne doit pas non plus la traiter au relâchement
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // PARTAGE DE MUSIQUE : l'app était déjà ouverte (launchMode singleTop) quand le QR/NFC est lu.
        // Sinon : fichier de playlist reçu de l'extérieur (confirmation demandée par PlaylistPortHost).
        if (!shareIntentRouter.handle(intent)) playlistImportRouter.handle(intent)
    }

    override fun onStart() {
        super.onStart()
        // CORRECTION : un seul mécanisme de connexion au service
        // Media3 démarre FostivaMediaService automatiquement si nécessaire
        mediaConnection.connect()
        // INTERNATIONALISATION : aucune autorisation tant que la langue n'est pas choisie (écran de choix affiché).
        if (!LocaleManager.isLanguageChosen(this)) {
            LocaleManager.info("onStart : langue non choisie → demande des autorisations différée jusqu'au choix.")
            return
        }
        requestPermissionsIfNeeded()
    }

    override fun onStop() {
        mediaConnection.disconnect()
        super.onStop()
    }

    // ── Permissions ──────────────────────────────────────────────────────────

    private fun requestPermissionsIfNeeded() {
        val toRequest = buildList {
            if (!PermissionHelper.hasAudioPermission(this@MainActivity))
                add(PermissionHelper.AUDIO_PERMISSION)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotificationPermission(this@MainActivity))
                add(Manifest.permission.POST_NOTIFICATIONS)

            // FIX #7 — WiFi pour découverte Sonos/DLNA
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    if (!hasPermission(Manifest.permission.NEARBY_WIFI_DEVICES))
                        add(Manifest.permission.NEARBY_WIFI_DEVICES)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION))
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                else -> {
                    if (!hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION))
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
        }
        if (toRequest.isEmpty()) {
            triggerScanIfNeeded()
            // Toutes les autorisations runtime déjà accordées : l'étape est terminée (offre du tour, puis exemption batterie).
            onPermissionsStepFinished("toutes les autorisations déjà accordées")
        } else {
            djLogger.log(
                com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
                "Demande des autorisations runtime : " + toRequest.joinToString { it.substringAfterLast('.') },
            )
            permissionLauncher.launch(toRequest.toTypedArray())
        }
    }

    fun requestAudioPermission() {
        if (PermissionHelper.hasAudioPermission(this)) return
        singlePermissionLauncher.launch(PermissionHelper.AUDIO_PERMISSION)
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (PermissionHelper.hasNotificationPermission(this)) return
        singlePermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun requestWifiPermission() {
        val perm = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                Manifest.permission.NEARBY_WIFI_DEVICES
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                Manifest.permission.ACCESS_FINE_LOCATION
            else -> Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (!hasPermission(perm)) singlePermissionLauncher.launch(perm)
    }

    private fun hasPermission(permission: String): Boolean =
        checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // ── Scan ─────────────────────────────────────────────────────────────────

    private fun triggerScanIfNeeded() {
        if (!PermissionHelper.hasAudioPermission(this)) return

        // Fostiva — DJ IA v3 : l'analyse profonde démarre dès le lancement de l'app,
        // en arrière-plan, indépendamment du scan (elle traite les morceaux déjà en
        // base) — voir PLAN_DJ_AI_Fostiva.md §4.
        // CORRECTIF (voir discussion — "le worker s'auto-annule en boucle") :
        // enqueueIfNotRunning (KEEP), PAS enqueueNow (REPLACE) — cette fonction
        // s'exécute à CHAQUE retour au premier plan de l'app (onStart), pas
        // seulement au premier lancement (verrouillage d'écran, changement
        // d'appli, etc. déclenchent tous onStart). Avec REPLACE ici, chaque
        // retour à l'app annulait le morceau en cours d'analyse (~45-60s de
        // travail perdu à chaque fois) sans jamais laisser l'analyse progresser.
        // KEEP laisse un travail déjà en cours continuer tranquillement, et
        // relance seulement s'il n'y a vraiment rien en cours/en attente.
        com.fostiva.app.dj.analysis.DjDeepAnalysisWorker.enqueueIfNotRunning(this)
        // CORRECTIF D'ORIGINE (voir discussion — "position=0 uniquement en DJ
        // IA", uniformisation du suivi quel que soit le mode) : runMaintenanceIfDue()
        // (EpisodicMemory) parcourt l'historique dj_event et fait des calculs —
        // lancé ici via lifecycleScope (Dispatchers.Main par défaut), ça pouvait
        // geler le thread principal (et donc le ticker de progression de
        // FostivaMediaService, lui aussi sur Main) pendant l'analyse, surtout à
        // mesure que l'historique grossit (bibliothèques de plusieurs dizaines
        // de milliers de morceaux). Déplacé hors du thread principal, comme les
        // autres calculs lourds du DJ IA (voir PlayerViewModel.attemptTakeOver/advanceDjAi).
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) { djPlaybackController.runMaintenanceIfDue() }

        // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : ShuffleAnalysisWorker
        // n'avait ABSOLUMENT AUCUN point d'entrée automatique avant ce correctif — il n'était
        // planifié que plus bas, dans le bloc "après un scan" (autoScan/firstLaunch UNIQUEMENT).
        // Sur une bibliothèque déjà scannée (cas normal après le tout premier lancement), ce
        // worker ne tournait donc jamais, et bpm/tonalité restaient à 0/null pour toujours dans
        // song_features — voir ShuffleAnalysisWorker pour le détail. Ajout ici, au même endroit
        // et avec la même politique (KEEP) que DjDeepAnalysisWorker ci-dessus, pour qu'il tourne
        // à CHAQUE démarrage, indépendamment d'un scan.
        lifecycleScope.launch {
            if (userPreferences.smartShuffleEnabled.first()) {
                ShuffleAnalysisWorker.enqueueIfNotRunning(this@MainActivity)
            }
        }

        lifecycleScope.launch {
            val autoScan    = userPreferences.autoScan.first()
            val firstLaunch = userPreferences.lastScanTimestamp.first() == 0L
            if (autoScan || firstLaunch) {
                djLogger.log(
                    com.fostiva.app.dj.util.DjLogger.Category.LIBRARY,
                    "Scan déclenché au démarrage — autoScan=$autoScan, premier lancement=$firstLaunch, force=$firstLaunch.",
                )
                libraryScanner.scan(force = firstLaunch)
                libraryScanner.scanResults.collect { result ->
                    if (result is ScanResult.Completed) {
                        // Fostiva — DJ IA v3 : relance aussi juste après un scan qui
                        // vient de remplir la bibliothèque — évite d'attendre le
                        // prochain lancement de l'app pour que le DJ IA découvre
                        // les nouveaux morceaux (voir discussion — "dès le début de
                        // l'ouverture et continuer en arrière-plan"). KEEP (pas
                        // REPLACE) pour la même raison que ci-dessus — voir note
                        // au début de triggerScanIfNeeded().
                        com.fostiva.app.dj.analysis.DjDeepAnalysisWorker.enqueueIfNotRunning(this@MainActivity)

                        // NOTE : "smartShuffleEnabled" est un nom de préférence hérité de
                        // l'ancien système (Smart Shuffle supprimé) — il ne contrôle plus
                        // qu'AudioFeatureExtractor/ShuffleAnalysisWorker (bpm/tonalité de
                        // base, toujours utiles au DJ IA). À renommer plus tard si besoin.
                        // Redondant avec l'appel inconditionnel ci-dessus dans la plupart des
                        // cas, mais utile pour capter rapidement les morceaux tout juste
                        // ajoutés par CE scan (nouveaux songId absents lors de l'appel du haut).
                        if (userPreferences.smartShuffleEnabled.first()) {
                            ShuffleAnalysisWorker.enqueueIfNotRunning(this@MainActivity)
                        }
                    }
                }
            }
        }
    }
}