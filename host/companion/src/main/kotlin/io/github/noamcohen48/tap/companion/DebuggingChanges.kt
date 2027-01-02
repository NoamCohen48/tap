package io.github.noamcohen48.tap.companion

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Once at the start, and each time Wireless or USB debugging is switched, by the person or by Android. */
internal fun debuggingChanges(context: Context): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    for (setting in listOf(WirelessHost.WIRELESS_DEBUGGING, WirelessHost.USB_DEBUGGING)) {
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(setting), false, observer)
    }
    trySend(Unit)
    awaitClose { context.contentResolver.unregisterContentObserver(observer) }
}.conflate()
