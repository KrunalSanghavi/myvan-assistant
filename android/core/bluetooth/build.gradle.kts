plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.krunalsanghavi.myvan.core.bluetooth"
    compileSdk = 35
    defaultConfig { minSdk = 33 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:obd"))
    implementation(libs.kotlinx.coroutines.android)
}
