# 90 — Budgets

> The shape is ruled (BU-4); the numbers are Bora's to set in planning.

- **BU-1 The mandate.** The Pool Manager monitors subscriptions, limits and consumption; directs work to seats with
  the budgets in mind; informs Bora and warns early when budget may become a constraint; enforces the constraints Bora
  sets, per subscription, per machine, or both. `coding-squad brief`
- **BU-2 Where the numbers come from, and how a turn is counted.** A turn's tokens arrive from the driver in four
  parts — input, output, cache write, cache read — and a turn counts their sum weighted by `usage.weights` of
  `pool/budgets.yaml`, each part against an input token (a cache read a tenth of one, an output token five), rounded to
  a whole number; a part the agent did not report counts zero. That count is what `seat.usage` returns, what a walk's
  `tokens` bounds and what the daily median sums; each turn's end leaves one record with the count and its four parts.
  How full a subscription is comes from the vendor's own words, as the agent passes them (`budget.consumption`): the
  daemon asks no endpoint of the vendor's and derives no fraction of its own. `KP 06` · `D-92, D-116`
- **BU-3 A budget jump is an anomaly** that pauses provisioning while Bora is absent (`70` EN-9). `D-28`

- **BU-4 The shape is slot limits per dimension** — in total, per subscription, per office, per effort — in
  `pool/budgets.yaml`, reloaded when changed, enforced as guards on `session-request` and `assign`. `D-39`

## A cap with an owner (S5.5, Amendment 131)

- **BU-5 What a budget is.** A cap of the rules — a number that refuses a message when it is reached — with an owner: how
  much there is to start with and when it starts again (a stage, or the company's day), how much is left, a light that goes
  on before it runs out, and who may add to it and from what. The start is a table, `budgets:` of
  `rules/engagement.yaml`; what is spent and moved are `budget` records on the log, and what is left is read from them.
  **The caps still rule**: a budget refuses nothing a cap does not refuse, and a top-up moves the budget, not its cap,
  until the gauges (S5.8). A refusal at a spent cap names the budget and its owner, and writes no hold. `D-407, D-460`
- **BU-6 The first set, with owners.** `fix_rounds` — a stage's two, the coder's, the TeamLead's to own; the Principal's
  grant gives the stage's one `grants`, your ruling adds one · `status_reports` — six a day of each seat that sends them,
  owned by its manager (the TeamLead's and the Principal's are yours) · `stops` — a stage's two, the TeamLead's; the third
  is yours to give · `stuck` — three `STUCK:` lines of a stage's coder, the TeamLead's · `retro_wakes` (six a day) and
  `reaper_wakes` (three a day) — yours · `management` — forty turns a day of the TeamLead's and of the Principal's seat,
  booked by the kind that woke each turn (`turns:`); every other turn and its tokens go to its stage's `turns`, only
  counted. A day is the company's local day: in Prague it turns at 23:00 UTC, for a cap's day and a budget's alike.
  `D-415, D-417`
- **BU-7 The light.** On at the last quarter of what a budget may spend, at the latest when one unit is left — of three,
  after the second. It is told once, when it turns on: the Pool's robot (POOL-25) sends `budget-light` to the owner, with
  what is left and the line that adds to it; your own lights are lines of your inbox. `kp status` names the budgets whose
  light is on (`lights:`). `D-416`
- **BU-8 Your three lines.**

      kp budgets                                   # each budget spent from: whose, what is left, its light, when its window ends
      sudo kp budget <name> +<n> [<stage | seat>]  # add n units — yours come from nothing; kp budget <name> shows its movements
      sudo kp budget reset-day                     # every budget of a day begins its day anew, one record each

  A seat whose role a budget's `tops_up` names sends `top-up` itself, from its own budget of what `from` names: units are
  moved, never made, but by you.

## Open — to be ruled
The numbers of the slot limits · warning thresholds in
numbers · what "warn early" means in days · whether a cap pauses or only warns.
