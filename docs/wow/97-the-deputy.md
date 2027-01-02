# 97 — The Deputy

> What an instruction to the Deputy is, the Admin's lines, what it can never touch, and what he sees in the morning. The
> guard is `rules/engagement.yaml:for_the_admin`; the kinds are `rules/message-kinds.yaml`'s; the robot is
> `robots/deputy.yaml`; the persona `agents/deputy/AGENT.md`. `S5.10, Amendment 137`

## What an instruction is

- **DE-1 An instruction is a file you sign.** A delegation: its `id`, a `pattern` of what it covers, your own `words`,
  and — only if you give them — an end (`ends:`) and a budget (`budget: {units: <n>, per: seat | day}`). Signed, it is
  written into the company's settings folder, `delegations/<id>.yaml`, committed and pushed; the office reads it at that
  commit, never as the working file is. Nothing is in force until you sign the first one. `D-367, D-370, D-430`
- **DE-2 The pattern reads only what the office observes of an item.** `{item: kind}`, `effort`, `phase`, `stage`,
  `repository`, and `seat` — the seat that asks — compared with `eq`, `ne` or `in`, joined by `any` and `not`. No other
  field, and never an item's words: a pattern that names one is refused when it is loaded, with the field named. An
  item whose text says it is covered is judged by its fields alone. `D-382`
- **DE-3 Your words can only narrow.** The Deputy's seat reads them for an item the pattern admits, and acts only where
  they plainly cover it. Where they do not, it does not act. `D-369, D-382`
- **DE-4 The guard holds the Deputy, not its model.** Its act is the kind you would send, in reply to the item and naming
  the delegation. The office lets it through only while the item still waits for you, the kind is not reserved to you,
  the item is no ruling-request a seat asked, the delegation is in force and not ended by reversals, its pattern admits the item, and its budget has a unit left.
  The first that fails refuses the act, named. `D-432`
- **DE-5 A budget, or the Deputy's own.** A delegation's own budget counts its acts a day — for each asking seat, or in
  all. One with none spends the Deputy's day budget, `deputy_acts`. A spent budget refuses the act and holds nothing:
  the item stays yours. Under a delegation that admits it, the Deputy may top up a budget that is yours to top up, the
  Retro's and the Reaper's included. `D-370, D-456`

## Your lines

- **DE-6 Read it before you sign it.** `kp delegate <file> --dry` — what it admits in plain words, its end, its budget,
  what it can never touch, and which of the items open now it would have covered. Nothing is sent. A file the loader
  would refuse prints the loader's words.
- **DE-7 Sign it.** `sudo kp delegate <file>` — the kind `delegate`, signed; its settings write answers with the commit
  in force. Signed again, a delegation two reversals ended is given back.
- **DE-8 Take it back.** `sudo kp undelegate <id>` — its file taken out at a new commit; the Deputy acts under it no more.
- **DE-9 See them.** `kp delegations` — each in force with its words, its end, what is left of its budget today, its acts
  and its reversals; then the ledger: every act and every advice, what you did after it, agreed or not.
- **DE-10 Reverse an act.** `sudo kp reverse <act> minor` — recorded and counted against the act's delegation. What has an
  undo is undone — units a top-up added are taken back; what has none stays, and `kp` says so (a seat re-seated stays
  re-seated). Two reversals under one delegation end it: you are told, and the file is not edited. `D-369`
- **DE-11 Your merge.** `sudo kp admin-merge <stage> --reason <text>` — the office merges the stage's pull request by your
  word and records what it passed over: the review, the checks' state, the unticked tasks. It does not pass over a
  conflict, GitHub's own refusal, or a pull request that is not found. A merge you did by hand is HA-7's line instead. The
  Deputy may do it only for the repositories the company's settings' `delegable` names — none until you name one.
  `D-379, D-462`

## What it can never touch

- **DE-12 Reserved to your own signature.** A gauge's move (`gauge-move`), an allotment (`budget-set`), the day begun anew
  (`reset-day`), your absence (`away`), a delegation given or taken back (`delegate`, `undelegate`), a reversal
  (`reverse`), the Admin's merge where you named no repository (`admin-merge`), and whatever `kp as` sends (`as-role`). A
  delegation whose pattern could admit one is refused when it is loaded; an act of one is refused at the guard,
  whatever the words say. S5.9 marks its own. The first kind built for the approval of a rule text or a credential
  carries the mark too. `D-367, D-369, D-396, D-433`
- **DE-12a A seat's ruling-request is yours.** The Deputy never answers a ruling-request a seat asked — the Principal,
  the TeamLead, a coder, QA or any other seat: that is where a rule text, a fence or a credential comes to you. A
  delegation whose pattern could admit one is refused when it is loaded, the reason named; an act on one is refused at
  the guard. A ruling-request a robot raised stays delegable — the first delegation re-seats on the pool's. This holds
  for ruling-requests only: a seat's stage proposal, recut or classify-request may still be delegated. `D-367, D-369,
  D-370; your ruling m-dsk-038501`
- **DE-13 No restart.** A restart of the office is an act on the service, yours alone: the Deputy never restarts it, and
  a dead daemon is started again by systemd. `D-454`

## In doubt, and while you are away

- **DE-14 In doubt it does not act.** The item reaches you as any item does, and the Deputy adds its `advice`: what it
  would have done, as the line you type, and its question. Your answer to the item is kept with the delegation — the
  ledger — and the Deputy reads it the next time. `D-370`
- **DE-15 An item never waits on both.** An item is yours from its delivery: nothing of it waits on the Deputy's seat. If
  the seat cannot start, fails, or says nothing, you answer the item as before. If you answer while the seat is still
  thinking, your word stands: its act is refused, and no refusal of its day counts it.
- **DE-16 Away or here, the same.** The Deputy's robot is active whether you are there or not, and only wakes its seat:
  for an item a delegation admits, once, fresh. What it did by itself while you were away — hold what waits for you,
  a queued stage's yes, an anomaly's stop, the digest — it still does, only then. An item no delegation admits reaches
  you as before. `D-431`
- **DE-17 Earned trust.** After ten agreements in a row on one kind — acts you did not reverse, advice you followed — the
  Deputy may propose a delegation for it, once: the file as it would be, and the line to sign it. You decide. A
  reversal or a disagreement starts the count again. Silence is not agreement. `D-369`

## What you see in the morning

- **DE-18 The day's acts.** `kp inbox` shows, under what waits for you, the Deputy's acts of the company's day — each
  "the Deputy, for you, under <delegation>", what it did, on which item — each with the line that reverses it. They ask
  nothing. `kp delegations` holds the whole ledger.
