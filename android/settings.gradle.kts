pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "myvan"
include(
    ":app",
    ":core:model", ":core:obd", ":core:testing", ":core:domain", ":core:data", ":core:bluetooth", ":core:sync",
    ":service:logger",
    ":feature:home", ":feature:drives", ":feature:settings",
)
