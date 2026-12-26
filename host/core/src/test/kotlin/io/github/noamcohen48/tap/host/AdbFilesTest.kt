package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AdbFilesTest {
    private val serial = "emulator-5554"

    @Test
    fun `media is scanned by its canonical path and found where a gallery looks`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        commands += command
                        val out =
                            when {
                                "getprop" in command -> "34"
                                "readlink" in command -> "/storage/emulated/0/Pictures/Tap/a b.png\n"
                                "query" in command -> "Row: 0 _id=12\n"
                                else -> "Result: Bundle[{}]"
                            }
                        FakeProcess(stdout = out)
                    },
                )
            adb.files.scanMedia(serial, "/sdcard/Pictures/Tap/a b.png")
            assertTrue(adb.files.mediaIndexed(serial, "Pictures/Tap", "a b.png"))
            assertTrue(adb.files.mediaIndexed(serial, "Movies/Tap", "a b.mp4"))
            assertEquals(
                listOf(
                    listOf("shell", "getprop", "ro.build.version.sdk"),
                    listOf("shell", "readlink", "-f", "'/sdcard/Pictures/Tap/a b.png'"),
                    listOf(
                        "shell",
                        "content",
                        "call",
                        "--uri",
                        "content://media/",
                        "--method",
                        "scan_file",
                        "--arg",
                        "'/storage/emulated/0/Pictures/Tap/a b.png'",
                    ),
                ),
                commands.take(3).map { it.drop(3) },
            )
            assertEquals(
                listOf("content://media/external/images/media", "content://media/external/video/media"),
                commands.drop(3).map { it[it.indexOf("--uri") + 1] },
            )
        }
}
