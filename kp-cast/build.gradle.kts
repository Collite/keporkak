import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

// kp-cast (KT-a; architecture §3): one Kotlin Multiplatform module, native for the Mac and for dsk, the same code on the
// JVM for its specs. The root's JVM convention and construction check leave it out by name; its JVM test task has what
// the root gives every test task.
plugins { alias(libs.plugins.kotlin.multiplatform) }

kotlin {
    jvmToolchain(21)
    jvm()
    // A Mac builds all four; dsk the Linux ones and the JVM one; Linux on ARM64 none — it runs what a Mac built.
    macosArm64()
    linuxX64()
    linuxArm64()
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable(listOf(NativeBuildType.RELEASE)) {
            baseName = "kp-cast"
            entryPoint = "kp.cast.main"
        }
    }
    // AF-17: on the Mac the default link asks for full Xcode; the Command Line Tools link this program when the compiler
    // skips its Xcode version check. For this module's macOS binaries only, its test binary among them — no Linux target
    // and no other module sees the flag.
    macosArm64 {
        binaries.configureEach { freeCompilerArgs += "-Xoverride-konan-properties=ignoreXcodeVersionCheck=true" }
    }
    sourceSets {
        // kaml for the cast's YAML, read to a tree of nodes (parseToYamlNode): no serializer of ours, so no serialization
        // plugin. Its okio is resolved to the catalog's.
        commonMain.dependencies {
            implementation(libs.okio)
            implementation(libs.kaml)
        }
        // Kotest's engine at the catalog's Kotest, for the specs of commonTest; they run on the JVM. Its native runner
        // needs KSP and is left out (architecture §3): the native test binaries link and run no spec.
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

// The native programs are not unit-tested (architecture §3): without KSP, Kotest's native runner finds no spec, and a run
// that finds none is no pass. Their test binaries still compile and link — the macOS one with AF-17's flag — and are not run.
tasks.withType<KotlinNativeTest>().configureEach { enabled = false }

// The module depends on no other module of the build (architecture §3): a project dependency in any of its
// configurations fails the build, naming it. A dependency on the module itself is none: on an Apple host the Kotlin
// plugin makes configurations for Swift packages that name their own project (seen on the Mac, 2026-12-24).
val own = path
configurations.configureEach {
    val configuration = name
    dependencies.configureEach {
        if (this is ProjectDependency && path != own) {
            throw GradleException("kp-cast depends on no module of the build: $configuration names project '$path'")
        }
    }
}

// The cast in the check (KT-a S2.2 T11, flag 9): `cast-check --cast cast` from the repo's root, run by the JVM program
// — the module's compiled JVM main and its runtime classpath, no native link, so the fast check stays fast. Exit 1 or 2
// fails the task and names the breach on its lines. `just cast-check` runs it; `just check` and `just gate` as step `cast`.
val castCheck by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs kp-cast cast-check --cast cast on the repository's cast, with the JVM program."
    val main = kotlin.jvm().compilations.getByName("main")
    classpath = files(main.output.allOutputs, main.runtimeDependencyFiles)
    mainClass.set("kp.cast.MainKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    workingDir = rootDir
    args("cast-check", "--cast", "cast")
}
