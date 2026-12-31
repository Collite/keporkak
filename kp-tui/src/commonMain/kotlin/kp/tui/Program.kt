package kp.tui

/*
 * The program (project kb/architecture.md §2, §4.1 to §4.3): what happens is an [Event], what the program does is an [Effect], and
 * between them stand two pure functions — [update], which gives the next state and the effects, and [screen], which gives the lines.
 * Neither knows a clock, a file or a process: the terminal, the children and the time are its callers'.
 */

/** A key, as this module knows it: the terminal's own are mapped to these by the program's terminal layer. */
sealed interface Key {
    /** One character as it was typed: a code point. The key that erases is one too, `\u007f` or `\b`. */
    data class Typed(val character: String) : Key
    data object Enter : Key
    data object Esc : Key
    data object Up : Key
    data object Down : Key
    data object Left : Key
    data object Right : Key
    data object PageUp : Key
    data object PageDown : Key
    data object End : Key
    data object CtrlC : Key
}

/** The terminal, in cells. */
data class Size(val width: Int, val height: Int)

/** Everything that happens. An office is named by its place in [State.offices]. */
sealed interface Event {
    data class Pressed(val key: Key) : Event

    /** One line that an office's feed wrote. */
    data class Heard(val office: Int, val line: String) : Event

    /** An office wrote a line longer than a megabyte. It has not been [Heard]. */
    data class TooLong(val office: Int) : Event

    /** An office's feed ended with the exit [code], and [last] is why, when somebody said it ([reason]). Every line it wrote has been [Heard] before. */
    data class Ended(val office: Int, val code: Int, val last: String? = null) : Event

    /** One more line of the transcript that [Effect.Follow] follows with these [words]. */
    data class Written(val office: Int, val words: List<String>, val line: String) : Event

    /**
     * What `kp` printed for the [words] that [Effect.Run] or [Effect.Ask] asked, and its exit. A transcript that is followed no longer
     * brings what is left to say: its lines have been [Written].
     */
    data class Brought(val office: Int, val words: List<String>, val lines: List<String>, val code: Int) : Event

    data class Sized(val size: Size) : Event

    /**
     * The program has run for [at] milliseconds. The first tick starts the feeds; after it one comes at least once a second, and one
     * before the events of every waking, so that what is heard is heard at the time of the tick before it.
     */
    data class Tick(val at: Long) : Event
}

/** Everything the program does. */
sealed interface Effect {
    data class StartFeed(val office: Int) : Effect

    /** Run `kp` with these words on the office and bring its lines back. */
    data class Run(val office: Int, val words: List<String>) : Effect

    /** Ask the office once for a view; [words] is the whole command, `view` first. */
    data class Ask(val office: Int, val words: List<String>) : Effect

    /** Follow a seat's transcript; [words] is the whole command. */
    data class Follow(val office: Int, val words: List<String>) : Effect

    /** Nobody waits any longer for what was asked with these words: the child is ended. */
    data class End(val office: Int, val words: List<String>) : Effect
    data class Leave(val code: Int) : Effect
}

/** What [update] gives: the next state, and what is to be done. */
data class Next(val state: State, val effects: List<Effect> = emptyList())
