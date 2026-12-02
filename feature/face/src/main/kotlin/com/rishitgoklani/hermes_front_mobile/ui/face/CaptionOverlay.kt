package com.rishitgoklani.hermes_front_mobile.ui.face

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.voice.CaptionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val FADE_AFTER_MS = 4_500L

/**
 * Small subtitles over the face: what the user said (dim) and what the bot is saying (bright). Readable on the eyes and on any avatar thanks to the dark pill behind them,
 * fades a few seconds after the last word, and is a polite live region so a screen reader speaks new text. Draws nothing when [enabled] is off.
 */
@Composable
fun CaptionOverlay(captions: StateFlow<CaptionState>, enabled: StateFlow<Boolean>, modifier: Modifier = Modifier) {
    val state by captions.collectAsState(); val on by enabled.collectAsState()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(state.stamp) { if (state.isEmpty) { visible = false; return@LaunchedEffect }; visible = true; delay(FADE_AFTER_MS); visible = false }
    AnimatedVisibility(visible = on && visible && !state.isEmpty, modifier = modifier, enter = fadeIn(tween(120)), exit = fadeOut(tween(400))) {
        Column(
            Modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xCC0B0D12)).padding(horizontal = 14.dp, vertical = 8.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            if (state.you.isNotEmpty()) Text(state.you, color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall, maxLines = 2)
            if (state.bot.isNotEmpty()) Text(state.bot, color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 4)
        }
    }
}
