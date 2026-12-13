package com.fostiva.app.share.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import com.fostiva.app.ui.theme.fostivaSwitchColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.model.ShareOffer
import com.fostiva.app.share.service.ShareTexts

/**
 * Proposition de réception : ce que l'autre téléphone veut envoyer, ce qui est déjà présent (fichier identique, ou
 * même titre sous un autre fichier — au choix), et ce qui sera reçu.
 */
@Composable
fun AcceptOfferCard(offer: ShareOffer, onAccept: (skipSimilar: Boolean) -> Unit, onDecline: () -> Unit, modifier: Modifier = Modifier) {
    var skipSimilar by remember { mutableStateOf(true) }
    val toReceive = offer.tracksToReceive(skipSimilar)
    Column(modifier) {
        ShareCard {
            Text(
                stringResource(R.string.share_offer_title, offer.emitterName),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.share_offer_summary, offer.totalTracks, ShareTexts.formatBytes(LocalContext.current, offer.totalBytes)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (offer.duplicates > 0) {
                Text(
                    stringResource(R.string.share_offer_duplicates, offer.duplicates),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (offer.similar > 0) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.share_offer_similar, offer.similar),
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            stringResource(R.string.share_offer_similar_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = skipSimilar, onCheckedChange = { skipSimilar = it },
                        colors = fostivaSwitchColors(),
                    )
                }
            }
            Text(
                stringResource(R.string.share_offer_to_receive, toReceive, ShareTexts.formatBytes(LocalContext.current, offer.bytesToReceive(skipSimilar))),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (!offer.enoughSpace(skipSimilar)) {
                Text(
                    stringResource(R.string.share_offer_not_enough_space, ShareTexts.formatBytes(LocalContext.current, offer.freeBytes)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                )
            }
            Text(
                stringResource(R.string.share_offer_added_to_library_dir, ShareConfig.RECEIVE_DIR),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        SharePrimaryButton(
            if (toReceive == 0) stringResource(R.string.share_offer_nothing_new) else stringResource(R.string.share_offer_receive, toReceive),
            { onAccept(skipSimilar) },
            enabled = offer.enoughSpace(skipSimilar),
        )
        Spacer(Modifier.height(10.dp))
        ShareSecondaryButton(stringResource(R.string.share_offer_decline), onDecline)
    }
}