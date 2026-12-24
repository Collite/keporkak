---
form: 1
kind: type
id: findings
crafts: []
personality: reviewer
requires: [plan]
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Findings"]
  sections: [findings]
---
## What it is
What a review found.

## A reader checks
- Does each finding name its file?
