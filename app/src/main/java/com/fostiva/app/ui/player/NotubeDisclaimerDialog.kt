package com.fostiva.app.ui.player

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.ui.theme.NeutralDark700
import com.fostiva.app.ui.theme.NeutralDark800

/**
 * Fostiva — Conditions d'utilisation du lien de téléchargement (Notube), affichées AVANT d'ouvrir le site.
 *
 * REFONTE (décision de l'éditeur : lien conservé, protection juridique maximale) :
 *  - PREMIÈRE FOIS (ou texte modifié, voir [NotubeLink.TERMS_VERSION]) : texte complet, défilant, en 7 parties (nature du
 *    lien = téléchargeur YouTube tiers, engagements de l'utilisateur, absence d'incitation, responsabilité, site tiers, preuve
 *    de l'accord, refus) + CASE À COCHER obligatoire. « Continuer » reste grisé tant qu'elle n'est pas cochée ; le cochage
 *    est enregistré sur le téléphone ([onConfirm] reçoit `newlyAccepted = true`).
 *  - LES FOIS SUIVANTES : rappel court (on quitte Fostiva, pubs à ignorer) + date de l'accord + bouton pour relire les
 *    conditions.
 *
 * Style : mêmes neutres que l'écran Lecture (NeutralDark800 / NeutralDark700, texte blanc) quel que soit le thème système, et
 * l'accent de la pochette ([accentColor]).
 *
 * @param alreadyAccepted   l'utilisateur a déjà accepté la version actuelle du texte
 * @param acceptedOnText    date de l'accord déjà donné, déjà mise en forme (null si jamais accepté)
 * @param onConfirm         « Continuer » ; `newlyAccepted` = la case vient d'être cochée (à enregistrer)
 */
@Composable
fun NotubeDisclaimerDialog(
    accentColor: Color,
    alreadyAccepted: Boolean,
    acceptedOnText: String?,
    onConfirm: (newlyAccepted: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var showTerms by remember { mutableStateOf(!alreadyAccepted) }
    var checked by remember { mutableStateOf(false) }
    val canContinue = alreadyAccepted || checked

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = NeutralDark800,
        shape = RoundedCornerShape(24.dp),
        iconContentColor = accentColor,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        icon = {
            Icon(imageVector = NotubeDownloadIcon, contentDescription = null, modifier = Modifier.size(28.dp))
        },
        title = {
            Text(
                text = stringResource(R.string.notube_title),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            ) {
                if (showTerms) {
                    Text(
                        text = stringResource(R.string.notube_terms_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    TERMS.forEach { (title, body) -> TermsSection(title, body) }
                    if (alreadyAccepted) {
                        Text(
                            text = stringResource(R.string.notube_terms_accepted_on, acceptedOnText.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = accentColor,
                        )
                    } else {
                        // Case à cocher : toute la ligne est cliquable.
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(NeutralDark700)
                                .clickable { checked = !checked }
                                .padding(10.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { checked = it },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = accentColor,
                                    uncheckedColor = Color.White.copy(alpha = 0.6f),
                                    checkmarkColor = Color.Black,
                                ),
                            )
                            Text(
                                text = stringResource(R.string.notube_terms_checkbox),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                } else {
                    // Rappel court (accord déjà donné)
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(text = stringResource(R.string.notube_text_leaving), style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(NeutralDark700).padding(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lightbulb,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(text = stringResource(R.string.notube_text_ads), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        text = stringResource(R.string.notube_terms_reminder, acceptedOnText.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { showTerms = true }) {
                        Text(stringResource(R.string.notube_terms_read), color = accentColor)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = Color.White.copy(alpha = 0.7f))
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(!alreadyAccepted && checked) }, enabled = canContinue) {
                Text(
                    text = stringResource(R.string.action_continue),
                    color = if (canContinue) accentColor else Color.White.copy(alpha = 0.3f),
                )
            }
        },
    )
}

/** Une partie des conditions : titre en gras + texte. */
@Composable
private fun TermsSection(@StringRes title: Int, @StringRes body: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
        Text(text = stringResource(body), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Les 7 parties des conditions, dans l'ordre d'affichage (titre, texte).
 * ➕ Ajouter / modifier une partie = ajouter une paire ici + ses chaînes dans toutes les langues, puis incrémenter
 * [NotubeLink.TERMS_VERSION] si le fond change.
 */
private val TERMS: List<Pair<Int, Int>> = listOf(
    R.string.notube_terms_s1_t to R.string.notube_terms_s1_b,
    R.string.notube_terms_s2_t to R.string.notube_terms_s2_b,
    R.string.notube_terms_s3_t to R.string.notube_terms_s3_b,
    R.string.notube_terms_s4_t to R.string.notube_terms_s4_b,
    R.string.notube_terms_s5_t to R.string.notube_terms_s5_b,
    R.string.notube_terms_s6_t to R.string.notube_terms_s6_b,
    R.string.notube_terms_s7_t to R.string.notube_terms_s7_b,
)