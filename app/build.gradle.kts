plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Release signing comes from outside the repository: environment variables, or Gradle properties
// with the same names in the user's own ~/.gradle/gradle.properties (never in this project's
// gradle.properties, which is versioned). Example with placeholder values:
//   NEZH_KEYSTORE_FILE=/absolute/path/outside/the/project/nezh-release.p12
//   NEZH_KEYSTORE_PASSWORD=<keystore password>
//   NEZH_KEY_ALIAS=nezh
//   NEZH_KEY_PASSWORD=<key password>
// With none of them the release APK is built unsigned (as in ordinary CI builds); with only some
// of them the build stops. A release is never signed with the debug key.
val releaseSigning = listOf("NEZH_KEYSTORE_FILE", "NEZH_KEYSTORE_PASSWORD", "NEZH_KEY_ALIAS", "NEZH_KEY_PASSWORD")
    .associateWith { providers.environmentVariable(it).orElse(providers.gradleProperty(it)).orNull.orEmpty() }
val missingReleaseSigning = releaseSigning.filterValues { it.isEmpty() }.keys
if (missingReleaseSigning.isNotEmpty() && missingReleaseSigning.size < releaseSigning.size) {
    throw GradleException("Release signing needs all of ${releaseSigning.keys}; missing: $missingReleaseSigning")
}

android {
    namespace = "com.nezhlabs.nezh"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.nezhlabs.nezh"
        minSdk = 23
        targetSdk = 37
        // Set in gradle.properties (nezh.versionCode, nezh.versionName), the only place to change them.
        versionCode = providers.gradleProperty("nezh.versionCode").get().toInt()
        versionName = providers.gradleProperty("nezh.versionName").get()

        // Fixed, not derived from the debug application ID, so the instrumentation command stays
        // com.nezhlabs.nezh.test/androidx.test.runner.AndroidJUnitRunner.
        testApplicationId = "com.nezhlabs.nezh.test"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Vector drawables stay XML on every API level: no build-time PNGs. The music placeholders
        // use android:fillType (API 24), for which the plugin would otherwise generate PNGs for API
        // 23 that Compose's vectorResource cannot read. Compose draws even-odd itself. No library added.
        vectorDrawables.useSupportLibrary = true
        // Each instrumented test starts without a saved playback session (see PlaybackSessionIsolation).
        testInstrumentationRunnerArguments["listener"] = "com.nezhlabs.nezh.playback.PlaybackSessionIsolation"
    }

    // Nezh is in English (default) and Spanish. Only these languages are packaged, also from the
    // libraries (Media3's notification, Compose's built-in accessibility texts...), so with any
    // other system language every text falls back to English instead of mixing languages.
    androidResources {
        localeFilters += listOf("en", "es")
    }

    signingConfigs {
        if (missingReleaseSigning.isEmpty()) {
            create("release") {
                val keystore = file(releaseSigning.getValue("NEZH_KEYSTORE_FILE"))
                if (!keystore.isFile) throw GradleException("NEZH_KEYSTORE_FILE is not a file: $keystore")
                if (keystore.canonicalPath.startsWith(rootDir.canonicalPath + File.separator)) {
                    throw GradleException("The release keystore must be kept outside the project directory")
                }
                storeFile = keystore
                storePassword = releaseSigning.getValue("NEZH_KEYSTORE_PASSWORD")
                keyAlias = releaseSigning.getValue("NEZH_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("NEZH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // A separate app (com.nezhlabs.nezh.debug, "Nezh Debug" from src/debug/res) that installs
        // beside the release one, with its own data, signed with the usual debug key.
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // Null (unsigned APK) without the release signing credentials above.
            signingConfig = signingConfigs.findByName("release")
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
    // Google Cast experiment (app/src/debug, castlab): debug builds only, never released.
    debugImplementation(libs.play.services.cast.framework)
}

// Room schemas are exported to app/schemas and versioned in Git. A plain string argument is used:
// a CommandLineArgumentProvider declared in this script is captured with the script object and
// breaks the configuration cache (org.gradle.configuration-cache=true in gradle.properties).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
