package com.weenas.castbay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weenas.castbay.R
import com.weenas.castbay.ui.screen.HomeButton

/**
 * Prompts the TV user when a browser joins a pairing room (`peer-joined`), so remote-controlled
 * approval is required before the browser can send its WebRTC offer.
 */
@Composable
fun BrowserCastRequestDialog(
    visible: Boolean,
    onAnswer: (allow: Boolean) -> Unit
) {
    if (!visible) return
    CastBayDialog(onDismiss = { onAnswer(false) }) {
        val focus = remember { FocusRequester() }
        Text(
            stringResource(R.string.web_cast_request_title),
            color = Color.White,
            fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 640.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            stringResource(R.string.web_cast_request_help),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 640.dp)
        )
        Spacer(modifier = Modifier.height(32.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            HomeButton(stringResource(R.string.web_cast_allow), Modifier.focusRequester(focus)) { onAnswer(true) }
            HomeButton(stringResource(R.string.web_cast_reject), muted = true) { onAnswer(false) }
        }
        LaunchedEffect(visible) { focus.requestFocus() }
    }
}
