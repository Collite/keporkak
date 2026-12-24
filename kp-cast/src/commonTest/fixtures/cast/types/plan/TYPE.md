---
form: 1
kind: type
id: plan
crafts: [planning]
requires: []
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## 1. Phases", "## 2. Stages per phase", "## 3. Dependency chart"]
---
## What it is
The phases of an effort and the stages of each.

## A reader checks
- Does each phase name its stages?
