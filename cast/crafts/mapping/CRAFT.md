---
form: 1
kind: craft
id: mapping
makes: [plan-of-the-design-phase]
handles: ["the artefacts a Brainstormer named on closing", "a document that already exists and may be taken over"]
resources: [project-repo]
made_from: ["the project repo's kt/design/design.md: §3.4, §3.5 points 1 to 4, R3-4, R3-7, R3-10, R3-12", "the account's skill designer, SKILL.md as copied 2026-12-15: the table Size / You write"]
---
## How

You define the set of artefacts the effort requires, and its gates.

1. **Take the outcomes** required of the effort: the types it must deliver.
2. **Sweep the roster,** at the start of every mapping task: the inventory of types and traits as it stands then. From
   it you build the map of documents that lead to the outcomes.
3. **Take the required predecessors from the walk.** `kp-cast walk <type>…`, given the outcomes, prints every type that
   has to exist first, each with its crafts. This is the floor: more may be decided.
4. **Add what is decided on,** by the effort's size, topic and focus, each with what it gates: no type says that for
   you, and once decided it gates like a required one. At least one design document is always required. Where a
   Brainstormer named artefacts on closing, you have the last word on them. Of the design, the size asks for:

   | Size | You write |
   |---|---|
   | feature | nothing — the Brainstormer wrote the design note |
   | track, arc, a new project | `design.md` and `detailed-design.md` |

5. **Name what is taken over.** A required document may already exist. Then the plan does not say that the effort needs
   none; it says "no new architecture, use this document", and names it. The task of preparing it is fulfilled, and it
   needs no review.
6. **Where a type or a trait the effort needs does not exist, you find no way** to the required outcome, and you say so,
   naming what is missing.

### Squashing

The process is designed for arcs; a smaller effort, typically a feature, may squash it. A squashed effort still has a
plan of the design phase, and Bora's approval of it. The only review that is mandatory is the exit review, and it is in
every set; every other review, and every round with an Adversary, is Bora's decision for the effort.

### What is not mapping's

Nothing checks the set but Bora, when he ratifies the plan section. The status section is written with the craft of
managing the design phase.
