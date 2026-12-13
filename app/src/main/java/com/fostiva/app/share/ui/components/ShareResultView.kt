package com.fostiva.app.share.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.model.ShareStage
import com.fostiva.app.share.model.ShareUiState
import com.fostiva.app.share.service.ShareTexts

/** Écran de fin : succès, échec ou annulation, avec le bilan et un bouton pour fermer. */
@Composable
fun ShareResultView(state: ShareUiState, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val scale by animateFloatAsState(if (shown) 1f else 0.4f, spring(Spring.DampingRatioMediumBouncy), label = "resultScale")
    val ok = state.stage == ShareStage.DONE
    val failed = state.stage == ShareStage.FAILED
    Column(modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            imageVector = when { ok -> Icons.Rounded.CheckCircle; failed -> Icons.Rounded.ErrorOutline; else -> Icons.Rounded.Close },
            contentDescription = null,
            tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(96.dp).scale(scale),
        )
        Spacer(Modifier.height(20.dp))
        Text(ShareTexts.stageLabel(state)?.asString().orEmpty(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(10.dp))
        Text(
            (if (ok) state.resultSummary else state.message)?.asString().orEmpty(),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (failed && state.errorDetail.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.share_result_technical_detail, state.errorDetail),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Spacer(Modifier.height(32.dp))
        SharePrimaryButton(stringResource(if (ok) R.string.share_result_done else R.string.action_close), onClose)
    }
}