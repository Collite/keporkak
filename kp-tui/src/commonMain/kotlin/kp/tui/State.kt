package kp.tui

/** What the program knows. */
data class State(val size: Size)

/** The program's state at its start: the offices as they were named, in that order. */
fun started(offices: List<String>, size: Size): State = State(size)

/** The next state after [event], and what is to be done. */
fun update(state: State, event: Event): Next = Next(state)
