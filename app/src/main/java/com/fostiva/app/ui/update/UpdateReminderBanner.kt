package com.fostiva.app.ui.update

import android.widget.Toast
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
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.util.AppVersion
import com.fostiva.app.util.UpdateReminder
import com.fostiva.app.viewmodel.UpdateReminderViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Fostiva — Bannière de rappel de mise à jour (carte en haut de la page Audio).
 *
 * NOUVEAU FICHIER. Même vocabulaire visuel que les préférences (surface [surfaceVariant], coins arrondis, accent
 * principal). PAS DE CROIX : trois boutons, trois actions (règles : [UpdateReminder]).
 *  - « Voir la dernière version » : ouvre la page de téléchargement dans le navigateur (mentionné sous les boutons) ;
 *  - « Je suis à jour » : le décompte repart de zéro ;
 *  - « Plus tard » : la bannière revient demain.
 * Rien n'est affiché tant que la décision du [UpdateReminderViewModel] est « masqué ».
 */
@Composable
fun UpdateReminderBanner(
    viewModel: UpdateReminderViewModel,
    modifier: Modifier = Modifier,
) {
    val visible by viewModel.visible.collectAsState()
    if (!visible) return

    val context = LocalContext.current
    val referenceMs by viewModel.referenceMs.collectAsState()
    val browserError = stringResource(R.string.update_browser_error)
    val locale = context.resources.configuration.locales[0]
    val dateText = remember(referenceMs, locale) {
        runCatching {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
                .format(Instant.ofEpochMilli(referenceMs).atZone(ZoneId.systemDefault()))
        }.getOrDefault("")
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.update_banner_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.update_banner_body, AppVersion.NAME, dateText),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Button(
                onClick = {
                    val error = UpdateReminder.openDownloadPage(context)
                    if (error != null) Toast.makeText(context, browserError, Toast.LENGTH_LONG).show()
                    viewModel.onSeeLatest(error)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_see_latest), textAlign = TextAlign.Center)
            }
            Text(
                text = stringResource(R.string.update_browser_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )

            Spacer(Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(onClick = viewModel::onUpToDate, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.update_action_up_to_date), textAlign = TextAlign.Center)
                }
                TextButton(onClick = viewModel::onLater, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.update_action_later), textAlign = TextAlign.Center)
                }
            }
        }
    }
}