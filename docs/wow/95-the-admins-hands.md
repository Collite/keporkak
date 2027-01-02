# 95 — The Admin's hands

> What the Admin types, and what he sees. Each hand in one line; `sudo` signs it, and a hand unsigned changes nothing.
> The kinds are `rules/message-kinds.yaml`'s; the acts on the service are the daemon's and `kp`'s. `S5.7, Amendment 134`

## What he says to the office

- **HA-1 A word to a seat, and its answer.** `sudo kp tell <seat> <text>` — the seat reads it now, or when its turn
  ends; its answer, the kind `tell-answer`, is told to you: in `kp inbox` and through `kp-notify`.
  `sudo kp tell --wait <seat> <text>` — the same, then the answer printed when it comes; at the tell's deadline, two
  hours, the words "no answer", the hold's line and how to end it. No answer by then is a hold of yours on the tell
  (`kp holds`): the seat's answer lets it go, or `sudo kp rule <tell's id> done`. `D-426`
- **HA-2 Speaking for a role.** `sudo kp as <role> <kind> [--stage <stage>] [--re <id>] [--to <addressee>] [--body <text>]
  [key=value …] --reason <text>` — your `as-role`, your reason its body, then the role's message: from the role, by you,
  judged as the role's own but for who may send. A guard that is not who may send refuses it as it would the role's.
  `kp show` of it names the role as sender and you in its subject and its pointer. `D-425`
- **HA-3 Reading the log.** `kp log [--stage <stage>] [--seat <seat>] [--kind <kind>] [--since <duration>] [--follow]` —
  the messages that match, newest first, one line each as `kp messages` prints them; `--follow` then each as it comes.
  Unsigned; it writes nothing. `D-423`
- **HA-7 A merge done by your hand.** `sudo kp rule <a message id of the stage> merged commit=<the merge's commit>` — for a
  stage in `passed` or `taking_master` whose pull request you merged yourself: the office reads the pull request, and
  observed merged the stage moves to `merged` (T-126, T-127), the commit on the log in your word; then its exit goes as
  any other. Open, or closed and not merged: refused, with what was observed. Take a message of the stage that is no
  ticket you answered — its `take-master`, or the `merge` that failed. A seat's `stage-exit` refused in those states
  prints this line. `S6.6, Amendment 135, D-494`

- **HA-8 Passing over the whole check.** `sudo kp rule <the ticket> pass-over` — on TL-7's ticket, sent when the whole check
  beside a review was cancelled or not started twice: the merge of that stage no longer waits for it, and its record keeps the
  ruling it read. Not for a check that was red — that one goes back to its coder. `wait`, the default, leaves the merge
  waiting. `S6.7, Amendment 138, D-496`

## What he does to the service

- **HA-4 Stop and start.** `sudo kp stop` — the daemon says what was in flight and ends; `kp` then says "the office is
  stopped since …", by whom and how, from what the stop left beside the socket. `sudo kp start` — `kp` itself starts
  the service through systemd and says when it answers again; its start records the stop and the start on the log
  (`office.stopped`, `office.started`). A daemon that ended with no stop is said to have crashed or been killed, and an
  office that never ran since the machine started is said as before. `D-424`
- **HA-5 Restart, and when.** `sudo kp restart` — a stop and a start by systemd; it refuses while a stage is in flight
  and names those it would interrupt; `sudo kp restart --now` interrupts them, and their seats are re-seated after the
  start. Use it when the daemon is wrong but its install is right: it reads its rules again, stalls are re-asked and
  seats re-seated. Prefer a quiet office. `D-423`
- **HA-6 Swap back, and when.** `sudo kp swap-back` — back to the daemon kept from before the last swap, with its commit.
  First the kept daemon's own fold reads today's log, with the rules of its commit; a log it cannot read is named and
  nothing is swapped — the daemon in force runs on. Use it when the new daemon itself is wrong — it fails at its start,
  or misjudges — and a restart cannot help; after it, the checkout stands at the kept commit. `D-444`

Neither `restart` nor `swap-back` acts on a daemon systemd did not start — a rehearsal's refuses both. Nothing of these is
tried on a live office by a seat: the first real `restart` is yours, on a quiet office.
