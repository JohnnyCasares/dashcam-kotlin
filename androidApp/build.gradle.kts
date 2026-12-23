import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun propertiesFrom(file: File) = Properties().apply { if (file.isFile) file.inputStream().use(::load) }

// The release key stays outside the project; local.properties says where. Without it, builds use the debug key.
val signing = propertiesFrom(rootProject.file("local.properties")).getProperty("dashcam.signing")
    ?.let { propertiesFrom(File(it)) }

android {
    namespace = "dev.dashcam.poc"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) }

    defaultConfig {
        applicationId = "dev.dashcam.poc"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 7
        versionName = "5.0.1"
    }

    buildTypes {
        debug {
            // Installs beside the release, so testing never touches the videos of the app in daily use.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
        }
    }

    if (signing != null) {
        val releaseKey = signingConfigs.create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
        // The same key for every computer and build, so that updates always install over older versions.
        buildTypes.configureEach { signingConfig = releaseKey }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { buildConfig = true }
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":presentation"))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.coroutines.test)
}
