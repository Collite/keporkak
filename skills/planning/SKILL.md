---
name: planning
description: Turn a converged design into architecture, contracts, a phased plan and per-stage task lists in the mandatory stage-list skeleton. Use when the user asks to "prepare a plan", "plan this", "prepare the tasks / task lists", "cut a stage", "re-cut", or when a design.md exists and implementation is next. Not for exploring options — that is the design skill.
---

# Planning

Output lives in the effort's folder of the **project repo**, never in a code repo. Read the effort's `design.md` and
control-room decisions first; cite them (`Realizes: D-…`).

## 1. Three artefacts before any task list
1. `architecture.md` — components, module dependencies, deployment, tech stack, build/test/deploy flow, diagrams.
2. `contracts.md` — every API, DTO, schema, event and persisted shape in full. The source of truth across boundaries.
3. `plan.md` — phases and stages ([references/plan.md](references/plan.md)): per phase the deliverable, the pins it
   builds on, and the exact DONE evidence — attemptable at that phase's end. Never plan a later phase's component as a
   "preview"; stub with a fixture or move the stage. A Mermaid dependency chart of the phases (solid = needs the exit,
   dashed = the frozen contract suffices); waves are gates. No person-lanes.
Ask before writing lists: open questions go in a section with a stated default each.

## 2. Stage lists — one file per stage, in the skeleton
Use [references/stage-list.md](references/stage-list.md) exactly. The executor that reads it may add nothing: it
ticks boxes, appends `done <sha>`, writes Found lines and Retro notes, and stops at the fence.
- **Size.** 6–16 tasks, cut by what can be tested together; a task is ½–1 day with one observable result; a stage is one PR and ≤ 8 working days.
- **Walk the contract before cutting (PL-18).** The header cites every contract section the tasks touch. Walk each
  task against those sections — what it reads, what it writes, where each value comes from — before cutting the list.
  A task that needs something no contract names means the list is not cut yet: fix the contract first. Walk an
  amendment too: before Bora rules on one that changes how a message is judged, walk it against every rule on master
  it reaches — each declared emit, each kind's addressee and cap, each expiry — and bring `check-rules.py`'s output on
  a copy of the rules with the edit applied.
- **A DONE item states the property; the report gives the number** ("every cut after a waking judgement", not "the
  seven cuts"): never a number taken from data that changes.
- **Cite what you name from master (PL-21).** Every file, recipe and rule id the list names is cited as it is on
  master, or the list says "to be confirmed in T1".
- **A sentence about a class names the class and its edges (PL-22).** A DONE item or a T1 sentence about a class
  names the class and the edges its spec must reach — two or more members, the last one, each order, a non-empty
  inbox. A certification walk runs each plural of its phase's DONE line with two or more members.
- **The Pre-flight's paths are the files its tasks name.** A list built from triaged Found lines names their
  `_closed/` file, which its executor may then read.
- **Specific about the result and its test — not the implementation.** Name interfaces, behaviours and acceptance;
  do not pre-decide detail the executor can read from the code; avoid file paths and line numbers that go stale. A
  specs task names ≤ 5 behaviours.
- **Tests first.** T1 is specs and names its **seam** — the interface the specs observe (PL-19). Write each behaviour
  as the sentence that will become the spec's name — Bora reads
  those specs to see that the stage was done, so name behaviours a person would recognise, at most five. Build stages verify with mocked unit and component tests. Anything that needs a real
  dependency is a **certification stage** with a live DONE line, placed where the plan needs it. Mark each live task `[QA]`: only the QA seat
  touches the live target or a browser — say what to verify and which fixture to save.
- **DONE is checkable at the hand-off (PL-20).** Each DONE item is seen on the PR's head; what only the merge shows —
  CI on master, a release, a deploy — is an Exit line.
- **The three lines.** `rolls:` what the stage releases · `live:` where its DONE is observed · `touches:` which design
  border it crosses by plan (normally `none`). They decide what happens after PASS.
- **The fence.** In scope (one sentence) · out of scope (neighbouring stages by name) · stop conditions with ids
  `SC-1…SC-9` plus stage-specific ones. A need in another repo is a stage in that repo's plan; a pin moves only in a
  pin stage (bump · build · publish · roll).
- **Library help.** Where a task touches a complex library, point at current documentation (context7), a cloned
  source, or a named example — see the ecosystem profile.
- **Read back before it is handed over (PL-24).** A list is handed over only after its last edit is read back where its
  executor will read it. `D-97`
- **A worked edit says what ran its walks (PL-25).** A worked edit of `rules/`, `robots/`, `pool/` or a walk says which
  of the walker and the daemon's player ran its walks, and what the other would have to show. `D-124`
- **A carried list is read against its proposal (PL-26).** A list a daemon will carry is read against
  `assignment-proposal`'s requirements before it is handed over. `D-128`
- **A check's ready names its environment (PL-27).** A check's "ready" names whose environment it ran in. A list for a
  stage a seat carries is handed over only when its Pre-flight has been run from a seat's environment on that office.
  `D-134`
- **Read the rulesets before a run that merges (PL-28).** Before a run that merges, the repository's rulesets are read
  for options its host has added since they were made. `D-137`
- **A decision says whether the rulebook gets it (PL-29).** Every decision says `→ rulebook: yes` or `→ rulebook: no`; a
  ruling says what it was checked against, or that it was not. A list has `## Where it breaks`. `D-141`
- **A walker's pass is not "worked" for what the walker does not play (PL-30).** A worked edit that changes what a seat
  with no stage does, or that adds an effect, is not called worked on the walker alone: it is played on the fixture or
  by the daemon's player — or it says that it was not, and names the task that will. The walker has a stage in every
  walk, builds no message record, checks no `by` and plays no wake, wait or expiry. `D-143, D-146`
- `tasks-overview.md` ([references/tasks-overview.md](references/tasks-overview.md)) indexes the lists and is the
  executor's entry point.

## 3. STATUS
Create or update `STATUS.md` (frontmatter incl. `stream` and `lane`; ≤ 10 lines of position). Planning is not complete
until both fields are set. Rebuild the register.

## 4. Keeping a plan alive (Planner in design sessions; Principal at runtime)
- Triage each Found line: resume · issue · a new stage · drop. Fold the outcome into the list text, move the triaged
  lines to `_closed/<list>-found-<yymmdd>.md`; Found returns to empty. Keep the list under 300 lines.
- At runtime you may add, delete, split and merge tasks within the size rules, and cut pin stages. You may not change
  a contract, the architecture, the UX or a library choice — that is a flag for Bora and the design squad.
- At every phase exit: refresh the chart, check the profile's floors, roll STATUS over.
- **Who decides what (PL-23).** Tier A — the Principal decides and logs it as a D-n; Bora hears of it in the status
  report: an as-built clarification of the contract, a triage outcome, placing a follow-up in a stage already cut.
  Tier B — the Principal applies it, and it stands unless Bora objects: a contract line that changes behaviour, a new
  repair stage, the order of stages. Tier C — Bora's yes before any work: an edit to `rules/`, `robots/` or `pool/`,
  anything that spends his tokens or needs `sudo`, a phase's exit, a retro's triage, a change to the plan. Below
  them, tier 0 is the coder's `choice:` line. Each D-n names its tier; one that changes a seat's instructions says
  "→ rulebook", and `just owed` lists each such D-n that no changelog line names.

## 5. A phase handed over (S5.9; docs/wow/97-the-phase.md)
- **The hand-over** is one file, `phase-p<n>.md` in the effort's folder, the Planner's with Bora: its front matter holds the
  goal, the `done` sentences each with an id, the first stages, the border, the checks by level, the budget (`stages`,
  `reserve`, `tokens`, `days`), the positions it sets otherwise and the settings' commit it was planned under
  ([docs/templates/phase-handover.md](../../docs/templates/phase-handover.md)). Check it with `just handover-check <file>`;
  Bora hands it over with `sudo kp handover <file>` once the phase before has exited.
- **Inside its budgets the Principal writes the lists** and names each by `re-plan` with its reason; the office counts it,
  commits and pushes it, and writes the phase's block of `plan.md` — its overview and its chart — from the hand-over and the
  lists. A list's `after:` on its `rolls:` line is what the block's `after` cell says; `kind: testing` marks the phase's last,
  testing stage. The Principal writes the plan's rows of an effort with a phase handed over, and of no other.
- **Levels.** Every test a list names carries `[L1]`, `[L2]` or `[L3]` after it, and the head's `gate:` line names the tests of
  its pull request's gate; in a phase handed over a test with no level fails the list check, in any other it is advice.
- **What stops for Bora**: a budget's end (the phase stops until his top-up or a re-plan he signs), a changed done sentence
  (copied to him, his to put back until midnight), the phase's exit (the Principal asks it, he approves it).
  A phase never handed over is planned as before.

Rules behind this skill: rulebook chapters 20 (planning) and 30 (execution).
