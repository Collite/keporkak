---
form: 1
kind: craft
id: design
makes: [design, detailed-design]
handles: ["an Adversary's record", "the Reviewer's findings", "Bora's remarks", "a closing record that has moved since you extracted"]
resources: [project-repo]
made_from: ["the account's skill designer, SKILL.md as copied 2026-12-15: The two documents, extract, revise"]
---
## How

### The two documents

**`design.md` — for the agent that works next,** the Architect, or the Planner where the size has no architecture.
Compact. It holds everything that agent needs and nothing it must go looking for.

It points at the option notes and the log; it does not repeat them.

**`detailed-design.md` — for a person who was not in the brainstorming.** Self-sufficient: no ids of options or
decisions, no "as discussed", no term that is not explained where it first appears. Full sentences, examples, the
hero scenario told from start to end, and the reasons in prose — including why the main alternatives were not taken.
A stakeholder reads this and nothing else.

The two say the same thing in two registers. Where they differ, that is a defect of yours; `design.md` is the one the
next agent follows.

### extract

1. Read the closing record first, then what it tells you to read first, then the rest, then the decisions it cites
   in the log.
2. List the rulings as they stand now, each with the decisions that carry it. Mark what was amended, what is
   parked and what is open.
3. Write what the size asks for.

   For a workstream opened after its effort's design closed, write `NN-<workstream>-design.md` and
   `NN-<workstream>-detailed-design.md` instead, with one NN, and list the places they change in the effort's
   `design.md`, `detailed-design.md` and the rulebook.

### revise

Your input is your own documents and one of: an Adversary's record, the Reviewer's findings, Bora's remarks, or a
closing record that has moved since you extracted — then change what the new rulings change, and nothing else. From
an Adversary's record:

- **standing and accepted** — change the design so that the objection no longer holds;
- **answered by Bora from outside the document** — fold the answer into the document, where a reader would ask.
  The next reader will ask the same;
- **standing and not accepted, answered by the document, withdrawn** — leave the text as it is.

List each change with what caused it. An objection that needs a new ruling is not yours to settle: name it as a
question for the Brainstormer and leave the text as it was. Then set `checked` in each document's front matter,
naming the record, and say in your report whether another round with the Adversary looks worth it. Whether there is
one is Bora's call.
