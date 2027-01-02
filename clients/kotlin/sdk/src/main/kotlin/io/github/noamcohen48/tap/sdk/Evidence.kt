package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.NodeFlag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.EvidencePart as EvidencePartProto
import io.github.noamcohen48.tap.api.v1.EvidencePolicy as EvidencePolicyProto
import io.github.noamcohen48.tap.api.v1.ScreenNode as ScreenNodeProto

/**
 * What the server captures around commands. Null (or no [packages]) leaves a field to the surrounding
 * [withEvidencePolicy], then to [DeviceOptions.evidence] or [Device.setEvidencePolicy], then to
 * the server, whose default is [onFailure] and [image] on and the rest off.
 */
data class EvidencePolicy(
    /** Read the structured screen right after a failure. The failure is returned at once; the next command waits for the read. */
    val onFailure: Boolean? = null,
    /** Take a picture too. Pictures are not redacted. */
    val image: Boolean? = null,
    /**
     * Keep the screen every input is made on in the connection's history ([HistoryPayload.Evidence]),
     * read just before the input, which waits for the read. The screen an input led to is the one
     * before the next input, as settled as your own waits made it; the last one is captured when
     * this is switched off or the device is detached.
     */
    val beforeInput: Boolean? = null,
    /**
     * Keep the screen right after every input that succeeded too. Nothing waits for the app to react
     * unless [settle] asks for it; the next command waits for the capture.
     */
    val afterInput: Boolean? = null,
    /**
     * Keep the screen that ended every wait command that succeeded too, read right after it. Unlike
     * the screen before the next input, it is there when no input follows. The next command waits
     * for the capture. A wait the client polls itself is not one command and has none:
     * use [Device.captureEvidence].
     */
    val afterWait: Boolean? = null,
    /**
     * For [afterInput]: wait up to this long, at most 5 seconds, for the screen's accessibility events
     * to pause before reading it. [EvidenceInfo.settled] says whether they did.
     */
    val settle: Duration? = null,
    /**
     * Keep only screens of these apps in history; another app's screen is kept as missing, with the
     * reason [EvidenceMissingReason.OTHER_APP]. Empty: every app, or the surrounding policy's list.
     */
    val packages: List<String> = emptyList(),
    /** Take a picture with the screens [beforeInput], [afterInput] and [afterWait] keep. Null: as [image], which decides for failures. */
    val historyImage: Boolean? = null,
) {
    init {
        require(settle == null || settle in Duration.ZERO..5.seconds) { "settle must be 0 to 5 seconds" }
    }

    internal fun over(outer: EvidencePolicy?) =
        EvidencePolicy(
            onFailure ?: outer?.onFailure,
            image ?: outer?.image,
            beforeInput ?: outer?.beforeInput,
            afterInput ?: outer?.afterInput,
            afterWait ?: outer?.afterWait,
            settle ?: outer?.settle,
            packages.ifEmpty { outer?.packages.orEmpty() },
            historyImage ?: outer?.historyImage,
        )
}

/** The policy [withEvidencePolicy] put on the commands of a block. */
internal class EvidenceScope(
    val policy: EvidencePolicy,
) : AbstractCoroutineContextElement(EvidenceScope) {
    companion object Key : CoroutineContext.Key<EvidenceScope>
}

/** The outcome of asking for evidence of a failure the client itself detected. */
internal class AskedEvidence(
    val id: String?,
    val missing: String?,
)

/**
 * Overrides the devices' [EvidencePolicy] for the commands sent inside [block]. For a loop that
 * expects failures:
 *
 * ```
 * withEvidencePolicy(onFailure = false) { while (!tryTap(button)) { … } }
 * ```
 *
 * With [beforeInput] a block keeps the screens its own inputs were made on; the screen its last
 * input led to is there only when a later input of the same policy, or [afterInput], reads it. To
 * record a whole stretch use [Device.setEvidencePolicy].
 *
 * A block inside a block overrides only the fields it names.
 */
suspend fun <T> withEvidencePolicy(
    onFailure: Boolean? = null,
    image: Boolean? = null,
    beforeInput: Boolean? = null,
    afterInput: Boolean? = null,
    afterWait: Boolean? = null,
    settle: Duration? = null,
    packages: List<String> = emptyList(),
    historyImage: Boolean? = null,
    block: suspend CoroutineScope.() -> T,
): T {
    val outer = currentCoroutineContext()[EvidenceScope]?.policy
    val policy = EvidencePolicy(onFailure, image, beforeInput, afterInput, afterWait, settle, packages, historyImage)
    return withContext(EvidenceScope(policy.over(outer)), block)
}

/** When evidence was captured. */
enum class EvidenceMoment {
    /** Right after a command failed. */
    AFTER_FAILURE,

    /** When [Device.captureEvidence] asked. */
    ON_REQUEST,

    /** Just before an input was sent ([EvidencePolicy.beforeInput]). */
    BEFORE_INPUT,

    /** Right after an input succeeded ([EvidencePolicy.afterInput]). */
    AFTER_INPUT,

    /** Right after a wait succeeded ([EvidencePolicy.afterWait]). */
    AFTER_WAIT,

    /** When `beforeInput` was switched off or the device was detached: the screen the last input led to. */
    CLOSING,
    UNKNOWN,
}

/** Whether a part of the evidence is there. */
enum class EvidenceStatus {
    CAPTURED,

    /** Not asked for. */
    OFF,

    /** Asked for and missing: [EvidencePart.reason] says why. */
    MISSING,
}

/** Why a part of the evidence is missing. */
enum class EvidenceMissingReason {
    /** A window on screen forbids capture (`FLAG_SECURE`); no picture, never a black one. */
    SECURE_WINDOW,

    /** Not read within the capture's own budget, usually because the app does not respond. */
    TIMED_OUT,
    DRIVER_BUSY,
    DRIVER_LOST,
    DETACHED,

    /** Android or the app refused the read: [EvidencePart.detail] has its words. */
    CAPTURE_FAILED,
    TOO_LARGE,
    UNSUPPORTED,

    /** The active window belonged to an app outside [EvidencePolicy.packages]. */
    OTHER_APP,

    /** The server's history was at its hard storage limit. */
    STORAGE_LIMIT,

    /** It was kept, and retention has removed it since. */
    EXPIRED,
    UNKNOWN,
}

/** The structured screen or the picture: whether it was read, and when. */
data class EvidencePart(
    val status: EvidenceStatus,
    val reason: EvidenceMissingReason?,
    val detail: String,
    /** On the server's monotonic clock, the one of [CommandEvidence] and of recordings; null when missing. */
    val capturedMonotonicNs: Long?,
    val capturedAt: Instant?,
    /** How long after the command ended it was read, measured on the device; null without a command. */
    val afterCommandMs: Long?,
)

/** What a [ScreenNode]'s window is, as the server decides it for every client. */
enum class WindowKind {
    APPLICATION,
    INPUT_METHOD,
    SYSTEM,
    ACCESSIBILITY_OVERLAY,
    SPLIT_SCREEN_DIVIDER,
    MAGNIFICATION_OVERLAY,
    STATUS_BAR,
    NAVIGATION_BAR,
    UNKNOWN,
}

/** A boolean property of a [ScreenNode] that is true. */
enum class NodeState { ENABLED, CHECKED, CHECKABLE, CLICKABLE, FOCUSED, FOCUSABLE, LONG_CLICKABLE, SCROLLABLE, SELECTED, EDITABLE }

/** One visible node of an [EvidenceScreen], in pre-order. */
data class ScreenNode(
    val depth: Int,
    /** The package of the window the node is in. */
    val windowPackage: String,
    val className: String?,
    val resourceName: String?,
    val text: String?,
    val contentDescription: String?,
    val hint: String?,
    val bounds: Bounds,
    val states: Set<NodeState>,
    val password: Boolean,
    /** It accepts input of its own, decided from the node and never from its class. */
    val interactive: Boolean,
    /** Matched only this node on that screen; null when none did, or when masking changed it. */
    val selector: Selector?,
    /** [selector] ends in an index pick: right for that screen, fragile if it reorders. */
    val byIndex: Boolean,
    /** The field shows its hint ([text] then holds it), not a value. */
    val showingHint: Boolean,
    val contentInvalid: Boolean,
    /** The error the app set on the node (`TextView.setError`). */
    val error: String?,
    /** One-based window ordinal on that screen, not a window id. */
    val windowIndex: Int,
    val windowKind: WindowKind,
    val actions: List<StandardAction>,
    val customActions: List<String>,
    /** Part of a web page, as [ElementSnapshot.web]. */
    val web: Boolean = false,
)

/** The structured screen of a [ScreenEvidence]. Password fields and text named as sensitive are masked. */
data class EvidenceScreen(
    val nodes: List<ScreenNode>,
    val rotation: DisplayRotation,
    val displayWidth: Int,
    val displayHeight: Int,
    val densityDpi: Int,
    /** The device's font scale, dark mode and BCP 47 locales; an app may override them for itself. */
    val fontScale: Float = 0f,
    val nightMode: Boolean = false,
    val locales: String = "",
    /**
     * The toasts shown since the previous evidence, oldest first, at most 10; with
     * [EvidencePolicy.beforeInput] since the screen before the previous input. One may be gone
     * from the screen and the picture by now.
     */
    val toasts: List<Toast> = emptyList(),
)

/** The installed version of an app: `versionName` and `versionCode` of its manifest. */
data class AppVersion(
    val name: String,
    val code: Long,
)

/** What an input aimed at, in pixels of the default display, as the command found it. */
data class InputTarget(
    /** The visible bounds of the matched element; of the first matches when it was ambiguous. */
    val bounds: List<Bounds>,
    /** Where the finger went down; null when no touch was sent. */
    val touch: Point?,
) {
    data class Point(
        val x: Int,
        val y: Int,
    )
}

/**
 * What a capture is about and whether its parts were read, without the parts themselves: what a
 * [HistoryPayload.Evidence] holds. [TapClient.evidence] with its [evidenceId] reads them.
 */
open class EvidenceInfo internal constructor(
    private val evidence: io.github.noamcohen48.tap.api.v1.ScreenEvidence,
) {
    val evidenceId: String get() = evidence.evidenceId
    val serial: String get() = evidence.serial
    val attachedDeviceId: String get() = evidence.attachedDeviceId
    val generation: Long get() = evidence.sessionGeneration

    /**
     * The command, as [CommandEvidence.requestId] names it; null for a capture on request, a wait
     * the server ran itself and a command the driver never received.
     */
    val requestId: Long? get() = evidence.run { if (hasRequestId()) requestId else null }

    /** The [withStep] the command ran in. */
    val step: String? get() = evidence.run { if (hasStep()) step else null }
    val moment: EvidenceMoment =
        EvidenceMoment.entries.firstOrNull { "EVIDENCE_MOMENT_${it.name}" == evidence.moment.name } ?: EvidenceMoment.UNKNOWN
    val clockId: String get() = evidence.clockId

    /**
     * Commands other callers ran between the command and the capture. Not 0: the screen may no
     * longer be the one the command left.
     */
    val commandsBetween: Int get() = evidence.commandsBetween
    val screenPart: EvidencePart = evidence.screen.toModel()
    val imagePart: EvidencePart = evidence.image.toModel()

    /** In history: the call it belongs to, the `seq` of its event on the same connection; null for [EvidenceMoment.CLOSING]. */
    val callSeq: Long? get() = evidence.run { if (hasCallSeq()) callSeq else null }

    /** In history: what the call aimed at; null for keys and other input without an element. */
    val target: InputTarget? =
        if (!evidence.hasTarget()) {
            null
        } else {
            evidence.target.run {
                InputTarget(
                    boundsList.map { Bounds(it.left, it.top, it.right, it.bottom) },
                    if (hasTouchX()) InputTarget.Point(touchX, touchY) else null,
                )
            }
        }

    /** The picture's SHA-256 in hex: equal means the same picture. Kept after the picture itself expired. */
    val imageSha256: String? get() = evidence.imageSha256.ifEmpty { null }

    /** The app the active window belonged to; null when the structured screen was not read. */
    val packageName: String? get() = evidence.packageName.ifEmpty { null }

    /** With [EvidencePolicy.settle]: whether the screen's events paused before the read. */
    val settled: Boolean? get() = evidence.run { if (hasSettled()) settled else null }

    /** In history: the installed version of [packageName] at the time; null when it is not known. */
    val appVersion: AppVersion? = if (evidence.hasAppVersion()) evidence.appVersion.run { AppVersion(name, code) } else null

    override fun toString(): String {
        fun state(part: EvidencePart) = part.status.name + (part.reason?.let { " ($it)" } ?: "")
        return "${javaClass.simpleName}($evidenceId $moment on $serial: screen ${state(screenPart)}, image ${state(imagePart)})"
    }
}

/**
 * The screen captured around one command ([Device.evidence], [TapClient.evidence]).
 *
 * A part that could not be read is null, and [screenPart] / [imagePart] say why. As an [Artifact]
 * its [bytes] are the `tap.v1.GetEvidenceResponse` in proto3 JSON without the picture, which is
 * [image]. **The picture is not redacted.**
 */
class ScreenEvidence internal constructor(
    private val response: GetEvidenceResponse,
) : EvidenceInfo(response.evidence),
    Artifact {
    val screen: EvidenceScreen? = if (response.hasScreen()) response.screen.toModel() else null

    /** A JPEG at most 1280 pixels on its long edge, 640 around an input. */
    val image: Screenshot? =
        if (response.jpeg.isEmpty) {
            null
        } else {
            Screenshot(response.jpeg.toByteArray(), ImageFormat.JPEG, response.evidence.imageWidth, response.evidence.imageHeight)
        }

    /** The evidence without its picture, as `tap.v1.GetEvidenceResponse` in proto3 JSON. */
    val json: JsonObject by lazy { eventJson(response.toBuilder().clearJpeg().build()) }
    override val bytes: ByteArray get() = json.toString().encodeToByteArray()
    override val mediaType: String get() = "application/json"
    override val extension: String get() = "json"

    /** Writes `<prefix>.evidence.json` and, when there is a picture, `<prefix>.evidence.jpg` to [dir], and returns the paths. */
    fun saveTo(
        dir: Path,
        prefix: String = serial,
    ): List<Path> = listOfNotNull(this, image).map { it.save(dir.resolve("$prefix.evidence.${it.extension}")) }
}

/** The evidence id [failure] carries, else the one of its cause; a [TapException] saying why when there is none. */
internal fun evidenceIdOf(failure: Throwable): String {
    var missing: String? = null
    causes(failure).forEach { error ->
        val id =
            when (error) {
                is CommandException -> error.evidenceId
                is WaitTimeoutException -> error.evidenceId.also { missing = missing ?: error.evidenceMissing }
                else -> null
            }
        if (id != null) return id
    }
    throw TapException("${failure.javaClass.simpleName} has no evidence: ${missing ?: "none was captured for it"}", failure)
}

private fun causes(failure: Throwable): Sequence<Throwable> {
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    return generateSequence(failure) { it.cause }.takeWhile(seen::add)
}

internal fun EvidencePolicy.toProto(): EvidencePolicyProto =
    EvidencePolicyProto
        .newBuilder()
        .apply {
            this@toProto.onFailure?.let(::setOnFailure)
            this@toProto.image?.let(::setImage)
            this@toProto.beforeInput?.let(::setBeforeInput)
            this@toProto.afterInput?.let(::setAfterInput)
            this@toProto.afterWait?.let(::setAfterWait)
            this@toProto.settle?.let { setSettleMs(it.inWholeMilliseconds) }
            addAllPackages(this@toProto.packages)
            this@toProto.historyImage?.let(::setHistoryImage)
        }.build()

internal fun EvidencePolicyProto.toModel(): EvidencePolicy =
    EvidencePolicy(
        if (hasOnFailure()) onFailure else null,
        if (hasImage()) image else null,
        if (hasBeforeInput()) beforeInput else null,
        if (hasAfterInput()) afterInput else null,
        if (hasAfterWait()) afterWait else null,
        if (hasSettleMs()) settleMs.milliseconds else null,
        packagesList.toList(),
        if (hasHistoryImage()) historyImage else null,
    )

internal fun GetEvidenceResponse.toModel(): ScreenEvidence = ScreenEvidence(this)

private fun EvidencePartProto.toModel(): EvidencePart {
    // A status this client does not know is not a capture it can show.
    val state = EvidenceStatus.entries.firstOrNull { "EVIDENCE_STATUS_${it.name}" == status.name } ?: EvidenceStatus.MISSING
    val captured = state == EvidenceStatus.CAPTURED
    return EvidencePart(
        state,
        if (state == EvidenceStatus.MISSING) {
            EvidenceMissingReason.entries.firstOrNull { "EVIDENCE_MISSING_REASON_${it.name}" == reason.name } ?: EvidenceMissingReason.UNKNOWN
        } else {
            null
        },
        detail,
        if (captured) capturedMonotonicNs else null,
        if (captured) Instant.ofEpochMilli(capturedAtEpochMs) else null,
        if (hasAfterCommandMs()) afterCommandMs else null,
    )
}

private fun io.github.noamcohen48.tap.api.v1.EvidenceScreen.toModel(): EvidenceScreen =
    EvidenceScreen(
        nodesList.map { it.toModel() },
        DisplayRotation.entries.getOrElse(rotation) { DisplayRotation.NATURAL },
        displayWidth,
        displayHeight,
        densityDpi,
        fontScale,
        nightMode,
        locales,
        toastsList.map { it.toast.toModel() },
    )

private fun ScreenNodeProto.toModel(): ScreenNode =
    ScreenNode(
        depth = depth,
        windowPackage = windowPackage,
        className = if (hasClassName()) className else null,
        resourceName = if (hasResourceName()) resourceName else null,
        text = if (hasText()) text else null,
        contentDescription = if (hasContentDescription()) contentDescription else null,
        hint = if (hasHint()) hint else null,
        bounds = Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
        // A flag or action this client does not know yet is left out rather than guessed.
        states = flagsList.mapNotNullTo(linkedSetOf()) { flag: NodeFlag -> NodeState.entries.find { "FLAG_${it.name}" == flag.name } },
        password = password,
        interactive = interactive,
        selector = if (hasSelector()) Selector(selector) else null,
        byIndex = byIndex,
        showingHint = showingHint,
        contentInvalid = contentInvalid,
        error = if (hasError()) error else null,
        windowIndex = windowIndex,
        windowKind = WindowKind.entries.firstOrNull { "WINDOW_KIND_${it.name}" == windowKind.name } ?: WindowKind.UNKNOWN,
        actions = actionsList.mapNotNull { action -> StandardAction.entries.find { "A11Y_${it.name}" == action.name } },
        customActions = customActionsList,
        web = web,
    )
