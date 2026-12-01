package com.weenas.castbay.service

/** Decides when a cast should bring CastBay to the screen. */
internal object CastScreenPolicy {
    fun isPicture(stream: StreamInfo): Boolean = stream.isMirroring || stream.isVideoPlayback

    fun isCast(stream: StreamInfo): Boolean = isPicture(stream) || stream.isAudioOnly

    /** Track picture sessions even when automatic foreground opening is disabled. */
    fun isDisplayCast(stream: StreamInfo, screenInteractive: Boolean): Boolean =
        isPicture(stream) || (stream.isAudioOnly && !screenInteractive)

    /** Every cast wakes a sleeping TV; on an already lit TV, only pictures follow the setting. */
    fun shouldOpen(stream: StreamInfo, screenInteractive: Boolean, openOnCast: Boolean): Boolean =
        isCast(stream) && (!screenInteractive || (isPicture(stream) && openOnCast))

    fun shouldHint(stream: StreamInfo, screenInteractive: Boolean, openOnCast: Boolean): Boolean =
        isPicture(stream) && screenInteractive && !openOnCast
}
