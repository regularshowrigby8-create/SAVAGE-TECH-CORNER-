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
    // §50 ServerPlaybackEngine imports MoonGetter (same coordinates as
    // the app + moongetter-harness; metadata is 2.4.0, hence the
    // -Xskip-metadata-version-check compiler arg below).
    implementation("io.github.darkryh.moongetter:moongetter-core:2.0.0-beta02")
    implementation("io.github.darkryh.moongetter:moongetter-server-bundle:2.0.0-beta02")
    implementation("io.github.darkryh.moongetter:moongetter-client-ktor:2.0.0-beta02")
    implementation("io.github.darkryh.moongetter:moongetter-client-cookie-managment:2.0.0-beta02")
    implementation("io.github.darkryh.moongetter:moongetter-client-trustmanager:2.0.0-beta02")
    implementation("io.ktor:ktor-client-okhttp:3.6.0")
}

application {
    mainClass.set("MainKt")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}
