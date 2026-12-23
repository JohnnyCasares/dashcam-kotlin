import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    android {
        namespace = "dev.dashcam.poc.data"
        compileSdk { version = release(libs.versions.compileSdk.get().toInt()) }
        minSdk = libs.versions.minSdk.get().toInt()
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        androidMain.dependencies {
            implementation(project(":domain"))
            implementation(libs.coroutines.android)
            implementation(libs.activity)
            implementation(libs.camera.camera2)
            implementation(libs.camera.lifecycle)
            // SurfaceRequest and VideoCapture types are visible to the composition root.
            api(libs.camera.video)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
        }
    }
}
