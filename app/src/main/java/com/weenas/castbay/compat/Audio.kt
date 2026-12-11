package com.weenas.castbay.compat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build

/**
 * A streaming 16-bit PCM [AudioTrack] for [contentType] (the sender's audio, a movie's or
 * music). Android 6.0 added AudioTrack.Builder; before it the same track is built from the
 * attributes, the format and the buffer, which API 21 has.
 */
fun pcm16Track(
    sampleRate: Int,
    channelMask: Int,
    contentType: Int,
    bufferSizeInBytes: Int,
    lowLatency: Boolean = false,
): AudioTrack {
    val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(contentType)
        .build()
    val format = AudioFormat.Builder()
        .setSampleRate(sampleRate)
        .setChannelMask(channelMask)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build()
    if (Build.VERSION.SDK_INT >= 23) {
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSizeInBytes)
        // The builder has no such setting before Android 8.0.
        if (lowLatency && Build.VERSION.SDK_INT >= 26) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        return builder.build()
    }
    return AudioTrack(attributes, format, bufferSizeInBytes, AudioTrack.MODE_STREAM, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE)
}

/**
 * Writes what the track's buffer takes, without blocking where Android can say so. From API 23
 * the write returns at once with the bytes it took; before that it waits until the buffer takes
 * all of them, which paces the caller to playback just the same.
 */
fun AudioTrack.writePcm16(pcm: ByteArray, offset: Int, size: Int): Int =
    if (Build.VERSION.SDK_INT >= 23) {
        write(pcm, offset, size, AudioTrack.WRITE_NON_BLOCKING)
    } else {
        write(pcm, offset, size)
    }
