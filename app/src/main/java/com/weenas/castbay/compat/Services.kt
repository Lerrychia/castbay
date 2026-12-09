package com.weenas.castbay.compat

import android.content.Context
import androidx.core.content.ContextCompat

/**
 * Android's typed service lookup, which only exists from API 23. Before that the same service
 * comes from its name, which ContextCompat maps every service this app uses (see
 * ContextCompat.LegacyServiceMapHolder).
 */
fun <T> Context.systemServiceOrNull(clazz: Class<T>): T? = ContextCompat.getSystemService(this, clazz)

/** A service the app cannot work without: asked for at setup, so a missing one stops it there. */
fun <T> Context.systemService(clazz: Class<T>): T =
    systemServiceOrNull(clazz) ?: error("${clazz.simpleName} is not available")
