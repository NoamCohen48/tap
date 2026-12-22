package io.github.noamcohen48.tap.host

internal const val STANDBY_BUCKET_API = 28
internal const val RESTRICTED_BUCKET_API = 31
internal const val JOB_NAMESPACE_API = 34

/** Android may have handled the request before its reply was lost. */
class AndroidSystemIndeterminateException(val serial: String) :
    TapHostException("The Android system command on $serial has an indeterminate effect")

internal suspend fun Adb.androidMutation(serial: String, operation: String, arguments: List<String>): String {
    val result = systemShell(serial, arguments, mutation = true)
    val output = result.output
    val permission = output.lineSequence().any {
        val line = it.trim()
        line.startsWith("Permission Denial") || line.startsWith("java.lang.SecurityException") ||
            line.startsWith("Error: Permission Denial") || line.startsWith("Error: Requires permission")
    }
    if (permission) throw AndroidSystemException("Android denied $operation. Check component export, permissions and protected actions.")
    if (result.exitCode != 0 || output.lineSequence().any { it.startsWith("Error:") }) {
        throw AndroidSystemException("Android refused $operation")
    }
    return output
}

internal suspend fun Adb.androidRead(serial: String, vararg arguments: String): String {
    val result = systemShell(serial, arguments.toList(), mutation = false)
    if (result.exitCode != 0) throw AndroidSystemException("Android refused a system-state read")
    return result.output
}

internal data class AndroidBatteryState(val simulated: Boolean, val percent: Int, val plugged: Boolean) {
    companion object {
        fun parse(dump: String): AndroidBatteryState {
            val lines = dump.lineSequence().map(String::trim).toList()
            val sources = lines.filter { " powered:" in it }
            val level = lines.singleOrNull { it.startsWith("level: ") }?.substringAfter(": ")?.toIntOrNull()
            if ("Current Battery Service state:" !in lines || level !in 0..100 ||
                sources.size < 3 || sources.any { it.substringAfter(": ") !in setOf("true", "false") }
            ) throw AndroidSystemException("Unrecognized Android battery dump format")
            return AndroidBatteryState(
                simulated = lines.any { it.startsWith("(UPDATES STOPPED") },
                percent = checkNotNull(level),
                plugged = sources.any { it.endsWith(": true") },
            )
        }
    }
}
