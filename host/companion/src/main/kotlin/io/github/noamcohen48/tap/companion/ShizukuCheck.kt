package io.github.noamcohen48.tap.companion

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** One local UserService binding for one explicit tap of the Settings check button. */
internal suspend fun runShizukuCheck(context: Context): String? {
    val args = Shizuku.UserServiceArgs(ComponentName(context, SettingsCheckService::class.java))
        .tag("tap-settings-check")
        .processNameSuffix("settings_check")
        .daemon(false)
        .version(1)
    val service = CompletableDeferred<ISettingsCheck>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(ISettingsCheck.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.completeExceptionally(IllegalStateException("Shizuku disconnected."))
        }
    }
    Shizuku.bindUserService(args, connection)
    try {
        val check = withTimeout(10_000) { service.await() }
        return withContext(Dispatchers.IO) { check.runCheck() }
    } finally {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }
}
