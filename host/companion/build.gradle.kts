import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.noamcohen48.tap.companion"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.noamcohen48.tap.companion"
        minSdk = 30
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionName = project.version.toString()
        versionCode = versionName!!.substringBefore('-').split('.').map { it.toInt() }
            .let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    // The phone hosts a local Tap session. Reuse the host's authenticated driver client.
    implementation(project(":host:core"))
    // The driver's commands, run by the accessibility service.
    implementation(project(":device:driver:screen"))
    implementation(libs.coroutines.android)
    implementation(libs.wadb)
    implementation(libs.okhttp)
    implementation(libs.openai)
    implementation(libs.vosk)
    testImplementation(libs.junit4)
    testImplementation(libs.json) // Android's own org.json is a stub in unit tests.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

abstract class BundleCompanionDriver : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val driverApk: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val driverTestApk: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun bundle() {
        val destination = outputDirectory.get().asFile.apply { mkdirs() }
        driverApk.get().asFile.copyTo(destination.resolve("driver.apk"), overwrite = true)
        driverTestApk.get().asFile.copyTo(destination.resolve("driver-test.apk"), overwrite = true)
    }
}

val bundleDriver by tasks.registering(BundleCompanionDriver::class) {
    dependsOn(":device:driver:assembleProductDebug", ":device:driver:assembleProductDebugAndroidTest")
    driverApk.set(rootProject.layout.projectDirectory.file(
        "device/driver/build/outputs/apk/product/debug/driver-product-debug.apk",
    ))
    driverTestApk.set(rootProject.layout.projectDirectory.file(
        "device/driver/build/outputs/apk/androidTest/product/debug/driver-product-debug-androidTest.apk",
    ))
    outputDirectory.set(layout.buildDirectory.dir("bundled-driver"))
}

/** Package the published English model so dictation never downloads a model on the phone. */
abstract class BundleWakeModel : DefaultTask() {
    @get:Input
    abstract val archiveName: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val license: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun bundle() {
        val name = archiveName.get()
        val url = URI("https://alphacephei.com/vosk/models/$name").toURL()
        val target = outputDirectory.file(name).get().asFile
        val temporary = temporaryDir.resolve(name)
        try {
            val connection = url.openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 90_000
            }
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(connection.getInputStream(), digest).use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            check(HexFormat.of().formatHex(digest.digest()) == sha256.get()) { "Wake model checksum mismatch." }
            temporary.copyTo(target, overwrite = true)
            license.get().asFile.copyTo(outputDirectory.file("vosk-LICENSE.txt").get().asFile, overwrite = true)
        } finally {
            temporary.delete()
        }
    }
}

val bundleWakeModel by tasks.registering(BundleWakeModel::class) {
    archiveName.set("vosk-model-small-en-us-0.15.zip")
    sha256.set("30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498")
    license.set(rootProject.layout.projectDirectory.file("LICENSE"))
    outputDirectory.set(layout.buildDirectory.dir("bundled-wake-model"))
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundleDriver, BundleCompanionDriver::outputDirectory)
    variant.sources.assets?.addGeneratedSourceDirectory(bundleWakeModel, BundleWakeModel::outputDirectory)
}
