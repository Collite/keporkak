---
form: 1
kind: type
id: exit-review
crafts: []
personality: reviewer
requires: [plan, stage-list]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## What was checked", "## Findings", "## Can our working squad take this and deliver?"]
---
## What it is
The review of a whole design phase, written by the Reviewer; the only review that is mandatory. Its question is
"can our working squad take this and deliver?", and the design phase is finished when it finds that the set can
be passed on.

## A reader checks
- Is there a plan, in phases and stages?
- Do the first stages have task lists, and do these meet the criteria of a task list?
- Are there definitions of done and test approaches?
- Are there UX designs where UX is touched?
- Is everything ratified?
- Is everything consistent?
- Is the design without a gap to the plan that is to deliver it?
- Is every taken-over artefact checked against what is current?
- Is each artefact's made-from compared with the current version of that predecessor?
