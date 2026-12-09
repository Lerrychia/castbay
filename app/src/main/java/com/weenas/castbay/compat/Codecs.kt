package com.weenas.castbay.compat

import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs the decoder's callbacks on [handler]. Android 6.0 added that handler argument; the
 * one-argument overload the app is left with below it puts callbacks on the calling thread's
 * Looper, and both decoders are started from protocol threads that have none. The call is
 * therefore made on the handler's thread, with the caller waiting for it so that it still
 * comes before the configure and start that follow.
 */
fun MediaCodec.setCodecCallback(callback: MediaCodec.Callback, handler: Handler) {
    if (Build.VERSION.SDK_INT >= 23) {
        setCallback(callback, handler)
        return
    }
    if (Looper.myLooper() === handler.looper) {
        setCallback(callback)
        return
    }
    val done = CountDownLatch(1)
    var failure: Throwable? = null
    val attach = Runnable {
        try {
            setCallback(callback)
        } catch (error: Throwable) {
            failure = error
        } finally {
            done.countDown()
        }
    }
    if (!handler.post(attach)) throw IllegalStateException("The decoder's callback thread has stopped")
    // That thread may itself be waiting for a lock the caller holds, so the wait is bounded: the
    // decoder then does not start, which the callers already report and recover from.
    if (!done.await(2, TimeUnit.SECONDS)) {
        handler.removeCallbacks(attach)
        throw IllegalStateException("The decoder's callback thread did not answer")
    }
    failure?.let { throw it }
}

/**
 * Swaps the decoder's output without tearing it down, so that no new key frame is needed.
 * Android 6.0 added it; below that the caller rebuilds the decoder instead.
 */
fun MediaCodec.swapOutputSurface(surface: Surface): Boolean {
    if (Build.VERSION.SDK_INT < 23) return false
    setOutputSurface(surface)
    return true
}
