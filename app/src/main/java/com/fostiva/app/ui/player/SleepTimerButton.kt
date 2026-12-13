package com.fostiva.app.ui.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.timer.formatTimerHm

/**
 * Fostiva — Bouton minuteur de l'écran Lecture (sur la rangée du ♥, aligné à GAUCHE depuis l'ajout du ⋮ à droite).
 *
 * ════════════════════════════════════════════════════════════════════
 * DEUX ÉTATS (voir discussion)
 * ════════════════════════════════════════════════════════════════════
 *
 * - AUCUN minuteur : icône « chronomètre » (même teinte discrète que les autres boutons
 *   secondaires : blanc 50 %).
 * - Minuteur EN COURS : l'icône est REMPLACÉE par le temps restant « H:MM » (jamais de secondes).
 *   Texte volontairement sobre : petite taille, blanc ~65 % (pas de couleur d'accent, pas de gras,
 *   pas de clignotement). Il est là pour INFORMER, pas pour mettre la pression. Chiffres à chasse
 *   fixe ("tnum") : le texte ne « saute » pas d'un chiffre à l'autre quand la minute change.
 *   Le passage icône ↔ texte se fait en fondu doux ; le changement de minute, lui, est instantané.
 *
 * v2 — CRITÈRE « MORCEAUX » : si le minuteur compte des morceaux, le texte devient « 3 ♪ » (morceaux à suivre) ;
 *   si les deux critères sont actifs, deux petites lignes empilées : « 0:25 » puis « 3♪ » (le premier atteint coupe).
 *
 * Dans les deux cas le bouton fait 48 dp de large — exactement la taille de l'IconButton du bouton
 * Répéter (rangée 1) : avec le même retrait horizontal de 4 dp que cette rangée, les deux centres
 * sont ALIGNÉS verticalement. Toucher le bouton (icône ou chiffres) ouvre la page Minuteur.
 *
 * @param remainingMinutes minutes restantes (arrondi au-dessus), ou null si pas de critère durée
 * @param songsLeft        morceaux restant à suivre après le morceau en cours, ou null si pas de critère morceaux
 */
@Composable
fun SleepTimerButton(
    remainingMinutes: Int?,
    songsLeft: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActive = remainingMinutes != null || songsLeft != null

    // Dernières valeurs affichées : pendant le fondu de SORTIE (annulation / fin du minuteur),
    // les paramètres sont déjà null alors que le texte est encore visible → sans ça il
    // afficherait brièvement « 0:00 », exactement ce qu'on veut éviter.
    val lastShown = remember { intArrayOf(0, -1) }   // [minutes, morceaux (-1 = aucun)]
    if (isActive) {
        lastShown[0] = remainingMinutes ?: -1
        lastShown[1] = songsLeft ?: -1
    }

    // Description d'accessibilité résolue ICI (le bloc semantics n'est pas composable).
    val timerDescription = when {
        remainingMinutes != null && songsLeft != null ->
            stringResource(
                R.string.sleep_timer_cd_both,
                formatTimerHm(remainingMinutes),
                quantityString(R.plurals.sleep_timer_songs_to_go, songsLeft, songsLeft),
            )
        remainingMinutes != null -> stringResource(R.string.sleep_timer_cd_time, formatTimerHm(remainingMinutes))
        songsLeft != null ->
            stringResource(R.string.sleep_timer_cd_songs, quantityString(R.plurals.sleep_timer_songs_to_go, songsLeft, songsLeft))
        else -> stringResource(R.string.sleep_timer_cd_idle)
    }

    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = timerDescription },
    ) {
        Crossfade(
            targetState = isActive,
            animationSpec = tween(300),
            label = "SleepTimerIconOrText",
        ) { active ->
            if (!active) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null, // décrit par le semantics du bouton
                    tint = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.size(24.dp),
                )
            } else {
                val minutes = remainingMinutes ?: lastShown[0].takeIf { it >= 0 }
                val songs = songsLeft ?: lastShown[1].takeIf { it >= 0 }
                val both = minutes != null && songs != null
                val textColor = Color.White.copy(alpha = 0.65f)
                val size = if (both) 12.sp else 15.sp
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (minutes != null) {
                        TimerText(formatTimerHm(minutes), size, textColor)
                    }
                    if (songs != null) {
                        TimerText(if (both) "$songs♪" else "$songs ♪", size, textColor)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimerText(text: String, size: androidx.compose.ui.unit.TextUnit, color: Color) {
    Text(
        text = text,
        style = TextStyle(fontFeatureSettings = "tnum"),
        color = color,
        fontSize = size,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
    )
}