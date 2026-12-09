package com.weenas.castbay.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.weenas.castbay.R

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
        ApprovalPromptContent(
            title = stringResource(R.string.web_cast_request_title),
            help = stringResource(R.string.web_cast_request_help),
            allowLabel = stringResource(R.string.web_cast_allow),
            declineLabel = stringResource(R.string.web_cast_reject),
            focusKey = visible,
            onAnswer = onAnswer
        )
    }
}
