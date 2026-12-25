---
form: 1
kind: type
id: tasks-overview
crafts: [planning-the-build]
requires: [plan]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Progress", "## Standing references", "## Known gaps"]
---
## What it is
`tasks-overview.md` indexes the lists and is the executor's entry point.

## A reader checks
- Does it index the lists?
- Can the executor enter by it: does it say what to read, and in which order?
