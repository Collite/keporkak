package kp.tui

/** The word for this machine's own office. */
internal const val HERE = "."

/** Whether an office's word means this machine's own: none, or a dot. */
internal fun here(office: String): Boolean = office.isEmpty() || office == HERE

/**
 * The command that runs `kp` with these [words] on the [office] (`kb/contracts.md` §1): this machine's own, or through `ssh` on the
 * host of that name, with what Bora's ssh configuration has for it. [folder] is one that only he can read: in it is the socket by
 * which the commands of one office share a connection. With none, or one too deep for a socket, each has its own. Null when one of
 * the words is not [sendable]: there is no command then.
 *
 * ssh asks the other side every 5 seconds whether it is still there, and ends after three questions without an answer. Without that
 * a feed that a sleep or a change of the network has cut off would stay open, with nothing in it. And it gives a host 5 seconds to
 * take the connection: one that does not answer is one that cannot be reached, and not an office that says nothing.
 */
fun command(office: String, words: List<String>, folder: String?): List<String>? {
    if (!words.all(::sendable)) return null
    if (here(office)) return listOf("/usr/local/bin/kp") + words
    val path = folder?.let { "$it/kp-${mark(office)}" }?.takeIf { it.encodeToByteArray().size <= LONGEST }
    val shared = if (path == null) emptyList() else listOf("ControlMaster=auto", "ControlPath=$path", "ControlPersist=60")
    // ssh joins what is after the host with spaces, and a shell reads it there.
    return listOf("ssh", "-T") + (listOf("BatchMode=yes", "ServerAliveInterval=5", "ConnectTimeout=5") + shared).flatMap { listOf("-o", it) } + office + "kp" + words.map(::quoted)
}

/**
 * Whether a word may be handed on. A program is given each word only as far as its first NUL: a shell would get the word without its
 * closing quote, and the next one would stand outside every quote, as a command. No name of an office's has a NUL or another control
 * character, and nobody can type one: a word with any of them goes nowhere.
 */
internal fun sendable(word: String): Boolean = word.none { it.isISOControl() }

/** A path of a socket is at most 103 bytes on macOS and 107 on Linux; ssh adds a dot and 16 characters to it while it makes the socket. */
private const val LONGEST = 103 - 17

/** 16 characters for a word of any length: FNV-1a of 64 bits. ssh's own, `%C`, has 40, which is too many for macOS's folder. */
private fun mark(word: String): String =
    word.encodeToByteArray().fold(0xcbf29ce484222325uL) { hash, byte -> (hash xor byte.toUByte().toULong()) * 0x100000001b3uL }.toString(16).padStart(16, '0')

/**
 * The word as a shell of sh's family reads it back; one of letters, digits and signs that mean nothing to it is left as it is. `=` is
 * not among them: zsh reads `=ls` as the path of `ls`.
 */
private fun quoted(word: String): String =
    if (word.isNotEmpty() && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_./:@%+," }) word else "'" + word.replace("'", "'\\''") + "'"
