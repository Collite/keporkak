import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

// kp-cli (KP S5.15; contracts.md §6, Amendment 126; D-452, D-471): `kp`, Bora's thin client, a native program for dsk and
// for the Mac, the same code on the JVM for its specs; and the shapes of a frame, public, for kp-tui (KB's K-1). Modelled on
// kp-cast: the root's JVM convention and construction check leave it out by name; its JVM test task has what the root
// gives every test task.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    jvm()
    // dsk links linuxX64 and compiles the JVM target; a Mac links macosArm64. No linuxArm64: KB drops it (KB's hand-over §3).
    macosArm64()
    linuxX64()
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable(listOf(NativeBuildType.RELEASE)) {
            baseName = "kp"
            entryPoint = "kp.cli.main"
        }
    }
    // AF-17, as kp-cast: on the Mac the Command Line Tools link the program when the compiler skips its Xcode version check.
    macosArm64 {
        binaries.configureEach { freeCompilerArgs += "-Xoverride-konan-properties=ignoreXcodeVersionCheck=true" }
    }
    sourceSets {
        // kotlinx-serialization-json at the catalog's version, and nothing else: the answer's lines and the frames' shapes.
        commonMain.dependencies { implementation(libs.serialization.json) }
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

// The native test binaries run no spec (as kp-cast's): the linked program is tested from tests/test_kp_cli.py.
tasks.withType<KotlinNativeTest>().configureEach { enabled = false }

// The module depends on no other module of the build, and none on it: a project dependency in any of its configurations
// fails the build, naming it. A dependency on the module itself is none (an Apple host's Swift-package configurations).
val own = path
configurations.configureEach {
    val configuration = name
    dependencies.configureEach {
        if (this is ProjectDependency && path != own) {
            throw GradleException("kp-cli depends on no module of the build: $configuration names project '$path'")
        }
    }
}
