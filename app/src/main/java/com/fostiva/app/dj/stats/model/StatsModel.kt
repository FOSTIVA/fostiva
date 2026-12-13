package com.fostiva.app.dj.stats.model

import androidx.annotation.StringRes
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.UiText
import java.util.Calendar

/**
 * Fostiva — Page Statistiques : périodes standard proposées par le dashboard/la
 * story. [rangeMs] calcule les bornes [from, to] en millisecondes epoch, en tenant
 * compte du calendrier LOCAL (minuit local de l'utilisateur, pas UTC).
 *
 * Les périodes WEEK / MONTH / YEAR sont GLISSANTES (« les 7 / 30 / 365 derniers jours »,
 * jour courant inclus) et non calendaires : une semaine calendaire commencée lundi montre
 * des jours vides jusqu'au dimanche, alors qu'une fenêtre glissante est toujours pleine —
 * et c'est ce qu'on veut montrer (et partager) : de l'écoute réelle, jour après jour.
 */
enum class StatsPeriod {
    TODAY, WEEK, MONTH, YEAR, LIFETIME;

    fun rangeMs(now: Long = System.currentTimeMillis(), firstEventAtMs: Long? = null): LongRange {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        return when (this) {
            TODAY -> {
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                cal.timeInMillis..now
            }
            WEEK -> startOfDayMinus(cal, WEEK_DAYS - 1)..now
            MONTH -> startOfDayMinus(cal, MONTH_DAYS - 1)..now
            YEAR -> startOfDayMinus(cal, YEAR_DAYS - 1)..now
            LIFETIME -> (firstEventAtMs ?: now)..now
        }
    }

    /** Minuit local d'il y a [daysBack] jours (0 = aujourd'hui), en epoch ms. Modifie [cal]. */
    private fun startOfDayMinus(cal: Calendar, daysBack: Int): Long {
        cal.add(Calendar.DAY_OF_YEAR, -daysBack)
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    companion object {
        const val WEEK_DAYS = 7
        const val MONTH_DAYS = 30
        const val YEAR_DAYS = 365
    }
}

/**
 * Niveau de confiance interne (voir §4 de la relecture externe) : permet au
 * moteur de décider si une statistique mérite d'être racontée comme une vérité
 * personnelle ou si elle est encore trop jeune pour être affichée telle quelle.
 * Segmentation reprise telle quelle depuis la relecture — voir
 * [StatCardScorer] pour son usage dans l'éligibilité des cartes.
 */
/** [displayLabel] : nom FRANÇAIS réservé aux logs ; [labelRes] : libellé affiché (traduit). */
enum class ConfidenceLevel(val displayLabel: String, @StringRes val labelRes: Int) {
    EMERGENT("Émergent", R.string.stat_confidence_emerging),
    PRELIMINAIRE("Préliminaire", R.string.stat_confidence_preliminary),
    FIABLE("Fiable", R.string.stat_confidence_reliable),
    SOLIDE("Solide", R.string.stat_confidence_solid),
    ANNUEL("Annuel", R.string.stat_confidence_annual);

    companion object {
        fun fromDaysSinceFirstEvent(days: Int): ConfidenceLevel = when {
            days < 7 -> EMERGENT
            days < 30 -> PRELIMINAIRE
            days < 90 -> FIABLE
            days < 365 -> SOLIDE
            else -> ANNUEL
        }
    }
}

/**
 * Couverture temporelle de l'historique (voir §3 de la relecture externe) —
 * "cette statistique est basée sur 7 mois et 23 jours d'écoute".
 */
data class CoverageInfo(
    val firstEventAtMs: Long?,
    val daysSinceFirstEvent: Int,
    val distinctDaysWithActivity: Int,
    val confidenceLevel: ConfidenceLevel,
) {
    val hasAnyHistory: Boolean get() = firstEventAtMs != null
}

/**
 * Temps d'écoute réel (listened_ms) d'un jour calendaire LOCAL — [epochDay] = nombre de jours
 * depuis le 1970-01-01 dans le fuseau de l'utilisateur (même valeur que LocalDate.toEpochDay()).
 * Sert aux graphes en barres du Dashboard (voir StatCharts).
 */
data class DailyListened(val epochDay: Long, val listenedMs: Long)

/** Totaux agrégés sur une période donnée (jamais sommés depuis un cache journalier — voir StatsRepository). */
data class PeriodTotals(
    val totalListenedMs: Long,
    val totalPlays: Int,
    val completedCount: Int,
    val skippedCount: Int,
    val seekBackCount: Int,
    val immediateReplayCount: Int,
    val pausedLongCount: Int,
    val favoritedCount: Int,
    val uniqueSongsCount: Int,
    val uniqueArtistsCount: Int,
) {
    val completionRatio: Float
        get() = if (totalPlays == 0) 0f else completedCount.toFloat() / totalPlays.toFloat()
    val skipRatio: Float
        get() = if (totalPlays == 0) 0f else skippedCount.toFloat() / totalPlays.toFloat()

    companion object {
        val EMPTY = PeriodTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}

data class RankedSong(
    val song: Song,
    val plays: Int,
    val listenedMs: Long,
)

data class RankedArtist(
    val canonicalKey: String,
    val displayName: String,
    val plays: Int,
    val listenedMs: Long,
)

data class RankedGenre(
    val canonicalKey: String,
    val displayName: String,
    val plays: Int,
    val listenedMs: Long,
)

/** Sessions d'écoute continues (voir ListeningSessionEntity). */
data class SessionStats(
    val totalSessions: Int,
    val longestSessionMs: Long,
    val longestSessionStartedAtMs: Long?,
    val averageSessionMs: Long,
)

/** "Bibliothèque dormante" (voir §18 de la relecture externe). */
data class DormantLibraryInfo(
    val neverPlayedCount: Int,
    val totalLibraryCount: Int,
    val samplePreview: List<Song>,
) {
    val neverPlayedRatio: Float
        get() = if (totalLibraryCount == 0) 0f else neverPlayedCount.toFloat() / totalLibraryCount.toFloat()
}

/** "Découverte du moment" (voir §15 de la relecture externe) — possédé depuis longtemps, écouté récemment. */
data class DiscoveryHighlight(
    val song: Song,
    val ownedForDays: Int,
    val firstPlayedAtMs: Long,
)

/** "Comeback" / "trésors retrouvés" (voir §16/18), dérivé de dj_episode — voir EpisodicMemory. */
data class ComebackHighlight(
    val entityType: String,
    val displayName: String,
    val lastSeenAtMs: Long,
    val silenceDays: Int,
)

/** Catégorie "Contrastes" (voir §17 de la relecture externe). */
data class ContrastPair(
    val label: UiText,
    val libraryValue: String,
    val libraryPercentage: Float,
    val listenedValue: String,
    val listenedPercentage: Float,
)

data class FavoritesContrast(
    val totalFavorites: Int,
    val favoritesPlayedInPeriod: Int,
) {
    val playedRatio: Float
        get() = if (totalFavorites == 0) 0f else favoritesPlayedInPeriod.toFloat() / totalFavorites.toFloat()
}
/**
 * Valeurs « inconnu » utilisées comme CLÉS d'agrégation dans les statistiques. Elles ne sont jamais affichées
 * telles quelles : [com.fostiva.app.dj.stats.catalog.StatNarrator] les remplace par le texte traduit.
 */
object StatsUnknown {
    const val ARTIST = "Artiste inconnu"
    const val GENRE = "Genre inconnu"
}