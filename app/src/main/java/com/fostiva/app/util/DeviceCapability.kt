package com.fostiva.app.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Fostiva — Garde-fous de CAPACITÉ de l'appareil (un seul endroit pour toute l'application).
 *
 * NOUVEAU FICHIER. Principe : on ne bloque une fonction que s'il y a un VRAI risque pour le téléphone ou pour l'expérience
 * (plantage mémoire, ralentissement général, usure). Un téléphone même modeste doit garder toutes les fonctions qu'il peut tenir.
 * Quand une fonction est bloquée, l'interface l'explique avec le texte `capability_unsupported_message` (grisé + note) et le
 * choix n'est JAMAIS réécrit dans les préférences (voir la règle de MixCapabilityGuard : la garde décide de la disponibilité,
 * pas de la préférence).
 *
 * Seuils, alignés sur ceux de F-Mix ([com.fostiva.app.dj.transition.MixCapabilityGuard], « RAM faible » ou mémoire d'application
 * < [MIN_MEMORY_CLASS_MB] Mo) :
 *  - [Feature.DJ_AI_ANALYSIS] : analyse IA en arrière-plan (modèles TFLite/ONNX chargés en mémoire, décodage audio) — bloquée si
 *    l'appareil est en mode « RAM faible » ou si la mémoire allouée à l'application est trop petite ;
 *  - [Feature.SPOTLIGHTS]     : scène lumineuse animée en plein écran (mélange « écran », ≈30 images/s) — bloquée seulement
 *    sur un appareil en mode « RAM faible ».
 * F-Mix garde sa propre garde, plus fine (benchmark réel, anti-plantage, stockage) : voir MixCapabilityGuard.
 *
 * Fonction pure côté appel : [verdict] ne modifie rien, ne plante jamais (en cas de doute sur la mesure → autorisé) et met sa
 * mesure en cache. Les journaux sont écrits par les appelants (qui ont accès au logger de leur catégorie).
 */
object DeviceCapability {

    /** Mémoire d'application minimale (Mo) — même valeur que DjModelConstants.MIX_GUARD_MIN_MEMORY_CLASS_MB. */
    const val MIN_MEMORY_CLASS_MB = 96

    enum class Feature(val logName: String) {
        DJ_AI_ANALYSIS("analyse IA du DJ"),
        SPOTLIGHTS("spotlights animés"),
    }

    /** [supported] false = fonction bloquée ; [logReason] : explication en français, réservée aux journaux. */
    data class Verdict(val supported: Boolean, val logReason: String)

    private data class Snapshot(val lowRam: Boolean, val memoryClassMb: Int, val cores: Int) {
        fun describe(): String =
            "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.SDK_INT}) — RAM faible=$lowRam, mémoire application=${memoryClassMb} Mo, cœurs=$cores"
    }

    @Volatile private var cached: Snapshot? = null

    private fun snapshot(context: Context): Snapshot = cached ?: synchronized(this) {
        cached ?: try {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            Snapshot(
                lowRam = am?.isLowRamDevice == true,
                memoryClassMb = am?.memoryClass ?: 0,
                cores = Runtime.getRuntime().availableProcessors(),
            )
        } catch (_: Exception) {
            Snapshot(lowRam = false, memoryClassMb = 0, cores = Runtime.getRuntime().availableProcessors())   // mesure impossible → on autorise
        }.also { cached = it }
    }

    fun verdict(context: Context, feature: Feature): Verdict {
        val s = snapshot(context)
        val lowMemoryClass = s.memoryClassMb in 1 until MIN_MEMORY_CLASS_MB
        return when (feature) {
            Feature.DJ_AI_ANALYSIS -> when {
                s.lowRam -> Verdict(false, "appareil en mode « RAM faible » — ${s.describe()}")
                lowMemoryClass -> Verdict(false, "mémoire allouée à l'application trop faible (${s.memoryClassMb} Mo < $MIN_MEMORY_CLASS_MB Mo) — ${s.describe()}")
                else -> Verdict(true, s.describe())
            }
            Feature.SPOTLIGHTS -> when {
                s.lowRam -> Verdict(false, "appareil en mode « RAM faible » — ${s.describe()}")
                else -> Verdict(true, s.describe())
            }
        }
    }

    fun isSupported(context: Context, feature: Feature): Boolean = verdict(context, feature).supported
}