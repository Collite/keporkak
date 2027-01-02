# 96 — Gauges and settings

> The shape is ruled (D-406, D-418 to D-422, D-457); the numbers in each column are the Admin's to set at the review of S5.8.

- **GA-1 What a gauge is.** A limit of the rules that you can move without editing a rule: a table in `gauges:` of
  `rules/engagement.yaml`, one column per position, each column holding the values the rules write. A gauge only
  chooses among those values; it adds no arrow and no kind. Moving a gauge is one signed line, and the office judges the
  next message by the new position. A position the table does not yet fill says `not built`, and the loader refuses a
  setting that names it. `D-406, D-418, D-457`
- **GA-2 Two columns, two presets.** Each table has Bora's column (`bora`, the preset in force where nothing names
  another) and the careful preset's (`careful`). Where the budget decides (Bora's column) what is left of the budget
  refuses, and a top-up raises it: `sudo kp budget <name> +<n>` lets one more through. Where the cap decides (the careful
  column) the uses in the window are counted against the table's value, and a top-up changes nothing. `D-457`
- **GA-3 The first set.**

      gauge            what it limits                                    bora                careful
      approves         the class a kind goes under where its cases say   merge C, deploy C   merge B, deploy B
                       none (the autonomy profiles until S5.8)           others as today     others as today
      fix_rounds       a stage's fix rounds before a grant is asked      2, budget decides   2, cap decides
      stops            a stage's stops                                   2, budget decides   2, cap decides
      status_reports   a seat's status reports of a day                  6, budget decides   6, cap decides
      stuck            the TeamLead's wakes for a stage's STUCK: lines    3, budget decides   3, cap decides
      retro_wakes      the Retro's wakes of a day                         6, budget decides   6, cap decides
      reaper_wakes     the Reaper's wakes of a day                        3, budget decides   3, cap decides

  `approves` has two more positions named and not built: `assisted` (merges run without you) and `autonomous`
  (assignments queue; merges and deploys run without you). A wake past its limit is not refused: it waits, a hold whose
  release is a top-up (`stuck`, `retro_wakes`, `reaper_wakes`). `management` — the TeamLead's and the Principal's turns —
  stays counted and shown in both columns, and no position refuses or holds a turn (S5.8, SC-10). `D-418, D-419`
- **GA-4 By scope.** A position is set for the company, for a project or for a phase; at each judgement the office looks
  it up: the phase's own, else the project's, else the company's, else Bora's preset. A move said `--now` reaches every
  running phase at once. A move said without `--now` — the company's, the project's or a phase's — is written and waits for
  the next hand-over (S5.9): a phase handed over after it reads it; a phase handed over before it, or never — every phase
  until its first hand-over — reads what it read. A position the hand-over's file sets is the phase's own from the
  hand-over, and the later of the hand-over and a move said `--now` is in force. (Until S5.9 a company's or a project's move
  without `--now` was refused: your ruling, m-dsk-036048.) Each judgement's record names the position it saw, e.g.
  `gauge stops: careful (company)`. `D-420, D-455`
- **GA-5 Settings are files the office writes.** The company's settings are `settings.yaml` in the folder the office's
  `company:` names in `pool/offices.yaml` (a folder of the project repo); the project's is `settings.yaml` at the
  project's root. The office writes them on your signed line, commits and pushes, and reads them **from that commit** —
  the log names it, and the `rules` record names the two commits beside the rules hash. A settings file that would not
  load is not written: the set in force stays, and you are told why. If the push is refused (another office pushed), the
  commit is in force on this office and the answer says it was not pushed. Seats read both files and never write them.
  The company's day and zone are a setting too: the first write records the machine's zone in the company's file, and a
  day — a cap's and a budget's — turns at the company's midnight. `D-421, D-429, D-449, D-461`
- **GA-6 A stray change.** An edit of a settings file by hand, not by the office: the working file differs from the file
  at the commit in force. It changes no judgement. `kp status` shows it (`stray:`), you are told once, and the line that
  undoes it is given — `git -C <repo> restore --source=<commit> -- <file>`. `D-449`
- **GA-7 Your four lines.**

      kp settings                                           # each gauge, its position by scope, who moved it and when, its preset
      kp gauge <name> <position> [--project | --phase <p>] --dry   # what would change: both columns side by side, and
                                                            # the phases whose own position differs; sends nothing
      sudo kp gauge <name> <position> [--project | --phase <p>] [--now]   # move it: written, committed, pushed, reloaded;
                                                            # without --now the move waits for the next hand-over
      sudo kp budget set <name> <n>                         # a budget's starting allotment: its next window starts from it

  `kp status` has a line `settings:` — every gauge at Bora's, or the ones that are not.
