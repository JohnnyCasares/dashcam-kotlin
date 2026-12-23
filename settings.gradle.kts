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

rootProject.name = "DashCam"
include(":domain", ":data", ":presentation", ":androidApp")

// An optional extra section of Settings for the debug build, from a folder outside this one. See README.md.
val localProperties = java.util.Properties().apply {
    rootDir.resolve("local.properties").takeIf(File::isFile)?.inputStream()?.use(::load)
}
localProperties.getProperty("dashcam.extras")?.let { apply(from = File(it, "extras.settings.gradle.kts")) }
