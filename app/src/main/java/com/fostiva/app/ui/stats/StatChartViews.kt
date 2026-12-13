package com.fostiva.app.ui.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fostiva.app.dj.stats.catalog.DualRow
import com.fostiva.app.dj.stats.catalog.StatChart
import com.fostiva.app.i18n.UiText

/**
 * Fostiva — Page Statistiques : rendu des graphes simples du Dashboard (voir StatChart).
 * Tout est en blanc translucide : lisible sur n'importe quel fond coloré des cadres, sans
 * dépendre de la palette. Les graphes se « construisent » à l'apparition (une fois), puis
 * restent fixes — l'image partagée capture donc toujours le graphe terminé.
 */

/** Hauteur minimale (dp) sous laquelle un graphe n'est plus lisible — le cadre l'omet alors. */
fun minChartHeightDp(chart: StatChart): Int = when (chart) {
    is StatChart.Bars -> 56
    is StatChart.Ring -> 72
    is StatChart.DualBars -> 84
}

@Composable
fun StatChartView(chart: StatChart, compact: Boolean, modifier: Modifier = Modifier) {
    val grow = remember(chart) { Animatable(0f) }
    LaunchedEffect(chart) { grow.animateTo(1f, tween(durationMillis = 750, easing = FastOutSlowInEasing)) }

    when (chart) {
        is StatChart.Bars -> BarsChart(chart, compact, grow.value, modifier)
        is StatChart.Ring -> RingChart(chart, compact, grow.value, modifier)
        is StatChart.DualBars -> DualBarsChart(chart, compact, grow.value, modifier)
    }
}

@Composable
private fun BarsChart(chart: StatChart.Bars, compact: Boolean, progress: Float, modifier: Modifier) {
    val bars = chart.bars
    Column(modifier = modifier) {
        Canvas(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val n = bars.size
            val gap = size.width * (if (n > 8) 0.02f else 0.05f)
            val barWidth = (size.width - gap * (n - 1)) / n
            val maxValue = bars.maxOf { it.value }.coerceAtLeast(0.0001f)
            val minBar = 3.dp.toPx()
            val radius = (barWidth / 2f).coerceAtMost(10.dp.toPx())

            bars.forEachIndexed { i, bar ->
                val isTop = i == chart.highlightIndex
                val fullHeight = if (bar.value <= 0f) minBar else (bar.value / maxValue * size.height).coerceAtLeast(minBar)
                val barHeight = (fullHeight * progress).coerceAtLeast(minBar.coerceAtMost(fullHeight))
                val color = when {
                    bar.value <= 0f -> Color.White.copy(alpha = 0.22f)
                    isTop -> Color.White
                    else -> Color.White.copy(alpha = 0.5f)
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(i * (barWidth + gap), size.height - barHeight),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            bars.forEachIndexed { i, bar ->
                Text(
                    text = bar.label,
                    // Étiquette centrée sous SA barre mais autorisée à déborder de sa colonne : indispensable
                    // quand il y a beaucoup de barres fines (histogramme des 24 heures : « 0h », « 6h »…
                    // ne tiennent pas dans 6 dp). Les barres sans étiquette ont un texte vide.
                    modifier = Modifier.weight(1f).wrapContentWidth(unbounded = true),
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Visible,
                    fontSize = if (compact) 9.sp else 12.sp,
                    fontWeight = if (i == chart.highlightIndex) FontWeight.Bold else FontWeight.Normal,
                    color = Color.White.copy(alpha = if (i == chart.highlightIndex) 1f else 0.75f),
                )
            }
        }
    }
}

@Composable
private fun RingChart(chart: StatChart.Ring, compact: Boolean, progress: Float, modifier: Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = size.minDimension * 0.13f
            val diameter = size.minDimension - stroke
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            drawArc(
                color = Color.White.copy(alpha = 0.22f),
                startAngle = -90f, sweepAngle = 360f, useCenter = false,
                topLeft = topLeft, size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = Color.White,
                startAngle = -90f, sweepAngle = 360f * chart.fraction.coerceIn(0f, 1f) * progress, useCenter = false,
                topLeft = topLeft, size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = chart.centerLabel,
                style = MaterialTheme.typography.titleLarge,
                fontSize = if (compact) 18.sp else 34.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 1,
            )
            if (!compact) {
                Text(
                    text = chart.caption.asString(),
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun DualBarsChart(chart: StatChart.DualBars, compact: Boolean, progress: Float, modifier: Modifier) {
    // Les deux barres sont comparées entre elles : la plus grande remplit la piste.
    val maxFraction = maxOf(chart.first.fraction, chart.second.fraction, 0.0001f)
    Column(modifier = modifier, verticalArrangement = Arrangement.SpaceEvenly) {
        DualBarRow(chart.first, maxFraction, compact, progress, emphasized = chart.first.fraction >= chart.second.fraction)
        DualBarRow(chart.second, maxFraction, compact, progress, emphasized = chart.second.fraction > chart.first.fraction)
    }
}

@Composable
private fun DualBarRow(row: DualRow, maxFraction: Float, compact: Boolean, progress: Float, emphasized: Boolean) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = row.caption.asString(),
            fontSize = if (compact) 9.sp else 12.sp,
            color = Color.White.copy(alpha = 0.7f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.name,
                modifier = Modifier.weight(1f),
                fontSize = if (compact) 12.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.valueLabel,
                fontSize = if (compact) 12.sp else 17.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 1,
            )
        }
        Canvas(modifier = Modifier.fillMaxWidth().height(if (compact) 7.dp else 12.dp).padding(top = 2.dp)) {
            val radius = size.height / 2f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                size = size,
                cornerRadius = CornerRadius(radius, radius),
            )
            val fill = (row.fraction / maxFraction).coerceIn(0f, 1f) * progress
            if (fill > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = if (emphasized) 1f else 0.6f),
                    size = Size((size.width * fill).coerceAtLeast(size.height), size.height),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
        }
    }
}