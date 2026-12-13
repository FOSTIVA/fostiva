package com.fostiva.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Fostiva — Sélecteur de mode de la page Statistiques (Story / Tableau de bord).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — remplace le SegmentedButton Material 3 de [StatsScreen]
 * ════════════════════════════════════════════════════════════════════
 * Problème d'origine : le SegmentedButton Material 3 calcule sa largeur sur le MOT le plus long de chaque
 * libellé. « Tableau de bord » (deux ou trois mots) passait donc sur plusieurs lignes : le bouton devenait
 * plus HAUT et plus étroit que « Story ». L'écart changeait selon la langue.
 *
 * Règles de ce composant (identiques dans toutes les langues) :
 *  - un libellé tient TOUJOURS sur une seule ligne (la largeur s'adapte, pas la hauteur) ;
 *  - tous les segments ont exactement la MÊME largeur (celle du libellé le plus long) et la même hauteur ;
 *  - si l'écran est vraiment trop étroit, la taille du texte diminue de façon commune à tous les segments
 *    (jamais de retour à la ligne, jamais d'un segment plus petit que l'autre).
 * Les couleurs viennent du thème en cours : Story = thème de l'application, Tableau de bord = schéma clair
 * forcé par [StatsScreen] — le composant ne choisit aucune couleur lui-même.
 */
@Composable
fun StatsModeSwitch(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onLog: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(percent = 50)
    // Taille de texte COMMUNE à tous les segments : réduite par palier tant qu'un libellé déborde.
    var textSizeSp by remember(labels) { mutableFloatStateOf(MAX_TEXT_SP) }
    // Dimensions mesurées (log de contrôle : largeurs et hauteurs doivent être identiques).
    val widths = remember(labels) { IntArray(labels.size) }
    val heights = remember(labels) { IntArray(labels.size) }
    var measuredTick by remember(labels) { mutableIntStateOf(0) }

    LaunchedEffect(measuredTick, textSizeSp) {
        if (widths.all { it > 0 }) {
            val same = widths.distinct().size == 1 && heights.distinct().size == 1
            onLog(
                "sélecteur de mode — segments mesurés : " +
                        labels.indices.joinToString(" | ") { "« ${labels[it]} » ${widths[it]}×${heights[it]} px" } +
                        " · texte ${"%.0f".format(textSizeSp)} sp · " +
                        if (same) "tailles IDENTIQUES" else "⚠ tailles DIFFÉRENTES"
            )
        }
    }

    Row(
        modifier = modifier
            .width(IntrinsicSize.Max)
            .height(IntrinsicSize.Min)
            .defaultMinSize(minHeight = MIN_HEIGHT)
            .clip(shape)
            .border(1.dp, colors.outline, shape)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outline))
            Box(
                modifier = Modifier
                    .weight(1f)                      // largeurs égales : celle du libellé le plus long
                    .fillMaxHeight()                 // hauteurs égales
                    .onSizeChanged { widths[index] = it.width; heights[index] = it.height; measuredTick++ }
                    .background(if (selected) colors.secondaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(index) })
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontSize = textSizeSp.sp,
                    // Même graisse pour tous les états : sélectionner un segment ne doit jamais changer sa largeur.
                    fontWeight = FontWeight.Medium,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    onTextLayout = { result ->
                        if (result.didOverflowWidth && textSizeSp > MIN_TEXT_SP) {
                            textSizeSp = (textSizeSp - TEXT_STEP_SP).coerceAtLeast(MIN_TEXT_SP)
                            onLog("sélecteur de mode — « $label » déborde : texte réduit à ${"%.0f".format(textSizeSp)} sp pour tous les segments")
                        }
                    },
                )
            }
        }
    }
}

private val MIN_HEIGHT = 40.dp
private const val MAX_TEXT_SP = 14f
private const val MIN_TEXT_SP = 10f
private const val TEXT_STEP_SP = 1f