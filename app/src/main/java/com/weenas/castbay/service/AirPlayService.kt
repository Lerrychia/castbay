package com.weenas.castbay.service

import com.weenas.castbay.compat.systemService
import com.weenas.castbay.util.Diagnostics
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.weenas.castbay.MainActivity
import com.weenas.castbay.util.Log
import java.util.concurrent.Executors

class AirPlayService : Service() {

    companion object {
        const val ACTION_START = "com.weenas.castbay.action.START_RECEIVER"
        const val ACTION_STOP = "com.weenas.castbay.action.STOP_RECEIVER"
        const val CHANNEL_ID = "castbay_channel"
        const val NOTIFICATION_ID = 1
        private const val TAG = "CastBayService"
        /** How often the service looks whether the day's update check is due (UpdateChecker asks at most once a day). */
        private const val UPDATE_CHECK_POLL_MS = 6L * 60 * 60 * 1000
        private const val FIRST_UPDATE_CHECK_DELAY_MS = 60_000L

        /** Tried in turn; see [enterForeground]. */
        private val FOREGROUND_TYPES = listOf(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )

        /**
         * When the app last asked this service to stop (SystemClock.elapsedRealtime; 0 before). A start request
         * made soon after is lost on some boards (#239): see [com.weenas.castbay.viewmodel.AirPlayViewModel.startServer].
         */
        @Volatile var lastStopRequestedAt = 0L

        /** Whether the receiver is up, for [com.weenas.castbay.receiver.ReceiverStarter]. */
        @Volatile var isReceiving = false
            private set
    }

    private val manager by lazy { AirPlayManager.getInstance(this) }
    private var running = false
        set(value) {
            field = value
            isReceiving = value
        }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Serializes receiver start/stop work so a queued stop cannot race a native server start. */
    private val startupExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "CastBay-receiver-start").apply { isDaemon = true }
    }
    /** The receiver failed and will start again by itself; the notification says so meanwhile. */
    private var retrying = false
    private var starting = false
    private var destroyed = false
    private var operationGeneration = 0
    /**
     * The newest start request. Stopping by it keeps a start that is still queued: stopping
     * without one destroys the service under it, and Android 8 and 9 then crash the app because
     * that start never reached startForeground (a car whose clock jumps at boot, CB-RY6CBX).
     */
    private var lastStartId = 0
    // State changes can come from protocol threads: handled on the main thread, like start and stop.
    private val stateCallback: (AirPlayConnectionState, StreamInfo, String?) -> Unit = { state, _, _ ->
        mainHandler.post { onStateChanged(state) }
    }

    private fun onStateChanged(state: AirPlayConnectionState) {
        if (!running) return
        val notifications = systemService(NotificationManager::class.java)
        when (state) {
            AirPlayConnectionState.AdvertisingOnly -> {
                retrying = false
                notifications.notify(NOTIFICATION_ID, buildNotification(getString(com.weenas.castbay.R.string.notification_discoverable_only)))
            }
            AirPlayConnectionState.Error -> {
                if (manager.retryScheduled) {
                    // Stays in the foreground for the retry (AirPlayManager.autoRetry).
                    retrying = true
                    notifications.notify(NOTIFICATION_ID, buildNotification(getString(com.weenas.castbay.R.string.notification_retrying)))
                } else {
                    retrying = false
                    running = false
                    removeForeground()
                    stopSelf(lastStartId)
                }
            }
            AirPlayConnectionState.Discovering -> if (retrying) {
                retrying = false
                notifications.notify(NOTIFICATION_ID, buildNotification(getString(com.weenas.castbay.R.string.notification_waiting)))
            }
            else -> Unit
        }
    }

    /**
     * The once-a-day update check, from the receiver itself: a car or a TV box that nobody opens
     * the screen on would never ask otherwise. The request is the one the app's screen makes (the
     * time of the last answer is shared, so one device asks once a day); it follows the same
     * setting and is off in store builds.
     */
    private val updateCheck = object : Runnable {
        override fun run() {
            if (!running) return
            val settings = ReceiverSettingsStore(this@AirPlayService).load()
            if (com.weenas.castbay.BuildConfig.SELF_UPDATE && settings.checkUpdates) {
                val context = applicationContext
                kotlin.concurrent.thread(name = "CastBay-update-check") {
                    runCatching {
                        UpdateChecker(context, com.weenas.castbay.util.AppVersion.name(context)) { settings.testVersions }.check()
                    }.onFailure { Log.w(TAG, "Background update check failed: ${it.message}") }
                }
            }
            mainHandler.postDelayed(this, UPDATE_CHECK_POLL_MS)
        }
    }

    // Its notification in the language chosen in Settings.
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate() {
        val timing = StartupTiming("service.create")
        super.onCreate()
        timing.mark("super.onCreate")
        Diagnostics.init(this)
        Diagnostics.record("service", "Created")
        Diagnostics.receiverRunning(true)
        timing.mark("diagnostics.initialized")
        // Brings the receiver back once the device has a network again, e.g. a car waking up.
        com.weenas.castbay.receiver.WakeJobService.schedule(this)
        timing.mark("wake-job.scheduled")
        createNotificationChannel()
        timing.mark("notification-channel.created")
        manager.registerStateCallback(stateCallback)
        timing.mark("manager.callback.registered")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val timing = StartupTiming("service.start")
        timing.mark("begin")
        lastStartId = startId
        Diagnostics.record("service", "Start command ${intent?.action ?: "(restart)"}" + if (running) ", already running" else "")
        if (intent?.action == ACTION_STOP) {
            running = false
            val generation = ++operationGeneration
            val stopReceiver = starting || manager.snapshot().state != AirPlayConnectionState.Idle
            starting = false
            mainHandler.removeCallbacks(updateCheck)
            if (stopReceiver) {
                startupExecutor.execute {
                    val stopTiming = StartupTiming("service.manager.stop")
                    stopTiming.mark("begin")
                    manager.stop()
                    stopTiming.mark("completed")
                    mainHandler.post {
                        if (!destroyed && generation == operationGeneration) stopSelf(startId)
                    }
                }
            } else {
                stopSelf(startId)
            }
            // With the id: a start request that came in after this stop is not thrown away with it
            // (stopSelf() without one stops the service whatever is queued, #239).
            return START_NOT_STICKY
        }
        // Keep a requested, healthy receiver eligible for Android's restart after process death.
        // Explicit stops and failed starts below stay non-sticky, so neither is resurrected.
        if (running || starting) return START_STICKY

        if (!enterForeground(buildNotification(getString(com.weenas.castbay.R.string.notification_starting)))) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        timing.mark("foreground.started")
        val settings = ReceiverSettingsStore(this).load()
        timing.mark("settings.loaded")
        // A finished day's usage statistics, if the person turned them on.
        kotlin.concurrent.thread(name = "CastBay-stats") { com.weenas.castbay.util.UsageStats.sendFinishedDays(applicationContext) }
        // Started at boot without the app being opened (a car): a crash from the last run is
        // sent here, if the person turned that on; the app asks otherwise, when opened.
        if (settings.sendErrorReports && com.weenas.castbay.util.CrashReports.pending(this) != null) {
            val context = applicationContext
            kotlin.concurrent.thread(name = "CastBay-crash-report") {
                com.weenas.castbay.util.CrashReports.send(context, com.weenas.castbay.util.AppVersion.name(context))
            }
        }
        timing.mark("background.jobs.queued")
        val generation = ++operationGeneration
        starting = true
        timing.mark("manager.start.queued")
        startupExecutor.execute {
            val workerTiming = StartupTiming("service.manager.start")
            workerTiming.mark("begin")
            val result = runCatching { manager.start(settings) }
            workerTiming.mark(if (result.getOrDefault(false)) "returned.true" else "returned.false")
            mainHandler.post {
                if (destroyed || generation != operationGeneration) return@post
                starting = false
                timing.mark("manager.start.completed")
                val started = result.getOrElse { error ->
                    Log.e(TAG, "Could not start receiver", error)
                    false
                }
                if (!started) {
                    timing.mark("manager.start.failed")
                    Diagnostics.record("service", "Receiver failed to start")
                    removeForeground()
                    stopSelf(lastStartId)
                    return@post
                }
                running = true
                mainHandler.removeCallbacks(updateCheck)
                mainHandler.postDelayed(updateCheck, FIRST_UPDATE_CHECK_DELAY_MS)
                systemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildNotification(
                        getString(
                            if (manager.isDiscoveryOnly) com.weenas.castbay.R.string.notification_discovery_only
                            else com.weenas.castbay.R.string.notification_waiting
                        )
                    ))
                timing.mark("notification.updated")
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val wasRunning = running
        val wasStarting = starting
        destroyed = true
        operationGeneration++
        // A destroyed service is no longer receiving. Clear the process-wide guard before a
        // later boot/network job checks it, or that job can mistake this stale instance for a
        // live receiver and skip recovery.
        running = false
        Diagnostics.record("service", "Destroyed" + if (wasRunning) " while running" else "")
        Diagnostics.receiverRunning(false)
        mainHandler.removeCallbacks(updateCheck)
        if (wasRunning || wasStarting) {
            startupExecutor.execute {
                val stopTiming = StartupTiming("service.destroy.stop")
                stopTiming.mark("begin")
                manager.stop()
                stopTiming.mark("completed")
            }
        }
        startupExecutor.shutdown()
        manager.unregisterStateCallback(stateCallback)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(com.weenas.castbay.R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    /**
     * Into the foreground, as media playback and a connected-device service (the phones casting
     * here). Android 15 and later don't let a service started at boot (BOOT_COMPLETED) take on
     * media playback, so the receiver then waits as a connected-device service alone, which is
     * enough to keep it running. False if neither is allowed.
     */
    private fun enterForeground(notification: Notification): Boolean {
        for (type in FOREGROUND_TYPES) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
                if (type != FOREGROUND_TYPES.first()) Diagnostics.record("service", "In the foreground as a connected device only")
                return true
            } catch (error: RuntimeException) {
                // ForegroundServiceStartNotAllowedException (an IllegalStateException), or a SecurityException.
                Diagnostics.record("service", "Foreground type $type not allowed (${error.javaClass.simpleName}: ${error.message?.take(80)})")
                Log.w(TAG, "Foreground service type $type not allowed", error)
            }
        }
        return false
    }

    private fun removeForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun buildNotification(message: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setContentTitle(getString(com.weenas.castbay.R.string.app_name))
            .setContentText(message)
            .setSmallIcon(com.weenas.castbay.R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }
}
