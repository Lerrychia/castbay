package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Test

class MirroringProfileTest {
    private val none = HevcSupport.NONE
    private val hevc1080 = HevcSupport(hardware = true, uhd = false)
    private val hevc4k = HevcSupport(hardware = true, uhd = true)

    private fun profile(settings: ReceiverSettings, hevc: HevcSupport, w: Int, h: Int) =
        MirroringProfile.of(settings, hevc, w, h).let { Triple(it.h265, it.width, it.height) to it.label }

    @Test
    fun hevcOn4kPanelWith4kDecoderOffers4k() {
        assertEquals(Triple(true, 3840, 2160) to "H.265 · up to 4K", profile(ReceiverSettings(), hevc4k, 3840, 2160))
    }

    @Test
    fun a1080pScreenStaysAt1080pAndSaysWhy() {
        // Senders only send H.265 above 1080p, so a 1080p screen doesn't offer it (seen on a TCL TV).
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p (1080p screen)", profile(ReceiverSettings(), hevc4k, 1920, 1080))
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p (1080p screen)", profile(ReceiverSettings(), none, 1920, 1080))
    }

    @Test
    fun a4kPanelWithoutA4kDecoderSaysWhy() {
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p (decoder can't do 4K)", profile(ReceiverSettings(), hevc1080, 3840, 2160))
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p (no hardware H.265 decoder for 4K)", profile(ReceiverSettings(), none, 3840, 2160))
        val h264Only = ReceiverSettings(videoCodec = ReceiverSettings.CODEC_H264_ONLY)
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p (4K needs H.265)", profile(h264Only, hevc4k, 3840, 2160))
    }

    @Test
    fun explicitResolutionsWinWithoutANote() {
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p", profile(ReceiverSettings(resolution = "1080p"), hevc4k, 3840, 2160))
        assertEquals(Triple(false, 1280, 720) to "H.264 · 720p", profile(ReceiverSettings(resolution = "720p"), hevc4k, 3840, 2160))
    }

    @Test
    fun issue444UhdOverrideIsOptInAndCappedAt30Fps() {
        val settings = ReceiverSettings(resolution = ReceiverSettings.RESOLUTION_UHD_TEST)
        assertEquals(1920 to 1080, settings.displaySize(1920, 1080))
        assertEquals(30, settings.maxFps())

        val withoutDeviceOverride = MirroringProfile.of(settings, hevc4k, 1920, 1080)
        assertEquals(Triple(false, 1920, 1080) to "H.264 · 1080p", Triple(withoutDeviceOverride.h265, withoutDeviceOverride.width, withoutDeviceOverride.height) to withoutDeviceOverride.label)

        val testedDevice = MirroringProfile.of(settings, hevc4k, 1920, 1080, allowExperimentalUhd = true)
        assertEquals(Triple(true, 3840, 2160) to "H.265 · up to 4K", Triple(testedDevice.h265, testedDevice.width, testedDevice.height) to testedDevice.label)
    }

    @Test
    fun issue444UhdOverrideIsAvailableOnAnyDeviceWithHardware4k30Hevc() {
        assertEquals(true, MirroringProfile.experimentalUhdTestSupported(hevc4k))
        assertEquals(false, MirroringProfile.experimentalUhdTestSupported(hevc1080))
        assertEquals(false, MirroringProfile.experimentalUhdTestSupported(none))
    }
}
