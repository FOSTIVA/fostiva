package com.fostiva.app.share.ui.components

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fostiva.app.R

/**
 * Plan B visible : donne le nom et le mot de passe du Wi-Fi de l'émetteur pour le rejoindre à la main dans
 * les réglages Android, quand la connexion automatique (boîte de dialogue / scan d'Android) ne marche pas.
 * [forReceiver] = true côté téléphone qui reçoit ; false côté émetteur (information à donner à l'autre).
 */
@Composable
fun ManualJoinCard(ssid: String, passphrase: String, sameWifi: Boolean, forReceiver: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    ShareCard(modifier) {
        Text(
            when {
                sameWifi -> stringResource(R.string.share_manual_join_mode_lan)
                forReceiver -> stringResource(R.string.share_manual_join_title)
                else -> stringResource(R.string.share_manual_join_header)
            },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        if (sameWifi) {
            Text(
                stringResource(R.string.share_manual_join_explain),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            SelectionContainer {
                androidx.compose.foundation.layout.Column {
                    Text(stringResource(R.string.share_manual_join_network, ssid), style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                    Text(stringResource(R.string.share_manual_join_password, passphrase), style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Text(
                stringResource(if (forReceiver) R.string.share_manual_join_steps else R.string.share_manual_sender_steps),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (forReceiver) {
            Spacer(Modifier.height(12.dp))
            ShareSecondaryButton(stringResource(R.string.share_manual_join_open_settings), onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            })
        }
    }
}