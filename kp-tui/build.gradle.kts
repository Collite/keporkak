import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

// kp-tui (KB S0.1; project kb/architecture.md §2, §4.4): the Admin's board on a terminal, a native program for the Mac and
// for dsk, the same code on the JVM for its specs. Modelled on kp-cli: the root's JVM convention and construction check
// leave it out by name; its JVM test task has what the root gives every test task.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    jvm()
    // kp-cli's three: a module has no target its dependency lacks.
    macosArm64()
    linuxX64()
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable(listOf(NativeBuildType.RELEASE)) {
            baseName = "kp-tui"
            entryPoint = "kp.tui.main"
        }
        compilations.getByName("main").cinterops.create("glue") {
            val folder = file("src/nativeInterop/cinterop")
            definitionFile.set(folder.resolve("glue.def"))
            includeDirs(folder)
            // On the Mac without Xcode the interop step needs what the link needs below (KB's spike, A1).
            if (konanTarget.family.isAppleFamily) extraOpts("-Xoverride-konan-properties", "ignoreXcodeVersionCheck=true")
        }
    }
    // AF-17, as kp-cast: on the Mac the Command Line Tools link the program when the compiler skips its Xcode version check.
    macosArm64 {
        binaries.configureEach { freeCompilerArgs += "-Xoverride-konan-properties=ignoreXcodeVersionCheck=true" }
    }
    sourceSets {
        // The shapes of a frame are kp-cli's.
        commonMain.dependencies {
            implementation(project(":kp-cli"))
            implementation(libs.serialization.json)
        }
        // The terminal is the native program's alone: the JVM carries the specs and never has one.
        nativeMain.dependencies { implementation(libs.mordant.core) }
        // Kotest at the catalog's version for the specs of commonTest; they run on the JVM (as kp-cast's: no native runner).
        commonTest.dependencies {
            implementation("io.kotest:kotest-framework-engine:${libs.versions.kotest.get()}")
            implementation(libs.kotest.assertions)
        }
        jvmTest {
            // The extension every module's ProjectConfig names: each case on a thread of its own (S3.10 T2).
            kotlin.srcDir(rootProject.file("build-support/kotest"))
            dependencies {
                implementation(libs.kotest)
                runtimeOnly(libs.junit.platform.launcher)
            }
        }
    }
}

// The native test binaries run no spec (as kp-cast's): the linked program is tested from tests/test_kp_tui_program.py.
tasks.withType<KotlinNativeTest>().configureEach { enabled = false }

// The module depends on kp-cli and on no other module of the build: any other project in any of its configurations fails
// the build, naming it. A dependency on the module itself is none.
val allowed = setOf(path, ":kp-cli")
configurations.configureEach {
    val configuration = name
    dependencies.configureEach {
        if (this is ProjectDependency && path !in allowed) {
            throw GradleException("kp-tui depends on kp-cli and on no other module of the build: $configuration names project '$path'")
        }
    }
}
