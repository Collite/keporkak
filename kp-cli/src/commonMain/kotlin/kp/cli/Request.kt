package kp.cli

/**
 * The one request line (contracts.md §6): `{v, cmd, args, tty}`, byte for byte as `scripts/kp` writes it with Python's
 * `json.dumps` — `", "` and `": "` between the parts, every character past ASCII as `\uXXXX`. No word is `help`; the paths
 * `kp check` and `kp delegate` name are made absolute against [cwd], since the daemon cannot see the caller's folder; their options
 * are not.
 */
fun request(words: List<String>, cwd: () -> String, tty: Boolean): String {
    val cmd = words.firstOrNull() ?: "help"
    var args = words.drop(1)
    // KP S5.10 T3: `kp delegate <file>` reads the Admin's file in the daemon, as `kp check` reads its logs.
    if (cmd == "check" || cmd == "delegate") args = args.map { if (it.startsWith("-")) it else absolute(it, cwd()) }
    val listed = args.joinToString(", ", "[", "]") { pythonJson(it) }
    return """{"v": 1, "cmd": ${pythonJson(cmd)}, "args": $listed, "tty": $tty}"""
}

/** Python's `os.path.abspath` on POSIX: [path] joined to [cwd] when it is relative, then `normpath`. */
fun absolute(path: String, cwd: String): String = normpath(if (path.startsWith("/")) path else join(cwd, path))

/** Python's `posixpath.join` of two parts. */
fun join(first: String, second: String): String = when {
    second.startsWith("/") -> second
    first.isEmpty() || first.endsWith("/") -> first + second
    else -> "$first/$second"
}

/** Python's `posixpath.normpath`: `.` and empty parts dropped, `..` taken back, exactly two leading slashes kept. */
fun normpath(path: String): String {
    if (path.isEmpty()) return "."
    val slashes = when {
        path.startsWith("//") && !path.startsWith("///") -> 2
        path.startsWith("/") -> 1
        else -> 0
    }
    val parts = ArrayList<String>()
    for (part in path.split("/")) {
        if (part.isEmpty() || part == ".") continue
        if (part != ".." || (slashes == 0 && parts.isEmpty()) || parts.lastOrNull() == "..") parts.add(part)
        else if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
    }
    return ("/".repeat(slashes) + parts.joinToString("/")).ifEmpty { "." }
}

/** A string as Python's `json.dumps` writes it with `ensure_ascii`: the short escapes, and `\uXXXX` below space and past ASCII. */
fun pythonJson(text: String): String = buildString {
    append('"')
    for (char in text) {
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (char.code < 0x20 || char.code > 0x7E) append("\\u").append(char.code.toString(16).padStart(4, '0')) else append(char)
        }
    }
    append('"')
}
