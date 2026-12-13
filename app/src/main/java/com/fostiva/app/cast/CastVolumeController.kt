package com.fostiva.app.cast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.fostiva.app.R
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.i18n.LocaleManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — CastVolumeController v2
 *
 * Pendant une diffusion (enceinte, groupe, ou entrée Aux d'un Port), les TOUCHES VOLUME
 * du téléphone règlent le volume de la cible Sonos (le volume du groupe pour un groupe,
 * celui de l'enceinte sinon) — et non celui du téléphone, qui est muet de toute façon.
 *
 * DEUX CHEMINS COMPLÉMENTAIRES
 *  1. Application au premier plan : MainActivity.dispatchKeyEvent() appelle [onVolumeKey] et
 *     consomme la touche (le panneau de volume du téléphone n'apparaît pas ; un petit message
 *     « Enceinte · 23 % » le remplace). Chemin fiable, indépendant de la version d'Android.
 *  2. Application en arrière-plan / écran verrouillé : la MediaSession « volume distant » est
 *     inopérante sur Android 12+ (le système exige une route MediaRouter2, voir
 *     issuetracker 201546605). On écoute donc VOLUME_CHANGED_ACTION : tant que la diffusion est
 *     active, le volume média du téléphone est posé sur un « point d'ancrage » (mi-course) ;
 *     chaque écart par rapport à l'ancre = une pression de touche (haut/bas), traduite en pas de
 *     volume Sonos, puis le volume du téléphone est remis sur l'ancre (il y a donc toujours de la
 *     marge dans les deux sens). Le volume d'origine du téléphone est restauré en fin de diffusion.
 *     Ce chemin dépend d'un broadcast non documenté : le nombre de broadcasts reçus est loggé
 *     pour vérification.
 *
 * v2 — PLUS DE SAUT DE VOLUME SUR LE TÉLÉPHONE AU DÉBUT D'UN CAST : l'ancre des touches volume est le volume actuel
 *   (borné à [1, max-1]) au lieu de max/2 ; le volume média n'est modifié que s'il valait 0 ou le maximum (±1 cran).
 *
 * v2 — MOINS DE TRAFIC VERS L'ENCEINTE, PLUS DE PAS PERDUS
 *  - Avant : un appui arrivant PENDANT l'envoi du précédent ne relançait aucun worker (son pas restait en attente
 *    jusqu'à l'appui suivant). Maintenant le worker boucle tant qu'il reste des pas.
 *  - Les ordres de volume sont SÉRIALISÉS (un seul en vol) et ne partent jamais pendant qu'un changement de morceau
 *    est en cours ([setBusyProvider]) : Sonos recevait sinon SetVolume/SnapshotGroupVolume au moment exact où il
 *    chargeait le flux (SetAVTransportURI/Play) — cause plausible du petit accroc rare (non prouvée par le log).
 *  - SnapshotGroupVolume une seule fois par rafale (au lieu de 2 requêtes par pas) ; la relecture des volumes des
 *    membres ([SpeakerDiscoveryService.refreshVolumes]) est regroupée 1,2 s après le DERNIER pas.
 *
 * Le volume est calculé localement (valeur lue une fois, mise en cache 10 s) et envoyé par
 * rafales regroupées toutes les 120 ms : un appui long ne noie pas l'enceinte de requêtes.
 */
@Singleton
class CastVolumeController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val upnpController: UPnPController,
    private val discovery: SpeakerDiscoveryService,
    private val djLogger: com.fostiva.app.dj.util.DjLogger,
) {
    /** Cible du volume : enceinte seule, ou groupe (coordinateur + IP de tous les membres). */
    data class VolumeTarget(
        val coordinator: Speaker,
        val isGroup    : Boolean,
        val groupId    : String?,
        val memberIps  : List<String>,
    )

    private val TAG    = "CastVolume"
    private val netLog = CastLog(djLogger, TAG)
    private val scope  = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main   = Handler(Looper.getMainLooper())

    @Volatile private var targetProvider: (() -> VolumeTarget?)? = null
    fun setTargetProvider(p: () -> VolumeTarget?) { targetProvider = p }

    /** v2 : true pendant un changement de morceau côté enceinte (les ordres de volume attendent la fin). */
    @Volatile private var busyProvider: (() -> Boolean)? = null
    fun setBusyProvider(p: () -> Boolean) { busyProvider = p }
    private val applyLock = Mutex()
    private var refreshJob: Job? = null

    /** true si une diffusion est active (les touches volume doivent alors être détournées). */
    fun isActive(): Boolean = targetProvider?.invoke() != null

    // ── Pas de volume ─────────────────────────────────────────────────

    private val pendingSteps = AtomicInteger(0)
    private var worker: Job? = null
    @Volatile private var cachedKey = ""
    @Volatile private var cachedVolume = -1
    @Volatile private var cachedAt = 0L
    private var toast: Toast? = null

    /**
     * Une pression de touche : [direction] = +1 (volume +) ou -1 (volume -).
     * @return true si la touche est consommée (diffusion active), false sinon.
     */
    fun onVolumeKey(direction: Int): Boolean {
        targetProvider?.invoke() ?: return false
        pendingSteps.addAndGet(direction)
        if (worker?.isActive != true) {
            worker = scope.launch {
                // Boucle : les appuis arrivés pendant l'envoi sont appliqués dans la foulée (plus de pas perdus).
                while (true) {
                    delay(BATCH_MS)
                    var waited = 0L
                    while (busyProvider?.invoke() == true && waited < BUSY_MAX_WAIT_MS) { delay(150); waited += 150 }
                    if (waited > 0) netLog.d(TAG, "Volume : attente de ${waited}ms (changement de morceau en cours côté enceinte)")
                    val steps = pendingSteps.getAndSet(0)
                    if (steps == 0) break
                    // Cible relue à chaque tour (le groupe a pu changer pendant l'attente)
                    val target = targetProvider?.invoke() ?: break
                    applyLock.withLock { apply(target, steps) }
                }
            }
        }
        return true
    }

    private suspend fun apply(target: VolumeTarget, steps: Int) {
        val c   = target.coordinator
        val key = "${c.id}|${target.isGroup}"
        val now = System.currentTimeMillis()
        val localized = LocaleManager.wrap(context)
        val label = if (target.isGroup) localized.getString(R.string.cast_volume_group_label) else c.name

        val current = if (key == cachedKey && cachedVolume >= 0 && now - cachedAt < CACHE_MS) {
            cachedVolume
        } else {
            val read = if (target.isGroup) upnpController.getGroupVolume(c.ipAddress, c.port, snapshot = true)
            else upnpController.getVolume(c.ipAddress, c.port)
            read ?: run {
                netLog.w(TAG, "Touche volume : volume de '$label' illisible (enceinte injoignable ?) — ignorée")
                return
            }
        }

        val newVolume = (current + steps * STEP).coerceIn(0, 100)
        netLog.i(TAG, "Touche volume ($steps pas) : '$label' $current% → $newVolume% (groupe=${target.isGroup})")

        if (target.isGroup) {
            // snapshot=false : les ratios ont été figés à la lecture du volume (cache vide) ; pas de requête de plus par pas
            if (upnpController.setGroupVolume(c.ipAddress, c.port, newVolume, snapshot = false)) {
                discovery.updateGroupVolume(target.groupId, newVolume / 100f)
                scheduleMembersRefresh(target.memberIps)
            }
        } else {
            upnpController.setVolume(c.ipAddress, c.port, newVolume)
            discovery.updateSpeakerVolume(c.ipAddress, newVolume)
        }
        cachedKey = key; cachedVolume = newVolume; cachedAt = System.currentTimeMillis()
        showToast(localized.getString(R.string.cast_volume_toast, label, newVolume))
    }

    /** Relit les volumes des membres UNE fois, 1,2 s après le dernier pas (et non à chaque pression). */
    private fun scheduleMembersRefresh(ips: List<String>) {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(REFRESH_DELAY_MS)
            discovery.refreshVolumes(ips)
        }
    }

    private fun showToast(text: String) {
        main.post {
            runCatching {
                toast?.cancel()
                toast = Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).also { it.show() }
            }
        }
    }

    // ── Chemin arrière-plan : point d'ancrage + VOLUME_CHANGED_ACTION ─

    private var receiver: BroadcastReceiver? = null
    private var anchor = -1
    private var savedStreamVolume = -1
    @Volatile private var ignoreUntil = 0L
    private var broadcastsSeen = 0

    private fun audio() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** À appeler quand une diffusion démarre (idempotent). */
    fun activate() {
        if (receiver != null) return
        try {
            val am  = audio()
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            savedStreamVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            // v2 : l'ancre est le volume ACTUEL du téléphone (avant : max/2 → le curseur de volume sautait à chaque début de cast).
            // Il faut seulement de la marge dans les deux sens (une pression ↑/↓ doit changer la valeur) : on borne à [1, max-1].
            anchor = savedStreamVolume.coerceIn(1, (max - 1).coerceAtLeast(1))
            ignoreUntil = System.currentTimeMillis() + IGNORE_MS
            if (anchor != savedStreamVolume) am.setStreamVolume(AudioManager.STREAM_MUSIC, anchor, 0)   // seul cas de saut : volume 0 ou maximum (±1 cran)

            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action != VOLUME_CHANGED_ACTION) return
                    if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
                    val v = intent.getIntExtra(EXTRA_STREAM_VALUE, -1)
                    broadcastsSeen++
                    if (broadcastsSeen <= 5) netLog.i(TAG, "VOLUME_CHANGED_ACTION reçu #$broadcastsSeen : volume média=$v (ancre=$anchor)")
                    if (System.currentTimeMillis() < ignoreUntil || v < 0 || v == anchor) return
                    val dir = if (v > anchor) 1 else -1
                    ignoreUntil = System.currentTimeMillis() + IGNORE_MS
                    runCatching { audio().setStreamVolume(AudioManager.STREAM_MUSIC, anchor, 0) }
                    onVolumeKey(dir)
                }
            }
            ContextCompat.registerReceiver(context, r, IntentFilter(VOLUME_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiver = r
            broadcastsSeen = 0
            netLog.i(TAG, "Touches volume détournées vers la cible Sonos : volume média du téléphone $savedStreamVolume → ancre $anchor/$max")
        } catch (e: Exception) {
            receiver = null
            netLog.w(TAG, "Détournement des touches en arrière-plan impossible : ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** À appeler quand la diffusion s'arrête : restaure le volume média d'origine du téléphone. */
    fun deactivate() {
        val r = receiver ?: return
        runCatching { context.unregisterReceiver(r) }
        receiver = null
        pendingSteps.set(0)
        runCatching {
            if (savedStreamVolume >= 0) {
                ignoreUntil = System.currentTimeMillis() + IGNORE_MS
                audio().setStreamVolume(AudioManager.STREAM_MUSIC, savedStreamVolume, 0)
            }
        }
        netLog.i(TAG, "Touches volume rendues au téléphone : volume média restauré à $savedStreamVolume (broadcasts reçus pendant la diffusion : $broadcastsSeen)")
        savedStreamVolume = -1
        cachedKey = ""
    }

    private companion object {
        const val STEP      = 4          // % de volume Sonos par pression
        const val BATCH_MS  = 120L
        const val CACHE_MS  = 10_000L
        const val IGNORE_MS = 400L
        const val BUSY_MAX_WAIT_MS = 3_000L
        const val REFRESH_DELAY_MS = 1_200L
        const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE     = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_STREAM_VALUE    = "android.media.EXTRA_VOLUME_STREAM_VALUE"
    }
}