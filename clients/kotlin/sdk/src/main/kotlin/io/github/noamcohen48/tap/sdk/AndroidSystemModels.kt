package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AndroidComponent as ComponentProto
import io.github.noamcohen48.tap.api.v1.AndroidIntent as IntentProto
import io.github.noamcohen48.tap.api.v1.AndroidIntentFlag as FlagProto
import io.github.noamcohen48.tap.api.v1.AndroidTask as TaskProto
import io.github.noamcohen48.tap.api.v1.AndroidService as ServiceProto
import io.github.noamcohen48.tap.api.v1.AndroidJob as JobProto
import io.github.noamcohen48.tap.api.v1.AndroidAlarm as AlarmProto
import io.github.noamcohen48.tap.api.v1.AndroidExitReason as ExitProto

/** Android package and class. An input class can be relative, such as `.MainActivity`. */
data class AndroidComponent(val packageName: String, val className: String) {
    internal fun toProto(): ComponentProto = ComponentProto.newBuilder()
        .setPackageName(packageName).setClassName(className).build()
}

internal fun ComponentProto.toModel() = AndroidComponent(packageName, className)

/** One Android task and its activities, from top to bottom. */
data class AndroidTask(val taskId: Int, val displayId: Int, val activities: List<AndroidActivity>)

/** An Android activity with its reported lifecycle state and user. */
data class AndroidActivity(val component: AndroidComponent, val userId: Int, val state: String)

/** One active Android service instance. */
data class AndroidService(val component: AndroidComponent, val userId: Int, val foreground: Boolean)

/** Scheduler state at the time Android generated its dump. */
enum class AndroidJobState { UNKNOWN, WAITING, READY, PENDING, RUNNING }

/** A registered job, its source user and constraint state. */
data class AndroidJob(
    val jobId: Int,
    val namespace: String?,
    val service: AndroidComponent,
    val sourceUserId: Int,
    val requiredConstraints: List<String>,
    val satisfiedConstraints: List<String>,
    val state: AndroidJobState,
)

/** Time base and wakeup behavior of an Android alarm. */
enum class AndroidAlarmType { UNKNOWN, RTC_WAKEUP, RTC, ELAPSED_REALTIME_WAKEUP, ELAPSED_REALTIME }

/** An Android alarm. The time base of [originalTriggerMs] is determined by [type]. */
data class AndroidAlarm(
    val type: AndroidAlarmType,
    val originalTriggerMs: Long,
    val triggerElapsedMs: Long?,
    val repeatIntervalMs: Long,
)

/** A system-retained process exit. [timestamp] is the device's local wall clock. */
data class AndroidExitReason(
    val timestamp: String,
    val pid: Int,
    val processName: String,
    val userId: Int,
    val reasonCode: Int,
    val reason: String,
    val subreasonCode: Int?,
    val status: Int,
)

/** The package process identities Tap observed and the subset that survived the request. */
data class BackgroundKill(val observedBefore: List<AppProcess>, val stillRunning: List<AppProcess>)

/** Android app standby buckets. RESTRICTED requires API 31. */
enum class StandbyBucket { ACTIVE, WORKING_SET, FREQUENT, RARE, RESTRICTED }

/** A level for Android's trim-memory callback. */
enum class TrimMemoryLevel { HIDDEN, RUNNING_MODERATE, RUNNING_LOW, RUNNING_CRITICAL, BACKGROUND, MODERATE, COMPLETE }

/** Explicit intent flag choices. Some flags only apply to activity starts or broadcasts. */
enum class AndroidIntentFlag { NEW_TASK, CLEAR_TASK, CLEAR_TOP, SINGLE_TOP, NO_HISTORY, GRANT_READ_URI_PERMISSION, INCLUDE_STOPPED_PACKAGES }

/** A URI-valued intent extra. A plain String extra stays an Android String. */
data class IntentUri(val value: String)

/** Structured Android intent. Extras support String, Boolean, Int, Long, Float and [IntentUri]. */
data class AndroidIntent(
    val action: String? = null,
    val dataUri: String? = null,
    val mimeType: String? = null,
    val categories: List<String> = emptyList(),
    val packageName: String? = null,
    val component: AndroidComponent? = null,
    val extras: Map<String, Any> = emptyMap(),
    val flags: Set<AndroidIntentFlag> = emptySet(),
) {
    internal fun toProto(): IntentProto = IntentProto.newBuilder().apply {
        this@AndroidIntent.action?.let(::setAction)
        this@AndroidIntent.dataUri?.let(::setDataUri)
        this@AndroidIntent.mimeType?.let(::setMimeType)
        addAllCategories(this@AndroidIntent.categories)
        this@AndroidIntent.packageName?.let(::setPackageName)
        this@AndroidIntent.component?.let { setComponent(it.toProto()) }
        addAllExtras(intentExtras(this@AndroidIntent.extras))
        addAllFlags(this@AndroidIntent.flags.map { FlagProto.valueOf("ANDROID_INTENT_FLAG_${it.name}") })
    }.build()
}

/** Activity reported by Android, including a resolver activity if the chooser opened. */
data class StartedAndroidActivity(val activity: AndroidComponent?, val waitTimedOut: Boolean)

internal fun TaskProto.toModel() = AndroidTask(taskId, displayId, activitiesList.map {
    AndroidActivity(it.component.toModel(), it.userId, it.state)
})

internal fun ServiceProto.toModel() = AndroidService(component.toModel(), userId, foreground)

internal fun JobProto.toModel() = AndroidJob(
    jobId, namespace.takeIf { hasNamespace() }, service.toModel(), sourceUserId, requiredConstraintsList,
    satisfiedConstraintsList, namedEnum(state.name.removePrefix("ANDROID_JOB_STATE_"), AndroidJobState.UNKNOWN),
)

internal fun AlarmProto.toModel() = AndroidAlarm(
    namedEnum(type.name.removePrefix("ANDROID_ALARM_TYPE_"), AndroidAlarmType.UNKNOWN),
    originalTriggerMs, triggerElapsedMs.takeIf { hasTriggerElapsedMs() }, repeatIntervalMs,
)

internal fun ExitProto.toModel() = AndroidExitReason(
    timestamp, pid, processName, userId, reasonCode, reason, subreasonCode.takeIf { hasSubreasonCode() }, status,
)

private inline fun <reified T : Enum<T>> namedEnum(name: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: fallback
