package com.fostiva.app.dj.session

import android.content.Context
import com.fostiva.app.dj.stats.SessionConfig
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : réglages de la fenêtre roulante / du tampon de prédictions (NOUVEAU).
 */
object DjLookaheadConfig {
    /** Nombre de morceaux de la séance dont on moyenne les caractéristiques (jouées + prédites). */
    const val WINDOW_SIZE = 10

    /** Nombre de morceaux prédits à l'avance (tampon caché ; l'UI n'en montre qu'un). */
    const val LOOKAHEAD_SIZE = 5

    /** Profondeur de la recherche en faisceau PAR prédiction (1 = glouton). La chaîne de 5 prédictions fait déjà du multi-pas. */
    const val PLANNER_DEPTH = 2

    /**
     * Un morceau quitté avant [EARLY_SKIP_MAX_LISTEN_MS] ET avant [EARLY_SKIP_MAX_RATIO] de sa durée
     * (sans fin naturelle) est un REJET : il est retiré de la fenêtre, car il ne représente pas la
     * tendance que l'utilisateur veut écouter.
     */
    const val EARLY_SKIP_MAX_LISTEN_MS = 30_000L
    const val EARLY_SKIP_MAX_RATIO = 0.5f

    /**
     * Poids de récence dans la moyenne roulante : un morceau d'âge k (0 = le plus récent) pèse RECENCY_DECAY^k.
     * 0.88 sur 10 morceaux : poids 1.00, .88, .77, .68, .60, .53, .46, .41, .36, .32 (demi-vie ≈ 5.4 morceaux).
     * Les 3 plus récents font ~44 % de la moyenne (le choix reste PROCHE de ce qui joue), les 3 plus anciens
     * encore ~18 % (il garde le MOOD GÉNÉRAL de la séance). 1.0 = moyenne simple.
     */
    const val RECENCY_DECAY = 0.88f

    // ── v4 : CONTEXTE DE SÉANCE > ce que l'utilisateur écoute en ce moment ─────────────────────────
    // Constat : le profil de choix ne regardait que les 10 derniers morceaux, avec une forte pondération de récence (les 3 derniers
    // = ~44 %) : le DJ IA suivait de trop près les derniers morceaux (et leurs prédictions chaînées) et dérivait vite, sans garder
    // le fil de la séance. Désormais le profil est un MÉLANGE : le contexte de la séance entière (jusqu'à SESSION_CONTEXT_SIZE
    // morceaux, quasi à égalité) pèse SESSION_CONTEXT_WEIGHT, les WINDOW_SIZE derniers (RECENCY_DECAY) le reste. Séance courte
    // (≤ WINDOW_SIZE morceaux) : comportement inchangé.
    /** Nombre de morceaux de la séance en cours (jouées + prédites) pris dans le contexte de séance. */
    const val SESSION_CONTEXT_SIZE = 40
    /** Décroissance LENTE du contexte (demi-vie ≈ 23 morceaux) : toute la séance compte presque à égalité. */
    const val SESSION_CONTEXT_DECAY = 0.95f
    /** Part du profil (embedding, mood, énergie, valence, danceability, styles, instruments) venant du contexte de séance ; le reste vient des derniers morceaux. */
    const val SESSION_CONTEXT_WEIGHT = 0.50f

    // ── v5 : ALLÈGEMENT LÉGER de l'influence de l'historique (changement de style volontaire) ───────
    // Constat : un utilisateur de longue date d'un style (ex. afrobeat) qui lance volontairement un autre morceau (ex. Ed Sheeran
    // entraînant) voyait le DJ le ramener vers son style habituel. La cause n'est PAS la personnalisation apprise (6 poids génériques,
    // sans notion de genre) mais le CONTEXTE DE SÉANCE : à 0,60 et décroissance 0,97, un seul morceau d'un autre style ne pesait que ~10 %
    // du profil. Ajustements volontairement légers (le fil de la séance est conservé) : poids du contexte 0,60 → 0,50, décroissance
    // 0,97 → 0,95 (demi-vie ≈ 23 → ≈ 14 morceaux), boost d'enchaînement 0,06 → 0,05 ; plafond de personnalisation 0,12 → 0,10
    // (voir DjModelConstants). Effet : un morceau d'un autre style pèse ~12 % du profil au lieu de ~10 %, trois morceaux ~30 % au lieu de ~24 %.

    // ── Apprentissage des enchaînements choisis par l'utilisateur (voir UserSequenceModel) ──
    /** Boost MAXIMAL (additif sur le score final ≈ 1.0) : fait pencher la balance, ne l'emporte pas sur un écart net. v4 : 0,10 → 0,06 (préférences moins agressives face au contexte de séance). */
    const val MAX_SEQUENCE_BOOST = 0.05f
    /** Force ajoutée à chaque confirmation (0.5 → 1er ajout = demi-boost, 2e = boost plein). */
    const val SEQUENCE_CONFIRM_STEP = 0.5f
    /** Demi-vie (jours) : un enchaînement non renouvelé perd la moitié de sa force tous les 120 jours. */
    const val SEQUENCE_HALF_LIFE_DAYS = 120.0
}

/**
 * Fostiva — DJ IA : chronologie PURE de la séance d'écoute (NOUVEAU — sans dépendance Android, testable).
 *
 * Une séance = écoute continue ; une pause > [gapMs] (par défaut [SessionConfig.SESSION_GAP_MS] = 20 min,
 * la même définition que la page Statistiques) démarre une NOUVELLE séance : la chronologie est vidée,
 * donc la fenêtre ne contient JAMAIS un morceau d'une séance précédente. Au début d'une séance la fenêtre
 * grandit : 1 morceau, puis 2, … jusqu'à [DjLookaheadConfig.WINDOW_SIZE].
 */
class SessionTimeline(
    private val gapMs: Long = SessionConfig.SESSION_GAP_MS,
    private val maxKept: Int = 80,
) {
    data class Entry(val songId: Long, val startedAtMs: Long)

    private val entries = ArrayList<Entry>()
    var lastActivityMs: Long = 0L
        private set

    /** @return true si ce morceau ouvre une NOUVELLE séance (première écoute, ou pause > gapMs). */
    fun onSongStarted(songId: Long, nowMs: Long): Boolean {
        val newSession = entries.isEmpty() || (nowMs - lastActivityMs) > gapMs
        if (newSession) entries.clear()
        entries.add(Entry(songId, nowMs))
        while (entries.size > maxKept) entries.removeAt(0)
        lastActivityMs = nowMs
        return newSession
    }

    /**
     * Clôture d'un morceau. Un REJET précoce (voir [DjLookaheadConfig]) est retiré de la chronologie.
     * @return true si l'entrée a été retirée.
     */
    fun onTrackClosed(songId: Long, listenedMs: Long, durationMs: Long, naturalEnd: Boolean, nowMs: Long): Boolean {
        lastActivityMs = nowMs
        if (naturalEnd) return false
        val ratio = if (durationMs > 0) listenedMs.toFloat() / durationMs.toFloat() else 1f
        val early = listenedMs < DjLookaheadConfig.EARLY_SKIP_MAX_LISTEN_MS && ratio < DjLookaheadConfig.EARLY_SKIP_MAX_RATIO
        if (!early) return false
        val idx = entries.indexOfLast { it.songId == songId }
        if (idx < 0) return false
        entries.removeAt(idx)
        return true
    }

    /** Tous les morceaux de la séance, du plus ancien au plus récent. */
    fun all(): List<Long> = entries.map { it.songId }

    /** Les [n] derniers morceaux de la séance (moins s'il y en a moins), du plus ancien au plus récent. */
    fun window(n: Int): List<Long> = entries.takeLast(n).map { it.songId }

    fun size(): Int = entries.size

    fun clear() { entries.clear() }

    fun exportCsv(): String = entries.joinToString(";") { "${it.songId}:${it.startedAtMs}" }

    fun importCsv(csv: String, lastActivity: Long) {
        entries.clear()
        csv.split(";").forEach { part ->
            val p = part.split(":")
            val id = p.getOrNull(0)?.toLongOrNull(); val ts = p.getOrNull(1)?.toLongOrNull()
            if (id != null && ts != null) entries.add(Entry(id, ts))
        }
        lastActivityMs = lastActivity
    }
}

/**
 * Fostiva — DJ IA : suivi PERSISTANT de la séance en cours (NOUVEAU).
 *
 * Alimenté par FostivaMediaService pour CHAQUE morceau démarré, quel que soit le mode de lecture
 * (Linéaire, Shuffle, DJ IA, morceau ajouté à la main) : la "tendance de la séance" est celle de
 * ce que l'utilisateur écoute réellement, pas seulement de ce que le DJ IA a choisi.
 * La chronologie survit à un redémarrage du processus (SharedPreferences) tant que la pause
 * reste < 20 min — le système tue souvent le processus (voir logs précédents), ce qui ne doit
 * pas effacer la séance.
 *
 * AJOUT (« aucune répétition tant que l'on est dans la même séance d'écoute ») : en plus de la chronologie courte
 * ci-dessus (80 morceaux, qui sert au profil du DJ IA), le tracker garde la LISTE COMPLÈTE des morceaux déjà lancés dans
 * la séance ([sessionPlayed], identifiants seuls, plafonnée à [SESSION_IDS_MAX]). Le DJ IA, le Shuffle et le tirage
 * aléatoire s'en servent pour ne pas reproposer un morceau déjà entendu. Elle suit la même règle de séance que la
 * chronologie : une pause de plus de 20 minutes la vide au morceau suivant. Seuls les choix AUTOMATIQUES de l'application
 * sont restreints : les choix manuels de l'utilisateur ne passent jamais par là.
 */
@Singleton
class SessionWindowTracker @Inject constructor(
    @ApplicationContext context: Context,
    private val logger: DjLogger,
) {
    private val prefs = context.getSharedPreferences("dj_session_window", Context.MODE_PRIVATE)
    private val timeline = SessionTimeline()
    private val lock = Any()

    /** Morceaux lancés dans la séance en cours, du plus ancien au plus récent (sans doublon : un replay passe en dernier). */
    private val sessionIds = LinkedHashSet<Long>()

    init {
        synchronized(lock) {
            timeline.importCsv(prefs.getString(KEY_ENTRIES, "") ?: "", prefs.getLong(KEY_LAST, 0L))
            (prefs.getString(KEY_SESSION_IDS, "") ?: "").split(',').mapNotNullTo(sessionIds) { it.toLongOrNull() }
        }
        logger.log(
            DjLogger.Category.SESSION,
            "SessionWindowTracker chargé : ${timeline.size()} morceau(x) de séance restauré(s) " +
                    "(fenêtre=${DjLookaheadConfig.WINDOW_SIZE}, tampon=${DjLookaheadConfig.LOOKAHEAD_SIZE}, " +
                    "pause max=${SessionConfig.SESSION_GAP_MS / 60_000} min, dernier événement il y a " +
                    "${if (timeline.lastActivityMs == 0L) "∞" else ((System.currentTimeMillis() - timeline.lastActivityMs) / 1000).toString() + "s"}) — " +
                    "${sessionPlayed().size} morceau(x) déjà lancé(s) dans la séance (exclus des choix automatiques)",
        )
    }

    /** @return true si ce morceau ouvre une nouvelle séance. */
    fun onSongStarted(songId: Long): Boolean = synchronized(lock) {
        val now = System.currentTimeMillis()
        val gap = now - timeline.lastActivityMs
        val sizeBefore = timeline.size()
        val fresh = timeline.onSongStarted(songId, now)
        if (fresh) sessionIds.clear()
        sessionIds.remove(songId); sessionIds.add(songId)
        while (sessionIds.size > SESSION_IDS_MAX) sessionIds.remove(sessionIds.first())
        persist()
        logger.log(
            DjLogger.Category.SESSION,
            if (fresh) "NOUVELLE SÉANCE d'écoute (song=$songId) — chronologie précédente de $sizeBefore morceau(x) abandonnée " +
                    "(écart=${if (sizeBefore == 0) "première écoute" else "${gap / 1000}s"})"
            else "song=$songId ajouté à la séance (écart=${gap / 1000}s) — fenêtre=${timeline.window(DjLookaheadConfig.WINDOW_SIZE)} " +
                    "(${timeline.size()} morceaux dans la séance)",
        )
        fresh
    }

    /** Clôture d'un morceau ; retire un rejet précoce de la fenêtre. @return true si c'était un rejet précoce. */
    fun onTrackClosed(songId: Long, listenedMs: Long, durationMs: Long, naturalEnd: Boolean): Boolean = synchronized(lock) {
        val removed = timeline.onTrackClosed(songId, listenedMs, durationMs, naturalEnd, System.currentTimeMillis())
        persist()
        logger.log(
            DjLogger.Category.SESSION,
            "clôture song=$songId écouté=${listenedMs}ms/${durationMs}ms fin naturelle=$naturalEnd → " +
                    if (removed) "REJET PRÉCOCE : retiré de la fenêtre (fenêtre=${timeline.window(DjLookaheadConfig.WINDOW_SIZE)})"
                    else "conservé dans la séance",
        )
        removed
    }

    fun allPlayed(): List<Long> = synchronized(lock) { timeline.all() }

    /**
     * Tous les morceaux déjà lancés dans la séance d'écoute EN COURS (du plus ancien au plus récent) ; vide si la dernière
     * activité remonte à plus de 20 minutes (une nouvelle séance autorise de nouveau tout). Sert aux choix automatiques.
     */
    fun sessionPlayed(): List<Long> = synchronized(lock) {
        val stale = System.currentTimeMillis() - timeline.lastActivityMs > SessionConfig.SESSION_GAP_MS
        if (stale) emptyList() else sessionIds.toList()
    }
    fun recent(n: Int): List<Long> = synchronized(lock) { timeline.window(n) }

    fun reset(reason: String) = synchronized(lock) {
        timeline.clear(); sessionIds.clear(); persist()
        logger.log(DjLogger.Category.SESSION, "chronologie de séance réinitialisée ($reason)")
    }

    private fun persist() {
        prefs.edit()
            .putString(KEY_ENTRIES, timeline.exportCsv())
            .putString(KEY_SESSION_IDS, sessionIds.joinToString(","))
            .putLong(KEY_LAST, timeline.lastActivityMs)
            .apply()
    }

    private companion object {
        const val KEY_ENTRIES = "entries"
        const val KEY_LAST = "last_activity_ms"
        const val KEY_SESSION_IDS = "session_ids"
        /** Plafond de la liste de séance (une séance d'écoute dépasse très rarement quelques centaines de morceaux). */
        const val SESSION_IDS_MAX = 5_000
    }
}