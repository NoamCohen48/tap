package io.github.noamcohen48.tap.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Android can keep its pairing dialog open while the user replies from the notification shade. */
class PairingReply : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString() ?: return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                status.value = app.getString(R.string.pairing)
                val parts = reply.trim().split(Regex("\\s+"), limit = 3)
                val port = if (parts.size == 2) parts[0].toIntOrNull() else null
                if (parts.size !in 1..2 || (parts.size == 2 && port == null) || !parts.last().matches(Regex("[0-9]{6}"))) {
                    error(app.getString(R.string.pairing_invalid))
                }
                withTimeout(9_000) { (app as CompanionApplication).wirelessHost.pair(parts.last(), port) }
                status.value = app.getString(R.string.paired)
                show(app, app.getString(R.string.paired), allowReply = false)
            } catch (failure: Exception) {
                TapLog.fail("phone", "Pairing", failure)
                val detail = if (failure is IllegalStateException) failure.message.orEmpty() else app.getString(R.string.pair_retry)
                val message = app.getString(R.string.pairing_failed, detail)
                status.value = message
                show(app, message, allowReply = true)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val CHANNEL = "android_pairing"
        private const val REPLY = "pairing_code"
        private const val ALERT = 41
        internal val status = MutableStateFlow<String?>(null)

        internal fun prepare(context: Context) {
            status.value = null
            show(context, context.getString(R.string.pairing_instructions), allowReply = true)
        }

        private fun show(context: Context, message: String, allowReply: Boolean) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, context.getString(R.string.pairing_channel), NotificationManager.IMPORTANCE_DEFAULT,
            ))
            // As the launcher does it, so Ask Tap comes back at the step it was left at.
            val openApp = PendingIntent.getActivity(context, ALERT, Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val builder = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_tap_mark)
                .setContentTitle(context.getString(R.string.pair_phone))
                .setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setContentIntent(openApp)
                .setAutoCancel(!allowReply)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(120_000)
            if (allowReply) {
                val reply = PendingIntent.getBroadcast(context, ALERT, Intent(context, PairingReply::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
                val input = RemoteInput.Builder(REPLY)
                    .setLabel(context.getString(R.string.pairing_reply)).build()
                builder.addAction(Notification.Action.Builder(null, context.getString(R.string.enter_pairing_code), reply)
                    .addRemoteInput(input)
                    .setAuthenticationRequiredCompat()
                    .build())
            }
            runCatching { manager.notify(ALERT, builder.build()) }
        }

        private fun Notification.Action.Builder.setAuthenticationRequiredCompat() = apply {
            if (android.os.Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
        }
    }
}
