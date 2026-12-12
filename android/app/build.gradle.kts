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
        // CI numbers each build, so a test build shows which one it is (Settings, and Android's app info).
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        val sha = System.getenv("GITHUB_SHA")?.take(7)
        versionCode = run ?: 1
        versionName = if (run != null) "0.1.$run" + (sha?.let { " ($it)" } ?: "") else "0.1-local"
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
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.serialization.json)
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

/**
 * The Garage (section 5) is the web app itself: index.html and what it loads are copied from the repository
 * root into the APK's assets at build time, so the two can never drift apart.
 */
abstract class CopyGarage : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("garage")
        out.deleteRecursively()
        out.mkdirs()
        for (f in sources.files) {
            if (f.isDirectory) f.copyRecursively(out.resolve(f.name), overwrite = true) else f.copyTo(out.resolve(f.name), overwrite = true)
        }
    }
}

val copyGarage = tasks.register<CopyGarage>("copyGarage") {
    val web = rootProject.layout.projectDirectory.dir("..")
    sources.from(web.file("index.html"), web.file("manifest.json"), web.file("icon-192.png"), web.file("icon-512.png"), web.dir("fonts"))
}

androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(copyGarage, CopyGarage::outputDir) }
}
