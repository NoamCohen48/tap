package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.protocol.BlobFrames
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AdbPackagesTest {
    private val serial = "emulator-5554"

    @Test
    fun `a driver signed by another build or newer is uninstalled and reinstalled, anything else fails`() =
        runBlocking<Unit> {
            val apk = Files.createTempFile("tap-driver", ".apk")

            fun adbWith(
                commands: MutableList<List<String>>,
                firstInstall: String,
            ): Adb {
                var installs = 0
                return testAdb(
                    ProcessStarter { command ->
                        commands += command
                        if ("install" in command && installs++ == 0) {
                            FakeProcess(stdout = firstInstall, exitCode = 1)
                        } else {
                            FakeProcess(stdout = "Success", exitCode = 0)
                        }
                    },
                )
            }

            val commands = mutableListOf<List<String>>()
            installDriverPackage(
                adbWith(commands, "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package $DRIVER_PACKAGE signatures do not match]"),
                serial,
                DRIVER_PACKAGE,
                apk,
            )
            assertEquals(
                listOf("install", "uninstall", "install"),
                commands.map { it[3] },
            )
            assertEquals(listOf("uninstall", DRIVER_PACKAGE), commands[1].drop(3))

            // An older engine meeting a newer driver on the device (rollback, or a dev build).
            val downgrade = mutableListOf<List<String>>()
            installDriverPackage(adbWith(downgrade, "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"), serial, DRIVER_PACKAGE, apk)
            assertEquals(listOf("install", "uninstall", "install"), downgrade.map { it[3] })

            val other = mutableListOf<List<String>>()
            assertFailsWith<AdbCommandException> {
                installDriverPackage(adbWith(other, "Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"), serial, DRIVER_PACKAGE, apk)
            }
            assertEquals(listOf("install"), other.map { it[3] })
        }

    @Test
    fun `package presence accepts only successful paths or the known empty absence`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            assertFalse(scriptedAdb("", exitCode = 1, commands = commands).packages.isInstalled(serial, "com.example"))
            assertEquals(listOf("fake-adb", "-s", serial, "shell", "pm", "path", "com.example"), commands.single())
            assertFalse(scriptedAdb("", exitCode = 0).packages.isInstalled(serial, "com.example"))
            assertTrue(scriptedAdb("package:/data/app/base.apk\npackage:/data/app/split.apk").packages.isInstalled(serial, "com.example"))
            for ((output, code) in listOf(
                "error: device offline" to 1,
                "Permission denied" to 1,
                "" to 2,
                "package:/data/app/base.apk" to 1,
            )) {
                assertFailsWith<AdbCommandException> { scriptedAdb(output, exitCode = code).packages.isInstalled(serial, "com.example") }
            }
        }

    @Test
    fun `the version of an updated system app is the installed one`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val dumpsys =
                """
                Packages:
                  Package [com.example] (1a2b3c):
                    versionCode=815410708 minSdk=32 targetSdk=37
                    versionName=159.0.8154
                Hidden system packages:
                  Package [com.example] (4d5e6f):
                    versionCode=567263637 minSdk=24 targetSdk=34
                    versionName=113.0
                """.trimIndent()
            assertEquals("159.0.8154" to 815410708L, scriptedAdb(dumpsys, commands = commands).packages.appVersion(serial, "com.example"))
            assertEquals(listOf("fake-adb", "-s", serial, "shell", "dumpsys", "package", "com.example"), commands.single())
            val nameless = "Packages:\n    versionCode=3 minSdk=26\n    versionName=null"
            assertEquals("" to 3L, scriptedAdb(nameless).packages.appVersion(serial, "com.example"))
            assertEquals(null, scriptedAdb("Queries:\nUnable to find package: com.example").packages.appVersion(serial, "com.example"))
        }

    @Test
    fun `a permission reads as granted only from its own granted line`() =
        runBlocking<Unit> {
            val dumpsys =
                """
                install permissions:
                  android.permission.INTERNET: granted=true
                User 0: ceDataInode=1 installed=true
                  runtime permissions:
                    android.permission.CAMERA: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED ]
                    android.permission.CAMERA_EXTRA: granted=true
                """.trimIndent()
            val adb = scriptedAdb(dumpsys)
            assertTrue(adb.packages.isPermissionGranted(serial, "com.example", "android.permission.INTERNET"))
            assertFalse(adb.packages.isPermissionGranted(serial, "com.example", "android.permission.CAMERA"))
            assertFalse(adb.packages.isPermissionGranted(serial, "com.example", "android.permission.RECORD_AUDIO"))
        }

    @Test
    fun `installed APK digests hash every path pm lists and are empty when not installed`() =
        runBlocking<Unit> {
            val digest = "a".repeat(64)
            val split = "b".repeat(64)
            val commands = mutableListOf<List<String>>()
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        commands += command
                        FakeProcess(
                            stdout = "package:/data/app/~~x/$DRIVER_PACKAGE-y/base.apk\npackage:/data/app/~~x/$DRIVER_PACKAGE-y/split_a.apk\ntap-pm-status:0\n$digest  /data/app/~~x/$DRIVER_PACKAGE-y/base.apk\n$split  /data/app/~~x/$DRIVER_PACKAGE-y/split_a.apk\n",
                        )
                    },
                )
            assertEquals(listOf(digest, split), adb.packages.installedApkSha256(serial, DRIVER_PACKAGE))
            assertEquals(listOf("fake-adb", "-s", serial, "shell"), commands.single().take(4))
            assertTrue("pm path $DRIVER_PACKAGE" in commands.single().last())
            assertTrue("sha256sum" in commands.single().last())

            // `pm path` of a missing package prints nothing (and exits 1 on newer builds).
            val missing = mutableListOf<List<String>>()
            assertEquals(emptyList(), scriptedAdb("\ntap-pm-status:1\n", commands = missing).packages.installedApkSha256(serial, DRIVER_PACKAGE))
            assertEquals(1, missing.size)
        }

    @Test
    fun `without a working sha256sum the APKs are pulled and hashed on the host`() =
        runBlocking<Unit> {
            val apk = byteArrayOf(1, 2, 3)
            for ((output, code) in listOf("/system/bin/sh: sha256sum: not found" to 127, "sha256sum: base.apk: Permission denied" to 0)) {
                val commands = mutableListOf<List<String>>()
                val adb =
                    testAdb(
                        ProcessStarter { command ->
                            commands += command
                            when (command[3]) {
                                "pull" -> FakeProcess().also { Files.write(Path.of(command.last()), apk) }
                                else -> FakeProcess(stdout = "package:/data/app/base.apk\ntap-pm-status:0\n$output", exitCode = code)
                            }
                        },
                    )
                assertEquals(listOf(BlobFrames.sha256Hex(apk)), adb.packages.installedApkSha256(serial, DRIVER_PACKAGE))
                assertEquals(listOf("pull", "/data/app/base.apk"), commands.last().drop(3).take(2))
                assertFalse(Files.exists(Path.of(commands.last().last())), "the pulled copy is deleted")
            }
        }

    @Test
    fun `a failing pm path is an error, never not installed`() =
        runBlocking<Unit> {
            for ((output, code) in listOf(
                "error: device offline" to 1, // transport failure: no framing
                "\ntap-pm-status:2\n" to 0, // blank output with an unexpected listing status
                "Permission denied\ntap-pm-status:1\n" to 0,
                "package:/data/app/base.apk\ntap-pm-status:1\n" to 0,
            )) {
                assertFailsWith<AdbCommandException> {
                    scriptedAdb(output, exitCode = code).packages.installedApkSha256(serial, DRIVER_PACKAGE)
                }
            }
        }

    @Test
    fun `single APK fast path preserves the following split package in the same shell`() =
        runBlocking<Unit> {
            val digest = "a".repeat(64)
            val shell = """
                pm() {
                    echo "package:/data/app/~~test-42==/${'$'}2/base.apk"
                    if [ "${'$'}2" = test ]; then echo "package:/data/app/test/split.apk"; fi
                }
                sha256sum() { echo "$digest  ${'$'}1"; }
            """.trimIndent()
            val adb = testAdb(ProcessStarter { command ->
                ProcessBuilder("sh", "-c", shell + "\n" + command.last()).start()
            })
            assertEquals(
                mapOf("driver" to listOf(digest), "test" to listOf(digest, digest)),
                adb.packages.installedApksSha256(serial, listOf("driver", "test")),
            )
        }

    @Test
    fun `combined shell preserves paths and listing status and needs one round trip`() =
        runBlocking<Unit> {
            val dir = Files.createTempDirectory("tap APK's ")
            val apk = Files.write(dir.resolve("base.apk"), byteArrayOf(1, 2, 3))
            try {
                val commands = mutableListOf<List<String>>()
                for ((listing, code) in listOf("package:$apk" to 0, "" to 0, "" to 1, "" to 2, "Permission denied" to 1)) {
                    val adb =
                        testAdb(
                            ProcessStarter { command ->
                                commands += command
                                val quoted = "'" + listing.replace("'", "'\\''") + "'"
                                ProcessBuilder("sh", "-c", "pm() { printf '%s\\n' $quoted; return $code; }; " + command.last()).start()
                            },
                        )
                    if (code == 2 || listing == "Permission denied") {
                        assertFailsWith<AdbCommandException> { adb.packages.installedApkSha256(serial, DRIVER_PACKAGE) }
                    } else {
                        assertEquals(
                            if (listing.isEmpty()) emptyList() else listOf(BlobFrames.sha256Hex(Files.readAllBytes(apk))),
                            adb.packages.installedApkSha256(serial, DRIVER_PACKAGE),
                        )
                    }
                }
                assertEquals(5, commands.size)
            } finally {
                Files.deleteIfExists(apk)
                Files.deleteIfExists(dir)
            }
        }
}
