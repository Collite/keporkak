---
form: 1
kind: type
id: design
crafts: [design]
requires: [score]
instance:
  many: true
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## The fence", "## The decisions", "## Constraints the architecture must respect", "## The hero scenario", "## Parked", "## Parked for the architecture, and to confirm first", "## Forks closed by the Designer"]
---
## What it is
`design.md`: a coherent design that someone who was not there can work from. An effort may hold several designs, and
has exactly one master design: it may hand parts to other documents and keeps the whole, listing which document
carries which part.

## A reader checks
- Is it compact, with everything the agent that works next needs and nothing it must go looking for?
- Does it say what is being built and what is not — the fence?
- Is each decision one sentence, with its id?
- Are the constraints the architecture must respect there, in the shape of contracts where the brainstorming reached
  that far?
- Is the hero scenario there, as it runs in this design?
- Has each parked thing when to come back to it?
- Is what was parked for the architecture, and what is to confirm first, carried over from the closing record as it
  stands?
- Are the forks the Designer closed there?
- Does it point at the option notes and the log, and not repeat them?
- Is `detailed-design.md` self-sufficient: no ids of options or decisions, no "as discussed", no term that is not
  explained where it first appears?
- Has `detailed-design.md` full sentences, examples, the hero scenario told from start to end, and the reasons in
  prose, with why the main alternatives were not taken?
- Do `design.md` and `detailed-design.md` say the same thing?
