package com.fostiva.app.dj.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.stats.catalog.PatchModule
import com.fostiva.app.dj.stats.catalog.PatchTile
import com.fostiva.app.dj.stats.catalog.PatchworkLayoutEngine
import com.fostiva.app.dj.stats.catalog.ScoredStatCard
import com.fostiva.app.dj.stats.catalog.StatChart
import com.fostiva.app.dj.stats.catalog.StatCharts
import com.fostiva.app.dj.stats.catalog.StatCardCatalog
import com.fostiva.app.dj.stats.catalog.StatCardContent
import com.fostiva.app.dj.stats.catalog.StatCardIds
import com.fostiva.app.dj.stats.catalog.StatCardScorer
import com.fostiva.app.dj.stats.catalog.StatNarrator
import com.fostiva.app.dj.stats.model.CoverageInfo
import com.fostiva.app.dj.stats.model.PeriodTotals
import com.fostiva.app.dj.stats.model.StatsPeriod
import com.fostiva.app.dj.stats.share.ShareImageComposer
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.util.ArtworkExtractor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.random.Random

/**
 * Fostiva — Page Statistiques : orchestre [StatsRepository] (lecture des données),
 * [StatCardCatalog] (seuils d'éligibilité — voir §33/34 relecture externe :
 * "absence de donnée ≠ donnée faible") et [StatCardScorer] (ordre du dashboard).
 *
 * Deux jeux de cartes distincts :
 *  - [UiState.storyCards] : séquence narrative fixe, portée sur l'ensemble de
 *    l'historique (voir §1/2 du cahier des charges — "on raconte une histoire").
 *  - [UiState.dashboardCards] : cartes classées par score, recalculées à chaque
 *    changement de période (Aujourd'hui/Semaine/Mois/Année/Depuis toujours).
 */
@HiltViewModel
class StatsViewModel @Inject constructor(
    private val repository: StatsRepository,
    private val scorer: StatCardScorer,
    private val shareImageComposer: ShareImageComposer,
    private val artworkExtractor: ArtworkExtractor,
    private val logger: DjLogger,
) : ViewModel() {

    data class UiState(
        val isLoading: Boolean = true,
        val hasEnoughHistory: Boolean = false,
        val coverage: CoverageInfo? = null,
        val selectedPeriod: StatsPeriod = StatsPeriod.WEEK,
        val storyCards: List<StatCardContent> = emptyList(),
        /** cardId (Story) -> morceau dont la pochette illustre la carte — une pochette distincte par carte. */
        val storyArtwork: Map<String, Song> = emptyMap(),
        val dashboardCards: List<ScoredStatCard> = emptyList(),
        /** Dashboard « patchwork » : les mêmes cartes, réparties en modules de cadres (voir PatchworkLayoutEngine). */
        val dashboardModules: List<PatchModule> = emptyList(),
        /** Graine de base des palettes des cadres — change à chaque ouverture de l'écran, stable pendant la visite. */
        val paletteSeedBase: Int = 0,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /**
     * État d'UNE visite du feed du Dashboard (une par ouverture d'écran ou changement de période).
     * Le feed est INFINI et fabriqué À LA DEMANDE par petits lots pendant que l'utilisateur défile
     * (voir [loadMoreDashboard]) : rien n'est précalculé, donc aucun gel à l'ouverture ni au défilement.
     */
    private class FeedSession(val period: StatsPeriod, val seedBase: Int) {
        /** Fait varier chaque composition (modèles, miroirs, hauteurs) — différent à chaque visite. */
        val random: Random = Random(seedBase * 7919L + System.nanoTime())
        var nextRankBatch = 0
        var tileCount = 0
        var batchNumber = 0
        var lastTemplateName: String? = null
        var lastCount: Int? = null
        val usedCovers = HashSet<String>()
        /** Toutes les cartes fabriquées dans cette visite — réservoir du recyclage quand les rangs sont épuisés. */
        val generated = ArrayList<ScoredStatCard>()
        var ranksExhausted = false
        var recycleRound = 0
        @Volatile var loading = false
    }

    private var feed: FeedSession? = null

    private companion object {
        /** Rangs ajoutés par lot (n°2-4, puis 5-7, …) pour chaque famille : artistes, morceaux, genres. */
        const val RANKS_PER_BATCH = 3
        /** Au-delà de ce rang le classement n'a plus de sens — on passe au recyclage. */
        const val MAX_RANK = 30
        /** Une carte de rang n'est racontée que si l'élément a au moins ce nombre d'écoutes (pas de « n°17 : 1 écoute »). */
        const val MIN_RANK_PLAYS = 2
        const val RANK_BASE_SCORE = 2.7f
        /** Nombre de cartes réutilisées par lot de recyclage (recomposées autrement : modèles, couleurs, pochettes). */
        const val RECYCLE_BATCH_SIZE = 8
    }

    // CORRECTIF (voir discussion — "les stats doivent se recalculer à chaque
    // fois qu'on rentre dans l'écran, pas juste au lancement de l'app") : plus
    // de chargement automatique ici. Ce ViewModel est scopé à l'Activité (voir
    // StatsScreen — simple overlay conditionnel, pas de route de navigation
    // dédiée), donc il n'est créé qu'UNE SEULE FOIS pour toute la durée de vie
    // de l'app ; un init{} ne se redéclencherait jamais aux ouvertures
    // suivantes. StatsScreen appelle désormais [load] explicitement à chaque
    // entrée en composition (LaunchedEffect(Unit)).

    fun load() {
        viewModelScope.launch {
            logger.timed(DjLogger.Category.STATS, "StatsViewModel.load") {
                _uiState.update { it.copy(isLoading = true) }
                val coverage = repository.getCoverage()

                if (!coverage.hasAnyHistory) {
                    logger.log(DjLogger.Category.STATS, "StatsViewModel: aucun événement enregistré, écran vide")
                    _uiState.update {
                        it.copy(isLoading = false, hasEnoughHistory = false, coverage = coverage, storyCards = emptyList(), storyArtwork = emptyMap(), dashboardCards = emptyList(), dashboardModules = emptyList())
                    }
                    return@timed
                }

                val story = runCatching { buildStoryCards(coverage) }
                    .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR buildStoryCards: ${it.message}") }
                    .getOrDefault(emptyList())

                val artwork = runCatching { assignStoryArtwork(story) }
                    .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR assignStoryArtwork: ${it.message}") }
                    .getOrDefault(emptyMap())

                val dashboard = runCatching { buildDashboardCards(_uiState.value.selectedPeriod, coverage) }
                    .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR buildDashboardCards: ${it.message}") }
                    .getOrDefault(emptyList())

                // Nouvelle graine à chaque ouverture : palettes différentes d'une visite à l'autre.
                val seedBase = Random.nextInt(1000)
                val modules = runCatching { startFeed(_uiState.value.selectedPeriod, dashboard, seedBase, "ouverture") }
                    .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR startFeed: ${it.message}") }
                    .getOrDefault(emptyList())

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        hasEnoughHistory = true,
                        coverage = coverage,
                        storyCards = story,
                        storyArtwork = artwork,
                        dashboardCards = dashboard,
                        dashboardModules = modules,
                        paletteSeedBase = seedBase,
                    )
                }
                logger.log(
                    DjLogger.Category.STATS,
                    "StatsViewModel chargé : ${story.size} carte(s) story, ${dashboard.size} carte(s) dashboard " +
                            "en ${modules.size} module(s) patchwork (période=${_uiState.value.selectedPeriod}, graine=$seedBase)",
                )
            }
        }
    }

    fun selectPeriod(period: StatsPeriod) {
        if (period == _uiState.value.selectedPeriod) return
        viewModelScope.launch {
            _uiState.update { it.copy(selectedPeriod = period, isLoading = true) }
            val coverage = _uiState.value.coverage ?: repository.getCoverage()
            val dashboard = runCatching { buildDashboardCards(period, coverage) }
                .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR selectPeriod($period): ${it.message}") }
                .getOrDefault(emptyList())
            val modules = runCatching { startFeed(period, dashboard, _uiState.value.paletteSeedBase, "période $period") }
                .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR startFeed($period): ${it.message}") }
                .getOrDefault(emptyList())
            _uiState.update { it.copy(isLoading = false, dashboardCards = dashboard, dashboardModules = modules) }
            logger.log(DjLogger.Category.STATS, "Période changée -> $period (${dashboard.size} carte(s), ${modules.size} module(s))")
        }
    }

    /** À appeler quand une carte devient visible à l'écran (impacte le score "novelty" au prochain chargement). */
    fun markCardShown(cardId: String) = scorer.markShown(cardId)

    private fun songFor(content: StatCardContent) = when (content) {
        is StatCardContent.TopSongByPlays -> content.song.song
        is StatCardContent.TopSongByMinutes -> content.song.song
        is StatCardContent.MostReplayed -> content.song.song
        is StatCardContent.Discovery -> content.highlight.song
        else -> null
    }

    // ── Pochettes de la Story ─────────────────────────────────────────

    /**
     * Associe à CHAQUE carte de la Story une pochette de morceau que l'utilisateur connaît,
     * sans jamais réutiliser la même pochette sur deux cartes (les morceaux d'un même album
     * partagent la leur : l'unicité porte sur la pochette, pas seulement sur le morceau).
     *  1. Les cartes qui ont déjà LEUR morceau (top morceau, replay, découverte) le gardent et
     *     réservent sa pochette en premier.
     *  2. Les autres reçoivent un morceau lié à leur propos (artiste, genre, session, favoris...)
     *     — voir [relatedSongs] — ou, à défaut, un morceau très écouté de l'utilisateur.
     */
    private suspend fun assignStoryArtwork(cards: List<StatCardContent>): Map<String, Song> =
        assignArtwork(cards, excludedIds = emptySet(), label = "story")

    /**
     * Cœur commun Story / Dashboard. [excludedIds] : cartes qui n'ont PAS de pochette (ex. cartes
     * à graphe du Dashboard) — elles ne réservent ni ne consomment aucune pochette.
     */
    private suspend fun assignArtwork(
        cards: List<StatCardContent>,
        excludedIds: Set<String>,
        label: String,
        /** Pochettes déjà affichées — partagé entre les lots du feed infini pour ne pas répéter la même pochette de suite. */
        usedCovers: MutableSet<String> = HashSet(),
    ): Map<String, Song> {
        val result = LinkedHashMap<String, Song>()
        fun coverKey(s: Song) = s.artworkPath ?: "id:${s.id}"

        for (card in cards) {
            if (card.id in excludedIds) continue
            val own = songFor(card) ?: continue
            result[card.id] = own
            usedCovers += coverKey(own)
        }

        var fallbackPool: List<Song>? = null
        suspend fun fallback(): List<Song> =
            fallbackPool ?: repository.getFallbackSongPool().also { fallbackPool = it }

        for (card in cards) {
            if (card.id in excludedIds || card.id in result) continue
            val related = runCatching { relatedSongs(card) }.getOrDefault(emptyList())
            val pick = related.firstOrNull { it.artworkPath != null && coverKey(it) !in usedCovers }
                ?: fallback().firstOrNull { it.artworkPath != null && coverKey(it) !in usedCovers }
                ?: related.firstOrNull { coverKey(it) !in usedCovers }
                ?: fallback().firstOrNull { coverKey(it) !in usedCovers }
                // Toutes les pochettes connues sont déjà prises (feed très long) : on en réutilise une
                // plutôt que de laisser un cadre sans morceau.
                ?: related.firstOrNull() ?: fallback().firstOrNull()
            if (pick != null) {
                result[card.id] = pick
                usedCovers += coverKey(pick)
            }
        }
        logger.log(
            DjLogger.Category.STATS,
            "pochettes $label: " + cards.joinToString { c -> "${c.id}=${result[c.id]?.title ?: "∅"}" },
        )
        return result
    }

    // ── Feed infini du Dashboard ──────────────────────────────────────

    /**
     * Démarre une visite du feed : fabrique le PREMIER lot (les cartes de la période, déjà notées) et
     * retient la session pour les lots suivants. Graphe pour les cartes qui s'y prêtent, pochette de
     * morceau (distincte par cadre) pour les autres.
     */
    private suspend fun startFeed(period: StatsPeriod, cards: List<ScoredStatCard>, seedBase: Int, reason: String): List<PatchModule> {
        val session = FeedSession(period, seedBase)
        feed = session
        logger.log(DjLogger.Category.STATS, "feed: nouvelle visite période=$period graine=$seedBase ($reason) — ${cards.size} carte(s) de base")
        if (cards.isEmpty()) return emptyList()
        session.generated += cards
        val modules = buildModules(session, cards, "lot 0 (cartes de la période, $reason)")
        session.batchNumber = 1
        return modules
    }

    /**
     * Appelé par le Dashboard quand l'utilisateur approche de la fin du feed : fabrique UN lot de plus,
     * hors du thread principal, et l'ajoute à la fin. Sans effet si un lot est déjà en cours.
     */
    fun loadMoreDashboard() {
        val session = feed ?: return
        if (session.loading) return
        session.loading = true
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val started = System.currentTimeMillis()
                val (cards, kind) = produceFeedCards(session)
                if (cards.isEmpty()) {
                    logger.log(DjLogger.Category.STATS, "feed: aucun nouveau lot possible (période=${session.period}) — rien à ajouter")
                    return@launch
                }
                val modules = buildModules(session, cards, "lot ${session.batchNumber} ($kind)")
                if (feed !== session) {
                    logger.log(DjLogger.Category.STATS, "feed: lot ${session.batchNumber} ignoré — la visite a changé pendant sa fabrication")
                    return@launch
                }
                session.batchNumber++
                _uiState.update { it.copy(dashboardModules = it.dashboardModules + modules) }
                logger.log(
                    DjLogger.Category.STATS,
                    "feed: +${modules.size} module(s) ajouté(s) en ${System.currentTimeMillis() - started}ms " +
                            "— total ${_uiState.value.dashboardModules.size} module(s), ${session.tileCount} cadre(s)",
                )
            } catch (e: Exception) {
                logger.log(DjLogger.Category.STATS, "ERREUR feed loadMoreDashboard: ${e::class.simpleName}: ${e.message}")
            } finally {
                session.loading = false
            }
        }
    }

    /**
     * Cartes du prochain lot : d'abord de NOUVEAUX rangs (artistes, morceaux et genres n°2, 3, 4… puis
     * 5, 6, 7…) ; quand il n'y en a plus de significatifs, on RECYCLE au hasard des cartes déjà vues,
     * recomposées autrement (modèles, miroirs, couleurs, pochettes différents) — le feed ne s'arrête jamais.
     */
    private suspend fun produceFeedCards(session: FeedSession): Pair<List<ScoredStatCard>, String> {
        if (!session.ranksExhausted) {
            val batchIndex = session.nextRankBatch
            session.nextRankBatch++
            val rankCards = buildRankCards(session.period, batchIndex)
            if (rankCards.isNotEmpty()) {
                session.generated += rankCards
                return rankCards to "rangs lot $batchIndex"
            }
            session.ranksExhausted = true
            logger.log(DjLogger.Category.STATS, "feed: plus de rang significatif (période=${session.period}) — passage au recyclage")
        }
        session.recycleRound++
        val picked = session.generated.shuffled(session.random).take(RECYCLE_BATCH_SIZE)
        return picked.map { ScoredStatCard(it.content, it.score) } to "recyclage tour ${session.recycleRound}"
    }

    /** Cartes de rang du lot [batchIndex] : rangs 2-4 (lot 0), 5-7 (lot 1)… pour artistes, morceaux et genres. */
    private suspend fun buildRankCards(period: StatsPeriod, batchIndex: Int): List<ScoredStatCard> {
        val toRank = 1 + (batchIndex + 1) * RANKS_PER_BATCH
        val fromRank = toRank - RANKS_PER_BATCH + 1
        if (fromRank > MAX_RANK) return emptyList()
        val artists = repository.getTopArtistsByPlays(period, toRank)
        val songs = repository.getTopSongsByPlays(period, toRank)
        val genres = repository.getTopGenresByPlays(period, toRank)
        fun scored(content: StatCardContent, rank: Int) =
            ScoredStatCard(content, (RANK_BASE_SCORE - 0.04f * rank).coerceAtLeast(1.5f))

        val out = ArrayList<ScoredStatCard>()
        for (rank in fromRank..toRank) {
            artists.getOrNull(rank - 1)?.takeIf { it.plays >= MIN_RANK_PLAYS }
                ?.let { out += scored(StatCardContent.TopArtist(it, period, rank), rank) }
            songs.getOrNull(rank - 1)?.takeIf { it.plays >= MIN_RANK_PLAYS }
                ?.let { out += scored(StatCardContent.TopSongByPlays(it, period, rank), rank) }
            genres.getOrNull(rank - 1)?.takeIf { it.plays >= MIN_RANK_PLAYS }
                ?.let { out += scored(StatCardContent.TopGenre(it, period, rank), rank) }
        }
        logger.log(
            DjLogger.Category.STATS,
            "feed: rangs $fromRank-$toRank (période=$period) — artistes=${artists.size} morceaux=${songs.size} genres=${genres.size} " +
                    "-> ${out.size} carte(s) retenue(s) (≥$MIN_RANK_PLAYS écoutes)",
        )
        return out
    }

    /** Fabrique les modules d'un lot de cartes (graphes, pochettes distinctes, composition tirée au sort). */
    private suspend fun buildModules(session: FeedSession, cards: List<ScoredStatCard>, label: String): List<PatchModule> =
        logger.timed(DjLogger.Category.STATS, "feed.buildModules($label)") {
            val contents = cards.map { it.content }
            val charts: Map<String, StatChart?> = contents.associate { it.id to StatCharts.chartFor(it) }
            val withChart = charts.filterValues { it != null }.keys
            val covers = assignArtwork(contents, excludedIds = withChart, label = "dashboard/$label", usedCovers = session.usedCovers)
            val ownIds = contents.filter { songFor(it) != null }.map { it.id }.toSet()
            val modules = PatchworkLayoutEngine.buildBatch(
                cards = cards, charts = charts, covers = covers, ownCoverIds = ownIds,
                seedBase = session.seedBase, firstTileIndex = session.tileCount, random = session.random,
                previousTemplateName = session.lastTemplateName, previousCount = session.lastCount,
            )
            session.tileCount += cards.size
            session.lastTemplateName = modules.lastOrNull()?.template?.name
            session.lastCount = modules.lastOrNull()?.tiles?.size

            logger.log(
                DjLogger.Category.STATS,
                "graphes($label): " + charts.entries.joinToString { (id, c) -> "$id=${c?.let { it::class.simpleName } ?: "∅"}" },
            )
            // Contrôle de cohérence : l'heure annoncée par le titre doit être la barre mise en avant du graphe.
            contents.filterIsInstance<StatCardContent.HourHabits>().forEach { hour ->
                val chart = charts[hour.id] as? StatChart.Bars
                logger.log(
                    DjLogger.Category.STATS,
                    "heure($label): pic=${StatCharts.peakHour(hour.distribution)}h barreMiseEnAvant=${chart?.highlightIndex}h " +
                            "écoutes/heure=${hour.distribution.toSortedMap()}",
                )
            }
            logger.log(
                DjLogger.Category.STATS,
                "patchwork($label): ${cards.size} carte(s) -> ${modules.size} module(s) : " +
                        modules.joinToString(" | ") { m ->
                            "${m.template.name}[h=${"%.2f".format(m.template.heightFraction)}: " +
                                    m.tiles.sortedBy { it.slot }.joinToString { t ->
                                        "${t.card.content.id}@${t.slot}" +
                                                (if (t.chart != null) "+graphe" else "") +
                                                (if (t.cover != null) "+pochette" else "")
                                    } + "]"
                        },
            )
            modules
        }

    /**
     * Chemin de la pochette HAUTE RÉSOLUTION de [song] pour les grandes cartes (voir HighResArtwork) ;
     * null si le morceau n'a pas de pochette embarquée (la vignette de morceau prend alors le relais).
     */
    suspend fun highResArtworkPath(song: Song): String? = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val path = runCatching { artworkExtractor.extractHighRes(song) }
            .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR pochette HD songId=${song.id}: ${it.message}") }
            .getOrNull()
        logger.log(
            DjLogger.Category.STATS,
            "pochette HD songId=${song.id} '${song.title}' : " +
                    (path?.let { "${java.io.File(it).length() / 1024} Ko" } ?: "aucune pochette embarquée") +
                    " (${System.currentTimeMillis() - started}ms)",
        )
        path
    }

    fun logScreenMode(mode: Int) {
        logger.log(DjLogger.Category.STATS, "Écran Statistiques : mode ${if (mode == 0) "Story" else "Dashboard"} affiché")
    }

    fun logCardOpened(tile: PatchTile) {
        logger.log(
            DjLogger.Category.STATS,
            "Dashboard : carte ouverte en plein écran id=${tile.card.content.id} score=${"%.2f".format(tile.card.score)} " +
                    "graine=${tile.seed} graphe=${tile.chart?.let { it::class.simpleName } ?: "∅"} pochette=${tile.cover?.title ?: "∅"}",
        )
    }

    fun logCardClosed(cardId: String) {
        logger.log(DjLogger.Category.STATS, "Dashboard : carte fermée (retour au patchwork) id=$cardId")
    }

    fun logShareError(message: String) {
        logger.log(DjLogger.Category.STATS, "ERREUR partage : $message")
    }

    /**
     * Partage d'une carte — Story OU Dashboard plein écran, même chemin : [bitmap] est la capture EXACTE
     * de ce que voit l'utilisateur (voir StoryPager / ExpandedStatOverlay), donc le texte partagé est
     * toujours celui affiché ; ShareImageComposer y ajoute le logo.
     */
    fun shareCapturedCard(context: Context, content: StatCardContent, bitmap: Bitmap, source: String = "dashboard") {
        viewModelScope.launch {
            logger.log(
                DjLogger.Category.STATS,
                "Partage ($source) : carte=${content.id} capture=${bitmap.width}x${bitmap.height} config=${bitmap.config} " +
                        "titre=\"${StatNarrator.narrate(context, content).title}\"",
            )
            shareImageComposer.shareCaptured(context, content.id, bitmap)
        }
    }

    /** Morceaux liés au propos de [card], du plus pertinent au moins pertinent. */
    private suspend fun relatedSongs(card: StatCardContent): List<Song> = when (card) {
        is StatCardContent.TotalListening -> repository.getTopSongsByMinutes(StatsPeriod.LIFETIME, 12).map { it.song }
        is StatCardContent.Diversity -> repository.getTopSongsByPlays(StatsPeriod.LIFETIME, 12).map { it.song }
        is StatCardContent.TopArtist -> repository.getTopSongsOfArtist(card.artist.canonicalKey)
        is StatCardContent.TopGenre -> repository.getTopSongsOfGenre(card.genre.canonicalKey)
        is StatCardContent.ContrastArtist -> repository.getTopSongsOfArtist(card.contrast.listenedValue)
        is StatCardContent.ContrastGenre -> repository.getTopSongsOfGenre(card.contrast.listenedValue)
        is StatCardContent.Comeback -> repository.getTopSongsOfArtist(card.highlight.displayName)
        is StatCardContent.LongestSession -> {
            val start = card.session.longestSessionStartedAtMs
            if (start != null) repository.getTopSongsInRange(start, start + card.session.longestSessionMs) else emptyList()
        }
        is StatCardContent.DormantLibrary -> card.info.samplePreview
        is StatCardContent.FavoritesUsage -> repository.getFavoriteSongsSample()
        else -> emptyList()
    }

    // ── Construction des jeux de cartes ─────────────────────────────

    /**
     * CORRECTIF (voir discussion — "ceci ne devrait pas apparaître si on a déjà
     * une autre histoire ou donnée") : [StatCardContent.CoverageIntro] est un
     * simple filet de sécurité pour ne jamais présenter une Story totalement
     * vide — elle ne doit apparaître QUE si aucune autre carte n'est encore
     * disponible, jamais en tête d'une Story qui a déjà du contenu réel.
     */
    private suspend fun buildStoryCards(coverage: CoverageInfo): List<StatCardContent> {
        val period = StatsPeriod.LIFETIME
        val totals = repository.getPeriodTotals(period)
        val cards = mutableListOf<StatCardContent>()

        if (eligible(StatCardIds.TOTAL_LISTENING, totals, coverage)) {
            cards += StatCardContent.TotalListening(totals, period)
        }
        if (eligible(StatCardIds.TOP_ARTIST, totals, coverage)) {
            repository.getTopArtistsByPlays(period, 1).firstOrNull()?.let { cards += StatCardContent.TopArtist(it, period) }
        }
        if (eligible(StatCardIds.TOP_SONG_PLAYS, totals, coverage)) {
            repository.getTopSongsByPlays(period, 1).firstOrNull()?.let { cards += StatCardContent.TopSongByPlays(it, period) }
        }
        repository.getDiscoveryOfTheMoment()?.let { discovery ->
            if (eligible(StatCardIds.DISCOVERY_OF_THE_MOMENT, totals, coverage)) cards += StatCardContent.Discovery(discovery)
        }
        if (eligible(StatCardIds.COMEBACK, totals, coverage)) {
            repository.getComebackHighlights(1).firstOrNull()?.let { cards += StatCardContent.Comeback(it) }
        }
        if (eligible(StatCardIds.MOST_REPLAYED, totals, coverage)) {
            repository.getMostReplayedSong()?.let { if (it.plays > 0) cards += StatCardContent.MostReplayed(it) }
        }
        if (eligible(StatCardIds.CONTRAST_ARTIST, totals, coverage, uniqueItemsInScope = totals.uniqueArtistsCount)) {
            repository.getLibraryVsListeningArtistContrast()?.let { cards += StatCardContent.ContrastArtist(it) }
        }
        val genres = repository.getTopGenresByPlays(period, 5)
        if (eligible(StatCardIds.CONTRAST_GENRE, totals, coverage, uniqueItemsInScope = genres.size)) {
            repository.getLibraryVsListeningGenreContrast()?.let { cards += StatCardContent.ContrastGenre(it) }
        }
        if (eligible(StatCardIds.LONGEST_SESSION, totals, coverage)) {
            val session = repository.getSessionStats()
            if (session.longestSessionMs > 0) cards += StatCardContent.LongestSession(session)
        }

        if (cards.isEmpty()) {
            cards += StatCardContent.CoverageIntro(coverage)
        }

        return cards
    }

    private suspend fun buildDashboardCards(period: StatsPeriod, coverage: CoverageInfo): List<ScoredStatCard> {
        val totals = repository.getPeriodTotals(period)
        val candidates = mutableListOf<StatCardContent>()

        if (eligible(StatCardIds.TOTAL_LISTENING, totals, coverage)) {
            // Temps par jour pour le graphe en barres (inutile pour « Aujourd'hui » : une seule barre).
            val daily = if (period == StatsPeriod.TODAY) emptyList() else runCatching { repository.getDailyListening(period) }
                .onFailure { logger.log(DjLogger.Category.STATS, "ERREUR getDailyListening($period): ${it.message}") }
                .getOrDefault(emptyList())
            candidates += StatCardContent.TotalListening(totals, period, daily)
        }
        if (eligible(StatCardIds.DIVERSITY, totals, coverage, uniqueItemsInScope = totals.uniqueArtistsCount)) {
            candidates += StatCardContent.Diversity(totals, period)
        }
        if (eligible(StatCardIds.LISTENING_HABITS, totals, coverage)) candidates += StatCardContent.ListeningHabits(totals, period)

        if (eligible(StatCardIds.TOP_ARTIST, totals, coverage)) {
            repository.getTopArtistsByPlays(period, 1).firstOrNull()?.let { candidates += StatCardContent.TopArtist(it, period) }
        }
        if (eligible(StatCardIds.TOP_SONG_PLAYS, totals, coverage)) {
            repository.getTopSongsByPlays(period, 1).firstOrNull()?.let { candidates += StatCardContent.TopSongByPlays(it, period) }
        }
        if (eligible(StatCardIds.TOP_SONG_MINUTES, totals, coverage)) {
            repository.getTopSongsByMinutes(period, 1).firstOrNull()?.let { candidates += StatCardContent.TopSongByMinutes(it, period) }
        }

        val genres = repository.getTopGenresByPlays(period, 5)
        if (eligible(StatCardIds.TOP_GENRE, totals, coverage, uniqueItemsInScope = genres.size) && genres.isNotEmpty()) {
            candidates += StatCardContent.TopGenre(genres.first(), period)
        }
        if (eligible(StatCardIds.CONTRAST_GENRE, totals, coverage, uniqueItemsInScope = genres.size)) {
            repository.getLibraryVsListeningGenreContrast()?.let { candidates += StatCardContent.ContrastGenre(it) }
        }

        if (eligible(StatCardIds.HOUR_HABITS, totals, coverage)) {
            val dist = repository.getHourOfDayDistribution(period)
            if (dist.isNotEmpty()) candidates += StatCardContent.HourHabits(dist, period)
        }
        if (eligible(StatCardIds.MOST_REPLAYED, totals, coverage)) {
            repository.getMostReplayedSong()?.let { if (it.plays > 0) candidates += StatCardContent.MostReplayed(it) }
        }
        if (eligible(StatCardIds.LONGEST_SESSION, totals, coverage)) {
            val session = repository.getSessionStats()
            if (session.longestSessionMs > 0) candidates += StatCardContent.LongestSession(session)
        }
        if (eligible(StatCardIds.DISCOVERY_OF_THE_MOMENT, totals, coverage)) {
            repository.getDiscoveryOfTheMoment()?.let { candidates += StatCardContent.Discovery(it) }
        }
        if (eligible(StatCardIds.COMEBACK, totals, coverage)) {
            repository.getComebackHighlights(1).firstOrNull()?.let { candidates += StatCardContent.Comeback(it) }
        }
        if (eligible(StatCardIds.DORMANT_LIBRARY, totals, coverage)) {
            val dormant = repository.getDormantLibrary()
            if (dormant.totalLibraryCount > 0) candidates += StatCardContent.DormantLibrary(dormant)
        }
        if (eligible(StatCardIds.CONTRAST_ARTIST, totals, coverage, uniqueItemsInScope = totals.uniqueArtistsCount)) {
            repository.getLibraryVsListeningArtistContrast()?.let { candidates += StatCardContent.ContrastArtist(it) }
        }
        if (eligible(StatCardIds.FAVORITES_USAGE, totals, coverage)) {
            val favorites = repository.getFavoritesContrast(period)
            if (favorites.totalFavorites > 0) candidates += StatCardContent.FavoritesUsage(favorites, period)
        }

        return candidates
            .map { ScoredStatCard(it, scorer.score(it, coverage.confidenceLevel)) }
            .sortedByDescending { it.score }
    }

    /**
     * CORRECTIF (voir discussion — "0 jour de musique alors que j'ai beaucoup
     * écouté") : [coverage.daysSinceFirstEvent] est un temps ÉCOULÉ (division
     * entière de millisecondes), donc reste à 0 pendant tout le premier jour
     * calendaire quel que soit le volume d'écoute — ça bloquait TOUTES les
     * cartes ayant un minDays >= 1, y compris pour la période "Aujourd'hui".
     * [coverage.distinctDaysWithActivity] compte des jours calendaires actifs :
     * il vaut déjà 1 dès la première écoute du jour, ce qui correspond à
     * l'intention réelle du seuil (voir §34 relecture externe — "assez de jours
     * différents pour que ce ne soit pas un coup de chance", pas "assez
     * d'heures d'horloge écoulées depuis l'installation").
     */
    private fun eligible(
        id: String,
        totals: PeriodTotals,
        coverage: CoverageInfo,
        uniqueItemsInScope: Int = Int.MAX_VALUE,
    ): Boolean = StatCardCatalog.isEligible(
        id = id,
        eventsInScope = totals.totalPlays,
        daysOfCoverage = coverage.distinctDaysWithActivity,
        uniqueItemsInScope = uniqueItemsInScope,
    )
}