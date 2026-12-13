dependencies {
    implementation(project(":kp-mailroom"))
    implementation(project(":kp-model"))
    implementation(libs.serialization.json)
    // The five seat tools as an MCP server over streamable HTTP (contracts.md §5), on Ktor's CIO engine — the Ktor the
    // MCP SDK resolves. Both log through SLF4J; no provider: their log goes nowhere.
    implementation(libs.mcp.server)
    implementation(libs.ktor.server.cio)
    runtimeOnly(libs.slf4j.api)
    // The specs (S2.3 T1): a real mailroom on a throwaway log, seeded through the log's writer; facts are the engine's
    // types; an MCP client and a plain HTTP client in front of the API.
    testImplementation(project(":kp-engine"))
    testImplementation(project(":kp-log"))
    testImplementation(libs.mcp.client)
    testImplementation(libs.ktor.client.cio)
    testImplementation(libs.kotest)
    testImplementation(libs.kotest.assertions)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The specs judge under master's rules, robots, pool files and personas — every test task's inputs (the root
// convention, S2.8) — and run the stop-gate hook against the API: a change to it runs them again.
tasks.named<Test>("test") {
    inputs.files(rootProject.file("hooks/stop-gate")).withPropertyName("stopGateHook").withPathSensitivity(PathSensitivity.RELATIVE)
}

// `just handshake tools` (S2.3 T8): a seat built by S2.2's builder, on the pinned adapter, in front of this server and a
// mailroom on a throwaway log. A source set of its own: it may use kp-driver, the API's main source may not. `check`
// compiles it and never runs it, and CI never runs it — it spends tokens.
val handshake: SourceSet = sourceSets.create("handshake") {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}
configurations["handshakeImplementation"].extendsFrom(configurations["implementation"])
configurations["handshakeRuntimeOnly"].extendsFrom(configurations["runtimeOnly"])
dependencies {
    "handshakeImplementation"(project(":kp-driver"))
    "handshakeImplementation"(project(":kp-engine"))
    "handshakeImplementation"(project(":kp-log"))
    "handshakeImplementation"(libs.kaml)
}
tasks.named("check") { dependsOn(handshake.classesTaskName) }
tasks.register("handshakeClasspath") {
    description = "Writes the tools handshake's run-time classpath to build/handshake.classpath for `just handshake tools`."
    dependsOn(handshake.classesTaskName)
    val out = layout.buildDirectory.file("handshake.classpath")
    val classpath = handshake.runtimeClasspath
    // S4.23 T4: the text it writes is its input — written again when the classpath changes, and under another Gradle home,
    // whose paths differ, never kept from one.
    inputs.property("classpath", providers.provider { classpath.asPath })
    outputs.file(out)
    doLast { out.get().asFile.writeText(classpath.asPath) }
}

// A spec runs the tools handshake with the driver's fake agent in place of the pinned adapter (S2.7 T6, issue #35): it
// reads the evidence the run writes. The handshake's run-time classpath and the fake agent's — kp-driver's test
// fixtures, as kp-driver's own specs and `just rehearse --seats fake` start it — are handed to the specs, and are their inputs.
evaluationDependsOn(":kp-driver")
tasks.named<Test>("test") {
    val handshakeClasspath = handshake.runtimeClasspath
    val fakeAgentClasspath = project(":kp-driver").the<SourceSetContainer>()["testFixtures"].runtimeClasspath
    dependsOn(handshake.classesTaskName, ":kp-driver:testFixturesClasses")
    // As classpaths, not by their paths: a worktree's paths are in no test task's key (S2.9 T7).
    inputs.files(handshakeClasspath).withPropertyName("handshakeClasspath").withNormalizer(ClasspathNormalizer::class)
    inputs.files(fakeAgentClasspath).withPropertyName("fakeAgentClasspath").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(WorktreePaths("kp.handshake.classpath") { handshakeClasspath.asPath })
    jvmArgumentProviders.add(WorktreePaths("kp.driver.fake.classpath") { fakeAgentClasspath.asPath })
}

/**
 * A system property a test reads that names paths of this worktree (S2.9 T7): the paths are no input of the test, so
 * its build-cache key is no worktree's — what they hold is declared beside, by path relative to the checkout.
 */
class WorktreePaths(@get:Input val name: String, @get:Internal val paths: () -> String) : CommandLineArgumentProvider {
    override fun asArguments(): List<String> = listOf("-D$name=${paths()}")
}
