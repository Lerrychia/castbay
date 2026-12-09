package com.weenas.castbay.compat

import android.graphics.Point
import android.os.Build
import android.view.Display

/**
 * The panel's largest mode: many 4K TVs render their UI in a 1080p mode and switch up only for
 * video, so the current mode would under-report the panel. Display modes arrived with API 23;
 * before, the display has a single size.
 */
fun Display.panelSize(): Pair<Int, Int> =
    if (Build.VERSION.SDK_INT >= 23) {
        val largest = supportedModes.maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight } ?: mode
        largest.physicalWidth to largest.physicalHeight
    } else {
        val point = Point()
        @Suppress("DEPRECATION")
        getSize(point)
        point.x to point.y
    }

/** The panel's modes as "1920x1080@60", for the log; before API 23 the one size it has. */
fun Display.modeDescriptions(): List<String> =
    if (Build.VERSION.SDK_INT >= 23) {
        supportedModes.map { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate.toInt()}" }.distinct()
    } else {
        val (width, height) = panelSize()
        listOf("${width}x${height}@${refreshRate.toInt()}")
    }
