---
form: 1
kind: craft
id: planning-the-build
makes: [plan, stage-list, tasks-overview]
handles: ["the effort's design.md and control-room decisions", "open questions", "triaged Found lines"]
resources: [project-repo, code-repo]
made_from: ["Collite/keporkak:skills/planning/SKILL.md at 0085c1a"]
---
## How

Output lives in the effort's folder of the **project repo**, never in a code repo. Read the effort's `design.md` and
control-room decisions first; cite them (`Realizes: D-…`).

### The plan

`plan.md` — phases and stages: per phase the deliverable, the pins it
builds on, and the exact DONE evidence — attemptable at that phase's end. Never plan a later phase's component as a
"preview"; stub with a fixture or move the stage. A Mermaid dependency chart of the phases (solid = needs the exit,
dashed = the frozen contract suffices); waves are gates. No person-lanes.

Ask before writing lists: open questions go in a section with a stated default each.

### Stage lists — one file per stage, in the skeleton

Use the template of the type `stage-list` exactly. The executor that reads it may add nothing: it
ticks boxes, appends `done <sha>`, writes Found lines and Retro notes, and stops at the fence.
- **Size.** 6–16 tasks, cut by what can be tested together; a task is ½–1 day with one observable result; a stage is one PR and ≤ 8 working days.
- **Walk the contract before cutting (PL-18).** The header cites every contract section the tasks touch. Walk each
  task against those sections — what it reads, what it writes, where each value comes from — before cutting the list.
  A task that needs something no contract names means the list is not cut yet: fix the contract first. Walk an
  amendment too: before Bora rules on one that changes how a message is judged, walk it against every rule on master
  it reaches — each declared emit, each kind's addressee and cap, each expiry — and bring `check-rules.py`'s output on
  a copy of the rules with the edit applied.
- **Specific about the result and its test — not the implementation.** Name interfaces, behaviours and acceptance;
  do not pre-decide detail the executor can read from the code; avoid file paths and line numbers that go stale. A
  specs task names ≤ 5 behaviours.
- **Tests first.** T1 is specs. Write each behaviour
  as the sentence that will become the spec's name — Bora reads
  those specs to see that the stage was done, so name behaviours a person would recognise, at most five. Build stages verify with mocked unit and component tests. Anything that needs a real
  dependency is a **certification stage** with a live DONE line, placed where the plan needs it. Mark each live task `[QA]`: only the QA seat
  touches the live target or a browser — say what to verify and which fixture to save.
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
- **A check's ready names its environment (PL-27).** A check's "ready" names whose environment it ran in. A list for a
  stage a seat carries is handed over only when its Pre-flight has been run from a seat's environment on that office.
  `D-134`
- **Read the rulesets before a run that merges (PL-28).** Before a run that merges, the repository's rulesets are read
  for options its host has added since they were made. `D-137`
- **A walker's pass is not "worked" for what the walker does not play (PL-30).** A worked edit that changes what a seat
  with no stage does, or that adds an effect, is not called worked on the walker alone: it is played on the fixture or
  by the daemon's player — or it says that it was not, and names the task that will. The walker has a stage in every
  walk, builds no message record, checks no `by` and plays no wake, wait or expiry. `D-143, D-146`
