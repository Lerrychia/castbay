package com.weenas.castbay.ui

import android.os.SystemClock
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.weenas.castbay.util.Log

/** Logs only expensive Compose measure passes, keeping the normal frame path quiet. */
internal fun Modifier.timedMeasure(slot: String): Modifier = layout { measurable, constraints ->
    val startedAt = SystemClock.elapsedRealtimeNanos()
    val placeable = measurable.measure(constraints)
    val elapsed = SystemClock.elapsedRealtimeNanos() - startedAt
    if (elapsed >= SLOW_MEASURE_NS) {
        Log.w(
            "CastBayCompose",
            "Slow measure slot=$slot elapsed=${elapsed / 1_000_000.0}ms thread=${Thread.currentThread().name}"
        )
    }
    layout(placeable.width, placeable.height) {
        placeable.place(0, 0)
    }
}

private const val SLOW_MEASURE_NS = 50_000_000L

/** Measures first-time composition of important startup blocks without logging recompositions. */
@Composable
internal fun timedComposition(slot: String, content: @Composable () -> Unit) {
    val logged = remember(slot) { mutableStateOf(false) }
    val startedAt = SystemClock.elapsedRealtimeNanos()
    content()
    val elapsed = SystemClock.elapsedRealtimeNanos() - startedAt
    SideEffect {
        if (!logged.value) {
            logged.value = true
            if (elapsed >= SLOW_COMPOSITION_NS) {
                Log.i(
                    "CastBayCompose",
                    "First composition slot=$slot elapsed=${elapsed / 1_000_000.0}ms thread=${Thread.currentThread().name}"
                )
            }
        }
    }
}

private const val SLOW_COMPOSITION_NS = 5_000_000L
