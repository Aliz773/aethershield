plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Pin the full resolved graph, including transitives, not only the direct versions in the
// catalog. `./gradlew :app:dependencies --write-locks` updates app/gradle.lockfile.
dependencyLocking {
    lockAllConfigurations()
}

android {
    namespace = "com.aethershield"
    compileSdk {
        version = release(37)
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        // The two known false positives are suppressed in the manifest and the tile service,
        // so any new error must fail the build instead of being hidden in a warning list.
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = true
        // x86_64 was removed on purpose (see ndk.abiFilters); ChromeOS is not supported.
        disable += "ChromeOsAbiSupport"
        // These checks query the network for newer versions. They are not code defects, and
        // letting them fail a release means an unrelated library publishing overnight can
        // block a build that is otherwise ready.
        disable += "AndroidGradlePluginVersion"
        disable += "GradleDependency"
        disable += "NewerVersionAvailable"
    }

    defaultConfig {
        applicationId = "com.aethershield"
        minSdk = 29
        targetSdk = 37
        versionCode = 6
        versionName = "1.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // x86_64 was dropped: its bundled psiphon library is not aligned for 16 KB pages
            // and fails to load on Android 15+ devices/emulators with 16 KB pages.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Both remaining ABIs have a matching aether / psiphon / hev build. There is no x86
    // (32-bit Intel) core, and x86_64 is deliberately excluded for the alignment reason above.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // Signing is all-or-nothing. A partial set of variables is a configuration error, not a
    // reason to silently publish an unsigned APK.
    val signingNames = listOf(
        "AETHER_KEYSTORE_PATH",
        "AETHER_KEYSTORE_PASSWORD",
        "AETHER_KEY_ALIAS",
        "AETHER_KEY_PASSWORD",
    )
    val signingEnv = signingNames.map { System.getenv(it) }
    val signingConfigured = signingEnv.all { !it.isNullOrBlank() }
    if (signingEnv.any { !it.isNullOrBlank() } && !signingConfigured) {
        throw GradleException(
            "Incomplete release signing configuration. Set all of: ${signingNames.joinToString()}"
        )
    }

    signingConfigs {
        if (signingConfigured) {
            create("release") {
                storeFile = file(signingEnv[0]!!)
                storePassword = signingEnv[1]
                keyAlias = signingEnv[2]
                keyPassword = signingEnv[3]
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/main/keepRules/rules.keep",
            )
            if (signingConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.gson) {
        // Compile-time annotations only; excluding them keeps the build usable offline and
        // trims a jar that never reaches the APK.
        exclude(group = "com.google.errorprone")
    }
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}