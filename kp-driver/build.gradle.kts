plugins {
    // The scripted fake agent is a test fixture (S2.4): the daemon's specs and `just rehearse
    // <walk> --seats fake` start the same fake agent the driver's specs do.
    `java-test-fixtures`
}

dependencies {
    implementation(project(":kp-model"))
    implementation(libs.serialization.json)
    // The ACP client (architecture.md §5, §6). It brings kotlinx-coroutines as part of its API.
    implementation(libs.acp)
    // The SDK logs through kotlin-logging, which needs an SLF4J API at run time; no provider: its log goes nowhere.
    runtimeOnly(libs.slf4j.api)
    testImplementation(libs.kotest)
    testImplementation(libs.kotest.assertions)
    // The packaging data, the personas' and the profiles' frontmatter (S2.2 T2); the specs also read rules/vocabulary.yaml.
    implementation(libs.kaml)
    testRuntimeOnly(libs.junit.platform.launcher)
    testFixturesImplementation(libs.serialization.json)
}

/**
 * A system property a test reads that names paths of this worktree (S2.9 T7): the paths are no input of the test, so
 * its build-cache key is no worktree's — what they hold is declared beside, by path relative to the checkout.
 */
class WorktreePaths(@get:Input val name: String, @get:Internal val paths: () -> String) : CommandLineArgumentProvider {
    override fun asArguments(): List<String> = listOf("-D$name=${paths()}")
}

// The specs start the scripted fake agent as a child JVM on the test classpath (S2.1 T1). They also read the
// checkout's renders, skills, profiles and hooks (S2.2), and the seat's two programs (S3.7): a change there runs them again. The personas and their
// packaging data are every test task's inputs (the root convention, S2.8).
tasks.named<Test>("test") {
    val classpath = sourceSets["test"].runtimeClasspath
    jvmArgumentProviders.add(WorktreePaths("kp.driver.fake.classpath") { classpath.asPath }) // the test classpath: an input already
    for (folder in listOf("renders", "skills", "docs/profiles", "hooks", "seat")) {
        inputs.files(rootProject.fileTree(folder)).withPropertyName("checkout_" + folder.replace("/", "_")).withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

// `just handshake` (S2.1 T8): the driver against the real, pinned adapter. A source set of its own, outside the
// driver's main source; `check` compiles it and never runs it, and CI never runs it — it spends tokens.
val handshake: SourceSet = sourceSets.create("handshake") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}
configurations["handshakeImplementation"].extendsFrom(configurations["implementation"])
configurations["handshakeRuntimeOnly"].extendsFrom(configurations["runtimeOnly"])
dependencies { "handshakeImplementation"(libs.kaml) }
tasks.named("check") { dependsOn(handshake.classesTaskName) }
tasks.register("handshakeClasspath") {
    description = "Writes the handshake's run-time classpath to build/handshake.classpath for `just handshake`."
    dependsOn(handshake.classesTaskName)
    val out = layout.buildDirectory.file("handshake.classpath")
    val classpath = handshake.runtimeClasspath
    // S4.23 T4: the text it writes is its input — written again when the classpath changes, and under another Gradle home,
    // whose paths differ, never kept from one.
    inputs.property("classpath", providers.provider { classpath.asPath })
    outputs.file(out)
    doLast { out.get().asFile.writeText(classpath.asPath) }
}

// `just conformance` (S4.5 T4, T5): the program that tries an adapter — the handshake's steps, the fence's probe, the
// permission probe — and the permission probe itself. A source set of its own, as the handshake's: `check` compiles it and
// never runs it, and CI never runs the program — it spends tokens. The driver's specs run it on the fake agent.
val probe: SourceSet = sourceSets.create("probe") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}
configurations["probeImplementation"].extendsFrom(configurations["implementation"])
configurations["probeRuntimeOnly"].extendsFrom(configurations["runtimeOnly"])
dependencies { "probeImplementation"(libs.kaml) }
tasks.named("check") { dependsOn(probe.classesTaskName) }
sourceSets["test"].compileClasspath += probe.output
sourceSets["test"].runtimeClasspath += probe.output
tasks.register("probeClasspath") {
    description = "Writes the conformance program's run-time classpath to build/probe.classpath for `just conformance`."
    dependsOn(probe.classesTaskName)
    val out = layout.buildDirectory.file("probe.classpath")
    val classpath = probe.runtimeClasspath
    inputs.property("classpath", providers.provider { classpath.asPath })
    outputs.file(out)
    doLast { out.get().asFile.writeText(classpath.asPath) }
}

// `just rehearse <walk> --seats fake` (S2.4 T8): the fake agent's run-time classpath, written to build/fake.classpath.
tasks.register("fakeClasspath") {
    description = "Writes the fake agent's run-time classpath to build/fake.classpath for `just rehearse <walk> --seats fake`."
    val fixtures = sourceSets["testFixtures"]
    dependsOn(fixtures.classesTaskName)
    val out = layout.buildDirectory.file("fake.classpath")
    val classpath = fixtures.runtimeClasspath
    // S4.23 T4: the text it writes is its input — written again when the classpath changes, and under another Gradle home,
    // whose paths differ, never kept from one.
    inputs.property("classpath", providers.provider { classpath.asPath })
    outputs.file(out)
    doLast { out.get().asFile.writeText(classpath.asPath) }
}
