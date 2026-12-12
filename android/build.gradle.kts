plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Module rules (docs/android-architecture.md, section A), checked on every build.
// :core:model, :core:obd and :core:domain stay pure Kotlin; only the listed modules may use :core:obd.
// Features never use each other, :core:obd or :core:bluetooth: they see the van through :core:domain.
val obdUsers = setOf(":app", ":core:testing", ":core:bluetooth", ":service:logger")
val pureKotlin = setOf(":core:model", ":core:obd", ":core:domain")
val hiddenFromFeatures = setOf(":core:obd", ":core:bluetooth", ":service:logger", ":core:testing")
subprojects {
    afterEvaluate {
        if (path in pureKotlin && plugins.hasPlugin("com.android.base")) {
            throw GradleException("$path must stay a pure Kotlin/JVM module")
        }
        configurations.filter { !it.name.startsWith("test") }.forEach { c ->
            c.dependencies.withType<ProjectDependency>().forEach { d ->
                if (d.path == ":core:obd" && path !in obdUsers) {
                    throw GradleException("$path must not depend on :core:obd (see docs/android-architecture.md, section A)")
                }
                if (path.startsWith(":feature:") && (d.path in hiddenFromFeatures || d.path.startsWith(":feature:"))) {
                    throw GradleException("$path must not depend on ${d.path} (see docs/android-architecture.md, section A)")
                }
                if (path in pureKotlin && d.path !in pureKotlin) {
                    throw GradleException("$path may only depend on pure Kotlin modules, not ${d.path}")
                }
            }
        }
    }
}
