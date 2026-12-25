---
form: 1
kind: type
id: plan
crafts: [planning-the-build]
requires: [architecture, contracts]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## 1. Phases", "## 2. Stages per phase", "## 3. Dependency chart"]
---
## What it is
`plan.md`: phases and stages.

## A reader checks
- Has each phase its deliverable, the pins it builds on, and the exact DONE evidence?
- Is the DONE evidence attemptable at that phase's end?
- Is the plan free of a later phase's component as a "preview"?
- Is there a Mermaid dependency chart of the phases (solid = needs the exit, dashed = the frozen contract suffices)?
- Is it without person-lanes?
