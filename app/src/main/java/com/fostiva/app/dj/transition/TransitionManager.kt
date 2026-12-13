package com.fostiva.app.dj.transition

import android.os.Process
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.analysis.MoodThemeTags
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

enum class MixStatus { READY, PENDING, FAILED, UNKNOWN }

/**
 * Fostiva — F-Mix : orchestrateur des ponts pré-rendus (un seul worker basse priorité pour tout le travail lourd).
 *
 * Pour un couple (A, B) : décodage exact de A puis de B ([MixPcmStore]) → profils ([MixProfileAnalyzer]) → plan
 * ([TransitionPlanner]) → rendu + contrôles ([TransitionRenderer]) → [PreparedTransition]. À chaque étape : annulation coopérative
 * (skip, réordonnancement), attente de la « zone sacrée » ([MixLoadGate]) et du garde appareil ([MixCapabilityGuard]), journalisation.
 * Si quelque chose échoue ou si le plan est « aucun mix », le statut est FAILED et la lecture applique simplement le fondu classique.
 */
@Singleton
class TransitionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: MixPcmStore,
    private val planner: TransitionPlanner,
    private val renderer: TransitionRenderer,
    private val guard: MixCapabilityGuard,
    private val featuresRepository: DjFeaturesRepository,
    private val logger: DjLogger,
) {
    private class Entry(
        @Volatile var status: MixStatus,
        @Volatile var prepared: PreparedTransition? = null,
        @Volatile var failedAt: Long = 0L,
        @Volatile var reason: String = "",
        val requestedAt: Long = System.currentTimeMillis(),
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var keepIds: Set<Long> = emptySet()
    @Volatile private var generation = 0

    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "fostiva-mix-worker").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private fun key(a: Long, b: Long) = "$a>$b"
    private val bridgeDir: File get() = File(context.cacheDir, "${DjModelConstants.MIX_CACHE_DIR}/bridge").apply { mkdirs() }

    // ── API lecture ─────────────────────────────────────────────────────────────────────

    fun status(a: Long, b: Long): MixStatus {
        val e = entries[key(a, b)] ?: return MixStatus.UNKNOWN
        if (e.status == MixStatus.FAILED && System.currentTimeMillis() - e.failedAt > DjModelConstants.MIX_FAILURE_RETRY_MS) {
            entries.remove(key(a, b)); return MixStatus.UNKNOWN
        }
        return e.status
    }

    fun failureReason(a: Long, b: Long): String = entries[key(a, b)]?.reason.orEmpty()

    /** Récupère le pont prêt (une seule fois). Les WAV restent protégés par [updateWindow] tant que le lecteur en a besoin. */
    fun consume(a: Long, b: Long): PreparedTransition? {
        val e = entries[key(a, b)] ?: return null
        if (e.status != MixStatus.READY) return null
        return e.prepared?.takeIf { it.bridgeFile.exists() && it.fileA.exists() && it.fileB.exists() }
    }

    /** Le lecteur a fini avec ce pont : on le retire et on libère le fichier du pont. */
    fun release(a: Long, b: Long, reason: String) {
        val e = entries.remove(key(a, b)) ?: return
        e.prepared?.bridgeFile?.let { if (it.delete()) logger.log(DjLogger.Category.TRANSITION, "CACHE pont supprimé (${a}→${b}, $reason)") }
    }

    // ── API préparation ─────────────────────────────────────────────────────────────────

    /**
     * Demande la préparation du pont (a → b). Idempotent. [keep] = morceaux à ne surtout pas évincer du cache ; [validKeys] n'est pas
     * nécessaire ici : l'appelant utilise [updateWindow] pour dire quels couples restent utiles.
     */
    fun requestPrepare(a: Song, b: Song, intensity: FMixIntensity) {
        val k = key(a.id, b.id)
        val cur = entries[k]
        if (cur != null && (cur.status == MixStatus.READY || cur.status == MixStatus.PENDING)) return
        if (cur != null && cur.status == MixStatus.FAILED && System.currentTimeMillis() - cur.failedAt < DjModelConstants.MIX_FAILURE_RETRY_MS) return
        if (!guard.isAvailable()) { markFailed(k, "F-Mix indisponible sur cet appareil"); return }
        entries[k] = Entry(MixStatus.PENDING)
        cancelled.remove(k)
        val gen = generation
        logger.log(DjLogger.Category.TRANSITION, "PRÉPARATION demandée ${a.id}→${b.id} « ${a.title} » → « ${b.title} » (intensité ${intensity.name}, cache ${store.usedBytes() / (1024 * 1024)}Mo)")
        jobs[k] = scope.launch {
            try {
                delay(DjModelConstants.MIX_SKIP_DEBOUNCE_MS)
                prepare(k, a, b, intensity, gen)
            } catch (e: CancellationException) {
                logger.log(DjLogger.Category.TRANSITION, "PRÉPARATION ${a.id}→${b.id} annulée")
                entries.remove(k)
            } catch (e: Throwable) {
                logger.logError(DjLogger.Category.TRANSITION, "PRÉPARATION ${a.id}→${b.id} : exception", e)
                markFailed(k, "exception ${e.javaClass.simpleName}")
            } finally {
                jobs.remove(k)
            }
        }
    }

    /**
     * Le lecteur dit ce qui reste utile : [keep] = morceaux à garder dans le cache (en cours + armés + à venir), [validKeys] = couples
     * (a→b) encore pertinents. Tout le reste est annulé / supprimé (skip, réordonnancement, ajout…).
     */
    fun updateWindow(keep: Set<Long>, validKeys: Set<String>, reason: String) {
        keepIds = keep
        for ((k, j) in jobs) if (k !in validKeys) { cancelled.add(k); j.cancel(); logger.log(DjLogger.Category.TRANSITION, "PRÉPARATION $k annulée ($reason : hors fenêtre)") }
        for ((k, e) in entries) if (k !in validKeys && e.status != MixStatus.PENDING) {
            entries.remove(k)
            e.prepared?.bridgeFile?.delete()
        }
        store.retainOnly(keep, reason)
    }

    fun pairKey(a: Long, b: Long): String = key(a, b)

    fun wavFileOf(songId: Long): File? = store.get(songId)?.file

    fun discardPending(reason: String) {
        generation++
        var n = 0
        for ((k, j) in jobs) { cancelled.add(k); j.cancel(); n++ }
        for ((k, e) in entries) if (e.status == MixStatus.PENDING) entries.remove(k)
        if (n > 0) logger.log(DjLogger.Category.TRANSITION, "PRÉPARATIONS en cours annulées ($reason) : $n")
    }

    fun clearAll(reason: String) {
        discardPending(reason)
        for ((_, e) in entries) e.prepared?.bridgeFile?.delete()
        entries.clear()
        store.clear(reason)
    }

    // ── Travail de fond ─────────────────────────────────────────────────────────────────

    private fun markFailed(k: String, reason: String) {
        val e = entries[k] ?: Entry(MixStatus.FAILED).also { entries[k] = it }
        e.status = MixStatus.FAILED; e.reason = reason; e.failedAt = System.currentTimeMillis(); e.prepared = null
        logger.logWarn(DjLogger.Category.TRANSITION, "PRÉPARATION $k : ÉCHEC — $reason (le lecteur appliquera le fondu classique)")
    }

    private suspend fun prepare(k: String, a: Song, b: Song, intensity: FMixIntensity, gen: Int) {
        val label = "${a.id}→${b.id}"
        val isCancelled = { cancelled.contains(k) || gen != generation }
        val t0 = System.currentTimeMillis()

        // 1) Pas en zone sacrée, pas sur un téléphone chaud / en économie d'énergie.
        var waited = 0L
        while (true) {
            if (isCancelled()) throw CancellationException("annulé pendant l'attente")
            val why = guard.deferReason() ?: break
            delay(2_000L); waited += 2_000L
            if (waited > 10 * 60_000L) { markFailed(k, "préparation différée trop longtemps ($why)"); return }
        }
        if (!guard.isAvailable()) { markFailed(k, "F-Mix indisponible sur cet appareil"); return }

        // 2) Décodage exact de A puis B.
        val ea = store.ensure(a, isCancelled)
        if (ea.cancelled) throw CancellationException("annulé")
        val ta = ea.track ?: run { markFailed(k, "A : ${ea.why}"); return }
        val tDecA = System.currentTimeMillis() - t0
        val eb = store.ensure(b, isCancelled)
        if (eb.cancelled) throw CancellationException("annulé")
        val tb = eb.track ?: run { markFailed(k, "B : ${eb.why}"); return }
        val tDec = System.currentTimeMillis() - t0

        // 3) Profils (grille, tonalité locale, voix) — sur les WAV exacts.
        guard.markPrepStart(listOf(a.id, b.id))
        try {
            val pa = profileOf(a, ta)
            if (isCancelled()) throw CancellationException("annulé")
            val pb = profileOf(b, tb)
            val tProf = System.currentTimeMillis() - t0

            // 4) Plan.
            val plan = planner.plan(pa, pb, intensity, label)
            if (!plan.isRenderable) { markFailed(k, "aucun mix : ${plan.reason}"); return }

            // 5) Rendu + contrôles.
            if (isCancelled()) throw CancellationException("annulé")
            val out = File(bridgeDir, "bridge_${a.id}_${b.id}.wav")
            out.delete()
            val prepared = WavFile(ta.file).use { wa ->
                WavFile(tb.file).use { wb ->
                    renderer.render(plan, pa, pb, wa, wb, out, isCancelled, label)
                }
            }
            if (isCancelled()) { out.delete(); throw CancellationException("annulé") }
            if (prepared == null) { out.delete(); markFailed(k, "rendu refusé par les contrôles"); return }
            entries[k]?.let { it.prepared = prepared; it.status = MixStatus.READY; it.reason = "" }
                ?: run { entries[k] = Entry(MixStatus.READY, prepared) }
            logger.log(
                DjLogger.Category.TRANSITION,
                "PRÉPARATION $label : PRÊTE en ${System.currentTimeMillis() - t0}ms [attente zone calme ${waited}ms, décodage A ${tDecA}ms, +B ${tDec - tDecA}ms, " +
                        "profils ${tProf - tDec}ms, plan+rendu ${System.currentTimeMillis() - t0 - tProf}ms (rendu ${prepared.renderMs}ms)] — ${plan.mode.name}, pont ${prepared.bridgeMs}ms, " +
                        "cache ${store.usedBytes() / (1024 * 1024)}Mo/${store.cachedIds().size} morceaux",
            )
        } finally {
            guard.markPrepEnd()
        }
    }

    /** Profil du morceau (mémoïsé dans [MixPcmStore.Track.profile]) + une ligne de log détaillée. */
    private suspend fun profileOf(song: Song, t: MixPcmStore.Track): MixProfile {
        t.profile?.let { return it }
        val voice = try {
            MoodThemeTags.parse(featuresRepository.getBySongId(song.id)?.instrumentJson)["voice"]
        } catch (_: Exception) { null }
        val p = WavFile(t.file).use { MixProfileAnalyzer.analyze(song.id, it, t.envelope, t.loudnessDb, t.peak, t.appliedGainDb, voice) }
        t.profile = p
        logger.log(
            DjLogger.Category.TRANSITION,
            "PROFIL songId=${song.id} « ${song.title} » en ${p.analysisMs}ms : durée exacte=${p.durationMs}ms loudness=${"%.1f".format(p.loudnessDb)}dB " +
                    "voix=${p.voice?.let { "%.2f".format(it) } ?: "n/a"} | FIN ${describe(p.tail)} tonalité=${p.tailKey} | DÉBUT ${describe(p.head)} tonalité=${p.headKey}",
        )
        return p
    }

    private fun describe(a: BeatAnalysis?): String =
        if (a == null) "grille=aucune"
        else "bpm=${"%.2f".format(a.bpm)} conf=${"%.2f".format(a.confidence)} bande=${a.usedBand} 1erTemps=${a.firstBeatMs.toLong()}ms " +
                "temps1(phase=${a.downbeatPhase} force=${"%.2f".format(a.downbeatStrength)}) audible=[${a.audibleStartMs.toLong()}..${a.audibleEndMs.toLong()}]ms"
}