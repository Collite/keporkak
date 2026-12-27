---
form: 1
kind: type
id: stage-list
crafts: [planning-the-build]
requires: [plan]
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Scope fence", "## Pre-flight", "## Tasks (tick right after landing; append one line `done <sha>` per task; edit nothing else)", "## DONE (observable on the PR's head at the hand-off, all required)", "## Exit", "## Found while doing (one line each; the Principal triages — the executor never acts on these here)", "## Retro notes (one line each: looked for and not found · a check that did not catch · an expensive tool call)"]
  command: "scripts/list-check.py"
---
## What it is
One stage's list, one file per stage. The command is for two rules. PL-21: every file, recipe and rule id the list names
is cited as it is on master, or the list says "to be confirmed in T1". PL-26: a list a daemon will carry is read against
`assignment-proposal`'s requirements before it is handed over.

## A reader checks
- Does T1 name its seam — the interface the specs observe (PL-19)?
- Is each DONE item seen on the PR's head, and is what only the merge shows — CI on master, a release, a deploy — an
  Exit line (PL-20)?
- Does a DONE item or a T1 sentence about a class name the class and the edges its spec must reach — two or more
  members, the last one, each order, a non-empty inbox (PL-22)?
- Does a certification walk run each plural of its phase's DONE line with two or more members (PL-22)?
- Does each DONE item state the property and leave the number to the report ("every cut after a waking judgement", not
  "the seven cuts"), with no number taken from data that changes?
- Are the Pre-flight's paths the files its tasks name, and does a list built from triaged Found lines name their
  `_closed/` file, which its executor may then read?
- Has the list `## Where it breaks` (PL-29)?
