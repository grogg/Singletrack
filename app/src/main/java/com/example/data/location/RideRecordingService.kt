package com.example.data.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.FormatUtils
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.math.roundToInt

enum class RideNotificationAction {
    PAUSE,
    RESUME,
    FINISH
}

data class RideNotificationSnapshot(
    val status: RideRecordingStatus = RideRecordingStatus.RECORDING,
    val trailName: String? = null,
    val elapsedSeconds: Long = 0L,
    val distanceMiles: Double = 0.0,
    val currentSpeedMph: Double = 0.0,
    val elevationGainFeet: Double = 0.0,
    val measurementUnit: MeasurementUnit = MeasurementUnit.IMPERIAL,
    val heartRateBpm: Int? = null
)

object RideRecordingNotificationBus {
    private val _actions = MutableSharedFlow<RideNotificationAction>(extraBufferCapacity = 8)
    val actions: SharedFlow<RideNotificationAction> = _actions.asSharedFlow()

    @Volatile
    var latestSnapshot: RideNotificationSnapshot? = null

    fun dispatchAction(action: RideNotificationAction): Boolean {
        _actions.tryEmit(action)
        return _actions.subscriptionCount.value > 0
    }
}

class RideRecordingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel(this)
        val action = intent?.action

        val snapshot = RideRecordingNotificationBus.latestSnapshot ?: RideNotificationSnapshot()
        if (!hasLocationPermission(this)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val effectiveSnapshot = when (action) {
            ACTION_PAUSE -> snapshot.copy(status = RideRecordingStatus.PAUSED).also {
                RideRecordingNotificationBus.latestSnapshot = it
            }
            ACTION_RESUME -> snapshot.copy(status = RideRecordingStatus.RECORDING).also {
                RideRecordingNotificationBus.latestSnapshot = it
            }
            else -> snapshot
        }

        val initialNotification = buildNotification(this, effectiveSnapshot)
        startForegroundWithLocationType(initialNotification)
        isForegroundRunning = true
        serviceStartRequested = true

        when (action) {
            ACTION_PAUSE -> {
                RideRecordingNotificationBus.dispatchAction(RideNotificationAction.PAUSE)
            }
            ACTION_RESUME -> {
                RideRecordingNotificationBus.dispatchAction(RideNotificationAction.RESUME)
            }
            ACTION_FINISH -> {
                val hasCollector = RideRecordingNotificationBus.dispatchAction(RideNotificationAction.FINISH)
                if (!hasCollector) {
                    stopForegroundAndSelf()
                }
            }
            ACTION_STOP -> {
                stopForegroundAndSelf()
            }
            else -> {
                if (effectiveSnapshot.status == RideRecordingStatus.IDLE) {
                    stopForegroundAndSelf()
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundRunning = false
        serviceStartRequested = false
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopForegroundAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun startForegroundWithLocationType(notification: Notification) {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
    }

    private fun stopForegroundAndSelf() {
        isForegroundRunning = false
        serviceStartRequested = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val CHANNEL_ID = "ride_recording_channel"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_OPEN_RECORDING_COCKPIT = "extra_open_recording_cockpit"

        const val ACTION_SYNC = "com.example.action.RIDE_NOTIFICATION_SYNC"
        const val ACTION_PAUSE = "com.example.action.RIDE_NOTIFICATION_PAUSE"
        const val ACTION_RESUME = "com.example.action.RIDE_NOTIFICATION_RESUME"
        const val ACTION_FINISH = "com.example.action.RIDE_NOTIFICATION_FINISH"
        const val ACTION_STOP = "com.example.action.RIDE_NOTIFICATION_STOP"

        private const val REQUEST_CODE_OPEN_APP = 100
        private const val REQUEST_CODE_PAUSE = 101
        private const val REQUEST_CODE_RESUME = 102
        private const val REQUEST_CODE_FINISH = 103

        @Volatile
        internal var isForegroundRunning: Boolean = false

        @Volatile
        internal var serviceStartRequested: Boolean = false

        @Volatile
        private var channelCreated: Boolean = false

        fun canPostNotifications(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        private fun hasLocationPermission(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }

        fun ensureNotificationChannel(context: Context) {
            if (channelCreated) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) {
                channelCreated = true
                return
            }
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.ride_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.ride_notification_channel_description)
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
            channelCreated = true
        }

        fun syncNotification(
            context: Context,
            activeRide: ActiveRideMetrics,
            measurementUnit: MeasurementUnit
        ) {
            val appContext = context.applicationContext
            if (activeRide.status == RideRecordingStatus.IDLE) {
                stopNotification(appContext)
                return
            }

            val snapshot = RideNotificationSnapshot(
                status = activeRide.status,
                trailName = activeRide.targetTrailName,
                elapsedSeconds = activeRide.elapsedSeconds,
                distanceMiles = activeRide.distanceMiles,
                currentSpeedMph = activeRide.currentSpeedMph,
                elevationGainFeet = activeRide.elevationGainFeet,
                measurementUnit = measurementUnit,
                heartRateBpm = activeRide.currentHeartRateBpm
            )
            RideRecordingNotificationBus.latestSnapshot = snapshot
            ensureNotificationChannel(appContext)

            val shouldStartService = !isForegroundRunning && !serviceStartRequested && hasLocationPermission(appContext)
            if (shouldStartService) {
                serviceStartRequested = true
                val startIntent = Intent(appContext, RideRecordingService::class.java).apply {
                    action = ACTION_SYNC
                }
                val started = runCatching {
                    ContextCompat.startForegroundService(appContext, startIntent)
                }.isSuccess
                if (!started) {
                    serviceStartRequested = false
                    postDirectNotificationIfPermitted(appContext, snapshot)
                }
                return
            }

            postDirectNotificationIfPermitted(appContext, snapshot)
        }

        fun stopNotification(context: Context) {
            val appContext = context.applicationContext
            RideRecordingNotificationBus.latestSnapshot = RideNotificationSnapshot(
                status = RideRecordingStatus.IDLE
            )
            if (isForegroundRunning || serviceStartRequested) {
                serviceStartRequested = false
                isForegroundRunning = false
                runCatching {
                    appContext.stopService(Intent(appContext, RideRecordingService::class.java))
                }
            }
            runCatching {
                NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID)
            }
        }

        private fun postDirectNotificationIfPermitted(
            context: Context,
            snapshot: RideNotificationSnapshot
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            try {
                NotificationManagerCompat.from(context)
                    .notify(NOTIFICATION_ID, buildNotification(context, snapshot))
            } catch (_: SecurityException) {
                // Notification permission revoked concurrently
            }
        }

        fun buildNotification(
            context: Context,
            snapshot: RideNotificationSnapshot
        ): Notification {
            ensureNotificationChannel(context)
            val trailName = snapshot.trailName?.trim()?.takeIf { it.isNotEmpty() }
            val title = when (snapshot.status) {
                RideRecordingStatus.PAUSED -> {
                    if (trailName != null) {
                        context.getString(R.string.ride_notification_title_paused_trail, trailName)
                    } else {
                        context.getString(R.string.ride_notification_title_paused)
                    }
                }
                else -> {
                    if (trailName != null) {
                        context.getString(R.string.ride_notification_title_recording_trail, trailName)
                    } else {
                        context.getString(R.string.ride_notification_title_recording)
                    }
                }
            }

            val elapsed = FormatUtils.formatDuration(snapshot.elapsedSeconds)
            val distance = FormatUtils.formatDistance(
                miles = snapshot.distanceMiles,
                unit = snapshot.measurementUnit,
                decimals = 2
            )
            val speed = FormatUtils.formatSpeed(
                mph = snapshot.currentSpeedMph,
                unit = snapshot.measurementUnit
            )
            val summaryLine = "$elapsed • $distance • $speed"

            val detailExtras = buildList {
                if (snapshot.elevationGainFeet >= 1.0) {
                    add("Gain ${FormatUtils.formatElevation(snapshot.elevationGainFeet, snapshot.measurementUnit, prefix = "+")}")
                }
                snapshot.heartRateBpm?.takeIf { it > 0 }?.let { hr ->
                    add("$hr bpm")
                }
            }
            val expandedText = if (detailExtras.isEmpty()) {
                summaryLine
            } else {
                "$summaryLine\n${detailExtras.joinToString(" • ")}"
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_RECORDING_COCKPIT, true)
            }
            val openPendingIntent = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_bike)
                .setContentTitle(title)
                .setContentText(summaryLine)
                .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
                .setSubText(
                    if (snapshot.status == RideRecordingStatus.PAUSED) "Paused" else "Live GPS"
                )
                .setContentIntent(openPendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_WORKOUT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

            if (snapshot.status == RideRecordingStatus.PAUSED) {
                builder.addAction(
                    0,
                    context.getString(R.string.ride_notification_action_resume),
                    serviceActionPendingIntent(context, REQUEST_CODE_RESUME, ACTION_RESUME)
                )
            } else {
                builder.addAction(
                    0,
                    context.getString(R.string.ride_notification_action_pause),
                    serviceActionPendingIntent(context, REQUEST_CODE_PAUSE, ACTION_PAUSE)
                )
            }
            builder.addAction(
                0,
                context.getString(R.string.ride_notification_action_finish),
                serviceActionPendingIntent(context, REQUEST_CODE_FINISH, ACTION_FINISH)
            )

            return builder.build()
        }

        private fun serviceActionPendingIntent(
            context: Context,
            requestCode: Int,
            action: String
        ): PendingIntent {
            val intent = Intent(context, RideRecordingService::class.java).apply {
                this.action = action
            }
            return PendingIntent.getForegroundService(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
