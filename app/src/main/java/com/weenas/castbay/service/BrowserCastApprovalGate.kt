package com.weenas.castbay.service

/**
 * Coordinates TV-side user confirmation for incoming browser-cast `peer-joined` requests:
 * enforces a 60-second auto-reject timeout, a short cooldown after rejections/timeouts to prevent
 * repeated prompt spam, and cleanup if the sender disconnects before the user responds.
 */
internal class BrowserCastApprovalGate(
    private val timeoutMs: Long = APPROVAL_TIMEOUT_MS,
    private val cooldownMs: Long = REJECT_COOLDOWN_MS,
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val scheduleTimeout: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val sendSignal: (type: String) -> Unit,
    private val onPendingChanged: (Boolean) -> Unit,
    private val onRejected: () -> Unit
) {
    private val lock = Any()
    private var pending = false
    private var generation = 0L
    private var lastRejectedAtMs = 0L
    private var cancelTimeout: (() -> Unit)? = null

    fun isPending(): Boolean = synchronized(lock) { pending }

    fun onPeerJoined(canStart: Boolean) {
        val shouldPrompt = synchronized(lock) {
            if (pending) return
            if (!canStart) {
                sendSignal("reject")
                onRejected()
                return
            }
            val now = clockMs()
            if (lastRejectedAtMs > 0L && now - lastRejectedAtMs < cooldownMs) {
                sendSignal("reject")
                onRejected()
                return
            }
            pending = true
            val expectedGeneration = ++generation
            cancelTimeout = scheduleTimeout(timeoutMs) { onTimeout(expectedGeneration) }
            true
        }
        if (shouldPrompt) onPendingChanged(true)
    }

    fun answer(allow: Boolean) {
        val cancel = synchronized(lock) {
            if (!pending) return
            pending = false
            generation++
            cancelTimeout.also { cancelTimeout = null }.also {
                if (!allow) lastRejectedAtMs = clockMs()
            }
        }
        cancel?.invoke()
        onPendingChanged(false)
        if (allow) {
            sendSignal("approve")
        } else {
            sendSignal("reject")
            onRejected()
        }
    }

    fun onPeerLeft() {
        val cancel = synchronized(lock) {
            if (!pending) return
            pending = false
            generation++
            cancelTimeout.also { cancelTimeout = null }
        }
        cancel?.invoke()
        onPendingChanged(false)
    }

    fun reset() {
        val (wasPending, cancel) = synchronized(lock) {
            val hadPending = pending
            pending = false
            generation++
            hadPending to cancelTimeout.also { cancelTimeout = null }
        }
        cancel?.invoke()
        if (wasPending) onPendingChanged(false)
    }

    private fun onTimeout(expectedGeneration: Long) {
        val timedOut = synchronized(lock) {
            if (!pending || generation != expectedGeneration) return
            pending = false
            generation++
            cancelTimeout = null
            lastRejectedAtMs = clockMs()
            true
        }
        if (timedOut) {
            onPendingChanged(false)
            sendSignal("reject")
            onRejected()
        }
    }

    companion object {
        const val APPROVAL_TIMEOUT_MS = 60_000L
        const val REJECT_COOLDOWN_MS = 15_000L
    }
}
