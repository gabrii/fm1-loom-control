import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The FM-1's own pages, built from the firmware's sources for the screen mirror: ../mirror/build.py, which says what it needs.
val firmware: File = rootDir.resolve("../..")
fun mirrorCore(target: String) = tasks.register<Exec>("mirror" + target.replaceFirstChar { it.uppercase() }) {
    group = "build"
    description = "Builds the screen mirror's core for: $target"
    workingDir = firmware
    commandLine("python3", "clients/mirror/build.py", target)
    environment("JAVA_HOME", providers.systemProperty("java.home").get())
    inputs.files(
        fileTree(firmware) {
            include("app/**/*.c", "app/**/*.h", "app/*.toml", "app/*.tsv", "tools/*", "clients/mirror/**")
            include("base/device/**", "base/include/**", "base/lib/**", "base/tools/*", "base/assets/fonts/**")
            exclude("app/build/**", "app/web/**", "clients/mirror/build/**", "**/__pycache__/**")
        },
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(firmware.resolve("clients/mirror/build/$target"))
}
val mirrorAndroid = mirrorCore("android")
val mirrorIos = mirrorCore("ios")
val mirrorWeb = mirrorCore("web")
val mirrorJvm = mirrorCore("jvm")

// What every SPOOL-8 app shares: the engine, the protocol, the session and the screens.
// Android's app is ../android/app, the iPhone's and iPad's ../ios, and the browser's is wasmJsMain here, whole (../web).
kotlin {
    android {
        namespace = "com.gabrii.spool8.shared"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 30
        androidResources { enable = true }
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
        withHostTest {}
    }

    listOf(iosArm64() to "device", iosSimulatorArm64() to "simulator").forEach { (it, sdk) ->
        val library = firmware.resolve("clients/mirror/build/ios/$sdk")
        it.compilations.getByName("main").cinterops.create("mirror") {
            defFile(project.file("mirror.def"))
            includeDirs(firmware.resolve("clients/mirror/core"))
            extraOpts("-libraryPath", library.path)
            tasks.named(interopProcessingTaskName) {
                dependsOn(mirrorIos)
                inputs.dir(library)
            }
        }
        it.binaries.framework {
            baseName = "SpoolShared"
            isStatic = true
            binaryOption("bundleId", "com.gabrii.spool8.shared")
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "spool8"
        compilerOptions { optIn.add("kotlin.js.ExperimentalWasmJsInterop") }
        browser {
            commonWebpackConfig { outputFileName = "spool8.js" }
            testTask { useKarma { useChromeHeadless() } }
        }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.material3)
            api(libs.compose.ui)
            api(libs.compose.ui.tooling.preview)
            implementation(libs.navigationevent.compose)
            implementation(libs.compose.resources)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
        }
        wasmJsMain {
            resources.srcDir(mirrorWeb)
            dependencies {
                implementation(libs.kotlinx.browser)
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

compose.resources {
    packageOfResClass = "com.gabrii.spool8.resources"
}

// (the tests on this computer run the mirror's core too)
tasks.withType<Test>().configureEach {
    dependsOn(mirrorJvm)
    systemProperty("java.library.path", firmware.resolve("clients/mirror/build/jvm").path)
    inputs.dir(firmware.resolve("clients/mirror/build/jvm"))   // (a new one: the tests run again)
}
