package kp.ops

/**
 * What every push of the office's is made with (contracts.md §7, Amendments 36, 99): `kp-merger`'s identity with no
 * configuration of the office user's or the system's, and the way `git` reaches a remote with a token — handed through its
 * environment, never its arguments. The project's push and the GitOps roll and revert share it.
 */
internal object Merger {
    private const val TOKEN_VARIABLE = "KP_GIT_TOKEN"
    /** A credential helper that answers `get` with the token the environment holds: its text names the variable, never the token. */
    private const val HELPER = "!f() { test \"\$1\" = get && echo username=x-access-token && echo \"password=\$$TOKEN_VARIABLE\"; }; f"
    private const val GITHUB_HTTPS = "https://github.com/"
    private val GITHUB_FORMS = listOf("git@github.com:", "ssh://git@github.com/")
    private val GITHUB = Regex("^(https://github\\.com/|git@github\\.com:|ssh://git@github\\.com/)[^/]+/[^/]+?(\\.git)?/?$")

    /**
     * `kp-merger`'s identity, and no configuration of the office user's or the system's: a commit is made as it, and no
     * hook, signing or helper of theirs takes part.
     */
    val ISOLATED = mapOf(
        "GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null",
        "GIT_AUTHOR_NAME" to "kp-merger", "GIT_AUTHOR_EMAIL" to "kp-merger@keporkak.invalid",
        "GIT_COMMITTER_NAME" to "kp-merger", "GIT_COMMITTER_EMAIL" to "kp-merger@keporkak.invalid",
    )

    /**
     * What git needs to reach [url] with [token]: the token in one variable, read by a helper that names it, never its text —
     * over https when the remote is GitHub's, to any other remote as it is.
     */
    fun reaching(url: String, token: Token): Map<String, String> {
        val config = ArrayList<Pair<String, String>>()
        // The office user's helpers are cleared first; then the one that answers with the token, from the environment.
        config += "credential.helper" to ""
        config += "credential.helper" to HELPER
        if (GITHUB.matches(url)) GITHUB_FORMS.forEach { form -> config += "url.$GITHUB_HTTPS.insteadOf" to form }
        return mapOf(TOKEN_VARIABLE to token.text(), "GIT_CONFIG_COUNT" to "${config.size}") +
            config.withIndex().flatMap { (at, entry) -> listOf("GIT_CONFIG_KEY_$at" to entry.first, "GIT_CONFIG_VALUE_$at" to entry.second) }
    }
}
