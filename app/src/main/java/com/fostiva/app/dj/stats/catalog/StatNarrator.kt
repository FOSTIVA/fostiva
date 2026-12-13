package com.fostiva.app.dj.stats.catalog

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.fostiva.app.R
import com.fostiva.app.dj.stats.model.StatsPeriod
import com.fostiva.app.dj.stats.model.StatsUnknown
import com.fostiva.app.util.TimeFormatter

/**
 * Fostiva — Page Statistiques : dernière étape de la séparation Metric / Insight /
 * Story (§36 relecture externe). Pure fonction de formulation — aucun accès
 * base de données ici, uniquement du texte à partir de [StatCardContent] déjà
 * résolu. Utilisé par la Story, le Dashboard ET l'export de partage, pour ne
 * jamais désynchroniser trois formulations différentes de la même carte.
 *
 * INTERNATIONALISATION : le texte vient des ressources (`strings_misc.xml`, clés `stat_*`) ; la fonction
 * prend donc un [Context] localisé (celui de l'Activity). Les valeurs de l'utilisateur (titres, artistes,
 * genres) ne sont jamais traduites, sauf les valeurs « inconnu » ([StatsUnknown]).
 */
data class StatNarrative(
    val title: String,
    val body: String,
    /** Version courte pour l'image partagée (voir ShareImageComposer) — jamais de donnée personnelle inutile. */
    val shareCaption: String,
)

object StatNarrator {

    private fun Context.s(@StringRes id: Int, vararg a: Any): String = getString(id, *a)
    private fun Context.q(@PluralsRes id: Int, n: Int, vararg a: Any): String =
        resources.getQuantityString(id, n, *a)

    private fun periodLabel(c: Context, period: StatsPeriod): String = c.s(
        when (period) {
            StatsPeriod.TODAY -> R.string.stat_period_today
            StatsPeriod.WEEK -> R.string.stat_period_week
            StatsPeriod.MONTH -> R.string.stat_period_month
            StatsPeriod.YEAR -> R.string.stat_period_year
            StatsPeriod.LIFETIME -> R.string.stat_period_lifetime
        },
    )

    private fun artistName(c: Context, raw: String) =
        if (raw.equals(StatsUnknown.ARTIST, ignoreCase = true)) c.s(R.string.unknown_artist) else raw

    private fun genreName(c: Context, raw: String) =
        if (raw.equals(StatsUnknown.GENRE, ignoreCase = true)) c.s(R.string.unknown_genre) else raw

    private fun pct(r: Float) = (r * 100).toInt()

    fun narrate(c: Context, content: StatCardContent): StatNarrative = when (content) {
        is StatCardContent.CoverageIntro -> {
            val cov = content.coverage
            val label = c.s(if (cov.daysSinceFirstEvent < 365) R.string.stat_coverage_title_since else R.string.stat_coverage_title_year)
            // daysSinceFirstEvent est un temps ÉCOULÉ (0 pendant tout le premier jour) ; distinctDaysWithActivity
            // compte des jours calendaires actifs — déjà à 1 dès la première écoute du jour.
            val duration = if (cov.distinctDaysWithActivity <= 1) c.s(R.string.stat_coverage_first_day)
            else c.q(R.plurals.stat_coverage_active_days, cov.distinctDaysWithActivity, cov.distinctDaysWithActivity)
            StatNarrative(label, c.s(R.string.stat_coverage_body, duration, c.s(cov.confidenceLevel.labelRes)), label)
        }

        is StatCardContent.TotalListening -> {
            val duration = TimeFormatter.formatPlaylistDuration(content.totals.totalListenedMs)
            val period = periodLabel(c, content.period)
            StatNarrative(
                title = duration,
                body = c.q(R.plurals.stat_total_body, content.totals.totalPlays, content.totals.totalPlays, period),
                shareCaption = c.s(R.string.stat_total_share, duration, period),
            )
        }

        is StatCardContent.TopArtist -> {
            val period = periodLabel(c, content.period)
            val name = artistName(c, content.artist.displayName)
            val lead = if (content.rank <= 1) c.s(R.string.stat_top_artist_first) else c.s(R.string.stat_top_artist_ranked, content.rank)
            StatNarrative(name, c.q(R.plurals.stat_top_artist_body, content.artist.plays, content.artist.plays, lead, period),
                c.s(R.string.stat_top_artist_share, content.rank, period, name))
        }

        is StatCardContent.TopSongByPlays -> {
            val period = periodLabel(c, content.period)
            val title = content.song.song.title
            val lead = if (content.rank <= 1) c.s(R.string.stat_top_song_first) else c.s(R.string.stat_top_song_ranked, content.rank)
            StatNarrative(title, c.q(R.plurals.stat_top_song_body, content.song.plays, content.song.plays, lead, period),
                c.s(R.string.stat_top_song_share, content.rank, period, title))
        }

        is StatCardContent.TopSongByMinutes -> {
            val duration = TimeFormatter.formatPlaylistDuration(content.song.listenedMs)
            StatNarrative(
                title = content.song.song.title,
                body = c.s(R.string.stat_top_song_minutes_body, periodLabel(c, content.period), duration),
                shareCaption = c.s(R.string.stat_title_dash_value, content.song.song.title, duration),
            )
        }

        is StatCardContent.TopGenre -> {
            val period = periodLabel(c, content.period)
            val name = genreName(c, content.genre.displayName)
            val lead = if (content.rank <= 1) c.s(R.string.stat_top_genre_first) else c.s(R.string.stat_top_genre_ranked, content.rank)
            StatNarrative(name, c.q(R.plurals.stat_top_genre_body, content.genre.plays, content.genre.plays, lead, period),
                c.s(R.string.stat_top_genre_share, content.rank, period, name))
        }

        is StatCardContent.Diversity -> {
            val period = periodLabel(c, content.period)
            StatNarrative(
                title = c.q(R.plurals.stat_diversity_title, content.totals.uniqueArtistsCount, content.totals.uniqueArtistsCount),
                body = c.q(R.plurals.stat_diversity_body, content.totals.uniqueSongsCount, content.totals.uniqueSongsCount, period),
                shareCaption = c.q(R.plurals.stat_diversity_share, content.totals.uniqueArtistsCount, content.totals.uniqueArtistsCount, period),
            )
        }

        is StatCardContent.ListeningHabits -> {
            val ratio = pct(content.totals.completionRatio)
            val skip = pct(content.totals.skipRatio)
            StatNarrative(
                title = c.s(R.string.stat_habits_title, ratio),
                body = if (ratio >= 70) c.s(R.string.stat_habits_body_completer) else c.s(R.string.stat_habits_body_explorer, skip),
                shareCaption = c.s(R.string.stat_habits_share, ratio, periodLabel(c, content.period)),
            )
        }

        is StatCardContent.HourHabits -> {
            // Même fonction que le graphe (StatCharts.peakHour) : titre et barre mise en avant ne peuvent pas diverger.
            val peakHour = StatCharts.peakHour(content.distribution)
            val hourLabel = if (peakHour != null) c.s(R.string.stat_hour_label, peakHour) else "—"
            StatNarrative(
                title = c.s(R.string.stat_hour_title, hourLabel),
                body = c.s(R.string.stat_hour_body, periodLabel(c, content.period)),
                shareCaption = c.s(R.string.stat_hour_share, hourLabel),
            )
        }

        is StatCardContent.MostReplayed -> StatNarrative(
            title = content.song.song.title,
            body = c.q(R.plurals.stat_most_replayed_body, content.song.plays, content.song.plays),
            shareCaption = c.s(R.string.stat_most_replayed_share, content.song.song.title),
        )

        is StatCardContent.LongestSession -> {
            val duration = TimeFormatter.formatPlaylistDuration(content.session.longestSessionMs)
            // Temps d'ENGAGEMENT continu (du premier au dernier événement, sans 20 min de silence) — pas le
            // temps de musique réellement entendue (voir « Temps total écouté », une métrique différente).
            StatNarrative(duration, c.s(R.string.stat_longest_session_body), c.s(R.string.stat_longest_session_share, duration))
        }

        is StatCardContent.Discovery -> StatNarrative(
            title = content.highlight.song.title,
            body = c.q(R.plurals.stat_discovery_body, content.highlight.ownedForDays, content.highlight.ownedForDays),
            shareCaption = c.s(R.string.stat_discovery_share, content.highlight.song.title),
        )

        is StatCardContent.Comeback -> {
            val name = artistName(c, content.highlight.displayName)
            StatNarrative(name, c.q(R.plurals.stat_comeback_body, content.highlight.silenceDays, content.highlight.silenceDays),
                c.s(R.string.stat_comeback_share, name))
        }

        is StatCardContent.DormantLibrary -> {
            val p = pct(content.info.neverPlayedRatio)
            StatNarrative(
                title = c.s(R.string.stat_dormant_title, p),
                body = c.q(R.plurals.stat_dormant_body, content.info.neverPlayedCount, content.info.neverPlayedCount),
                shareCaption = c.s(R.string.stat_dormant_share, p),
            )
        }

        is StatCardContent.ContrastArtist -> contrast(c, content.contrast.label.asString(c), content.contrast.libraryValue, content.contrast.libraryPercentage,
            content.contrast.listenedValue, content.contrast.listenedPercentage) { ctx, n -> artistName(ctx, n) }

        is StatCardContent.ContrastGenre -> contrast(c, content.contrast.label.asString(c), content.contrast.libraryValue, content.contrast.libraryPercentage,
            content.contrast.listenedValue, content.contrast.listenedPercentage) { ctx, n -> genreName(ctx, n) }

        is StatCardContent.FavoritesUsage -> {
            val period = periodLabel(c, content.period)
            StatNarrative(
                title = c.s(R.string.stat_favorites_title, content.contrast.favoritesPlayedInPeriod, content.contrast.totalFavorites),
                body = c.s(R.string.stat_favorites_body, period),
                shareCaption = c.s(R.string.stat_favorites_share, content.contrast.favoritesPlayedInPeriod, period),
            )
        }
    }

    private fun contrast(
        c: Context, label: String,
        libValue: String, libPct: Float, listenedValue: String, listenedPct: Float,
        name: (Context, String) -> String,
    ): StatNarrative = StatNarrative(
        title = label,
        body = c.s(R.string.stat_contrast_body, name(c, libValue), pct(libPct), name(c, listenedValue), pct(listenedPct)),
        shareCaption = label,
    )
}