package com.fostiva.app.audio

import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.session.SessionWindowTracker
import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Audio : Gestionnaire de file de lecture v5 (RÉÉCRIT)
 *
 * ════════════════════════════════════════════════════════════════════
 * v5 — FILE D'ATTENTE RESPECTÉE (voir discussion — "dès qu'on passe à la suivante,
 * toutes celles d'après disparaissent")
 * ════════════════════════════════════════════════════════════════════
 * CAUSES RACINES (v4) :
 *  1. next()/previous() en OFF/ON appelaient rebuildLeanWindowFromReference() qui fait
 *     activeQueue.clear() puis ne remet que [courant, suivant calculé] : tout ce que
 *     l'utilisateur avait ajouté avec playNext()/addToQueue() était effacé au premier
 *     changement de morceau. En SMART, insertDjQueueAfterCurrent() remplaçait tout ce
 *     qui suivait le morceau courant par les propositions du DJ IA — même effet.
 *  2. L'UI "Ajouter à la file" appelle playNext() (AudioViewModel.addToQueue) : chaque
 *     ajout s'insérait juste après le courant → l'ordre des ajouts successifs était
 *     INVERSÉ (A puis B jouaient B, A).
 *
 * MODÈLE v5 (il n'y a plus UNE liste qu'on reconstruit, mais des zones distinctes) :
 *   historique (caché)  |  courant  |  FILE MANUELLE (exemptée)  |  AUTO (suite calculée)
 *  - FILE MANUELLE : tout ce que l'utilisateur ajoute ([playNext]/[addToQueue]) ou place
 *    lui-même par glisser-déposer. FIFO, JAMAIS modifiée par les modes, le shuffle, le
 *    DJ IA, un changement de morceau, un rechargement de contexte (comme Spotify) —
 *    seulement par l'utilisateur ([removeAt], [moveItem]) ou [clear].
 *    [playNext] se range APRÈS les "lire ensuite" déjà présents (Apple Music), puis
 *    [addToQueue] à la toute fin → l'ordre des ajouts est respecté.
 *  - AUTO ("lookahead") : suite calculée par l'app. OFF/ON : UN seul morceau, dérivé de la
 *    liste de référence (jamais toute la bibliothèque matérialisée — correctif v4 conservé).
 *    SMART (DJ IA) : jusqu'à N prédictions, mais l'UI n'en voit QU'UNE (la première) pour
 *    éviter la surcharge — les suivantes servent de tampon pour que l'utilisateur puisse
 *    skip dès le début sans attendre le calcul du DJ IA.
 *  - HISTORIQUE : morceaux déjà joués, pour [previous]. N'est PLUS exposé dans [queue]
 *    (la file affichée = courant + manuels + 1 auto), donc [index] vaut toujours 0.
 *
 * File exposée à l'UI / notification : [queue] = [courant] + manuels + [premier auto].
 * Les opérations par index ([skipToIndex], [removeAt], [moveItem]) s'appliquent à CETTE liste.
 *
 * Journalisation : chaque mutation écrit un instantané complet de la file dans le fichier
 * de logs commun (catégorie QUEUE) — on peut reconstituer toute la vie de la file à la lecture.
 *
 * (Historique v1-v4 : peekNext, SMART sans shuffle, insertDjQueueAfterCurrent, fenêtre légère
 *  — comportements conservés : l'API publique est rétro-compatible.)
 */
@Singleton
class QueueManager @Inject constructor(
    private val logger: DjLogger,
    /** Séance d'écoute en cours : sert à ne pas rejouer en Shuffle un morceau déjà entendu dans la séance. */
    private val sessionTracker: SessionWindowTracker,
) {

    companion object {
        private const val HISTORY_MAX = 100
        private const val TITLE_MAX = 28
    }

    private val lock = Any()

    /** Ordre complet de référence (mode OFF). Jamais exposé : sert à calculer le voisin. */
    private val originalQueue = mutableListOf<Song>()

    /** Ordre mélangé stable (mode ON), calculé une fois au chargement/à l'activation. */
    private val shuffledOrder = mutableListOf<Song>()

    private class HistoryEntry(val song: Song, val wasManual: Boolean, val anchorId: Long?)

    private var current: Song? = null
    private var currentWasManual = false

    /** Dernier morceau issu de la liste de référence (OFF/ON) : le "suivant" auto en dérive. */
    private var anchorId: Long? = null

    private val history = ArrayDeque<HistoryEntry>()
    private val manual = mutableListOf<Song>()
    private var playNextCount = 0
    private val lookahead = mutableListOf<Song>()

    /**
     * true si la liste de référence est une liste CHOISIE par l'utilisateur dont l'ordre ne changera pas (playlist) :
     * en lecture linéaire, ses enchaînements sont alors mixés. false pour une liste « de fond » (toute la bibliothèque,
     * un genre…) où deux voisins n'ont aucune raison d'aller ensemble.
     */
    private var curatedList = false

    /** Incrémenté à chaque invalidation du tampon DJ (rechargement, changement de mode, vidage) — voir PlayerViewModel. */
    private var djEpochValue = 0

    private var shuffleMode: ShuffleMode = ShuffleMode.OFF
    private var repeatMode: RepeatMode = RepeatMode.OFF

    // ── Lecture publique ──────────────────────────────────────────────

    val currentSong: Song? get() = synchronized(lock) { current }

    /** File exposée : [courant] + file manuelle + premier morceau auto (un seul, volontairement). */
    val queue: List<Song>
        get() = synchronized(lock) { visibleLocked() }

    /** Index du morceau courant dans [queue] : toujours 0 (l'historique n'est pas affiché), -1 si vide. */
    val index: Int get() = synchronized(lock) { if (current == null) -1 else 0 }

    val currentShuffleMode: ShuffleMode get() = synchronized(lock) { shuffleMode }
    val currentRepeatMode: RepeatMode get() = synchronized(lock) { repeatMode }

    /** Nombre de morceaux ajoutés manuellement et encore à venir. */
    val manualCount: Int get() = synchronized(lock) { manual.size }

    /** true si le morceau en cours provient de la file manuelle. */
    val currentIsManual: Boolean get() = synchronized(lock) { currentWasManual }

    /** Morceaux AUTO visibles dans la file (0 ou 1) — pour le badge "proposé par le DJ IA". */
    val visibleAutoSongs: List<Song> get() = synchronized(lock) { lookahead.take(1) }

    val hasNext: Boolean
        get() = synchronized(lock) {
            when {
                current == null -> false
                repeatMode == RepeatMode.ONE -> true
                manual.isNotEmpty() || lookahead.isNotEmpty() -> true
                shuffleMode != ShuffleMode.SMART -> computeAdjacent(anchorId, forward = true) != null
                else -> repeatMode == RepeatMode.ALL
            }
        }

    val hasPrevious: Boolean
        get() = synchronized(lock) {
            current != null && (history.isNotEmpty() || repeatMode == RepeatMode.ALL)
        }

    /** Piste suivante SANS avancer (pré-chargement, préchargement EQ Sonos). */
    fun peekNext(): Song? = synchronized(lock) {
        when {
            current == null -> null
            repeatMode == RepeatMode.ONE -> current
            manual.isNotEmpty() -> manual.first()
            lookahead.isNotEmpty() -> lookahead.first()
            shuffleMode != ShuffleMode.SMART -> computeAdjacent(anchorId, forward = true)
            repeatMode == RepeatMode.ALL -> history.firstOrNull()?.song ?: current
            else -> null
        }
    }

    // ── API DJ IA (tampon de prédictions) ─────────────────────────────

    val djEpoch: Int get() = synchronized(lock) { djEpochValue }
    val djLookaheadSize: Int get() = synchronized(lock) { lookahead.size }
    fun djLookaheadSongIds(): List<Long> = synchronized(lock) { lookahead.map { it.id } }

    /** Tous les morceaux "connus" de la file (pour ne pas reproposer un doublon) : courant, manuels, auto, derniers joués. */
    fun allKnownSongIds(): Set<Long> = synchronized(lock) {
        val ids = HashSet<Long>()
        current?.let { ids.add(it.id) }
        manual.forEach { ids.add(it.id) }
        lookahead.forEach { ids.add(it.id) }
        history.takeLast(40).forEach { ids.add(it.song.id) }
        ids
    }

    /** true si [songId] est déjà le morceau courant, dans la file manuelle ou dans le tampon DJ (ajouter ce morceau créerait un doublon). */
    fun isDjDuplicate(songId: Long): Boolean = synchronized(lock) { duplicateReasonLocked(songId) != null }

    private fun duplicateReasonLocked(songId: Long): String? = when {
        current?.id == songId            -> "c'est le morceau en cours"
        manual.any { it.id == songId }   -> "déjà dans la file manuelle"
        lookahead.any { it.id == songId } -> "déjà dans le tampon DJ"
        else -> null
    }

    /**
     * Ajoute une prédiction DJ en fin de tampon. Refusé (false) si le mode n'est plus SMART OU si le morceau est déjà présent.
     *
     * CORRECTIF « même morceau deux fois de suite » : la vérification de doublon se fait ICI, sous le verrou, au moment exact
     * de l'ajout. Avant, l'exclusion était calculée AVANT un calcul de plusieurs secondes : si deux passages de complétion
     * tournaient en même temps (instances du PlayerViewModel distinctes), ou si l'utilisateur ajoutait à la main le morceau
     * qui venait d'être prédit, le même morceau était ajouté deux fois. Cette garde est le dernier filet, quelle que soit la cause.
     */
    fun appendDjLookahead(song: Song): Boolean = synchronized(lock) {
        if (shuffleMode != ShuffleMode.SMART) {
            logQ("appendDjLookahead('${t(song)}') REFUSÉ — mode=$shuffleMode (≠ SMART)")
            return@synchronized false
        }
        duplicateReasonLocked(song.id)?.let { reason ->
            logQ("appendDjLookahead('${t(song)}' id=${song.id}) REFUSÉ — DOUBLON ÉVITÉ ($reason)")
            return@synchronized false
        }
        lookahead.add(song)
        logQ("appendDjLookahead('${t(song)}') → tampon DJ = ${lookahead.size}")
        true
    }

    /** Remplace tout le tampon DJ (morceaux manuels et courant intacts) ; passe en mode SMART. */
    fun setDjLookahead(songs: List<Song>) = synchronized(lock) {
        shuffleMode = ShuffleMode.SMART
        lookahead.clear(); lookahead.addAll(songs)
        djEpochValue++
        logQ("setDjLookahead(${songs.size} morceaux)")
    }

    /** Compat v3/v4 : ancien nom de [setDjLookahead]. NE touche PLUS à la file manuelle ni à l'historique. */
    fun insertDjQueueAfterCurrent(proposals: List<Song>) = setDjLookahead(proposals)

    /** Vide le tampon DJ (ex. : la tendance de la séance a changé) sans toucher à la file manuelle. */
    fun clearDjLookahead() = synchronized(lock) {
        if (lookahead.isNotEmpty()) {
            lookahead.clear()
            djEpochValue++
            logQ("clearDjLookahead()")
        }
    }

    // ── Chargement de la file ─────────────────────────────────────────

    /**
     * Charge un nouveau contexte (album, playlist, bibliothèque…) et démarre à [startIndex].
     * La file MANUELLE est conservée (exemptée). Le morceau qui jouait part dans l'historique.
     * [songs] sert de référence pour OFF/ON ; en SMART le tampon DJ est vidé (PlayerViewModel le reconstruit).
     */
    fun load(
        songs      : List<Song>,
        startIndex : Int         = 0,
        shuffleMode: ShuffleMode = this.shuffleMode,
        curated    : Boolean     = false,
    ) {
        synchronized(lock) {
            originalQueue.clear(); originalQueue.addAll(songs)
            this.shuffleMode = shuffleMode
            this.curatedList = curated
            val start = songs.getOrNull(startIndex.coerceIn(0, (songs.size - 1).coerceAtLeast(0)))
            pushCurrentToHistory()
            current = start
            currentWasManual = false
            anchorId = start?.id
            lookahead.clear()
            djEpochValue++
            if (shuffleMode == ShuffleMode.ON) reshuffle(start)
            if (shuffleMode != ShuffleMode.SMART) refreshReferenceLookahead()
            logQ("load(${songs.size} morceaux, startIndex=$startIndex, mode=$shuffleMode, liste ${if (curated) "CHOISIE (playlist)" else "de fond"}) — file manuelle conservée (${manual.size})")
        }
    }

    /** Lancement DJ "from scratch" : [songs] dans l'ordre fourni ; la suite devient le tampon DJ. */
    fun loadSmartQueue(songs: List<Song>, startSong: Song?) {
        synchronized(lock) {
            originalQueue.clear(); originalQueue.addAll(songs)
            shuffleMode = ShuffleMode.SMART
            curatedList = false
            pushCurrentToHistory()
            val startIdx = if (startSong != null) songs.indexOfFirst { it.id == startSong.id }.coerceAtLeast(0) else 0
            current = songs.getOrNull(startIdx)
            currentWasManual = false
            anchorId = current?.id
            lookahead.clear(); lookahead.addAll(songs.drop(startIdx + 1))
            djEpochValue++
            logQ("loadSmartQueue(${songs.size} morceaux, start='${startSong?.title}')")
        }
    }

    /** D'où vient un morceau à venir : détermine si un mixage avec son prédécesseur a un sens (voir [peekUpcomingDetailed]). */
    enum class UpcomingSource {
        /** Ajouté par l'utilisateur : il a choisi cet enchaînement. */
        MANUAL,
        /** Choisi par le DJ IA / une file intelligente : sélectionné justement pour aller avec ce qui précède. */
        SMART,
        /** Suite d'une playlist lue dans l'ordre : ordre voulu par l'utilisateur, qui ne changera pas. */
        CURATED_LIST,
        /** Suite automatique d'une lecture linéaire de fond ou aléatoire : aucune raison que deux voisins aillent ensemble. */
        AUTO_UNRELATED,
    }

    class Upcoming(val song: Song, val source: UpcomingSource)

    /**
     * Les [limit] prochains morceaux avec leur [UpcomingSource], SANS avancer. Une playlist lue dans l'ordre est
     * prolongée à la demande (liste de référence) : tout son avenir est connu. Pour une suite automatique (aléatoire, liste
     * de fond) seul le prochain morceau est exposé : il n'y a rien à mixer derrière.
     */
    fun peekUpcomingDetailed(limit: Int): List<Upcoming> = synchronized(lock) {
        if (current == null || repeatMode == RepeatMode.ONE || limit <= 0) return@synchronized emptyList()
        val out = ArrayList<Upcoming>()
        for (m in manual) { if (out.size >= limit) return@synchronized out; out.add(Upcoming(m, UpcomingSource.MANUAL)) }
        if (shuffleMode == ShuffleMode.SMART) {
            for (l in lookahead) { if (out.size >= limit) break; out.add(Upcoming(l, UpcomingSource.SMART)) }
        } else {
            val first = lookahead.firstOrNull() ?: computeAdjacent(anchorId, forward = true) ?: return@synchronized out
            val curated = shuffleMode == ShuffleMode.OFF && curatedList
            if (out.size < limit) out.add(Upcoming(first, if (curated) UpcomingSource.CURATED_LIST else UpcomingSource.AUTO_UNRELATED))
            if (curated) {
                var prev = first
                while (out.size < limit) {
                    val n = computeAdjacent(prev.id, forward = true) ?: break
                    out.add(Upcoming(n, UpcomingSource.CURATED_LIST)); prev = n
                }
            }
        }
        out
    }

    /** Identifiants des morceaux de la file MANUELLE, dans l'ordre de lecture (le DJ IA les compte dans sa fenêtre de séance). */
    fun manualSongIds(): List<Long> = synchronized(lock) { manual.map { it.id } }

    /**
     * Invalide les prédictions du DJ IA à partir de [index] (0 = toutes) : elles ont été calculées en supposant une file
     * qui n'existe plus (proposition retirée, morceau ajouté/retiré/déplacé avant elles). Le tampon se recomplète ensuite
     * tout seul (PlayerViewModel.runDjTopUpPass). Incrémente l'époque : un calcul en cours est écarté.
     * @return nombre de prédictions supprimées.
     */
    fun invalidateDjLookaheadFrom(index: Int, reason: String): Int = synchronized(lock) {
        val from = index.coerceAtLeast(0)
        if (from >= lookahead.size) {
            // Rien à retirer, mais la file a changé : un calcul DJ en cours (basé sur l'ancienne file) doit être écarté,
            // sinon il pouvait proposer un morceau qui vient d'être ajouté à la main (cause possible du doublon).
            djEpochValue++
            logQ("invalidateDjLookaheadFrom($from) — tampon vide ou plus court, époque incrémentée pour écarter un calcul en cours : $reason")
            return@synchronized 0
        }
        val dropped = lookahead.size - from
        while (lookahead.size > from) lookahead.removeAt(lookahead.size - 1)
        djEpochValue++
        logQ("invalidateDjLookaheadFrom($from) — $dropped prédiction(s) périmée(s) : $reason")
        dropped
    }

    /**
     * Les [limit] prochains morceaux (file manuelle d'abord, puis tampon DJ) SANS avancer. Sert à préparer à l'avance
     * les transitions du DJ IA (suivant → suivant+1). Liste vide hors mode à tampon (répétition d'un morceau, rien de prévu).
     */
    fun peekUpcoming(limit: Int): List<Song> = synchronized(lock) {
        when {
            current == null || repeatMode == RepeatMode.ONE -> emptyList()
            else -> (manual + lookahead).take(limit)
        }
    }

    // ── Navigation ────────────────────────────────────────────────────

    fun next(): Song? = synchronized(lock) {
        val cur = current ?: return@synchronized null
        if (repeatMode == RepeatMode.ONE) {
            logQ("next() REPEAT ONE → rejoue '${t(cur)}'")
            return@synchronized cur
        }
        val fromManual: Boolean
        val target: Song = when {
            manual.isNotEmpty() -> {
                fromManual = true
                if (playNextCount > 0) playNextCount--
                manual.removeAt(0)
            }
            lookahead.isNotEmpty() -> { fromManual = false; lookahead.removeAt(0) }
            shuffleMode != ShuffleMode.SMART -> {
                fromManual = false
                computeAdjacent(anchorId, forward = true) ?: run { logQ("next() → fin de file"); return@synchronized null }
            }
            repeatMode == RepeatMode.ALL -> { fromManual = false; history.firstOrNull()?.song ?: cur }
            else -> { logQ("next() → fin de file (SMART, rien de prévu)"); return@synchronized null }
        }
        pushCurrentToHistory()
        current = target
        currentWasManual = fromManual
        if (!fromManual) anchorId = target.id
        if (shuffleMode != ShuffleMode.SMART) refreshReferenceLookahead()
        logQ("next() → '${t(target)}' (${if (fromManual) "file manuelle" else "auto"})")
        target
    }

    fun previous(positionMs: Long = 0): Song? = synchronized(lock) {
        val cur = current ?: return@synchronized null
        if (positionMs > 3_000L) {
            logQ("previous(pos=${positionMs}ms) → redémarre '${t(cur)}'")
            return@synchronized cur
        }
        val prev = history.removeLastOrNull()
        if (prev == null) {
            // Pas d'historique : seul RepeatMode.ALL en OFF/ON permet de reculer (retour à la fin de la référence).
            val wrap = if (shuffleMode != ShuffleMode.SMART && repeatMode == RepeatMode.ALL) computeAdjacent(anchorId, forward = false) else null
            if (wrap == null) {
                logQ("previous() → aucun historique, redémarre '${t(cur)}'")
                return@synchronized cur
            }
            returnCurrentToUpcoming()
            current = wrap; currentWasManual = false; anchorId = wrap.id
            refreshReferenceLookahead()
            logQ("previous() → '${t(wrap)}' (retour en fin de liste, repeat ALL)")
            return@synchronized wrap
        }
        returnCurrentToUpcoming()
        current = prev.song
        currentWasManual = prev.wasManual
        anchorId = prev.anchorId
        if (shuffleMode != ShuffleMode.SMART) refreshReferenceLookahead()
        logQ("previous() → '${t(prev.song)}'")
        prev.song
    }

    /** Saute au morceau [index] de la file exposée ([queue]). Les morceaux manuels passés sont considérés comme sautés. */
    fun skipToIndex(index: Int): Song? = synchronized(lock) {
        val cur = current ?: return@synchronized null
        val autoVisible = lookahead.isNotEmpty()
        val visibleSize = 1 + manual.size + (if (autoVisible) 1 else 0)
        if (index !in 0 until visibleSize) {
            logQ("skipToIndex($index) ignoré — hors file (taille=$visibleSize)")
            return@synchronized null
        }
        if (index == 0) { logQ("skipToIndex(0) → rejoue '${t(cur)}'"); return@synchronized cur }
        if (index <= manual.size) {
            val k = index - 1
            pushCurrentToHistory()
            repeat(k) {
                val skipped = manual.removeAt(0)
                history.addLast(HistoryEntry(skipped, true, anchorId)); trimHistory()
            }
            val target = manual.removeAt(0)
            playNextCount = (playNextCount - (k + 1)).coerceAtLeast(0)
            current = target; currentWasManual = true
            logQ("skipToIndex($index) → '${t(target)}' (file manuelle, $k morceau(x) sauté(s))")
            return@synchronized target
        }
        // Morceau auto : la file manuelle est CONSERVÉE (exemptée) et jouera après lui.
        pushCurrentToHistory()
        val target = lookahead.removeAt(0)
        current = target; currentWasManual = false
        if (shuffleMode != ShuffleMode.SMART) { anchorId = target.id; refreshReferenceLookahead() }
        logQ("skipToIndex($index) → '${t(target)}' (auto) — file manuelle conservée (${manual.size})")
        target
    }

    fun skipToSong(songId: Long): Boolean = synchronized(lock) {
        val idx = visibleLocked().indexOfFirst { it.id == songId }
        if (idx < 0) return@synchronized false
        skipToIndex(idx) != null
    }

    // ── Modification de la file (actions utilisateur) ────────────────

    /** "Lire ensuite" : se range après les "lire ensuite" déjà présents (ordre des ajouts respecté). */
    fun playNext(song: Song) = synchronized(lock) {
        absorbDuplicateAuto(song)
        manual.add(playNextCount.coerceAtMost(manual.size), song)
        playNextCount++
        logQ("playNext('${t(song)}')")
    }

    /** "Ajouter à la file" : tout à la fin de la file manuelle. */
    fun addToQueue(song: Song) = synchronized(lock) {
        absorbDuplicateAuto(song)
        manual.add(song)
        logQ("addToQueue('${t(song)}')")
    }

    /** Résultat d'un retrait d'un morceau AUTO : [song] retiré et [predecessor], le morceau qui le précédait dans la file exposée. */
    class RemovedAuto(val predecessor: Song?, val song: Song)

    /**
     * Retire le morceau [index] de la file exposée. Le morceau courant ne peut pas être retiré.
     * @return non-null UNIQUEMENT si c'était le morceau AUTO visible (rejet explicite d'une proposition de l'app/du DJ IA :
     * le service s'en sert pour l'apprentissage — voir FostivaMediaService.removeFromQueue).
     */
    fun removeAt(index: Int): RemovedAuto? = synchronized(lock) {
        when {
            current == null || index <= 0 -> { logQ("removeAt($index) ignoré (morceau courant ou file vide)"); null }
            index <= manual.size -> {
                val removed = manual.removeAt(index - 1)
                if (index - 1 < playNextCount) playNextCount--
                logQ("removeAt($index) → retiré '${t(removed)}' de la file manuelle")
                null
            }
            lookahead.isNotEmpty() && index == manual.size + 1 -> {
                val predecessor = manual.lastOrNull() ?: current
                val removed = lookahead.removeAt(0)
                if (shuffleMode != ShuffleMode.SMART) { anchorId = removed.id; refreshReferenceLookahead() }
                logQ("removeAt($index) → morceau auto '${t(removed)}' retiré (REJET explicite, précédé de '${predecessor?.let { t(it) }}') — suivant recalculé")
                RemovedAuto(predecessor, removed)
            }
            else -> { logQ("removeAt($index) ignoré — hors file"); null }
        }
    }

    /**
     * Déplace un morceau dans la file exposée. Seuls les morceaux manuels et le premier auto
     * sont déplaçables, et uniquement dans la zone [1 .. fin] (jamais avant le courant).
     * Un morceau auto déposé dans la zone manuelle devient MANUEL (choix explicite de l'utilisateur).
     */
    fun moveItem(from: Int, to: Int) = synchronized(lock) {
        val autoVisible = lookahead.isNotEmpty()
        val last = manual.size + (if (autoVisible) 1 else 0) // dernier index valide
        if (current == null || from !in 1..last || to < 0 || from == to) {
            logQ("moveItem($from→$to) ignoré (courant/hors zone)")
            return@synchronized
        }
        val target = to.coerceIn(1, last)
        val fromIsAuto = autoVisible && from == manual.size + 1
        val song: Song
        if (fromIsAuto) {
            song = lookahead.removeAt(0)
            if (shuffleMode != ShuffleMode.SMART) { anchorId = song.id; refreshReferenceLookahead() }
            manual.add((target - 1).coerceAtMost(manual.size), song)
            if (target - 1 < playNextCount) playNextCount++
            logQ("moveItem($from→$target) → '${t(song)}' (auto) devient MANUEL")
        } else {
            val wasPlayNext = (from - 1) < playNextCount
            song = manual.removeAt(from - 1)
            if (wasPlayNext) playNextCount--
            val insertAt = (target - 1).coerceIn(0, manual.size)
            manual.add(insertAt, song)
            if (insertAt < playNextCount || (wasPlayNext && insertAt <= playNextCount)) playNextCount++
            logQ("moveItem($from→$target) → '${t(song)}' réordonné dans la file manuelle")
        }
    }

    // ── Modes ─────────────────────────────────────────────────────────

    fun setShuffleMode(mode: ShuffleMode) = synchronized(lock) {
        if (shuffleMode == mode) return@synchronized
        val old = shuffleMode
        shuffleMode = mode
        lookahead.clear()
        djEpochValue++
        val cur = current
        val curInRef = cur != null && originalQueue.any { it.id == cur.id }
        when (mode) {
            ShuffleMode.ON -> {
                if (curInRef) anchorId = cur!!.id
                reshuffle(if (curInRef) cur else null)
                refreshReferenceLookahead()
            }
            ShuffleMode.OFF -> {
                if (curInRef) anchorId = cur!!.id
                refreshReferenceLookahead()
            }
            ShuffleMode.SMART -> Unit // le tampon DJ est reconstruit par PlayerViewModel
        }
        logQ("setShuffleMode($old → $mode) — file manuelle conservée (${manual.size})")
    }

    fun setRepeatMode(mode: RepeatMode) = synchronized(lock) {
        repeatMode = mode
        if (shuffleMode != ShuffleMode.SMART) refreshReferenceLookahead()
        logQ("setRepeatMode($mode)")
    }

    fun cycleRepeatMode(): RepeatMode = synchronized(lock) {
        val next = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
        repeatMode
    }

    fun cycleShuffleMode(): ShuffleMode = synchronized(lock) {
        // Linéaire -> DJ IA (SMART) -> Shuffle -> Linéaire.
        val next = when (shuffleMode) {
            ShuffleMode.OFF   -> ShuffleMode.SMART
            ShuffleMode.SMART -> ShuffleMode.ON
            ShuffleMode.ON    -> ShuffleMode.OFF
        }
        setShuffleMode(next)
        next
    }

    /** Vide TOUT (y compris la file manuelle et l'historique). */
    fun clear() = synchronized(lock) {
        originalQueue.clear(); shuffledOrder.clear()
        current = null; currentWasManual = false; anchorId = null
        history.clear(); manual.clear(); playNextCount = 0; lookahead.clear(); curatedList = false
        djEpochValue++
        logQ("clear() — tout vidé")
    }

    /**
     * AJOUT (modification des métadonnées) : la file ne contient que des COPIES de [Song]. Après une
     * modification de tags / de nom / de dossier, chaque copie est remplacée par la version à jour
     * (sinon une piste déplacée serait relue à son ANCIEN chemin). Aucun ordre ni mode n'est modifié.
     * @return nombre d'entrées remplacées.
     */
    fun refreshSongs(updated: Map<Long, Song>): Int = synchronized(lock) {
        if (updated.isEmpty()) return@synchronized 0
        var n = 0
        fun swap(list: MutableList<Song>) {
            for (i in list.indices) {
                val u = updated[list[i].id] ?: continue
                list[i] = u; n++
            }
        }
        swap(originalQueue); swap(shuffledOrder); swap(manual); swap(lookahead)
        current?.let { c -> updated[c.id]?.let { current = it; n++ } }
        if (history.isNotEmpty()) {
            val rebuilt = history.map { e ->
                updated[e.song.id]?.let { n++; HistoryEntry(it, e.wasManual, e.anchorId) } ?: e
            }
            history.clear(); history.addAll(rebuilt)
        }
        logQ("refreshSongs(${updated.size} piste(s) modifiée(s)) → $n entrée(s) remplacée(s)")
        n
    }

    // ── Helpers privés (appelés sous lock) ────────────────────────────

    private fun visibleLocked(): List<Song> {
        val c = current ?: return emptyList()
        val list = ArrayList<Song>(manual.size + 2)
        list.add(c); list.addAll(manual)
        lookahead.firstOrNull()?.let { list.add(it) }
        return list
    }

    private fun pushCurrentToHistory() {
        val c = current ?: return
        history.addLast(HistoryEntry(c, currentWasManual, anchorId))
        trimHistory()
    }

    private fun trimHistory() { while (history.size > HISTORY_MAX) history.removeFirst() }

    /** Le morceau courant redevient "à venir" (on recule) : manuel → tête de file manuelle ; auto SMART → tête du tampon ; OFF/ON → recalculé. */
    private fun returnCurrentToUpcoming() {
        val c = current ?: return
        if (currentWasManual) {
            manual.add(0, c); playNextCount++
        } else if (shuffleMode == ShuffleMode.SMART) {
            lookahead.add(0, c)
        }
    }

    /** Si [song] est exactement le prochain auto visible, il est "consommé" par l'ajout manuel (évite un doublon visible). */
    private fun absorbDuplicateAuto(song: Song) {
        if (lookahead.firstOrNull()?.id != song.id) return
        lookahead.removeAt(0)
        if (shuffleMode != ShuffleMode.SMART) { anchorId = song.id; refreshReferenceLookahead() }
        logQ("  (le morceau ajouté était le prochain auto visible → absorbé, pas de doublon)")
    }

    /**
     * AJOUT (suppression de fichiers audio) : retire [ids] de TOUTES les structures de la file — liste de référence
     * (ordre normal et aléatoire), file manuelle (en gardant le compteur « lire ensuite » exact), tampon auto
     * et historique — pour qu'aucun morceau supprimé ne puisse plus être proposé ni rejoué.
     *
     * Le morceau COURANT n'est jamais touché ici : l'appelant (FostivaMediaService.purgeSongs) passe d'abord
     * au suivant (ou arrête la lecture) s'il fait partie des [ids].
     *
     * @return le nombre de morceaux retirés de la file visible (manuelle + prochain auto)
     */
    fun removeSongs(ids: Set<Long>): Int = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized 0
        if (current?.id in ids) logger.logWarn(DjLogger.Category.QUEUE, "removeSongs : le morceau courant fait partie des suppressions (traité par le service) — conservé ici")

        // 1. Ancre supprimée → on recule jusqu'au dernier morceau conservé AVANT elle (sinon le suivant ne serait plus calculable).
        val ref = referenceList()
        val a = anchorId
        if (a != null && a in ids) {
            val idx = ref.indexOfFirst { it.id == a }
            anchorId = (idx downTo 0).map { ref[it] }.firstOrNull { it.id !in ids }?.id
                ?: ref.firstOrNull { it.id !in ids }?.id
        }

        // 2. Listes de référence
        originalQueue.removeAll { it.id in ids }
        shuffledOrder.removeAll { it.id in ids }

        // 3. File manuelle (les « playNextCount » premiers sont les « lire ensuite »)
        var removedVisible = 0
        for (i in manual.indices.reversed()) {
            if (manual[i].id in ids) {
                manual.removeAt(i)
                if (i < playNextCount) playNextCount--
                removedVisible++
            }
        }

        // 4. Tampon auto
        val firstAutoRemoved = lookahead.firstOrNull()?.id in ids
        lookahead.removeAll { it.id in ids }
        if (firstAutoRemoved) removedVisible++

        // 5. Historique : entrées supprimées retirées ; une ancre supprimée est remplacée par le morceau lui-même
        if (history.isNotEmpty()) {
            val kept = history.filter { it.song.id !in ids }.map {
                if (it.anchorId != null && it.anchorId in ids) HistoryEntry(it.song, it.wasManual, it.song.id) else it
            }
            history.clear(); history.addAll(kept)
        }

        // 6. Recalcul du prochain morceau auto (OFF/ON) ou demande de reconstruction du tampon DJ (SMART)
        if (shuffleMode != ShuffleMode.SMART) refreshReferenceLookahead() else djEpochValue++

        logQ("removeSongs(${ids.size} morceau(x) supprimé(s) du téléphone) — $removedVisible retiré(s) de la file visible")
        removedVisible
    }

    private fun referenceList(): List<Song> = if (shuffleMode == ShuffleMode.ON) shuffledOrder else originalQueue

    /**
     * Mélange la file en respectant la règle « aucune répétition dans la séance d'écoute » : les morceaux PAS ENCORE écoutés
     * dans la séance passent d'abord (ordre aléatoire) ; les déjà écoutés ne viennent qu'ensuite, les plus anciennement joués
     * en premier (si toute la file a déjà été entendue, on réautorise donc d'abord les plus anciens). Le morceau en cours
     * ([first]) reste en tête. Seul le tirage AUTOMATIQUE est concerné : un morceau choisi à la main n'est jamais bloqué.
     */
    private fun reshuffle(first: Song?) {
        val sessionOrder = sessionTracker.sessionPlayed()
        val rank = HashMap<Long, Int>(sessionOrder.size * 2).also { m -> sessionOrder.forEachIndexed { i, id -> m[id] = i } }
        val random = originalQueue.shuffled()
        val fresh = random.filter { it.id !in rank }
        val alreadyPlayed = random.filter { it.id in rank }.sortedBy { rank[it.id] }
        shuffledOrder.clear(); shuffledOrder.addAll(fresh); shuffledOrder.addAll(alreadyPlayed)
        logger.log(
            DjLogger.Category.QUEUE,
            "Shuffle : file de ${originalQueue.size} morceau(x) mélangée — ${fresh.size} pas encore écouté(s) dans la séance en premier, " +
                    "${alreadyPlayed.size} déjà écouté(s) ensuite (du plus ancien au plus récent)",
        )
        if (first != null) {
            val idx = shuffledOrder.indexOfFirst { it.id == first.id }
            if (idx > 0) shuffledOrder.add(0, shuffledOrder.removeAt(idx))
        }
    }

    /** Voisin de [fromId] dans la liste de référence (gère repeat ALL). Jamais toute la liste matérialisée. */
    private fun computeAdjacent(fromId: Long?, forward: Boolean): Song? {
        val ref = referenceList()
        if (ref.isEmpty() || fromId == null) return null
        val idx = ref.indexOfFirst { it.id == fromId }
        if (idx < 0) return null
        val n = if (forward) idx + 1 else idx - 1
        return when {
            n in ref.indices -> ref[n]
            repeatMode == RepeatMode.ALL -> if (forward) ref[0] else ref[ref.size - 1]
            else -> null
        }
    }

    /** OFF/ON : le tampon auto = exactement 1 morceau dérivé de l'ancre. */
    private fun refreshReferenceLookahead() {
        lookahead.clear()
        computeAdjacent(anchorId, forward = true)?.let { lookahead.add(it) }
    }

    private fun t(s: Song): String = s.title.take(TITLE_MAX)

    private fun snapshot(): String {
        val c = current
        val m = manual.joinToString(", ", "[", "]") { t(it) }
        return "courant=${c?.let { "'${t(it)}'" + if (currentWasManual) "(manuel)" else "" } ?: "∅"} | " +
                "manuel(${manual.size},dontLireEnsuite=$playNextCount)=$m | " +
                "auto visible=${lookahead.firstOrNull()?.let { "'${t(it)}'" } ?: "∅"} caché=${(lookahead.size - 1).coerceAtLeast(0)} | " +
                "historique=${history.size} | mode=$shuffleMode repeat=$repeatMode ancre=$anchorId epoch=$djEpochValue"
    }

    private fun logQ(msg: String) = logger.log(DjLogger.Category.QUEUE, "$msg ⇒ ${snapshot()}")
}