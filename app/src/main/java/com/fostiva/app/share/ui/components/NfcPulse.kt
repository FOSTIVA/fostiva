package com.fostiva.app.share.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Ondes concentriques animées autour d'une icône NFC : indique que le téléphone « émet » en attendant l'autre. */
@Composable
fun NfcPulse(modifier: Modifier = Modifier, size: Dp = 88.dp) {
    val transition = rememberInfiniteTransition(label = "nfcPulse")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            for (k in 0..2) {
                val p = (phase + k / 3f) % 1f
                drawCircle(
                    color = color.copy(alpha = (1f - p) * 0.55f),
                    radius = this.size.minDimension / 2f * (0.3f + 0.7f * p),
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
        }
        Icon(Icons.Rounded.Nfc, contentDescription = "NFC", tint = color, modifier = Modifier.size(size * 0.38f))
    }
}