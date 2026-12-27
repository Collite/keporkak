---
form: 1
kind: type
id: contracts
crafts: [technical-architecture]
requires: [architecture]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## APIs", "## DTOs", "## Schemas", "## Events", "## Persisted shapes"]
---
## What it is
`contracts.md`: every API, DTO, schema, event and persisted shape in full. The source of truth across boundaries.

## A reader checks
- Is every API there, in full?
- Is every DTO there, in full?
- Is every schema there, in full?
- Is every event there, in full?
- Is every persisted shape there, in full?
