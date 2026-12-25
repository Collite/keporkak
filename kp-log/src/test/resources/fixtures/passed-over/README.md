# Logs a later daemon may write (KP S5.2 T1)

Each folder is a project checkout whose office `panda` has one file, `mail/_office/panda-2026-12.jsonl`: fifteen lines
as master's daemon writes them (a `rules` record, a seat's transition, a robot's `session-report` delivered and its
seat started, a `read`), each judgement closed — and, among them:

- `a-unknown-event/`: two records of events master does not know — `service` (seq 16, a judgement of its own) and
  `budget` (seq 20, inside a judgement, after a `fact` and a seat's `transition` that the fold keeps), shapes of
  Amendment 122's draft;
- `b-unknown-record-field/`: `settings` on the `rules` record (seq 1) and `day` on the `delivered` record (seq 7);
- `c-unknown-message-field/`: `phase` on the message (seq 6);
- `d-unknown-kind/`: a message of the kind `stuck`, which master's rules do not declare (seq 16), its `delivered`
  record and its judgement.

`APassedOverLineSpec` (kp-log) folds them; `AStartPassesOverSpec` (kp-mailroom) starts a mailroom on them.
