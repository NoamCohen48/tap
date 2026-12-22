plugins {
    id("tap.kotlin-jvm")
}

dependencies {
    testImplementation(project(":clients:kotlin:junit5"))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test"))
    testRuntimeOnly(libs.junit.platform.launcher)
}

/*
 * Real-device sample suite. Run with:
 *   ./gradlew :samples:fixture-tests:test -Ptap.serials=emulator-5554[,SERIAL]
 * Without -Ptap.serials the task is skipped. The fixture app and the host daemon (which
 * bundles the driver) are built automatically; the tests use a running server or start (and
 * afterwards stop) the JVM distribution built here (`-Ptap.manageDaemon=false` to require one).
 */
val serials = providers.gradleProperty("tap.serials")
val fixtureApk = rootProject.layout.projectDirectory.file("fixture-app/build/outputs/apk/debug/fixture-app-debug.apk")
val daemonBin = rootProject.layout.projectDirectory.file("host/daemon/build/install/tap/bin/tap")

tasks.test {
    enabled = serials.isPresent
    dependsOn(":fixture-app:assembleDebug", ":host:daemon:installDist")
    outputs.upToDateWhen { false }
    // A device run's result is never reusable: keep it out of the build cache too.
    outputs.cacheIf { false }
    systemProperty("tap.serials", serials.getOrElse(""))
    systemProperty("tap.bin", daemonBin.asFile.absolutePath)
    // Starts the JVM dist built here unless a server is already running; stops it again if it started it.
    systemProperty("tap.manageDaemon", providers.gradleProperty("tap.manageDaemon").getOrElse("true"))
    systemProperty("tap.fixtureApk", fixtureApk.asFile.absolutePath)
    systemProperty(
        "tap.artifactsDir",
        layout.buildDirectory
            .dir("tap-artifacts")
            .get()
            .asFile.absolutePath,
    )
    // Optional overrides: -Ptap.acquireTimeoutSeconds=…, -Ptap.server=host:port (+ -Ptap.token=…)
    listOf("tap.acquireTimeoutSeconds", "tap.server", "tap.token", "tap.visualReport").forEach { name ->
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
    // -Ptap.traceProcessor=PATH, -Ptap.simpleperf=PATH: the tools a managed server runs for
    // AnalysisTest (otherwise TAP_TRACE_PROCESSOR / TAP_SIMPLEPERF, or trace_processor_shell /
    // simpleperf on PATH; without one the tests that need it skip).
    providers.gradleProperty("tap.traceProcessor").orNull?.let { environment("TAP_TRACE_PROCESSOR", it) }
    providers.gradleProperty("tap.simpleperf").orNull?.let { environment("TAP_SIMPLEPERF", it) }
    // Devices are the unit of parallelism. Do not queue every class's attach at once: on a
    // single slow emulator the suite can outlast the acquisition timeout of those at the end.
    val deviceCount = serials.getOrElse("").split(',').count { it.isNotBlank() }.coerceAtLeast(1)
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", deviceCount)
    systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", deviceCount)
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    testLogging {
        events("passed", "failed", "skipped")
        showExceptions = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
