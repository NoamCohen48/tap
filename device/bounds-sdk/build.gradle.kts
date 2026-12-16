plugins {
    id("com.android.library")
    `maven-publish`
}

android {
    namespace = "io.github.noamcohen48.tap.bounds"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

android.publishing {
    singleVariant("release") { withSourcesJar() }
}

afterEvaluate {
    publishing.publications.create<MavenPublication>("release") {
        artifactId = "tap-bounds-sdk"
        from(components["release"])
        pom {
            name.set("tap-bounds-sdk")
            description.set("Debug-only in-app View bounds recording for Tap")
        }
    }
}
