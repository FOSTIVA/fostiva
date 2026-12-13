package com.fostiva.app.ui.tutorial

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.viewmodel.TutorialViewModel

/**
 * Fostiva — Bannière « nouveaux guides » (carte en haut de la page Audio, sous la bannière de mise à jour).
 *
 * Proposée seulement quand un chapitre du catalogue n'a jamais été vu (nouvelle fonctionnalité accompagnée de son tuto,
 * ou parcours rapide terminé : il reste des chapitres) ou quand sa révision a augmenté. Jamais pendant l'offre du
 * premier lancement ni pendant un parcours. Même style que [com.fostiva.app.ui.update.UpdateReminderBanner].
 *  - « Jeter un œil » : lance les chapitres concernés ;
 *  - « Plus tard »    : revient au prochain lancement de l'app ;
 *  - « Masquer »      : marque les chapitres comme vus (toujours rejouables dans Préférences › Tutoriels).
 * Rien n'est affiché (et aucun espace pris) tant qu'il n'y a rien de nouveau.
 */
@Composable
fun TutorialNewBanner(viewModel: TutorialViewModel, modifier: Modifier = Modifier) {
    val chapters by viewModel.bannerChapters.collectAsState()
    if (chapters.isEmpty()) return

    LaunchedEffect(chapters.map { it.id }) { viewModel.logBannerShown(chapters) }

    val titles = chapters.take(3).map { stringResource(it.titleRes) }
    val listed = titles.joinToString(", ") + if (chapters.size > 3) "…" else ""

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                ) {
                    Icon(Icons.Rounded.School, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.tutorial_banner_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.tutorial_banner_body, listed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Button(onClick = viewModel::startNews, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.tutorial_banner_action))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = viewModel::snoozeBanner, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.tutorial_banner_later))
                }
                TextButton(onClick = viewModel::ignoreBanner, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.tutorial_banner_ignore))
                }
            }
        }
    }
}