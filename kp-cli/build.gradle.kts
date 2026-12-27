import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

// kp-cli (KP S5.15; contracts.md §6, Amendment 126): `kp`, Bora's thin client, as a native program for dsk and for the
// Mac, the same code on the JVM for its specs. Modelled on kp-cast: the root's JVM convention and construction check leave
// it out by name; its JVM test task has what the root gives every test task.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
    jvm()
    linuxX64()
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable(listOf(NativeBuildType.RELEASE)) {
            baseName = "kp"
            entryPoint = "kp.cli.main"
        }
    }
    sourceSets {
        // kotlinx-serialization-json at the catalog's version, and nothing else: the answer's lines and the frames' shapes.
        commonMain.dependencies { implementation(libs.serialization.json) }
        commonTest.dependencies {
            implementation("io.kotest:kotest-framework-engine:${libs.versions.kotest.get()}")
            implementation(libs.kotest.assertions)
        }
        jvmTest {
            kotlin.srcDir(rootProject.file("build-support/kotest"))
            dependencies {
                implementation(libs.kotest)
                runtimeOnly(libs.junit.platform.launcher)
            }
        }
    }
}

tasks.withType<KotlinNativeTest>().configureEach { enabled = false }
