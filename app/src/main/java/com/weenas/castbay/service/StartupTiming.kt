package com.weenas.castbay.service

import android.os.SystemClock
import com.weenas.castbay.util.Log

/** Lightweight monotonic timings for the receiver startup path. */
internal class StartupTiming(private val operation: String) {
    private val startedAt = SystemClock.elapsedRealtime()
    private var previousAt = startedAt

    fun mark(stage: String) {
        val now = SystemClock.elapsedRealtime()
        Log.i(
            TAG,
            "operation=$operation stage=$stage total=${now - startedAt}ms step=${now - previousAt}ms thread=${Thread.currentThread().name}"
        )
        previousAt = now
    }

    companion object {
        private const val TAG = "CastBayStartup"
    }
}
