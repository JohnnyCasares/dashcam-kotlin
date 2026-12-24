import com.android.build.api.artifact.SingleArtifact
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun propertiesFrom(file: File) = Properties().apply { if (file.isFile) file.inputStream().use(::load) }

// The release key stays outside the project; local.properties says where. Without it, builds use the debug key.
val signing = propertiesFrom(rootProject.file("local.properties")).getProperty("dashcam.signing")
    ?.let { propertiesFrom(File(it)) }

/** Phones know the app by this name, so it can never change again. The packages in the code have another one. */
val APPLICATION_ID = "com.kasahiro.colmena"

/** An optional extension of the app, only for the debug build. */
val extras = findProject(":extras")

android {
    namespace = "dev.dashcam.poc"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) }

    defaultConfig {
        applicationId = APPLICATION_ID
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 10
        versionName = "6.1"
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

    sourceSets {
        getByName("release").kotlin.directories += "src/plain/kotlin"
        if (extras == null) getByName("debug").kotlin.directories += "src/plain/kotlin"
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":presentation"))
    if (extras != null) debugImplementation(extras)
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

/** Stops a release that can do more, or contains more code, than the lists below allow. */
abstract class CheckRelease : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    /** With another one it would be a new app, without the videos of the old one. */
    @get:Input
    abstract val expectedId: Property<String>

    @get:Input
    abstract val projects: SetProperty<String>

    @get:Input
    abstract val libraryGroups: SetProperty<String>

    /** Libraries that are only files, and so have no name to compare. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val localLibraries: ConfigurableFileCollection

    @get:Input
    abstract val allowedPermissions: SetProperty<String>

    /** What other apps can open or call. */
    @get:Input
    abstract val allowedExports: SetProperty<String>

    @get:Input
    abstract val allowedProjects: SetProperty<String>

    /** Each stands for the groups below it too. */
    @get:Input
    abstract val allowedGroups: SetProperty<String>

    @TaskAction
    fun check() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest.get().asFile).documentElement
        val nodes = root.getElementsByTagName("*")
        val elements = (0 until nodes.length).map { nodes.item(it) as Element }
        fun namesOf(filter: (Element) -> Boolean) = elements.filter(filter).map { it.getAttribute("android:name") }.toSet()
        val permissions = namesOf { it.tagName.startsWith("uses-permission") }
        val exports = namesOf { it.getAttribute("android:exported") == "true" }
        val network = listOf("android:networkSecurityConfig", "android:usesCleartextTraffic")
            .filter { attribute -> elements.any { it.hasAttribute(attribute) } }
        val unknown = projects.get() - allowedProjects.get() + libraryGroups.get().filterNot { group ->
            allowedGroups.get().any { group == it || group.startsWith("$it.") }
        }
        val problems = mapOf(
            "another app" to setOf(root.getAttribute("package")) - expectedId.get(),
            "new permissions" to permissions - allowedPermissions.get(),
            "missing permissions" to allowedPermissions.get() - permissions,
            "open to other apps" to exports - allowedExports.get(),
            "network settings" to network,
            "code" to unknown + localLibraries.map { it.name },
        ).filterValues { it.isNotEmpty() }
        if (problems.isNotEmpty()) throw GradleException("The release is not as expected: $problems")
    }
}

/**
 * Java 21 gave its lists methods like removeFirst, and Android has them only since version 15. Kotlin prefers
 * them to its own functions of the same name, so harmless code compiles, passes every test on a computer, and
 * ends the app on older phones.
 */
abstract class CheckCalls : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apks: DirectoryProperty

    @TaskAction
    fun check() {
        val files = apks.get().asFile.walk().filter { it.extension == "apk" }.toList()
        val methods = files.flatMap { apk ->
            ZipFile(apk).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".dex") }
                    .flatMap { methodsIn(zip.getInputStream(it).readBytes()) }.toList()
            }
        }
        if (methods.isEmpty()) throw GradleException("There is no code to check in ${apks.get()}")
        val missing = methods.filter { (type, name) -> isNewInAndroid15(type, name) }.distinct()
        if (missing.isNotEmpty()) throw GradleException("Older phones do not have ${missing.map { (type, name) -> "$type.$name" }}")
    }

    private fun isNewInAndroid15(type: String, name: String): Boolean {
        if (!type.startsWith("Ljava/util/")) return false
        // Those for both ends of a list are old in the classes that were made for that.
        val isOld = type.endsWith("Deque;") || type == "Ljava/util/LinkedList;"
        return if (name == "reversed") type != "Ljava/util/Comparator;" else name in ENDS && !isOld
    }

    /** Every method that the code defines or calls, as class and name. See the "Dalvik executable format". */
    private fun methodsIn(dex: ByteArray): Sequence<Pair<String, String>> {
        val data = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        fun string(index: Int): String {
            var start = data.getInt(data.getInt(STRINGS) + 4 * index)
            // First its length, in as many bytes as needed.
            while (dex[start] < 0) start++
            start++
            val end = (start until dex.size).first { dex[it] == 0.toByte() }
            return String(dex, start, end - start)
        }
        fun type(index: Int) = string(data.getInt(data.getInt(TYPES) + 4 * index))
        val methods = data.getInt(METHODS)
        return (0 until data.getInt(METHOD_COUNT)).asSequence().map {
            val method = methods + 8 * it
            type(data.getShort(method).toInt() and 0xffff) to string(data.getInt(method + 4))
        }
    }

    private companion object {
        val ENDS = setOf("removeFirst", "removeLast", "getFirst", "getLast", "addFirst", "addLast")
        const val STRINGS = 0x3c
        const val TYPES = 0x44
        const val METHOD_COUNT = 0x58
        const val METHODS = 0x5c
    }
}

/** Packaging comes before every way to install or share a release. */
val RELEASE_TASKS = setOf("packageRelease", "assembleRelease", "installRelease", "packageReleaseBundle", "bundleRelease")

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val checkCalls = tasks.register<CheckCalls>("check${name}Calls") {
            group = "verification"
            description = "Checks that the app calls nothing that older phones do not have."
            apks.set(variant.artifacts.get(SingleArtifact.APK))
        }
        tasks.configureEach {
            if (this.name in setOf("assemble$name", "bundle$name", "install$name")) dependsOn(checkCalls)
        }
    }
    onVariants(selector().withBuildType("release")) { variant ->
        val classpath = variant.runtimeConfiguration.incoming.resolutionResult
        val components = provider { classpath.allComponents.map { it.id } }
        val checkRelease = tasks.register<CheckRelease>("checkRelease") {
            group = "verification"
            description = "Checks what the release may do and what it contains."
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            expectedId.set(APPLICATION_ID)
            projects.set(components.map { it.filterIsInstance<ProjectComponentIdentifier>().map { id -> id.projectPath } })
            libraryGroups.set(components.map { it.filterIsInstance<ModuleComponentIdentifier>().map { id -> id.group } })
            localLibraries.from(
                variant.runtimeConfiguration.incoming.artifactView {
                    componentFilter { it !is ProjectComponentIdentifier && it !is ModuleComponentIdentifier }
                }.files,
            )
            allowedExports.set(
                listOf("dev.dashcam.poc.MainActivity", "androidx.profileinstaller.ProfileInstallReceiver"),
            )
            allowedPermissions.set(
                listOf(
                    // For the trip log, which is off until the user turns it on. Never in the background.
                    "android.permission.ACCESS_COARSE_LOCATION",
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_NETWORK_STATE", // of the video player
                    "android.permission.CAMERA",
                    "android.permission.FOREGROUND_SERVICE",
                    "android.permission.FOREGROUND_SERVICE_CAMERA",
                    "android.permission.FOREGROUND_SERVICE_LOCATION",
                    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
                    "android.permission.POST_NOTIFICATIONS",
                    "android.permission.RECORD_AUDIO",
                    "android.permission.WAKE_LOCK",
                ),
            )
            allowedPermissions.add(variant.applicationId.map { "$it.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" })
            allowedProjects.set(listOf(":androidApp", ":domain", ":data", ":presentation"))
            // The app works on the phone alone, so there is no library for networking here.
            allowedGroups.set(
                listOf(
                    "androidx", "org.jetbrains",
                    // What those two bring along.
                    "com.google.auto.value", "com.google.code.findbugs", "com.google.dagger", "com.google.errorprone",
                    "com.google.guava", "com.google.j2objc", "jakarta.inject", "javax.inject", "org.checkerframework",
                    "org.jspecify",
                ),
            )
        }
        tasks.configureEach {
            if (name in RELEASE_TASKS) dependsOn(checkRelease)
        }
    }
}
