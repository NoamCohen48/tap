package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidComponent
import io.github.noamcohen48.tap.api.v1.AndroidIntent
import io.github.noamcohen48.tap.api.v1.AndroidIntentFlag
import io.github.noamcohen48.tap.api.v1.IntentExtra
import io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse

internal enum class AndroidIntentCommand(val tokens: List<String>) {
    ACTIVITY(listOf("start", "-W")),
    BROADCAST(listOf("broadcast")),
    SERVICE(listOf("startservice")),
    FOREGROUND_SERVICE(listOf("start-foreground-service")),
    STOP_SERVICE(listOf("stopservice")),
}

private val actionName = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,254}")
private val mime = Regex("""[A-Za-z0-9!#$&^_.+*-]+/[A-Za-z0-9!#$&^_.+*-]+""")
private val uriScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val broadcastResult = Regex("""Broadcast completed: result=(-?\d+)(?:,.*)?""")

internal fun AndroidIntent.checkedArguments(command: AndroidIntentCommand): List<String> {
    require(hasAction() || hasDataUri() || hasComponent()) { "An action, data URI or component is required" }
    require(command in setOf(AndroidIntentCommand.ACTIVITY, AndroidIntentCommand.BROADCAST) || hasComponent()) {
        "Service intents require an explicit component"
    }
    if (hasAction()) require(actionName.matches(action)) { "Invalid Android intent action" }
    if (hasDataUri()) require(isBoundedIntentUri(dataUri)) { "Intent data must be an absolute URI of at most 2048 characters" }
    if (hasMimeType()) require(mimeType.length <= 255 && mime.matches(mimeType)) { "Invalid Android intent MIME type" }
    require(categoriesCount <= 16 && categoriesList.distinct().size == categoriesCount && categoriesList.all(actionName::matches)) {
        "Intent categories must be distinct, valid names, at most 16"
    }
    if (hasPackageName()) {
        packageArgument(packageName)
        require(!isDriverPackage(packageName)) { "An intent cannot explicitly target the Tap driver" }
    }
    if (hasComponent()) {
        packageArgument(component.packageName)
        require(!isDriverPackage(component.packageName)) { "An intent cannot explicitly target the Tap driver" }
        require(component.className.length in 1..300 && androidClass.matches(component.className)) { "Invalid Android component class" }
        require(!hasPackageName() || packageName == component.packageName) { "Intent package and component must agree" }
    }
    require(extrasCount <= 64 && extrasList.map { it.key }.toSet().size == extrasCount) { "At most 64 distinct extras are allowed" }
    extrasList.forEach(::checkIntentExtra)
    require(flagsCount <= 7 && flagsList.distinct().size == flagsCount) { "Intent flags must be distinct" }
    val options = flagsList.filterNot { it == AndroidIntentFlag.ANDROID_INTENT_FLAG_NEW_TASK }.map { flagArgument(it, command) }
    val newTask = AndroidIntentFlag.ANDROID_INTENT_FLAG_NEW_TASK in flagsList
    require(!newTask || command == AndroidIntentCommand.ACTIVITY) { "NEW_TASK requires an activity intent" }
    if (AndroidIntentFlag.ANDROID_INTENT_FLAG_GRANT_READ_URI_PERMISSION in flagsList) {
        require(hasDataUri() && dataUri.startsWith("content://")) { "A read URI grant requires a content data URI" }
    }
    if (AndroidIntentFlag.ANDROID_INTENT_FLAG_CLEAR_TASK in flagsList) {
        require(AndroidIntentFlag.ANDROID_INTENT_FLAG_NEW_TASK in flagsList) { "CLEAR_TASK requires NEW_TASK" }
    }
    val arguments = buildList {
        add("am")
        addAll(command.tokens)
        addAll(listOf("--user", "current"))
        if (hasAction()) addAll(listOf("-a", action))
        if (hasDataUri()) addAll(listOf("-d", dataUri))
        if (hasMimeType()) addAll(listOf("-t", mimeType))
        categoriesList.forEach { addAll(listOf("-c", it)) }
        if (hasPackageName()) addAll(listOf("-p", packageName))
        if (hasComponent()) addAll(listOf("-n", "${component.packageName}/${component.className}"))
        extrasList.forEach { addAll(extraArguments(it)) }
        if (newTask) addAll(listOf("-f", "0x10000000"))
        addAll(options)
    }
    require(arguments.sumOf { shellQuote(it).toByteArray(Charsets.UTF_8).size + 1 } <= 32_768) {
        "Intent command exceeds 32 KiB after quoting"
    }
    return arguments
}

private fun isBoundedIntentUri(value: String): Boolean =
    value.length in 1..2048 && uriScheme.containsMatchIn(value) && value.none { it.isWhitespace() || it.isISOControl() }

private fun checkIntentExtra(extra: IntentExtra) {
    require(extra.key.length in 1..256 && extra.key.none { it.isWhitespace() || it.isISOControl() }) { "Invalid intent extra key" }
    when (extra.valueCase) {
        IntentExtra.ValueCase.STRING_VALUE -> require(extra.stringValue.length <= 4096 && '\u0000' !in extra.stringValue) {
            "Intent strings must be at most 4096 characters with no NUL"
        }
        IntentExtra.ValueCase.URI_VALUE -> require(isBoundedIntentUri(extra.uriValue)) { "Invalid intent extra URI" }
        IntentExtra.ValueCase.FLOAT_VALUE -> require(extra.floatValue.isFinite()) { "Intent extra float must be finite" }
        IntentExtra.ValueCase.VALUE_NOT_SET, null -> throw IllegalArgumentException("An intent extra needs a typed value")
        else -> Unit
    }
}

private fun flagArgument(flag: AndroidIntentFlag, command: AndroidIntentCommand): String {
    when (flag) {
        AndroidIntentFlag.ANDROID_INTENT_FLAG_GRANT_READ_URI_PERMISSION -> {
            require(command != AndroidIntentCommand.STOP_SERVICE) { "Read grants are unavailable when stopping a service" }
            return "--grant-read-uri-permission"
        }
        AndroidIntentFlag.ANDROID_INTENT_FLAG_INCLUDE_STOPPED_PACKAGES -> {
            require(command == AndroidIntentCommand.BROADCAST) { "INCLUDE_STOPPED_PACKAGES is a broadcast flag" }
            return "--include-stopped-packages"
        }
        AndroidIntentFlag.ANDROID_INTENT_FLAG_UNSPECIFIED, AndroidIntentFlag.UNRECOGNIZED ->
            throw IllegalArgumentException("A known Android intent flag is required")
        else -> {
            require(command == AndroidIntentCommand.ACTIVITY) { "Activity flags require an activity intent" }
            return "--activity-" + flag.name.removePrefix("ANDROID_INTENT_FLAG_").lowercase().replace('_', '-')
        }
    }
}

internal object AndroidIntentReplies {
    private fun checkPermission(output: String) {
        if (output.lineSequence().any {
                it.startsWith("Permission Denial") || it.startsWith("java.lang.SecurityException:") ||
                    it.startsWith("Error: Permission Denial") || it.startsWith("Error: Requires permission") ||
                    it.startsWith("Error: Activity not started, you do not have permission")
            }
        ) throw AndroidSystemException("Android denied the intent. Check component export, permissions and protected actions.")
    }

    fun activity(result: Adb.Result, serial: String): StartIntentActivityResponse {
        checkPermission(result.output)
        if (result.output.lineSequence().any {
                it.startsWith("Error: Activity not started, unable to resolve") || it.startsWith("Error: Activity class ")
            }
        ) throw AndroidSystemException("No Android activity can handle the intent")
        if (result.exitCode != 0 || AmStartOutput.failure(result.output) != null ||
            result.output.contains("current activity is being kept for the user") ||
            result.output.contains("should be handled by the caller")
        ) throw AndroidSystemException("Android refused the activity intent")
        val lines = result.output.lines()
        val status = lines.singleOrNull { it.startsWith("Status: ") }
        if (status != "Status: ok" && status != "Status: timeout") {
            throw AndroidSystemIndeterminateException(serial)
        }
        return StartIntentActivityResponse.newBuilder().setWaitTimedOut(status == "Status: timeout").apply {
            AmStartOutput.activity(result.output)?.let { name ->
                setActivity(androidComponent(name) ?: throw AndroidSystemException("Android reported an invalid activity component"))
            }
        }.build()
    }

    fun broadcast(result: Adb.Result): Int {
        checkPermission(result.output)
        if (result.exitCode != 0) throw AndroidSystemException("Android refused the broadcast")
        return result.output.lineSequence().firstNotNullOfOrNull { broadcastResult.matchEntire(it) }
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: throw AndroidSystemException("Android did not report broadcast completion")
    }

    fun startService(result: Adb.Result, component: AndroidComponent): AndroidComponent {
        checkPermission(result.output)
        if (result.exitCode != 0 || result.output.lineSequence().any { it.startsWith("Error:") }) {
            throw AndroidSystemException("Android refused to start the service")
        }
        return checkNotNull(androidComponent("${component.packageName}/${component.className}"))
    }

    fun stopService(result: Adb.Result): Boolean {
        checkPermission(result.output)
        // AOSP 29/34 return a nonzero status even when stopService reports success.
        return when (result.output.lineSequence().lastOrNull()) {
            "Service stopped" -> true
            "Service not stopped: was not running." -> false
            else -> throw AndroidSystemException("Android refused to stop the service")
        }
    }
}
