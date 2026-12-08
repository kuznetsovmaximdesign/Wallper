import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.wallper.live"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.wallper.live"
        // HEVC Main10 4K decoding, foldables and modern wallpaper APIs: Android 10+.
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        // UI tests run against a fake catalog of generated videos (see androidTest).
        testInstrumentationRunner = "com.wallper.live.WallperTestRunner"
    }

    signingConfigs {
        // Personal-use signing key kept in the (private) repository so every CI build
        // installs as an update over the previous one. Override with env vars if needed.
        create("personal") {
            storeFile = rootProject.file(System.getenv("WALLPER_KEYSTORE") ?: "keystore/wallper.jks")
            storePassword = System.getenv("WALLPER_KEYSTORE_PASSWORD") ?: "wallper-local"
            keyAlias = System.getenv("WALLPER_KEY_ALIAS") ?: "wallper"
            keyPassword = System.getenv("WALLPER_KEY_PASSWORD") ?: "wallper-local"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("personal")
        }
        debug {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("personal")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Print every finding to the CI log, not just the first failure.
        textReport = true
        textOutput = file("stdout")
        explainIssues = false
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Material 3 Expressive components are still marked experimental.
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
    }
}

base {
    archivesName.set("wallper-${android.defaultConfig.versionName}")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    // Installs baseline-prof.txt on sideloaded builds too (no Play Store to do it).
    implementation(libs.androidx.profileinstaller)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.kotlinx.coroutines.android)
}
