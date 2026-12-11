package com.weenas.castbay.compat

import android.graphics.Canvas
import android.os.Build
import android.view.Surface

/** The canvas to draw the test picture on: the hardware one where Android has it (API 23). */
fun Surface.lockCanvas(): Canvas =
    if (Build.VERSION.SDK_INT >= 23) {
        lockHardwareCanvas()
    } else {
        lockCanvas(null)
    }
