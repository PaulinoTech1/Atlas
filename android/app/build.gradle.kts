plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "dev.paulinotech.atlas"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.paulinotech.atlas"
        minSdk = 31
        targetSdk = 37
        val previewVersion = "0.7.0-preview"
        versionCode = 3
        versionName = previewVersion
        resValue("string", "atlas_version", previewVersion)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
    }

    androidResources { noCompress += "tflite" }
    packaging { jniLibs { useLegacyPackaging = true } }

    signingConfigs {
        // Phase 4 APK signing key protection: reads release signing credentials exclusively from
        // environment variables (zero secrets in VCS or gradle.properties). Falls back to unsigned
        // release APK locally when ATLAS_KEYSTORE_PATH is unset.
        val ksPath = System.getenv("ATLAS_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank() && file(ksPath).isFile) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("ATLAS_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("ATLAS_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("ATLAS_KEY_PASSWORD").orEmpty()
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        resValues = true
    }
    testOptions {
        // Robolectric screenshot tests (Roborazzi) need merged Android resources on the JVM.
        unitTests.isIncludeAndroidResources = true
        // Each instrumented test runs in its own process, so a scan, socket or coroutine left by
        // one test cannot change the next one's result. clearPackageData stays off: it would
        // revoke the runtime permissions the opt-in hardware tests rely on.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
}

roborazzi {
    // Reference images live in the repository so `verifyRoborazziDebug` can detect UI regressions.
    outputDir.set(file("src/test/screenshots"))
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    // Tensor G5 (buenos_b0) TPU + LiteRT CPU fallback for on-device RF intelligence
    implementation("com.google.ai.edge.litert:litert:2.3.2") {
        exclude(group = "androidx.fragment", module = "fragment")
    }
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.2") {
        exclude(group = "androidx.fragment", module = "fragment")
    }
    // Pure-Java QR / Barcode encoder & decoder (zero native libs, zero transitive AndroidX; 3.5.4 adds RGBLuminanceSource bounds checks)
    implementation("com.google.zxing:core:3.5.4")
    // Bundled offline on-device Latin OCR for Optical Asset Intelligence (zero cloud calls)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // 16 KB page-aligned SQLCipher AES-256 full-database encryption for Room telemetry (key sealed in Titan M2)
    implementation("net.zetetic:sqlcipher-android:4.20.0@aar")
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Remediate CVE-2026-102554 / GHSA-xxph-c9ww-hj94 (HIGH): uncontrolled memory allocation in Guava deserialization pulled transitively by litert-api:2.3.2")
        }
    }
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.androidx.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Deterministic, reproducible archive packaging for verifiable builds
tasks.withType<org.gradle.api.tasks.bundling.AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Static analysis (detekt 2.x: the 1.23 line cannot run on the JDK 25 toolchain this project uses).
// The baseline records findings that predate detekt so CI fails only on new ones; shrink it over
// time with `./gradlew :app:detektBaseline` after fixing entries.
detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = file("detekt-baseline.xml")
    source.setFrom("src/main/java", "src/test/java", "src/androidTest/java")
}
tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    reports {
        html.required.set(true)
        sarif.required.set(true)
    }
}
