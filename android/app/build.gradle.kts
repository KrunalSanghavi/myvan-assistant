plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.krunalsanghavi.myvan"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.krunalsanghavi.myvan"
        minSdk = 33 // Android 13: the dedicated van phone (#85)
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    // Test builds from main are signed with one fixed key (GitHub secrets), so each one installs over the last.
    // Elsewhere (local builds, pull requests) the usual per-machine debug key is used.
    val testKeystore = System.getenv("MYVAN_TEST_KEYSTORE")
    if (testKeystore != null) {
        signingConfigs.create("test") {
            storeFile = file(testKeystore)
            storeType = "pkcs12"
            storePassword = System.getenv("MYVAN_TEST_KEYSTORE_PASSWORD")
            keyAlias = "myvan-test"
            keyPassword = System.getenv("MYVAN_TEST_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("test")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint {
        abortOnError = true
        warningsAsErrors = false
        // Version bumps come through Dependabot, not lint.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    // The demo van (:core:testing) stays for "Try the demo van"; real drives go over :core:bluetooth.
    implementation(project(":core:testing"))
    implementation(project(":core:obd"))
    implementation(project(":core:data"))
    implementation(project(":core:bluetooth"))
    implementation(project(":service:logger"))
    implementation(project(":core:sync"))
    implementation(project(":feature:home"))
    implementation(project(":feature:drives"))
    implementation(project(":feature:settings"))
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
}
