package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.protocol.BlobFrames
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Installed packages: installing and removing them, their version, their APKs' digests, their data and
 * their permissions. `install`/`uninstall` are adb client commands with a real argv and need no quoting.
 */
open class AdbPackages(
    adb: Adb,
) : AdbCommands(adb) {
    open suspend fun install(
        serial: String,
        apk: Path,
        timeoutMs: Long = 120_000,
    ) {
        exec(serial, "install", "-r", "-t", apk.absolutePathString(), timeoutMs = timeoutMs)
    }

    /** `adb uninstall`; returns the tool's output for the caller's diagnostics. */
    open suspend fun uninstall(
        serial: String,
        packageName: String,
    ): String = exec(serial, "uninstall", packageName)

    /** `pm path` lists at least one APK for the package. */
    open suspend fun isInstalled(
        serial: String,
        packageName: String,
    ): Boolean {
        val arguments = listOf("shell", "pm", "path", shellQuote(packageName))
        val result = execResult(serial, *arguments.toTypedArray())
        return packagePaths(serial, arguments, result).isNotEmpty()
    }

    /** Shared `pm path` rule: only exit 1 with blank output is a non-successful absence. */
    private fun packagePaths(
        serial: String,
        arguments: List<String>,
        result: Adb.Result,
    ): List<String> {
        if (result.exitCode == 1 && result.output.isBlank()) return emptyList()
        if (result.exitCode != 0) throw AdbCommandException(serial, arguments, result.exitCode, result.output)
        return result.output
            .lineSequence()
            .map(
                String::trim,
            ).filter { it.startsWith("package:") }
            .map { it.removePrefix("package:") }
            .toList()
    }

    /**
     * The SHA-256 of each APK `pm path` lists for [packageName] (one for a plain install, one per
     * split otherwise); empty when the package is not installed. `adb install` keeps the APK byte
     * for byte as `base.apk`, so a digest equal to a host file's means that file is what is
     * installed, whatever its version says. The device hashes with `sha256sum`; where that is
     * missing or fails (an older toybox), the APKs are pulled and hashed here. A failing `pm path`
     * (device offline, package service not up) is an [AdbCommandException], never "not installed".
     * Listing and hashing share one shell round trip per package; the listing's status is framed
     * separately so a failed hash can fall back to a pull without hiding a failed listing.
     */
    open suspend fun installedApkSha256(
        serial: String,
        packageName: String,
        timeoutMs: Long = 15_000,
    ): List<String> {
        val command = listOf("shell", apkDigestScript(packageName))
        val result = execResult(serial, *command.toTypedArray(), timeoutMs = timeoutMs)
        return installedApkDigests(serial, command, result)
    }

    /** Both APKs in one serial-specific shell call, retaining independent status and hash fallback. */
    open suspend fun installedApksSha256(
        serial: String,
        packages: List<String>,
        timeoutMs: Long = 15_000,
    ): Map<String, List<String>> {
        require(packages.isNotEmpty() && packages.distinct().size == packages.size)
        val script =
            buildString {
                packages.forEachIndexed { index, name ->
                    appendLine("echo 'tap-apk-start:$index'")
                    appendLine("(")
                    appendLine(apkDigestScript(name))
                    appendLine(")")
                    appendLine("status=${'$'}?")
                    appendLine("echo \"tap-apk-end:$index:${'$'}status\"")
                }
            }
        val command = listOf("shell", script)
        val result = withContext(AttachmentRead) { execResult(serial, *command.toTypedArray(), timeoutMs = timeoutMs) }
        val lines = result.output.lines()
        return packages
            .mapIndexed { index, name ->
                val start = lines.indexOf("tap-apk-start:$index")
                val end = lines.indexOfFirst { it.startsWith("tap-apk-end:$index:") }
                val status = lines.getOrNull(end)?.substringAfterLast(':')?.toIntOrNull()
                if (start < 0 || end <= start ||
                    status == null
                ) {
                    throw AdbCommandException(serial, command, result.exitCode, result.output, "APK check was incomplete on $serial")
                }
                name to installedApkDigests(serial, command, Adb.Result(status, lines.subList(start + 1, end).joinToString("\n")))
            }.toMap()
    }

    // A normal driver install has one plain absolute path. Avoid two external printf
    // processes and a pipeline there. Keep arbitrary paths, errors and splits lossless.
    private fun apkDigestScript(packageName: String): String =
        """
        paths=${'$'}(pm path ${shellQuote(packageName)} 2>&1); status=${'$'}?
        case "${'$'}paths" in
            *[!a-zA-Z0-9_./:~=+-]*) ;;
            package:/*)
                echo "${'$'}paths"
                echo "tap-pm-status:${'$'}status"
                if [ "${'$'}status" -eq 0 ]; then sha256sum "${'$'}{paths#package:}"; fi
                exit ${'$'}? ;;
        esac
        printf '%s\n' "${'$'}paths"
        echo "tap-pm-status:${'$'}status"
        if [ "${'$'}status" -eq 0 ]; then
            printf '%s\n' "${'$'}paths" | while IFS= read -r line; do
                case "${'$'}line" in
                    package:*) sha256sum "${'$'}{line#package:}" || exit ${'$'}? ;;
                esac
            done
        fi
        """.trimIndent()

    private suspend fun installedApkDigests(
        serial: String,
        command: List<String>,
        result: Adb.Result,
    ): List<String> {
        val lines = result.output.lines()
        val marker = lines.indexOfFirst { it.startsWith("tap-pm-status:") }
        val status =
            lines
                .getOrNull(marker)
                ?.removePrefix("tap-pm-status:")
                ?.trim()
                ?.toIntOrNull()
                ?: throw AdbCommandException(serial, command, result.exitCode, result.output, "APK listing status missing on $serial")
        val paths = packagePaths(serial, command, Adb.Result(status, lines.take(marker).joinToString("\n")))
        if (paths.isEmpty()) return emptyList()
        val digests = lines.drop(marker + 1).mapNotNull { SHA256SUM_LINE.matchEntire(it.trim())?.groupValues?.get(1) }
        if (result.exitCode == 0 && digests.size == paths.size) return digests
        return paths.map { path -> pulledSha256(serial, path) }
    }

    private suspend fun pulledSha256(
        serial: String,
        devicePath: String,
    ): String =
        withTempFile("tap-apk", ".apk") { local ->
            adb.files.pull(serial, devicePath, local)
            withContext(Dispatchers.IO) { BlobFrames.sha256Hex(Files.readAllBytes(local)) }
        }

    /** `pm clear`; returns the output, which says `Success` when it worked. */
    open suspend fun clearData(
        serial: String,
        packageName: String,
    ): String = exec(serial, "shell", "pm", "clear", shellQuote(packageName))

    open suspend fun grantPermission(
        serial: String,
        packageName: String,
        permission: String,
    ) {
        exec(serial, "shell", "pm", "grant", shellQuote(packageName), shellQuote(permission))
    }

    open suspend fun revokePermission(
        serial: String,
        packageName: String,
        permission: String,
    ) {
        exec(serial, "shell", "pm", "revoke", shellQuote(packageName), shellQuote(permission))
    }

    /**
     * The installed version of [packageName], `versionName` (empty when the app names none) and
     * `versionCode`, or null when it is not installed. An updated system app is listed again under
     * "Hidden system packages" with the version it came with, which is not the one that runs.
     */
    open suspend fun appVersion(
        serial: String,
        packageName: String,
    ): Pair<String, Long>? {
        val lines =
            exec(serial, "shell", "dumpsys", "package", shellQuote(packageName))
                .lineSequence()
                .dropWhile { it.trim() != "Packages:" }
                .takeWhile { it.trim() != "Hidden system packages:" }
                .map(String::trim)
                .toList()

        fun value(name: String) = lines.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
        val code = value("versionCode")?.substringBefore(' ')?.toLongOrNull() ?: return null
        return value("versionName").orEmpty().let { if (it == "null") "" else it } to code
    }

    /** Whether `dumpsys package` lists [permission] as `granted=true` for [packageName]. */
    open suspend fun isPermissionGranted(
        serial: String,
        packageName: String,
        permission: String,
    ): Boolean =
        exec(serial, "shell", "dumpsys", "package", shellQuote(packageName))
            .lineSequence()
            .any { it.trim().startsWith("$permission: granted=true") }

    internal suspend fun installedDriverBaseApk(serial: String): String =
        driverBaseApk(serial) ?: throw MicrophoneInjectionException("The attached Tap driver has no installed base APK")

    /** The path of the installed driver's APK, or null without one. */
    internal suspend fun driverBaseApk(serial: String): String? {
        val args = arrayOf("shell", "pm", "path", "io.github.noamcohen48.tap.driver")
        return packagePaths(serial, args.toList(), execResult(serial, *args)).singleOrNull { it.endsWith("/base.apk") }
    }

    /** The Linux uid of every installed package (`pm list packages -U`). */
    open suspend fun packageUids(serial: String): Map<String, Int> =
        exec(serial, "shell", "pm", "list", "packages", "-U", timeoutMs = 20_000)
            .lineSequence()
            .mapNotNull { PACKAGE_UID.matchEntire(it.trim()) }
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
}

/** `package:com.shop uid:10123`; a shared uid lists its packages on one uid. */
private val PACKAGE_UID = Regex("""package:(\S+)\s+uid:(\d+).*""")

/** `sha256sum` output: the lowercase hex digest, two spaces, the path. */
private val SHA256SUM_LINE = Regex("""^([0-9a-f]{64})\s+\S.*$""")

/** An Android package name: dot-separated Java identifiers, safe to put in a shell script as is. */
val ANDROID_PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
