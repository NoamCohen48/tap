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
}

dependencies {
    // The phone hosts a local Tap session. Reuse the host's authenticated driver client.
    implementation(project(":host:core"))
    implementation(libs.coroutines.android)
    implementation(libs.wadb)
    implementation(libs.okhttp)
    implementation(libs.openai)
    testImplementation(libs.junit4)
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

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundleDriver, BundleCompanionDriver::outputDirectory)
}
