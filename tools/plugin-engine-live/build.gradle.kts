plugins {
    kotlin("jvm") version "2.2.21"
    kotlin("plugin.serialization") version "2.2.21"
    application
}

repositories {
    mavenCentral()
}

configurations.configureEach {
    resolutionStrategy {
        force("com.squareup.okhttp3:okhttp:4.12.0")
    }
}

dependencies {
    // Same versions the app uses (nova-tv/android/gradle/libs.versions.toml),
    // minus Android-only artifacts: the copied app sources here are the
    // pure-JVM finder/plugin/http layer only.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // WebsiteFinder parses one search format with org.json inside a
    // runCatching; the reference implementation matches Android's
    // API for this use (and failures degrade identically).
    implementation("org.json:json:20240303")
    // §58: ServerPlaybackEngine is registry-backed now (MoonGetter
    // stage deleted); the Streamflix corpus needs Jsoup (document
    // parsing) and Rhino (AADecoder's JS eval fallback) explicitly.
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.mozilla:rhino:1.7.15")
}

application {
    mainClass.set("MainKt")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
    }
}
