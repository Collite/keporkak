pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenCentral() }
}
// One local build cache for the office (S4.20 T7, Amendment 89), whatever Gradle home a build runs under — a stage's worktree
// has a home of its own (justfile, build-support/gradle-home.sh): the cache Gradle's default home keeps, unless KP_BUILD_CACHE
// names another. With the default home, as in CI, it is the cache Gradle would use anyway.
buildCache {
    local {
        directory = file(System.getenv("KP_BUILD_CACHE") ?: "${System.getProperty("user.home")}/.gradle/caches/build-cache-1")
    }
}
rootProject.name = "keporkak"
include("kp-model", "kp-rules", "kp-engine", "kp-log", "kp-facts", "kp-ops", "kp-driver", "kp-seat-api", "kp-mailroom", "kp-board", "kp-daemon")
