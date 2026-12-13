package com.fostiva.app.dj.stats

import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.data.dao.DjEventDao
import com.fostiva.app.dj.data.dao.ListeningSessionDao
import com.fostiva.app.dj.data.dao.SongPlayAggregate
import com.fostiva.app.dj.data.dao.StatsAggregateDao
import com.fostiva.app.dj.data.repository.DjEventRepository
import com.fostiva.app.dj.stats.model.ComebackHighlight
import com.fostiva.app.dj.stats.model.ConfidenceLevel
import com.fostiva.app.dj.stats.model.ContrastPair
import com.fostiva.app.dj.stats.model.CoverageInfo
import com.fostiva.app.dj.stats.model.DailyListened
import com.fostiva.app.dj.stats.model.DiscoveryHighlight
import com.fostiva.app.dj.stats.model.DormantLibraryInfo
import com.fostiva.app.dj.stats.model.FavoritesContrast
import com.fostiva.app.dj.stats.model.PeriodTotals
import com.fostiva.app.dj.stats.model.RankedArtist
import com.fostiva.app.dj.stats.model.RankedGenre
import com.fostiva.app.dj.stats.model.RankedSong
import com.fostiva.app.dj.stats.model.SessionStats
import com.fostiva.app.dj.stats.model.StatsPeriod
import com.fostiva.app.dj.stats.model.StatsUnknown
import com.fostiva.app.dj.stats.engine.StatsAggregateWriter
import com.fostiva.app.dj.stats.engine.StatsDays
import com.fostiva.app.dj.stats.normalize.ArtistNormalizer
import com.fostiva.app.dj.stats.normalize.GenreNormalizer
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.i18n.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : point d'entrée UNIQUE en lecture pour tout ce que
 * l'écran Statistiques affiche (Story + Dashboard). Voir la discussion
 * d'architecture. MISE À JOUR (historique volumineux) : les totaux, classements, répartitions horaires
 * et listes de morceaux joués viennent désormais d'AGRÉGATS PRÉCALCULÉS par jour local (tables `stats_daily`,
 * `stats_day_hour`, `stats_song_day`, `stats_song` — voir StatsAggregateEntities.kt et StatsAggregateWriter),
 * mis à jour à chaque événement : le temps de chargement ne dépend plus de l'ancienneté de l'utilisateur.
 * `dj_event` (indexé, jamais purgé) reste la source de vérité (reconstruction automatique si besoin) et sert
 * encore aux requêtes précises à la milliseconde (ex. la session record). Les morceaux (base séparée) sont
 * joints en mémoire côté Kotlin ; `listening_session` et `dj_episode` sont lus tels quels (lecture seule).
 *
 * Chaque fonction publique est journalisée (catégorie STATS) avec sa durée
 * d'exécution et le volume de résultats — voir DjLogger.timed — pour repérer
 * facilement un écran vide ou lent sans avoir à instrumenter l'UI.
 *
 * CORRECTIF PERFORMANCE (voir discussion — bibliothèques énormes, 45000+
 * morceaux, "StatsViewModel.load — 177439ms") : un seul chargement de l'écran
 * Statistiques déclenche des DIZAINES d'appels à [getCoverage] et plusieurs
 * appels à [buildArtistAggregates]/[buildGenreAggregates] pour EXACTEMENT la
 * même plage de dates (une fois pour les totaux, une fois pour le top artiste,
 * une fois pour les contrastes...) — chacun recalculant tout depuis zéro. Un
 * cache mémoire à durée de vie courte ([CACHE_TTL_MS]) élimine cette
 * redondance : assez long pour couvrir toute une "rafale" de calculs déclenchée
 * par un seul chargement, bien trop court pour risquer de servir une donnée
 * périmée entre deux vraies sessions d'écoute.
 */
@Singleton
class StatsRepository @Inject constructor(
    private val eventDao: DjEventDao,
    private val aggregateDao: StatsAggregateDao,
    private val aggregateWriter: StatsAggregateWriter,
    private val sessionDao: ListeningSessionDao,
    private val eventRepository: DjEventRepository,
    private val songRepository: SongRepository,
    private val artistNormalizer: ArtistNormalizer,
    private val genreNormalizer: GenreNormalizer,
    private val logger: DjLogger,
) {
    companion object {
        private const val CACHE_TTL_MS = 3_000L
    }

    private val coverageCacheMutex = Mutex()
    @Volatile private var cachedCoverage: CoverageInfo? = null
    @Volatile private var cachedCoverageAtMs: Long = 0L

    private data class TimedEntry<T>(val value: T, val atMs: Long)
    private val artistAggregatesCache = ConcurrentHashMap<Pair<Long, Long>, TimedEntry<List<RankedArtist>>>()
    private val genreAggregatesCache = ConcurrentHashMap<Pair<Long, Long>, TimedEntry<List<RankedGenre>>>()

    /** Invalide tous les caches internes — utile pour les tests, ou un futur "tirer pour rafraîchir" explicite. */
    fun invalidateCaches() {
        cachedCoverage = null
        artistAggregatesCache.clear()
        genreAggregatesCache.clear()
    }

    // ── Couverture temporelle / confiance ──────────────────────────────

    suspend fun getCoverage(): CoverageInfo = withContext(Dispatchers.IO) {
        aggregateWriter.ensureConsistent()   // agrégats cohérents avec dj_event (vérification réelle : 1re fois du processus)
        val now = System.currentTimeMillis()
        cachedCoverage?.let { if (now - cachedCoverageAtMs < CACHE_TTL_MS) return@withContext it }

        coverageCacheMutex.withLock {
            val cached = cachedCoverage
            if (cached != null && System.currentTimeMillis() - cachedCoverageAtMs < CACHE_TTL_MS) return@withLock cached

            logger.timed(DjLogger.Category.STATS, "getCoverage") {
                val first = eventDao.getFirstEventTimestamp()
                val activeDays = aggregateDao.countActiveDays()
                val daysSince = if (first == null) 0 else ((System.currentTimeMillis() - first) / 86_400_000L).toInt()
                val coverage = CoverageInfo(
                    firstEventAtMs = first,
                    daysSinceFirstEvent = daysSince,
                    distinctDaysWithActivity = activeDays,
                    confidenceLevel = ConfidenceLevel.fromDaysSinceFirstEvent(daysSince),
                )
                logger.log(
                    DjLogger.Category.STATS,
                    "coverage: firstEventAt=${coverage.firstEventAtMs} daysSince=${coverage.daysSinceFirstEvent} " +
                            "activeDays=${coverage.distinctDaysWithActivity} confiance=${coverage.confidenceLevel}",
                )
                cachedCoverage = coverage
                cachedCoverageAtMs = System.currentTimeMillis()
                coverage
            }
        }
    }

    // ── Totaux de période ───────────────────────────────────────────────

    suspend fun getPeriodTotals(period: StatsPeriod): PeriodTotals = withContext(Dispatchers.IO) {
        logger.timed(DjLogger.Category.STATS, "getPeriodTotals($period)") {
            val coverage = getCoverage()
            if (!coverage.hasAnyHistory) {
                logger.log(DjLogger.Category.STATS, "getPeriodTotals($period) : aucun historique, retour EMPTY")
                return@timed PeriodTotals.EMPTY
            }
            val range = period.rangeMs(firstEventAtMs = coverage.firstEventAtMs)
            val from = range.first
            val to = range.last

            // CORRECTIF PERFORMANCE : 1 requête groupée au lieu de 5 requêtes
            // séparées (une par type d'événement) — voir countAllTypesInRange.
            // PRÉCALCUL : une seule lecture des compteurs journaliers (au plus un enregistrement par jour de la plage).
            val fromDay = StatsDays.dayOf(from)
            val toDay = StatsDays.dayOf(to)
            val sums = aggregateDao.sumDaily(fromDay, toDay)
            val completed = sums.playedFull
            val skipped = sums.skipped
            val totalPlays = completed + skipped
            val seekBack = sums.seekBack
            val pausedLong = sums.pausedLong
            val favorited = sums.favorited
            val immediateReplay = sums.immediateReplays
            val listenedMs = sums.listenedMs
            val uniqueSongs = aggregateDao.countDistinctSongs(fromDay, toDay)
            val artistAggregates = buildArtistAggregates(from, to)

            val totals = PeriodTotals(
                totalListenedMs = listenedMs,
                totalPlays = totalPlays,
                completedCount = completed,
                skippedCount = skipped,
                seekBackCount = seekBack,
                immediateReplayCount = immediateReplay,
                pausedLongCount = pausedLong,
                favoritedCount = favorited,
                uniqueSongsCount = uniqueSongs,
                uniqueArtistsCount = artistAggregates.size,
            )
            logger.log(
                DjLogger.Category.STATS,
                "totals($period): plays=$totalPlays completed=$completed skipped=$skipped " +
                        "seekBack=$seekBack replay=$immediateReplay pausedLong=$pausedLong favorited=$favorited " +
                        "listenedMs=$listenedMs uniqueSongs=$uniqueSongs uniqueArtists=${artistAggregates.size}",
            )
            totals
        }
    }

    // ── Classements morceaux ─────────────────────────────────────────────

    suspend fun getTopSongsByPlays(period: StatsPeriod, limit: Int = 5): List<RankedSong> =
        withContext(Dispatchers.IO) {
            val range = rangeFor(period)
            val aggregates = aggregateDao.getTopSongsByPlays(StatsDays.dayOf(range.first), StatsDays.dayOf(range.last), limit)
            resolveRankedSongs(aggregates).also {
                logger.log(DjLogger.Category.STATS, "topSongsByPlays($period): ${it.size} résultat(s)")
            }
        }

    suspend fun getTopSongsByMinutes(period: StatsPeriod, limit: Int = 5): List<RankedSong> =
        withContext(Dispatchers.IO) {
            val range = rangeFor(period)
            val aggregates = aggregateDao.getTopSongsByMinutes(StatsDays.dayOf(range.first), StatsDays.dayOf(range.last), limit)
            resolveRankedSongs(aggregates).also {
                logger.log(DjLogger.Category.STATS, "topSongsByMinutes($period): ${it.size} résultat(s)")
            }
        }

    suspend fun getMostReplayedSong(): RankedSong? = withContext(Dispatchers.IO) {
        aggregateWriter.ensureConsistent()
        val candidates = aggregateDao.getMostReplayedSongs(limit = 1)
        val top = candidates.firstOrNull() ?: return@withContext null
        val song = songRepository.findById(top.songId) ?: return@withContext null
        logger.log(DjLogger.Category.STATS, "mostReplayedSong: ${song.title} (${top.replayCount} replays)")
        RankedSong(song = song, plays = top.replayCount, listenedMs = 0L)
    }

    // ── Classements artistes / genres ────────────────────────────────────

    suspend fun getTopArtistsByPlays(period: StatsPeriod, limit: Int = 5): List<RankedArtist> =
        withContext(Dispatchers.IO) {
            val range = rangeFor(period)
            buildArtistAggregates(range.first, range.last)
                .sortedByDescending { it.plays }
                .take(limit)
                .also { logger.log(DjLogger.Category.STATS, "topArtistsByPlays($period): ${it.size} résultat(s)") }
        }

    suspend fun getTopArtistsByMinutes(period: StatsPeriod, limit: Int = 5): List<RankedArtist> =
        withContext(Dispatchers.IO) {
            val range = rangeFor(period)
            buildArtistAggregates(range.first, range.last)
                .sortedByDescending { it.listenedMs }
                .take(limit)
        }

    suspend fun getTopGenresByPlays(period: StatsPeriod, limit: Int = 5): List<RankedGenre> =
        withContext(Dispatchers.IO) {
            val range = rangeFor(period)
            buildGenreAggregates(range.first, range.last)
                .sortedByDescending { it.plays }
                .take(limit)
                .also { logger.log(DjLogger.Category.STATS, "topGenresByPlays($period): ${it.size} résultat(s)") }
        }

    /** Répartition par heure de la journée — voir StatCardContent.HourHabits. */
    suspend fun getHourOfDayDistribution(period: StatsPeriod): Map<Int, Int> = withContext(Dispatchers.IO) {
        val range = rangeFor(period)
        aggregateDao.getHourDistribution(StatsDays.dayOf(range.first), StatsDays.dayOf(range.last)).associate { it.hour to it.cnt }
    }

    /** Temps d'écoute réel par jour local sur la période — alimente le graphe « temps total » du Dashboard. */
    suspend fun getDailyListening(period: StatsPeriod): List<DailyListened> = withContext(Dispatchers.IO) {
        logger.timed(DjLogger.Category.STATS, "getDailyListening($period)") {
            val range = rangeFor(period)
            val rows = aggregateDao.getDailyListened(StatsDays.dayOf(range.first), StatsDays.dayOf(range.last))
            logger.log(
                DjLogger.Category.STATS,
                "dailyListening($period): ${rows.size} jour(s) avec écoute, total=${rows.sumOf { it.listenedMs }}ms",
            )
            rows.map { DailyListened(epochDay = it.day, listenedMs = it.listenedMs) }
        }
    }

    // ── Sessions ──────────────────────────────────────────────────────

    suspend fun getSessionStats(): SessionStats = withContext(Dispatchers.IO) {
        val longest = sessionDao.getLongest()
        val avg = sessionDao.getAverageDurationMs() ?: 0.0
        val total = sessionDao.count()
        SessionStats(
            totalSessions = total,
            longestSessionMs = longest?.durationMs ?: 0L,
            longestSessionStartedAtMs = longest?.startedAtMs,
            averageSessionMs = avg.toLong(),
        ).also {
            logger.log(
                DjLogger.Category.STATS,
                "sessionStats: total=${it.totalSessions} plusLongue=${it.longestSessionMs}ms moyenne=${it.averageSessionMs}ms",
            )
        }
    }

    // ── Bibliothèque dormante ─────────────────────────────────────────

    suspend fun getDormantLibrary(sampleSize: Int = 10): DormantLibraryInfo = withContext(Dispatchers.IO) {
        aggregateWriter.ensureConsistent()
        val playedIds = aggregateDao.getPlayedSongIds().toSet()
        val allSongs = songRepository.getAllSongsByIdMap().values.filter { !it.isMissing }
        val neverPlayed = allSongs.filter { it.id !in playedIds }
        DormantLibraryInfo(
            neverPlayedCount = neverPlayed.size,
            totalLibraryCount = allSongs.size,
            samplePreview = neverPlayed.shuffled().take(sampleSize),
        ).also {
            logger.log(
                DjLogger.Category.STATS,
                "dormantLibrary: ${it.neverPlayedCount}/${it.totalLibraryCount} jamais joués " +
                        "(${"%.0f".format(it.neverPlayedRatio * 100)}%)",
            )
        }
    }

    // ── Découverte du moment / comeback ──────────────────────────────

    suspend fun getDiscoveryOfTheMoment(
        recentWindowDays: Int = 14,
        minOwnedDays: Int = 60,
    ): DiscoveryHighlight? = withContext(Dispatchers.IO) {
        aggregateWriter.ensureConsistent()
        val firstPlayed = aggregateDao.getFirstPlayedAtBySong()
        if (firstPlayed.isEmpty()) return@withContext null

        val now = System.currentTimeMillis()
        val recentWindowMs = recentWindowDays * 86_400_000L
        val minOwnedMs = minOwnedDays * 86_400_000L
        val songsById = songRepository.getAllSongsByIdMap()

        val best = firstPlayed.asSequence()
            .mapNotNull { fp ->
                val song = songsById[fp.songId] ?: return@mapNotNull null
                val ownedMs = fp.firstPlayedAt - song.addedAt
                val isRecentDiscovery = (now - fp.firstPlayedAt) <= recentWindowMs
                if (isRecentDiscovery && ownedMs >= minOwnedMs) {
                    DiscoveryHighlight(song, ownedForDays = (ownedMs / 86_400_000L).toInt(), firstPlayedAtMs = fp.firstPlayedAt)
                } else null
            }
            .maxByOrNull { it.ownedForDays }

        logger.log(
            DjLogger.Category.STATS,
            if (best != null) "discoveryOfTheMoment: ${best.song.title} (possédé ${best.ownedForDays}j avant 1ère écoute)"
            else "discoveryOfTheMoment: aucun candidat",
        )
        best
    }

    /**
     * Réutilise `dj_episode` (voir EpisodicMemory) en LECTURE SEULE — aucune
     * modification du moteur DJ IA. Un épisode "DORMANT" = un artiste avec une
     * affinité passée forte, plus écouté depuis un moment : exactement la
     * définition d'un "comeback" une fois qu'on y revient (voir §16 relecture externe).
     */
    suspend fun getComebackHighlights(limit: Int = 3): List<ComebackHighlight> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val episodes = eventRepository.getDormantEpisodes(limit = 20).filter { it.entityType == "artist" }
        episodes.sortedByDescending { now - it.lastSeenAt }
            .take(limit)
            .map { ep ->
                ComebackHighlight(
                    entityType = ep.entityType,
                    displayName = ep.entityValue,
                    lastSeenAtMs = ep.lastSeenAt,
                    silenceDays = ((now - ep.lastSeenAt) / 86_400_000L).toInt(),
                )
            }
            .also { logger.log(DjLogger.Category.STATS, "comebackHighlights: ${it.size} candidat(s)") }
    }

    // ── Contrastes (bibliothèque vs écoute) ─────────────────────────────

    suspend fun getLibraryVsListeningArtistContrast(): ContrastPair? = withContext(Dispatchers.IO) {
        val librarySummaries = songRepository.observeArtistSummaries().first()
        if (librarySummaries.isEmpty()) return@withContext null
        val totalLibrarySongs = librarySummaries.sumOf { it.songCount }
        if (totalLibrarySongs == 0) return@withContext null

        val libraryByCanonical = LinkedHashMap<String, Int>()
        val libraryDisplay = LinkedHashMap<String, String>()
        for (s in librarySummaries) {
            val key = artistNormalizer.canonicalKeyFor(s.artist)
            libraryByCanonical[key] = (libraryByCanonical[key] ?: 0) + s.songCount
            libraryDisplay.putIfAbsent(key, artistNormalizer.displayNameFor(key))
        }
        val topLibrary = libraryByCanonical.entries.maxByOrNull { it.value } ?: return@withContext null

        val coverage = getCoverage()
        val range = StatsPeriod.LIFETIME.rangeMs(firstEventAtMs = coverage.firstEventAtMs)
        val listenedArtists = buildArtistAggregates(range.first, range.last)
        if (listenedArtists.isEmpty()) return@withContext null
        val totalListenedPlays = listenedArtists.sumOf { it.plays }
        val topListened = listenedArtists.maxByOrNull { it.plays } ?: return@withContext null

        ContrastPair(
            label = UiText.res(R.string.stat_contrast_artist_label),
            libraryValue = libraryDisplay[topLibrary.key] ?: topLibrary.key,
            libraryPercentage = topLibrary.value.toFloat() / totalLibrarySongs.toFloat(),
            listenedValue = topListened.displayName,
            listenedPercentage = topListened.plays.toFloat() / totalListenedPlays.toFloat(),
        ).also { logger.log(DjLogger.Category.STATS, "contrastArtiste: bibliothèque=${it.libraryValue} écoute=${it.listenedValue}") }
    }

    suspend fun getLibraryVsListeningGenreContrast(): ContrastPair? = withContext(Dispatchers.IO) {
        val librarySummaries = songRepository.observeGenreSummaries().first()
        if (librarySummaries.isEmpty()) return@withContext null
        val totalLibrarySongs = librarySummaries.sumOf { it.songCount }
        if (totalLibrarySongs == 0) return@withContext null

        val libraryByCanonical = LinkedHashMap<String, Int>()
        val libraryDisplay = LinkedHashMap<String, String>()
        for (g in librarySummaries) {
            val key = genreNormalizer.canonicalKeyFor(g.genre)
            libraryByCanonical[key] = (libraryByCanonical[key] ?: 0) + g.songCount
            libraryDisplay.putIfAbsent(key, genreNormalizer.displayNameFor(key))
        }
        val topLibrary = libraryByCanonical.entries.maxByOrNull { it.value } ?: return@withContext null

        val coverage = getCoverage()
        val range = StatsPeriod.LIFETIME.rangeMs(firstEventAtMs = coverage.firstEventAtMs)
        val listenedGenres = buildGenreAggregates(range.first, range.last)
        if (listenedGenres.isEmpty()) return@withContext null
        val totalListenedPlays = listenedGenres.sumOf { it.plays }
        val topListened = listenedGenres.maxByOrNull { it.plays } ?: return@withContext null

        ContrastPair(
            label = UiText.res(R.string.stat_contrast_genre_label),
            libraryValue = libraryDisplay[topLibrary.key] ?: topLibrary.key,
            libraryPercentage = topLibrary.value.toFloat() / totalLibrarySongs.toFloat(),
            listenedValue = topListened.displayName,
            listenedPercentage = topListened.plays.toFloat() / totalListenedPlays.toFloat(),
        ).also { logger.log(DjLogger.Category.STATS, "contrastGenre: bibliothèque=${it.libraryValue} écoute=${it.listenedValue}") }
    }

    suspend fun getFavoritesContrast(period: StatsPeriod): FavoritesContrast = withContext(Dispatchers.IO) {
        val favorites = songRepository.getFavoriteSongs()
        if (favorites.isEmpty()) return@withContext FavoritesContrast(0, 0)
        val range = rangeFor(period)
        val playedIds = songAggregates(range.first, range.last).map { it.songId }.toSet()
        val playedFavorites = favorites.count { it.id in playedIds }
        FavoritesContrast(totalFavorites = favorites.size, favoritesPlayedInPeriod = playedFavorites).also {
            logger.log(DjLogger.Category.STATS, "favoritesContrast($period): ${it.favoritesPlayedInPeriod}/${it.totalFavorites}")
        }
    }

    // ── Morceaux « reconnaissables » pour illustrer les stories ──────────
    //
    // Chaque carte de la Story doit afficher une pochette de morceau liée à l'utilisateur
    // (voir StatsViewModel.assignStoryArtwork). Ces méthodes fournissent, par type de carte,
    // des candidats tirés de SON écoute réelle, du plus joué au moins joué.

    /** Morceaux les plus joués (toute l'histoire) d'un artiste — [artistName] : clé canonique, nom affiché ou nom brut. */
    suspend fun getTopSongsOfArtist(artistName: String, limit: Int = 10): List<Song> = withContext(Dispatchers.IO) {
        val wantedKey = artistNormalizer.canonicalKeyFor(artistName)
        val result = ArrayList<Song>()
        for (ranked in rankedPlayedSongs(StatsPeriod.LIFETIME)) {
            val rawArtist = ranked.song.artist.ifBlank { ranked.song.albumArtist }.ifBlank { StatsUnknown.ARTIST }
            val key = artistNormalizer.canonicalKeyFor(rawArtist)
            if (key == wantedKey || key == artistName) result += ranked.song
            if (result.size >= limit) break
        }
        result
    }

    /** Morceaux les plus joués (toute l'histoire) d'un genre — [genreName] : clé canonique, nom affiché ou nom brut. */
    suspend fun getTopSongsOfGenre(genreName: String, limit: Int = 10): List<Song> = withContext(Dispatchers.IO) {
        val wantedKey = genreNormalizer.canonicalKeyFor(genreName)
        val result = ArrayList<Song>()
        for (ranked in rankedPlayedSongs(StatsPeriod.LIFETIME)) {
            val key = genreNormalizer.canonicalKeyFor(ranked.song.genre.ifBlank { StatsUnknown.GENRE })
            if (key == wantedKey || key == genreName) result += ranked.song
            if (result.size >= limit) break
        }
        result
    }

    /** Morceaux les plus écoutés (temps réel) sur une plage précise — ex. la session record. */
    suspend fun getTopSongsInRange(fromMs: Long, toMs: Long, limit: Int = 10): List<Song> = withContext(Dispatchers.IO) {
        val aggregates = eventDao.getAllSongAggregatesInRange(fromMs, toMs)
            .sortedByDescending { it.listenedMs }
            .take(limit)
        resolveRankedSongs(aggregates).map { it.song }
    }

    /** Échantillon aléatoire de favoris. */
    suspend fun getFavoriteSongsSample(limit: Int = 10): List<Song> = withContext(Dispatchers.IO) {
        songRepository.getFavoriteSongs().filter { !it.isMissing }.shuffled().take(limit)
    }

    /**
     * Réservoir de dernier recours pour une carte sans morceau naturellement associé :
     * d'abord les morceaux les plus joués, puis les favoris, puis la bibliothèque (avec
     * pochette en priorité). Toujours des morceaux que l'utilisateur connaît.
     */
    suspend fun getFallbackSongPool(limit: Int = 60): List<Song> = withContext(Dispatchers.IO) {
        val seen = LinkedHashMap<Long, Song>()
        rankedPlayedSongs(StatsPeriod.LIFETIME).take(limit).forEach { seen.putIfAbsent(it.song.id, it.song) }
        songRepository.getFavoriteSongs().filter { !it.isMissing }.shuffled().take(limit)
            .forEach { seen.putIfAbsent(it.id, it) }
        songRepository.getAllSongsByIdMap().values
            .filter { !it.isMissing && it.artworkPath != null }
            .shuffled().take(limit)
            .forEach { seen.putIfAbsent(it.id, it) }
        seen.values.toList()
    }

    private suspend fun rankedPlayedSongs(period: StatsPeriod): List<RankedSong> {
        val range = rangeFor(period)
        val aggregates = songAggregates(range.first, range.last)
            .sortedWith(compareByDescending<SongPlayAggregate> { it.plays }.thenByDescending { it.listenedMs })
        return resolveRankedSongs(aggregates)
    }

    // ── Internes ─────────────────────────────────────────────────────

    /** Lectures et temps écouté par morceau sur une plage, lus dans les agrégats par jour (plages alignées sur des jours locaux). */
    private suspend fun songAggregates(fromMs: Long, toMs: Long): List<SongPlayAggregate> =
        aggregateDao.getSongAggregates(StatsDays.dayOf(fromMs), StatsDays.dayOf(toMs))

    private suspend fun rangeFor(period: StatsPeriod): LongRange {
        val coverage = getCoverage()
        return period.rangeMs(firstEventAtMs = coverage.firstEventAtMs)
    }

    private suspend fun resolveRankedSongs(aggregates: List<SongPlayAggregate>): List<RankedSong> {
        if (aggregates.isEmpty()) return emptyList()
        val songsById = songRepository.getAllSongsByIdMap()
        return aggregates.mapNotNull { agg ->
            val song = songsById[agg.songId] ?: return@mapNotNull null
            RankedSong(song = song, plays = agg.plays, listenedMs = agg.listenedMs)
        }
    }

    /**
     * Agrège plays/minutes par artiste CANONIQUE sur la plage donnée. Coûte une
     * résolution + normalisation par morceau distinct joué sur la période (pas
     * par événement) — reste rapide même à grande échelle grâce au cache mémoire
     * des normalizers (voir ArtistNormalizer) et au cache de résultat ci-dessous
     * (évite de recalculer plusieurs fois la MÊME plage dans un seul chargement).
     */
    private suspend fun buildArtistAggregates(fromMs: Long, toMs: Long): List<RankedArtist> {
        val cacheKey = fromMs to toMs
        artistAggregatesCache[cacheKey]?.let { if (System.currentTimeMillis() - it.atMs < CACHE_TTL_MS) return it.value }

        val aggregates = songAggregates(fromMs, toMs)
        if (aggregates.isEmpty()) return emptyList<RankedArtist>().also {
            artistAggregatesCache[cacheKey] = TimedEntry(it, System.currentTimeMillis())
        }
        val songsById = songRepository.getAllSongsByIdMap()

        val byArtist = LinkedHashMap<String, RankedArtistAccumulator>()
        for (agg in aggregates) {
            val song = songsById[agg.songId] ?: continue
            val rawArtist = song.artist.ifBlank { song.albumArtist }.ifBlank { StatsUnknown.ARTIST }
            val key = artistNormalizer.canonicalKeyFor(rawArtist)
            val acc = byArtist.getOrPut(key) { RankedArtistAccumulator(key, artistNormalizer.displayNameFor(key)) }
            acc.plays += agg.plays
            acc.listenedMs += agg.listenedMs
        }
        val result = byArtist.values.map { RankedArtist(it.key, it.displayName, it.plays, it.listenedMs) }
        artistAggregatesCache[cacheKey] = TimedEntry(result, System.currentTimeMillis())
        return result
    }

    private suspend fun buildGenreAggregates(fromMs: Long, toMs: Long): List<RankedGenre> {
        val cacheKey = fromMs to toMs
        genreAggregatesCache[cacheKey]?.let { if (System.currentTimeMillis() - it.atMs < CACHE_TTL_MS) return it.value }

        val aggregates = songAggregates(fromMs, toMs)
        if (aggregates.isEmpty()) return emptyList<RankedGenre>().also {
            genreAggregatesCache[cacheKey] = TimedEntry(it, System.currentTimeMillis())
        }
        val songsById = songRepository.getAllSongsByIdMap()

        val byGenre = LinkedHashMap<String, RankedGenreAccumulator>()
        for (agg in aggregates) {
            val song = songsById[agg.songId] ?: continue
            val rawGenre = song.genre.ifBlank { StatsUnknown.GENRE }
            val key = genreNormalizer.canonicalKeyFor(rawGenre)
            val acc = byGenre.getOrPut(key) { RankedGenreAccumulator(key, genreNormalizer.displayNameFor(key)) }
            acc.plays += agg.plays
            acc.listenedMs += agg.listenedMs
        }
        val result = byGenre.values.map { RankedGenre(it.key, it.displayName, it.plays, it.listenedMs) }
        genreAggregatesCache[cacheKey] = TimedEntry(result, System.currentTimeMillis())
        return result
    }

    private class RankedArtistAccumulator(val key: String, val displayName: String) {
        var plays: Int = 0
        var listenedMs: Long = 0L
    }

    private class RankedGenreAccumulator(val key: String, val displayName: String) {
        var plays: Int = 0
        var listenedMs: Long = 0L
    }
}