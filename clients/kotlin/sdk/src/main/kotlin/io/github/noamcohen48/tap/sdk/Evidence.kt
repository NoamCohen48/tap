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
import io.github.noamcohen48.tap.api.v1.EvidencePart as EvidencePartProto
import io.github.noamcohen48.tap.api.v1.EvidencePolicy as EvidencePolicyProto
import io.github.noamcohen48.tap.api.v1.ScreenNode as ScreenNodeProto

/**
 * What the server captures when a command fails. Null leaves a field to the surrounding
 * [withEvidencePolicy], then to [DeviceOptions.evidence], then to the server, whose default is
 * on for both.
 */
data class EvidencePolicy(
    /** Read the structured screen right after a failure. The failure is returned at once; the next command waits for the read. */
    val onFailure: Boolean? = null,
    /** Take a picture too. Pictures are not redacted. */
    val image: Boolean? = null,
) {
    internal fun over(outer: EvidencePolicy?) = EvidencePolicy(onFailure ?: outer?.onFailure, image ?: outer?.image)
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
 * A block inside a block overrides only the fields it names.
 */
suspend fun <T> withEvidencePolicy(
    onFailure: Boolean? = null,
    image: Boolean? = null,
    block: suspend CoroutineScope.() -> T,
): T {
    val outer = currentCoroutineContext()[EvidenceScope]?.policy
    return withContext(EvidenceScope(EvidencePolicy(onFailure, image).over(outer)), block)
}

/** When evidence was captured. */
enum class EvidenceMoment {
    /** Right after a command failed. */
    AFTER_FAILURE,

    /** When [Device.captureEvidence] asked. */
    ON_REQUEST,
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
)

/** The structured screen of a [ScreenEvidence]. Password fields and text named as sensitive are masked. */
data class EvidenceScreen(
    val nodes: List<ScreenNode>,
    val rotation: DisplayRotation,
    val displayWidth: Int,
    val displayHeight: Int,
    val densityDpi: Int,
)

/**
 * The screen captured around one command ([Device.evidence], [TapClient.evidence]).
 *
 * A part that could not be read is null, and [screenPart] / [imagePart] say why. As an [Artifact]
 * its [bytes] are the `tap.v1.GetEvidenceResponse` in proto3 JSON without the picture, which is
 * [image]. **The picture is not redacted.**
 */
class ScreenEvidence internal constructor(
    private val response: GetEvidenceResponse,
) : Artifact {
    val evidenceId: String get() = response.evidence.evidenceId
    val serial: String get() = response.evidence.serial
    val attachedDeviceId: String get() = response.evidence.attachedDeviceId
    val generation: Long get() = response.evidence.sessionGeneration

    /**
     * The command, as [CommandEvidence.requestId] names it; null for a capture on request, a wait
     * the server ran itself and a command the driver never received.
     */
    val requestId: Long? get() = response.evidence.run { if (hasRequestId()) requestId else null }

    /** The [withStep] the command ran in. */
    val step: String? get() = response.evidence.run { if (hasStep()) step else null }
    val moment: EvidenceMoment =
        EvidenceMoment.entries.firstOrNull { "EVIDENCE_MOMENT_${it.name}" == response.evidence.moment.name } ?: EvidenceMoment.UNKNOWN
    val clockId: String get() = response.evidence.clockId

    /**
     * Commands other callers ran between the command and the capture. Not 0: the screen may no
     * longer be the one the command left.
     */
    val commandsBetween: Int get() = response.evidence.commandsBetween
    val screenPart: EvidencePart = response.evidence.screen.toModel()
    val imagePart: EvidencePart = response.evidence.image.toModel()
    val screen: EvidenceScreen? = if (response.hasScreen()) response.screen.toModel() else null

    /** A JPEG at most 1280 pixels on its long edge. */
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

    override fun toString(): String {
        fun state(part: EvidencePart) = part.status.name + (part.reason?.let { " ($it)" } ?: "")
        return "ScreenEvidence($evidenceId on $serial: screen ${state(screenPart)}, image ${state(imagePart)})"
    }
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
        }.build()

internal fun EvidencePolicyProto.toModel(): EvidencePolicy =
    EvidencePolicy(if (hasOnFailure()) onFailure else null, if (hasImage()) image else null)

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
    )
