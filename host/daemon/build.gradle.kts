plugins {
    id("tap.kotlin-jvm")
    alias(libs.plugins.graalvm.native)
    alias(libs.plugins.protobuf)
    application
}

dependencies {
    implementation(project(":host:core"))
    implementation(project(":contracts:api"))
    implementation(libs.grpc.netty.shaded)
    implementation(libs.coroutines.core)
    // The daemon descriptor file (DaemonDescriptor.kt).
    implementation(libs.serialization.json)
    implementation(libs.concentus)

    testImplementation(kotlin("test"))
    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.coroutines.test)
    testImplementation(testFixtures(project(":host:core")))
}

/*
 * src/main/proto holds the daemon's private retention file format (tap.daemon.storage.v1). It
 * imports tap.v1 messages from the :contracts:schema jar and is generated here, so it is never
 * published with the API nor bundled into the driver.
 */
protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins { named("java") { option("lite") } }
        }
    }
}

application {
    applicationName = "tap"
    mainClass.set("io.github.noamcohen48.tap.daemon.cli.TapDaemonMainKt")
}

/*
 * The driver APKs ride inside the daemon so `tap serve` can install the matching driver on
 * any device without a checkout. They are copied into resources from the driver module's
 * `product` flavor debug outputs (the `validation` flavor, with fault injection, is never bundled).
 */
val driverApk =
    rootProject.layout.projectDirectory.file("device/driver/build/outputs/apk/product/debug/driver-product-debug.apk")
val driverTestApk =
    rootProject.layout.projectDirectory.file(
        "device/driver/build/outputs/apk/androidTest/product/debug/driver-product-debug-androidTest.apk",
    )

val bundleDriver by tasks.registering(Copy::class) {
    dependsOn(":device:driver:assembleProductDebug", ":device:driver:assembleProductDebugAndroidTest")
    from(driverApk) { rename { "driver.apk" } }
    from(driverTestApk) { rename { "driver-test.apk" } }
    into(layout.buildDirectory.dir("bundled-driver/io/github/noamcohen48/tap/daemon/driver"))
}

/*
 * The page of a saved test (`TestService.SaveTest`) is built by Bun (`bun run build` in `web/run`), not
 * by Gradle. Without that build the daemon works, and SaveTest says what is missing.
 */
val bundleViewer by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.file("web/run/build/run.html"))
    into(layout.buildDirectory.dir("bundled-viewer/io/github/noamcohen48/tap/daemon/viewer"))
}

sourceSets.main {
    resources.srcDir(bundleDriver.map { layout.buildDirectory.dir("bundled-driver").get() })
    resources.srcDir(bundleViewer.map { layout.buildDirectory.dir("bundled-viewer").get() })
}

/*
 * Self-contained binary. Requires a GraalVM JDK (21+) at GRAALVM_HOME; the regular Kotlin
 * compilation still uses the JDK 17 toolchain. Reflection/resource metadata for the shaded
 * Netty transport (and the protobuf-lite messages) is committed under
 * src/main/resources/META-INF/native-image and was recorded with the tracing agent
 * (see README "Native image").
 */
graalvmNative {
    toolchainDetection.set(false)
    metadataRepository { enabled.set(true) }
    binaries {
        named("main") {
            imageName.set("tap")
            mainClass.set("io.github.noamcohen48.tap.daemon.cli.TapDaemonMainKt")
            buildArgs.addAll(
                "--no-fallback",
                // SIGTERM (`tap stop`) must run restoration and idle-runtime cleanup hooks.
                "--install-exit-handlers",
                // Native-image otherwise uses every available core; keep developer machines
                // responsive while several agents/builds share them (independent of Gradle workers).
                "--parallelism=2",
                "-H:+ReportExceptionStackTraces",
                "-march=compatibility",
                "--initialize-at-build-time=kotlin",
                // `tap start` opens a client channel (ManagedChannelBuilder) to poll Info; that makes
                // Netty's SSL classes reachable, and their static init must not run in the builder.
                "--initialize-at-run-time=io.grpc.netty.shaded.io.netty.handler.ssl,io.grpc.netty.shaded.io.netty.internal.tcnative",
                // Netty's scheduler counts from the time its class was initialized. Taken in the builder, that is the
                // build machine's uptime: on a machine up for less, a client's first call timed out at once.
                "--initialize-at-run-time=io.grpc.netty.shaded.io.netty.util.concurrent.AbstractScheduledEventExecutor",
            )
        }
    }
}
