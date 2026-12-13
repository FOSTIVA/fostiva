package com.fostiva.app.dj.transition

import android.content.Context
import android.os.StatFs
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — F-Mix : cache PCM TEMPORAIRE (cacheDir/dj_mix/pcm). Un WAV PCM16 stéréo 44,1 kHz par morceau préparé ; les temps y sont
 * exacts (voir [MixPcmDecoder]). Budget dur [DjModelConstants.MIX_CACHE_BUDGET_BYTES] ; les morceaux dont le WAV dépasserait
 * [DjModelConstants.MIX_MAX_TRACK_BYTES] ne sont pas mixés. Vidé au démarrage (fichiers d'une session précédente), à l'arrêt du service
 * et au changement de mode. Tout est journalisé (catégorie TRANSITION) pour qu'on voie la vie du cache en lisant le fichier de logs.
 */
@Singleton
class MixPcmStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logger: DjLogger,
    private val guard: MixCapabilityGuard,
) {
    class Track(
        val songId: Long,
        val file: File,
        val frames: Long,
        val sampleRate: Int,
        val durationMs: Long,
        val loudnessDb: Double,
        val rawLoudnessDb: Double,
        val appliedGainDb: Double,
        val peak: Float,
        val envelope: TrackEnvelope,
        val bytes: Long,
        val decodeMs: Long,
    ) {
        /** Profil de mix (rempli par le gestionnaire de transitions ; null tant qu'il n'a pas été calculé). */
        @Volatile var profile: MixProfile? = null
    }

    /** [track] non nul = prêt. Sinon [cancelled] ou [why] (jamais les deux nuls). */
    class Ensure(val track: Track?, val cancelled: Boolean, val why: String?)

    private val tracks = ConcurrentHashMap<Long, Track>()
    private val dir: File get() = File(context.cacheDir, "${DjModelConstants.MIX_CACHE_DIR}/pcm").apply { mkdirs() }

    init { wipeDirectory("démarrage de l'application") }

    fun get(songId: Long): Track? = tracks[songId]?.takeIf { it.file.exists() }

    fun usedBytes(): Long = tracks.values.sumOf { it.bytes }

    fun cachedIds(): Set<Long> = tracks.keys.toSet()

    /** Estimation de la taille du WAV d'un morceau de [durationMs] (PCM16 stéréo à la fréquence du cache). */
    fun estimateBytes(durationMs: Long): Long = (durationMs * DjModelConstants.MIX_PCM_RATE / 1000L) * WAV_BYTES_PER_FRAME + WAV_HEADER_BYTES

    /**
     * Garantit que [song] est décodé (bloquant : à appeler depuis le thread de travail). Refuse proprement (renvoie [Ensure.why]) si le
     * morceau est trop long, trop court, exclu par le garde, si le budget ou le stockage manquent, ou si le décodage échoue.
     */
    fun ensure(song: Song, cancel: () -> Boolean): Ensure {
        get(song.id)?.let { return Ensure(it, false, null) }
        if (song.durationMs < DjModelConstants.MIX_MIN_TRACK_MS) return Ensure(null, false, "morceau trop court (${song.durationMs / 1000}s)")
        val est = estimateBytes(song.durationMs)
        if (est > DjModelConstants.MIX_MAX_TRACK_BYTES) return Ensure(null, false, "morceau trop long pour le cache (~${est / (1024 * 1024)}Mo > ${DjModelConstants.MIX_MAX_TRACK_BYTES / (1024 * 1024)}Mo)")
        if (guard.isBlacklisted(song.id)) return Ensure(null, false, "exclu de F-Mix (plantage antérieur pendant sa préparation)")
        val used = usedBytes()
        if (used + est > DjModelConstants.MIX_CACHE_BUDGET_BYTES) {
            return Ensure(null, false, "budget du cache dépassé (${used / (1024 * 1024)}Mo utilisés + ~${est / (1024 * 1024)}Mo > ${DjModelConstants.MIX_CACHE_BUDGET_BYTES / (1024 * 1024)}Mo)")
        }
        val free = try { StatFs(dir.absolutePath).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
        if (free < est + DjModelConstants.MIX_MIN_FREE_STORAGE_BYTES / 2) return Ensure(null, false, "stockage insuffisant (${free / (1024 * 1024)}Mo libres)")

        val tmp = File(dir, "${song.id}.tmp")
        val finalFile = File(dir, "${song.id}.wav")
        tmp.delete(); finalFile.delete()
        logger.log(DjLogger.Category.TRANSITION, "CACHE décodage démarré songId=${song.id} « ${song.title} » (${song.format}, ~${est / (1024 * 1024)}Mo) — cache avant : ${used / (1024 * 1024)}Mo/${tracks.size} morceaux")
        guard.markPrepStart(listOf(song.id))
        val outcome = try {
            MixPcmDecoder.decode(context, song.filePath, tmp, cancel)
        } finally {
            guard.markPrepEnd()
        }
        if (outcome.cancelled) { tmp.delete(); logger.log(DjLogger.Category.TRANSITION, "CACHE décodage annulé songId=${song.id}"); return Ensure(null, true, null) }
        val r = outcome.result
        if (r == null) {
            tmp.delete()
            outcome.tooSlowRt?.let { guard.onDecodeTooSlow(it) }
            logger.logWarn(DjLogger.Category.TRANSITION, "CACHE décodage ÉCHEC songId=${song.id} : ${outcome.failure}")
            return Ensure(null, false, outcome.failure ?: "décodage impossible")
        }
        if (!tmp.renameTo(finalFile)) { tmp.delete(); return Ensure(null, false, "renommage du WAV impossible") }
        val t = Track(
            song.id, finalFile, r.frames, r.sampleRate, r.durationMs, r.loudnessDb, r.rawLoudnessDb, r.appliedGainDb, r.peak,
            r.envelope, finalFile.length(), r.decodeMs,
        )
        tracks[song.id] = t
        guard.onDecodeFinished(r.frames.toDouble() / r.sampleRate, r.decodeMs, song.id)
        logger.log(
            DjLogger.Category.TRANSITION,
            "CACHE décodage OK songId=${song.id} : source ${r.srcMime} ${r.srcRate}Hz/${r.srcChannels}ch${if (r.resampled) " (ré-échantillonné)" else ""} → " +
                    "${r.frames} frames = ${r.durationMs}ms EXACTES (MediaStore : ${song.durationMs}ms, écart ${r.durationMs - song.durationMs}ms) | " +
                    "décodage ${r.decodeMs}ms (${"%.1f".format(r.realtimeFactor)}× temps réel) | loudness ${"%.1f".format(r.rawLoudnessDb)}dB → gain ${"%+.1f".format(r.appliedGainDb)}dB " +
                    "(passe d'E/S ${r.gainPassMs}ms) crête=${"%.3f".format(r.peak)} | délai encodeur=${r.encoderDelay ?: "n/a"} rembourrage=${r.encoderPadding ?: "n/a"} | " +
                    "fichier ${t.bytes / 1024}Ko — cache : ${usedBytes() / (1024 * 1024)}Mo/${tracks.size} morceaux",
        )
        return Ensure(t, false, null)
    }

    /** Supprime les WAV des morceaux hors de [keep] (le morceau en cours et ceux des mixes armés/en préparation y figurent toujours). */
    fun retainOnly(keep: Set<Long>, reason: String) {
        val drop = tracks.keys.filter { it !in keep }
        if (drop.isEmpty()) return
        var freed = 0L
        for (id in drop) tracks.remove(id)?.let { freed += it.bytes; it.file.delete() }
        logger.log(DjLogger.Category.TRANSITION, "CACHE nettoyage ($reason) : ${drop.size} morceau(x) supprimé(s) ${drop}, ${freed / (1024 * 1024)}Mo libérés — reste ${usedBytes() / (1024 * 1024)}Mo/${tracks.size} morceaux")
    }

    fun clear(reason: String) { tracks.clear(); wipeDirectory(reason) }

    private fun wipeDirectory(reason: String) {
        val root = File(context.cacheDir, DjModelConstants.MIX_CACHE_DIR)
        var n = 0
        var bytes = 0L
        root.walkBottomUp().forEach { f -> if (f.isFile) { n++; bytes += f.length(); f.delete() } }
        if (n > 0) logger.log(DjLogger.Category.TRANSITION, "CACHE vidé ($reason) : $n fichier(s), ${bytes / (1024 * 1024)}Mo")
    }
}