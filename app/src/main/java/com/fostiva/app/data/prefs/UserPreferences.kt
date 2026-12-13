package com.fostiva.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fostiva.app.data.model.AiDjAnalysisMode
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "fostiva_user_prefs")

/**
 * Fostiva — Préférences utilisateur (DataStore `fostiva_user_prefs`) : UNIQUE source de vérité des réglages.
 *
 * AUDIT DE LA MÉMORISATION (voir journal Préférences) :
 *  - les anciennes clés `shuffle_mode`, `repeat_mode`, `playback_speed` et `last_speaker_id` n'étaient ni lues ni écrites
 *    par personne (code mort) : supprimées. La répétition n'est volontairement PAS mémorisée ;
 *  - le réglage « Transitions » n'est plus JAMAIS réécrit par le moteur audio (voir FostivaServiceMix) : seul l'utilisateur
 *    le change ; un repli de F-Mix sur le fondu classique est temporaire et ne touche pas au choix mémorisé ;
 *  - nouveaux réglages : reprise de la lecture (mode d'écoute, dernier morceau), genres repliés automatiquement,
 *    mémorisation des tris.
 * (Les autres petits fichiers SharedPreferences — langue, minuteur, garde F-Mix… — gardent un rôle technique propre.)
 */
@Singleton
class UserPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val store = context.dataStore

    private object Keys {
        // ── Reprise de la lecture (Préférences › Reprise de la lecture) ──
        val REMEMBER_LISTEN_MODE  = booleanPreferencesKey("remember_listen_mode")
        val REMEMBER_LAST_SONG    = booleanPreferencesKey("remember_last_song")
        val LAST_LISTEN_MODE      = stringPreferencesKey("last_listen_mode")
        val LAST_SONG_ID          = longPreferencesKey("last_song_id")
        val LAST_POSITION_MS      = longPreferencesKey("last_position_ms")
        // ── Page Audio (Préférences › Apparence › Page Audio) ──
        val AUTO_COLLAPSE_GENRES  = booleanPreferencesKey("auto_collapse_genres")
        val REMEMBER_SORTS        = booleanPreferencesKey("remember_sorts")
        val SORTS_STORED          = stringPreferencesKey("sorts_stored")
        // AJOUT — historique de recherche de la page Audio (voir ui/audio/SearchHistory.kt)
        val SEARCH_HISTORY_ENABLED = booleanPreferencesKey("search_history_enabled")
        val SEARCH_HISTORY_STORED  = stringPreferencesKey("search_history_stored")
        // AJOUT — « Outils externes » : lien optionnel vers un site tiers. Absent / 0 = désactivé ; sinon = date (ms) du
        // consentement de l'utilisateur (une seule clé : l'état ET la preuve du moment où il a accepté).
        val EXTERNAL_TOOLS_CONSENT_AT = longPreferencesKey("external_tools_consent_at")
        val EQ_ENABLED            = booleanPreferencesKey("eq_enabled")
        val EQ_PRESET_NAME        = stringPreferencesKey("eq_preset_name")
        val EQ_BANDS_JSON         = stringPreferencesKey("eq_bands_json")
        val BACKGROUND_MODE       = stringPreferencesKey("background_mode")
        // AJOUT — spotlights (faisceaux) de la scène animée de la page Lecture sans pochette : désactivés par défaut.
        val SHOW_SPOTLIGHTS       = booleanPreferencesKey("show_spotlights")
        val WALLPAPER_PATH        = stringPreferencesKey("wallpaper_path")
        val WALLPAPER_VEIL        = floatPreferencesKey("wallpaper_veil")
        val WALLPAPER_BLUR        = floatPreferencesKey("wallpaper_blur")
        val CONFIRM_BEFORE_DELETE = booleanPreferencesKey("confirm_before_delete")
        val THEME_MODE            = stringPreferencesKey("theme_mode")
        // AJOUT — couleurs : false (défaut) = palette Fostiva ; true = couleurs du téléphone (Material You, Android 12+).
        val USE_SYSTEM_COLORS     = booleanPreferencesKey("use_system_colors")
        val AUTO_SCAN             = booleanPreferencesKey("auto_scan")
        val LAST_SCAN_TIMESTAMP   = longPreferencesKey("last_scan_timestamp")
        val SMART_SHUFFLE_ENABLED = booleanPreferencesKey("smart_shuffle_enabled")
        val DJ_CHARGING_ANALYSIS  = booleanPreferencesKey("dj_charging_analysis")
        val ONBOARDING_DONE       = booleanPreferencesKey("onboarding_done")
        val EXCLUDED_FOLDERS_JSON = stringPreferencesKey("excluded_folders_json")
        val MIN_TRACK_DURATION_SEC = intPreferencesKey("min_track_duration_sec")
        val AI_DJ_ANALYSIS_MODE   = stringPreferencesKey("ai_dj_analysis_mode")
        val MIX_MODE              = stringPreferencesKey("mix_mode")
        val FMIX_INTENSITY        = stringPreferencesKey("fmix_intensity")
        // ── Bannière de mise à jour (hors ligne : voir util/UpdateReminder) ──
        val UPDATE_SNOOZED_UNTIL  = longPreferencesKey("update_snoozed_until")
        val UPDATE_UP_TO_DATE_AT  = longPreferencesKey("update_up_to_date_at")
        // ── Accord Notube (preuve LOCALE : jamais envoyée) ──
        val NOTUBE_CONSENT_VERSION = intPreferencesKey("notube_consent_version")
        val NOTUBE_CONSENT_AT      = longPreferencesKey("notube_consent_at")
        val NOTUBE_CONSENT_APP     = stringPreferencesKey("notube_consent_app_version")
        // ── Tutoriels (voir tutorial/TutorialController) ──
        // Chapitres déjà vus : « identifiant=révision;identifiant=révision ». Position d'un parcours interrompu : « NIVEAU|ids|chapitre|étape ».
        val TUTORIAL_SEEN         = stringPreferencesKey("tutorial_seen")
        val TUTORIAL_RESUME       = stringPreferencesKey("tutorial_resume")
    }

    object Defaults {
        /** Mémoriser le mode d'écoute (Linéaire / Shuffle / DJ IA) : activé par défaut. */
        const val REMEMBER_LISTEN_MODE = true
        /** Mémoriser le dernier morceau (et sa position) pour la reprise au ▶ : désactivé par défaut. */
        const val REMEMBER_LAST_SONG   = false
        /** Mode d'écoute de départ tant que rien n'a été mémorisé. */
        val LISTEN_MODE               = ShuffleMode.OFF
        /** Un seul genre déplié à la fois dans Audio › Genres : activé par défaut. */
        const val AUTO_COLLAPSE_GENRES = true
        /** Mémoriser les tris de la page Audio entre deux lancements : désactivé par défaut. */
        const val REMEMBER_SORTS      = false
        const val SEARCH_HISTORY_ENABLED = true
        const val EQ_ENABLED          = false
        const val EQ_PRESET_NAME      = "Plat"
        const val EQ_BANDS_JSON       = "0.0,0.0,0.0,0.0,0.0"
        val BACKGROUND_MODE           = BackgroundMode.DYNAMIC_FULL
        /** Faisceaux (spotlights) qui balayent l'écran dans la scène sans pochette : DÉSACTIVÉS par défaut (peuvent donner la nausée). */
        const val SHOW_SPOTLIGHTS     = false
        /** Intensité du voile de lisibilité posé sur le fond personnalisé (0 = aucun, 1 = opaque). */
        const val WALLPAPER_VEIL      = 0.55f
        const val WALLPAPER_VEIL_MIN  = 0.20f
        const val WALLPAPER_VEIL_MAX  = 0.90f
        /** Niveau de flou du fond personnalisé (0 = image nette, par défaut ; 1 = flou maximal, soit [WALLPAPER_BLUR_MAX_RADIUS_DP]). */
        const val WALLPAPER_BLUR      = 0f
        const val WALLPAPER_BLUR_MIN  = 0f
        const val WALLPAPER_BLUR_MAX  = 1f
        /** Rayon de flou (dp) atteint quand le curseur est au maximum. */
        const val WALLPAPER_BLUR_MAX_RADIUS_DP = 40f
        const val CONFIRM_BEFORE_DELETE = true
        val THEME_MODE                = ThemeMode.SYSTEM
        /** Couleurs du système (Material You) : désactivées par défaut → la palette Fostiva est appliquée partout. */
        const val USE_SYSTEM_COLORS   = false
        /** Durée minimale d'un morceau pour entrer dans la bibliothèque (valeur historique du scanner : 30 s). */
        const val MIN_TRACK_DURATION_SEC = 30
        const val MIN_TRACK_DURATION_MAX_SEC = 120
        const val AUTO_SCAN           = true
        const val SMART_SHUFFLE_ENABLED = true
        /** Analyse du DJ pendant la charge (relance automatique par le système) : activée par défaut. */
        const val DJ_CHARGING_ANALYSIS  = true
        /** Offre du tour de l'application (premier lancement) déjà répondue : « Tour rapide », « Tour complet » ou « Plus tard ». */
        const val ONBOARDING_DONE     = false
        val AI_DJ_ANALYSIS_MODE       = AiDjAnalysisMode.BACKGROUND_ALWAYS
        val MIX_MODE                  = MixMode.CLASSIC
        val FMIX_INTENSITY            = FMixIntensity.NORMAL
    }

    // ── Reprise de la lecture ─────────────────────────────────────────
    /** Réglage : mémoriser le mode d'écoute (Linéaire / Shuffle / DJ IA). La répétition n'est volontairement JAMAIS mémorisée. */
    val rememberListenMode: Flow<Boolean> = store.data.map { it[Keys.REMEMBER_LISTEN_MODE] ?: Defaults.REMEMBER_LISTEN_MODE }
    /** Réglage : mémoriser le dernier morceau + sa position pour que ▶ reprenne là où on s'était arrêté. */
    val rememberLastSong: Flow<Boolean>   = store.data.map { it[Keys.REMEMBER_LAST_SONG] ?: Defaults.REMEMBER_LAST_SONG }
    /** Dernier mode d'écoute mémorisé (valeur par défaut tant qu'aucun n'a été enregistré). */
    val lastListenMode: Flow<ShuffleMode> = store.data.map { prefs ->
        prefs[Keys.LAST_LISTEN_MODE]?.let { runCatching { ShuffleMode.valueOf(it) }.getOrNull() } ?: Defaults.LISTEN_MODE
    }
    // ── Page Audio ────────────────────────────────────────────────────
    val autoCollapseGenres: Flow<Boolean> = store.data.map { it[Keys.AUTO_COLLAPSE_GENRES] ?: Defaults.AUTO_COLLAPSE_GENRES }
    val rememberSorts: Flow<Boolean>      = store.data.map { it[Keys.REMEMBER_SORTS] ?: Defaults.REMEMBER_SORTS }
    /** Tris mémorisés (texte compact, voir AudioViewModel) ; vide = aucun. */
    val sortsStored: Flow<String>         = store.data.map { it[Keys.SORTS_STORED] ?: "" }
    /** Historique de recherche : activé par défaut (Préférences › Apparence › Page Audio). */
    val searchHistoryEnabled: Flow<Boolean> = store.data.map { it[Keys.SEARCH_HISTORY_ENABLED] ?: Defaults.SEARCH_HISTORY_ENABLED }
    /** Historique de recherche mémorisé (texte compact, voir SearchHistoryCodec) ; vide = aucun. */
    val searchHistoryStored: Flow<String>   = store.data.map { it[Keys.SEARCH_HISTORY_STORED] ?: "" }
    // ── Outils externes ───────────────────────────────────────────────
    /** Date (ms) du consentement au lien externe ; 0 = désactivé (valeur par défaut). */
    val externalToolsConsentAt: Flow<Long>  = store.data.map { it[Keys.EXTERNAL_TOOLS_CONSENT_AT] ?: 0L }
    val eqEnabled: Flow<Boolean>     = store.data.map { it[Keys.EQ_ENABLED] ?: Defaults.EQ_ENABLED }
    val eqPresetName: Flow<String>   = store.data.map { it[Keys.EQ_PRESET_NAME] ?: Defaults.EQ_PRESET_NAME }
    val eqBandsJson: Flow<String>    = store.data.map { it[Keys.EQ_BANDS_JSON] ?: Defaults.EQ_BANDS_JSON }
    /** Fond de la page Lecture et du widget (voir [BackgroundMode]). */
    val backgroundMode: Flow<BackgroundMode> = store.data.map { BackgroundMode.fromStored(it[Keys.BACKGROUND_MODE]) }
    /** Faisceaux (spotlights) de la scène animée sans pochette (page Lecture). Les autres éléments de la scène restent toujours actifs. */
    val showSpotlights: Flow<Boolean> = store.data.map { it[Keys.SHOW_SPOTLIGHTS] ?: Defaults.SHOW_SPOTLIGHTS }
    /** Chemin du fond d'écran personnalisé (copie privée dans le stockage de l'app) ; null = aucun → fond de base. */
    val wallpaperPath: Flow<String?> = store.data.map { prefs -> prefs[Keys.WALLPAPER_PATH]?.takeIf { it.isNotBlank() } }
    val wallpaperVeil: Flow<Float> = store.data.map { (it[Keys.WALLPAPER_VEIL] ?: Defaults.WALLPAPER_VEIL).coerceIn(Defaults.WALLPAPER_VEIL_MIN, Defaults.WALLPAPER_VEIL_MAX) }
    val wallpaperBlur: Flow<Float> = store.data.map { (it[Keys.WALLPAPER_BLUR] ?: Defaults.WALLPAPER_BLUR).coerceIn(Defaults.WALLPAPER_BLUR_MIN, Defaults.WALLPAPER_BLUR_MAX) }
    /** Page de confirmation Fostiva avant suppression de fichiers audio (la confirmation d'Android reste toujours affichée). */
    val confirmBeforeDelete: Flow<Boolean> = store.data.map { it[Keys.CONFIRM_BEFORE_DELETE] ?: Defaults.CONFIRM_BEFORE_DELETE }
    /** Thème de l'application (Système / Clair / Sombre) — appliqué par FostivaApp et SplashActivity. */
    val themeMode: Flow<ThemeMode>   = store.data.map { prefs -> prefs[Keys.THEME_MODE]?.let { ThemeMode.fromStored(it) } ?: Defaults.THEME_MODE }
    /** Couleurs du téléphone (Material You) au lieu de la palette Fostiva — appliqué par FostivaTheme. */
    val useSystemColors: Flow<Boolean> = store.data.map { it[Keys.USE_SYSTEM_COLORS] ?: Defaults.USE_SYSTEM_COLORS }
    /** Durée minimale (secondes) des morceaux scannés — réellement appliquée par MediaStoreScanner. */
    val minTrackDurationSec: Flow<Int> = store.data.map { (it[Keys.MIN_TRACK_DURATION_SEC] ?: Defaults.MIN_TRACK_DURATION_SEC).coerceIn(0, Defaults.MIN_TRACK_DURATION_MAX_SEC) }
    val autoScan: Flow<Boolean>      = store.data.map { it[Keys.AUTO_SCAN] ?: Defaults.AUTO_SCAN }
    val lastScanTimestamp: Flow<Long> = store.data.map { it[Keys.LAST_SCAN_TIMESTAMP] ?: 0L }
    /** Préférences › DJ : continuer l'analyse de la bibliothèque quand le téléphone est en charge (même application fermée). */
    val djChargingAnalysis: Flow<Boolean> = store.data.map { it[Keys.DJ_CHARGING_ANALYSIS] ?: Defaults.DJ_CHARGING_ANALYSIS }
    val smartShuffleEnabled: Flow<Boolean> = store.data.map { it[Keys.SMART_SHUFFLE_ENABLED] ?: Defaults.SMART_SHUFFLE_ENABLED }
    /** Vrai une fois l'offre du tour de l'application répondue (drapeau historique `onboarding_done`, désormais utilisé par les tutoriels). */
    val onboardingDone: Flow<Boolean> = store.data.map { it[Keys.ONBOARDING_DONE] ?: Defaults.ONBOARDING_DONE }
    /** Tutoriels : chapitres vus (voir [Keys.TUTORIAL_SEEN]) et position du parcours interrompu (vide = aucun). */
    val tutorialSeen: Flow<String>   = store.data.map { it[Keys.TUTORIAL_SEEN] ?: "" }
    val tutorialResume: Flow<String> = store.data.map { it[Keys.TUTORIAL_RESUME] ?: "" }
    // Dossiers exclus de la bibliothèque (séparés par « | »). Il n'existe plus de « dossiers inclus » :
    // le scan explore tout le stockage, seule l'exclusion est configurable.
    val excludedFoldersJson: Flow<String> = store.data.map { it[Keys.EXCLUDED_FOLDERS_JSON] ?: "" }
    val lastSongId: Flow<Long>       = store.data.map { it[Keys.LAST_SONG_ID] ?: -1L }
    val lastPositionMs: Flow<Long>   = store.data.map { it[Keys.LAST_POSITION_MS] ?: 0L }
    /** Transitions entre les morceaux : sans / fondu classique (défaut, le plus sûr) / F-Mix (mixage DJ en mode DJ IA). */
    val mixMode: Flow<MixMode>       = store.data.map { prefs -> prefs[Keys.MIX_MODE]?.let { MixMode.fromStored(it) } ?: Defaults.MIX_MODE }
    /** Audace du F-Mix (visible dans les réglages seulement si le mode est F-Mix). */
    val fmixIntensity: Flow<FMixIntensity> = store.data.map { prefs -> prefs[Keys.FMIX_INTENSITY]?.let { FMixIntensity.fromStored(it) } ?: Defaults.FMIX_INTENSITY }
    // ── Bannière de mise à jour ───────────────────────────────────────
    /** Horodatage (ms) avant lequel la bannière ne réapparaît pas (« Plus tard » = lendemain). 0 = aucun report. */
    val updateSnoozedUntil: Flow<Long> = store.data.map { it[Keys.UPDATE_SNOOZED_UNTIL] ?: 0L }
    /** Horodatage (ms) du dernier « Je suis à jour » : repart de zéro le décompte des 20 jours. 0 = jamais touché. */
    val updateUpToDateAt: Flow<Long>   = store.data.map { it[Keys.UPDATE_UP_TO_DATE_AT] ?: 0L }
    // ── Accord Notube ─────────────────────────────────────────────────
    /** Version du texte des conditions acceptées (0 = jamais accepté). Si le texte change, la version augmente et l'accord est redemandé. */
    val notubeConsentVersion: Flow<Int> = store.data.map { it[Keys.NOTUBE_CONSENT_VERSION] ?: 0 }
    /** Date/heure (ms) de l'acceptation des conditions Notube (0 = jamais). */
    val notubeConsentAt: Flow<Long>     = store.data.map { it[Keys.NOTUBE_CONSENT_AT] ?: 0L }
    val aiDjAnalysisMode: Flow<AiDjAnalysisMode> = store.data.map { prefs ->
        prefs[Keys.AI_DJ_ANALYSIS_MODE]?.let { runCatching { AiDjAnalysisMode.valueOf(it) }.getOrNull() }
            ?: Defaults.AI_DJ_ANALYSIS_MODE
    }

    suspend fun setRememberListenMode(enabled: Boolean)   = store.edit { it[Keys.REMEMBER_LISTEN_MODE] = enabled }
    /** Désactiver la mémorisation EFFACE aussitôt le morceau et la position déjà enregistrés (rien ne traîne). */
    suspend fun setRememberLastSong(enabled: Boolean)     = store.edit {
        it[Keys.REMEMBER_LAST_SONG] = enabled
        if (!enabled) { it.remove(Keys.LAST_SONG_ID); it.remove(Keys.LAST_POSITION_MS) }
    }
    suspend fun setLastListenMode(mode: ShuffleMode)      = store.edit { it[Keys.LAST_LISTEN_MODE] = mode.name }
    suspend fun setAutoCollapseGenres(enabled: Boolean)   = store.edit { it[Keys.AUTO_COLLAPSE_GENRES] = enabled }
    /** Désactiver la mémorisation EFFACE aussitôt les tris enregistrés. */
    suspend fun setRememberSorts(enabled: Boolean)        = store.edit {
        it[Keys.REMEMBER_SORTS] = enabled
        if (!enabled) it.remove(Keys.SORTS_STORED)
    }
    suspend fun setSortsStored(encoded: String)           = store.edit { if (encoded.isBlank()) it.remove(Keys.SORTS_STORED) else it[Keys.SORTS_STORED] = encoded }
    /** Désactiver l'historique de recherche l'EFFACE aussitôt. */
    suspend fun setSearchHistoryEnabled(enabled: Boolean) = store.edit {
        it[Keys.SEARCH_HISTORY_ENABLED] = enabled
        if (!enabled) it.remove(Keys.SEARCH_HISTORY_STORED)
    }
    /** Modifie l'historique de recherche de façon ATOMIQUE (lecture + écriture dans la même transaction DataStore). */
    suspend fun updateSearchHistory(transform: (String) -> String) = store.edit {
        val updated = transform(it[Keys.SEARCH_HISTORY_STORED] ?: "")
        if (updated.isBlank()) it.remove(Keys.SEARCH_HISTORY_STORED) else it[Keys.SEARCH_HISTORY_STORED] = updated
    }
    suspend fun clearSearchHistory() = store.edit { it.remove(Keys.SEARCH_HISTORY_STORED) }
    /** Active (consentement daté de maintenant) ou retire (désactive) le lien « Outils externes ». */
    suspend fun setExternalToolsConsent(granted: Boolean) = store.edit {
        if (granted) it[Keys.EXTERNAL_TOOLS_CONSENT_AT] = System.currentTimeMillis() else it.remove(Keys.EXTERNAL_TOOLS_CONSENT_AT)
    }
    suspend fun setEqEnabled(enabled: Boolean)            = store.edit { it[Keys.EQ_ENABLED] = enabled }
    suspend fun setEqPreset(name: String, bandsJson: String) = store.edit { it[Keys.EQ_PRESET_NAME] = name; it[Keys.EQ_BANDS_JSON] = bandsJson }
    suspend fun setBackgroundMode(mode: BackgroundMode)  = store.edit { it[Keys.BACKGROUND_MODE] = mode.name }
    suspend fun setShowSpotlights(enabled: Boolean)      = store.edit { it[Keys.SHOW_SPOTLIGHTS] = enabled }
    suspend fun setWallpaperPath(path: String?)          = store.edit { if (path.isNullOrBlank()) it.remove(Keys.WALLPAPER_PATH) else it[Keys.WALLPAPER_PATH] = path }
    suspend fun setWallpaperVeil(veil: Float)            = store.edit { it[Keys.WALLPAPER_VEIL] = veil.coerceIn(Defaults.WALLPAPER_VEIL_MIN, Defaults.WALLPAPER_VEIL_MAX) }
    suspend fun setWallpaperBlur(blur: Float)            = store.edit { it[Keys.WALLPAPER_BLUR] = blur.coerceIn(Defaults.WALLPAPER_BLUR_MIN, Defaults.WALLPAPER_BLUR_MAX) }
    suspend fun setConfirmBeforeDelete(enabled: Boolean) = store.edit { it[Keys.CONFIRM_BEFORE_DELETE] = enabled }
    suspend fun setThemeMode(mode: ThemeMode)             = store.edit { it[Keys.THEME_MODE] = mode.name }
    suspend fun setUseSystemColors(enabled: Boolean)      = store.edit { it[Keys.USE_SYSTEM_COLORS] = enabled }
    suspend fun setMinTrackDurationSec(sec: Int)          = store.edit { it[Keys.MIN_TRACK_DURATION_SEC] = sec.coerceIn(0, Defaults.MIN_TRACK_DURATION_MAX_SEC) }
    suspend fun setAutoScan(enabled: Boolean)             = store.edit { it[Keys.AUTO_SCAN] = enabled }
    suspend fun setLastScanTimestamp(timestamp: Long)     = store.edit { it[Keys.LAST_SCAN_TIMESTAMP] = timestamp }
    suspend fun setSmartShuffleEnabled(enabled: Boolean)  = store.edit { it[Keys.SMART_SHUFFLE_ENABLED] = enabled }
    suspend fun setDjChargingAnalysis(enabled: Boolean)   = store.edit { it[Keys.DJ_CHARGING_ANALYSIS] = enabled }
    suspend fun setLastPlaybackPosition(songId: Long, positionMs: Long) = store.edit { it[Keys.LAST_SONG_ID] = songId; it[Keys.LAST_POSITION_MS] = positionMs.coerceAtLeast(0L) }
    suspend fun setOnboardingDone()                       = store.edit { it[Keys.ONBOARDING_DONE] = true }
    suspend fun setExcludedFolders(foldersJson: String)   = store.edit { it[Keys.EXCLUDED_FOLDERS_JSON] = foldersJson }
    suspend fun setAiDjAnalysisMode(mode: AiDjAnalysisMode) = store.edit { it[Keys.AI_DJ_ANALYSIS_MODE] = mode.name }
    suspend fun setMixMode(mode: MixMode)                 = store.edit { it[Keys.MIX_MODE] = mode.name }
    suspend fun setFmixIntensity(i: FMixIntensity)        = store.edit { it[Keys.FMIX_INTENSITY] = i.name }
    suspend fun setUpdateSnoozedUntil(untilMs: Long)      = store.edit { it[Keys.UPDATE_SNOOZED_UNTIL] = untilMs }
    /** « Je suis à jour » : repart de zéro le décompte et efface tout report en cours. */
    suspend fun confirmUpToDate(nowMs: Long)              = store.edit { it[Keys.UPDATE_UP_TO_DATE_AT] = nowMs; it.remove(Keys.UPDATE_SNOOZED_UNTIL) }
    /** Enregistre la PREUVE locale de l'accord aux conditions Notube : version du texte, date/heure, version de l'application. */
    suspend fun setNotubeConsent(termsVersion: Int, atMs: Long, appVersion: String) = store.edit {
        it[Keys.NOTUBE_CONSENT_VERSION] = termsVersion
        it[Keys.NOTUBE_CONSENT_AT]      = atMs
        it[Keys.NOTUBE_CONSENT_APP]     = appVersion
    }

    /** Tutoriels : met à jour la liste des chapitres vus (lecture-transformation-écriture atomique). */
    suspend fun updateTutorialSeen(transform: (String) -> String) = store.edit {
        val updated = transform(it[Keys.TUTORIAL_SEEN] ?: "")
        if (updated.isBlank()) it.remove(Keys.TUTORIAL_SEEN) else it[Keys.TUTORIAL_SEEN] = updated
    }

    /** Tutoriels : mémorise la position d'un parcours interrompu (chaîne vide = effacer). */
    suspend fun setTutorialResume(encoded: String) = store.edit {
        if (encoded.isBlank()) it.remove(Keys.TUTORIAL_RESUME) else it[Keys.TUTORIAL_RESUME] = encoded
    }
}