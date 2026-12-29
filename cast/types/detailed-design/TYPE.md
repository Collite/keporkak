---
form: 1
kind: type
id: detailed-design
crafts: [design]
requires: [design]
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: []
---
## What it is
`detailed-design.md`: the design told for a person who was not in the brainstorming. It is made from a design and says
the same thing; the design keeps the whole and the ids, this one the full sentences.

## A reader checks
- Is it self-sufficient: no ids of options or decisions, no "as discussed", no term that is not explained where it
  first appears?
- Has it full sentences, examples, the hero scenario told from start to end, and the reasons in prose, with why the
  main alternatives were not taken?
- Does it say the same thing as the design it is made from?
