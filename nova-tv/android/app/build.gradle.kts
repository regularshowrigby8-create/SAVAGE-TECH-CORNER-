// Module build file: structure after Drjacky/MVVMTemplate (MIT), dependencies
// chosen from nova-tv's own imports rather than copied wholesale.
//
// The rule applied here: every dependency below is there because some .kt file
// under src/ imports it. Anything nova-tv does not import is absent, which is
// how a build file stays honest instead of accumulating cargo.
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.nova.tv"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.nova.tv"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 505
        versionName = "3.32.0-continuous-mirror-harvesters"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Store NVPK binary source packs uncompressed so AssetFileDescriptor + mmap works with zero heap copy.
    androidResources {
        noCompress += "pack"
    }

    /**
     * Signing.
     *
     * An unsigned release APK cannot be installed, so a build that produces one
     * is not finished. A keystore is never committed -- a private key in a public
     * repository is a permanent leak, and replacing it forces every install to be
     * uninstalled first -- so the key is supplied by the environment, or derived
     * on first use.
     *
     * This is a reproducible development key, not a publishable one. It has a
     * well-known password by design, which is exactly why
     * `docs/BUILD-STATUS.md` lists "replace this before publishing" as an
     * outstanding item.
     *
     * Generating it lazily matters: a signing config is evaluated at
     * *configuration* time, so generating eagerly would create a keystore on
     * every Gradle sync and on every IDE import, for builds that never sign
     * anything.
     */
    val keystoreDir = layout.projectDirectory.dir("../keystore").asFile
    val keystoreFile = File(keystoreDir, "nova-release.jks")
    val keystoreProps = Properties().apply {
        val f = File(keystoreDir, "keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val storePass = System.getenv("NOVA_KEYSTORE_PASSWORD")
        ?: keystoreProps.getProperty("storePassword")
        ?: "nova-development-key"
    val keyAlias = System.getenv("NOVA_KEY_ALIAS")
        ?: keystoreProps.getProperty("keyAlias")
        ?: "nova"

    signingConfigs {
        create("release") {
            storeFile = keystoreFile
            storePassword = storePass
            this.keyAlias = keyAlias
            keyPassword = storePass
        }
    }

    /**
     * Generate the development key before the artefact that needs it.
     *
     * `doFirst` was the wrong hook: AGP validates and consumes the signing
     * config during task execution setup, so a key created inside `doFirst` on
     * `assembleRelease` can arrive after the packaging step has already decided
     * the file is missing.
     *
     * This task is a hard dependency of packaging instead, and it is a no-op
     * when the key already exists.
     */
    val ensureKeystore = tasks.register("ensureNovaKeystore") {
        description = "Create the reproducible development release keystore if absent."
        onlyIf { !keystoreFile.exists() }
        doLast {
            keystoreDir.mkdirs()
            val keytool = File(System.getProperty("java.home"), "bin/keytool")
            check(keytool.exists()) { "keytool not found at $keytool" }
            providers.exec {
                commandLine(
                    keytool.absolutePath, "-genkeypair",
                    "-keystore", keystoreFile.absolutePath,
                    "-storepass", storePass,
                    "-keypass", storePass,
                    "-alias", keyAlias,
                    "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "10000",
                    "-dname", "CN=Nova TV, OU=Development, O=nova-tv, C=ZA",
                )
            }.result.get()
            logger.lifecycle("nova: generated development keystore at $keystoreFile")
        }
    }

    // Flavored tasks are named packageTvRelease / validateSigningMobileRelease,
    // so matching the unflavored names never wired the keystore generator and
    // the mobile release failed in CI with "Keystore file not found".
    tasks.matching {
        (it.name.startsWith("package") && it.name.endsWith("Release")) ||
            (it.name.startsWith("validateSigning") && it.name.endsWith("Release"))
    }.configureEach {
        dependsOn(ensureKeystore)
    }

    /**
     * Two form factors, one codebase. Everything under src/main (catalogue,
     * finders, server pool, player engine, view model) is shared; only the
     * shell differs. `tv` keeps the D-pad UI in src/main + src/tv; `mobile`
     * adds a touch UI in src/mobile. Different application ids, so both can
     * be installed on one device.
     */
    flavorDimensions += "device"
    productFlavors {
        create("tv") {
            dimension = "device"
            applicationId = "dev.nova.tv"
        }
        create("mobile") {
            dimension = "device"
            applicationId = "dev.nova.mobile"
            versionNameSuffix = "-mobile"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = true
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    /**
     * Point lint at app/lint.xml, which currently holds one entry: the crashing
     * `NullSafeMutableLiveData` detector (a known AGP 8.7.x / lifecycle lint-jar
     * mismatch). Without this file `assembleRelease` cannot complete, because
     * `lintVitalRelease` runs as part of it and dies inside that detector.
     */
    lint {
        lintConfig = file("lint.xml")
        // Vital lint must still gate the release build; only the broken detector
        // is exempted, and only in lint.xml where the reason is recorded.
        checkReleaseBuilds = true
        abortOnError = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.testLogging {
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showStackTraces = true
                showCauses = true
            }
        }
    }
}

// JVM target is set through compileOptions above; on AGP 8.5 the Kotlin compiler
// follows javaTarget automatically. An explicit `kotlin { compilerOptions {} }`
// block is a newer-AGP idiom and is deliberately not used.

// R8 full mode is the default on AGP 8+. The release build has never been
// compiled here, and shrinking is where a schema-based app breaks first: a
// renamed serializer is a runtime crash, not a compile error. That is why
// proguard-rules.pro keeps the serialization plumbing explicitly.

// MoonGetter 2.0.0-beta02 artifacts carry Kotlin metadata 2.4.0; the app
// compiles with Kotlin 2.0.21, so skip the metadata version check (the
// APIs used are stable across versions — same wiring as moongetter-harness).
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

// Ktor 3.6 (via MoonGetter's client) pulls OkHttp 5.5, whose AAR demands
// compileSdk 37 - past what AGP 8.13 / this app (35) support. The app's
// media stack is built on OkHttp 4.12; pin it everywhere (Ktor's OkHttp
// engine uses the stable 4.x-era API surface).
configurations.configureEach {
    resolutionStrategy {
        force("com.squareup.okhttp3:okhttp:4.12.0")
        dependencySubstitution {
            substitute(module("com.squareup.okhttp3:okhttp-android"))
                .using(module("com.squareup.okhttp3:okhttp:4.12.0"))
        }
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Compose — imported by ui/, screens/, player/
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    // Rail and button icons (Home, Search, Play...). Vector paths, no image assets.
    implementation(libs.compose.material.icons)
    implementation(libs.compose.animation)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // Android TV — the form factor this app targets
    implementation(libs.tv.material)

    // Activity + lifecycle (collectAsStateWithLifecycle, viewModelScope)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    // Media3 — NovaPlayer and the imported ARVIO engine (player/engine).
    // HLS and DASH were missing entirely: every .m3u8 / .mpd stream the
    // detail screen offered failed with "container unsupported".
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    // OkHttp data source: the only way addon request headers reach the server.
    implementation(libs.media3.okhttp)
    // ARVIO's software fallback for audio codecs the TV cannot decode (DTS, TrueHD...)
    // is NOT pulled in: nothing imports the FFmpeg decoder, so the dependency
    // only added resolution risk and APK bulk.

    // Poster and backdrop artwork.
    implementation(libs.coil.compose)

    // Networking + JSON — HttpClient.kt uses OkHttp, Models.kt uses serialization
    implementation(libs.okhttp)
    implementation(libs.okhttp.doh)
    // Conscrypt (BoringSSL TLS 1.3 parity — Flixclusive / Streamflix / Nuvio stack)
    implementation(libs.conscrypt)
    // §58: Streamflix extractor corpus (Jsoup document parsing, Rhino AADecoder).
    implementation(libs.jsoup)
    implementation(libs.rhino)
    // §50 server playback engine (MoonGetter, MIT): embed-host extraction
    // for native-server sources, wired through ServerPlaybackEngine.
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // Unit tests — finder rules, navigation, failover and URL guards on the JVM
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
