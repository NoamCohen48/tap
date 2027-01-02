package io.github.noamcohen48.tap.companion.control

import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DismissNotification
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.GetClipboard
import io.github.noamcohen48.tap.api.v1.HideKeyboard
import io.github.noamcohen48.tap.api.v1.ListNotifications
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.ReadToastHistory
import io.github.noamcohen48.tap.api.v1.SetClipboard
import io.github.noamcohen48.tap.api.v1.SetDisplayRotation
import io.github.noamcohen48.tap.api.v1.SetLocation
import io.github.noamcohen48.tap.api.v1.SetOrientation
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.ToastHistory
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import io.github.noamcohen48.tap.driver.CommandTurn
import io.github.noamcohen48.tap.driver.ScreenEngine
import io.github.noamcohen48.tap.driver.ScreenHandlers
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CaptureScreenshot
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.SyncBootstrap
import io.github.noamcohen48.tap.wire.v1.SyncPoll
import io.github.noamcohen48.tap.wire.v1.SyncState

/** What reading and touching the screen does not cover is for tests, and mostly needs rights an app can't have. */
internal class ServiceHandlers(engine: ScreenEngine, turn: CommandTurn) : ScreenHandlers(engine, turn) {
    override fun health() = Unit
    override fun screenshot(command: CaptureScreenshot): ArtifactInfo = notHere()
    override fun captureEvidence(command: CaptureEvidence): CapturedEvidence = notHere()
    override fun syncBootstrap(command: SyncBootstrap): SyncState = notHere()
    override fun syncPoll(command: SyncPoll): SyncState = notHere()
    override fun deviceInfo(command: DeviceInfoQuery): DeviceInfo = notHere()
    override fun pressKey(command: PressKey): Unit = notHere()
    override fun waitScreenStable(command: WaitScreenStable): Unit = notHere()
    override fun typeText(command: TypeText): Unit = notHere()
    override fun dismissKeyguard(command: DismissKeyguard): Unit = notHere()
    override fun waitPermissionPrompt(command: WaitPermissionPrompt): PermissionPrompt = notHere()
    override fun choosePermission(command: ChoosePermission): Unit = notHere()
    override fun hideKeyboard(command: HideKeyboard): Unit = notHere()
    override fun setLocation(command: SetLocation): Unit = notHere()
    override fun setClipboard(command: SetClipboard): Unit = notHere()
    override fun getClipboard(command: GetClipboard): String = notHere()
    override fun awaitToast(command: AwaitToast): Toast = notHere()
    override fun readToastHistory(command: ReadToastHistory): ToastHistory = notHere()
    override fun awaitNotification(command: AwaitNotification): DeviceNotification = notHere()
    override fun listNotifications(command: ListNotifications): NotificationList = notHere()
    override fun openNotification(command: OpenNotification): Unit = notHere()
    override fun dismissNotification(command: DismissNotification): Unit = notHere()
    override fun setOrientation(command: SetOrientation): Unit = notHere()
    override fun setDisplayRotation(command: SetDisplayRotation): Unit = notHere()
    override fun unfreezeRotation(command: UnfreezeRotation): Unit = notHere()

    private fun notHere(): Nothing = throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "Ask Tap's phone control can't do this")
}
