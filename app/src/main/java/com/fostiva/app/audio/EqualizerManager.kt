package com.fostiva.app.audio

import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Gestionnaire d'égaliseur v2 (RÉÉCRIT — EQ LOGICIEL)
 *
 * ════════════════════════════════════════════════════════════════════
 * Pourquoi la réécriture (voir BiquadEqDsp pour l'analyse complète)
 * ════════════════════════════════════════════════════════════════════
 * L'ancienne version pilotait un android.media.audiofx.Equalizer attaché via
 * onAudioSessionIdChanged — callback que media3 n'émet jamais pour l'ID de session
 * initial : l'EQ n'a donc JAMAIS été créé. Et un EQ matériel n'aurait de toute façon
 * pas pu agir sur Sonos/UPnP (fichier brut servi à l'enceinte).
 *
 * Maintenant :
 *  - [audioProcessor] est branché dans le DefaultAudioSink d'ExoPlayer (téléphone,
 *    Bluetooth, DJ IA, linéaire…), voir FostivaMediaService.initPlayer ;
 *  - [settings] (StateFlow) est observé par CastBridge : un changement d'EQ pendant
 *    une diffusion Sonos/UPnP déclenche un nouveau rendu (EqCastRenderer).
 *
 * L'API publique utilisée par SettingsViewModel / EqualizerController est INCHANGÉE
 * (setEnabled, applyBands, applyPreset, getCurrentBands, isEqEnabled, getPresetNames,
 * BAND_FREQUENCIES_HZ, BUILT_IN_PRESETS) — seuls attachToSession()/reattach() (qui
 * n'avaient aucun effet réel) disparaissent.
 *
 * Les préférences sont restaurées automatiquement à la création du singleton (plus
 * besoin d'un appel externe, et plus de course entre création de l'EQ et restauration).
 */
@Singleton
class EqualizerManager @Inject constructor(
    private val userPreferences: UserPreferences,
    private val djLogger: DjLogger,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    companion object {
        const val BAND_COUNT = BiquadEqDsp.BAND_COUNT
        val BAND_FREQUENCIES_HZ = intArrayOf(60, 230, 910, 3_600, 14_000)

        val BUILT_IN_PRESETS: Map<String, FloatArray> = linkedMapOf(
            "Plat"       to floatArrayOf( 0f,  0f,  0f,  0f,  0f),
            "Bass Boost" to floatArrayOf( 6f,  4f,  0f,  0f,  0f),
            "Treble"     to floatArrayOf( 0f,  0f,  0f,  3f,  6f),
            "Vocal"      to floatArrayOf(-2f,  0f,  4f,  4f,  0f),
            "Classique"  to floatArrayOf( 4f,  2f, -2f,  0f,  4f),
        )
        private const val MAX_GAIN_DB = 15f
    }

    private fun log(msg: String) = djLogger.log(DjLogger.Category.EQUALIZER, msg)

    /** Processeur audio à brancher dans le DefaultAudioSink (une seule instance pour toute l'app). */
    val audioProcessor = EqAudioProcessor { log(it) }

    private val _settings = MutableStateFlow(EqSettings.FLAT)

    /** Réglages courants (enabled + 5 gains dB). Observé par CastBridge. */
    val settings: StateFlow<EqSettings> = _settings.asStateFlow()

    init {
        log("=== EqualizerManager créé — EQ LOGICIEL (AudioProcessor ExoPlayer + pré-rendu Sonos/UPnP) — restauration des préférences… ===")
        appScope.launch { restoreFromPreferences() }
    }

    // ── Restauration ──────────────────────────────────────────────────

    suspend fun restoreFromPreferences() {
        val enabled = userPreferences.eqEnabled.first()
        val preset  = userPreferences.eqPresetName.first()
        val bands   = parseBandsJson(userPreferences.eqBandsJson.first())
        push(EqSettings(enabled, bands, preset), "restauré depuis les préférences")
    }

    // ── Activation ────────────────────────────────────────────────────

    suspend fun setEnabled(enabled: Boolean) {
        userPreferences.setEqEnabled(enabled)
        val cur = _settings.value
        push(EqSettings(enabled, cur.bandsDb, cur.presetName), "setEnabled($enabled)")
    }

    fun isEqEnabled(): Boolean = _settings.value.enabled

    // ── Bandes ────────────────────────────────────────────────────────

    suspend fun applyBands(bands: FloatArray, presetName: String = "Personnalisé") {
        require(bands.size == BAND_COUNT)
        val clamped = FloatArray(BAND_COUNT) { bands[it].coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB) }
        userPreferences.setEqPreset(presetName, bandsToJson(clamped))
        push(EqSettings(_settings.value.enabled, clamped, presetName), "applyBands(preset='$presetName')")
    }

    suspend fun applyPreset(name: String) {
        val bands = BUILT_IN_PRESETS[name] ?: BUILT_IN_PRESETS.getValue("Plat")
        applyBands(bands, name)
    }

    fun getCurrentBands(): FloatArray = _settings.value.bandsDb
    fun getPresetNames(): List<String> = BUILT_IN_PRESETS.keys.toList()

    /** Compat : l'ancien EQ matériel avait un release(). Rien à libérer ici. */
    fun release() = log("EqualizerManager.release() — rien à libérer (EQ logiciel)")

    // ── Interne ───────────────────────────────────────────────────────

    private fun push(s: EqSettings, reason: String) {
        val previous = _settings.value
        _settings.value = s
        audioProcessor.setSettings(s)
        log(
            "EQ réglages appliqués ($reason) : ${s.describe()} " +
                    "(avant: ${previous.describe()}) — pris en compte au prochain buffer audio local ; " +
                    "diffusion Sonos/UPnP : nouveau rendu si une diffusion est en cours",
        )
    }

    private fun bandsToJson(bands: FloatArray): String =
        bands.joinToString(",") { String.format(Locale.US, "%s", it) }

    private fun parseBandsJson(json: String): FloatArray {
        if (json.isBlank()) return FloatArray(BAND_COUNT)
        val parts = json.split(",")
        return FloatArray(BAND_COUNT) { i ->
            (parts.getOrNull(i)?.trim()?.toFloatOrNull() ?: 0f).coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB)
        }
    }
}