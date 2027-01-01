package kp.cli

/**
 * The daemon's socket (contracts.md §6), as `scripts/kp` finds it: `$KP_SOCKET` when it is set and not empty; else
 * `<runtime>/keporkak/kp.sock` in the caller's runtime folder — `$XDG_RUNTIME_DIR`, or `/run/user/<uid>`. Under `sudo` the
 * caller is `$SUDO_UID`, not root, and root's `XDG_RUNTIME_DIR` is not his: `/run/user/<SUDO_UID>`, whatever it says.
 * The one place the two clients could differ silently and send a signed command to no daemon: each branch has its spec.
 */
fun socketPath(environment: (String) -> String?, uid: Long): String {
    environment("KP_SOCKET")?.takeIf { it.isNotEmpty() }?.let { return it }
    val caller = callerUid(environment, uid)
    val runtime = if (caller == uid) environment("XDG_RUNTIME_DIR")?.takeIf { it.isNotEmpty() } else null
    return join(join(runtime ?: "/run/user/$caller", "keporkak"), "kp.sock")
}

/** The uid of the office user `kp` acts for: the caller's — under `sudo` `$SUDO_UID`, not root's — as `scripts/kp` reads it. */
fun callerUid(environment: (String) -> String?, uid: Long): Long {
    val sudoUid = environment("SUDO_UID").orEmpty()
    return if (uid == 0L && sudoUid.isNotEmpty() && sudoUid.all { it in '0'..'9' }) sudoUid.toBigUid() else uid
}

// Python's int() of a string of digits: leading zeros dropped. A number past a Long names no user of any machine; it is read
// as Long.MAX_VALUE, a runtime folder nobody has.
private fun String.toBigUid(): Long = trimStart('0').ifEmpty { "0" }.toLongOrNull() ?: Long.MAX_VALUE
