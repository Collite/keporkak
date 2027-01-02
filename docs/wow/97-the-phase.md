# 97 — The phase

> A phase can be handed over as one file: its goal, its "done", its first stages and its budget. Inside that budget the
> Principal writes and changes the lists; at a budget's end the phase stops for the Admin. A phase never handed over keeps
> the rules it had. `S5.9, Amendment 136 · D-353 to D-356, D-364, D-383, D-387, D-427, D-428`

- **PH-1 What a hand-over is.** A file, `phase-p<n>.md` in the effort's folder of the project, that the Planner writes with
  the Admin: its front matter holds the `goal`, the `done` sentences each with an id, the first `stages`, the `border`, the
  `checks` by level (L1 the unit tests and lints, L2 the component run, L3 the live target), the `budget` — `stages`,
  `reserve`, `tokens`, `days` — the `positions` of the gauges it sets otherwise than the project and the company, and the
  settings' commit it was `planned_under`. `docs/templates/phase-handover.md` is one filled in; `just handover-check <file>`
  reads it as the office will and refuses what the office would: a `done` without an id, a stage that is not in the plan, a
  budget without a number, a gauge or a position that is not built. The phase before must have exited, its retro delivered.
- **PH-2 The Admin's four lines.**

      kp handover <file> --dry             # what the hand-over would do: its check, the phase before, the budgets, the positions
      sudo kp handover <file>              # the phase handed over: its budgets open, its positions stand, the Principal is woken
      sudo kp replan <file> [--completed] --reason <text…>
                                           # his own re-plan of a list; --completed records a stage not started as done by his word
      sudo kp reverse <copy>               # a changed done sentence put back, before the company's midnight

  `kp status` and `kp plan` show each phase handed over with what is left of its budgets; `kp budgets` shows each budget.
- **PH-3 What the Principal may do alone.** Inside the phase's budgets it writes the lists of the phase in the project
  checkout and names each by `re-plan`, with its reason: the office counts the list as a proposal's (the fence, the tasks
  within the caps, every test with its level) and refuses one it cannot count, with what it could not read; it commits and
  pushes the list, tells the stage's coder at work, and writes the phase's block of the plan — its overview and its chart —
  again. It writes the plan's rows of an effort with a phase handed over, and of no other. It asks the phase's exit: each done
  sentence answered, the phase retro delivered, the testing stage — `kind: testing`, the phase's last, with no cap of tasks and
  paid from the reserve — exited. The TeamLead proposes the stages as before, and the Admin still approves each (S5.12 changes it).
- **PH-4 What stops for the Admin.** A budget's light — its last quarter — wakes the Principal, who owes him a re-plan. At the
  end of any budget the phase is `stopped`, a hold whose release is his: what is in flight runs to its exit, nothing new is
  proposed; his top-up (`sudo kp budget <name> +<n> <phase>`), or a re-plan he signs, opens it again. A re-plan that changes a
  done sentence — a stage's or the phase's — takes effect at once and is copied to him with both wordings; until the company's
  midnight `sudo kp reverse <copy>` puts those sentences back, leaves the rest and tells the Principal; at midnight the copy
  closes and nothing else happens. The phase's exit is his to approve, and at it the phase's records go into the project.
- **PH-5 A gauge moved without `--now`** waits for the next hand-over: a phase handed over after the move reads it; one handed
  over before it, or never, reads what it read. A position the hand-over sets is the phase's own, and the later of the hand-over
  and a move said `--now` is in force (GA-4).
