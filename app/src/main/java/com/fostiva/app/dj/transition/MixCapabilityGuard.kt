package com.fostiva.app.dj.transition

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fostiva.app.R
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.util.NotificationBranding
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Disponibilité de F-Mix sur CET appareil (affichée en sous-titre grisé dans les réglages). */
sealed class MixAvailability {
    data object Available : MixAvailability()

    /** [permanent] : vrai pour une limite matérielle ou des plantages répétés ; faux pour une suspension (réessayable par l'utilisateur). */
    data class Unavailable(
        val reason: String,
        val permanent: Boolean,
        /** Vrai si l'utilisateur peut retenter en re-choisissant F-Mix (suspension, ou désactivation due aux seuls plantages). */
        val retryable: Boolean = !permanent,
    ) : MixAvailability()
}

/**
 * Fostiva — F-Mix : garde appareil. Mieux vaut désactiver F-Mix et le dire que produire de la cacophonie ou faire planter l'application.
 *
 *  - STATIQUE (au démarrage) : appareil à très peu de RAM, mémoire d'application trop faible, stockage insuffisant pour le cache PCM ;
 *  - DYNAMIQUE : vitesse de décodage réelle (benchmark gratuit : le premier vrai décodage), transitions non prêtes à temps,
 *    thermique / économie d'énergie (préparations différées) ;
 *  - ANTI-PLANTAGE : un marqueur est posé (en écriture synchrone) avant chaque décodage/rendu ; s'il reste au prochain démarrage,
 *    le morceau fautif est exclu de F-Mix et, après [DjModelConstants.MIX_GUARD_MAX_CRASHES] plantages, F-Mix est désactivé.
 *
 * Toute décision est journalisée (catégorie TRANSITION) et, pour les bascules automatiques, signalée par une notification discrète.
 *
 * CORRECTIFS (audit de la mémorisation des réglages — « F-Mix repasse à Fondu classique ») :
 *  - la garde ne décide QUE de la disponibilité ; elle n'a jamais le droit de modifier le choix de l'utilisateur
 *    (le service ne réécrit plus le réglage : voir FostivaServiceMix) ;
 *  - le compteur de plantages OUBLIE les plantages vieux de plus de [CRASH_MEMORY_MS] (sinon deux plantages isolés,
 *    ou deux arrêts brutaux pendant une préparation, désactivaient F-Mix pour toujours) ;
 *  - choisir de nouveau F-Mix dans les réglages lève aussi une désactivation due aux plantages (compteur remis à zéro),
 *    mais jamais une limite matérielle.
 */
@Singleton
class MixCapabilityGuard @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logger: DjLogger,
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("fostiva_mix_guard", Context.MODE_PRIVATE)
    private val _availability = MutableStateFlow<MixAvailability>(MixAvailability.Available)
    val availability: StateFlow<MixAvailability> = _availability.asStateFlow()

    private val lock = Any()
    private val outcomes = ArrayDeque<Boolean>()
    private var rtEma = 0.0
    private var lastDeferLog = 0L

    /** Vrai si l'indisponibilité actuelle vient UNIQUEMENT du compteur de plantages (levable par l'utilisateur). */
    @Volatile private var crashDisabled = false

    init {
        evaluateStatic()
        recoverFromCrashMarker()
    }

    // ── Statique ─────────────────────────────────────────────────────────────────────────

    private fun evaluateStatic() {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memClass = am?.memoryClass ?: 0
        val lowRam = am?.isLowRamDevice == true
        val free = try { StatFs(context.cacheDir.absolutePath).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
        val cores = Runtime.getRuntime().availableProcessors()
        logger.log(
            DjLogger.Category.TRANSITION,
            "GARDE F-Mix : appareil ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.SDK_INT}) — RAM faible=$lowRam " +
                    "mémoire app=${memClass}Mo cœurs=$cores stockage libre=${free / (1024 * 1024)}Mo",
        )
        val reason = when {
            lowRam -> "Cet appareil dispose de très peu de mémoire (mode « RAM faible ») : F-Mix pourrait le faire ralentir ou planter."
            memClass in 1 until DjModelConstants.MIX_GUARD_MIN_MEMORY_CLASS_MB ->
                "La mémoire allouée à l'application (${memClass} Mo) est trop faible pour préparer des mixages en toute sécurité."
            free < DjModelConstants.MIX_MIN_FREE_STORAGE_BYTES ->
                "Espace de stockage insuffisant (${free / (1024 * 1024)} Mo libres) pour le cache temporaire de F-Mix."
            else -> null
        }
        if (reason != null) setUnavailable(reason, permanent = true, notify = false)
    }

    // ── Anti-plantage ────────────────────────────────────────────────────────────────────

    private fun recoverFromCrashMarker() {
        val marker = prefs.getString(KEY_MARKER, null)
        if (!marker.isNullOrBlank()) {
            val now = System.currentTimeMillis()
            val lastCrashAt = prefs.getLong(KEY_LAST_CRASH_AT, 0L)
            val previous = if (now - lastCrashAt > CRASH_MEMORY_MS) 0 else prefs.getInt(KEY_CRASHES, 0)
            val crashes = previous + 1
            val ids = marker.split(',').mapNotNull { it.toLongOrNull() }
            val black = blacklist().toMutableSet().apply { addAll(ids) }
            prefs.edit().putInt(KEY_CRASHES, crashes).putLong(KEY_LAST_CRASH_AT, now)
                .putString(KEY_BLACKLIST, black.joinToString(",")).remove(KEY_MARKER).commit()
            logger.logWarn(
                DjLogger.Category.TRANSITION,
                "GARDE F-Mix : l'application s'est arrêtée pendant la préparation d'un mix (morceaux $ids) — plantage n°$crashes ; " +
                        "ces morceaux sont exclus de F-Mix (liste noire : ${black.size})",
            )
            if (crashes >= DjModelConstants.MIX_GUARD_MAX_CRASHES) {
                crashDisabled = _availability.value is MixAvailability.Available   // une limite matérielle déjà posée reste « définitive »
                setUnavailable("F-Mix a été désactivé : l'application s'est arrêtée $crashes fois pendant la préparation des mixages.", permanent = true, notify = false, retryable = true)
            }
        }
    }

    /** À appeler AVANT un décodage/rendu : écriture synchrone, survit à un arrêt brutal du processus. */
    fun markPrepStart(songIds: List<Long>) { prefs.edit().putString(KEY_MARKER, songIds.joinToString(",")).commit() }

    fun markPrepEnd() { prefs.edit().remove(KEY_MARKER).commit() }

    private fun blacklist(): Set<Long> =
        prefs.getString(KEY_BLACKLIST, "")?.split(',')?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()

    fun isBlacklisted(songId: Long): Boolean = blacklist().contains(songId)

    // ── Dynamique ────────────────────────────────────────────────────────────────────────

    /** Vitesse de décodage observée (secondes d'audio par seconde) : sert de benchmark, sans test artificiel. */
    fun onDecodeFinished(audioSeconds: Double, wallMs: Long, songId: Long) {
        if (wallMs <= 0) return
        val rt = audioSeconds / (wallMs / 1000.0)
        synchronized(lock) { rtEma = if (rtEma == 0.0) rt else 0.5 * rtEma + 0.5 * rt }
        val ema = synchronized(lock) { rtEma }
        val slow = ema < DjModelConstants.MIX_GUARD_SLOW_DECODE_RT
        logger.log(
            DjLogger.Category.TRANSITION,
            "GARDE F-Mix : décodage songId=$songId ${"%.0f".format(audioSeconds)}s d'audio en ${wallMs}ms = ${"%.1f".format(rt)}× le temps réel " +
                    "(moyenne ${"%.1f".format(ema)}×)${if (slow) " — appareil LENT" else ""}",
        )
        if (ema < DjModelConstants.MIX_GUARD_ABORT_DECODE_RT) {
            setUnavailable(
                "Cet appareil décode trop lentement (${"%.1f".format(ema)}× le temps réel) pour préparer des mixages sans accroc : retour au fondu classique.",
                permanent = false, notify = true,
            )
        }
    }

    /** Un décodage a été abandonné parce qu'il était trop lent en cours de route. */
    fun onDecodeTooSlow(rt: Double) {
        setUnavailable(
            "Cet appareil décode trop lentement (${"%.1f".format(rt)}× le temps réel) pour préparer des mixages sans accroc : retour au fondu classique.",
            permanent = false, notify = true,
        )
    }

    /** [onTime] = le mix était prêt quand la lecture en a eu besoin. */
    fun recordTransitionOutcome(onTime: Boolean, label: String) {
        val misses: Int
        synchronized(lock) {
            outcomes.addLast(onTime)
            while (outcomes.size > DjModelConstants.MIX_GUARD_DEADLINE_WINDOW) outcomes.removeFirst()
            misses = outcomes.count { !it }
        }
        logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : transition $label ${if (onTime) "prête à temps" else "NON PRÊTE à temps"} (échecs récents $misses/${DjModelConstants.MIX_GUARD_DEADLINE_WINDOW})")
        if (misses >= DjModelConstants.MIX_GUARD_DEADLINE_MAX_MISSES) {
            setUnavailable(
                "F-Mix suspendu : $misses transitions sur les ${DjModelConstants.MIX_GUARD_DEADLINE_WINDOW} dernières n'étaient pas prêtes à temps. Retour au fondu classique.",
                permanent = false, notify = true,
            )
        }
    }

    /** null = on peut préparer maintenant ; sinon la raison du report (thermique, économie d'énergie, zone sacrée). */
    fun deferReason(): String? {
        val why = when {
            MixLoadGate.hot -> "zone sacrée (${MixLoadGate.reason()})"
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true -> "mode économie d'énergie actif"
            Build.VERSION.SDK_INT >= 29 &&
                    ((context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE ->
                "appareil trop chaud"
            else -> null
        }
        if (why != null) {
            val now = System.currentTimeMillis()
            if (now - lastDeferLog > 30_000L) { lastDeferLog = now; logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : préparation différée — $why") }
        }
        return why
    }

    // ── Décisions ────────────────────────────────────────────────────────────────────────

    fun isAvailable(): Boolean = _availability.value is MixAvailability.Available

    /** L'utilisateur choisit de nouveau F-Mix : on lève une suspension réessayable (jamais une limite permanente). */
    fun clearSuspension(byUser: Boolean = false) {
        val cur = _availability.value
        // [byUser] : seul un choix EXPLICITE dans les réglages lève une désactivation due aux plantages (le service, lui,
        // appelle sans argument à chaque lancement : il ne doit jamais contourner l'anti-plantage).
        if (byUser && cur is MixAvailability.Unavailable && cur.permanent && crashDisabled) {
            // Désactivation due aux plantages seuls : le choix explicite de l'utilisateur donne une nouvelle chance (liste noire conservée).
            crashDisabled = false
            prefs.edit().putInt(KEY_CRASHES, 0).commit()
            synchronized(lock) { outcomes.clear(); rtEma = 0.0 }
            _availability.value = MixAvailability.Available
            logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : désactivation due aux plantages levée par l'utilisateur (compteur remis à zéro, liste noire conservée)")
            return
        }
        if (cur is MixAvailability.Unavailable && !cur.permanent) {
            synchronized(lock) { outcomes.clear(); rtEma = 0.0 }
            _availability.value = MixAvailability.Available
            logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : suspension levée par l'utilisateur (statistiques remises à zéro)")
        }
    }

    private fun setUnavailable(reason: String, permanent: Boolean, notify: Boolean, retryable: Boolean = !permanent) {
        val prev = _availability.value
        if (prev is MixAvailability.Unavailable && prev.permanent) return
        if (prev is MixAvailability.Unavailable && prev.reason == reason) return
        _availability.value = MixAvailability.Unavailable(reason, permanent, retryable)
        logger.logWarn(DjLogger.Category.TRANSITION, "GARDE F-Mix : F-Mix INDISPONIBLE (${if (permanent) "définitif" else "suspendu"}) — $reason")
        if (notify) notifyUser(LocaleManager.wrap(context).getString(R.string.notification_fmix_paused_title), reason)
    }

    /** Notification discrète (canal à faible importance, disparaît seule). Sans effet si les notifications sont refusées. */
    private fun notifyUser(title: String, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, LocaleManager.wrap(context).getString(R.string.notification_channel_fmix_name), NotificationManager.IMPORTANCE_LOW))
            }
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : notifications désactivées — message visible dans les réglages uniquement")
                return
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(30_000L)
            // Habillage commun : icône « Fo », couleur de marque et icône de l'application en grande icône.
            NotificationBranding.apply(builder, context)
            nm.notify(NOTIFICATION_ID, builder.build())
            logger.log(DjLogger.Category.TRANSITION, "GARDE F-Mix : notification affichée — « $title » : $text")
        } catch (e: Exception) {
            logger.logWarn(DjLogger.Category.TRANSITION, "GARDE F-Mix : notification impossible (${e.javaClass.simpleName})")
        }
    }

    companion object {
        private const val KEY_MARKER = "prep_marker"
        private const val KEY_CRASHES = "crash_count"
        private const val KEY_LAST_CRASH_AT = "last_crash_at"
        /** Un plantage de plus de 7 jours n'est plus compté. */
        private const val CRASH_MEMORY_MS = 7L * 24 * 60 * 60 * 1000
        private const val KEY_BLACKLIST = "blacklist"
        private const val CHANNEL_ID = "fostiva_mix_info"
        private const val NOTIFICATION_ID = 7731
    }
}