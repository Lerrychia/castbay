package com.weenas.castbay.compat

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process

/** Whether [permission] is granted: run-time permissions arrived with API 23. */
fun Context.hasPermission(permission: String): Boolean =
    if (Build.VERSION.SDK_INT >= 23) {
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    } else {
        @Suppress("DEPRECATION")
        checkPermission(permission, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED
    }

/** Whether Android has a default network at all: ConnectivityManager.hasActiveNetwork() from API 23. */
fun ConnectivityManager.hasActiveNetwork(): Boolean =
    if (Build.VERSION.SDK_INT >= 23) {
        activeNetwork != null
    } else {
        @Suppress("DEPRECATION")
        activeNetworkInfo != null
    }
