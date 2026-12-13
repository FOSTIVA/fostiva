package com.fostiva.app.viewmodel

import android.content.Context
import android.net.Uri
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.R
import com.fostiva.app.audio.EqualizerManager
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.data.model.ThemeMode
import com.fostiva.app.data.model.UserPreferencesState
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.ScanStatsSnapshot
import com.fostiva.app.data.repository.SettingsRepository
import com.fostiva.app.dj.transition.MixAvailability
import com.fostiva.app.util.DeviceCapability
import com.fostiva.app.dj.transition.MixCapabilityGuard
import com.fostiva.app.i18n.UiText
import com.fostiva.app.scanner.LibraryScanner
import com.fostiva.app.ui.background.CustomWallpaperStore
import com.fostiva.app.ui.settings.SettingsLog
import com.fostiva.app.util.AppVersion
import com.fostiva.app.widget.FostivaWidgetContent
import com.fostiva.app.util.PermissionHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** État des autorisations runtime affichées dans Préférences › Autorisations. */
data class PermissionStatus(
    val storage      : Boolean = false,
    val notifications: Boolean = false,
    val localNetwork : Boolean = false,
)

data class EqBand(val index: Int, val frequencyHz: Int, val gainDb: Float)

/**
 * Fostiva — ViewModel des Préférences (page principale ET sous-pages : instance unique, portée Activity).
 *
 * REFONTE PRÉFÉRENCES :
 *  - plus de dossiers inclus (le scan explore tout) ; seuls les dossiers exclus sont gérés ;
 *  - durée minimale des morceaux réellement persistée et appliquée au scan (voir LibraryScanner) ;
 *  - thème (Système / Clair / Sombre) ; analyse au démarrage ; indicateur « modifications en attente » ;
 *  - CORRECTIFS : (1) l'état « scan en cours » se déduit du TYPE de résultat émis (l'ancien test sur
 *    libraryScanner.isScanning pouvait rester bloqué à vrai après la fin) ; (2) le préréglage d'égaliseur
 *    affiché à l'ouverture est lu dans le DataStore (la valeur initiale du StateFlow était toujours « Plat ») ;
 *    (3) le gain d'une bande est borné à ±15 dB comme dans EqualizerManager et le curseur (c'était ±12) ;
 *  - CHAQUE réglage et chaque action est écrit dans le fichier de logs commun (catégorie SETTINGS).
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val equalizerManager  : EqualizerManager,
    private val libraryScanner    : LibraryScanner,
    private val mixGuard          : MixCapabilityGuard,
    private val log               : SettingsLog,
    private val wallpaperStore    : CustomWallpaperStore,
) : ViewModel() {

    companion object {
        private const val TIMEOUT_MS = 5_000L
        private const val EQ_MAX_GAIN_DB = 15f
        private const val TAG_NAV = "Navigation"
        private const val TAG_PREF = "Réglage"
        private const val TAG_LIB = "Bibliothèque"
        private const val TAG_EQ = "Égaliseur"
        private const val TAG_PERM = "Autorisations"
    }

    // ── Préférences ───────────────────────────────────────────────────────────

    val preferences: StateFlow<UserPreferencesState> = settingsRepository.userPreferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), UserPreferencesState())

    // ── Journal générique ─────────────────────────────────────────────────────

    /** Point d'entrée des logs des pages de Préférences qui n'ont pas de logique propre (tutoriels, FAQ…). */
    fun logAction(tag: String, message: String) = log.i(tag, message)

    // ── Navigation (journal) ──────────────────────────────────────────────────

    /** Appelé à chaque ouverture de la page principale ou d'une sous-page des Préférences. */
    fun onPageOpened(pageLabel: String) {
        log.section("Préférences › $pageLabel")
        log.i(TAG_NAV, "Page ouverte : $pageLabel")
    }

    // ── Apparence ─────────────────────────────────────────────────────────────

    /** Fond de la page Lecture et du widget (dynamique complet / pochettes seules / fond perso seul / aucun). */
    val backgroundMode: StateFlow<BackgroundMode> = preferences
        .map { it.backgroundMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), BackgroundMode.DYNAMIC_FULL)

    fun setBackgroundMode(mode: BackgroundMode) {
        log.i(TAG_PREF, "Fond page Lecture / widget : ${backgroundMode.value.name} → ${mode.name} (${mode.label})")
        viewModelScope.launch {
            settingsRepository.setBackgroundMode(mode)
            refreshWidget("mode de fond → ${mode.name}")
        }
    }

    /** Fond d'écran personnalisé (Audio, Playlists, Préférences) : chemin privé de l'image, null = aucun. */
    val wallpaperPath: StateFlow<String?> = preferences
        .map { it.wallpaperPath }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), null)

    val hasWallpaper: StateFlow<Boolean> = preferences
        .map { it.wallpaperPath != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    val wallpaperVeil: StateFlow<Float> = preferences
        .map { it.wallpaperVeil }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), 0.55f)

    /** Niveau de flou du fond personnalisé (0 = image nette, défaut ; 1 = flou maximal). */
    val wallpaperBlur: StateFlow<Float> = preferences
        .map { it.wallpaperBlur }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), 0f)

    /**
     * Faisceaux (spotlights) de la scène animée de la page Lecture (sans pochette). Désactivés par défaut : les autres éléments de
     * la scène restent toujours actifs, seuls les faisceaux qui balayent l'écran se règlent ici.
     */
    val showSpotlights: StateFlow<Boolean> = settingsRepository.showSpotlights
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    /** false = appareil trop limité pour la scène animée plein écran (voir [DeviceCapability]) : l'interrupteur est grisé et expliqué. */
    val spotlightsSupported: Boolean by lazy {
        val v = DeviceCapability.verdict(context, DeviceCapability.Feature.SPOTLIGHTS)
        log.i(TAG_PREF, "Garde appareil › spotlights : ${if (v.supported) "autorisés" else "BLOQUÉS"} — ${v.logReason}")
        v.supported
    }

    fun setShowSpotlights(enabled: Boolean) {
        if (enabled && !spotlightsSupported) {
            log.w(TAG_PREF, "Spotlights : activation refusée — appareil trop limité (garde-fou), choix non enregistré")
            return
        }
        log.i(TAG_PREF, "Page Lecture › spotlights de la scène animée : ${showSpotlights.value} → $enabled")
        viewModelScope.launch { settingsRepository.setShowSpotlights(enabled) }
    }

    /** Appelé avec l'image choisie dans le sélecteur de photos : copie privée réduite, puis mémorisation du chemin. */
    fun setWallpaperFrom(uri: Uri) {
        log.i(TAG_PREF, "Fond personnalisé : image choisie ($uri) — import en cours")
        viewModelScope.launch {
            val path = wallpaperStore.import(uri)
            if (path == null) {
                log.w(TAG_PREF, "Fond personnalisé : import échoué — fond inchangé")
                return@launch
            }
            settingsRepository.setWallpaperPath(path)
            log.i(TAG_PREF, "Fond personnalisé : activé ($path)")
            refreshWidget("nouveau fond personnalisé")
        }
    }

    fun clearWallpaper() {
        log.i(TAG_PREF, "Fond personnalisé : retiré → retour au fond de base (${wallpaperPath.value})")
        viewModelScope.launch {
            settingsRepository.setWallpaperPath(null)
            wallpaperStore.cleanup()
            refreshWidget("fond personnalisé retiré")
        }
    }

    /** Intensité du voile de lisibilité ; journalisé à la fin du geste seulement (pas à chaque pixel du curseur). */
    fun setWallpaperVeil(veil: Float) {
        viewModelScope.launch { settingsRepository.setWallpaperVeil(veil) }
    }

    fun onWallpaperVeilCommitted(veil: Float) {
        log.i(TAG_PREF, "Voile du fond personnalisé : ${"%.0f".format(veil * 100)} %")
        viewModelScope.launch { refreshWidget("voile modifié") }
    }

    /** Niveau de flou du fond ; journalisé à la fin du geste seulement. Le widget n'affiche jamais de flou : pas de redessin. */
    fun setWallpaperBlur(blur: Float) {
        viewModelScope.launch { settingsRepository.setWallpaperBlur(blur) }
    }

    fun onWallpaperBlurCommitted(blur: Float, supported: Boolean) {
        log.i(
            TAG_PREF,
            "Flou du fond personnalisé : ${"%.0f".format(blur * 100)} % (≈ ${"%.0f".format(blur * UserPreferences.Defaults.WALLPAPER_BLUR_MAX_RADIUS_DP)} dp) — " +
                    if (supported) "appliqué (Android ${android.os.Build.VERSION.SDK_INT})" else "NON appliqué : Android ${android.os.Build.VERSION.SDK_INT} < 12, flou matériel indisponible",
        )
    }

    /** Le widget lit le mode de fond et le fond perso à chaque dessin : on le redessine après un changement. */
    private suspend fun refreshWidget(reason: String) {
        runCatching { FostivaWidgetContent().updateAll(context) }
            .onSuccess { log.i(TAG_PREF, "Widget redessiné ($reason)") }
            .onFailure { log.w(TAG_PREF, "Widget : redessin impossible ($reason) — ${it.message}") }
    }

    // ── Suppression de fichiers audio ─────────────────────────────────────────

    /** Page de confirmation Fostiva avant suppression (la confirmation d'Android, elle, s'affiche toujours). */
    val confirmBeforeDelete: StateFlow<Boolean> = preferences
        .map { it.confirmBeforeDelete }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), true)

    fun setConfirmBeforeDelete(enabled: Boolean) {
        log.i(TAG_PREF, "Confirmation avant suppression : ${confirmBeforeDelete.value} → $enabled")
        viewModelScope.launch { settingsRepository.setConfirmBeforeDelete(enabled) }
    }

    val themeMode: StateFlow<ThemeMode> = preferences
        .map { it.themeMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), ThemeMode.SYSTEM)

    fun setThemeMode(mode: ThemeMode) {
        log.i(TAG_PREF, "Thème : ${themeMode.value.name} → ${mode.name}")
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    /** Couleurs : false (défaut) = palette Fostiva ; true = couleurs du téléphone (Material You, Android 12+). */
    val useSystemColors: StateFlow<Boolean> = preferences
        .map { it.useSystemColors }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    /** Material You n'existe qu'à partir d'Android 12 : en dessous, l'interrupteur est grisé (la palette Fostiva reste utilisée). */
    val systemColorsSupported: Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

    fun setUseSystemColors(enabled: Boolean) {
        log.i(TAG_PREF, "Couleurs : ${if (useSystemColors.value) "système (Material You)" else "palette Fostiva"} → " +
                "${if (enabled) "système (Material You)" else "palette Fostiva"} " +
                "(Android API ${android.os.Build.VERSION.SDK_INT}, Material You ${if (systemColorsSupported) "disponible" else "indisponible → palette Fostiva appliquée quoi qu'il arrive"})")
        viewModelScope.launch { settingsRepository.setUseSystemColors(enabled) }
    }

    // ── Transitions entre les morceaux ───────────────────────────────────────

    /** Transitions entre les morceaux : Sans transitions / Fondu classique / F-Mix. */
    val mixMode: StateFlow<MixMode> = preferences
        .map { it.mixMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), MixMode.CLASSIC)

    /** Intensité du F-Mix (Doux / Normal / Audacieux), affichée seulement en mode F-Mix. */
    val fmixIntensity: StateFlow<FMixIntensity> = preferences
        .map { it.fmixIntensity }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), FMixIntensity.NORMAL)

    /** Disponibilité de F-Mix sur cet appareil (garde) : sert au sous-titre grisé quand il est indisponible ou suspendu. */
    val mixAvailability: StateFlow<MixAvailability> = mixGuard.availability

    fun setMixMode(mode: MixMode) {
        // Re-choisir F-Mix après une suspension (appareil trop lent, transitions non prêtes…) la lève ; une limite matérielle reste.
        if (mode == MixMode.FMIX) mixGuard.clearSuspension(byUser = true)
        if (mode == MixMode.FMIX && !mixGuard.isAvailable()) {
            log.w(TAG_PREF, "Transitions : passage à F-Mix REFUSÉ — indisponible sur cet appareil (${mixGuard.availability.value}).")
            return
        }
        log.i(TAG_PREF, "Transitions : ${mixMode.value.name} → ${mode.name}")
        viewModelScope.launch { settingsRepository.setMixMode(mode) }
    }

    fun setFmixIntensity(intensity: FMixIntensity) {
        log.i(TAG_PREF, "Intensité F-Mix : ${fmixIntensity.value.name} → ${intensity.name}")
        viewModelScope.launch { settingsRepository.setFmixIntensity(intensity) }
    }

    // ── Reprise de la lecture ────────────────────────────────────────────────
    //
    // Deux interrupteurs indépendants (voir Préférences › Reprise de la lecture) :
    //  - mode d'écoute (Linéaire / Shuffle / DJ IA) : activé par défaut, la répétition n'est jamais mémorisée ;
    //  - dernier morceau + position : désactivé par défaut ; le désactiver efface ce qui était enregistré.
    // Le service de lecture (FostivaServiceResume) observe ces réglages en direct : aucun redémarrage nécessaire.

    val rememberListenMode: StateFlow<Boolean> = preferences
        .map { it.rememberListenMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), true)

    val rememberLastSong: StateFlow<Boolean> = preferences
        .map { it.rememberLastSong }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    fun setRememberListenMode(enabled: Boolean) {
        log.i(TAG_PREF, "Reprise › mémoriser le mode d'écoute : ${rememberListenMode.value} → $enabled")
        viewModelScope.launch { settingsRepository.setRememberListenMode(enabled) }
    }

    fun setRememberLastSong(enabled: Boolean) {
        log.i(TAG_PREF, "Reprise › mémoriser le dernier morceau : ${rememberLastSong.value} → $enabled" + if (!enabled) " (morceau et position enregistrés effacés)" else "")
        viewModelScope.launch { settingsRepository.setRememberLastSong(enabled) }
    }

    // ── Page Audio ───────────────────────────────────────────────────────────

    /** Audio › Genres : un seul genre déplié à la fois (et tout se replie en quittant le sous-onglet). */
    val autoCollapseGenres: StateFlow<Boolean> = preferences
        .map { it.autoCollapseGenres }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), true)

    /** Audio : mémoriser les tris de chaque sous-onglet entre deux lancements. */
    val rememberSorts: StateFlow<Boolean> = preferences
        .map { it.rememberSorts }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), false)

    /** Audio : historique de recherche (30 dernières recherches réussies, affiché quand la barre est vide). */
    val searchHistoryEnabled: StateFlow<Boolean> = preferences
        .map { it.searchHistoryEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), true)

    fun setAutoCollapseGenres(enabled: Boolean) {
        log.i(TAG_PREF, "Page Audio › replier automatiquement les genres : ${autoCollapseGenres.value} → $enabled")
        viewModelScope.launch { settingsRepository.setAutoCollapseGenres(enabled) }
    }

    fun setRememberSorts(enabled: Boolean) {
        log.i(TAG_PREF, "Page Audio › mémoriser les tris : ${rememberSorts.value} → $enabled" + if (!enabled) " (tris enregistrés effacés)" else "")
        viewModelScope.launch { settingsRepository.setRememberSorts(enabled) }
    }

    fun setSearchHistoryEnabled(enabled: Boolean) {
        log.i(TAG_PREF, "Page Audio › historique de recherche : ${searchHistoryEnabled.value} → $enabled" + if (!enabled) " (historique enregistré effacé)" else "")
        viewModelScope.launch { settingsRepository.setSearchHistoryEnabled(enabled) }
    }

    /** Page Audio › « Effacer l'historique de recherche » (après confirmation dans la page). */
    fun clearSearchHistory() {
        log.i(TAG_PREF, "Page Audio › historique de recherche : effacement demandé et confirmé")
        viewModelScope.launch {
            settingsRepository.clearSearchHistory()
            log.i(TAG_PREF, "Page Audio › historique de recherche : effacé")
            _settingsToastMessage.value = UiText.res(R.string.settings_toast_search_history_cleared)
        }
    }

    // ── Bibliothèque : scan ──────────────────────────────────────────────────

    val autoScanEnabled: StateFlow<Boolean> = preferences
        .map { it.autoScanOnStart }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), true)

    fun setAutoScan(enabled: Boolean) {
        log.i(TAG_PREF, "Analyse au démarrage : ${autoScanEnabled.value} → $enabled")
        viewModelScope.launch { settingsRepository.setAutoScanOnStartup(enabled) }
    }

    /** Durée minimale (secondes) en dessous de laquelle un fichier audio est ignoré par le scan. */
    val minDurationSec: StateFlow<Int> = preferences
        .map { it.minTrackDurationSec }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), 30)

    fun setMinDurationSec(sec: Int) {
        if (sec == minDurationSec.value) return
        log.i(TAG_PREF, "Durée minimale des morceaux : ${minDurationSec.value}s → ${sec}s (appliquée au prochain scan)")
        _pendingRescan.value = true
        viewModelScope.launch { settingsRepository.setMinTrackDurationSec(sec) }
    }

    val lastScanTimestamp: StateFlow<Long> = preferences
        .map { it.lastScanTimestamp }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT_MS), 0L)

    private val _isRescanning = MutableStateFlow(libraryScanner.isScanning)
    val isRescanning: StateFlow<Boolean> = _isRescanning.asStateFlow()

    /** Progression [0..1] du scan en cours (null hors scan). */
    private val _scanProgress = MutableStateFlow<Float?>(null)
    val scanProgress: StateFlow<Float?> = _scanProgress.asStateFlow()

    /** Vrai quand un réglage qui n'agit qu'au scan (exclusions, durée minimale) a changé depuis le dernier scan. */
    private val _pendingRescan = MutableStateFlow(false)
    val pendingRescan: StateFlow<Boolean> = _pendingRescan.asStateFlow()

    private val _libraryStats = MutableStateFlow(ScanStatsSnapshot())
    val libraryStats: StateFlow<ScanStatsSnapshot> = _libraryStats.asStateFlow()

    fun refreshLibraryStats() {
        viewModelScope.launch {
            runCatching { settingsRepository.getScanStats() }
                .onSuccess { _libraryStats.value = it }
                .onFailure { log.e(TAG_LIB, "Lecture des statistiques de bibliothèque impossible", it) }
        }
    }

    fun triggerForcedRescan() {
        if (libraryScanner.isScanning) {
            log.w(TAG_LIB, "Analyse manuelle ignorée : un scan est déjà en cours.")
            return
        }
        if (!PermissionHelper.hasAudioPermission(context)) {
            log.w(TAG_LIB, "Analyse manuelle impossible : autorisation audio non accordée.")
            _settingsToastMessage.value = UiText.res(R.string.settings_toast_permission_needed_for_analysis)
            return
        }
        log.i(TAG_LIB, "Analyse manuelle demandée (forcée).")
        _isRescanning.value = true
        _pendingRescan.value = false
        libraryScanner.scan(force = true)
    }

    // ── Bibliothèque : dossiers exclus ───────────────────────────────────────

    private val _excludedFolders = MutableStateFlow<List<String>>(emptyList())
    val excludedFolders: StateFlow<List<String>> = _excludedFolders.asStateFlow()

    /** Reçoit le dossier choisi dans le sélecteur système (SAF) : il est EXCLU de la bibliothèque. */
    fun onFolderPicked(uri: Uri) {
        val path = uriToReadablePath(uri)
        if (!path.startsWith("/")) {
            log.w(TAG_LIB, "Dossier à exclure illisible, ignoré : $uri")
            _settingsToastMessage.value = UiText.res(R.string.settings_toast_folder_unidentified)
            return
        }
        if (path in _excludedFolders.value) {
            log.i(TAG_LIB, "Dossier déjà exclu : $path")
            return
        }
        val updated = _excludedFolders.value + path
        _excludedFolders.value = updated
        _pendingRescan.value = true
        log.i(TAG_LIB, "Dossier EXCLU : $path (${updated.size} au total) — appliqué au prochain scan")
        viewModelScope.launch { settingsRepository.setExcludedFolders(updated.joinToString("|")) }
    }

    fun removeExcludedFolder(path: String) {
        val updated = _excludedFolders.value.filter { it != path }
        _excludedFolders.value = updated
        _pendingRescan.value = true
        log.i(TAG_LIB, "Dossier RÉINTÉGRÉ à la bibliothèque : $path (${updated.size} exclu(s) restant(s)) — appliqué au prochain scan")
        viewModelScope.launch { settingsRepository.setExcludedFolders(updated.joinToString("|")) }
    }

    private fun uriToReadablePath(uri: Uri): String {
        val seg = uri.lastPathSegment ?: return uri.toString()
        val path = if (seg.startsWith("primary:"))
            "/storage/emulated/0/${seg.removePrefix("primary:")}"
        else
            seg.replace(":", "/").let { "/storage/$it" }
        return path.trimEnd('/')
    }

    // ── Toast (messages brefs) ───────────────────────────────────────────────

    // INTERNATIONALISATION : le message est un UiText, résolu par l'écran dans la langue courante.
    private val _settingsToastMessage = MutableStateFlow<UiText?>(null)
    val settingsToastMessage: StateFlow<UiText?> = _settingsToastMessage.asStateFlow()
    fun consumeToast() { _settingsToastMessage.value = null }

    // ── Égaliseur ─────────────────────────────────────────────────────────────

    private val _eqEnabled = MutableStateFlow(false)
    val eqEnabled: StateFlow<Boolean> = _eqEnabled.asStateFlow()

    private val _eqBands = MutableStateFlow<List<EqBand>>(emptyList())
    val eqBands: StateFlow<List<EqBand>> = _eqBands.asStateFlow()

    private val _eqPreset = MutableStateFlow("Plat")
    val eqPreset: StateFlow<String> = _eqPreset.asStateFlow()

    private fun readEqBands(): List<EqBand> = equalizerManager.getCurrentBands()
        .mapIndexed { idx, gainDb ->
            EqBand(
                index       = idx,
                frequencyHz = EqualizerManager.BAND_FREQUENCIES_HZ.getOrElse(idx) { 0 },
                gainDb      = gainDb,
            )
        }

    // ── Autorisations ─────────────────────────────────────────────────────────

    private val _permissionStatus = MutableStateFlow(currentPermissions())
    val permissionStatus: StateFlow<PermissionStatus> = _permissionStatus.asStateFlow()

    fun refreshPermissions() {
        val fresh = currentPermissions()
        if (fresh != _permissionStatus.value) {
            log.i(TAG_PERM, "État mis à jour : audio=${fresh.storage} notifications=${fresh.notifications} réseau/proximité=${fresh.localNetwork}")
        }
        _permissionStatus.value = fresh
    }

    /** Journalise un appui sur « Accorder » (ou sur le lien vers les réglages système). */
    fun logPermissionRequest(label: String) = log.i(TAG_PERM, "Demande : $label")

    private fun currentPermissions() = PermissionStatus(
        storage       = PermissionHelper.hasAudioPermission(context),
        notifications = PermissionHelper.hasNotificationPermission(context),
        localNetwork  = PermissionHelper.hasWifiPermission(context),
    )

    // ── Init ──────────────────────────────────────────────────────────────────

    init {
        log.i(TAG_NAV, "Versions : Fostiva ${AppVersion.NAME} (code ${AppVersion.CODE}) · analyse DJ IA v${AppVersion.DJ_ANALYSIS} · analyse features v${AppVersion.FEATURES_ANALYSIS} · moteur audio ${AppVersion.AUDIO_ENGINE}")
        log.i(TAG_NAV, "SettingsViewModel créé — permissions : audio=${_permissionStatus.value.storage} notifications=${_permissionStatus.value.notifications} réseau/proximité=${_permissionStatus.value.localNetwork}")

        // Dossiers exclus persistés
        viewModelScope.launch {
            settingsRepository.getExcludedFolders().collect { json ->
                _excludedFolders.value =
                    if (json.isBlank()) emptyList() else json.split("|").filter { it.isNotBlank() }
            }
        }

        // Résultats du scan : l'état « en cours » se déduit du TYPE de résultat (jamais de isScanning, qui peut être en retard)
        viewModelScope.launch {
            libraryScanner.scanResults.collect { result ->
                when (result) {
                    is ScanResult.Started -> {
                        _isRescanning.value = true
                        _scanProgress.value = null
                        _pendingRescan.value = false
                    }
                    is ScanResult.Progress -> {
                        _isRescanning.value = true
                        _scanProgress.value = result.fraction
                    }
                    is ScanResult.Completed -> {
                        _isRescanning.value = false
                        _scanProgress.value = null
                        refreshLibraryStats()
                    }
                    is ScanResult.Failed -> {
                        _isRescanning.value = false
                        _scanProgress.value = null
                        log.w(TAG_LIB, "Scan échoué : ${result.reason}")
                        _settingsToastMessage.value = UiText.res(R.string.settings_toast_analysis_failed, result.reason)
                    }
                }
            }
        }
        refreshLibraryStats()

        // État initial de l'égaliseur (préréglage lu dans le DataStore, pas dans un StateFlow pas encore alimenté)
        viewModelScope.launch {
            _eqEnabled.value = equalizerManager.isEqEnabled()
            _eqBands.value = readEqBands()
            _eqPreset.value = settingsRepository.userPreferences.first().eqPresetName
            log.i(TAG_EQ, "État initial : activé=${_eqEnabled.value} préréglage='${_eqPreset.value}' bandes=${_eqBands.value.joinToString { "${it.frequencyHz}Hz=${it.gainDb}" }}")
        }
    }

    // ── Actions égaliseur ────────────────────────────────────────────────────

    fun setEqEnabled(enabled: Boolean) {
        log.i(TAG_EQ, "Égaliseur : ${_eqEnabled.value} → $enabled")
        viewModelScope.launch {
            equalizerManager.setEnabled(enabled)
            _eqEnabled.value = enabled
            settingsRepository.setEqEnabled(enabled)
        }
    }

    fun setEqBandGain(bandIndex: Int, gainDb: Float) {
        val clamped = gainDb.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB)
        viewModelScope.launch {
            val updatedBands = _eqBands.value.map { band ->
                if (band.index == bandIndex) band.copy(gainDb = clamped) else band
            }
            _eqBands.value = updatedBands
            val newBandsArray = updatedBands.map { it.gainDb }.toFloatArray()
            equalizerManager.applyBands(newBandsArray, presetName = "Personnalisé")
            if (_eqPreset.value != "Personnalisé") {
                log.i(TAG_EQ, "Préréglage : '${_eqPreset.value}' → 'Personnalisé' (bande ${bandIndex + 1} déplacée)")
                _eqPreset.value = "Personnalisé"
                settingsRepository.setEqPreset("Personnalisé")
            }
        }
    }

    /** Fin du geste sur un curseur : une seule ligne de journal par réglage de bande (pas une par pixel). */
    fun onEqBandChangeFinished(bandIndex: Int) {
        val band = _eqBands.value.getOrNull(bandIndex) ?: return
        log.i(TAG_EQ, "Bande ${band.frequencyHz} Hz réglée à ${"%.1f".format(band.gainDb)} dB")
    }

    fun loadEqPreset(presetName: String) {
        viewModelScope.launch {
            runCatching {
                equalizerManager.applyPreset(presetName)
                _eqBands.value = readEqBands()
                log.i(TAG_EQ, "Préréglage : '${_eqPreset.value}' → '$presetName' — bandes=${_eqBands.value.joinToString { "${it.frequencyHz}Hz=${it.gainDb}" }}")
                _eqPreset.value = presetName
                settingsRepository.setEqPreset(presetName)
            }.onFailure { log.e(TAG_EQ, "Chargement du préréglage '$presetName' impossible", it) }
        }
    }

    fun getPresetNames(): List<String> = equalizerManager.getPresetNames()
}