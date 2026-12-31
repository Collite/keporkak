package kp.tui

/** Whether an office's word means this machine's own: none, or a dot. */
internal fun here(office: String): Boolean = office.isEmpty() || office == "."

/**
 * The command that runs `kp` with these [words] on the [office] (`kb/contracts.md` §1): this machine's own, or through `ssh` on the
 * host of that name, with what Bora's ssh configuration has for it. [folder] is one that only he can read: in it is the socket by
 * which the commands of one office share a connection. With none, or one too deep for a socket, each has its own.
 */
fun command(office: String, words: List<String>, folder: String?): List<String> {
    if (here(office)) return listOf("/usr/local/bin/kp") + words
    val path = folder?.let { "$it/kp-${mark(office)}" }?.takeIf { it.encodeToByteArray().size <= LONGEST }
    val shared = if (path == null) emptyList() else listOf("ControlMaster=auto", "ControlPath=$path", "ControlPersist=60")
    // ssh joins what is after the host with spaces, and a shell reads it there.
    return listOf("ssh", "-T") + (listOf("BatchMode=yes") + shared).flatMap { listOf("-o", it) } + office + "kp" + words.map(::quoted)
}

/** A path of a socket is at most 103 bytes on macOS and 107 on Linux; ssh adds a dot and 16 characters to it while it makes the socket. */
private const val LONGEST = 103 - 17

/** 16 characters for a word of any length: FNV-1a of 64 bits. ssh's own, `%C`, has 40, which is too many for macOS's folder. */
private fun mark(word: String): String =
    word.encodeToByteArray().fold(0xcbf29ce484222325uL) { hash, byte -> (hash xor byte.toUByte().toULong()) * 0x100000001b3uL }.toString(16).padStart(16, '0')

/** The word as a shell reads it back; one of letters, digits and signs that mean nothing to it is left as it is. */
private fun quoted(word: String): String =
    if (word.isNotEmpty() && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_./:@%+=," }) word else "'" + word.replace("'", "'\\''") + "'"
