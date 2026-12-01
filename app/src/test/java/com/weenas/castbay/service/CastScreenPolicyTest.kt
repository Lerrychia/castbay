package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastScreenPolicyTest {
    @Test
    fun dlnaVideoOpensWhenTheTvIsAsleepEvenWhenOpenWhenCastingIsOff() {
        val video = StreamInfo(isVideoPlayback = true, isDlna = true)

        assertTrue(CastScreenPolicy.shouldOpen(video, screenInteractive = false, openOnCast = false))
    }

    @Test
    fun allMusicCastTypesWakeAStandbyTvButStayInTheBackgroundWhenItIsOn() {
        val airPlayMusic = StreamInfo(isAudioOnly = true)
        val dlnaMusic = StreamInfo(isAudioOnly = true, isDlna = true)

        for (music in listOf(airPlayMusic, dlnaMusic)) {
            assertTrue(CastScreenPolicy.shouldOpen(music, screenInteractive = false, openOnCast = false))
            assertFalse(CastScreenPolicy.shouldOpen(music, screenInteractive = true, openOnCast = true))
        }
    }

    @Test
    fun pictureCastsStillRespectOpenWhenCastingWhileTheTvIsOn() {
        val airPlayVideo = StreamInfo(isVideoPlayback = true)
        val dlnaVideo = StreamInfo(isVideoPlayback = true, isDlna = true)
        val mirroring = StreamInfo(isMirroring = true)

        for (picture in listOf(airPlayVideo, dlnaVideo, mirroring)) {
            assertTrue(CastScreenPolicy.shouldOpen(picture, screenInteractive = false, openOnCast = false))
            assertTrue(CastScreenPolicy.shouldOpen(picture, screenInteractive = true, openOnCast = true))
            assertFalse(CastScreenPolicy.shouldOpen(picture, screenInteractive = true, openOnCast = false))
        }
    }

    @Test
    fun hintIsShownOnlyForPictureCastsWhenTheTvIsOnAndAutoOpenIsOff() {
        val video = StreamInfo(isVideoPlayback = true)
        val mirroring = StreamInfo(isMirroring = true)
        val music = StreamInfo(isAudioOnly = true)

        assertTrue(CastScreenPolicy.shouldHint(video, screenInteractive = true, openOnCast = false))
        assertTrue(CastScreenPolicy.shouldHint(mirroring, screenInteractive = true, openOnCast = false))
        assertFalse(CastScreenPolicy.shouldHint(video, screenInteractive = false, openOnCast = false))
        assertFalse(CastScreenPolicy.shouldHint(video, screenInteractive = true, openOnCast = true))
        assertFalse(CastScreenPolicy.shouldHint(music, screenInteractive = true, openOnCast = false))
    }

    @Test
    fun displayCastTrackingIncludesPicturesAndOnlyStandbyMusic() {
        val video = StreamInfo(isVideoPlayback = true)
        val music = StreamInfo(isAudioOnly = true)

        assertTrue(CastScreenPolicy.isDisplayCast(video, screenInteractive = true))
        assertTrue(CastScreenPolicy.isDisplayCast(music, screenInteractive = false))
        assertFalse(CastScreenPolicy.isDisplayCast(music, screenInteractive = true))
    }
}
