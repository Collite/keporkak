// The board (S4.4; contracts.md §13, Amendment 117): the four pages made from one reading the daemon hands over — the fold
// `kp status` reads. It opens no log and no socket of its own, so it depends on no module: the daemon reads, this writes text.
dependencies {
    testImplementation(libs.kotest)
    testImplementation(libs.kotest.assertions)
    testRuntimeOnly(libs.junit.platform.launcher)
}
