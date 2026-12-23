package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.sdk.Timeouts
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Resolved once per JVM from system properties, falling back to environment variables named by
 * [envName] (`tap.artifactsDir` → `TAP_ARTIFACTS_DIR`, `tap.device.sender` → `TAP_DEVICE_SENDER`).
 */
data class TapConfig(
    /** Serials roles map to, in order from a per-test rotating start; empty = whatever the server's device list offers. */
    val serials: List<String>,
    val artifactsDir: Path,
    val acquireTimeout: Duration,
    /** Explicit role → serial pins (`tap.device.<role>`). */
    val pinnedRoles: Map<String, String>,
    /** `tap.manageDaemon`: start the daemon before the first session and stop it after the run if this process started it. */
    val manageDaemon: Boolean = false,
    /** `tap.capture`: `onFailure` (default) captures every device of a failed test into [artifactsDir]; `off` captures nothing. */
    val capture: CaptureMode = CaptureMode.ON_FAILURE,
    /** `tap.screens`: apps whose screen the server keeps before every input (`EvidencePolicy.beforeInput`); empty (default) keeps none. */
    val screens: List<String> = emptyList(),
    /** Write structured run metadata, lifecycle JSONL and artifact manifests (`tap.report`, default true). */
    val report: Boolean = true,
    /** `tap.appDeaths`: `fail` (default) fails a test whose watched app died unhandled; `off` checks nothing. */
    val appDeaths: AppDeathMode = AppDeathMode.FAIL,
) {
    companion object {
        val current: TapConfig by lazy { load() }

        /** The environment variable for a `tap.*` property: camelCase and dots become `_`, upper-cased. */
        internal fun envName(key: String): String = key.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").replace('.', '_').uppercase()

        internal fun visualReportEnabled(): Boolean {
            val key = "tap.visualReport"
            return (System.getProperty(key) ?: System.getenv(envName(key)))?.trim().equals("on", ignoreCase = true)
        }

        internal fun load(
            property: (String) -> String? = { key -> System.getProperty(key) ?: System.getenv(envName(key)) },
            allProperties: () -> Map<String, String> = {
                System.getenv().entries.filter { it.key.startsWith("TAP_DEVICE_") }.associate {
                    "tap.device.${it.key.removePrefix("TAP_DEVICE_").lowercase()}" to it.value
                } + System.getProperties().entries.associate { it.key.toString() to it.value.toString() }
            },
        ): TapConfig {
            fun list(key: String) =
                property(key)
                    .orEmpty()
                    .split(',')
                    .map(String::trim)
                    .filter(String::isNotEmpty)
            val serials = list("tap.serials")
            require(serials.distinct().size == serials.size) { "tap.serials contains duplicates: $serials" }
            val pinned =
                allProperties()
                    .filterKeys { it.startsWith("tap.device.") }
                    .map { (key, value) -> key.removePrefix("tap.device.") to value.trim() }
                    .toMap()
            if (serials.isNotEmpty()) {
                pinned.forEach { (role, serial) ->
                    require(serial in serials) { "tap.device.$role=$serial is not listed in tap.serials" }
                }
            }
            return TapConfig(
                serials = serials,
                artifactsDir = Path.of(property("tap.artifactsDir") ?: "build/tap-artifacts"),
                acquireTimeout = property("tap.acquireTimeoutSeconds")?.toLong()?.seconds ?: Timeouts.ACQUIRE,
                pinnedRoles = pinned,
                manageDaemon = property("tap.manageDaemon")?.toBoolean() ?: false,
                capture = property("tap.capture")?.let(CaptureMode::parse) ?: CaptureMode.ON_FAILURE,
                screens = list("tap.screens"),
                report = property("tap.report")?.let { value ->
                    require(value.trim().lowercase() in setOf("on", "off")) { "tap.report must be on or off" }
                    value.trim().equals("on", ignoreCase = true)
                } ?: true,
                appDeaths = property("tap.appDeaths")?.let(AppDeathMode::parse) ?: AppDeathMode.FAIL,
            )
        }
    }
}

/** When the JUnit extension captures device artifacts (`tap.capture`). */
enum class CaptureMode(
    val value: String,
) {
    /** Capture every device of a failed test (the default). */
    ON_FAILURE("onFailure"),

    /** Never capture; tests can still call `Device.capture()` themselves. */
    OFF("off"),
    ;

    companion object {
        internal fun parse(value: String): CaptureMode =
            entries.firstOrNull { it.value.equals(value.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("tap.capture must be one of ${entries.map { it.value }}, was '$value'")
    }
}

/** What the JUnit extension does about an app that died during a test (`tap.appDeaths`). */
enum class AppDeathMode(
    val value: String,
) {
    /**
     * After every test (its `@BeforeEach` and `@AfterEach` methods included), ask each of its
     * devices for watched deaths no client has (no command failed with them, no `guard` /
     * `allowDeaths` / `expectDeath` took them). A passing test then fails with
     * [io.github.noamcohen48.tap.sdk.AppDiedException]; a failing one fails with it instead, its own
     * failure suppressed. The default; [AllowAppDeath] opts a test out.
     */
    FAIL("fail"),

    /** Check nothing: a death fails a test only through a command that fails because of it. */
    OFF("off"),
    ;

    companion object {
        internal fun parse(value: String): AppDeathMode =
            entries.firstOrNull { it.value.equals(value.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("tap.appDeaths must be one of ${entries.map { it.value }}, was '$value'")
    }
}
