package io.github.noamcohen48.tap.protocol

import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.DisplayRotation
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ElementSnapshotList
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.InputTarget
import io.github.noamcohen48.tap.api.v1.LocationAccuracy
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.PermissionChoice
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.StabilitySignal
import io.github.noamcohen48.tap.api.v1.StandardAction
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.ToastEvent
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.Authentication
import io.github.noamcohen48.tap.wire.v1.AuthenticationResult
import io.github.noamcohen48.tap.wire.v1.BlobEnd
import io.github.noamcohen48.tap.wire.v1.BlobStart
import io.github.noamcohen48.tap.wire.v1.Challenge
import io.github.noamcohen48.tap.wire.v1.Hello
import io.github.noamcohen48.tap.wire.v1.Negotiation
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Response
import io.github.noamcohen48.tap.wire.v1.SyncState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Golden wire fixtures under `src/test/resources/golden`: the exact protobuf bytes of
 * representative handshake, request, response and blob payloads, as lowercase hex. A fixture
 * whose bytes change, or that stops decoding to the same message, means the TAP1 payload
 * encoding changed; regenerate with `-Dtap.golden.update=true` only alongside the matching
 * `.docs/protocol-contract.md` edit.
 */
class GoldenWireTest {
    private val update = System.getProperty("tap.golden.update") == "true"
    private val goldenDir = Path.of(System.getProperty("tap.golden.dir") ?: "src/test/resources/golden")

    private val nonceA = ByteString.copyFrom(ByteArray(NONCE_BYTES) { it.toByte() })
    private val nonceB = ByteString.copyFrom(ByteArray(NONCE_BYTES) { (0xFF - it).toByte() })
    private val system = "com.google.android.permissioncontroller"

    private val negotiation =
        Negotiation
            .newBuilder()
            .addAllEnabledCapabilities(listOf("artifact.screenshot.v1", "synchronization.v1"))
            .setSelectedVersion(protocolVersion(3, 0))
            .build()

    private fun envelope(request: Request): Request = request.withEnvelope("7f7c6f5e-session", 3, 5_000)

    private val fixtures: Map<String, Pair<MessageLite, (ByteArray) -> MessageLite>> =
        linkedMapOf(
            "park-runtime" to (
                io.github.noamcohen48.tap.wire.v1.ParkRuntime
                    .newBuilder()
                    .setNextSessionId("next")
                    .setNextGeneration(4)
                    .setNextSecret(nonceA)
                    .setIdleTimeoutMs(60_000)
                    .build()
                    to io.github.noamcohen48.tap.wire.v1.ParkRuntime::parseFrom
            ),
            "runtime-parked" to (
                io.github.noamcohen48.tap.wire.v1.RuntimeParked
                    .newBuilder()
                    .setNextSessionId("next")
                    .setNextGeneration(4)
                    .build() to io.github.noamcohen48.tap.wire.v1.RuntimeParked::parseFrom
            ),
            "device-event-filter" to (
                io.github.noamcohen48.tap.wire.v1.DeviceEventFilter
                    .newBuilder()
                    .addTypes(io.github.noamcohen48.tap.api.v1.DeviceEventType.DEVICE_EVENT_TOAST)
                    .addTypes(io.github.noamcohen48.tap.api.v1.DeviceEventType.DEVICE_EVENT_WINDOW_CHANGED)
                    .build() to io.github.noamcohen48.tap.wire.v1.DeviceEventFilter::parseFrom
            ),
            "device-event-batch" to (
                io.github.noamcohen48.tap.api.v1.DeviceEventBatch
                    .newBuilder()
                    .addEvents(
                        io.github.noamcohen48.tap.api.v1.DeviceEvent
                            .newBuilder()
                            .setSequence(7)
                            .setUptimeMs(123_456)
                            .setPackageName("io.github.noamcohen48.tap.fixture")
                            .setToastShown(io.github.noamcohen48.tap.api.v1.ToastShown.newBuilder().setText("Saved")),
                    ).addEvents(
                        io.github.noamcohen48.tap.api.v1.DeviceEvent
                            .newBuilder()
                            .setSequence(8)
                            .setUptimeMs(123_460)
                            .setPackageName("io.github.noamcohen48.tap.fixture")
                            .setTextChanged(
                                io.github.noamcohen48.tap.api.v1.TextChanged
                                    .newBuilder()
                                    .setClassName("android.widget.EditText")
                                    .setText("ab")
                                    .setBeforeText("a")
                                    .setFromIndex(1)
                                    .setAddedCount(1)
                                    .setRemovedCount(0)
                                    .setWindowId(12),
                            ),
                    ).addEvents(
                        io.github.noamcohen48.tap.api.v1.DeviceEvent
                            .newBuilder()
                            .setSequence(9)
                            .setWindowChanged(
                                io.github.noamcohen48.tap.api.v1.WindowChanged
                                    .newBuilder()
                                    .setClassName("android.app.Dialog")
                                    .setWindowId(-1)
                                    .addChanges(io.github.noamcohen48.tap.api.v1.WindowChange.WINDOW_CHANGE_ADDED)
                                    .addChanges(io.github.noamcohen48.tap.api.v1.WindowChange.WINDOW_CHANGE_FOCUSED),
                            ),
                    ).setDropped(2)
                    .build() to io.github.noamcohen48.tap.api.v1.DeviceEventBatch::parseFrom
            ),
            "hello" to (
                Hello
                    .newBuilder()
                    .setHostBuildId("1.0.0")
                    .setHostNonce(nonceA)
                    .setSessionGeneration(3)
                    .setSessionId("7f7c6f5e-session")
                    .addSupportedVersions(protocolVersion(3, 0))
                    .build() to Hello::parseFrom
            ),
            "challenge" to (
                Challenge
                    .newBuilder()
                    .setAndroidApiLevel(34)
                    .addAllCapabilities(listOf("artifact.screenshot.v1", "synchronization.v1"))
                    .setDriverApkBuildId("1.0.0")
                    .setDriverInstanceId("driver-instance")
                    .setHostNonce(nonceA)
                    .setDriverNonce(nonceB)
                    .setDriverTestApkBuildId("1.0.0")
                    .setSessionGeneration(3)
                    .setSessionId("7f7c6f5e-session")
                    .addAllSupportedOperations(listOf("exists", "health", "tap"))
                    .addSupportedVersions(protocolVersion(3, 0))
                    .setUiAutomatorBuildId("2.4.0")
                    .build() to Challenge::parseFrom
            ),
            "negotiation" to (negotiation to Negotiation::parseFrom),
            "authentication" to (
                Authentication
                    .newBuilder()
                    .setNegotiation(negotiation.toByteString())
                    .setTranscriptHmac(nonceB)
                    .build() to Authentication::parseFrom
            ),
            "authentication-result-ok" to (
                AuthenticationResult
                    .newBuilder()
                    .setOk(true)
                    .addAllEnabledCapabilities(negotiation.enabledCapabilitiesList)
                    .setSelectedVersion(negotiation.selectedVersion)
                    .setTranscriptHmac(nonceA)
                    .build() to AuthenticationResult::parseFrom
            ),
            "authentication-result-rejected" to (
                AuthenticationResult
                    .newBuilder()
                    .setOk(false)
                    .setError(ErrorCode.ERR_UNAUTHENTICATED.label)
                    .build() to
                    AuthenticationResult::parseFrom
            ),
            "request-health" to (envelope(Requests.health()) to Request::parseFrom),
            "request-screenshot" to (envelope(Requests.screenshot()) to Request::parseFrom),
            "request-capture-evidence" to (envelope(Requests.captureEvidence(31, 2_000, image = true)) to Request::parseFrom),
            "request-capture-evidence-settled" to (
                envelope(
                    Requests.captureEvidence(31, 2_000, image = true, maxImageEdge = 640, settleMs = 1_500, imageLast = true, packages = setOf("com.shop"), keepToasts = true),
                ) to Request::parseFrom
            ),
            "response-captured-evidence-settled" to (
                Responses.done().stamped(33, 140, 0).toBuilder()
                    .setEvidence(
                        CapturedEvidence
                            .newBuilder()
                            .setSettled(false)
                            .setFontScale(1.3f)
                            .setNightMode(true)
                            .setLocales("fr-FR,en")
                            .addToasts(ToastEvent.newBuilder().setSequence(3).setAtEpochMs(1_700_000_000_000).setToast(Toast.newBuilder().setText("Card archived").setPackageName(AUT))),
                    ).build() to Response::parseFrom
            ),
            "response-tap-input-target" to (
                Responses.done().stamped(34, 140, 0).let { response ->
                    response.toBuilder().setResult(
                        response.result.toBuilder().setInputTarget(
                            InputTarget
                                .newBuilder()
                                .addBounds(Bounds.newBuilder().setLeft(10).setTop(20).setRight(110).setBottom(60))
                                .setTouchX(60)
                                .setTouchY(40),
                        ),
                    ).build()
                } to Response::parseFrom
            ),
            "response-captured-evidence" to (
                Responses.done().stamped(32, 140, 0).toBuilder()
                    .setEvidence(
                        CapturedEvidence
                            .newBuilder()
                            .setScreen(CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED).setAgeMs(3).setAfterCommandMs(130))
                            .setImage(
                                CapturedPart
                                    .newBuilder()
                                    .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
                                    .setReason(EvidenceMissingReason.EVIDENCE_MISSING_REASON_SECURE_WINDOW)
                                    .setDetail("FLAG_SECURE: $AUT/.LoginActivity"),
                            ).setHierarchyXml("<hierarchy/>")
                            .setCommandsBetween(1),
                    ).build() to Response::parseFrom
            ),
            "request-sync-poll" to (
                envelope(
                    Requests.syncPoll(4242, "1234567", "5b4c2f4e-0a8d-4d2a-9d63-7a0c9f5f6f01", "session-identity", AUT, "$AUT.tap-sync"),
                ) to
                    Request::parseFrom
            ),
            "request-tap-resource" to (envelope(Requests.of(Commands.tap(Selectors.of(Nodes.resource("login"))))) to Request::parseFrom),
            "request-press-key" to (envelope(Requests.of(Commands.pressKey(KEYCODE_BACK))) to Request::parseFrom),
            "request-open-system-panel" to (
                envelope(Requests.of(Commands.openSystemPanel(SystemPanel.SYSTEM_PANEL_QUICK_SETTINGS))) to Request::parseFrom
            ),
            "request-set-display-rotation" to (
                envelope(Requests.of(Commands.setDisplayRotation(DisplayRotation.DISPLAY_ROTATION_UPSIDE_DOWN))) to Request::parseFrom
            ),
            "request-drag" to (
                envelope(Requests.of(Commands.drag(Selectors.text("Card 1"), Selectors.of(Nodes.resource("done_column"))))) to
                    Request::parseFrom
            ),
            "request-pinch" to (
                envelope(Requests.of(Commands.pinch(Selectors.resource("map"), PinchDirection.PINCH_CLOSE, percent = 40))) to
                    Request::parseFrom
            ),
            "request-choose-permission" to (
                envelope(Requests.of(Commands.choosePermission(PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY))) to Request::parseFrom
            ),
            "request-choose-permission-accuracy" to (
                envelope(
                    Requests.of(
                        Commands.choosePermission(PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY, LocationAccuracy.LOCATION_APPROXIMATE),
                    ),
                ) to Request::parseFrom
            ),
            "request-perform-accessibility-action" to (
                envelope(Requests.of(Commands.performAccessibilityAction(Selectors.resource("details"), StandardAction.A11Y_EXPAND))) to
                    Request::parseFrom
            ),
            "request-perform-custom-action" to (
                envelope(Requests.of(Commands.performCustomAction(Selectors.resource("card"), "Archive"))) to Request::parseFrom
            ),
            "request-set-location" to (
                envelope(Requests.of(Commands.setLocation(48.8584, 2.2945, accuracyM = 3.5f, altitudeM = 35.0))) to Request::parseFrom
            ),
            "request-set-progress" to
                (envelope(Requests.of(Commands.setProgress(Selectors.resource("volume"), 42.5f))) to Request::parseFrom),
            "request-read-toast-history" to (
                envelope(Requests.of(Commands.readToastHistory(12, "toast-stream"))) to Request::parseFrom
            ),
            "request-await-toast" to (
                envelope(Requests.of(Commands.awaitToast("Saved", MatchMode.MATCH_STARTS_WITH, packageName = AUT))) to Request::parseFrom
            ),
            "request-await-notification" to (
                envelope(
                    Requests.of(
                        Commands.awaitNotification(Commands.notificationMatch(AUT, "New message", "from Ada", MatchMode.MATCH_CONTAINS)),
                    ),
                ) to
                    Request::parseFrom
            ),
            "request-open-notification-action" to (
                envelope(
                    Requests.of(Commands.openNotification(Commands.notificationMatch(AUT, title = "New message"), action = "Reply")),
                ) to
                    Request::parseFrom
            ),
            "request-dismiss-notification" to (
                envelope(Requests.of(Commands.dismissNotification(Commands.notificationMatch(text = "Syncing")))) to Request::parseFrom
            ),
            "request-set-clipboard" to (envelope(Requests.of(Commands.setClipboard("copied 42"))) to Request::parseFrom),
            "request-type-text" to (envelope(Requests.of(Commands.typeText("keys 42"))) to Request::parseFrom),
            "request-set-text" to (
                envelope(Requests.of(Commands.setText(Selectors.androidResource(AUT, "email"), "user@example.com"))) to Request::parseFrom
            ),
            "request-wait-screen-stable" to (
                envelope(Requests.of(Commands.waitScreenStable(AUT, stableForMs = 750, signal = StabilitySignal.STABILITY_PIXELS))) to
                    Request::parseFrom
            ),
            "request-swipe-default-distance" to (
                envelope(Requests.of(Commands.swipe(Selectors.resource("pager"), Direction.DIR_LEFT))) to Request::parseFrom
            ),
            "request-scroll" to (
                envelope(
                    Requests.of(
                        Commands
                            .scroll(
                                Selectors.androidResource(AUT, "list"),
                                Direction.DIR_UP,
                                distancePercent = 50,
                            ).toBuilder()
                            .setTimeoutMs(9_000)
                            .build(),
                    ),
                ) to Request::parseFrom
            ),
            "request-selector-relational" to (
                envelope(
                    Requests.of(
                        Commands.tap(
                            Selectors
                                .of(
                                    Nodes.className("android.widget.Button") and
                                        Nodes.flag(NodeFlag.FLAG_CLICKABLE) and
                                        Nodes.ancestor(Nodes.androidResource(AUT, "row")) and
                                        Nodes.child(Nodes.text("Row \\d+", MatchMode.MATCH_REGEX)),
                                ).pickAt(1),
                        ),
                    ),
                ) to Request::parseFrom
            ),
            "request-selector-any-of-system-first" to (
                envelope(
                    Requests.of(
                        Commands.exists(
                            Selectors
                                .of(
                                    (Nodes.text("Allow") or Nodes.text("While using the app", MatchMode.MATCH_CONTAINS)) and
                                        Nodes.flag(NodeFlag.FLAG_ENABLED) and
                                        Nodes.packageName(system),
                                ).pickFirst(),
                        ),
                    ),
                ) to Request::parseFrom
            ),
            "request-selector-ignore-case" to (
                envelope(
                    Requests.of(
                        Commands.tap(
                            Selectors.of(
                                Nodes.text("Sign in", ignoreCase = true) and
                                    Nodes.contentDescription("log", MatchMode.MATCH_STARTS_WITH, ignoreCase = true),
                            ),
                        ),
                    ),
                ) to Request::parseFrom
            ),
            "request-await-toast-ignore-case" to (
                envelope(Requests.of(Commands.awaitToast("saved", MatchMode.MATCH_CONTAINS, ignoreCase = true))) to Request::parseFrom
            ),
            "request-await-notification-ignore-case" to (
                envelope(Requests.of(Commands.awaitNotification(Commands.notificationMatch(title = "new message", ignoreCase = true)))) to
                    Request::parseFrom
            ),
            "request-snapshots" to (
                envelope(Requests.of(Commands.snapshots(Selectors.androidResource(AUT, "title")))) to Request::parseFrom
            ),
            "response-snapshots-empty" to (
                result { setSnapshots(ElementSnapshotList.getDefaultInstance()) } to Response::parseFrom
            ),
            "response-snapshots" to (
                result {
                    setSnapshots(
                        ElementSnapshotList.newBuilder()
                            .addElements(ElementSnapshot.newBuilder().setText("Email").setCheckable(true).setChecked(true).setEnabled(true))
                            .addElements(ElementSnapshot.newBuilder().setText("SMS").setCheckable(true).setEnabled(true))
                            .addElements(ElementSnapshot.newBuilder().setText(""))
                            .addElements(ElementSnapshot.getDefaultInstance()),
                    )
                } to Response::parseFrom
            ),
            "response-done" to (Responses.done().stamped(31, 12, 3) to Response::parseFrom),
            "response-bool" to (result { setBool(true) } to Response::parseFrom),
            "response-count" to (result { setCount(MAX_MATCH_COUNT) } to Response::parseFrom),
            "response-text" to (result { setText("<hierarchy rotation=\"0\"/>") } to Response::parseFrom),
            "response-snapshot" to (
                result {
                    setSnapshot(
                        ElementSnapshot
                            .newBuilder()
                            .setClassName("android.widget.Button")
                            .setPackageName(AUT)
                            .setResourceName("$AUT:id/login")
                            .setText("Sign in")
                            .setBounds(
                                Bounds
                                    .newBuilder()
                                    .setLeft(10)
                                    .setTop(20)
                                    .setRight(300)
                                    .setBottom(120),
                            ).setClickable(true)
                            .setEnabled(true)
                            .setFocusable(true),
                    )
                } to Response::parseFrom
            ),
            "response-snapshot-showing-hint" to (
                result {
                    setSnapshot(
                        ElementSnapshot
                            .newBuilder()
                            .setClassName("android.widget.EditText")
                            .setText("Email")
                            .setHint("Email")
                            .setShowingHint(true),
                    )
                } to Response::parseFrom
            ),
            "response-device-info" to (
                result {
                    setDeviceInfo(
                        DeviceInfo
                            .newBuilder()
                            .setApiLevel(34)
                            .setManufacturer("Google")
                            .setModel("sdk_gphone64_x86_64")
                            .setProduct("sdk_gphone64_x86_64")
                            .setDisplayWidth(1080)
                            .setDisplayHeight(2400)
                            .setCurrentPackage(AUT),
                    )
                } to Response::parseFrom
            ),
            "response-device-info-screen" to (
                result {
                    setDeviceInfo(
                        DeviceInfo
                            .newBuilder()
                            .setApiLevel(29)
                            .setDisplayWidth(1480)
                            .setDisplayHeight(720)
                            .setDisplayRotation(1)
                            .setScreenOn(true)
                            .setKeyguardLocked(true)
                            .setKeyguardSecure(false)
                            .setKeyboardShown(true)
                            .setAutoRotate(true)
                            .setAnimationsEnabled(true)
                            .setDarkMode(true)
                            .setFontScale(1.1f)
                            .setDensityDpi(280),
                    )
                } to Response::parseFrom
            ),
            "response-toast" to (
                result { setToast(Toast.newBuilder().setText("Saved").setPackageName(AUT)) } to Response::parseFrom
            ),
            "response-notifications" to (
                result {
                    setNotifications(
                        NotificationList
                            .newBuilder()
                            .addNotifications(
                                DeviceNotification
                                    .newBuilder()
                                    .setPackageName(AUT)
                                    .setTitle("New message")
                                    .setText("from Ada")
                                    .addActions("Reply")
                                    .addActions("Mark as read")
                                    .setClearable(true)
                                    .setPostedAtMs(1_790_000_000_000),
                            ).addNotifications(DeviceNotification.newBuilder().setPackageName("android").setPostedAtMs(1_789_999_999_000)),
                    )
                } to Response::parseFrom
            ),
            "response-permission-prompt" to (
                result {
                    setPermissionPrompt(
                        PermissionPrompt
                            .newBuilder()
                            .setPackageName("com.google.android.permissioncontroller")
                            .addChoices(PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY)
                            .addChoices(PermissionChoice.PERMISSION_ALLOW_ONE_TIME)
                            .addChoices(PermissionChoice.PERMISSION_DENY),
                    )
                } to Response::parseFrom
            ),
            "response-error-ambiguous" to (Responses.failure(ErrorCode.ERR_AMBIGUOUS).stamped(4, 12, 3) to Response::parseFrom),
            "response-error-indeterminate" to (
                Responses
                    .failure(
                        ErrorCode.ERR_INDETERMINATE,
                        detail = "WAIT_TIMEOUT", // the original code, as the pipeline rewrites it after the gate
                        message = "WAIT_TIMEOUT after the mutation started",
                    ).stamped(5_000, 12, 3) to Response::parseFrom
            ),
            "response-artifact" to (
                Response
                    .newBuilder(Responses.done().stamped(250, 12, 3))
                    .setArtifact(
                        ArtifactInfo
                            .newBuilder()
                            .setBlobId("00112233-4455-6677-8899-aabbccddeeff")
                            .setMediaType("image/png")
                            .setByteCount(123_456)
                            .setSha256("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                            .setWidth(1080)
                            .setHeight(2400),
                    ).build() to Response::parseFrom
            ),
            "response-sync" to (
                Response
                    .newBuilder(Responses.done().stamped(8, 12, 3))
                    .setSync(
                        SyncState
                            .newBuilder()
                            .setInitialized(true)
                            .setProcessId(4242)
                            .setProcessStartUuid("5b4c2f4e-0a8d-4d2a-9d63-7a0c9f5f6f01")
                            .setSessionIdentity("session-identity")
                            .setGeneration(2)
                            .setBusyCount(1)
                            .setLastTransitionElapsedMs(987_654),
                    ).build() to Response::parseFrom
            ),
            "blob-start" to (
                BlobStart
                    .newBuilder()
                    .setBlobId("00112233-4455-6677-8899-aabbccddeeff")
                    .setMediaType("image/png")
                    .setTotalLength(123_456)
                    .setSha256("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                    .build() to BlobStart::parseFrom
            ),
            "blob-end" to (
                BlobEnd
                    .newBuilder()
                    .setBlobId("00112233-4455-6677-8899-aabbccddeeff")
                    .setByteCount(123_456)
                    .setSha256("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                    .build() to BlobEnd::parseFrom
            ),
        )

    @Test
    fun payloadsEncodeToTheirGoldenBytes() {
        if (update) Files.createDirectories(goldenDir)
        val mismatches =
            fixtures.mapNotNull { (name, fixture) ->
                val (message, parse) = fixture
                val file = goldenDir.resolve("$name.hex")
                val actual = message.toByteArray().toHex()
                if (update) {
                    Files.writeString(file, actual + "\n")
                    return@mapNotNull null
                }
                if (!Files.exists(file)) return@mapNotNull "$name: missing fixture $file"
                val golden = Files.readString(file).trim()
                when {
                    golden != actual -> "$name: encoding changed\n  golden $golden\n  actual $actual"
                    parse(golden.fromHex()) != message -> "$name: golden bytes decode to a different message"
                    else -> null
                }
            }
        if (mismatches.isNotEmpty()) fail(mismatches.joinToString("\n"))
    }

    @Test
    fun everyFixtureFileHasAMessage() {
        if (update || !Files.isDirectory(goldenDir)) return
        val files = Files.list(goldenDir).use { stream -> stream.map { it.fileName.toString().removeSuffix(".hex") }.toList().toSet() }
        assertEquals(fixtures.keys, files, "stale or missing golden fixtures")
    }

    @Test
    fun decodingKeepsFieldsThisBuildDoesNotKnow() {
        // A newer peer's extra field (number 99, varint 1) survives a parse/re-encode round trip.
        val base = Responses.done().stamped(1, 2, 3).toByteArray()
        val extended = base + byteArrayOf(0x98.toByte(), 0x06, 0x01)
        val parsed = Response.parseFrom(extended)
        assertTrue(parsed.ok)
        assertEquals(extended.toHex(), parsed.toByteArray().toHex())
    }

    private fun result(outcome: CommandResult.Builder.() -> CommandResult.Builder): Response =
        Response
            .newBuilder()
            .setResult(CommandResult.newBuilder().outcome())
            .build()
            .stamped(17, 12, 3)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
