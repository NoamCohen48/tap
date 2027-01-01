plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.noamcohen48.tap.companion"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.noamcohen48.tap.companion"
        minSdk = 30
        targetSdk = 36
        versionName = project.version.toString()
        versionCode = versionName!!.substringBefore('-').split('.').map { it.toInt() }
            .let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }
    }

    buildFeatures { aidl = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // The phone hosts a local Tap session. Reuse the host's authenticated driver client.
    implementation(project(":host:core"))
    implementation(libs.coroutines.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    testImplementation(libs.junit4)
}
