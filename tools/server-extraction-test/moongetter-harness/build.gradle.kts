plugins {
    kotlin("jvm") version "2.2.21"
    application
}

repositories {
    mavenCentral()
}

dependencies {
    // MoonGetter coordinates + JVM wiring per the library README
    // (https://github.com/darkryh/MoonGetter). Keep all artifacts aligned.
    val moonGetterVersion = "2.0.0-beta02"
    implementation("io.github.darkryh.moongetter:moongetter-core:$moonGetterVersion")
    implementation("io.github.darkryh.moongetter:moongetter-server-bundle:$moonGetterVersion")
    implementation("io.github.darkryh.moongetter:moongetter-client-ktor:$moonGetterVersion")
    implementation("io.github.darkryh.moongetter:moongetter-client-cookie-managment:$moonGetterVersion")
    implementation("io.github.darkryh.moongetter:moongetter-client-trustmanager:$moonGetterVersion")
    implementation("io.ktor:ktor-client-okhttp:3.6.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}

application {
    mainClass.set("MainKt")
}

kotlin {
    jvmToolchain(17)
}

// MoonGetter 2.0.0-beta02 artifacts carry Kotlin metadata 2.4.0 while the
// 2.4.0 Gradle plugin is not resolvable; skip the metadata version check
// (the APIs used here are stable across the two versions).
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}
