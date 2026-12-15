package com.music.bitchord.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether this phone is in a car: projecting to Android Auto, or itself an Android
 * Automotive head unit. The platform's own answer (the car-connection provider and its
 * update broadcast, what androidx.car.app's CarConnection reads), not the session's
 * controllers: Android Auto browses through a legacy connection that never reports
 * connecting, and its controller is dropped after five idle minutes mid-drive.
 *
 * [onChange] runs on the main thread each time the answer changes.
 *
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord, GNU GPL v3).
 */
internal class CarConnection(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onChange: () -> Unit,
) {
    @Volatile var inCar = false
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    fun start() {
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(CAR_CONNECTION_UPDATED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        refresh()
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun refresh() {
        scope.launch(Dispatchers.IO) {
            val connected = context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) ||
                runCatching {
                    context.contentResolver.query(CAR_CONNECTION_URI, arrayOf(CAR_CONNECTION_STATE), null, null, null)
                        ?.use { it.moveToFirst() && it.getInt(0) != CAR_CONNECTION_NONE }
                }.getOrNull() == true
            withContext(Dispatchers.Main) {
                if (connected == inCar) return@withContext
                inCar = connected
                onChange()
            }
        }
    }

    private companion object {
        /** androidx.car.app's car-connection contract: provider, column, "not connected", and its broadcast. */
        val CAR_CONNECTION_URI: Uri = Uri.parse("content://androidx.car.app.connection")
        const val CAR_CONNECTION_STATE = "CarConnectionState"
        const val CAR_CONNECTION_NONE = 0
        const val CAR_CONNECTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
    }
}
