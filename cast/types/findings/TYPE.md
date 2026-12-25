---
form: 1
kind: type
id: findings
crafts: []
personality: reviewer
requires: []
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Findings"]
---
## What it is
What a Reviewer found when it read artefacts. Each finding measures an artefact against its type.

## A reader checks
- Does each finding name the artefact it is about?
- Is each finding measured against that artefact's type, and not against what the type takes for granted?
