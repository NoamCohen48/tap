plugins {
    id("com.android.library")
}

/*
 * The commands that find, read and touch what is on the screen, over the small `Screen` interface. It
 * knows neither instrumentation nor UiAutomator, so an accessibility service can run them too:
 * `:device:driver:core` implements `Screen` for the test driver, Ask Tap (`:host:companion`) for its service.
 */
android {
    namespace = "io.github.noamcohen48.tap.driver.screen"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // PointerGestures' timing and points use SystemClock and Point, which only throw in JVM tests otherwise.
    testOptions { unitTests.isReturnDefaultValues = true }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    api(project(":contracts:protocol"))
    api(project(":device:driver:command-engine"))

    testImplementation(libs.junit4)
}
