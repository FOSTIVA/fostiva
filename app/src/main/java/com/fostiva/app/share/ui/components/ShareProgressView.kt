package com.fostiva.app.share.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareUiState
import com.fostiva.app.share.service.ShareTexts

/** Progression du transfert : titre courant, barre animée, compteur de titres, octets et débit. */
@Composable
fun ShareProgressView(state: ShareUiState, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(state.progressFraction, tween(250), label = "shareProgress")
    ShareCard(modifier) {
        Text(
            state.currentTitle.ifBlank { stringResource(R.string.share_progress_title) },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface,
        )
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp).height(8.dp).clip(RoundedCornerShape(4.dp)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.share_progress_tracks, state.doneTracks + state.failedTracks, state.totalTracks),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.share_progress_percent, (fraction * 100).toInt()),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            stringResource(R.string.share_progress_bytes, ShareTexts.formatBytes(LocalContext.current, state.bytesDone), ShareTexts.formatBytes(LocalContext.current, state.bytesTotal), ShareTexts.formatSpeed(LocalContext.current, state.speedBytesPerSec)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (state.failedTracks > 0) {
            Text(
                stringResource(R.string.share_progress_failed, state.failedTracks),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}