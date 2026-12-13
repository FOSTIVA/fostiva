package com.fostiva.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.fostiva.app.util.DurationFormatter

/**
 * Scrubable playback progress bar for [PlayerScreen].
 *
 * Features:
 *  - Drag or tap anywhere on the track to seek.
 *  - Displays elapsed time on the left and total duration on the right.
 *  - Updates 500ms interval (driven by [PlayerViewModel]'s coroutine flow).
 *  - Thumb and track colors follow the artwork palette accent.
 *
 * @param positionMs    Current playback position in milliseconds.
 * @param durationMs    Total duration of the current track in milliseconds.
 * @param accentColor   Color derived from artwork palette (via [LocalArtworkPalette]).
 * @param onSeek        Called with the target position in ms when the user releases the slider.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressBar(
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Local drag state to avoid jumpy visual during dragging
    var isDragging by remember { mutableFloatStateOf(-1f) }
    val fraction = if (isDragging >= 0f) isDragging
    else if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat()
    else 0f

    Column(modifier = modifier.fillMaxWidth()) {
        Slider(
            value = fraction.coerceIn(0f, 1f),
            onValueChange = { isDragging = it },
            onValueChangeFinished = {
                if (isDragging >= 0f) {
                    onSeek((isDragging * durationMs).toLong())
                    isDragging = -1f
                }
            },
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = accentColor.copy(alpha = 0.3f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        ) {
            val displayMs = if (isDragging >= 0f) (isDragging * durationMs).toLong() else positionMs
            Text(
                text = DurationFormatter.format(displayMs),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.7f),
            )
            Text(
                text = DurationFormatter.format(durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.5f),
            )
        }
    }
}
