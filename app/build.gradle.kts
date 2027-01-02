import java.io.File
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val deskboxAbis = providers.gradleProperty("deskboxAbis")
    .orNull
    ?.split(',')
    ?.map(String::trim)
    ?.filter(String::isNotEmpty)
    ?.ifEmpty { null }
    ?: listOf("arm64-v8a")

android {
    namespace = "io.deskboxnt"
    compileSdk = 35
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.deskboxnt"
        minSdk = 31
        targetSdk = 35
        versionCode = 8
        versionName = "0.5.2-desktop-alpha3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += deskboxAbis
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20")
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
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
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-Xjvm-default=all")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // The NT core and the host drivers are packaged exactly as pinned: the build scripts strip their debug information.
            keepDebugSymbols += setOf(
                "**/libntcore.so",
                "**/libpntgpu.so",
                "**/libpntvk.so",
                "**/libpntvideo.so",
                "**/libpntsound.so",
            )
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui:1.7.6")
    implementation("androidx.compose.foundation:foundation:1.7.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

val verifyPhase3Payloads = tasks.register("verifyPhase3Payloads") {
    doLast {
        val ntcore = rootProject.file("app/src/main/jniLibs/arm64-v8a/libntcore.so")
        val guest = rootProject.file("app/src/main/assets/phase3/phase3-arm64.exe")
        val expectedNtcore = rootProject.file("native/ntcore/EXPECTED-ARM64.sha256").readText().trim()
        val expectedGuest = rootProject.file("phase3/guest/EXPECTED-ARM64.sha256").readText().trim()
        check(ntcore.isFile) { "Run tools/build_ntcore.sh before Gradle" }
        check(guest.isFile) { "Run tools/build_phase3_guest.sh before Gradle" }
        check(ntcore.sha256() == expectedNtcore) { "Generated libntcore.so does not match its pinned hash" }
        check(guest.sha256() == expectedGuest) { "Generated phase3-arm64.exe does not match its pinned hash" }
        fun verifyPinned(pins: String, directory: String, script: String) {
            rootProject.file(pins).readLines()
                .filter(String::isNotBlank)
                .forEach { line ->
                    val (hash, name) = line.trim().split(Regex("\\s+"), limit = 2)
                    val file = rootProject.file("$directory/$name")
                    check(file.isFile) { "Run $script before Gradle" }
                    check(file.sha256() == hash) { "Generated $name does not match its pinned hash" }
                }
        }
        verifyPinned("native/ntcore/EXPECTED-HOST-ARM64.sha256", "app/src/main/jniLibs/arm64-v8a", "tools/build_ntcore.sh")
        verifyPinned("native/guest/EXPECTED-SESSION.sha256", "app/src/main/assets/session", "tools/build_session_guests.sh")
    }
}

tasks.named("preBuild").configure {
    dependsOn(verifyPhase3Payloads)
}

val maxBaseApkBytes = 15L * 1024L * 1024L

tasks.register("verifyReleaseApkSize") {
    dependsOn("assembleRelease")
    doLast {
        val apks = fileTree(layout.buildDirectory.dir("outputs/apk/release")) {
            include("*.apk")
        }.files
        check(apks.isNotEmpty()) { "No release APK was produced" }
        apks.forEach { apk ->
            check(apk.length() < maxBaseApkBytes) {
                "${apk.name} is ${apk.length()} bytes; limit is $maxBaseApkBytes bytes"
            }
            println("APK size gate passed: ${apk.name} = ${apk.length()} bytes")
        }
    }
}
