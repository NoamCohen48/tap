package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.FrontWindow
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.WindowKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FrontWindowTest {
    private val system = WindowKind.WINDOW_KIND_SYSTEM
    private val systemUi = "com.android.systemui"

    private fun front(content: ScreenBuilder.() -> Unit) = ScreenLook.front(screen(content = content))

    private fun ScreenBuilder.orders() = window { node("TextView", "title", text = "Orders") }

    private fun window(
        packageName: String,
        popup: Boolean,
        title: String,
        text: String = "",
    ) = FrontWindow
        .newBuilder()
        .setPackageName(packageName)
        .setPopup(popup)
        .setTitle(title)
        .setText(text)
        .build()

    @Test
    fun `a full screen, and a dialog over it in either order`() {
        assertEquals(window(APP, false, "Orders"), front { orders() })
        val dialog: ScreenBuilder.() -> Unit = { window(DIALOG) { node("TextView", text = "Delete order?") } }
        assertEquals(window(APP, true, "Delete order?"), front { orders().also { dialog() } })
        assertEquals(window(APP, true, "Delete order?"), front { dialog().also { orders() } })
    }

    @Test
    fun `a page has a title only when a heading says it`() {
        assertEquals(
            window(APP, false, ""),
            front {
                window {
                    node("LinearLayout", flags = listOf(NodeFlag.FLAG_SELECTED)) { node("TextView", text = "Alarm") }
                    node("Button", text = "Add", click = true)
                }
            },
        )
    }

    @Test
    fun `a dialog also says what is under its title, without its buttons`() {
        assertEquals(
            window(APP, true, "Confirm", "Delete your account?\nThis cannot be undone."),
            front {
                orders()
                window(DIALOG) {
                    node("TextView", text = "Confirm")
                    node("TextView", text = "Delete your account?")
                    node("TextView", text = "This cannot be undone.")
                    node("Button", text = "OK", click = true)
                }
            },
        )
    }

    @Test
    fun `a dialog's title that was cut is in its text in full`() {
        val question = "This action cannot be undone. Are you sure you want to delete your account?"
        val front =
            checkNotNull(
                front {
                    orders()
                    window(DIALOG) { node("TextView", text = question) }
                },
            )
        assertEquals(question, front.text)
        assertEquals(50, front.title.length)
    }

    @Test
    fun `another app's dialog is in front of the app`() {
        val permission = "com.android.permissioncontroller"
        assertEquals(
            window(permission, true, "Allow Shop to take pictures?"),
            front {
                orders()
                window(DIALOG, permission) { node("TextView", text = "Allow Shop to take pictures?") }
            },
        )
    }

    @Test
    fun `system windows count when they cover the app`() {
        assertEquals(
            window("android", true, "Shop isn't responding"),
            front {
                orders()
                window(DIALOG, "android", system) { node("TextView", text = "Shop isn't responding") }
            },
        )
        val shade: ScreenBuilder.() -> Unit = { window(FULL, systemUi, system) { node("TextView", text = "Silent") } }
        assertEquals(window(systemUi, false, "Silent"), front { orders().also { shade() } })
        assertEquals(window(systemUi, false, "Silent"), front { shade().also { orders() } })
    }

    @Test
    fun `what comes and goes by itself is never in front`() {
        assertEquals(
            window(APP, false, "Orders"),
            front {
                orders()
                window(bounds(0, 0, 1000, 300), systemUi, system) { node("TextView", text = "New message") }
                window(bounds(0, 0, 1000, 60), systemUi, WindowKind.WINDOW_KIND_STATUS_BAR)
                window(bounds(0, 1200, 1000, 2000), "com.keyboard", WindowKind.WINDOW_KIND_INPUT_METHOD) { node("TextView", text = "q") }
                window(bounds(400, 900, 600, 960)) { node("TextView", text = "Tooltip") }
            },
        )
    }

    @Test
    fun `a page that is sliding in is a page, and is moving`() {
        val page: ScreenBuilder.() -> Unit = { node("Button", description = "Navigate up", click = true).also { node("TextView", text = "Apps") } }
        val moving = window(APP, false, "Apps").toBuilder().setMoving(true).build()
        assertEquals(moving, front { window(bounds(174, 0, 1000, 2000), full = bounds(174, 0, 1174, 2000), content = page) })
        assertEquals(moving, front { window(bounds(0, 0, 767, 2000), full = bounds(-233, 0, 767, 2000), content = page) })
        assertEquals(window(APP, false, "Apps"), front { window(content = page) })
    }

    @Test
    fun `a sheet that is sliding in is over the page`() {
        val sheet = bounds(0, 1800, 1000, 2000)
        assertEquals(
            window(APP, true, "Share").toBuilder().setMoving(true).build(),
            front {
                orders()
                window(sheet, full = bounds(0, 1800, 1000, 2600)) { node("TextView", text = "Share") }
            },
        )
    }

    @Test
    fun `only bars and a keyboard leave nothing in front`() {
        assertNull(front { window(bounds(0, 0, 1000, 60), systemUi, WindowKind.WINDOW_KIND_STATUS_BAR) })
    }
}
