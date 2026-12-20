package com.weenas.castbay.service

import android.content.Context
import android.os.PowerManager
import com.weenas.castbay.compat.systemServiceOrNull
import com.weenas.castbay.util.Diagnostics
import com.weenas.castbay.util.Log

/**
 * Holds a screen wake lock while something is cast, so the TV's own screen saver (and its
 * screen-off timer) does not cover the picture. A window's FLAG_KEEP_SCREEN_ON is not enough
 * on some TV ROMs, whose built-in screen saver only respects a held wake lock; this is why
 * mirroring alone used to be covered after the screen-off timeout.
 *
 * A SCREEN_BRIGHT_WAKE_LOCK keeps the screen on but lets it dim; FULL_WAKE_LOCK is deprecated.
 * The lock is released as soon as the cast ends, never held otherwise.
 */
class ScreenKeepAlive(context: Context) {
    private val power = context.applicationContext.systemServiceOrNull(PowerManager::class.java)
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    /** Takes the lock if CastBay does not hold it. Any thread. */
    @Suppress("DEPRECATION")
    fun acquire() {
        if (wakeLock?.isHeld == true) return
        val lock = power?.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "CastBay:screenKeepAlive"
        ) ?: return
        lock.acquire()
        wakeLock = lock
        Log.i(TAG, "Screen wake lock acquired")
        Diagnostics.record("screen", "Keep-alive acquired")
    }

    /** Gives the lock back, e.g. when the cast ends. Any thread. */
    fun release() {
        val lock = wakeLock ?: return
        wakeLock = null
        if (lock.isHeld) {
            lock.release()
            Log.i(TAG, "Screen wake lock released")
            Diagnostics.record("screen", "Keep-alive released")
        }
    }

    private companion object {
        const val TAG = "CastBayScreenKeepAlive"
    }
}
