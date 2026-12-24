---
form: 1
kind: type
id: stage-list
crafts: [planning]
requires: [plan]
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Scope fence", "## Tasks"]
  command: "scripts/list-check.py"
---
## What it is
One stage's tasks, its fence and what is done when it is done.

## A reader checks
- Does each task say what is done when it is done?
