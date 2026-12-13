package com.fostiva.app.dj.stats.catalog

import com.fostiva.app.dj.stats.model.ComebackHighlight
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

/**
 * Fostiva — Page Statistiques : contenu déjà résolu d'une carte (données prêtes,
 * plus aucun accès base de données nécessaire) — voir StatsViewModel pour la
 * construction, et StatCardViews.kt pour le rendu Compose de chaque variante.
 *
 * Séparation Metric / Insight / Story reprise du §36 de la relecture externe :
 * [StatCardContent] correspond à la Metric+Insight (les données et ce qu'elles
 * signifient), la Story (le texte final affiché) est produite par
 * `StatNarrator` au moment du rendu, pour permettre de varier la formulation
 * sans dupliquer la logique de récupération des données.
 */
sealed class StatCardContent(open val id: String, open val category: StatCardCategory) {

    data class CoverageIntro(
        val coverage: CoverageInfo,
    ) : StatCardContent(StatCardIds.COVERAGE_INTRO, StatCardCategory.IDENTITE)

    data class TotalListening(
        val totals: PeriodTotals,
        val period: StatsPeriod,
        /** Temps d'écoute par jour (graphe du Dashboard) — vide pour la Story, qui n'a pas de graphe. */
        val daily: List<DailyListened> = emptyList(),
    ) : StatCardContent(StatCardIds.TOTAL_LISTENING, StatCardCategory.IDENTITE)

    data class TopArtist(
        val artist: RankedArtist,
        val period: StatsPeriod,
        /** 1 = artiste n°1 (carte du catalogue) ; ≥ 2 = cartes de rang du feed infini du Dashboard. */
        val rank: Int = 1,
    ) : StatCardContent(StatCardIds.ranked(StatCardIds.TOP_ARTIST, rank), StatCardCategory.IDENTITE)

    data class TopSongByPlays(
        val song: RankedSong,
        val period: StatsPeriod,
        val rank: Int = 1,
    ) : StatCardContent(StatCardIds.ranked(StatCardIds.TOP_SONG_PLAYS, rank), StatCardCategory.IDENTITE)

    data class TopSongByMinutes(
        val song: RankedSong,
        val period: StatsPeriod,
    ) : StatCardContent(StatCardIds.TOP_SONG_MINUTES, StatCardCategory.IDENTITE)

    data class TopGenre(
        val genre: RankedGenre,
        val period: StatsPeriod,
        val rank: Int = 1,
    ) : StatCardContent(StatCardIds.ranked(StatCardIds.TOP_GENRE, rank), StatCardCategory.IDENTITE)

    data class Diversity(
        val totals: PeriodTotals,
        val period: StatsPeriod,
    ) : StatCardContent(StatCardIds.DIVERSITY, StatCardCategory.HABITUDES)

    data class ListeningHabits(
        val totals: PeriodTotals,
        val period: StatsPeriod,
    ) : StatCardContent(StatCardIds.LISTENING_HABITS, StatCardCategory.HABITUDES)

    data class HourHabits(
        val distribution: Map<Int, Int>,
        val period: StatsPeriod,
    ) : StatCardContent(StatCardIds.HOUR_HABITS, StatCardCategory.HABITUDES)

    data class MostReplayed(
        val song: RankedSong,
    ) : StatCardContent(StatCardIds.MOST_REPLAYED, StatCardCategory.RECORDS)

    data class LongestSession(
        val session: SessionStats,
    ) : StatCardContent(StatCardIds.LONGEST_SESSION, StatCardCategory.RECORDS)

    data class Discovery(
        val highlight: DiscoveryHighlight,
    ) : StatCardContent(StatCardIds.DISCOVERY_OF_THE_MOMENT, StatCardCategory.DECOUVERTE)

    data class Comeback(
        val highlight: ComebackHighlight,
    ) : StatCardContent(StatCardIds.COMEBACK, StatCardCategory.DECOUVERTE)

    data class DormantLibrary(
        val info: DormantLibraryInfo,
    ) : StatCardContent(StatCardIds.DORMANT_LIBRARY, StatCardCategory.BIBLIOTHEQUE)

    data class ContrastArtist(
        val contrast: ContrastPair,
    ) : StatCardContent(StatCardIds.CONTRAST_ARTIST, StatCardCategory.CONTRASTES)

    data class ContrastGenre(
        val contrast: ContrastPair,
    ) : StatCardContent(StatCardIds.CONTRAST_GENRE, StatCardCategory.CONTRASTES)

    data class FavoritesUsage(
        val contrast: FavoritesContrast,
        val period: StatsPeriod,
    ) : StatCardContent(StatCardIds.FAVORITES_USAGE, StatCardCategory.CONTRASTES)
}

/** Carte notée, prête à être triée pour le dashboard (voir StatCardScorer). */
data class ScoredStatCard(
    val content: StatCardContent,
    val score: Float,
)