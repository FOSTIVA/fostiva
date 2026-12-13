package com.fostiva.app.dj.stats.catalog

import com.fostiva.app.R
import com.fostiva.app.dj.stats.model.DailyListened
import com.fostiva.app.dj.stats.model.StatsPeriod
import com.fostiva.app.i18n.UiText
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Fostiva — Page Statistiques : graphes SIMPLES et grand public du Dashboard (voir
 * PatchworkTile / ExpandedStatCard). Pas d'axes, pas de grille, pas de chiffres :
 * le titre de la carte porte déjà la valeur, le graphe n'est là que pour donner la forme.
 * Pure fonction de données — aucun accès base ici, uniquement du [StatCardContent] déjà résolu.
 */
data class ChartBar(val label: String, val value: Float)

data class DualRow(
    /** Ce que représente la ligne (« Dans ta bibliothèque » / « Dans ton écoute »). */
    val caption: UiText,
    /** Valeur nommée (artiste ou genre). */
    val name: String,
    /** 0..1 — part de la bibliothèque ou de l'écoute. */
    val fraction: Float,
    val valueLabel: String,
)

sealed class StatChart {
    /** Barres verticales ; [highlightIndex] = barre mise en avant (la plus haute). */
    data class Bars(val bars: List<ChartBar>, val highlightIndex: Int?) : StatChart()

    /** Anneau de progression. */
    data class Ring(val fraction: Float, val centerLabel: String, val caption: UiText) : StatChart()

    /** Deux barres horizontales comparées (bibliothèque ↔ écoute). */
    data class DualBars(val first: DualRow, val second: DualRow) : StatChart()
}

object StatCharts {

    /** Graphe de la carte, ou null si elle n'en a pas (ou pas assez de données pour un graphe lisible). */
    fun chartFor(
        content: StatCardContent,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StatChart? = when (content) {
        is StatCardContent.TotalListening -> dailyBars(content.period, content.daily, nowMs, zone)

        is StatCardContent.ListeningHabits -> {
            if (content.totals.totalPlays <= 0) null
            else {
                val f = content.totals.completionRatio.coerceIn(0f, 1f)
                StatChart.Ring(f, "${(f * 100).toInt()}%", UiText.res(R.string.stat_chart_ring_completed))
            }
        }

        is StatCardContent.HourHabits -> hourHistogram(content.distribution)

        is StatCardContent.ContrastArtist -> dual(content.contrast.libraryValue, content.contrast.libraryPercentage,
            content.contrast.listenedValue, content.contrast.listenedPercentage)
        is StatCardContent.ContrastGenre -> dual(content.contrast.libraryValue, content.contrast.libraryPercentage,
            content.contrast.listenedValue, content.contrast.listenedPercentage)

        is StatCardContent.FavoritesUsage -> {
            if (content.contrast.totalFavorites <= 0) null
            else StatChart.Ring(
                fraction = content.contrast.playedRatio.coerceIn(0f, 1f),
                centerLabel = "${content.contrast.favoritesPlayedInPeriod}/${content.contrast.totalFavorites}",
                caption = UiText.res(R.string.stat_chart_ring_favorites),
            )
        }

        is StatCardContent.DormantLibrary -> {
            if (content.info.totalLibraryCount <= 0) null
            else {
                val f = content.info.neverPlayedRatio.coerceIn(0f, 1f)
                StatChart.Ring(f, "${(f * 100).toInt()}%", UiText.res(R.string.stat_chart_ring_never))
            }
        }

        else -> null
    }

    private fun dual(libName: String, libFraction: Float, listenedName: String, listenedFraction: Float): StatChart =
        StatChart.DualBars(
            first = DualRow(UiText.res(R.string.stat_chart_dual_library), libName, libFraction.coerceIn(0f, 1f), "${(libFraction * 100).toInt()}%"),
            second = DualRow(UiText.res(R.string.stat_chart_dual_listened), listenedName, listenedFraction.coerceIn(0f, 1f), "${(listenedFraction * 100).toInt()}%"),
        )

    /**
     * Heure d'écoute dominante — SOURCE UNIQUE pour le titre de la carte (« Ton heure de prédilection : 21h »,
     * voir StatNarrator) ET le graphe : les deux ne peuvent plus se contredire. En cas d'égalité, la plus
     * petite heure l'emporte. null s'il n'y a aucune écoute.
     */
    fun peakHour(distribution: Map<Int, Int>): Int? =
        distribution.entries.filter { it.value > 0 }.sortedBy { it.key }.maxByOrNull { it.value }?.key

    /**
     * Histogramme des 24 heures de la journée, barre de l'heure dominante mise en avant. CORRECTIF : le graphe
     * précédent regroupait la journée en 4 plages (nuit / matin / après-midi / soir) alors que le titre annonçait
     * UNE heure — la plage « matin » (6 heures cumulées) pouvait être la plus haute alors que le pic était à 21h.
     * Ici chaque barre est une heure : la plus haute EST l'heure annoncée. Étiquettes : 0h, 6h, 12h, 18h et l'heure
     * du pic (les étiquettes voisines du pic sont retirées pour ne pas se chevaucher).
     */
    private fun hourHistogram(distribution: Map<Int, Int>): StatChart? {
        val peak = peakHour(distribution) ?: return null
        val labelled = (listOf(0, 6, 12, 18).filter { kotlin.math.abs(it - peak) > 2 } + peak).toSet()
        val bars = (0..23).map { hour ->
            ChartBar(if (hour in labelled) "${hour}h" else "", (distribution[hour] ?: 0).toFloat())
        }
        return StatChart.Bars(bars, highlightIndex = peak)
    }

    /**
     * Barres du temps d'écoute (en minutes) sur la FENÊTRE GLISSANTE de la période (voir StatsPeriod) :
     *  - 7 derniers jours  → une barre par jour, étiquetée avec le jour de la semaine (« lun. », « mar. »…) ;
     *  - 30 derniers jours → une barre par tranche de 5 jours, étiquetée avec sa date de début (« 6/9 ») ;
     *  - 12 derniers mois  → une barre par mois (« janv. », « févr. »… ou initiales quand il y en a beaucoup) ;
     *  - depuis toujours   → selon l'ancienneté : jours (≤ 14 j), semaines (≤ 70 j, étiquetées par date de début)
     *                        ou mois.
     * Les barres VIDES en tête (avant la toute première écoute) sont retirées : un historique plus jeune que
     * la fenêtre ne montre pas de jours vides. null si moins de 2 barres (une seule barre n'a pas de sens).
     * Les étiquettes sont toujours des repères lisibles (jour, date, mois) — jamais un numéro sans contexte.
     */
    private fun dailyBars(period: StatsPeriod, daily: List<DailyListened>, nowMs: Long, zone: ZoneId): StatChart? {
        if (period == StatsPeriod.TODAY || daily.isEmpty()) return null
        val byDay = HashMap<Long, Long>()
        for (d in daily) byDay[d.epochDay] = (byDay[d.epochDay] ?: 0L) + d.listenedMs
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val locale = Locale.getDefault()
        fun minutes(day: LocalDate): Float = if (day.isAfter(today)) 0f else (byDay[day.toEpochDay()] ?: 0L) / 60_000f

        // Début du graphe = début de la fenêtre, mais jamais avant la première écoute (pas de barres vides en tête).
        val firstData = LocalDate.ofEpochDay(daily.minOf { it.epochDay })
        val windowStart = when (period) {
            StatsPeriod.WEEK -> today.minusDays((StatsPeriod.WEEK_DAYS - 1).toLong())
            StatsPeriod.MONTH -> today.minusDays((StatsPeriod.MONTH_DAYS - 1).toLong())
            StatsPeriod.YEAR -> today.minusDays((StatsPeriod.YEAR_DAYS - 1).toLong())
            else -> firstData
        }
        val start = if (firstData.isAfter(windowStart)) firstData else windowStart
        val span = ChronoUnit.DAYS.between(start, today) + 1

        // Granularité adaptée à la durée RÉELLEMENT couverte : peu de jours → un jour par barre (même sur
        // « 30 jours » ou « 12 mois »), puis tranches de 5 jours (30 jours), semaines, enfin mois.
        val raw: List<ChartBar> = when {
            span <= 14 -> perDay(start, today, ::minutes, locale)
            period == StatsPeriod.MONTH -> perBucket(start, today, 5, ::minutes)
            span <= 84 -> perBucket(start, today, 7, ::minutes)
            else -> perMonth(start, today, byDay, locale)
        }
        val bars = raw.dropWhile { it.value <= 0f }
        if (bars.size < 2 || bars.all { it.value <= 0f }) return null
        return StatChart.Bars(bars, highlightIndex = bars.indices.maxByOrNull { bars[it].value })
    }

    /** Une barre par jour de [start] à [end] inclus ; étiquette = jour de la semaine (initiale s'il y a plus de 7 barres). */
    private fun perDay(start: LocalDate, end: LocalDate, minutes: (LocalDate) -> Float, locale: Locale): List<ChartBar> {
        val count = (ChronoUnit.DAYS.between(start, end) + 1).toInt().coerceAtLeast(0)
        val style = if (count > 7) TextStyle.NARROW else TextStyle.SHORT
        return (0 until count).map { i ->
            val d = start.plusDays(i.toLong())
            ChartBar(d.dayOfWeek.getDisplayName(style, locale), minutes(d))
        }
    }

    /** Une barre par tranche de [bucketDays] jours depuis [start] jusqu'à [end] ; étiquette = date de début (« 6/9 »). */
    private fun perBucket(start: LocalDate, end: LocalDate, bucketDays: Int, minutes: (LocalDate) -> Float): List<ChartBar> {
        val total = (ChronoUnit.DAYS.between(start, end) + 1).toInt().coerceAtLeast(0)
        val buckets = ((total + bucketDays - 1) / bucketDays).coerceIn(0, 12)
        return (0 until buckets).map { b ->
            val bucketStart = start.plusDays((b * bucketDays).toLong())
            var sum = 0f
            for (k in 0 until bucketDays) sum += minutes(bucketStart.plusDays(k.toLong()))
            ChartBar("${bucketStart.dayOfMonth}/${bucketStart.monthValue}", sum)
        }
    }

    /** Une barre par mois civil depuis le mois de [from] jusqu'au mois de [end] ; nom du mois (initiale s'il y en a plus de 6). */
    private fun perMonth(from: LocalDate, end: LocalDate, byDay: Map<Long, Long>, locale: Locale): List<ChartBar> {
        val perMonth = HashMap<Pair<Int, Month>, Long>()
        for ((epochDay, ms) in byDay) {
            val d = LocalDate.ofEpochDay(epochDay)
            val key = d.year to d.month
            perMonth[key] = (perMonth[key] ?: 0L) + ms
        }
        val months = ArrayList<Pair<Month, Long>>()
        var cursor = from.withDayOfMonth(1)
        while (!cursor.isAfter(end)) {
            months += cursor.month to (perMonth[cursor.year to cursor.month] ?: 0L)
            cursor = cursor.plusMonths(1)
        }
        val last = months.takeLast(12)
        val style = if (last.size > 6) TextStyle.NARROW else TextStyle.SHORT
        return last.map { (month, ms) -> ChartBar(month.getDisplayName(style, locale), ms / 60_000f) }
    }
}