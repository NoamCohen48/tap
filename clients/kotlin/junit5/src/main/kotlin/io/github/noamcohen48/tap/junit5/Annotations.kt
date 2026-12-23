package io.github.noamcohen48.tap.junit5

import io.github.noamcohen48.tap.sdk.Device
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Enables Tap for a test class: one driver session per declared role is opened before each
 * test and closed (with failure artifacts captured first) after it.
 *
 * Configuration comes from JVM system properties (Gradle: `systemProperty(...)` on the test
 * task) or `TAP_*` environment variables:
 *
 * | Property | Meaning |
 * |---|---|
 * | `tap.serials` | serials roles map to, in order from a start device that rotates per test (optional; default any pool device) |
 * | `tap.device.<role>` | pin a role to one serial (optional) |
 * | `tap.artifactsDir` | run records and failure artifacts root (default `build/tap-artifacts`) |
 * | `tap.report` | `on` (default) writes run metadata, lifecycle JSONL and an artifact manifest; `off` keeps legacy failure-artifact paths |
 * | `tap.capture` | `onFailure` (default) = save the evidence of the failure (the screen the failing step left) and `Device.capture()` of every device of a failed test into the artifacts root; `off` = capture nothing, on the server either |
 * | `tap.screens` | comma-separated app packages: the server keeps the screen of these apps before every input, for `tap-explorer`'s map (default: none) |
 * | `tap.appDeaths` | `fail` (default) = a test whose watched app crashed or stopped responding, and nothing handed the death to the test, fails with `AppDiedException`; `off` = no end-of-test check (see [AllowAppDeath]) |
 * | `tap.acquireTimeoutSeconds` | how long to wait for a device another session holds (default 300) |
 * | `tap.server` | `host:port` of a running server (default: the one `tap start` recorded in the state dir) |
 * | `tap.token` | bearer token for an explicit `tap.server` (default: the one in the state dir's `daemon.json`) |
 * | `tap.manageDaemon` | `true` = run `tap start` before the first test and `tap stop` after the last one if that start created the daemon (default `false`: a daemon must already be running) |
 * | `tap.bin` | the `tap` executable `tap.manageDaemon` uses (default `TAP_BIN` or `tap` on `PATH`) |
 *
 * Sessions come from the host server (`tap start`), which owns ADB, the driver and the
 * machine-wide device pool; the driver APKs ship inside the daemon. Devices are attached per test
 * unless [deviceLifetime] is [DeviceLifetime.PER_CLASS].
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ExtendWith(TapExtension::class)
annotation class TapTest(
    /** How long an attached device lives; see [DeviceLifetime]. */
    val deviceLifetime: DeviceLifetime = DeviceLifetime.PER_TEST,
)

/** How long the JUnit extension keeps a test's devices attached ([TapTest.deviceLifetime]). */
enum class DeviceLifetime {
    /** Attach before each test and detach after it (the default): every test gets a fresh session. */
    PER_TEST,

    /**
     * Attach once and reuse the devices for every test of the class; detach after the last one.
     * Saves the driver start of each attach (about 1 s on an emulator, several on a slow phone)
     * but nothing is reset between tests: the app keeps whatever state the previous test left,
     * so each test must bring it where it needs it (`coldLaunch()`, `clearData()`). A reused
     * device is probed before each test; one that stopped working (quarantined, driver lost) is
     * detached and a fresh one attached. Failure artifacts are still captured per test.
     */
    PER_CLASS,
}

/**
 * Turns off the end-of-test app death check (`tap.appDeaths`) for a test method or every test of
 * a class (its subclasses and `@Nested` classes too): a watched app that crashes or stops
 * responding fails the test only through a command that fails because of it. For tests that kill
 * the app on purpose throughout; for one section, prefer `allowDeaths { }` or `expectDeath { }`.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@java.lang.annotation.Inherited
annotation class AllowAppDeath

/** Injects the [Device] bound to [role]; the default role is `"device"`. */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class TapDevice(
    val role: String = DEFAULT_ROLE,
)

/** Declares the named roles a test (or every test in a class) needs; inject them as [Devices]. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class TapDevices(
    vararg val roles: String,
)

/**
 * Which devices may play [role], from what the server reports about them (`DeviceEntry.properties`).
 * On a test method or class, once per role; a method's annotation replaces its class's for the
 * same role, and the role must be one the test declares (a [Device] parameter, [TapDevice] or
 * [TapDevices]). Every part that is set must hold. A device whose properties the server could not
 * read fits no criteria, and a role pinned with `tap.device.<role>` must fit too. When no
 * available device (or no combination of them, for several roles) fits, the test is skipped
 * before anything is attached, naming the devices it saw.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Repeatable
annotation class RequireDevice(
    val role: String = DEFAULT_ROLE,
    /** Lowest API level, inclusive. */
    val minApi: Int = 0,
    /** Highest API level, inclusive. */
    val maxApi: Int = Int.MAX_VALUE,
    val kind: DeviceKind = DeviceKind.ANY,
    /** `ro.product.manufacturer`, ignoring case; empty = any. */
    val manufacturer: String = "",
    /** A part of `ro.product.model`, ignoring case; empty = any. */
    val modelContains: String = "",
)

/** Whether a role wants an emulator or a real device ([RequireDevice.kind]). */
enum class DeviceKind {
    ANY,
    EMULATOR,
    PHYSICAL,
}

const val DEFAULT_ROLE = "device"

/** The devices opened for one test, by role. */
class Devices internal constructor(
    private val byRole: Map<String, Device>,
) : Iterable<Device> {
    operator fun get(role: String): Device =
        byRole[role] ?: throw IllegalArgumentException("No device for role '$role'; declared roles: ${byRole.keys}")

    val roles: Set<String> get() = byRole.keys

    override fun iterator(): Iterator<Device> = byRole.values.iterator()
}
