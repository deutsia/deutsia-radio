import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("androidx.room")
}

android {
    namespace = "com.opensource.i2pradio"
    // Compose 1.13 needs the 37.1 APIs. This does not change behaviour; targetSdk does.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.opensource.i2pradio"
        minSdk = 24
        targetSdk = 34
        versionCode = 10902
        versionName = "1.9.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Load keystore properties
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties()
    if (keystorePropertiesFile.exists()) {
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        debug {
            // Installs beside the real app and never touches its stations. The name is in the debug manifest.
            applicationIdSuffix = ".test"
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    // Only the app's own languages. With the others of the libraries, Android picks a language
    // the app does not have, and never looks at the next one in the user's list.
    androidResources {
        localeFilters += listOf(
            "en", "ar", "de", "es", "fa", "fr", "hi", "in", "it", "ja", "ko", "my", "pt", "ru", "tr", "uk", "vi", "zh",
            // Regional texts of the libraries. Not zh-rTW and zh-rHK, the app has no traditional Chinese.
            "es-rUS", "b+es+419", "fr-rCA", "pt-rBR", "pt-rPT", "zh-rCN"
        )
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    // Google's encrypted dependency list in the signing block; F-Droid's scanner rejects it
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        disable += "NullSafeMutableLiveData"
    }
}

room {
    // One file per database version, for the migration tests. Commit them, never change an old one.
    schemaDirectory("$projectDir/schemas")
}

// Writes down in gradle.lockfile what the published app is made of, so that scanners can read it. See CONTRIBUTING.md.
configurations.matching { it.name == "releaseRuntimeClasspath" }.configureEach {
    resolutionStrategy.activateDependencyLocking()
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")

    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.2.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.2.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.2.1")
    implementation("androidx.media3:media3-session:1.2.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Streaming JSON parsing for the offline Radio Browser catalog fallback
    implementation("com.google.code.gson:gson:2.11.0")

    // Coroutines for async operations
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")

    // Navigation for tabs
    implementation("androidx.navigation:navigation-fragment-ktx:2.9.6")
    implementation("androidx.navigation:navigation-ui-ktx:2.9.6")

    // Room for saving radios
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")  // IMPORTANT: Room annotation processor

    // Coil for image loading
    implementation("io.coil-kt:coil:2.7.0")
    // The base artifact has no singleton loader, so Compose code must pass the one that knows the route
    implementation("io.coil-kt:coil-compose-base:2.7.0")

    // Compose with Material 3
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.runtime:runtime-livedata")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.graphics:graphics-shapes:1.1.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // ViewPager2 for tabs
    implementation("androidx.viewpager2:viewpager2:1.1.0")

    // SwipeRefreshLayout for pull-to-refresh
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Lifecycle
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.10.0")
    implementation("androidx.media:media:1.7.0")

    // EncryptedSharedPreferences, for the settings of versions up to 1.8.1, the proxy logins and the scheduled recordings
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Biometric authentication
    // Not older: 1.1.0 finds no sensor before Android 10 together with the present androidx.core
    implementation("androidx.biometric:biometric:1.4.0")

    // SQLCipher for database encryption
    implementation("net.zetetic:sqlcipher-android:4.22.0")
    // Argon2id, which makes guessing passwords slow
    implementation("com.lambdapioneer.argon2kt:argon2kt:1.6.0")
    implementation("androidx.sqlite:sqlite-ktx:2.6.2")
    androidTestImplementation("androidx.room:room-testing:2.8.4")
    // What room-testing needs. Tests get the version of the app, where Navigation brings an older one.
    debugRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")

    // Test dependencies
    testImplementation("io.mockk:mockk:1.14.7")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // To compare with, for Argon2id and PBKDF2
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // Android's own org.json is only a stub in unit tests
    testImplementation("org.json:json:20240303")
}
