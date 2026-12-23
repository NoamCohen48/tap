package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AndroidComponent as ComponentProto
import io.github.noamcohen48.tap.api.v1.AndroidIntent as IntentProto
import io.github.noamcohen48.tap.api.v1.AndroidIntentFlag as FlagProto
import io.github.noamcohen48.tap.api.v1.AndroidTask as TaskProto
import io.github.noamcohen48.tap.api.v1.AndroidActivityFragments as ActivityFragmentsProto
import io.github.noamcohen48.tap.api.v1.AndroidFragment as FragmentProto
import io.github.noamcohen48.tap.api.v1.AndroidFragmentManager as FragmentManagerProto
import io.github.noamcohen48.tap.api.v1.AndroidService as ServiceProto
import io.github.noamcohen48.tap.api.v1.AndroidJob as JobProto
import io.github.noamcohen48.tap.api.v1.AndroidAlarm as AlarmProto
import io.github.noamcohen48.tap.api.v1.AndroidExitReason as ExitProto
import io.github.noamcohen48.tap.api.v1.AndroidWakeLock as WakeLockProto
import io.github.noamcohen48.tap.api.v1.AudioUsageResponse as AudioUsageProto
import io.github.noamcohen48.tap.api.v1.AndroidLocationRequest as LocationRequestProto
import io.github.noamcohen48.tap.api.v1.AndroidSensorListener as SensorListenerProto
import io.github.noamcohen48.tap.api.v1.AndroidAppOp as AppOpProto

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

/**
 * One activity and its AndroidX fragments. [loaded] is false when Android kept only the activity's
 * record, to recreate it when it is opened again. [fragmentManager] is null then, and for an
 * activity that is not a `FragmentActivity`.
 */
data class ActivityFragments(
    val component: AndroidComponent,
    val taskId: Int,
    val userId: Int,
    val loaded: Boolean,
    val fragmentManager: AndroidFragmentManager?,
)

/**
 * An activity's fragment manager, or a fragment's child manager. [fragments] has the added ones,
 * the last added first, then those only the back stack keeps, the most recently left first.
 * [backStack] is top to bottom: Back pops the first entry.
 */
data class AndroidFragmentManager(val fragments: List<AndroidFragment>, val backStack: List<FragmentBackStackEntry>)

/**
 * One fragment instance. [className] has no package, is shortened in a minified build, and is empty
 * for an anonymous class or a fragment with its own `toString`. [added] is false when only the back
 * stack keeps it. [resumed] means it and its activity are resumed; a [hidden] fragment can be.
 * [children] is null when it has no fragments and no back stack of its own.
 */
data class AndroidFragment(
    val id: String,
    val className: String,
    val tag: String?,
    val added: Boolean,
    val hidden: Boolean,
    val detached: Boolean,
    val resumed: Boolean,
    val hasView: Boolean,
    val children: AndroidFragmentManager?,
)

/** One `addToBackStack(name)` transaction, with its [operations] in the order they ran. */
data class FragmentBackStackEntry(val name: String?, val operations: List<FragmentOperation>)

/**
 * One step of a transaction: [action] is `ADD`, `REMOVE`, `HIDE`, `SHOW` and so on; a replace is a
 * `REMOVE` and an `ADD`. [fragmentId] is the [AndroidFragment.id], empty when it has no fragment.
 */
data class FragmentOperation(val action: String, val fragmentId: String, val className: String)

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

/**
 * A wake lock. [onBehalf] is true when a system process holds it for the app, such as the audio
 * server during playback. A [disabled] lock is held but ignored by Android, as in Doze.
 */
data class AndroidWakeLock(
    val level: String,
    val tag: String,
    val heldMs: Long?,
    val disabled: Boolean,
    val onBehalf: Boolean,
)

/** What an app does with audio. */
data class AndroidAudioUsage(
    val players: List<AndroidAudioPlayer>,
    val recorders: List<AndroidAudioRecorder>,
    val focus: List<AndroidAudioFocus>,
)

/** An audio player the app has not released. [state] is Android's name; only `started` plays. */
data class AndroidAudioPlayer(val pid: Int, val type: String, val state: String, val usage: String?)

/** A recorder that started at least once. Android gives a [silenced] one only silence. */
data class AndroidAudioRecorder(val active: Boolean, val source: String, val silenced: Boolean)

/** A place in the audio focus stack. [loss] is null while the app holds focus. */
data class AndroidAudioFocus(val gain: String, val loss: String?)

/**
 * A location request. [intervalMs] is null for a passive one and [active] before API 31.
 * [onBehalf] is true when [requesterPackage] asks for the app, as Google Play services does.
 */
data class AndroidLocationRequest(
    val provider: String,
    val intervalMs: Long?,
    val active: Boolean?,
    val onBehalf: Boolean,
    val requesterPackage: String,
)

/** A sensor the app listens to and the class that listens. */
data class AndroidSensorListener(val sensor: String, val listener: String)

/**
 * An app operation, such as `RECORD_AUDIO`, with its mode and last use. Times count back from the
 * read and are null when Android has none recorded. [running] is null on API 29, which does not say.
 */
data class AndroidAppOp(
    val name: String,
    val mode: String,
    val running: Boolean?,
    val lastAccessAgoMs: Long?,
    val lastRejectAgoMs: Long?,
    val lastDurationMs: Long?,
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

internal fun ActivityFragmentsProto.toModel() = ActivityFragments(
    component.toModel(), taskId, userId, loaded, if (hasFragmentManager()) fragmentManager.toModel() else null,
)

private fun FragmentManagerProto.toModel(): AndroidFragmentManager = AndroidFragmentManager(
    fragmentsList.map { it.toModel() },
    backStackList.map { entry ->
        FragmentBackStackEntry(
            if (entry.hasName()) entry.name else null,
            entry.operationsList.map { FragmentOperation(it.action, it.fragmentId, it.className) },
        )
    },
)

private fun FragmentProto.toModel(): AndroidFragment = AndroidFragment(
    id, className, if (hasTag()) tag else null, added, hidden, detached, resumed, hasView,
    if (hasChildren()) children.toModel() else null,
)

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

internal fun WakeLockProto.toModel() = AndroidWakeLock(level, tag, heldMs.takeIf { hasHeldMs() }, disabled, onBehalf)

internal fun AudioUsageProto.toModel() = AndroidAudioUsage(
    players = playersList.map { AndroidAudioPlayer(it.pid, it.type, it.state, it.usage.takeIf { _ -> it.hasUsage() }) },
    recorders = recordersList.map { AndroidAudioRecorder(it.active, it.source, it.silenced) },
    focus = focusList.map { AndroidAudioFocus(it.gain, it.loss.takeIf { _ -> it.hasLoss() }) },
)

internal fun LocationRequestProto.toModel() = AndroidLocationRequest(
    provider, intervalMs.takeIf { hasIntervalMs() }, active.takeIf { hasActive() }, onBehalf, requesterPackage,
)

internal fun SensorListenerProto.toModel() = AndroidSensorListener(sensor, listener)

internal fun AppOpProto.toModel() = AndroidAppOp(
    name, mode, running.takeIf { hasRunning() }, lastAccessAgoMs.takeIf { hasLastAccessAgoMs() },
    lastRejectAgoMs.takeIf { hasLastRejectAgoMs() }, lastDurationMs.takeIf { hasLastDurationMs() },
)

private inline fun <reified T : Enum<T>> namedEnum(name: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: fallback
