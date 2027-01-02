---
# The hand-over of a phase (S5.9; architecture.md §10.12): `phase-p<n>.md` in the effort's folder of the project, written by the
# Planner with the Admin and handed over with `sudo kp handover <file>`. The office reads only this front matter; check it first
# with `just handover-check <file>`. One filled in, for the toy's phase P2:
goal: The library parses and formats a duration, and a small service shows it.
done:  # each sentence with its id; a changed sentence is shown to the Admin, who may put it back until midnight
  - D1: S2.1 and S2.2 exited, each through the office
  - D2: the demo answers a duration on bp-dsk, QA's fixture saved
stages:  # the first stages, rows of this phase in the effort's plan.md; the Principal adds the rest by re-plan
  - S2.1
  - S2.2
border: rolls none · live bp-dsk · touches none
checks:  # what is checked at each level (architecture.md §10.13)
  L1: the unit tests and lints, on every pull request
  L2: the component run, QA's, before each merge
  L3: the demo on bp-dsk, in the testing stage
budget:  # stages: proposals · reserve: stages the testing stage may cost · tokens: of the phase's turns · days: company days
  stages: 4
  reserve: 1
  tokens: 20000000
  days: 6
positions:  # only the gauges this phase sets otherwise than the project and the company; `positions: {}` for none
  stops: careful
planned_under: 1a2b3c4  # the commit of the settings the phase was planned under
---

# TOY — P2 The library, handed over

The Planner's prose for the Principal: why this phase, what it must not break, what to watch. The office reads none of it.
