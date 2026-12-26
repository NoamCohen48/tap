package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DeviceStateCommandsTest {
    private val serial = "emulator-5554"

    /** Preserve the legacy stateful fake's single-get answers; real batch parsing is tested separately. */
    private fun rotationAdb(starter: ProcessStarter): Adb =
        object : Adb("fake-adb", starter) {
            override val state =
                object : DeviceStateCommands(this) {
                    internal override suspend fun readRotationSettings(
                        serial: String,
                        keys: List<String>,
                    ): Map<String, String?> = keys.associateWith { read(serial, it) }
                }
        }

    @Test
    fun `rotation state captures an absent setting and restores it by deleting it`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "1")
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> settings[args[3]] ?: "null"
                                "put" -> "".also { settings[args[3]] = args[4] }
                                "delete" -> "Deleted 1 rows".also { settings.remove(args[3]) }
                                else -> ""
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val initial = adb.state.rotation(serial)
            assertEquals(RotationState(accelerometerRotation = 1, userRotation = null), initial)

            settings["accelerometer_rotation"] = "0"
            settings["user_rotation"] = "1"
            adb.state.restoreRotation(serial, initial)
            assertEquals(mapOf("accelerometer_rotation" to "1"), settings)
        }

    @Test
    fun `device state reads the shapes the devices print`(): Unit =
        runBlocking {
            suspend fun read(
                key: String,
                stdout: String,
            ) = scriptedAdb(stdout).state.read(serial, key)
            assertEquals("no", read(StateKey.NightMode.id, "Night mode: no\n"))
            assertNull(read(StateKey.Density.id, "Physical density: 280\n"))
            assertEquals("320", read(StateKey.Density.id, "Physical density: 280\nOverride density: 320\n"))
            assertEquals(
                "fr-FR,en-US",
                read(StateKey.AppLocales("com.example").id, "Locales for com.example for user -2 are [fr-FR,en-US]\n"),
            )
            assertEquals("", read(StateKey.AppLocales("com.example").id, "Locales for com.example for user -2 are []\n"))
            assertNull(read(StateKey.FONT_SCALE, "null\n"))
            assertEquals("1.1", read(StateKey.FONT_SCALE, "1.1\n"))
            assertFailsWith<AdbCommandException> { read(StateKey.NightMode.id, "Unknown command: night") }
            assertFailsWith<AdbCommandException> { read(StateKey.Density.id, "Error: no display") }
            assertFailsWith<AdbCommandException> { read(StateKey.AppLocales("com.example").id, "Unknown package com.example for user -2") }
            assertFailsWith<IllegalArgumentException> { StateKey.parse("setting:system/font_scale;reboot") }
            assertFailsWith<IllegalArgumentException> { StateKey.parse("locale:") }
        }

    @Test
    fun `device state writes are quoted and null removes`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb = scriptedAdb("", commands = commands)
            adb.state.write(serial, StateKey.FONT_SCALE, "1.3")
            adb.state.write(serial, StateKey.FONT_SCALE, null)
            adb.state.write(serial, StateKey.NightMode.id, "yes")
            adb.state.write(serial, StateKey.Density.id, "320")
            adb.state.write(serial, StateKey.Density.id, null)
            adb.state.write(serial, StateKey.AppLocales("com.example").id, "fr-FR,en")
            adb.state.write(serial, StateKey.AppLocales("com.example").id, "")
            // Deleting it alone would leave the configuration bold: neutral first, then absent.
            adb.state.write(serial, StateKey.BOLD_TEXT, null)
            assertEquals(
                listOf(
                    listOf("shell", "settings", "put", "system", "font_scale", "1.3"),
                    listOf("shell", "settings", "delete", "system", "font_scale"),
                    listOf("shell", "cmd", "uimode", "night", "yes"),
                    listOf("shell", "wm", "density", "320"),
                    listOf("shell", "wm", "density", "reset"),
                    listOf("shell", "cmd", "locale", "set-app-locales", "com.example", "--user", "current", "--locales", "fr-FR,en"),
                    listOf("shell", "cmd", "locale", "set-app-locales", "com.example", "--user", "current"),
                    listOf("shell", "settings", "put", "secure", "font_weight_adjustment", "0"),
                    listOf("shell", "settings", "delete", "secure", "font_weight_adjustment"),
                ),
                commands.map { it.drop(3) },
            )
        }

    @Test
    fun `restored rotation that another writer changes back is written again until it holds`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "0", "user_rotation" to "1")
            val writes = mutableListOf<String>()
            // A late writer (UiAutomation's snapshot, SystemUI's lock sync) locks rotation once,
            // after the restore's own writes.
            var lateLock = true
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    if (lateLock && writes.isNotEmpty()) {
                                        lateLock = false
                                        settings["accelerometer_rotation"] = "0"
                                    }
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        settings[args[3]] = args[4]
                                    }
                                }

                                "delete" -> {
                                    "Deleted 1 rows".also {
                                        writes += "${args[3]}=null"
                                        settings.remove(args[3])
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val saved =
                listOf(
                    SavedState(StateKey.DEVICE_STATE_ROTATION_LOCK, null),
                    SavedState(StateKey.ACCELEROMETER_ROTATION, "1"),
                    SavedState(StateKey.USER_ROTATION, "0"),
                )
            adb.state.restore(serial, saved)

            assertEquals(mapOf("accelerometer_rotation" to "1", "user_rotation" to "0"), settings)
            val once = listOf("user_rotation=0", "accelerometer_rotation=1", "device_state_rotation_lock=null")
            assertEquals(once + once, writes)
        }

    @Test
    fun `restoring rotation locked locks it before writing the numeric rotation`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "1", "user_rotation" to "1")
            val writes = mutableListOf<String>()
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        settings[args[3]] = args[4]
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            adb.state.restore(serial, listOf(SavedState(StateKey.ACCELEROMETER_ROTATION, "0"), SavedState(StateKey.USER_ROTATION, "3")))
            assertEquals(listOf("accelerometer_rotation=0", "user_rotation=3", "accelerometer_rotation=0"), writes)
            assertEquals(mapOf("accelerometer_rotation" to "0", "user_rotation" to "3"), settings)
        }

    @Test
    fun `restoring state writes newest first and reads everything back`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "0", "user_rotation" to "1", "font_scale" to "1.3")
            val writes = mutableListOf<String>()
            var stuck: String? = null
            // What the device writes back right after a delete.
            val reappear = mutableMapOf<String, String>()
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        if (args[3] != stuck) settings[args[3]] = args[4]
                                    }
                                }

                                "delete" -> {
                                    "Deleted 1 rows".also {
                                        writes += "${args[3]}=null"
                                        settings.remove(args[3])
                                        reappear[args[3]]?.let { settings[args[3]] = it }
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val saved =
                listOf(
                    SavedState(StateKey.ACCELEROMETER_ROTATION, "1"),
                    SavedState(StateKey.USER_ROTATION, "0"),
                    SavedState(StateKey.FONT_SCALE, null),
                )
            adb.state.restore(serial, saved)
            // Restoring auto-rotate *on* writes no transient lock for SystemUI to mirror.
            assertEquals(listOf("font_scale=null", "user_rotation=0", "accelerometer_rotation=1"), writes)
            assertEquals(mapOf("accelerometer_rotation" to "1", "user_rotation" to "0"), settings)

            settings["font_scale"] = "1.3"
            stuck = "font_scale"
            val failure =
                assertFailsWith<DeviceSettingException> { adb.state.restore(serial, listOf(SavedState(StateKey.FONT_SCALE, "1.0"))) }
            assertTrue("system/font_scale=1.3 (expected 1.0)" in failure.message.orEmpty(), failure.message)

            // Android writes an absent font_scale back at 1.0 after the delete: that is restored.
            stuck = null
            settings["font_scale"] = "1.3"
            reappear["font_scale"] = "1.0"
            adb.state.restore(serial, listOf(SavedState(StateKey.FONT_SCALE, null)))
            assertEquals("1.0", settings["font_scale"])
            // Any other value, or another setting written back, is not.
            reappear["font_scale"] = "1.1"
            assertFailsWith<DeviceSettingException> { adb.state.restore(serial, listOf(SavedState(StateKey.FONT_SCALE, null))) }
            reappear["user_rotation"] = "1.0"
            assertFailsWith<DeviceSettingException> { adb.state.restore(serial, listOf(SavedState(StateKey.USER_ROTATION, null))) }
        }

    @Test
    fun `a driver receiver broadcast that reached no receiver is sent again, a receiver failure is not`() =
        runBlocking<Unit> {
            var locale = "de-DE"
            val answers = ArrayDeque<String>()
            var broadcasts = 0
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        val out =
                            when {
                                "broadcast" in command -> {
                                    broadcasts++
                                    val answer = answers.removeFirst()
                                    if (answer == "1") locale = command.last().trim('\'')
                                    "Broadcasting: Intent { flg=0x20 }\nBroadcast completed: result=$answer"
                                }

                                "system_locales" in command -> {
                                    locale
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            // The driver process the first broadcast started was being killed: no receiver answered.
            answers += listOf("0", "1")
            adb.state.restore(serial, listOf(SavedState(StateKey.SystemLocales.id, "en-US")))
            assertEquals(2, broadcasts)
            assertEquals("en-US", locale)

            // Never answered: the restore fails after the last attempt, naming it.
            broadcasts = 0
            answers += listOf("0", "0", "0")
            val unanswered =
                assertFailsWith<AdbCommandException> { adb.state.restore(serial, listOf(SavedState(StateKey.SystemLocales.id, "fr-FR"))) }
            assertEquals(3, broadcasts)
            assertTrue("result=0 (after 3 attempts)" in unanswered.message.orEmpty(), unanswered.message)

            // The receiver's own failure is its answer: not sent again.
            broadcasts = 0
            answers += listOf("2")
            val failed =
                assertFailsWith<AdbCommandException> { adb.state.restore(serial, listOf(SavedState(StateKey.SystemLocales.id, "fr-FR"))) }
            assertEquals(1, broadcasts)
            assertTrue(failed.message.orEmpty().endsWith("result=2"), failed.message)
        }
}
