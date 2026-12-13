package com.music.bitchord.recognition

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.music.bitchord.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The foreground service Android requires while [PlaybackCapture] records
 * what the phone is playing. It holds a notification and nothing else, and
 * runs for the ten seconds of one recording.
 *
 * Adapted from LastWave (https://github.com/Clash-Projects/LastWave-Native, GNU GPL v3).
 */
class PlaybackCaptureService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val promoted = runCatching {
            createChannel()
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        }.isSuccess
        started.value = promoted
        if (!promoted) stopSelf()
        // Not sticky: a recording that was cut off has no one left waiting for it.
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.recognition_listening))
            .setContentText(getString(R.string.recognition_listening_phone))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.recognition_channel),
                // Up for ten seconds while the sheet already says what is
                // happening: no sound, no heads-up.
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.recognition_channel_description)
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val CHANNEL_ID = "recognition"

        /** Distinct from the downloads' and the uploads', and from playback's, which Media3 owns. */
        private const val NOTIFICATION_ID = 0x8177

        /** How long the service gets to come up before the recording is given up. */
        private const val START_TIMEOUT_MS = 3_000L

        /** Null while the service is starting, then whether it made it to the foreground. */
        private val started = MutableStateFlow<Boolean?>(null)

        /**
         * Starts the service, then turns the listener's consent ([resultCode]
         * and [data], the system's answer to [PlaybackCapture.consentIntent])
         * into a projection: in that order, which Android 14 requires. Null if
         * either step fails. The caller stops the service with [stop] in every
         * case, this one included.
         */
        suspend fun project(context: Context, resultCode: Int, data: Intent): MediaProjection? {
            val app = context.applicationContext
            started.value = null
            return try {
                // A plain start, made while the app is on screen, which the
                // service then promotes itself. Were the promotion refused, a
                // service started with startForegroundService would take the
                // app down with it; this one just stops.
                app.startService(Intent(app, PlaybackCaptureService::class.java))
                val up = withTimeoutOrNull(START_TIMEOUT_MS) { started.filterNotNull().first() } == true
                if (!up) return null
                // Made after the last suspension point and handed straight
                // back, so a cancellation can't drop a projection on the way
                // to the caller, who stops it.
                app.getSystemService(MediaProjectionManager::class.java)
                    ?.getMediaProjection(resultCode, data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PlaybackCaptureService::class.java))
            }
        }
    }
}
