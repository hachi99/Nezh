plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.hachicorp.nezh"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.hachicorp.nezh"
        minSdk = 23
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Each instrumented test starts without a saved playback session (see PlaybackSessionIsolation).
        testInstrumentationRunnerArguments["listener"] = "com.hachicorp.nezh.playback.PlaybackSessionIsolation"
    }

    // Nezh is in English (default) and Spanish. Only these languages are packaged, also from the
    // libraries (Media3's notification, Compose's built-in accessibility texts...), so with any
    // other system language every text falls back to English instead of mixing languages.
    androidResources {
        localeFilters += listOf("en", "es")
    }

    buildTypes {
        release {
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
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.guava)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// Room schemas are exported to app/schemas and versioned in Git. A plain string argument is used:
// a CommandLineArgumentProvider declared in this script is captured with the script object and
// breaks the configuration cache (org.gradle.configuration-cache=true in gradle.properties).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
