package com.fostiva.app.dj.session

import com.fostiva.app.dj.data.dao.DjUserSequenceDao
import com.fostiva.app.dj.data.entity.DjUserSequenceEntity
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/**
 * Fostiva — DJ IA : modèle PUR des enchaînements choisis par l'utilisateur (testable, sans Android).
 *
 * Idée : quand l'utilisateur place lui-même le morceau B juste après A (file manuelle, dans l'ordre où
 * il l'a construite) et l'écoute vraiment, c'est un signal fort et explicite → le DJ IA est légèrement
 * poussé à proposer B après A dans de futures séances ("on copie un peu").
 *
 *  - CONFIRMATION (B manuel écouté, pas de rejet précoce) : la force de A→B monte de
 *    [DjLookaheadConfig.SEQUENCE_CONFIRM_STEP] (plafond 1.0).
 *  - REJET (B quitté en moins de 30 s / 50 %, ou retiré de la file) : la force repasse à 0 — l'enchaînement
 *    redevient "normal". Cela vaut aussi quand B est proposé par le DJ IA parce qu'il copiait ce motif.
 *  - BOOST = force × [DjLookaheadConfig.MAX_SEQUENCE_BOOST] (0.10), avec décroissance dans le temps
 *    (demi-vie [DjLookaheadConfig.SEQUENCE_HALF_LIFE_DAYS] jours). Ajouté au score final : il fait pencher la
 *    balance entre candidats proches mais ne peut JAMAIS l'emporter sur un écart net (jamais absolu).
 */
class UserSequenceModel(
    private val maxEntries: Int = 2000,
) {
    class Entry(var strength: Float, var confirms: Int, var rejects: Int, var updatedAtMs: Long)

    private val map = HashMap<Pair<Long, Long>, Entry>()

    private fun effective(e: Entry, nowMs: Long): Float {
        val ageDays = ((nowMs - e.updatedAtMs).coerceAtLeast(0L)) / 86_400_000.0
        return (e.strength * 0.5.pow(ageDays / DjLookaheadConfig.SEQUENCE_HALF_LIFE_DAYS)).toFloat()
    }

    /** Force effective courante [0,1] de A→B (0 si inconnu). */
    fun strength(a: Long, b: Long, nowMs: Long): Float = map[a to b]?.let { effective(it, nowMs) } ?: 0f

    /** Boost additif [0, MAX_SEQUENCE_BOOST] à ajouter au score de B quand A précède. */
    fun boost(a: Long, b: Long, nowMs: Long): Float = strength(a, b, nowMs) * DjLookaheadConfig.MAX_SEQUENCE_BOOST

    /** Morceaux B ayant une force > 0.05 après A (candidats à injecter dans le pool du DJ IA). */
    fun successors(a: Long, nowMs: Long): List<Long> =
        map.entries.filter { it.key.first == a && effective(it.value, nowMs) > 0.05f }
            .sortedByDescending { effective(it.value, nowMs) }.map { it.key.second }

    /** @return nouvelle force. */
    fun confirm(a: Long, b: Long, nowMs: Long): Float {
        val e = map.getOrPut(a to b) { Entry(0f, 0, 0, nowMs) }
        e.strength = (effective(e, nowMs) + DjLookaheadConfig.SEQUENCE_CONFIRM_STEP).coerceAtMost(1f)
        e.confirms++; e.updatedAtMs = nowMs
        prune()
        return e.strength
    }

    /** Remet A→B à l'état normal. @return true si un boost existait et a été annulé. */
    fun reject(a: Long, b: Long, nowMs: Long): Boolean {
        val e = map[a to b] ?: return false
        val had = effective(e, nowMs) > 0.001f
        e.strength = 0f; e.rejects++; e.updatedAtMs = nowMs
        return had
    }

    fun entry(a: Long, b: Long): Entry? = map[a to b]
    fun size(): Int = map.size

    /** Copie complète (persistance / tests). */
    fun snapshot(): Map<Pair<Long, Long>, Entry> = map.mapValues { Entry(it.value.strength, it.value.confirms, it.value.rejects, it.value.updatedAtMs) }

    fun put(a: Long, b: Long, strength: Float, confirms: Int, rejects: Int, updatedAtMs: Long) {
        map[a to b] = Entry(strength, confirms, rejects, updatedAtMs)
    }

    private fun prune() {
        if (map.size <= maxEntries) return
        val victims = map.entries.sortedBy { it.value.updatedAtMs }.take(map.size - maxEntries)
        victims.forEach { map.remove(it.key) }
    }
}

/**
 * Fostiva — DJ IA : persistance Room des enchaînements choisis par l'utilisateur (NOUVEAU).
 *
 * Table `dj_user_sequence` de la base DJ dédiée (DjDatabase v4, pas de migration : base recréée).
 * Le modèle vit en mémoire (quelques centaines de lignes au plus) ; il est chargé paresseusement par
 * [ensureLoaded] (appelé par le moteur de ranking, déjà hors thread principal) et chaque modification est
 * écrite de façon asynchrone — [confirm]/[reject] sont appelés depuis le thread principal du service et
 * ne bloquent donc jamais sur la base.
 */
@Singleton
class UserSequenceStore @Inject constructor(
    private val dao: DjUserSequenceDao,
    private val logger: DjLogger,
) {
    private val model = UserSequenceModel()
    private val lock = Any()
    private val loadMutex = Mutex()
    @Volatile private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Charge la table en mémoire (une seule fois). À appeler depuis une coroutine hors thread principal. */
    suspend fun ensureLoaded() {
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return
            val purged = runCatching { dao.purgeStale(System.currentTimeMillis() - 365L * 86_400_000L) }.getOrDefault(0)
            val rows = runCatching { dao.getAll() }.getOrElse {
                logger.logError(DjLogger.Category.PERSONALIZATION, "UserSequenceStore : lecture de dj_user_sequence impossible", it)
                emptyList()
            }
            synchronized(lock) { rows.forEach { model.put(it.songIdA, it.songIdB, it.strength, it.confirms, it.rejects, it.updatedAt) } }
            loaded = true
            logger.log(
                DjLogger.Category.PERSONALIZATION,
                "UserSequenceStore chargé : ${rows.size} enchaînement(s) choisi(s) par l'utilisateur (+$purged purgé(s) car anciens et sans force) " +
                        "— boost max=${DjLookaheadConfig.MAX_SEQUENCE_BOOST}, demi-vie=${DjLookaheadConfig.SEQUENCE_HALF_LIFE_DAYS}j",
            )
        }
    }

    fun boost(a: Long, b: Long): Float = synchronized(lock) { model.boost(a, b, System.currentTimeMillis()) }

    fun successors(a: Long): List<Long> = synchronized(lock) { model.successors(a, System.currentTimeMillis()) }

    fun confirm(a: Long, b: Long): Float {
        val s: Float
        synchronized(lock) { s = model.confirm(a, b, System.currentTimeMillis()) }
        persist(a, b)
        logger.log(
            DjLogger.Category.PERSONALIZATION,
            "enchaînement utilisateur CONFIRMÉ : $a → $b force=${"%.2f".format(s)} (boost=${"%+.3f".format(s * DjLookaheadConfig.MAX_SEQUENCE_BOOST)})",
        )
        return s
    }

    fun reject(a: Long, b: Long, reason: String): Boolean {
        val had: Boolean
        synchronized(lock) { had = model.reject(a, b, System.currentTimeMillis()) }
        if (had) persist(a, b)
        logger.log(
            DjLogger.Category.PERSONALIZATION,
            "enchaînement $a → $b REJETÉ ($reason) → " + if (had) "boost annulé, retour à l'état normal" else "aucun boost à annuler",
        )
        return had
    }

    private fun persist(a: Long, b: Long) {
        val e = synchronized(lock) { model.entry(a, b) } ?: return
        val row = DjUserSequenceEntity(a, b, e.strength, e.confirms, e.rejects, e.updatedAtMs)
        scope.launch {
            // Si le chargement initial n'a pas encore eu lieu, on le fait d'abord (il reprend les lignes existantes ;
            // la ligne modifiée en mémoire est ensuite réécrite : rien n'est perdu).
            ensureLoaded()
            runCatching { dao.upsert(row) }
                .onFailure { logger.logError(DjLogger.Category.PERSONALIZATION, "UserSequenceStore : écriture $a→$b impossible", it) }
        }
    }
}