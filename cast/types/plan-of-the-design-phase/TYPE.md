---
form: 1
kind: type
id: plan-of-the-design-phase
crafts: [mapping]
requires: [design]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: []
  sections: [plan, status]
---
## What it is
Which artefacts an effort's design phase makes, and in which order: one document per effort, which the master design
refers to. Its **plan** section is the set and its gates, and Bora ratifies it; nothing else checks the set. Its
**status** section is each artefact of the set with its state: it is mechanical, a Reviewer verifies it, and it is not
ratified. A change of status does not change the plan section and needs no new ratification.

## A reader checks
- Is it the effort's only one, and does the master design refer to it?
- Does the plan section hold the set, and for each artefact what gates it?
- Does the status section give each artefact of the set its state, and judge nothing?
- Is every required document that is not made anew named as taken over, and not called unneeded?
- Is the exit review in the set, and is every other review in it one that Bora decided on?
- Where the effort is squashed, is there still a plan section for Bora to ratify?
