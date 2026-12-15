import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI passes these in. Without them the release APK is signed with the debug key.
val keystorePath: String? = System.getenv("RS_KEYSTORE_PATH")
val buildNumber: Int = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "app.reelsaver"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.reelsaver"
        minSdk = 29
        targetSdk = 35
        versionCode = buildNumber
        versionName = "2.0.$buildNumber"

        // yt-dlp's Python and ffmpeg are native programs; ship only the 64-bit ARM ones (every recent phone)
        // to keep the APK size down.
        ndk {
            abiFilters += listOfNotNull("arm64-v8a", findProperty("extraAbi") as String?) // extraAbi: for the emulator test
        }
    }

    packaging {
        jniLibs {
            // youtubedl-android runs libpython.so / libffmpeg.so as programs, so they must be extracted on install.
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        create("release") {
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RS_KEY_ALIAS") ?: "reelsaver"
                keyPassword = System.getenv("RS_KEYSTORE_PASSWORD")
                storeType = "pkcs12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystorePath != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.all {
            it.testLogging {
                events("passed", "failed", "skipped")
                showStandardStreams = true
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // YouTube: yt-dlp on the phone (Python 3.12, ffmpeg 7.1, QuickJS), github.com/yausername/youtubedl-android
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814") // real org.json for JVM tests (Android's is a stub there)
}
