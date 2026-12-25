package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppCall
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.CommandEvidence
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.ScreenNode
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.api.v1.WindowKind
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors

internal const val APP = "com.example.shop"

internal fun bounds(
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
): Bounds =
    Bounds
        .newBuilder()
        .setLeft(left)
        .setTop(top)
        .setRight(right)
        .setBottom(bottom)
        .build()

internal val FULL = bounds(0, 0, 1000, 2000)
internal val DIALOG = bounds(100, 700, 900, 1300)

/** Builds the nodes of one screen; children are added inside [node]'s block. */
internal class ScreenBuilder {
    val nodes = mutableListOf<ScreenNode>()
    private var window = 0
    private var depth = 0

    fun window(
        bounds: Bounds = FULL,
        packageName: String = APP,
        kind: WindowKind = WindowKind.WINDOW_KIND_APPLICATION,
        full: Bounds? = null,
        content: ScreenBuilder.() -> Unit = {},
    ) {
        window++
        depth = 0
        this.kind = kind
        this.packageName = packageName
        val root = nodes.size
        node("FrameLayout", bounds = bounds, content = content)
        if (full != null) nodes[root] = nodes[root].toBuilder().setFullBounds(full).build()
    }

    private var kind = WindowKind.WINDOW_KIND_APPLICATION
    private var packageName = APP

    fun node(
        type: String,
        id: String = "",
        text: String = "",
        description: String = "",
        bounds: Bounds = bounds(0, 0, 10, 10 * nodes.size + 10),
        click: Boolean = false,
        flags: List<NodeFlag> = emptyList(),
        error: String = "",
        hint: String = "",
        password: Boolean = false,
        content: ScreenBuilder.() -> Unit = {},
    ) {
        nodes +=
            ScreenNode
                .newBuilder()
                .setWindowIndex(window)
                .setWindowKind(kind)
                .setWindowPackage(packageName)
                .setDepth(depth)
                .setClassName("android.widget.$type")
                .setResourceName(if (id.isEmpty() || ':' in id) id else "$packageName:id/$id")
                .setText(text)
                .setContentDescription(description)
                .setBounds(bounds)
                .setInteractive(click)
                .setError(error)
                .setHint(hint)
                .setPassword(password)
                .setShowingHint(hint.isNotEmpty() && text.isEmpty())
                .addAllFlags(flags)
                .apply {
                    if (click) addFlags(NodeFlag.FLAG_CLICKABLE)
                    if (type == "EditText") addFlags(NodeFlag.FLAG_EDITABLE).addFlags(NodeFlag.FLAG_LONG_CLICKABLE)
                }.build()
        depth++
        content()
        depth--
    }
}

private var screens = 0

internal fun screen(
    target: Bounds? = null,
    toasts: List<ToastEvent> = emptyList(),
    content: ScreenBuilder.() -> Unit,
): StepScreen = StepScreen("e${++screens}", ScreenBuilder().apply(content).nodes, 1000, 2000, hasPicture = true, target = target, toasts = toasts)

/** The [sequence]th toast of the device, [atSeconds] after it started. */
internal fun toast(
    text: String,
    sequence: Long,
    atSeconds: Int = 10 * sequence.toInt(),
    packageName: String = APP,
): ToastEvent =
    ToastEvent
        .newBuilder()
        .setSequence(sequence)
        .setAtEpochMs(atSeconds * 1000L)
        .setToast(Toast.newBuilder().setText(text).setPackageName(packageName))
        .build()

/** A whole screen with [title] and nine named elements that no other title has. */
internal fun page(
    title: String,
    target: Bounds? = null,
    toasts: List<ToastEvent> = emptyList(),
    extra: ScreenBuilder.() -> Unit = {},
): StepScreen =
    screen(target, toasts) {
        window {
            node("TextView", "title", text = title)
            repeat(9) { node("View", "${title.lowercase()}_$it") }
            extra()
        }
    }

internal fun dialog(
    message: String,
    vararg buttons: String,
): StepScreen =
    screen {
        window(DIALOG) {
            node("TextView", "message", text = message)
            buttons.forEachIndexed { index, label -> node("Button", "button$index", text = label, click = true) }
        }
    }

internal fun tap(
    seq: Long,
    outcome: InputOutcome = InputOutcome.INPUT_OUTCOME_COMPLETED,
): LoggedEvent =
    LoggedEvent
        .newBuilder()
        .setSeq(seq)
        .setCommand(Commands.tap(Selectors.resource("$APP:id/any")))
        .setEvidence(CommandEvidence.newBuilder().setInputOutcome(outcome))
        .build()

internal fun type(seq: Long): LoggedEvent = tap(seq).toBuilder().setCommand(Commands.setText(Selectors.resource("$APP:id/any"), "hunter2")).build()

internal fun app(
    seq: Long,
    operation: String,
    packageName: String = APP,
    vararg locales: String,
): LoggedEvent =
    LoggedEvent
        .newBuilder()
        .setSeq(seq)
        .setApp(AppCall.newBuilder().setOperation(operation).setPackageName(packageName).addAllLocales(locales.toList()))
        .build()
