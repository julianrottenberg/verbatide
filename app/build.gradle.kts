import org.gradle.testing.jacoco.plugins.JacocoPlugin
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import java.util.Base64

private val BASE64_DECODER = Base64.getDecoder()

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Extra ABIs for local emulator builds only, e.g.
//   ./gradlew assembleDebug -Pverbatide.extraAbis=x86_64
// Release APKs stay arm64-only: every supported phone is arm64, and each extra
// ABI adds ~35 MB of onnxruntime.
val extraAbis: List<String> =
    (findProperty("verbatide.extraAbis") as String?)
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()

android {
    namespace = "com.julianrottenberg.verbatide"

    // APK file name: verbatide-vX.Y.Z.apk

    compileSdk = 37

    defaultConfig {
        applicationId = "com.julianrottenberg.verbatide"
        minSdk = 30
        targetSdk = 36
        versionCode = 50
        versionName = "0.14.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk { abiFilters += listOf("arm64-v8a") + extraAbis }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        // The keystore is never committed. CI supplies it via env vars; local
        // builds fall back to the default Android debug key.
        // Required CI secrets: ANDROID_KEYSTORE_BASE64, ANDROID_KEYSTORE_PASSWORD,
        // ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD.
        val ksB64 = System.getenv("ANDROID_KEYSTORE_BASE64")
        if (!ksB64.isNullOrBlank()) {
            val ksFile =
                layout.buildDirectory
                    .file("ci-keystore.p12")
                    .get()
                    .asFile
            ksFile.parentFile.mkdirs()
            ksFile.writeBytes(BASE64_DECODER.decode(ksB64))
            // Owner-only, and gone when the build JVM exits; the CI workflow
            // also deletes it in an always() step in case the JVM is killed.
            ksFile.setReadable(false, false)
            ksFile.setReadable(true, true)
            ksFile.deleteOnExit()
            create("ci") {
                storeFile = ksFile
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }
    buildTypes {
        release {
            // R8 shrinks Compose and the app to a fraction of the debug size and
            // removes the interpreter overhead of unused code. sherpa-onnx's JNI
            // layer looks classes and fields up by name, so proguard-rules.pro
            // keeps that package verbatim.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Production key only when CI provides it — local release builds
            // stay unsigned rather than falling back to the debug key.
            signingConfigs.findByName("ci")?.let { signingConfig = it }
        }
        debug {
            // Line and branch coverage of the JVM tests, on request:
            //   ./gradlew createDebugUnitTestCoverageReport -Pverbatide.coverage
            // Report: app/build/reports/coverage/test/debug/. CI prints the totals.
            enableUnitTestCoverage = providers.gradleProperty("verbatide.coverage").isPresent
        }
    }

    testOptions { unitTests { isIncludeAndroidResources = true } }

    lint {
        // Errors fail the build (CI runs lintDebug); warnings are reported.
        abortOnError = true
        checkReleaseBuilds = false
        disable +=
            setOf(
                // arm64-only on purpose: every supported phone is arm64 and
                // each extra ABI adds ~35 MB of onnxruntime.
                "ChromeOsAbiSupport",
                // Version checks need network and belong to dependency updates.
                "NewerVersionAvailable",
                "GradleDependency",
                "OldTargetApi",
                "AndroidGradlePluginVersion",
                // Style only (prefer KTX extension functions); not a defect.
                "UseKtx",
                // The adaptive icon must stay in mipmap-anydpi-v26 for AAPT.
                "ObsoleteSdkInt",
            )
    }
}

// Robolectric tests under test/.../robolectric only run when asked for:
//   ./gradlew testDebugUnitTest -Pverbatide.robolectric
// -Pverbatide.screenshots also runs the local visual-review renderer. Golden
// comparisons have their own task below so each screen gets a fresh JVM.
val robolectric =
    providers.gradleProperty("verbatide.robolectric").isPresent ||
        providers.gradleProperty("verbatide.screenshots").isPresent

// Robolectric would download its Android runtime jar itself, outside
// Gradle's dependency verification. Resolve it through Gradle instead (so its
// SHA-256 is checked against gradle/verification-metadata.xml) and run
// Robolectric offline against that copy. The version is the one Robolectric
// 4.18 maps to SDK 35, the SDK the tests pin.
val robolectricRuntime: Configuration by configurations.creating {
    isTransitive = false
}
val robolectricRuntimeDir = layout.buildDirectory.dir("robolectric-runtime")
val syncRobolectricRuntime =
    tasks.register<Sync>("syncRobolectricRuntime") {
        from(robolectricRuntime)
        into(robolectricRuntimeDir)
    }
val screenshots = providers.gradleProperty("verbatide.screenshots").isPresent
val goldenTaskName = "goldenScreenshotTest"
// Robolectric loads the app's classes through its own class loader, which
// JaCoCo skips unless told to; without this the coverage report leaves out
// everything the interaction tests exercise. AGP applies the JaCoCo plugin
// only when coverage is on, so hook in when it does.
plugins.withType<JacocoPlugin> {
    tasks.withType<Test>().configureEach {
        extensions.configure<JacocoTaskExtension> {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
    }
}
tasks.withType<Test>().configureEach {
    // A failing test is named in the build output with its stack trace, so a
    // red CI run says which test broke without the HTML report.
    testLogging {
        events(org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED)
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = true
    }
    // The golden task always runs under Robolectric, with or without the flag.
    val golden = name == goldenTaskName
    if (!golden && robolectric) {
        exclude("**/*GoldenScreenshotTest.class")
        if (!screenshots) exclude("**/screenshots/**")
    }
    if (robolectric || golden) {
        maxHeapSize = providers.gradleProperty("verbatide.testHeap").orNull ?: "2g"
        dependsOn(syncRobolectricRuntime)
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", robolectricRuntimeDir.get().asFile.absolutePath)
        systemProperty("verbatide.screenshotDir", layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
        systemProperty("verbatide.goldenDir", layout.projectDirectory.dir("src/test/resources/goldens").asFile.absolutePath)
        systemProperty("verbatide.recordScreenshots", providers.gradleProperty("verbatide.recordScreenshots").isPresent.toString())
    } else {
        maxHeapSize = "512m"
        exclude("**/screenshots/**")
        exclude("**/robolectric/**")
    }
}

tasks.register<Test>(goldenTaskName) {
    group = "verification"
    description = "Compares Compose screens with committed golden PNGs."
    val defaultTest = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = defaultTest.testClassesDirs
    classpath = defaultTest.classpath
    include("**/*GoldenScreenshotTest.class")
    forkEvery = 1
    maxHeapSize = providers.gradleProperty("verbatide.testHeap").orNull ?: "768m"
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
}

// The release APK's resolved runtime dependencies in Gradle lockfile format,
// for the vulnerability scan in CI (osv-scanner reads this format). Only what
// ships to users is listed; build tools (the Android Gradle Plugin, lint,
// Robolectric) are scanned separately, from gradle/verification-metadata.xml,
// by the weekly dependency check.
tasks.register("osvLockfile") {
    val out = layout.buildDirectory.file("osv/gradle.lockfile")
    val root = configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent }
    outputs.file(out)
    doLast {
        val modules = sortedSetOf<String>()
        val seen = mutableSetOf<org.gradle.api.artifacts.result.ResolvedComponentResult>()
        val queue = ArrayDeque(listOf(root.get()))
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (!seen.add(c)) continue
            (c.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.let {
                modules += "${it.group}:${it.module}:${it.version}"
            }
            c.dependencies
                .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                .forEach { queue.addLast(it.selected) }
        }
        val file = out.get().asFile
        file.parentFile.mkdirs()
        file.writeText(
            "# Resolved releaseRuntimeClasspath, for osv-scanner. Generated; not a lock.\n" +
                modules.joinToString("") { "$it=releaseRuntimeClasspath\n" } + "empty=\n",
        )
        println("osvLockfile: ${modules.size} runtime modules -> ${file.relativeTo(rootDir)}")
    }
}

dependencies {
    // sherpa-onnx: the Kotlin API (classes.jar) and the native libraries ship in
    // this vendored AAR. Its SHA-256 is pinned in app/libs/SHA256SUMS and CI
    // checks it before building.
    implementation(files("libs/sherpa-onnx-1.13.5.aar"))
    implementation(libs.okhttp)
    implementation(libs.core.ktx)
    implementation(libs.commons.compress)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.coroutines.android)
    // Installs the baseline profiles Compose and AndroidX ship, so even a
    // sideloaded APK starts from ahead-of-time compiled code.
    implementation(libs.profileinstaller)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    robolectricRuntime(libs.robolectric.android.runtime)
    testImplementation(libs.androidx.test.ext.junit)
    // Host activity for Compose UI tests; debug only, never in a release APK.
    debugImplementation(libs.compose.ui.test.manifest)

    // Instrumented tests (device or emulator only; scripts/device-tests.sh).
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
}
