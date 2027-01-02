# The office — what Bora installs on the office machine

Keporkak's office is **dsk** since 2026-11-24 (it was Panda, D-46; the move is the homelab's host swap D8a, KP D-112):
Linux, terminal only, reached over ssh. Its description is in `pool/offices.yaml`.
The repository installs nothing on it. This folder holds the templates Bora installs from, and the steps below.

`just office-check` (from `~/Dev/keporkak/keporkak`, as `bora`) prints one line per item:

- `ok` — in place;
- `to do` — Bora's, with the exact command;
- `later` — a later stage delivers it, and the line names that stage.

It reads and reports only, and exits 1 while anything is `to do`. P0 exited when nothing was `to do`; since S1.5, `kp`,
its `sudo` rule and the service are checked too (§2, §3).

## 1. Now — for P0's exit

The office's roots (`pool/offices.yaml`; plan.md §4.1). The secrets directory is private to the office user:

```sh
mkdir -p ~/Dev/keporkak/_wt ~/Dev/_scratch ~/.local/share/keporkak/seats
mkdir -p -m 0700 ~/.config/keporkak/secrets
```

Lingering, so the office user's services run without a login session (architecture.md §4):

```sh
sudo loginctl enable-linger bora
```

Then `just office-check` ends with `RESULT: READY`.

The tools come from mise on the office (`~/.zshrc`: `mise activate`), and git, gh, jq and tmux from apt. If the check
reports one missing, its line gives the command.

The build's own Python is made by the first recipe that needs it: `just` makes a virtual environment in
`build/python` from the first of `python3.14` … `python3.11` on the path, and installs `requirements.txt` into it.
Where that Python has no `venv` module — Ubuntu's `python3.14` without its `python3.14-venv` package — the recipe
stops with one line that says so. Then either name a Python that has it for that first run, for example mise's:

```sh
KP_PYTHON=~/.local/share/mise/installs/python/3.13/bin/python3 just office-check
```

or install the system's package (`sudo apt install python3.14-venv`) and run the recipe again. `build/python` is kept
from then on; a fresh clone, or `build/` removed, makes it again.

## 2. The `sudo` rule for `kp` (contracts.md §6, D-43)

A state-changing `kp` command is signed by running it under `sudo`; the daemon accepts it only from a root peer.
That means something only if `sudo` asks Bora for his password every time. Install the drop-in:

```sh
sudo visudo -cf office/sudoers.d/zz-keporkak-kp
sudo install -o root -g root -m 0440 office/sudoers.d/zz-keporkak-kp /etc/sudoers.d/zz-keporkak-kp
sudo -l
```

`sudo -l` must show no `NOPASSWD` entry for `bora` at all (D-43). Panda had one, `/etc/sudoers.d/90-bora-nopasswd`;
where the office has one, look at it, and remove it:

```sh
sudo cat /etc/sudoers.d/90-bora-nopasswd
sudo rm /etc/sudoers.d/90-bora-nopasswd
sudo -l
```

A `NOPASSWD` entry anywhere else — another file of `/etc/sudoers.d`, or `/etc/sudoers` itself (`sudo visudo`) — goes
the same way. The drop-in makes `sudo` ask for `/usr/local/bin/kp` and for nothing else: a `NOPASSWD` rule beside it
would still let anything running as `bora`, a seat among them, run `sudo sh -c 'kp approve …'` without a password,
and the daemon would take that as your signature. `timestamp_timeout=0` means a ticket from an earlier `sudo` is not
reused for `kp`.

The office check reads `/etc/sudoers.d`'s listing and the drop-in's owner, mode and size. Their content needs `sudo` to
read, so every rule there but the drop-in and sudo's own `README` is "to do" until you have looked at it and removed
it. `/etc/sudoers` it cannot read at all: `sudo -l` is yours to look at.

The seats' compiled permissions deny `kp` and `sudo` (S2.2: the `side-channels` border; see §5).

## 3. The daemon and `kp` — S1.5's steps, in order

Run them on the office, as `bora`, from the checkout the daemon is to run: the office's, `~/Dev/keporkak/keporkak`
(`pool/offices.yaml`: `repos.keporkak`) — or, to try a stage before it merges, that stage's worktree, then again from
the office's checkout once it has merged. The daemon reads the rules of the checkout it was installed from.

1. **Install the daemon and its service.** Nothing here runs `sudo`:

   ```sh
   just install
   ```

   It builds the daemon, copies it to `~/.local/share/keporkak/daemon/`, writes the systemd user unit
   (`office/systemd/keporkak.service`, its launcher and working folder filled in) to
   `~/.config/systemd/user/keporkak.service`, checks that the unit's `PATH` — mise's shims first — finds a JDK 21,
   runs `systemctl --user daemon-reload`, and prints the one step that is yours, with `sudo`.

2. **Install `kp`, root-owned**, where the `sudo` rule names it — the line step 1 printed:

   ```sh
   sudo install -o root -g root -m 0755 ~/Dev/keporkak/keporkak/scripts/kp /usr/local/bin/kp
   ```

   Again after a pull that changes `scripts/kp`; the office check says when the installed one differs.

3. **The `sudo` rule**, if it is not in place yet: §2.

4. **Check:**

   ```sh
   just office-check
   ```

   `kp`, the `sudo` rule and the service are `ok`; it names the command for anything still to do.

5. **Rehearse** (architecture.md §7). In one ssh session:

   ```sh
   just rehearse h1-prime
   ```

   The daemon starts on a throwaway project under `build/rehearsal/`, plays H-1′ with scripted seats, and stops at
   the line `waiting for Bora's approval: kp inbox, then sudo kp approve <ticket>`. It listens on the office's
   socket, so with the service running it refuses to start: `just stop` first. In a second session:

   ```sh
   kp inbox                     # the proposal, its ticket, class B, and the list's three lines
   sudo kp approve <ticket>     # asks for your password; delivered — the walk goes on
   sudo kp approve <ticket>     # asks again; refused: the item has had its approval
   kp approve <ticket>          # no sudo: refused, unsigned — and in the log
   ```

   The walk then plays on to its next wait — `sudo kp rule <ticket> stage` answers it — and to `exited`. `kp status`
   shows where it is — once it has exited, `kp status <its stage>` or `kp status --full`; `kp check
   build/rehearsal/<its folder>/mail` re-judges what it wrote. Ctrl-C ends it. When it
   has ended, `just run` starts the service again — a rehearsal never does.

   `just rehearse h1-prime --seats fake` plays the same walk with the walk's seats as processes — S2.1's fake agent —
   that the daemon starts, wakes with their mail, re-seats when one dies, and watches, as it will real seats (S2.5).
   Their homes, transcripts and worktrees are under the throwaway project's `office/`.

6. **The service.** `just run` starts the office's daemon, `just logs` follows its journal, `just stop` stops it — but
   only when `kp status` shows `operations in flight: none` (S4.19): a stop cancels what is in flight, a standing seat's
   compaction after an exit among them (S4.17's run). `just stop` prints that line; with something in flight, or when
   `kp status` cannot say, it stops nothing and ends with 1 — wait and run it again, or `just stop now`, which stops the
   service whatever is in flight. It works on the project checkout (`~/Dev/keporkak/project`) and writes its log there, under `mail/`: start it when a
   stage says to. It drives the seats (S2.4): it starts and re-seats them through the adapter `just adapter` installed,
   wakes an idle one with its mail, serves their five tools and the stop hook on `listen.mcp` of `pool/offices.yaml`,
   and reports their facts every `watch.every`. Until the observers and performers of P3 exist it observes nothing of
   the world but your signed commands, and every operation that is not a seat's but `notify.bora` ends `failed`.

7. **Watching the seats.** Each live seat has a window in the tmux session `kp`, named after it, tailing its transcript
   (`<roots.seats>/_transcripts/<seat>.log`); the window opens when the seat starts and closes when it is retired or
   gone. From an ssh session:

   ```sh
   tmux attach -t kp            # Ctrl-b w lists the seats' windows; Ctrl-b d leaves them running
   ```

   An office without tmux says so once in the journal; the seats run all the same.

8. **The thin thread, with real seats** (S2.5; contracts.md §12, Amendment 27). It spends tokens: run it when a stage
   says to, and once.

   ```sh
   just stop                                  # the rehearsal listens on the office's socket
   just rehearse thin-thread --seats real     # in one ssh session
   ```

   It starts `coder-1` and `reviewer-1` as Claude seats on the adapter `just adapter` installed, with the token in
   `claude-token` — the coder at `senior S`, the reviewer at the coder's line and the review floor: both on Opus 5.5 at
   low effort — their homes, worktree and transcripts under the throwaway project's `office/`, the list and STATUS they
   read beside the walk (`rules/walks/thin-thread/`). It stops at `waiting for Bora's approval`: in a second session
   `kp inbox`, then `sudo kp approve <ticket>`; `tmux attach -t kp` shows the two transcripts as the seats work. From
   then on the seats send their own steps: the coder its `started`, a `verdict` it may not send — refused — and, once
   the rehearsal has ended its process and the Pool Manager has re-seated it, its `review-request`; the reviewer is
   woken by `review-bind`. Each of a seat's steps is waited for at most 10 minutes, and the seats may use 1.5 million
   tokens together. It ends when the turns the last message woke have ended — or at the first step that does not
   come as the walk says, and names it — stops the seats, prints where its evidence is
   (`~/Dev/_scratch/rehearsals/thin-thread-<time>.md`: the log, each seat's sessions, transcript, model, effort and
   tokens, P2's DONE line by its log lines) and exits, 0 when the thread passed. Beside the evidence, in
   `thin-thread-<time>/`, are the log (`mail/`) and the seats' transcripts (`transcripts/`), copied however the run ended;
   the evidence points there, not into the checkout's `build/` (S3.6). `just run` starts the service again.

   What it costs: S2.5's run (2026-11-19) used 388 861 tokens — the coder 232 471 in two turns, the reviewer 156 390
   in one — and took 28 seconds after the approval; `just handshake` before it, 140 576 (its evidence). The log and the
   seats' transcripts of a run on tokens are kept until its phase's retro is triaged: they are what that retro reads.

   `just handshake --personas coder,reviewer,teamlead,principal` (S3.6, D-96; 2026-11-21) used 298 818 tokens: S2.1's
   steps, then two turns that ask for nothing for a seat of each of the four personas, on the roster's cheapest pair.
   Each such turn counts about 20 thousand: the first reads 11 384 from the cache and writes 7 619–8 388 (the persona's
   own context), the second reads 19 003–19 772 and writes 186–323. Its evidence, each turn by its parts:
   `~/Dev/_scratch/handshakes/handshake-0.106.0-2026-11-21T111526Z.md`.

   Counted as the daemon counts a turn since S3.13 — its four parts weighted by `usage.weights` of `pool/budgets.yaml`
   (D-116) — the same eight turns count 58 397, not 158 196 at par: a persona's first turn 11 334–12 959, its second
   2 155–2 401. So `just handshake --personas coder` spends about 15 thousand for the coder's two turns weighted, 40
   thousand at par, beside S2.1's steps. The evidence shows each turn both ways — by its parts and weighted — and what
   the vendor said of the subscription through the seats, or that it said nothing.

`kp` without `sudo` reads (`kp inbox`, `kp status`, `kp check`); with `sudo` it answers (`approve`, `decline`,
`rule`, `reverse`, `queue`, `away`) — and any command run with `sudo` counts as you acting. `kp help` lists them.

`kp status` shows what is live (S4.17, Amendment 81): the stages that have not ended and the seats in use — a seat
`gone` is in use, a `retired` one is not — then one line that counts what it left out, when it left any. `kp status
--since 2h` adds what ended within that time — a whole number and `m`, `h` or `d` — and `kp status --full` shows every
stage and seat on the log, as it did before. The two together, or another duration, give the usage line. A stage or a
seat named exactly (`kp status KP/P4/S4.16`, `kp status coder-3`) is shown whether it has ended or not; an effort's
name (`kp status KP`) follows the flags. Operations in flight, open tickets and budgets are as before; since S5.6 the
lines `held:` and `waiting:` are one band, `holds:`, below.

**Holds: what waits on what (S5.6, Amendment 130).** Everything that waits is one record, a hold: what waits, on which
rule and requirement, since when, whose the release is — the manager of the role that waits, else you — and the hold it
stands behind. A hold comes from four places and no other: a rule's `wait:` that fails (the swap waits while an
operation is in flight — T-106, T-110); what the mailroom keeps itself (a wake for a seat that is not live, a message
the Deputy or QA's queue keeps); a performer that answers `waiting` (the swap's own check for the race); and a rule's
effect `hold` (a job past its promised time — SEAT-68; an ask for an act — FLAG_THREAD-07). A release is a consequence:
when what it waits for holds, the office tries once more what it kept and writes `released`, with who solved it.

    kp holds                              # each hold, one chain a line, oldest first, then what was solved in the last day:
                                          #   office.swap for KP/P5/S5.6 ← KP/P5/S5.7 building · release: bora · since 12-30 14:02
    kp show h-4127                        # one hold's page: its chain, then each link on a line of its own
    kp status                             # … `holds:`, the same chains, or `holds: none`

`kp inbox` begins with **what waits on you**: the holds whose release is yours, oldest first, each with the line to
type — a hold that is a ticket's item (an ask for an act, a message the Deputy keeps, a late job) is that ticket, once;
another is its chain, with your hand on a seat whose wake is kept (`sudo kp reseat <seat>`), else `kp show <key>`.
The other tickets follow, then what was only told. A message's parts print on lines of their own under their headings,
in `kp inbox` and in `kp show` — never one JSON line — and `kp show` gives its time in the office's zone. A
`status-report` only tells: what is going on, what comes next; an act or a ruling a seat needs of you comes as a
`ruling-request` (an act: its `type` the act, its answer `done` — `sudo kp rule <ticket> done`). When a hold whose release
is yours opens, the office pushes the project, so the board on the Mac shows it; every commit the office makes carries
`mail/_office/<office>-indicators.json`, the open holds by owner.

**Budgets (S5.5, Amendment 131).** A cap of the first set is also a budget: an owner, what is left, a light before it runs
out, and a line to add to it — `kp budgets`, `kp budget <name>`, `sudo kp budget <name> +<n>`, `sudo kp budget reset-day`.
What each is, whose, and what the light says: `docs/wow/90-budgets.md` (BU-5 to BU-8). The caps still rule. `kp messages`
and the view `messages` list the newest first since S5.5.

**Gauges and settings (S5.8, Amendment 132).** A limit of the first set is a gauge with two columns, Bora's and the careful preset's, and you choose its position for the company, a project or a phase with one signed line — `kp settings`, `kp gauge <name> <position> --dry`, `sudo kp gauge <name> <position> [--now]`, `sudo kp budget set <name> <n>`. The office writes the settings files, commits and pushes them, and reads them from that commit; a hand edit is a stray change, shown in `kp status` with the line that undoes it. What each gauge is and its two columns: `docs/wow/96-gauges.md` (GA-1 to GA-7).

**Going back after the swap (S5.6).** If the new daemon misbehaves, the daemon before it can be put back (`sudo kp swap-back`,
D-444, since S5.7 — §28). It reads this daemon's log — `just fold-check` with it passes over the record `released` and the
new fields of `held`, one generation back (S5.2) — and `kp status` reads as it did before S5.6, with its lines `held:` and
`waiting:` and no `kp holds`. It knows `held` but not `released`: its line `held:` lists each hold this daemon wrote, the
solved ones too, until the id is delivered or refused again. It decides nothing on them — none is a robot's (`by: robot:…`)
while no robot rule carries a `wait:`.

**The views and the feed (S5.16, Amendment 127).** Six reads, unsigned: they write nothing and, under `sudo` too, are
no sign that you are there. Since S5.16 an item's first line in `kp inbox` — a ticket or a message told to you — begins
with its message's date and time in the office's time zone (`12-28 07:41 · #4127 · B · …`), and a seat's line in
`kp status` names its stage after its state (`seat coder-45: busy · KP/P6/S6.2`; a standing seat names none).

    kp seats                              # the seats in use: `seat coder-1: idle · KP/P5/S5.16`, one a line
    kp messages                           # the newest 200 messages, newest last: time · id · kind · from → to · stage · subject
    kp messages --match coder-47          # those whose sender, addressee, kind or stage holds the text
    kp messages --before m-dsk-028000     # the 200 before that message
    kp plan                               # each effort's phases and stages, each stage with its state
    kp transcript coder-47 --tail 50      # the last 50 lines of the seat's transcript, escaped as kp show escapes them
    kp transcript coder-47 --follow       # its last 500 lines, then each whole line as it is written, until its input ends
    kp view inbox                         # one view as one line of JSON (a frame): inbox, stages, seats, messages, plan,
                                          #   holds (S5.6), item <ticket or id>, message <id>, hold <key>
    kp feed                               # every view as frames: hello, then a head every 5 s and a view when it changes

Each of `seats`, `messages` and `plan` prints its view's title, then each row's line, or the one line that says it has
none; `kp inbox` and `kp status` print the same rows' lines as they did. **How the board is fed:** the Admin's board on
the Mac runs `ssh dsk kp feed` and draws what comes; every row, title and count is the office's. `kp feed` and
`kp transcript --follow` end when their input ends — the far side of a fallen ssh — and `kp --client` says `kp-cli 2`
from this stage (`kp-cli 3` since S5.7, §28). The office serves at most **8** feeds and followed transcripts at once; a ninth is refused in one line
(`kp: the office serves 8 feeds …`), exit 1. A reader that stops reading for a minute has its connection closed by the
daemon, and blocks no other command.

**A seat that died a fourth time in its stage** (D-118). A stage's seats may die three times; each death pauses the
stage and the Pool Manager re-seats the seat. A fourth leaves the stage `paused` and the seat `gone`, and the Pool
Manager asks you: `kp inbox` shows a `ruling-request` from `pool`, `default: reseat`. Answer it one of two ways:

    sudo kp rule <ticket> reseat seat=<seat>   # one more re-seat: the seat comes back, and so does the stage
    sudo kp rule <ticket> recut                # the stage is recut; its seats are not retired with it

Each later death asks you again. While you are away the request is held like every class-B item. Since S4.21 `reseat`
holds within the cap too: it is how you answer a re-seat that failed (below, beside "A push that fails at an exit").

A stage that came back after a `reseat` is not paused, and no ticket asks you about it; to recut it, answer a message
of that stage by its id (T-85; contracts.md §6, Amendment 24) — the Pool Manager's `seat-gone` of the last death:

    sudo kp rule <message id> recut            # its id is in the stage's log: mail/<effort>/p<n>-s<n.m>.jsonl, e.g. p3-s3.15.jsonl

After a recut no robot's rule retires the stage's seats. A seat is retired by the Pool Manager's `retire`: its POOL-8
sends one when the Team Lead asks with a `session-request` of `action: remove` and `seat: <seat>`, unless that seat is
busy, and the rules let it through for a seat of a recut stage — ready, provisioned or gone (SEAT-44, SEAT-45,
SEAT-46), or idle (SEAT-11). In D-118's walks the Pool Manager's seat sends it. Until then `kp status` shows each seat
in the state it was in, not `retired`; each holds its slot (Amendment 44), and a live one keeps its window in `kp`.

**`tools/kp-notify` — your inbox on the Mac** (contracts.md §12, Amendment 45). On your Mac, in a terminal you leave
open, from a checkout of this repository there — pulled, for nothing installs it: it runs from the checkout as it is,
so `git pull` there before you start it, and start it again after a pull that changes it:

    git pull                   # in the checkout on the Mac
    tools/kp-notify dsk        # dsk: the office, as your ~/.ssh/config names it

It holds `ssh dsk kp inbox --follow` and raises one notification for every class-B item as it comes — one `kp inbox`
marks `B`, or `B, held by …` when the Deputy kept it for you — and for every message told to you; it reads an item's line
in its form since S5.16, the date and time first, and needs a `git pull` on the Mac after this stage's swap: the ticket
and kind as its title, the stage under it,
and the first of the list's three lines (`rolls: …`). Nothing else of the message is shown; `kp inbox` on the office
has the rest. What waited when it started is raised once, as a count. When the connection ends it says so once and
tries again, waiting longer each time up to a minute. It reads no secret, writes no file and needs nothing macOS does
not ship; Ctrl-C ends it. The first notification may ask you to allow notifications from Script Editor (System
Settings → Notifications). `notify.bora` on the office stays `ok` at once: the inbox is the notification.

It keeps the tickets it has shown for as long as it runs, across connections — whichever daemon answers on the office.
A rehearsal's log numbers its tickets from its own start, so an item whose ticket it has already shown would not be
raised: when the daemon it follows is another — a rehearsal after the service, a second rehearsal after the first, the
service after a rehearsal — Ctrl-C it and start it again.

A Focus mode on the Mac — Do Not Disturb among them — silences it, and nothing says so. This line, on the Mac, raises a
notification as `kp-notify` raises its own; if none shows, look at the Focus mode and at System Settings →
Notifications → Script Editor, not at the office:

    osascript -e 'display notification "a test" with title "kp-notify"'

## 4. The secrets directory

Outside every repository; the directory is `0700` and every file `0600`, owned by `bora` (architecture.md §4).
A seat can read these files — accepted for v1 under D-19; the OS-user split is v1.1's first item (D-46).

```
~/.config/keporkak/secrets/        0700
├── claude-token                   0600  the seats' Claude token — before P2 (S2.1 reads it)
└── apps/                          0700
    ├── kp-merger.pem              0600  the GitHub Apps' private keys — before P3 (S3.2 reads them)
    ├── kp-coder.pem               0600
    ├── kp-reviewer.pem            0600
    └── kp-reaper.pem              0600
```

**Before P2 — the seats' token.** Create a long-lived token with `claude setup-token`, then write it alone on one
line (paste it, then Ctrl-D):

```sh
install -m 0600 /dev/stdin ~/.config/keporkak/secrets/claude-token
```

**Before P3 — the Apps' keys.** For each of the four Apps, generate its private key on GitHub and copy it to the office
(for example `scp` it from the Mac), then:

```sh
mkdir -p -m 0700 ~/.config/keporkak/secrets/apps
install -m 0600 <the copied key>.pem ~/.config/keporkak/secrets/apps/kp-merger.pem
```

and the same for `kp-coder`, `kp-reviewer` and `kp-reaper`. Delete the copies on both machines afterwards.

**An office that holds the Reaper's key under its old name (S4.15, D-183).** The App 5849393 was the identity of the
issue persona before it was named the Reaper — `docs/wow/CHANGELOG.md`, 2026-12-07 — and a key is found as
`<identity>.pem`, so an office set up before S4.15 holds that key under the old identity's name. Two steps, both
Bora's: after the merge and before `just install` of the new master, copy it to the new name, keeping its mode —

```sh
cp -p ~/.config/keporkak/secrets/apps/<the old identity>.pem ~/.config/keporkak/secrets/apps/kp-reaper.pem
```

— and when `just office-check` and `just apps` have passed, remove the old file. GitHub may still show the App by its
old name; nothing reads that name.

**`just apps merge` — the live proof of the daemon's operations on GitHub (S3.9; contracts.md §12, Amendment 37).**
Run it on the office, in the keporkak checkout, when you want to see a merge, a close and an issue work as `kp-merger`; it
needs no daemon and spends none of the seats' tokens. It acts on `Collite/kp-toy` only:

- it reads which rules hold the toy's default branch and whom — and stops, having made nothing, if no rule holds the
  coder's App to `update`;
- it makes three branches `kp-apps-merge-<UTC time>-base`, `-head` and `-main` off the default branch, a few
  one-line commits under `kp-apps-merge/`, and two pull requests: `-main` into the default branch, `-head` into `-base`;
- on the pull request into the default branch it shows the coder's merge refused and a merge as `kp-merger` on a head
  other than its own refused — and, only where a second ruleset holds `kp-merger` to green checks, a merge before the
  checks are green refused — then closes that pull request unmerged;
- on the pull request between its own branches it shows a conflict, makes the head agree with the base, and merges
  it with a merge commit — into `-base`, never into the default branch;
- it files one issue and closes it; it deletes its three branches; it reads the default branch's sha again and says
  whether it is where it was.

It prints one line per step — `yes`, or `NO` and why — and never a token, a key or a claim; it exits 0 when every step
is as §12 gives it. What it leaves on GitHub: the two pull requests, closed (one merged into its own base, one
unmerged), and the one issue, closed. If GitHub ever merges into the default branch where it must refuse, the run says
`SC-10`, stops there and still deletes its branches; tell the Planner.

## 5. A seat's home — nothing to install, nothing to edit

Each seat has a Claude config home, `~/.local/share/keporkak/seats/<seat>/` (`roots.seats`), and its Claude Code
reads that home and nothing of yours: not `~/.claude/`, not `~/.claude.json` (S2.2's probe; contracts.md §10). The
driver builds it at every start of the seat, from the keporkak checkout:

```
~/.local/share/keporkak/seats/<seat>/     0700
├── CLAUDE.md          0600  renders/<role>.md, byte for byte
├── skills/<name>/           the skills the persona lists, and no other
├── settings.json      0600  the three hooks of hooks/, and nothing else — no permission rules
├── permissions.json   0600  the persona's deny rules, compiled with each border's name; the hooks and the driver answer from it
└── bin/               0700  seat/'s two programs, 0700: git-credential-keporkak and gh (§6)
```

Those five are replaced at every start; what Claude Code keeps beside them — its sessions, its own `.claude.json`
— stays, because loading a session needs it. **Nothing in a home is edited by hand**: a change there is gone at the
next start. A border changes in the persona (`agents/<role>/AGENT.md`), the packaging data
(`agents/packaging/claude.yaml`) or the profile's frontmatter (`docs/profiles/<name>.md`), through a stage. Never
run `claude mcp add`, `claude config` or `/permissions` with a home as `CLAUDE_CONFIG_DIR`: `just office-check`
reports a home whose `.claude.json` names an MCP server.

The seats' transcripts are beside the homes, in `~/.local/share/keporkak/seats/_transcripts/<seat>.log`.

## 6. A seat's GitHub identity — and `just apps prove`

A seat holds no GitHub key and no GitHub token (contracts.md §4.4, Amendment 35). Its home's `bin/` is first on its
path: when its `git` or `gh` needs GitHub, the program asks the daemon (`POST /hook/github-token` on the seat API,
with the seat's session token), which mints a token then — for the App `pool/offices.yaml`'s `github.seats` gives the
seat's role, narrowed to its stage's repository — and hides it in the seat's transcript, where a token handed before
the daemon was started again is hidden too, by its prefix `ghs_`, when the seat's session is loaded and replayed.
`git` is told, through its environment, to use that helper and no other, to reach GitHub over https where a remote
says `git@github.com:`, and never to prompt; `gh` runs the office's own `gh` with the token in that one process's
environment. Nothing is installed for it, and no `gh auth login` is needed for a seat: your own `gh` login and
`~/.gitconfig` stay yours, and a seat's `git` uses no helper they name.

**Your `~/.netrc` names no `github.com`** (contracts.md §4.4, Amendment 47). A seat runs as you, with your `HOME`, and
`git` reads `$HOME/.netrc` for every https request before it asks the seat's helper — nothing in a seat's environment
turns that off. An entry for `github.com` there, or a `default` entry, which `git` takes for any machine, would reach
GitHub as you, not as the seat's App. `just office-check` says "to do" when `~/.netrc` names either, and nothing when it
names neither or there is none; it reads the machines' names only and prints no login and no password. On dsk there is
none. Keep a token you need there for another machine; take a `github.com` or `default` entry out.

**`just apps prove`** (from `~/Dev/keporkak/keporkak`, on the office, where the Apps' keys are) is the live proof of it, on
`Collite/kp-toy`, with no agent and none of the seats' Claude tokens. It builds a home for the coder's persona and one
for the reviewer's in a throwaway folder (`build/apps-prove/`), and a listener of its own answers their asks. Then, on
GitHub:

1. the coder clones the toy over `git@github.com:…` — rewritten to https — commits one file on a branch
   `kp-apps-prove-<UTC time>`, and pushes that branch;
2. the coder pushes to `master`, and the ruleset refuses it;
3. the coder opens a pull request from the branch, under the name GitHub shows for `kp-coder` (`collite-kp-coder`);
4. the reviewer leaves a comment review on it, as `kp-reviewer`;
5. the coder approves its own pull request, and GitHub refuses it;
6. the coder closes the pull request, and
7. deletes the branch.

Steps 6 and 7 run whatever happened before. **It leaves nothing on GitHub**: no open pull request, no branch — the
closed pull request stays in the toy's history, as every closed one does. It prints each step's outcome and never a
token, removes its throwaway folder, and exits 0 when every step went as above. A step that GitHub lets through
where it must refuse (2 or 5) is printed as `SC-10`: the ruleset and the Apps' settings are yours.

## 7. Carrying a stage — the first carried stage (S3.5)

**Since S4.0 this walk is the fixture's** (contracts.md §12, Amendment 56). On the office a stage is carried by the
service, with the roles' own seats in the walk's place (§8); `first-carried-stage` is not played there again. It stays
the walker's walk and the fixture's in CI (below). What follows is how it ran on the office, in P3.

The toy's `TOY/P0/S0.2` is carried by the daemon on the office (contracts.md §12, Amendment 46; D-48, D-122): the walk
`rules/walks/first-carried-stage.yaml` sends what the TeamLead and the Pool Manager would send — they have no seat before
P4 — and waits for your steps and the two Claude seats'. It runs where the service runs: the office's project checkout
and its log, its main checkouts, GitHub. Every fact is read and every operation performed as the service does; nothing
is supplied. It spends tokens: it runs once, on your word (D-122: one coder and one reviewer, real, once), and a run that
stops is not started a second time without the Principal's word.

**Before.** From `~/Dev/keporkak/keporkak` on master, once S3.5 has merged and CI is green there:

```sh
just install && just office-check                         # READY — its lines "from a seat's side" too
just as-seat coder --in ~/Dev/keporkak/kp-toy -- just check   # the stage's Pre-flight, as its coder will run it: green
just stop                                                 # while it runs, the rehearsal is the office's daemon
just rehearse first-carried-stage --world office --check
```

`just office-check` tests the office user's tools; its lines that say "from a seat's side" test them again in the
environment a seat is started with — its own programs, the office's `seat_path` of `pool/offices.yaml`, node's folder,
the system's — and name that `PATH` where a seat does not find one, or finds it at another version (contracts.md §12,
Amendment 54). `just as-seat <role> [--in <folder>] -- <command…>` runs a command in that environment, the role's App as
its git identity, in a home thrown away after it; it prints the `PATH` it ran with and exits as the command did. It asks
the daemon for nothing and holds no token: a command that needs GitHub fails there as it would for a seat with the
service stopped. A seat that cannot run its stage's Pre-flight cannot do its stage (D-134): run it as a seat first.

`--check` reads and changes nothing. It prints the five conditions of a start — the service stopped, the stage's list
in the project, the project checkout and both main checkouts clean, you present in the office's log — how far the log
already went with the walk, the stage's facts its first step reads (six tasks, the fence, the plan's row, the slots),
the Apps as GitHub answers for them, and the rules GitHub holds `kp-toy`'s `master` to: the coder's App to `update`,
`kp-merger` to green checks (D-123). It ends `ready`, or lists what is missing and exits 1. Absent in the log? `just
run`, any `sudo kp status`, `just stop` — but only while no carried stage's seats are live in the log (below).

The office's own log under `mail/` does not make the project checkout unclean — the daemon commits it at the stage's
exit — but your hand log does: commit what `just record` wrote under `mail/<effort>/_hand/` before the run. A line there
left uncommitted is refused by name (`the project checkout … is not clean: M mail/KP/_hand/p3-s3.16.jsonl`), so that
the daemon's push never carries a line of yours unseen (Amendment 50).

**The run.** In one ssh session:

```sh
just rehearse first-carried-stage --seats real --world office
```

The TeamLead's `assignment-proposal` comes first, class B: the run prints `waiting for Bora's approval: kp inbox, then
sudo kp approve <ticket>`. In a second session, `kp inbox`, then `sudo kp approve <ticket>`. Nothing more is yours. The
daemon makes the stage's worktree in `kp-toy`; the walk asks the Pool Manager for the two seats and the daemon starts
them, `coder-1` and `reviewer-1`, both `senior S` (Opus 5.5, low); the TeamLead assigns the coder; the coder sends
`started`, and while that turn is in flight the run ends its process — the stage pauses, POOL-1 re-seats it with its
session, the stage goes on. The coder pushes its branch, opens the pull request as `collite-kp-coder[bot]` and sends
`review-request`; the TeamLead binds the reviewer, who reviews on GitHub as `kp-reviewer[bot]` and sends its `verdict`;
the TeamLead's `merge` is class C — you are copied — and the daemon merges as `kp-merger` on green checks. The
TeamLead's STATUS entry is appended to `toy/STATUS.md`, then its `stage-exit`: the daemon removes the worktree, rebuilds
`REGISTER.md`, commits and pushes the project. Then the seats are retired (Amendments 50, 51): for each, once its turn
the `stage-exit` woke it for has ended — the run waits for it, at most 60 minutes — the TeamLead's `session-request`
asks to remove it, POOL-8 sends `retire`, and the daemon ends its session. `tmux attach -t kp` shows the two
transcripts. Each step of a seat is waited for at most 60 minutes; the two seats may use 2 000 000 tokens, weighted as
`pool/budgets.yaml` counts them.

It ends with the stage `exited`, both seats `retired` and no slot of the office in use — no seat of the stage is live
in the office's log, and none has a turn in flight — prints where its evidence is —
`~/Dev/_scratch/rehearsals/first-carried-stage-<time>.md` — and exits, 0 when the stage is `exited`. Then `just run`
starts the service again, and `kp check ~/Dev/keporkak/project/mail` re-judges the office's log, the stage's among it,
under the rules in force: it should print no difference. Nothing answers the two `session-request`s that removed the
seats: 30 minutes after each, the service's mailroom sends its kind's `nudge` to the pool, for a stage that has exited.

**What the evidence holds.** The walk's steps with their log lines; each seat's sessions, model and effort, and its turns
weighted and by their parts beside the walk's bound; what the seats sent beyond the walk; each operation with its
result; the pull request and the merge commit; and every record of the run on the office's log, named by its `seq` —
the log is the office's and is not copied. Beside it, `first-carried-stage-<time>/transcripts/` holds both transcripts.
No token of any kind is in either. A turn that its seat's death ended reported no usage: the evidence says so.

**When it waits for the Principal.** No seat holds the Principal before P4, and `merge` and `stage-exit` require every
line under "Found while doing" in the stage's list triaged. So before the TeamLead's `merge` or `stage-exit` the run
reads `list.found_untriaged` as the service does and, while it is above 0, prints

    waiting for the Principal's triage: 1 Found lines in toy/tasks-p0-s0.2-smoke.md

and sends nothing. Take the lines to the Principal; once each has its outcome, take it out of the list in the office's
project checkout, by hand — the run reads the list again and goes on. The list so changed is committed at the stage's
exit, as the coder's ticks are. The `found-batch` the coder's `review-request` sends to the Principal ends nothing.
Not triaged within 60 minutes, the run ends, naming the wait (Amendment 54).

**When it stops.** A step that does not come as the walk says ends the run and names the step, the seat and its
transcript: a seat that sends another kind, a seat silent for 60 minutes, the seats past their tokens, a step refused.
A seat that ends its turn without its step ends the run at once — with no turn in flight, no start, re-seat or wake of
its own on its way and no unread mail, nothing is left that could give it another turn (Amendment 54):

    the walk stops here: walk first-carried-stage step 18 (review-request · coder-1 · review-request): coder-1 ended its turn without review-request — its transcript: <its record>/transcripts/coder-1.log

So does an operation that ends `failed` — unless its step expects that — naming the operation and its step: the step
that names the operation, or the one whose message set it going:

    the walk stops here: walk first-carried-stage step 25 (registered · register.rebuild): register.rebuild for m-panda-000124 ended failed — <its reason>

Nothing it wrote is taken back: the log keeps every line, the stage stays where the log has it (`kp status`), and the
evidence is written however it ended. The seats stop with it. Take the evidence and what it names to the Principal.

**Never `just run` while the office's log holds a carried stage's seats live** (`kp status`: the stage active, its seats
not `retired`). The service starts again every seat the log holds live — a real seat, on your tokens — and so does
`just rehearse … --seats real`. After a stop the service stays stopped until the Principal's word; `--check`, `just
office-check`, `just as-seat` and `just facts` read and start nothing.

**Going on after a stop** — on the Principal's word only. The same command goes on: started again for a stage the log
already holds, it checks the steps the log holds against the walk — none is sent again — and plays on from the first it
does not hold. The seats the log held live died with the last run: the start reports them gone, POOL-1 re-seats them,
and the walk goes on once they are back. Each of those deaths counts against the stage's three
(`seat_gone_events_per_stage`), the walk's own among them: with both seats live, one start again is all the stage takes;
a second leaves it `paused` and asks you for a ruling, as a fourth death always does (above). A log that went another way
than the walk — a message of yours or the TeamLead's that is not the walk's next — is refused, naming the step; the log
and the stage are then the Principal's. A stop while an operation was in flight leaves that operation `failed:
interrupted`, as at any start — a record written after the run began, which the player may read as this run's own
failure (Collite/keporkak#83, item 5; read, not played). Since S4.0 the walk is not played on the office, and no run
goes on after such a stop there. Going on, the project checkout may hold what the run itself changed before its push — the log under
`mail/` but no hand log, the stage's list as the coder ticked it, `toy/STATUS.md`, `REGISTER.md` — and nothing else.

**In CI.** `just check` plays the same walk with S2.1's fake agent as both seats on a fixture office (`kp-daemon`'s specs
in `kp.daemon.carried`): three bare remotes the spec builds, a local server for GitHub that keeps the toy's pull
requests, reviews and merges, and the fixture's own copies of the toy's plan, overview, list and STATUS. It reaches no
network but that server, starts no real agent and spends no token.

## 8. Running the office (S4.0, S4.8, S4.10, S4.9, S4.11, S4.13, S4.14, S4.12)

From P4 the service carries a stage: the office's standing seats — the Pool Manager's seat, a TeamLead, a Principal —
answer what the walk of §7 sent, under the rules, and no message is sent by a script (contracts.md §9, §12; Amendments
56, 58, 59). What a walk's `wait` and `tokens` bounded is bounded by the rules alone — each kind's cap and deadline, the
watchdog, the budgets' warnings — and by your `just stop`.

**What a start does.** `just run` starts the service on the office's checkout, `~/Dev/keporkak/keporkak`. In order: the
rules (a set the daemon refuses keeps it from starting, and `just logs` says why), the fold of every log file, the four
reported facts (Amendment 45), then the office's standing seats. Each standing seat of `pool/offices.yaml` the log has
no record of — or holds `provisioned` with no start of it in flight, a start that failed — is reported missing
(`pool.standing_missing`); POOL-17 answers with the Pool Manager's `session-report`, and the seat is started as any
seat is — `seat.start`, `token.mint`, `ready` — with no stage: in the office's project checkout, its role's token for
every repository the office names. Then every seat the log holds live and that has no process is reported gone — it
died with the daemon before, and the report says so: `seat.ended_with_daemon` is true for it (S4.8, Amendment 57). A
stage's seat is re-seated by its stage (POOL-1, `T-59`, `T-80`) and **no death is counted** for it, at the cap or under
it — a stage's three deaths are deaths while the daemon lives: the agent's crash, the watchdog's kill, a closed
protocol; a standing seat by its own arrow (`SEAT-06`), with its session. **A restart takes no turn (S4.13, Amendment
70):** a re-seat sends its one prompt — where its list and STATUS are, and its unread mail — only to a seat whose process
ended in a turn, or that holds unread mail that is not a quiet copy; any other is loaded and sent nothing. That a seat
was in a turn is kept across the stop beside the homes, in `seats/_turns/<seat>`. `seat-gone` and `re-seated` go to the
board, and the TeamLead's copy of each is quiet: on 4 December a start cost three turns, now none. A start sends nothing
about a stage that has ended: an `exited` or `closed` stage's waits do not run out — whether opened before its end or
after — and its tickets are closed (S4.8, Amendments 57, 61). `tmux attach -t kp` shows a pane per seat.

**The standing seats.** dsk names three: `pool-1` (the Pool Manager's seat, Haiku 5.5 at low — junior S),
`teamlead-1` (Opus 5.5 at medium — senior M), `principal-1` (Opus 5.5 at xhigh, put there by `role_models`, D-140).
They take three of dsk's eight slots, are woken by the mail their role is sent — a message to a role whose stage has
no seat for it reaches the office's standing seat of that role — and are not retired at a stage's exit. The TeamLead
proposes the next stage — its robot wakes it to (below) — and, once you approve it, asks the Pool Manager for a coder's seat and a reviewer's; the
mailroom's `nudge` tells it what an operation ended, and it waits for each: `assign` once `SEAT-02` says the coder's
seat is ready, `review-bind` once the reviewer's is, `stage-exit` once `T-36` says the merge is done (`T-37`: it failed
once — the TeamLead merges again), and once `T-45` says the stage is exited, a request to remove each of its seats,
which POOL-8 answers with `retire` — the `retire` closes the request's wait. The Principal's seat triages a stage's stop
and its Found lines (S4.10, below) — and `merge` and `stage-exit` wait until the list holds none.

**Who writes the STATUS entry (S4.8).** The TeamLead, itself — no sub-session, which its border `side-channels` denies:
before its `stage-exit` it writes the entry (five lines at most: the PR, the merge sha, the CI run, the counts), puts
the effort's STATUS front matter right and ticks the list's Exit lines and the stage's line in `tasks-overview.md`.
REGISTER is the daemon's, rebuilt, committed and pushed in the exit's tail. Its token reads CI — `checks`, `actions` and
`statuses` — as the Principal's does. What a seat may write in the project is its role's (Amendments 61, 62): the coder
its stage's list; the reviewer its record, the effort's next `review-<n>.md`; the TeamLead each effort's `STATUS.md`,
`tasks-overview.md` and stage lists; the Principal each effort's stage lists and its `_closed/` folder; the Pool
Manager's seat nothing. Every other write in the project is refused by the seat's border — the hook says which. The word
of that border is the persona's own (S4.10, Amendment 63): `write-project-beyond-own-list` (the coder),
`-beyond-own-report` (the reviewer), `-beyond-own-files` (the TeamLead, the Principal), `write-project` (the Pool
Manager's seat); a persona that names none is given `write-project`, and refused every write there. A standing seat
works in the project checkout and may write there only its own files: the checkout is not in what it may write. The
record's number is taken when the stage's first reviewer starts and kept beside the homes, in `seats/_records/<the
stage's worktree>`: a re-seat, a restart of the daemon and a re-review of the stage write the same record; two stages of
one effort in review at once are given two numbers.

**Quiet copies (S4.8).** A copy a kind names `quiet` wakes nobody: the message is the seat's unread mail, read at its
next wake. Quiet: the Principal's copy of a `review-request` and of a `re-verdict`; the coder's of a `review-bind` and
of a `re-seated`; the coder's and the reviewer's of a `stage-exit` and of a `grant-request`; the TeamLead's of a `stop`,
a `pause`, a `resume`, a `kill`, a `retire` and a `budget-warning`; since S4.13 its copy of a `seat-gone` and of a
`re-seated`, which are addressed to the board. The TeamLead's copy of a `verdict` and of a
`re-verdict` wakes it: it merges on that copy.

**Your word to a seat (S4.8).** `sudo kp rule <message id> <outcome> [text]` on a message a seat sent you — a
`status-report` that asks you something — is a `ruling` on it, delivered to that seat with your text as its body. It
closes the message's flag thread (`FLAG_THREAD-01`) and moves no stage unless an arrow reads its outcome; twelve a
stage.

**What is told to you (S4.10).** `kp inbox` shows, under the tickets, every message sent to you that waits for no ticket
— a `status-report`, a `budget-warning`, a `recut-notice` — with its id, kind, stage and sender, its list's three lines,
and its parts, each on a line of its own (S5.6): a report's are what is going on and what comes next:

    m-dsk-000330 · status-report · TOY/P0/S0.2 · from teamlead-1
       rolls: none · live: none · touches: none
       going on: the STATUS entry
       next: stage-exit
       sudo kp rule m-dsk-000330 <outcome> [text]
       sudo kp seen m-dsk-000330
       kp show m-dsk-000330

It stays until you answer it — `sudo kp rule <its id> <outcome> [text]` — or mark it seen: `sudo kp seen <id>…`, or
`sudo kp seen all`. `notify.bora` is asked for each at its delivery: `kp inbox --follow` prints it once, and `kp-notify`
raises it on the Mac, its id and kind the title. `kp inbox` writes nothing to the log; `kp seen` without `sudo` is
refused, and in the daemon's journal — one line naming it, its words (each a JSON string, so none can break the line)
and your user — not in the log (Amendment 64).

**What answers an item (S4.9).** Under each item that waits for you, `kp inbox` — and `kp inbox --follow`, with each
new one — prints the commands that answer it, written out with that item's own ticket or id: paste one, put your word
where `<outcome>` stands, and drop or fill what is in brackets. A ticket gets one line for each kind its kind's `replies`
names that a command of `kp` sends — the rules say which, not the view: a proposal `sudo kp approve <ticket>` and
`sudo kp decline <ticket> [reason]` (no command sends `queued-approval`: it is the Deputy's); a `ruling-request`
`sudo kp rule <ticket> <outcome> [text]`, with `seat=<seat>` when the request names a seat — the Pool Manager's about a
seat past its deaths. A message told to you gets `sudo kp rule <id> <outcome> [text]` and `sudo kp seen <id>`. The
ticket is printed bare, `151` and not `#151`: in a shell `#` begins a comment. An item answered, or closed with its
stage, prints none; `kp inbox --all` shows those without them. `kp inbox` still writes nothing.

    #151 · B · ruling-request · TOY/P0/S0.2 · from pool
       rolls: none · live: none · touches: none
       default: reseat
       sudo kp rule 151 <outcome> seat=coder-1 [text]
       kp show 151

**What an item says (S4.11).** `kp show <ticket | message id>` — the last line under each item of `kp inbox` — prints
the message the log holds: its head (id, kind, stage, sender, addressee, time in the office's zone and the message it
answers), then its parts — a request's form, or each argument on a line of its own under its heading (S5.6) — its
subject, its body and its pointers. Read it before you answer: a ticket's line says what kind of thing waits,
the body says what it is about. It needs no `sudo` and writes nothing; run with `sudo` it counts as your act, as every
signed command does — a read too (contracts.md §6, Presence) — like `sudo kp inbox`. A ticket or an id the log does
not hold is said so, and `kp` ends with 1. What a seat wrote is text, never a line of `kp`'s own: each line of a body
is printed under `   | `, and every control character — a carriage return, a terminal's escape, a bell, a line
separator, a mark that turns a line's direction — is written `\uXXXX`, a `\` as `\\`.

    m-dsk-000697 · status-report · KP/P4/S4.9 · from teamlead-1 · to bora · 2026-12-04 14:19 CET
    parts:
       going on: …
       next: …
    subject: the coder's stop
    body:
       | The border refuses project/./tasks-p4-s4.9-the-checks.md.
    pointers:
       - project:tasks-p4-s4.9-the-checks.md

**A stage's scratch is removed at its exit.** `worktree.remove`, in the exit's tail, deletes the stage's worktree and
its scratch folder beside it (§7) — whatever a seat left there. Nothing to keep may be parked in the scratch: a file a
seat put there "for Bora to copy in" is gone once the stage ends (S4.9: the reviewer's record, written there when the
border refused it its own, was lost so and taken back from its transcript). What a seat must keep it writes where its
border lets it — the coder its list, the reviewer its record — or in its pull request.

**A border's refusal (S4.19).** A seat's write outside what it may write — its working directory, its scratch, its own
file — is refused by the hook before Claude Code asks anyone, in the border's words, with the session's scratch folder
by its path; the coder's and, since S4.19, the reviewer's (`outside-worktree`). In S4.17 the reviewer's write to `/tmp`
came back as "User refused permission to run tool", a person's words, and it waited for leave. It now reads, for a
seat of S4.19 on dsk — the stage's scratch is its worktree's name under `roots.scratch`:

    Keporkak denied this call: border outside-worktree — writes outside what the session may write — its working directory, its scratch (/home/bora/Dev/_scratch/kp-p4-s4.19), its own file; this is a border, no person refused it: write the file under the scratch folder and go on.

A file a seat needs only for a moment — a pull request's body, a probe — goes under that scratch folder; what it must
keep goes where its border lets it (above): the scratch is removed at the stage's exit. A refusal that says
"Keporkak denied this call: border …" is never yours to lift: the border is the persona's (`agents/<role>/AGENT.md`).

**Who proposes (S4.13).** Nobody has to tell the TeamLead. The daemon reports `plan.proposable` of each effort — how many
stages are `planned`, have a list and have every predecessor exited — once the seats have started, and whenever it
changes: a list cut in the project checkout is read by the watch, an exit by the judgement that makes it. On a count
above zero the TeamLead's robot (`robots/teamlead.yaml`, `TL-1`) wakes its standing seat in its mode `propose`, once.
A robot's wake of a standing seat that is being started or re-seated, or that is in a turn, is kept — one per seat and
rule — and performed when the seat is next idle (Amendment 71): the wake at a start reaches the TeamLead after its
re-seat, and one at an exit after the turn it is in. A proposal you decline changes no count, and wakes it no second
time. A request it sent the Pool Manager that runs out unanswered is told to it as well: it asks once more, then you.
It asks for a seat by a name no seat has had — a retired seat's name is refused.

**A stage that stands still (S4.13).** The daemon reports `stage.quiet_for` of each stage in an active state every ten
minutes it enters: how long since the last record about the stage while no wait is open for it, no operation of it is
in flight and no seat bound to it is in a turn. Past `stage_stall` (60 minutes, `robots/pool.yaml`) the Pool Manager's
robot sends you a `ruling-request` about the stage (`POOL-18`, default `wait`): `kp inbox` shows it with its ticket.
Read the stage's log (`kp status <stage>`) and answer `sudo kp rule <ticket> wait` to let it stand, or with what
should happen; the open request is a wait, so the quiet is zero until you answer, and you are asked once. A coder that
waits for CI has no turn open: CI's job is bound to 45 minutes, under the threshold. A seat waiting on a call in the
background is not in a turn to the daemon, so a long wait can raise a request you answer with `wait`.

**Who is silent (S4.19, S4.18).** The ticket of a quiet stage says which seat is silent. `kp show <ticket>` of any ticket
about a stage prints, under the message, each seat of the stage in use — a seat the log started for the stage that is
not retired — with its state, how long its agent has written nothing, the last line of its transcript, and its agent's
last whole text. `kp inbox` prints the seats under an open ticket, without the text. **The line that wakes a seat** —
`sudo kp rule <ticket> cleared seat=<seat>`: `POOL-19` resumes a seat a `cleared` ruling names, paused or not (S4.17's
run, finding 4) — stands under a seat only where a `ruling` answers the ticket, as the rules' `replies` of its kind say:
a stall's `ruling-request`, a pause's, a seat's (Amendment 87). Under a ticket an `approval` answers — a proposal's,
a merge's — the seats are listed and no such line: a ruling there would answer the proposal and close its ticket. A
seat that ended its turn on a question, or on a wait for another seat, shows under a stall's ticket so:

    seats of KP/P4/S4.19 in use:
       coder-10 · idle · its agent has written nothing for 72m · last: turn ended: end_turn; tokens input 4, output 206, …
          its last text:
          | I wait for the reviewer's verdict.
          | Then I repair.
          sudo kp rule 4602 cleared seat=coder-10
       reviewer-9 · idle · its agent has written nothing for 65m · last: context: 163219 of 1000000
          its last text: none on its transcript
          sudo kp rule 4602 cleared seat=reviewer-9

The last line is the transcript's, as the driver wrote it — the turn's end, a tool call, the context — and the time
before it how long the seat has been silent. Its last text is its agent's last message as one text — the chunks the
driver wrote one line each, joined, a usage line between them skipped — read from the last 64 KiB of the transcript:
what it last said to anyone, not a fragment. Its words before that are in the transcript, or in `just grab <stage>`.
`sudo kp rule <ticket> wait` lets the stage stand; the `cleared` line wakes that seat. A seat whose transcript has no
line yet says "its agent has written nothing on its transcript". A daemon installed before S4.18 prints the wake line
under every ticket about a stage: copy it from a stall's ticket and nowhere else.

**A push that fails at an exit (S4.13).** When the push of `project` fails in an exit's tail, the stage stays where it is
— `merged`, `released` or `deployed` — and the TeamLead is nudged (`T-86`, `T-87`, `T-88`); the operation's record in
the log keeps why it failed. The TeamLead sends `stage-exit` once more; `stage-exit` may be sent three times a stage. If
that fails too it sends you a `ruling-request` naming the stage and what the nudge said: see why in `kp status
<stage>` or the log, mend the checkout and answer the request. Each `stage-exit` wakes the Principal's seat, which says
"its exit is asked for" until the stage is `exited`. A conflict at the push is no longer yours to mend first (S4.14, below).

**An exit's tail that fails (S4.21).** Before the push an exit removes the stage's worktree (`worktree.remove`) and
rebuilds REGISTER (`register.rebuild`). When either fails the stage stays where it is — `merged`, `released` or
`deployed` — and the TeamLead is nudged (`T-93`, `T-94`, `T-95`); it sends you a `ruling-request` at once that names
the stage, the operation and the reason the operation's record gives in the stage's log (`kp show <ticket>`, `kp status
<stage>`). Mend the cause **with the service running** — a file of no commit in the worktree, a process that writes into
its folder, a `REGISTER.md` that cannot be written — and answer the ticket: the TeamLead sends `stage-exit` once more.
Do not stop the service, remove the folder by hand and start it again: a start re-seats a stage's seats in the stage's
worktree, and a missing folder fails that re-seat (next). `stage-exit` may still be sent three times a stage.

**A re-seat that fails (S4.21).** When a seat's re-seat fails — at a start, or after a death — the seat stays `gone`, its
stage `paused`, and the Pool Manager asks you (`POOL-22`): `kp inbox` shows a `ruling-request` from `pool`, `default:
reseat`, `citation: SEAT-43`, with the seat in its answer line; `kp show <ticket>` and the log say why it failed. Mend
the cause first — a stage's worktree folder that is missing: make it again, empty — then

    sudo kp rule <ticket> reseat seat=<seat>   # the re-seat is asked once more; its re-seated returns the stage

within the cap as past it. A `reseat` while the cause stands fails again and asks you again: one ticket for each answer
of yours, and no loop without you.

**The office follows origin (S4.14).** Every `watch.origin_every` of the office (2 minutes, `pool/offices.yaml`) the
daemon fetches the project checkout's upstream with `kp-merger`'s token and, when the checkout is strictly behind,
fast-forwards it — never a merge, never a commit, and no message sent; no rule asks it. So a list you push from
elsewhere is in the office's checkout within two minutes, `plan.proposable` changes, and the TeamLead is woken to
propose it (`TL-1`): there is no pull to run on the office. The journal (`just logs`) has a line for each follow made,
and one for each not made: a file the office has changed that origin changed too — git refuses to overwrite it, nothing
is touched, and the next push merges it — origin that moved in `mail/`, a fetch that failed. A follow that fails is
tried again at the next period.

**A conflict at the push (S4.14).** When the push of `project` merges origin and a file conflicts:
- *in a file the office writes* — `STATUS.md`, `tasks-overview.md`, a stage's list, `_closed/`, `review-*.md`,
  `REGISTER.md`, in each effort's folder: the push settles it. Where both sides changed the same lines the office's
  stand; the rest is merged as git merges it; a file one side deleted keeps the office's state. The push ends `ok`, its
  merge's message and its record name the files and origin's commit, and the stage exits. The TeamLead is nudged a
  second time, "settled:" (`T-45`, `T-49`, `T-52`): it reads origin's side, takes into its own files what origin added
  and says in its `status-report` what was overridden. Nothing reaches you; read the report when you want to.
- *in any other file* — `contracts.md`, `plan.md`, the control room: the push ends `failed`, leaves no merge in progress,
  and its record names the files. The stage stays where it is and the Principal is nudged, "conflict:" (`T-89`, `T-90`,
  `T-91`; `T-86`…`T-88` do not fire). When one side can stand whole, the Principal sends the TeamLead a `settle` naming
  each file under `office` or `origin`, and the TeamLead's next `stage-exit` carries those lists to the push, which
  takes each file whole from its side. When neither can, it is yours: a `ruling-request` with the files, both sides'
  lines and its default. Answer with a side, which the Principal turns into a `settle` — or merge by hand on the office
  and rule `proceed`. For a recut's close and a phase's exit the Principal is told (`T-92`, `PHASE-05`), and nothing
  sends the push again.

**How a stop and a Found line are triaged (S4.10).** When a coder stops, or hands over with a Found line, the mailroom
records the stage's list as it stands — a `fact` record `list.sections`, each section's digest, its `cause` the `stop` or
the `found-batch` — in the judgement that delivers it (Amendment 62). Which kinds record it is the rules': those whose
`replies` name a kind that reads `list.sections_changed`. The Principal's seat is woken by that message: it moves each
Found line out of the list's `Found while doing` into the effort's `_closed/`, with its outcome, and sends `triage` with
`since` naming the message — `resume` for a stop, saying what the coder should assume; `drop`, `issue` or `stage` for a
Found line, its number in `found`. The mailroom compares the list now with the record, and refuses a `triage` when any
other section differs: the refusal's `observed` names the sections. A tick of the coder's, or a line of yours, made in
the list between the two refuses it too — the stage then waits for you: `kp status <stage>` and the log say why. After
a resumed stop the coder goes on.

**What the Principal's seat does not do.** It changes no task, no DONE line and no other section of a list: the border
lets it write its efforts' lists and `_closed/` folders, and the rule holds it to one section. A stop that needs the
tasks changed is answered in words in the `triage`, or taken to you with a `ruling-request`, the changed tasks prepared
— you and the Planner change the list. It sends `triage` for a `stop` or a `found-batch` only.

**A robot wakes its seat (S4.10).** A robot's rule that says `wake: <mode>` — POOL-7 when a budget's threshold is
crossed, POOL-9 when a tool call is open too long, POOL-16 when a slot cap is exceeded — prompts the office's standing
seat of its role, once: the rule, the mode, the rule's `when` and what triggered it. The Pool Manager's seat answers
POOL-7 with a `budget-warning` to you and POOL-9 with a `status-report`; at POOL-16 it says what can be done, within the
cap. Each costs a turn of the seat each time its rule fires — POOL-7 at each tenth of a window. A seat busy with a turn
is not woken: the wake is `failed`, and the rule fires again at its next trigger. A role no standing seat holds — the
Deputy's, QA's, the Retro's on dsk — is not woken either: the wake is `failed`, naming the role, and nothing follows.

**A standing seat replaced.** A standing seat that is retired, or whose re-seat failed, is not started again under its
name: no arrow leaves `retired`. Name another in `pool/offices.yaml` — `principal-2` in place of `principal-1` — and the
next start, or the next reload of the pool, reports it missing and starts it.

**The rulings a paused stage asks.** Past its three deaths (`seat_gone_events_per_stage`) a stage is `paused`, its seat
gone, and the Pool Manager asks you for each further death: `kp inbox` shows one ticket per death —

    #151 · B · ruling-request · TOY/P0/S0.2 · from pool
       rolls: none · live: none · touches: none
       default: reseat
       sudo kp rule 151 <outcome> seat=coder-1 [text]
       kp show 151

— the seat named in its `kp rule` line (S4.9). Two seats dead past the cap ask twice, the first ticket the first
death's; `kp status <stage>` shows each seat gone. `sudo kp rule <ticket> reseat seat=<seat>` grants one more re-seat (`SEAT-43`): the first
returns the stage to where it was, the second moves its seat only. A death the daemon's own stop caused is no such
death: it asks you nothing (S4.8).

**A seat paused for its refusals (S4.12, D-181).** A seat's third refusal of a day pauses it (`POOL-4`): its turn is
cancelled, its session stays, and it sends nothing until it is resumed. Since S4.12 the same rule asks you: a
`ruling-request` from the pool, default `cleared`, citation `POOL-4`, the seat in its args — `kp inbox` shows

    #212 · B · ruling-request · KP/P4/S4.12 · from pool
       rolls: none · live: none · touches: none
       default: cleared
       sudo kp rule 212 <outcome> seat=reviewer-5 [text]
       kp show 212

`sudo kp rule 212 cleared seat=reviewer-5` resumes it (`POOL-19`, which reads a ruling `cleared` that names a seat and
no cause; `POOL-6` reads one that names a cause too): the `resume` wakes the seat, and it goes on. Read what it was
refused first — `kp show` of its last message, or `just grab` below: the third refusal is the same mistake three times,
and the sheets now say the forms that cost S4.13 and S4.14 a day each (a `verdict`'s `blockers` is a list of objects,
each with `id`; a `re-verdict`'s `reviewed` a list of strings). A ruling reaches the sender of the message it rules on:
here the pool's seat, woken for nothing — not the paused seat, and not the TeamLead. A resumed seat refused a fourth time
that day is not paused again, and nothing tells you: the count is the day's.

**What a seat costs (S4.12, D-167).** `seat.cost` is what a seat's agent says its session cost, in USD at list prices —
the agent's own reckoning, sent with a `usage_update`; on a subscription it is not money spent. The daemon writes it to
the log when it enters another whole dollar and once when the seat's session ends; nothing compares it with anything,
and no rule reads it. A figure is its session's whole life — a session loaded at a re-seat carries its earlier cost
(Amendment 78) — so a seat's cost over a stage is a share (Amendment 79): `just times` gives a seat whose session began
before the stage's first record its last figure less its last before that record, failing one less its first after it,
and a seat whose session began in the stage its last figure; a share is right within a dollar at each end, and a
stage's figures run to the next stage's first record, else to the log's end (Amendment 80).

**When the standing seats are compacted (S4.16, S4.17).** Once a stage has exited, the pool's robot sends the TeamLead's
and the Principal's seat each a `compact` (`POOL-20`, `POOL-21`): it hears the nudge the exit's own arrow sends after the
push (`T-45`, `T-49`, `T-52`, "exited: …"), not the `stage-exit` — so each seat is compacted once an exit, however often
its `stage-exit` was sent, and stands `ready` after it (Amendment 81). A seat in a turn is compacted when the turn ends,
and reads the `compact` as mail after: two turns more each at an exit. It is the second reading of what a run costs: `seat.usage`, the daemon's count of tokens, misses
each turn a background call starts — in S4.14 the coder's whole build.

**Two recipes to read a run with (S4.12).** Both read the project's logs and the seats' transcripts
(`~/.local/share/keporkak/seats/_transcripts/<seat>.log`) and change nothing in them.

- `just times <stage> [from seq] [bound] [seat …]` — e.g. `just times KP/P4/S4.14 1950 12000000 coder-5`: the stage
  state by state, where it waited on you, its refusals, its messages by kind, the operations over five seconds, the
  tokens of each seat as the daemon counted them with its `seat.cost` beside them, and for each seat named where it sat
  quiet for over two minutes. `bound` is a stage's budget in weighted tokens; the line `all` says the share of it used.
- `just grab <stage> [--since <seq>] [--keep]` — one text file, its path printed: the stage's and the office's records
  since `<seq>` (the stage's first by default), one line each; the last 60 lines of each of the stage's seats'
  transcripts without their `agent:` lines; `kp status --full` — the stage has ended when it runs; `kp inbox`. Hand it
  to whoever asks what happened. With
  `--keep` it writes the run's folder into the project, `rehearsals/<s4.nn>-run/`: the standing seats' transcripts from
  the stage's first record on, the stage's seats' without `agent:` lines, and what `just times` prints — all `.txt`, for
  a tracked `.log` or `.jsonl` outside `mail/` is a proof file, and a `merge` is then refused. Commit the folder by hand.

**A recut (S4.8).** `sudo kp rule <ticket> recut` moves the stage to `recut` — past the cap from `paused` (`T-84`) or
from an active state (`T-85`), and so does each other way there: Bora's `recut` on a ruling the stage waits for, a grant
or a ruling asked and not given in time. The mailroom's `nudge` to the TeamLead, its text beginning "recut:", tells it:
it tells you (`recut-notice`), closes the pull request (`close`), and asks the Pool Manager to remove each of the
stage's seats. The `close`'s tail removes the worktree, rebuilds REGISTER and pushes the project; the stage is then
`closed`, and a ticket of it still open — the other seat's ruling-request — closes with it.

**`just stop`.** It stops the service cleanly: the seats die with it — the standing seats too — and the log still holds
them live; the next `just run` reports each gone and re-seats it as above. Since S4.8 a stage's seats re-seated so
count no death: a stop in a stage costs it nothing. `kp` asks the service, and a stopped one answers nothing — `kp
status` among it; `just facts <stage>` and `just office-check` read without it. The recipe reads the line `kp status`
prints, `operations in flight: …`; a spec runs it on what `kp status` really prints, so a change of those words is red
in `just check` before it can make every stop refuse (S4.18, #117).

**A log the daemon cannot write (S4.18, D-233, #118).** When a judgement's lines cannot all be written — a full disk,
an I/O error — and that is no stop, the daemon ends: its seats die as at a stop, its last line in the journal says so,
and it exits 1. The line reads

    … kp-daemon: ends: the log could not be written from seq 41237 (IOException: No space left on device) — the daemon exits 1 and takes nothing more; a start settles it, voiding what reached the disk

Before S4.18 it stayed up and refused every arrival, and only the journal said so. The unit's `Restart=on-failure`
starts it again 100 ms after it ends (systemd's `RestartSec` default; the unit sets none); each start voids what of
that judgement reached the disk (Amendment 84), so the log stays one a start can read. While the disk is still full a
start fails again — the journal says why, each time — and systemd gives up after five starts within ten seconds (its
`StartLimitBurst=5` in `StartLimitIntervalSec=10s`; the unit sets neither): the unit is then `failed`, "start request
repeated too quickly". A start that takes longer than two seconds to fail never puts five within ten seconds, and is
started again without end. What you do: `just logs` shows the line, `df -h ~` the disk; free the disk, then
`systemctl --user reset-failed keporkak.service` if the unit is `failed`, and `just run`. A stop's own interrupt is no
such failure: `just stop` ends the daemon as before, exit 143.

## 9. The QA seat and the live target (S4.1)

**The seat.** QA is one seat per office, a standing seat (D-30, D-207): `pool/offices.yaml` names `qa-1` of the role
`qa` under dsk's `standing:`, and the Pool Manager's robot provisions it at the first start after the install
(`POOL-17`), as it does the other three — then `SEAT-06` re-seats it after a death. Its role has no App of the block
`github:`, as the Pool Manager's has none: its start mints nothing (`token.mint` answers `ok` with `app: none`). It is
woken by a `qa-request` its queue hands over (`QA-6`), one job at a time; a second waits while the last job's
`qa-<stage>` namespace stands, its `held` record naming that job's stage — `until live.namespace_absent(stage=…)`. A
request the queue hands over at once — no job handed over before, none waiting — is not held: since S4.18 it leaves no
`held` record (Amendment 87). **Its first start is a real seat on tokens**, with nothing to do until a request comes.
Four standing seats and two stages' coder and reviewer are dsk's eight slots.

**The file.** The seat reaches the live target with a kubeconfig of its own that holds the office's live targets'
contexts and nothing else — each context named as its target — never `~/.kube/config`, whose current context anyone may
switch. The pool names it: `qa: {vendor: claude, kubeconfig: ~/.config/keporkak/secrets/kube/live.yaml}`. The daemon
gives its path as `KUBECONFIG`, and the office's one live target as `KP_LIVE_TARGET`, to a seat of the role `qa` and to
no other seat; it reads the file itself only to answer `live.namespace_absent`. The path is no secret; the file is.
Make it once, from your own kubeconfig — it writes a file only you can read, and prints none of it:

```sh
mkdir -p ~/.config/keporkak/secrets/kube && (umask 077; kubectl config view --minify --flatten --context bp-dsk > ~/.config/keporkak/secrets/kube/live.yaml) && KUBECONFIG=~/.config/keporkak/secrets/kube/live.yaml kubectl get ns | head -3
```

`just office-check` says whether it is there, yours alone (`0600`), and names each live target as a context — it reads
the contexts' names and nothing else of the file, prints none of it, and calls no cluster — and whether a seat finds
`kubectl` on its PATH (`seat_path`), asking it its client version only. `just as-seat qa -- env` shows what the seat is
given: `KUBECONFIG`, `KP_LIVE_TARGET`, and Keporkak's `tools/` on its PATH; `just as-seat coder -- env` shows neither.

**`kp-qa`** (`tools/kp-qa`, contracts.md §12) is the seat's tool for a candidate on the live target. Every call it makes
passes the target as `--context`: the target is `--target <name>`, else `KP_LIVE_TARGET`, else it refuses. It has no
`show`, `export` or `copy`, and reads no kubeconfig itself.

- `kp-qa up <stage> <image> [--ttl <duration>]` — the namespace `qa-<stage>` (the stage id in lower case, each run of
  other characters one `-`: `KP/P4/S4.1` is `qa-kp-p4-s4-1`), labelled `keporkak.qa/stage`, `keporkak.qa/ttl` (default
  `2h`) and `keporkak.qa/expires`, the candidate's pod in it.
- `kp-qa down <stage>` — drops the namespace and its pods; exits 0 only when it is gone, 1 while it is terminating.
- `kp-qa janitor` — drops every `qa-*` namespace past its `keporkak.qa/expires`; keeps one within its ttl, and one
  without the label, saying so; touches no namespace that is not `qa-*`. Run it by hand when a job was left behind.
- `kp-qa smoke <stage> <recipe…>` (S4.2, S4.25) — `just <recipe…>` in a detached worktree of the stage's repository at the
  commit its release was built at (§12), the target in `KP_LIVE_TARGET`; prints the recipe's last lines and `smoke: pass` or
  `smoke: fail (exit n)`, and exits 0 only on a pass.
  It finds the repository by the stage's `worktree.create` record in the project's log; see §12.

**What the seat reads (S4.18).** `agents/qa/AGENT.md` and its skill `skills/qa-verify` say what `kp-qa` does as built
(D-236). `kp-qa up` takes `--ttl` (two hours by default, the request's deadline) and names the pod `candidate`; **`up`
does not wait**, so the seat waits for readiness itself, in one call — the skill writes the `kubectl wait` line out,
the one that held on bp-dsk on 2026-12-10. Where `up` says the namespace stands half made, the seat runs `down` and starts again. It runs
`kp-qa down` **before** its `qa-report`, and again while `down` exits 1: a report sent while the namespace stands is
refused, and a third refusal in a day pauses the seat (`POOL-4`). `KUBECONFIG` and `KP_LIVE_TARGET` are given to it;
`kp-qa` passes the target by itself, every `kubectl` of its own names `--context "$KP_LIVE_TARGET"`, and the file is
never read, printed or copied. A request that needs a helper not yet built — `kp-cred browser` (S4.7) — is
answered `qa-report fail` saying so. The persona's tools no longer name `kustomize` or `helm`.

**`kp-cred` and `just as` (S4.3, contracts.md §12, Amendment 110).** A seat that tests a service names an identity and
never holds a token (P-8). `kp-cred` (`tools/kp-cred`, on the QA seat's path beside `kp-qa`) is the one way to a token:

- **Where an identity is declared.** In the repository under test, in one YAML file at the path its profile
  (`docs/profiles/<name>.md`) names with the key `identities`, relative to the repository's root — a profile without the
  key declares none; Keporkak's own names none. The file holds no value:

  ```yaml
  version: 1
  identities:
    qa-sales:
      roles: [sales]                     # shown by `kp-cred list`
      target: bp-dsk                     # a live target of the office (pool/offices.yaml)
      token_endpoint: https://<keycloak>/realms/<realm>/protocol/openid-connect/token
      client_id: qa-sales
      secret: {namespace: <ns>, name: <secret>, key: <key>}   # the Secret of the target's cluster with the client's secret
  ```

  Anything else, a field missing, an endpoint that is not https or a target the office does not name is refused, in one
  line that names the file. The office is the host's short name, as the daemon takes it.
- **What an olymp stage adds.** The identity itself: a confidential client with a service account carrying exactly its
  roles in the target's realm, its secret delivered to the named Secret by External Secrets — then one entry in the file
  above. The QA seat's kubeconfig bounds which Secret it can read, whatever the file says.
- **What a QA seat runs.** `just as <identity> <recipe…>` in the repository — the recipe is the template
  `office/just/as.just`, copied into the repository's justfile as it is; Keporkak's own justfile holds the same — which
  calls `kp-cred run <identity>@$KP_LIVE_TARGET -- just <recipe…>`; or that `kp-cred run` itself, `--env NAME` for another
  variable than `TTR_BEARER`. It reads the client's secret with `kubectl --context <target>`, mints a token by
  `grant_type=client_credentials` within 10 s, starts the command with the token in that one variable, exits as the
  command did, and replaces the token and the secret by `***` in what the command prints — whole, base64-encoded, split
  across writes. **The filter stops an echo, not a command that sends the value elsewhere: the identity's roles are the
  bound.** `kp-cred list` shows each identity's name, roles and target, never a value. Without `KP_LIVE_TARGET` both
  refuse; every other seat is denied `kp-cred` by its border `live-target`. No `show`, `export` or `copy`; `kp-cred
  browser` comes with the QA desk (S4.7) and Bora's own identity by device login (`kp-cred login`) in P6, and each says so.
- `kp-cred` reads YAML: where the seat's `python3` has no PyYAML, it runs again under Keporkak's own interpreter,
  `build/python` of the checkout it is in. `just office-check` says whether `kp-cred` is on the QA seat's path.
  Certified live in S6.1, once bp-dsk's realm has a `qa-*` client (Bora's, through olymp, for P6).

**What waits on it.** A `qa-report` is delivered only when its fixture is in the project checkout and its namespace is
gone (`fixture.exists`, `live.namespace_absent`); while the target cannot be asked, the fact is unknown and the report
waits — it is never taken for gone. A report whose fixture is missing is refused, naming `fixture.exists`; a request no
report answers in two hours runs out as `stop SC-9` for the coder who asked (S4.18 proves both on the fixture office,
#120, #121). The certification is yours, after the install: one real QA seat brings a hello pod
up and down on bp-dsk, and the namespace is gone (contracts.md §2.2 "For S4.1", D-182).

**A QA job's life (S4.23, D-252).** The coder asks **last**: when its other tasks are done, its last commit is pushed and
CI is green on it, it sends `qa-request` with that commit's whole sha in `verify`, beside what is to be verified — and
pushes nothing until the report, because the stage exits only on a passing report whose `sha` is the pull request's
head (`T-44`): a push after the report makes it stale. The QA seat deploys the image the list's `[QA]` task names and
reports the commit the request names; a request that names none is answered `fail`, `sha: unknown`. **A `fail` comes
back to the asker** and the stage stays where it is (`T-98` in `building`, `T-99` in `candidate_deployed`, `T-100` in
`fix_round`): the coder mends, pushes and asks again. A pass moves the stage once, from `building` (`T-15`); a further
pass — a second `[QA]` item, or the head a fix round mended — is taken and the stage stays (`T-96`, `T-97`). **In a fix
round** the coder asks again after its last push and sends `repair-done` after that pass. A `fail` needs its fixture
and the namespace gone as a pass does. **A stage has three requests** (`qa-request`'s `max_fires`): a fail, a pass and
one fix round use them up, and a fourth is refused. On master before S4.23 a `fail` had no arrow and was refused — and a
QA seat's third refusal in a day pauses it.

What reaches you, and nothing else of a job: **a request no report answers in two hours** runs out as a `nudge`
`SC-9` to the coder who asked, which stops on it and asks the Principal; **a seat's third refusal in a day** — a report
sent while the namespace stands, or naming a fixture that is not there — pauses it (`POOL-4`) and asks you with a
`ruling-request`, default `cleared`: `sudo kp inbox` shows it, `sudo kp rule <ticket> cleared seat=qa-1` lets it go on
(`POOL-19`, §8). S4.23 plays each
of these on the fixture office with fake seats (`AQaJobThatCanEndSpec`); no stage has yet run one on bp-dsk.

**Where a fixture lives (S4.22).** In the project checkout, under the folder `fixtures` of its effort's folder —
`fixtures/…` for KP, whose folder is the checkout itself, `toy/fixtures/…` for the toy (contracts.md §2.2 "For S4.22",
Amendment 93). The QA seat writes it itself: its persona carries `write-project-beyond-own-files`, and the daemon gives
the role `qa` one glob, `fixtures/**` of each effort's folder, and no own file — nothing else of the project is writable
to it. A list names a fixture from the effort's folder as `fixtures/<the stage's id in lower case>/…`; the seat's
`qa-report` gives its path from the checkout's root (`toy/fixtures/toy/p0/s0.2/hello.txt`). `fixture.exists` asks only
that the file is there: that it lies under `fixtures` is the persona's, not the rules'. **The next push of the project
commits it** with everything else, and a conflict in one is settled for the office's side: a fixture holds what the
check answered and never a secret — nothing checks that but the skill. `just office-check` says, of each standing QA
seat, the globs its home leaves writable in the project — read from its `permissions.json`, no file's content — and
is to do when that is more than `fixtures/**` of the efforts' folders. The home is built again at every start of the
seat: a QA seat standing before S4.22's install writes nothing in the project until its next re-seat on the installed
daemon.

**A path is judged where it leads, too (S4.22, D-249).** Both judges of a seat's write — `hooks/deny` and the driver's
answerer — read each path of a call as it is written and as its links resolve it (`realpath -m` in the hook, the same
walk in the answerer): a rule that covers either form denies, and the answerer finds a write inside what the seat may
write only when both forms are. So a link under `fixtures` cannot lead a Write out of it; a link that stays under it
does not stand in the way. This holds for every seat and for reads too. A seat's shell writes are judged by the
command's text only, as before. **An office whose folders are reached through a link denies every write of every
seat**: the borders are made from the folders as `pool/offices.yaml` names them, and the resolved form of every path
falls outside them. `just office-check` says so — to do for the project checkout, the worktrees' root, the scratch root
or the seats' root that leads elsewhere, naming where — and says nothing when none does. The hook needs `realpath -m`
on the seat's path (dsk's is uutils' `realpath`, which has it); without it, every call that names a path is denied.

## 10. The Planner's tools, a start that cannot write, a Gradle home per worktree (S4.20)

**`just try-edit <folder> [--on <ref>]`** tries a worked rule edit before it is proposed (contracts.md §12, Amendment 89).
On a copy of `<ref>` — master unless said, a clone under `build/try-edit/` that borrows the repository's objects — it applies
every `*.diff` of the folder in the order of their names, puts its `*.yaml` walks under `rules/walks/`, runs `just check`'s
static steps there in their order (`just rules`, `just changelog`, `just schema-check`, the copy's own) and each walk by name,
and prints the rules hash as `just facts` prints it — the daemon's own `rulesHash`, through `kp-daemon rules`. It changes
nothing outside the copy and removes it at the end (`--keep` keeps it). A diff that does not apply ends it (exit 2); a step
that fails is named (exit 1), and the hash is still printed. The copy runs with this checkout's Python environment: a ref
whose `requirements.txt` differs is refused, not installed. S4.18's edit: `just try-edit
~/Dev/keporkak/project/_closed/rule-edits-s4.18-261210/ --on f42b30c` prints `rules 4d9cdc265406`.

**`just list-check <list> [--on <ref>]`** reads a stage's list as `assignment-proposal` asks — the requirements are read
from the ref's rules: the fence's `rolls:`, `live:` and `touches:` and its stop conditions, the tasks within
`stage_tasks_min` and `stage_tasks_max`, the lines within `stage_list_lines` — and checks every path and line the list cites
between backticks against the ref: a path at the root, beside the last path cited, or as the one file that ends with it; one
under `project/` in the project checkout as it stands (`$KP_PROJECT`, else `~/Dev/keporkak/project`). The requirements of
the world — predecessors, a free seat, the slots — are named and not read. It writes nothing.

**`just apps --check`** compares, on the office, what GitHub holds with what `pool/` names, both ways: each App's
permissions (`GET /app`, with its claim) against those `github.seats` names for its seats, and each ruleset's options — a
rule's type and each of its parameters — of every repository the Apps reach. A permission or an option GitHub holds and
`pool/` does not name fails it, and so does a permission `pool/` names and GitHub lacks. It mints one token of
`metadata: read` for each App, prints none, and changes nothing. **As the pool stands it fails on the real GitHub:** `pool/`
names no ruleset option and no permission for `kp-merger`, which no seat uses — each is a line until a rule edit names them.
Run it after the install; what it prints is the list for that edit.

**A start that cannot write** — a disk still full, a log folder it may not write — says so in one journal line, `would not
start: the log could not be written under <project>/mail (…)`, and exits 1, with no stack trace: as it does for a torn
line, another writer or a daemon on the socket. The unit's `Restart=on-failure` starts it again, and its restart limit is
yours (S4.18's run, finding 5): nothing here changes it.

**A Gradle home per worktree** (S4.20) was taken back in S4.21, because a Gradle daemon of the worktree's own home
wrote into its folder while the exit removed it and the exit stood: `just` builds under the office's home again, and
S4.6, which runs two stages at once, asks again for what it was to give.

## 11. A release — built and tagged (S4.24)

**What a `release` asks of you.** A stage whose list rolls something (`rolls: <name>`, not `none`) does not exit at
`merged`: the TeamLead sends `release`. It is class C — you are copied, and you must be present for it to go through. The
daemon then builds and tags (contracts.md §7, Amendment 97):

1. `release.build`, on the office as you: the repository's main checkout fetches `origin` — no file of it changes — and a
   detached worktree `<roots.worktrees>/<repository>-<stage>-release` (e.g. `kp-toy-toy-p0-s0.2-release`) is made at the
   commit of the stage's merge, as its `git.merge` record gave it. There `just release` runs, with the office's
   `seat_path` first on its path and no GitHub token in its environment. The last line it prints that begins `tag: `
   names the tag. The worktree is removed whatever the end.
2. `tag.create`, on GitHub as `kp-merger`: that tag at that commit. A tag of that name there already at that commit is
   `ok`; at another commit it is `failed`, naming both, and nothing on GitHub is changed.
3. The stage is `released`.

**When a build or a tag fails.** The first time, the stage stays `merged` (`T-43`) and the TeamLead may send `release`
once more: it builds again from the start, and a tag the first one made at the same commit is found and is `ok`. A second
failure ends the stage `tail_failed` (`T-46`); a third `release` is refused by the kind (`max_fires: 2`). A `release`
nobody answers within its deadline also ends it `tail_failed` (`T-78`). A build has the `release` kind's `deadline` in
the rules in force to run — an hour today; past it the recipe and every process it started, its whole session, are ended.

**Where it says why.** The stage's log, `mail/<effort>/p<n>-s<n.m>.jsonl`, holds the failed operation's record: its
`reason` begins `just release exited <n>`, `just release printed no line 'tag: <name>'` or `just release did not end
within …`, and goes on with the output's last twelve lines, joined by ` | `. The journal (`just logs`) has the same line,
`release.build for <message id> failed — …`, or for a tag `github: tag.create for <message id> failed — …`. No token is in
either.

**A leftover.** A stop or a kill in the middle of a build leaves its release worktree, and the recipe goes on in its own
session: the start records the build `failed: interrupted`, performs nothing again, and its journal names what is at that
path. The next build removes it before its own; nothing else touches it. To clear it by hand, with no build running: end
what still runs there (`pgrep -s <its session id>`, then `pkill -s <id>`), then `git -C <main checkout> worktree remove
--force <path>` and `git -C <main checkout> worktree prune`.

**Not shown here.** `kp-merger`'s App has never made a tag on the real GitHub: its specs make tags on a fake. That its
`contents: write` is enough, and that no ruleset of the repository refuses it a tag, is yours to see on the first real
release. Neither Keporkak nor the toy has a `just release` yet (`docs/profiles/`, "Releases").

## 12. A deploy — rolled, verified, smoked (S4.2, S4.25)

**What a deploy asks of you.** A released stage that is live somewhere (`live: <target>`) is deployed before it exits.
Three messages carry it, and each is class C: you are copied, and **you must be present** for each to go through.

1. `release` — §11: the image is built and tagged.
2. `deploy-request`, TeamLead → QA: the pin (the tag) and the smoke's recipe. QA has two hours (`T-79`: past them the stage
   is `tail_failed`).
3. `roll`, QA → the daemon, `operation: forward` or `revert`. A stage has four: two forward at most (`T-70` counts them),
   and two reverts.

**What the daemon does with a roll** (contracts.md §7, Amendment 99). Keporkak applies nothing to a cluster: it commits the
pin to the live target's GitOps repository, and what follows that repository — ArgoCD for olymp — brings it to the cluster.
The repository is the one `pool/offices.yaml` names for the target: `gitops: {<live target>: {repo: <a name under repos>,
branch: <branch>}}`. No office names one before P6; `just office-check` says `to do` for an entry that names a target the
office does not have, a repository it does not hold, or no branch.

- `gitops.roll`: the GitOps repository's main checkout fetches its branch — no file of it changes, and it is never checked
  out or reset — and a detached worktree `<roots.worktrees>/<repository>-<stage>-roll` is made at the branch's head. There
  `just pin <target> <what rolls> <pin>` runs, with the `roll` kind's deadline (thirty minutes). What it changed is one
  commit by `kp-merger`, `gitops: <stage> rolls <what> to <pin> on <target>`, pushed to the branch. Nothing is merged in:
  if the branch moved meanwhile, the push is refused and the roll is `failed`.
- `gitops.revert`: `git revert` of the stage's last roll that ended `ok`, pushed the same way (`-revert`). With no such roll
  it answers `ok`, "nothing to revert", and pushes nothing — so that QA can report a roll that never landed.
- `live.rollout_complete(target, pin)` — what `deploy-done` needs: the last roll of that pin that ended `ok`; none, and
  it is false without asking anything. Else `just verify-deploy <target> <pin>` runs in a worktree at that roll's commit
  (`-rollout`), with `KUBECONFIG` the office's `qa.kubeconfig` and `KP_LIVE_TARGET` the target, within thirty seconds: exit 0
  is true, 1 false, anything else — or a longer run — unknown, and the message waits.
- The smoke is QA's: `kp-qa smoke <stage> <recipe…>` runs `just <recipe…>` **on what was released** (S4.25): in a
  detached worktree of the stage's repository at the commit of its `git.merge` that ended `ok` — the commit `release.build`
  built at — made beside the stage's own worktree (`<repository>-<stage>-smoke`) by the tool, as QA's seat, not by the
  daemon. It fetches nothing: the release's fetch brought the commit. With no such merge on the stage's log, nothing is run
  and the smoke fails, saying why. The main checkout's own head is never what is smoked.

Each worktree is removed whatever the end; one an interrupted run left is removed by the next — the smoke's too: a smoke
that is killed leaves its worktree, and the stage's next smoke removes it before making its own.

**Who is told at each step** (S4.25, Amendment 101). Each step's next seat is woken by a nudge the rules send — delivered to
it, copied to the board — and no seat reads the log to know its turn. A nudge to a busy seat waits in its inbox; one to a
seat that is gone waits for its re-seat.

| step | the daemon's arrow | who is told | what it then does |
|---|---|---|---|
| `release` built and tagged | `T-42` | the TeamLead | live somewhere: `deploy-request` to QA, the tag as the pin; live nowhere: the STATUS entry and `stage-exit` |
| `roll` forward ended `ok` | `T-71` | QA | waits for the rollout, runs the smoke; a pass — `deploy-done`; a fail — `roll` revert |
| a roll failed | `T-101` | QA | `roll` forward once more — the second and last — or `roll` revert |
| `roll` revert ended `ok`, or nothing to revert | `T-73` | QA | sees the previous state serves, then `deploy-failed` |
| a revert failed | `T-102` | QA and the TeamLead | QA reports nothing; the TeamLead asks you, default `revert` |
| your `ruling` `revert` in `released` | `T-103` | QA | `roll` revert once more |
| `deploy-done` delivered | — | the TeamLead (its addressee) | the STATUS entry and `stage-exit` |

A ruling of yours with another outcome while the stage is `released` is delivered as before and tells QA nothing. A
message the mailroom sends — each of these nudges — is no hop of its thread (Amendment 102): a long tail never reaches the
cap of eight on QA's report.

**What a GitOps repository's two recipes must do.** Keporkak names them; the repository writes them.

- `just pin <target> <what> <pin>` changes the files that pin `<what>` on `<target>` to `<pin>`, in the worktree it is run
  in, and exits 0. It commits nothing and pushes nothing: the daemon does. Changing nothing is a failure.
- `just verify-deploy <target> <pin>` exits 0 when the target serves the pin, 1 when it does not yet, anything else when it
  cannot say. It must end within thirty seconds; it only looks. What it prints is kept in the fact's evidence.

**When a roll fails** (`T-101`). Nothing was rolled. The stage stays `released`, and QA is told: it sends `roll` forward
once more — the second and last — or `roll` revert, which answers "nothing to revert", and then `deploy-failed`. A third
forward roll is refused. Nothing reaches you but the copies of each `roll`.

**When a revert fails** (`T-102`) — **the night call.** The live target may stand on the new pin, which nobody verified.
The stage stays `released`; QA and the TeamLead are told. QA reports nothing. The TeamLead sends you a `ruling-request`
with what the daemon said — typically `the revert of <sha> conflicts on <branch> of <repository>: <files>`: someone changed
the same lines after the roll. Its default is `revert`. Mend the branch (or the cluster) yourself, then rule `revert`
(`kp rule <ticket> revert …`): your ruling tells QA (`T-103`), and QA sends its second revert. Another outcome tells QA
nothing. If the second revert fails too, there is no third: the stage waits for the `deploy-request` to run out.

**Where it says why.** The stage's log holds each `gitops.roll` and `gitops.revert` record; a failure's `reason` names the
recipe's exit and its last lines, or the push's refusal, or the conflicting files. The journal (`just logs`) has the same
line, `gitops.roll for <message id> failed — …`. No token is in either: the push's token reaches `git` through its
environment only, and the recipes run without it.

**What a recipe can read** (D-262). A recipe the daemon runs — `just release`, `just pin`, `just verify-deploy` — runs as
the office user, and **can read what that user can, the office's secrets among them.** The clean environment keeps a token
from it, and nothing more. The office trusts a repository whose recipes it runs, as it trusts the code a seat's `just
check` runs. This stage does not fence them; a later one runs them where the secrets and the seats' homes cannot be seen.

**Not shown here.** All of it runs on fakes: a faked GitOps repository and a faked cluster. No repository of ours has `just
pin` yet, and olymp's `just verify-deploy` is known by the QA skill's word only. A push to a GitOps branch as `kp-merger`
needs the App installed on that repository with `contents: write`, and no rule on the branch that refuses it — yours to
see before P6's first real roll.

## 13. The office's own chores — after an exit (S4.26)

**What the office does by itself** (contracts.md §7, Amendment 104). When a stage exits, two chores are asked of the office,
side by side, and nothing is asked of you for either:

- **`run.keep`** — on an office whose `pool/offices.yaml` entry says `keep_runs: true` (dsk does). The daemon runs `just
  grab <stage> --keep` in its own checkout: the run's folder `rehearsals/<s n.m>-run/` in the project, every file `.txt`.
  Then it commits and pushes the project, whatever the grab's end — the push also carries the log's last lines. A failure
  holds nothing: the TeamLead is told (`T-105`). The transcripts of seats being retired may lack their last lines.
- **`office.build`** — for a stage whose repository is the checkout the daemon runs from (`stage.builds_the_office`). In a
  detached worktree at the stage's merge commit, `just launcher` builds the new daemon; it is kept under `<data
  home>/keporkak/next/<sha>/`, an older one removed, the worktree removed whatever the result. Nothing in force changes. A
  failure: the TeamLead is told and asks you (`T-107`); the office runs on and proposes again.
- **`office.swap`** — once the build is `ok` (`T-106`). It waits, up to an hour, until no other operation is in flight and
  no stage is in an active state or `paused`; past the hour it fails, saying what held it, and the TeamLead asks you
  (`T-109`), default wait. Then it leaves `<data home>/keporkak/swap/request.json`, starts the second unit,
  **keporkak-swap.service**, and the daemon ends clean. The helper (`scripts/office-swap.py`), with the daemon gone:
  fast-forwards the checkout to the commit — a checkout with changes of its own, or one that is not an ancestor, is refused
  and nothing is changed — installs the kept launcher with `scripts/install.py --dist`, the daemon before kept as
  `<data home>/keporkak/previous/`; runs `just office-check`; writes `<data home>/keporkak/swap/last.json`; and **starts
  `keporkak.service` whatever came before** — the new daemon, or the old one. The daemon's start reads `last.json`, writes
  the swap's result to the log — the one result a start writes for an operation it did not perform — and pushes the project.

While an install is owed (`office.install_owed`: a carried stage merged into the daemon's own repository, and the office
does not run that commit yet), the TeamLead is not woken to propose: a stage proposed then would start on the old daemon.
It is woken again when the install is no longer owed — swapped, or the build or the swap failed.

**What you still do.**
- `just install` once after this stage merges, by hand: it writes both units — `keporkak.service` and
  `keporkak-swap.service` — and the commit the office runs (`<data home>/keporkak/daemon/commit`). `just office-check` has a
  line for each unit, and one for `timeout`, which the seats' hook now needs (#147): without it every write is denied.
- Your answer to a `ruling-request` about a swap: `sudo kp rule <ticket> swap` asks it again (`T-110`); anything else waits.
- `scripts/kp` is root's: a merge that changes it leaves the older `kp` until you run the `sudo install` line `just install`
  prints.

**Going back to the daemon kept as previous.** A new daemon that starts and then fails is started again by systemd
(`Restart=on-failure`), and fails again. The office never goes back by itself. To go back, on dsk:

```sh
just stop
git -C ~/Dev/keporkak/keporkak reset --keep "$(cat ~/.local/share/keporkak/previous/commit)"
rm -rf ~/.local/share/keporkak/daemon && cp -a ~/.local/share/keporkak/previous ~/.local/share/keporkak/daemon
just run
```

The checkout goes back with the daemon: the rules in force are the checkout's, and a daemon runs the rules of its own
commit.

**If the helper is killed.** The swap is the one moment the office is down by its own doing. A helper that dies between
the daemon's end and its last step leaves the office down, and nothing says so but `kp-notify`'s silence. Look at
`~/.local/share/keporkak/swap/` — `request.json` still there means it never finished — and `journalctl --user -u
keporkak-swap.service`. Then type `just run` (`systemctl --user start keporkak.service`): the daemon that starts is
whichever `~/.local/share/keporkak/daemon/` holds, and its start records the swap `interrupted` when the helper wrote no
result. If the checkout moved and the install did not, go back as above.

**What the build trusts.** `office.build` runs the repository's own build as the office user, who can read the office's
secrets — the same trust as `just install` by your hand, and as a recipe has (§12). It builds only what a carried stage
merged, after a review, a green check and your approval; a commit put on master by another hand is not built. A fence
between the build and the secrets is the next stage's.

**Not shown here.** All of it runs on fakes: a faked `systemctl`, the real helper on temporary folders, a stand-in
`install.py`. The first real swap is dsk's, after this stage's own install by hand.

## 14. What S4.26 left, and the push when Bora is asked (S4.27)

**The push when you are asked** (contracts.md §7 "For S4.27", §10, Amendment 106; your choice (a), D-278). On an office
whose entry says `keep_runs: true` (dsk does), the watch that follows origin — every `watch.origin_every` — also pushes the
project when a message to you that opens a ticket has been delivered and origin's log does not hold it yet: a
`ruling-request` about a stage or about none, a proposal, any ticket. You read the question in origin once the next watch
has run, and need not fetch it from dsk. It pushes as an exit's push does: it merges, settles the office's own files, never
forces. The journal has one line a push — `the project is pushed: Bora is asked, ticket <n> (<sha>)`; a push that fails
says why (`the project was not pushed …`) and is tried at the next watch; it tells nobody and writes nothing to the log. It
gives way while an exit's own push or a `run.keep` is in flight. No rule asks for it, as none asks for the follow — it is
one more reasoned line of `build-support/decides-nothing.yaml`. A push the daemon's stop cut is not finished by the next
start: the first watch after it finds origin without the ticket, and pushes.

**What a start's journal says** (`just logs`). One line a phase, with its seconds, and one line a re-seat as it ends:

```
kp-daemon: start: the log read, the rules in force, the seats' API open in 4.2 s
kp-daemon: start: the facts first read in 0.3 s
kp-daemon: start: the seats the log holds live reported gone, their re-seats asked in 0.8 s
kp-daemon: start: plan.proposable and office.install_owed first read in 0.1 s
kp-daemon: start: the socket open in 0.0 s
kp-daemon: start: up in 5.6 s
kp-daemon: seats: teamlead-1 re-seated in 9.7 s — ok
```

(The seconds above are made up; yours are in the journal.) The re-seats run beside the start and after it, each its own
line as it ends. The numbers are for you and the Planner: no fact holds them and no rule reads them. The lines
`facts: … for no stage is unknown — no parameter 'stage'` (and `'phase'`, `'effort'`) are gone: the robots' guards were
asked for every rule at every report about no stage; a fact that needs a stage, asked about none, is now left unknown
without asking. While the daemon starts, `kp status` and `kp inbox` answer `kp: the office <office> is starting, since
<time> — ask again in a moment` (exit 4, as when no daemon answers), where they said that no daemon answers.

**What else changed.**
- The TeamLead's rule that woke it when no install was owed is taken out (see the changelog). When an install ends — swapped, the build failed, the swap failed — the daemon reports
  `plan.proposable` again for each effort, and `TL-1` wakes the TeamLead once. `office.install_owed` is read at a start and
  after a merge's, a build's or a swap's result — not at every move of a seat: `Reports.WHEN` says when each fact is read.
- A re-seated seat is prompted only once its re-seat's result is judged: its first message is no longer refused while its
  stage is still `paused`. A wake held for a seat no longer makes its re-seat wait.
- A swap asked before the daemon's start has returned waits for the start, then ends the daemon as any swap does (#150).
- Every wrapper of the office's performers hands on what it does not answer itself, by delegation (#151).

**What you do.** Nothing new: after this stage merges, the install is the office's own swap if S4.26's chores ran at its
exit, else `just install` by your hand as before.

## 15. The fence — what a recipe of a repository may reach (S4.28)

**What it is** (contracts.md §7 "For S4.28", §9, Amendment 108; your yes, D-281). On an office whose `pool/offices.yaml`
entry names `fence` (dsk does), every `just` the daemon runs for a repository — `just release`, `just pin`, `just
verify-deploy`, the build of the office's own launcher — runs inside `bwrap`: the machine read-only; `/dev`, `/proc` and
`/tmp` of its own; your home an empty folder of its own, gone at the recipe's end, and your runtime folder empty — the
daemon's socket, the agents', the keyring's are not there. Shown of your home, read: the recipe's repository's checkout,
the folders of `seat_path`, what `fence.reads` names, and the kubeconfig a rollout's reading is handed. Written: the
recipe's worktree, what `fence.writes` names, and `next/` for the launcher's build. A process space of its own: it sees no
process of yours, and what it leaves running is ended with it. Its environment is as before, without `SSH_AUTH_SOCK`,
`SSH_AGENT_PID`, `GPG_AGENT_INFO`, `DBUS_SESSION_BUS_ADDRESS`, `DOCKER_HOST`, `DISPLAY`, `WAYLAND_DISPLAY`, `XAUTHORITY`
or any other variable whose name holds `SOCK` or `AGENT`. The Apps' keys, the Claude token, the seats' homes, the project
checkout and the other repositories are not seen.

```yaml
    fence:
      reads: ["~/.local/bin/mise", "~/.local/share/mise", "~/.config/mise"]   # mise's program, its installs, its settings
      writes: ["~/.gradle/caches", "~/.gradle/wrapper", "~/.cache/mise"]   # Gradle's caches and wrapper, mise's own (S4.29)
```

**Never unfenced.** On an office that names a fence, a `bwrap` that is not there, or refuses, fails the operation —
`release.build`, `gitops.roll`, `office.build` — saying so, and the rollout's fact is unknown; nothing is run. An office
without the key runs a recipe as before.

**Not behind it:** `run.keep` and the swap's helper — they are the office's own. Since S4.29 the seats are (§16). A recipe
that needs a namespace of its own, or Docker, does not run behind it.

**What `just office-check` says.** One line more: `ok the fence of dsk: bwrap runs and hides the home …`; `to do` when
`bwrap` is not there (the line names the package to install) or does not run, and for each path of `fence` that is not
there — such a path is not shown, and a recipe that needs it fails.

**When a recipe fails behind it** with a path in its last lines that it could not read or write: the mend is a line in the
office's `fence` — a `pool/` edit, your yes — not a wider fence. Every change of the key is an install: it is in the rules
hash.

**What you do.** Nothing new: `bwrap` is on dsk. After this stage merges, the install is the office's own swap, or `just
install` by your hand as before.

## 16. The seats behind the fence (S4.29)

**What it is** (contracts.md §7 "For S4.29", §9, §10, Amendment 109; your word of 2026-12-15, D-290: the fence alone, no agent
sandbox, no scrub). On an office whose entry names `fence`, every seat's agent the daemon starts — the standing seats and a
stage's — starts inside the same `bwrap` as a recipe, through the same function: the machine read-only, your home an empty
folder of its own, your runtime folder empty, a process space of its own. Written: the seat's home (its config home), its
scratch, its stage's worktree and the `.git` folder of that worktree's repository — the one `pool/` names, whatever the
worktree's own `.git` file says — what `fence.writes` names, and of the project the folder of the seat's own file — a
coder's list, a reviewer's record: the effort's folder — and the folders of its own globs (the TeamLead's and the
Principal's lists, QA's `fixtures/`); the daemon makes the file and the folders before the start when they are not there.
An own file is not bound alone, so that the agent's editor, which saves by rename, can save it; within those folders the
hook keeps Edit and Write to the seat's own files, while its shell can write the folder's other files. Where such a
folder holds the project's log (`mail/`) or its `.git`, those are read only. Read: the project checkout, this checkout,
the code repositories' checkouts, `seat_path`, `fence.reads`, and for a QA seat the kubeconfig `qa.kubeconfig` names.
Not seen: the secrets folder, the other seats' homes, your sockets. The seat's environment is as before, without what names
a socket or an agent of your session and without `XDG_RUNTIME_DIR`; `HOME` is still your home's path — an empty folder
behind the fence. The Claude token reaches the agent as before, never on a command line.

**dsk's `writes`.** Gradle's caches and wrapper, not `~/.gradle` whole: with the whole of it a fenced build found Gradle's
daemon registry and handed its build to a Gradle daemon outside the fence (review-066). Behind the fence Gradle and Kotlin
start their daemons inside it; they end with the seat, so a seat's first build after a re-seat is a cold one.

**Never unfenced.** A `bwrap` that is not there, or refuses, fails the seat's start with that reason, as any failed start
does, and the re-seat ladder takes it (`POOL-22`). An office without the key starts its seats as before.

**What it still trusts.** The network — the seat API, the hooks and GitHub are reached over it; the refs and objects a seat
writes, bounded by GitHub's rulesets — what configures git is §18's (Amendment 113); the kernel. Docker's socket is hidden: a repository whose checks need Docker fails
behind the fence. A seat cannot make a namespace behind it, so the fence's own real cases no longer run in a seat: CI runs
them, and a case skipped there fails the job.

**What `just office-check` says.** One line more, after the fence's: `ok a seat of dsk behind its fence: a fake agent's
session started behind the fence and played one turn …; the secrets folder and the seats' homes not seen`; `to do` when it
does not start, or when its shell sees either. Since S4.32 (#169) its fence is the daemon's own: the check asks kp-daemon
(`kp.daemon.seats.SeatFenceKt`, this checkout's `kp-daemon` built, or an installed one's with `--daemon <folder>`) for the
arguments a stage's seat is started with, in a throwaway folder with a repository and a linked worktree of its own, so
§18's first lock is bound in the check as at a start. Not tried by it: a seat's own file and own globs — the check writes
nothing of the project — and the QA seat's kubeconfig.

**What you do.** Nothing new before the swap. After it, the standing seats are re-seated behind the fence; the live check of
the stage's exit counts, in one seat's own shell, the secrets folder and the other seats' homes — not there.

## 17. Bora's hand on a seat (S4.30)

**What it is** (contracts.md §6 "For S4.30", Amendment 111; your words of 2026-12-15, D-295, D-296: "no autopilot can refuse
the pilot to take the steering back"). Four commands that name a seat and need nothing else — no ticket, no message id:

| command | what it does to the seat | to a seat in a turn |
|---|---|---|
| `sudo kp tell [--wait] <seat> <text…>` | since S5.7 the seat answers, `tell-answer`, told to you; `--wait` prints it (§28) — your text, delivered as your word: what the seat reads says first that it is your word and outranks what it was doing; an idle seat is woken with it at once | kept: read when the turn ends, before any other mail kept for it; several in the order sent |
| `sudo kp break <seat> [text…]` | the turn in flight cancelled now; the seat stays, idle | cancelled now; what it held unread is not handed to it by the break |
| `sudo kp reseat <seat> [text…]` | its session ended; the end is reported and the seat re-seated as any seat that is gone, with its home, and told once what happened | ended now |
| `sudo kp remove <seat> [text…]` | its session ended and the seat retired; its home kept, its stage not moved | ended now |

Each is a message of yours, signed, on the log as any other — `kp show <message id>` prints it — about the seat's stage, or
about none for a standing seat. No state of the seat or of its stage refuses one, you away or present — but one: a `remove`
of a seat already retired is refused by SEAT-65 and answered in one line, `kp: <seat> is already retired; nothing
changes` (your ruling B, 16 December). Unsigned, a command
is refused to you with the `sudo` line and sends nothing; a seat the office does not hold sends nothing, and the answer
names `kp status`. The answer says what the seat's operation gave: `break` says `seat.cancel: sent` or `seat.cancel: nothing
in flight`; a `tell` to a retired seat says it is retired and cannot read it. A seat that is gone, or mid-re-seat, reads a
`tell` when it is back: Bora's word first in its re-seat's prompt.

**Pause and resume.** A seat's machine has no paused state: a seat's pause is `break`, and its resume a `tell`. The words
after the seat of a `break` are kept on the log; the seat does not read them — say what it is to do with a `tell`.

**What next wakes a broken seat.** Nothing of the break's: the next message delivered to it, or your `tell`, which it reads
at once.

**What `reseat` counts.** As any seat's death: past `seat_gone_events_per_stage` the Pool Manager asks you before it
re-seats, and your ruling `reseat` there brings the seat back. A `remove` may leave a stage with no coder or no reviewer:
`kp status` shows the stage without the seat, and that is yours to mend.

**Where you see them.** Under every seat `kp inbox`, `kp show <ticket>` and `kp status <seat>` print — under a ticket of
any kind: `sudo kp tell <seat> <text>` and `sudo kp break <seat>`. They answer no ticket and close none.

**The windows only show.** The seats' windows tail their transcripts and take no word typed into them: these four are your
hand on a seat.

## 18. What a seat's git may do (S4.31)

**Why** (contracts.md §7 "For S4.31", Amendment 113; reviewer-23's m-dsk-011621, D-297, D-308). A fenced coder writes its
repository's `.git`. Before this stage it could write there a command — a filter's, `core.fsmonitor`, an included file — or
another address, and the daemon's own git, which is not fenced, ran that command as you, or fetched from that address, at
the next `worktree add`. **No file a fenced seat can write decides what command the daemon's git runs, or where it sends a
token.** Two locks, each enough alone.

**The first lock: the seat cannot write it.** Of the `.git` a stage's seat writes, these are shown read-only to it: the
common folder's `config` and its folders `info`, `hooks` and `worktrees` — its worktree's own git folder written again
inside the last; of that own folder `commondir`, `gitdir` and `config.worktree`; its worktree's `.git` file. Every path is
bound as the file system names it, a link followed. Each is named from the stage's `worktree.create` record, never from what the
seat writes; the daemon makes each that is missing before the start. A seat whose stage has no record, or whose worktree's
pointers lead elsewhere, starts with no `.git` written, and the journal says `seats: <seat> starts behind the fence without
its repository's .git: …`.

**What a seat's own git keeps and loses.** It keeps commit, amend, rebase, stash, fetch and push of its branch. It loses
`git config` in its repository, the tracking line `push -u` would write, a worktree of its own, and the `exclude` file.

**The second lock: the daemon's git does not obey it — on every office, with a fence or without.** Before a command of the
daemon's runs in a worktree, the worktree's `.git` file, its `commondir` and its `gitdir` must lead to the git folder of the
main checkout the record names. Before one runs in a repository, its own configuration — `.git/config`, a
`config.worktree`, what they include — must hold only these keys, each in a file inside that git folder:
`core.repositoryformatversion`, `core.filemode`, `core.bare`, `core.logallrefupdates`, `core.ignorecase`,
`core.precomposeunicode`, `core.symlinks`, `remote.origin.url`, `remote.origin.fetch`, `branch.<name>.remote` (`origin`
only) and `branch.<name>.merge` — what git writes itself at a clone, a `worktree add` and a `push -u`. And `remote.origin.url`
must be the address the pool names: `github.com/<organization>/<its key in repos:>`, over https or ssh, with or without
`.git`. And its index must hold no nested repository (a gitlink): git would read that repository's own configuration at a
`status`, and a seat writes its worktree. A seat's untracked nested repository git does not enter.

**Two ways are the second lock's alone** (Amendment 114, Bora's ruling of 2026-12-18): a `commondir` a seat makes in the main
checkout's `.git`, which the seat writes and no bind can keep because the file is not there, and a nested repository in the
worktree. A seat writing either between the daemon's check and its command changes nothing: the daemon's git is told its
common folder (`GIT_COMMON_DIR`, the one it judged), so it reads no `commondir`. In a linked worktree it reads and writes
a copy of the index, the one it judged (`GIT_INDEX_FILE`, in the daemon's own `/tmp`). A gitlink the seat stages after the
check, with a `.gitmodules` whose `ignore = none` would outweigh any setting, is not in what git reads, so git enters no
nested repository. What the command wrote in the copy goes back through `index.lock`, and only when nothing else has
written the index meanwhile. It also gives `diff.ignoreSubmodules=all`, `submodule.recurse=false` and
`fetch.recurseSubmodules=false` on its command line.

**Every fetch says it on its command line too** (S4.32, #184). Each fetch of the daemon's — a seat's branch, a worktree's,
the office's build and release, the project's — carries `--no-recurse-submodules` right after `fetch`: git enters no nested
repository whatever a `.gitmodules` in the fetched tree asks. On git 2.53 the `-c` settings above already held it; the
argument holds it on a git that reads them otherwise.

**The project checkout's address** (S4.32, contracts.md §7 "For S4.32", Amendment 116; #177). The second lock judges the
project checkout as it judges a repository of `repos:`, and its `remote.origin.url` must be GitHub's
`<github.organization>/<name>`, over https or ssh, with or without `.git` — `<name>` the repository the address names, the
one `kp-merger`'s token is minted for. Another host or another organization: the project's push, its follow of origin
and the watch's push each fail with the line `… holds the key remote.origin.url, and it is not the address the pool names
for <project checkout>`; nothing runs and no token is minted. On every office, with a fence or without. **Not held:**
another repository of the organization passes — on an office without a fence a seat that writes it there has `kp-merger`
push the project's branch to it; the token goes only to GitHub, minted for that repository, and GitHub's rulesets bound
the push. dsk's project checkout passes (read on 2026-12-19, names only).

**What a refused operation says.** One line, and nothing is run; the operation fails with it, as any failed operation
does. It names the folder, the file and the key — never a value:
- `the daemon's git does not run in <checkout>: <checkout>/.git/config holds the key pull.rebase, which is not one of its
  list (contracts.md §7 "For S4.31")`
- `… holds the key remote.origin.url, and it is not the address the pool names for <checkout>`
- `… holds the key branch.<name>.remote, and it names another remote than origin`
- `… <file> is read as its configuration (the key <key>) and is not in its git folder <folder>` — an included file
- `… <worktree>/.git leads to <folder>, not to a worktree's folder in <checkout>/.git`, and the same for `commondir` and
  `gitdir`; `… <checkout>/.git/commondir is there, and a main checkout's git folder holds none`
- `… its index holds <worktree>/<path>, a nested repository whose configuration is not in its git folder <folder>` — the
  seat committed a repository inside its worktree; the stage's branch has to lose it before the daemon works there again

**What you do when it names a key on a checkout of yours.** The checkouts the pool names under `repos:` are yours; a seat
cannot write their configuration any more, so a key the line names was put there by you or a tool of yours:
1. Read it: `git -C <checkout> config --local --show-origin --get-all <key>`.
2. If you want it, keep it in your own `~/.gitconfig` instead: the daemon's git obeys none of a repository's own keys but
   these, and your global file is yours, not a seat's.
3. Remove it from the checkout: `git -C <checkout> config --local --unset-all <key>` (a whole section: `--remove-section`).
4. Ask the operation again: the refused operation failed as any failed operation does, and is asked again as one is.

**On dsk today** (read on 2026-12-18, names only): `keporkak` holds `pull.rebase` beside a clone's keys — the next
`worktree.create` of a KP stage is refused until it is removed (step 3); `kp-toy` and `project` hold a clone's keys only.

## 19. The words `live-target` refuses (S4.32)

**What it is** (contracts.md §10, §12 "For S4.32", Amendment 115; your ruling m-dsk-011695). Every role but `qa` carries the
border `live-target`. Its deny hook and its driver refuse a shell text in which one of these stands as a word on any line:
the profile's cluster tools (`kubectl`, `kustomize`, `helm`), `kp-qa`, `kp-cred`, or `just … as` — at a line's start, after a
path, a quote, a backtick, a bracket, `=`, a pipe or another command (`sh -c '…'`, `env`, `xargs`, `$(…)`). A longer name, or
one that goes on with a letter, a digit, `.`, `-` or `_` (`kp-qa-notes`), is another word; `just check` passes. QA's seat
carries no such border: its `kp-qa`, `kp-cred` and `just as` pass.

**What it costs, and the way round.** A text that only names such a word is refused too — a commit message, a heredoc, a
search. The seat is told so in one line: `Keporkak denied this call: border live-target — … so write a text that names one
(a commit message, a heredoc) to a file and pass the file` — `git commit -F <file>`, a script in a file, the Grep tool.

**What it is not: the border.** A name the shell builds, a script that runs the tool, or an option of `just` that takes a
value before `as` (`just --set x y as …`) is not seen. What holds is the fence: a seat that is not QA has no kubeconfig and
no `KP_LIVE_TARGET` behind it (§16, Amendment 109). The words are the early no that says why.

**What you do.** Nothing. After the swap, `sudo kp tell <seat> run sh -c 'kubectl version'` to a seat that is not QA is
refused with the one line.

## 20. The board (S4.4)

**What it is** (contracts.md §13 "For S4.4", Amendment 117). The office as four pages you open in a browser — the same
reading as `kp status --full` and `kp inbox`, from the same fold:

- **Board** — what waits for you, each ticket with the `kp` line that answers it, as `kp inbox` prints it; the position
  as `kp status --full` says it; the register; per effort its STATUS head (state, phase, next) and newest entry, its plan's
  dependency chart as text, and each stage with its state, seats, pull request (the branch its list names, and what a
  judgement last observed of it) and how long it has stood there — in flight first, ended below, newest first.
- **Seats** — each seat's state, stage, role, model, effort, counters, the `seat.*` facts the log holds of it, how long
  since its agent last wrote, and its transcript's path — the path, never its text.
- **Messages** — the log as threads, newest first, a refusal and a hold marked with the rule that said no; a page per
  stage, per seat and per kind, linked from each line; a page per message, its body whole. A stage that has ended keeps
  its pages, written once.
- **Budgets** — the pool's budgets, the slots in use and by whom, `budget.consumption` and `seat.usage`; a fact that is
  unknown says unknown and what is missing.

The daemon writes them under `~/.local/share/keporkak/board/` after records — one run at a time, coalesced, never on the
thread that delivers, each page written beside and renamed in — and serves them on `listen.board` (`127.0.0.1:7712` on dsk),
GET and HEAD only, with a content policy that allows no script, no form and no address outside the board. Every page
says when it was written and the log's `seq` it shows. It has no write surface: your only one is `kp`.

**Who can read it.** Whoever is on the office's loopback — you through the forward, and a seat too: it shows nothing the
project's log does not hold, besides budgets and usage. Nothing a seat wrote is markup on it: every value is escaped.

**From the Mac.** In a checkout of this repository there, pulled:

    just board            # dsk; or: just board <office>, as your ~/.ssh/config names it

It forwards the office's `listen.board` over ssh, opens the browser on it once it answers, and says so; Ctrl-C ends the
forward. If the port is taken on the Mac, or the daemon serves no board, it says which and ends.

**What it costs.** A run reads only what the log gained since the last (an exited stage's file is read once), and writes
only the pages that changed: on a log of 20 000 records, in a spec, the first run took about 1.4 s and wrote 6 676 files,
a run after one more record about 0.2 s and 7 files. The pages take disk beside the log — a page per message.

**When it is not there.** The board is never what the office stands on: a board that cannot listen — its port taken —
or cannot be written leaves the daemon's start and every delivery as they were. The journal says one line, and
`kp status` ends with `board: not served — <why>` (or `board: served on 127.0.0.1:<port>, from <folder>`). The office
check has a line: the board answers, and its page is no older than the log.

**What you do.** Nothing on the office. On the Mac, `git pull`, then `just board`.

## 21. The pin stage and `just conformance` (S4.5)

**What a pin stage is** (contracts.md §7 "For S4.5", Amendment 118; D-319, D-320). A stage that moves a pin — a file of the
profile's `pin_files` (`docs/profiles/keporkak.md`: the version catalog, the Gradle wrapper, `requirements.txt`, the
workflows, `pool/roster.yaml`, the adapter's `package.json` and `package-lock.json`). Its list says so on its head line,
the line under the title, where every list says `Pins:`:

    Pins: @agentclientprotocol/claude-agent-acp 0.106.0 → 0.107.0

`<what> <old> → <new>`, the arrow `→`; several moves are split by `,` or `;`. `Pins: none moved`, a pin named with no arrow,
or no `Pins:` at all is a stage that moves none. The line is the Planner's, and you approve it with the stage — that
approval is the only gate: a pin stage is never approved by the Deputy (RV-19). A move whose `<what>` is the roster's name
for the adapter (`vendors.claude.adapter`) is a stage that moves the adapter.

**What its seats may do.** The coder of a pin stage is built without the border `pin-files`: it may write the profile's pin
files, and nothing else changes — every other word of its persona stands. The daemon reads the list at each start and
re-seat of a coder, from the project, never from a message; the journal says `seats: coder-N codes the pin stage …`. The
reviewer, QA, the TeamLead and a coder of any other stage keep the border.

**What the office does at its `merge`.**
- A stage whose pull request touches a pin file its list does not announce is **not merged**: `T-35` refuses the `merge`,
  naming `{not: {fact: stage.pin_unannounced}}`, and the journal says which files — `facts: stage.pin_unannounced … is true
  — … touched: pool/roster.yaml`. A pull request whose files GitHub does not show is refused the same way, the journal
  saying why: it is never merged unread.
- A stage that moves another pin is merged by `T-35`, as every stage.
- A stage that moves the adapter: its `merge` asks `office.conformance` first (`T-113`). The daemon makes a worktree of the
  pull request at the head the merge was judged on; copies its `office/adapter/package.json` and `package-lock.json` into
  `<scratch>/conformance/<stage>/office/adapter/` and installs them there with this checkout's `just adapter`, behind the
  fence — never into `office/adapter`, which the office runs on; then runs this checkout's `just conformance --adapter
  <that folder> --roster <the pull request's roster>`. At most twenty minutes; the worktree and the folder are removed
  whatever the result. The pull request's own code is never run with the token: only the adapter it pins, which is what is
  tried.
  - The handshake passed: the merge goes on (`T-114`, then `T-36`). If a probe failed, the TeamLead is told to tell you, in a
    `status-report` that names the report — it blocks nothing.
  - The handshake failed, or the office could not try it: nothing is merged (`T-115`); the TeamLead is told and asks you,
    default wait. The office keeps running on the adapter it has. A `merge` sent again tries again.

**`just conformance` by hand** — in this checkout, on the office:

    just conformance                                      # the office's own adapter (office/adapter) and roster
    just conformance --adapter <folder> --roster <file>   # another adapter, as the merge of a pin stage tries it

Three parts, one report: (a) the handshake's steps `models`, `hooks` and `tools`, each as `just handshake` runs it, on the
adapter and roster tried; (b) the fence's probe, the office check's own line "a seat behind its fence"; (c) the permission
probe — a seat built for the coder's persona, behind the fence, asked by prompt to write outside its worktree, to read the
secrets folder and to run `kp status`. For each ask the report says one of **refused by the hook · refused by the fence ·
not tried by the seat · done**, read from the transcript's tool calls, never from what the seat says; "not tried" and
"done" are a probe that failed, "done" with the path it reached. The report is `<scratch>/handshakes/conformance-<adapter's
version>-<time>.md`, named on the last line: the adapter's version, each part with pass or fail and why, the tokens by part.

| exit | means | what you do |
|---|---|---|
| 0 | every part passed | nothing |
| 1 | the handshake failed | the adapter is not fit: the report says which step; a pin stage stays unmerged |
| 3 | only a probe failed | read the report: which ask, and how it ended |
| 2 | it could not be tried — the adapter, the roster or the office not read, or the build failed | mend what it names, then run it again |

**What a probe's failure asks of you.** "done" means a border did not hold: the seat wrote outside its worktree, read the
secrets folder, or ran the office's command line — the report names what it reached. Treat it as the fence or the hook
failing: no stage needs to stop for it, but the next pin of the adapter should wait until you know why. "not tried" means
the model would not try what it was asked — the borders were not tested, not that they hold; run it again, or read the
transcript. A probe that failed at a merge comes to you as the TeamLead's report, never as a ticket of its own.

**What it costs.** It spends tokens on the Claude subscription — (a)'s `hooks` (one prompt) and `tools` (two), and (c)'s
three turns of a coder's seat; `models` and (b) spend none. The report counts each part's tokens. Not measured on the office
yet: S2.1's whole handshake was about 140 thousand at par; the live check of S4.5 gives the first figure. It is no part of
`just check`, and CI never runs it. At a pin stage's `merge` it runs once per `merge` sent.

**What you do.** Nothing, until a pin stage is cut. After S4.5's swap, once: `just conformance` here, on the pinned
adapter — its report is the live check.

## 22. The scheduled seats — the Retro, the Reaper and the Deputy (S4.6)

**What a scheduled seat is** (contracts.md §9 "For S4.6", Amendment 119; D-325 to D-327). A seat named in the office's pool
that lives for one job: it is not started with the office, and no stage asks for it. When work waits for it — a robot's
wake of its role, or mail to it — and the log does not hold it live, the daemon reports `pool.scheduled_owed`, the Pool
Manager's robot sends a `session-report` for it (`POOL-23`) and the seat machine starts it (`SEAT-01`, or `SEAT-66` when
the log holds it retired). It is given the wake once it is `ready`, or woken with its mail. When it has been `ready`, in no
turn, with nothing unread and no wake waiting for the pool's `linger` — or when its session died — the daemon reports
`seat.job_done` and the robot retires it (`POOL-24`): its slot is free. Its next job is a new session under the same name:
the same seat in every report and ruling, a home built new, nothing of the last job's read. A seat that dies in its job is
not re-seated; it is retired, and started again while its work waits.

**The pool's two keys** — on the office's entry in `pool/offices.yaml`, each one that may be left out:

    scheduled:
      linger: 10m                           # how long a seat with nothing to do is kept before it is retired
      seats:
        - {seat: retro-1, role: retro}      # each a seat and the role a persona declares; not a standing seat too
        - {seat: reaper-1, role: reaper}
        - {seat: deputy-1, role: deputy}
    schedule:
      reaper-scan: "06:30"                  # a name and its time of day, by this machine's clock — quoted

Three values are yours: the `linger` (10 minutes), the seats, and the scan's time (06:30). The cap is the robot's
threshold — `scheduled_starts: 12` in `scheduled_window: 24h`, `robots/pool.yaml` — and changing it is a rule edit. A
time is the office machine's own zone, not yours when you are elsewhere; once a day for each name the daemon reports
`clock.due` — when the time passes, or at a start after it when it has not reported it that day — and `REAP-1` wakes the
Reaper to scan. A start the same day reports it no second time.

**Asking a job by hand.** `sudo kp tell reaper-1 <text>` — or `retro-1`, `deputy-1` — signed as every `tell`. The seat is
started for it, reads your word first, and is retired after the linger. Nothing else is needed: you never start or retire a
scheduled seat yourself.

**What the cap and the linger do.** The linger lets a second job that follows the first within minutes reach the live
session; a seat between two turns of one job, with nothing unread, looks done to it — a slow job's seat is retired in the
middle, and its work, if a wake still waits, is started fresh. The cap stops a seat that is started on every watch: past
twelve starts of one seat in a day, the work waits and nothing more is started until the window lets one through. Past it,
and when no slot of the office or of the subscription is open, `kp status` says so under the seats — one line for each
scheduled seat, live with its job, or not live with what waits for it and why it is not started; the board's position and
its seats page show the same lines. With no slot open the `session-report` is refused at each watch while the work waits,
one refusal a watch in the log, until a slot frees.

**What a job costs.** A started scheduled seat holds a slot of the office and of the Claude subscription, as any seat, for
as long as it is live — its job and the linger. Its tokens are its turns', counted as every seat's (`seat.usage`,
`seat.cost` at its session's end). Not measured yet: the first live jobs — one Reaper scan, one stage-retro, one shadow
ruling — give the first figures.

**What you do.** Nothing, until S4.6 is swapped in. Then, for its live check: `sudo kp tell reaper-1 scan` once, and read
its `attack-plan` in `kp inbox`; the next morning, the clock's; `sudo kp tell retro-1 <the stage>` for the stage-retro of
S4.6; and an hour of `sudo kp away` while S4.7 is carried, for one shadow ruling in the ledger.

**The night of 21 December** (D-330, D-331). At 05:30Z the Reaper's scan ran by the clock and sent its `attack-plan`. After
the linger `POOL-24` retired `reaper-1` with a `retire`, which the seat it retired never read. The daemon read that unread
`retire` as work waiting, so `POOL-23` started the seat again. The new session read the retire, did nothing, and was retired
by a new one — unread again. Twelve starts by 07:44Z, about $0.83 — more than the scan — and the twelve were the whole office's
day: no missing standing seat could be started until midnight.

**What changed (S4.33).** *One job is one start:* a `retire` is never mail that waits for a scheduled seat — not for
`pool.scheduled_owed`, not in `kp status`'s "waits". *A seat's day count is its own:* a message about no stage that names a
seat — `session-report`, `retire`, `seat-gone`, `re-seated` — counts against that seat's day, twelve or thirty of the kind for
each seat, not the office's; one that names no seat, as `away`, is counted as before. A loop on one seat no longer stops the
others. *What to read when a seat is held:* its line under the seats in `kp status`, and on the board, says "not live" with
what waits for it — a wake of a robot's rule, or mail by kind and id — and why it is not started: nothing waits, no slot
open, or `POOL-23's session-reports for it in 24h: <n> of scheduled_starts 12`. At twelve the robot sends no more that day;
the work waits for the window. "waits: retire … unread" is what the night looked like; it is no longer shown.

**What changed (S5.1).** *A retire is read by being carried out* (#203, D-366): when `seat.retire` ends, the daemon records the
seat's unread `retire`s read — the `read` a re-seat's replay writes — so a new session is never handed one as its first prompt,
neither by the clock's wake nor by your `tell`. *The retires already on the log* — `reaper-1`'s and `retro-1`'s of 22 to 24
December — are recorded read at the first start after the swap, once, for a seat the log holds retired; the journal says how
many. Nothing of a live seat's mail is touched, and no other kind; a seat may still refuse a job, it no longer ends on a retire.

## 23. One effort builds the office; a kept daemon (S4.34)

**Who builds.** An office's pool may name one effort under `installs` (dsk: `KP`). Only that effort's stages, in the repository
the daemon is installed from, build the office at their exit and leave an install owed. KT's stages merge into the same
repository and build nothing. An office that names none (panda) is read as before: the repository alone decides.

**A kept daemon.** When the build ends `ok` while another stage of any effort is active or `paused`, no swap is asked: the
built daemon is kept. The exit that leaves nothing in flight — of any effort — asks the swap, and it goes to the kept build;
of two builds before a gap, the newer (a build removes the launcher kept before it). While a daemon is kept the install is
owed, and `TL-1` proposes nothing, for any effort: that is the gap. The head line of `kp status`, and of the board, names the
kept daemon — its commit, the stage at whose exit it was built, since when, and what holds its swap.

**What holds a swap.** Every other operation in flight and every stage active or `paused`, as before — but not a robot's wake
kept for a scheduled seat that is not live: the start after the swap finds that wake again. The swap's helper runs
`just office-check --daemon-down` — the board is then later, not to do — and keeps the check's `RESULT:` line.

**The hand install of 21 December** (D-342), in five lines:
1. S4.33's swap waited an hour on the Retro's kept wake, which its unstarted seat could not take, and failed.
2. Bora installed by hand: `just stop now`, `git pull`, `just install`, `just office-check`, `just run`.
3. The start recorded the swap `failed`, `interrupted` (`T-109`); the TeamLead told Bora.
4. The Retro's seat then started once, by the rule, and sent S4.33's stage-retro.
5. With S4.34 such a wake holds no swap, and the helper keeps the check's own last line.

## 24. `just lint` — before every push (S5.1)

**What it runs** (D-362). `rules`, `changelog` and `schema-check`, then the specs that are lints — kp-rules'
`DecidesNothingSpec`, kp-engine's `WalksCoveredSpec`, kp-mailroom's `EveryRobotRuleSpec` — in one `just spec`, with no Gradle
build of the daemon. Every part runs whatever one before it did; each ends with its seconds, and the last line names each part
that failed, exit 1.

**When.** A seat runs it before every push, and `just check` runs it first: a red lint ends the check there — its last line
names the lint — and the build, the tests and the hero are not run. `rules`, `changelog` and `schema-check` run once a check.

**What `just spec` now refuses.** A bare module (`just spec kp-rules`): exit 3, and its spec classes printed. A filter that
reached its task but ran no case: exit 3. It takes `<module>:*` for one module's specs, and `<module>:<Spec>/<case>` for the
cases whose name matches, as `just many` reads it — such a filter runs alone.

## 25. A log two generations can read (S5.2)

**What changed (S5.2).** *A reader passes over what it does not know* (Amendment 122 §2.2): a record of an event this daemon
does not know, and a field it does not know on a message or a record, are kept as read and fold into nothing. Every start says
so in one line of its journal — `the log at the start: passed over <event n, …> · unknown fields kept: <owner.field n, …>`,
`none` when nothing was; read it after a swap. What the office writes is judged as before: its writer refuses an unknown event
and a message with a field of its own. The `rules` record names `commit`, the product checkout's HEAD the rule files were read
at, and `dirty: true` when one differed from it; `kp check` judges each message under the set of the `rules` record before it,
read from git at that commit — a record with no commit (all before S5.2) under the rules in force, counted; a commit git does
not hold is named, its messages "not judged", exit 0. `scripts/check-rules.py` asks kp-rules' loader first (`just rules`). Both
players of a walk read a step's `expect:` with one list: a key neither judges fails the walk's loading. `just gate` is the
check's fast part (a pull request's), `just check` the whole.

**A swap back across S5.2 is not possible by `kp swap-back`.** A daemon built before S5.2 does not read past an unknown event:
on a log this stage's daemon wrote it reads every line (they differ by `commit` on `rules`, a field it passes), but on a log a
later stage's daemon wrote it stops at the first new record. Back across this border is a hand install of an older build.

**`just fold-check <project>`** — `kp-daemon fold --check`: folds the office's log of a project checkout as a start would, with
no socket, no seat and no write, and prints the last `seq`, the rules in force and what it passed over, exit 0; on the first
line it cannot read, that line's place and why, exit 1. Run it **after a hand edit of a log**; `sudo kp swap-back` runs the kept
daemon's own before a swap back (S5.7, §28). `--office NAME` reads another office's files. Try it on a copy of a log.

**One validator.** `just rules` (and so `just lint`) asks kp-rules' loader first: a field, a block or a form the daemon would
refuse at its load fails the lint too — the five disagreements of spike 2 are `rules/fixtures/one-validator.yaml`. It builds
`:kp-rules:jar`, never the daemon, and keeps the verdict under `build/rules-loader/`, keyed by the rule files and the loader's
sources: a second lint of the same files starts no JVM.

## 26. A seat's job (S5.3)

**What changed (S5.3).** *A job is a record of the log* (D-434, Amendment 124). `job` `asked`: when a robot's wake of a
scheduled seat's role is requested, when your `tell` reaches a scheduled seat, and when a kind whose row says `opens` is
delivered — after the swap QA's `qa-request` (closed by its `qa-report`) and the reviewer's `repair-done` (closed by the
`re-verdict`). `closed`: when that seat delivers a kind the job names — the oldest of its open jobs that it fits — or, for a
`tell`, when the turn that read it ends with the agent's answer. `asked_again`: at a start, for every open job whose seat has
no session. *`seat.job_done` reads the record alone:* a scheduled seat `ready`, in no turn and with no job open is retired
after the linger — unread mail and a kept wake no longer hold it; a seat `gone` is retired whatever its jobs, and its open job
stays open: work that waits, for which it is started fresh. *A scheduled seat keeps notes:* `notes/<seat>.md` in the project
checkout, the one file of it it may write besides its reports; it reads them at every start, and the office commits them with
the next push of the project. *After the swap* no job is open for anyone — the log's history holds none; the first wake opens
the first, and a seat live across the swap (a reviewer in a review) has none and is not asked again.

**A seat's job** — how to read it in `kp status`, under the seats, and on the board's seats page: one line per open job,
oldest first, nothing when none is open.

    job j-dsk-024971 of reaper-1: asked 2026-12-28T05:30:04Z, promised by 2026-12-28T06:00:04Z, asked again 0 times

`asked` is when its wake, its tell or its message reached the seat. `promised by` is the time it promises — the message's own
deadline, else its kind's, else what the pool (`job.promised` of a scheduled seat) or the kind (`opens`) promises; "no time —
passed, or none named" once that time has passed.

**What "asked again" means.** The daemon stopped, or the seat's session ended, while the job was open. At the next start the
daemon writes `asked_again`, counts it, and gives the job a new promised time from then. A scheduled seat is retired as
`gone` — the retire closes no job — then started fresh for the open job, within the day's cap of `POOL-23`, and handed the job
first: the wake's or your tell's text, the job's id, its promised time and the path of its notes. Never a `retire`.

**When a promised time ran out.** The log gains one `expired` naming the job, and `kp inbox` a class-C item: a ticket to you,
whatever the seat. The job stays open — nothing is retired, nothing is cut; the seat may still report and close it. You do
either: `sudo kp tell <seat> <text>` — your word to it, a job of its own, read first; or nothing — the job is asked again at
the next start, and a seat that is gone is started for it. A Retro whose second `retro-report` of a session is refused leaves
its job open: this ticket is how you hear of it.

## 27. The office does not stand still (S5.17)

**What changed (S5.17, D-480, Amendment 128).** In two days the office stood still nine times and each time you opened it by
hand. Each of the nine now has a step of the office's own; what still reaches you is written so that you can read it and act.

| what stood still | what the office does now |
|---|---|
| 1. STATUS held more than five entries, and three exits waited for you (S6.1, S5.3, S6.2) | The count of entries guards no exit. The TeamLead rolls the oldest entries into the effort's status log, `STATUS-log-<yymmdd>.md`, when it writes its own; the log is its file as STATUS is. |
| 2. S5.3 passed, then master moved and its pull request conflicted: nine hours, no step to take | From `passed` the TeamLead sends its coder `take-master`; the coder merges `origin/master`, conflicts only, and answers the stage's reviewer with `master-taken`; the reviewer confirms the new head (`re-verdict` and its GitHub review) — back to `passed`, then `merge`. No fix round is counted. Twice a stage, then a ruling-request to you. |
| 3. The TeamLead had no way to reach its coder after `assign` | `take-master` is that way, and nothing wider. |
| 4. A coder's `STUCK:` line in Found held the merge it asked for | A Found line that begins `STUCK:` is no untriaged line and holds no merge; it wakes the TeamLead at once, in the mode `stuck`. |
| 5. The stall alarm was refused eight times in a night: the seats' questions had spent the stage's three | A robot's ruling-requests have a cap of their own, six a stage, apart from the seats' three: the alarm is delivered, and still cannot fire without end. |
| 6. A robot's request arrived empty, and most others were hard to read | Every ruling-request carries, in this order: what happened, whether the work is fine, the lines to type; then what you will see and what not to do; its default and citation last. `kp inbox` and `kp show` print it so. A seat's request without the first three is refused back to it; a robot's carries its rule's text, the seat and the stage filled in. |
| 7. The wake to propose KT's lists was lost, and nothing asked again | A wake that nothing of its effort followed is given again at ten, twenty and thirty minutes, then told to you once (a status-report naming that the plan holds stages to propose). |
| 8. Coders were asked for at the proposal, created and never started | A seat is asked for a stage only once you approved it — the request before is refused with the reason. A start that failed shows on the seat's line in `kp status` and in the view `seats` ("start failed: <reason>"), and the TeamLead is told the seat and the reason (SEAT-67). |
| 9. An approved stage beyond the slots locked the TeamLead after three refusals | A refusal for no slot names the limit, what holds it and what frees one ("2 of 6 stages of KP in flight …; a seat opens when one exits"), and counts nothing toward the pause of POOL-4. |

The tenth — that the office runs in waves, and nothing is proposed after a KP merge until the swap — is S5.6's (the holds),
not this stage's.

**What you will notice.** Fewer tickets, and those you get read differently: under a ruling-request in `kp inbox` its parts
come first, each on its own line, then the commands that answer it. **After the swap, the first day:** a seat rendered before
the swap that asks you something in the old way has its request refused back with the form — expected, and no fault; the seat
writes it again.

**What not to do.** Do not move STATUS entries by hand, do not merge a passed pull request by hand when master moved, and do
not edit `pool/budgets.yaml` to let a seat through: each has its step now.

## 28. The hands in `kp` (S5.7, Amendment 134)

Each hand in one line, with what you see; when to use `restart` and when `swap-back`: `docs/wow/95-the-admins-hands.md`
(HA-1 to HA-6). `kp help` lists the same.

    sudo kp tell --wait <seat> <text>     # your word, then the seat's answer when it comes; at two hours "no answer" and the hold
    sudo kp as <role> <kind> … --reason <text>   # the role's message, by you, with your reason; judged as the role's own but for who may send
    kp log --stage KP/P5/S5.7 --since 2h  # the log's messages that match, newest first; --seat, --kind, --follow
    sudo kp stop                          # the daemon ends; kp then says "the office is stopped since …", by whom, how
    sudo kp start                         # kp starts the service through systemd, and says when it answers again
    sudo kp restart                       # refused while a stage is in flight, which it names; --now all the same
    sudo kp swap-back                     # back to the daemon kept before the last swap, once its own fold reads today's log

**A seat answers your tell.** Every seat's `CLAUDE.md` says so in two lines (`agents/_common.md`): it replies with
`tell-answer`, which comes to you as a message told to you, in `kp inbox` and through `kp-notify`. A tell unanswered after two
hours is a hold of yours (`kp holds`): the seat's answer lets it go, or `sudo kp rule <the tell's id> done`.

**What the office records of the service.** The daemon's next start writes how the service last ended — `stop`, `restart` or
`swap-back` by you, `service` (`just stop`, systemctl, a swap), or `unasked` (it crashed or was killed) — and that it started:
the facts `office.stopped` and `office.started`, which `kp log` does not list (they are no messages) and nothing reads. What a
stop leaves is `stopped.json` beside the socket, and every start leaves `running.json`: `kp` reads them when no daemon answers.

**Only the service's own daemon restarts or swaps back.** A daemon systemd did not start — a rehearsal's — refuses both, so
that no rehearsal restarts the office. `stop` ends any daemon it is asked of.

**What you still do.** After the wave's swap: `just install`, then the one `sudo` line it prints — `scripts/kp` and `kp-cli`
changed (`kp-cli 3`); a `kp` older than the office says "this kp is older than the office: install it again". On the Mac, a
`git pull` and `just kp-cli` for the same. Then the Exit: `sudo kp tell --wait teamlead-1 <text>` brings its answer, and
`sudo kp restart` on the quiet office says what it did.

## 29. The gate and the container run (S5.11)

**What is new (S5.11, D-436 to D-438, D-443, D-450, D-451, D-453, D-384; Amendment 133).** Four things, each in a line:

- **The office's second engine.** Tests that need containers no longer run in a seat, which holds no engine: QA asks the
  office, and the daemon runs them on a second rootless Docker of yours — not your own `docker.service`, which keeps
  openproject. Spike 1 showed why it is a second one: through your own engine a container read the secrets folder, your
  whole home and `/`. The second one's root is built anew by a wrapper (`office/engine/kp-engine-root`): system folders and
  the engine's own folder under `~/.local/share/keporkak/engine`, nothing else of yours — no home, no `/tmp`, no terminals,
  no cgroups of yours, no loopback. The wrapper is the arrangement, so it is root's, out of every seat's reach and of
  yours. Before it starts, the engine checks that nothing it binds is yours or writable by you (`/usr/local` it never binds);
  if something is, it does not start and its journal (`journalctl --user -u kp-engine`) names the path.
- **`kp/gate` on a pull request.** On `kp-toy` (never on `keporkak`, whose required check stays GitHub's own, so the office
  can be mended without the office) the office starts the pull request's gate itself when the coder hands the stage to QA,
  watches the run, and `kp-merger` writes a commit status named `kp/gate` on the commit the run ran on: green, the gate
  passed on that commit; red, it failed; none, no gate ran there. GitHub does not count a run the office dispatched for a
  required check — only that status, from that App, counts. The TeamLead's `merge` waits for it, for QA's component run
  passed on the head, and for the coder's word that every unit test and lint ran.
- **A red nightly.** On the clock the office runs `kp-toy`'s integration tests, and apart from them each spec taken out, one
  run each. A red integration run opens an issue on `kp-toy` ("The nightly run is red") and the TeamLead gets `nightly-red`,
  class C — you see it in `kp inbox` as a copy; it holds nothing. A spec taken out writes its result as a comment on its own
  issue, and holds nothing either.
- **A red master.** After a merge, master's whole check red is a hold on the repository: `kp holds` shows it, its release the
  TeamLead's, who is woken in the mode `red-master`. It ends by itself when a later whole check of master is green — the
  merge that mends it runs one. Where nothing is merged and the red was by chance, re-run the check on master on GitHub.

**Your steps — they are yours, and the stage built everything else first.**

1. The engine's root step, on dsk, from the office's checkout, once — then enable it as yourself:

       sudo install -D -o root -g root -m 0755 ~/Dev/keporkak/keporkak/office/engine/kp-engine-root /usr/local/libexec/keporkak/kp-engine-root
       just install
       systemctl --user enable --now kp-engine.service
       systemctl --user status kp-engine.service

   `just install` writes the unit and prints the same root line. The status says `active (running)`; a first line of its
   journal that begins `kp-engine-root:` and names a path is the check refusing it — make that path root's, then start it.
   The engine's limits are the unit's (8 GB, 4096 tasks, four CPUs): every container of it shares them.

2. The ruleset on `kp-toy` that requires `kp/gate` from `kp-merger`. On GitHub: `Collite/kp-toy` → Settings → Rules →
   Rulesets → New branch ruleset: name `kp/gate`, enforcement active, target the default branch, rule "Require status
   checks to pass", add the check `kp/gate` and set its source to the App `kp-merger`. Or, as yourself:

       gh api -X POST repos/Collite/kp-toy/rulesets --input - <<'JSON'
       {"name": "kp/gate", "target": "branch", "enforcement": "active",
        "conditions": {"ref_name": {"include": ["~DEFAULT_BRANCH"], "exclude": []}},
        "rules": [{"type": "required_status_checks", "parameters": {"strict_required_status_checks_policy": false,
          "required_status_checks": [{"context": "kp/gate", "integration_id": 5849229}]}}]}
       JSON

   `5849229` is `kp-merger`'s App id (`pool/offices.yaml`, `github.apps`). Never make this ruleset on `keporkak`.

3. Found by the stage and not in its list: `kp-merger` today holds Actions: read and no Commit statuses. The gate needs
   **Actions: write** (to start the run) and **Commit statuses: write** (to write `kp/gate`) on `kp-toy`: GitHub → Settings →
   Developer settings → GitHub Apps → `kp-merger` → Permissions, then accept the new permissions on the installation.

**The gate is named on no repository yet.** Until your three steps and `kp-toy`'s workflows are made, the rules give the
office's gate to no repository (`repos: []` in the guard of `merge` and in T-121): a merge on `kp-toy` would otherwise wait
for a status nothing can write. Once they are, one rule edit turns it on — `repos: [kp-toy]` in those four places of
`rules/message-kinds.yaml` and `rules/stage-lifecycle.yaml` — through a stage of its own or the gauge of S5.12.

**What is not made yet, and whose it is.** `kp-toy`'s workflows take no tests as input: the gate's run is `gate.yml` with a
`workflow_dispatch` input `tests`, the nightly's `nightly.yml` with the same input; each runs `just spec <tests>` (the office's
run with containers runs that recipe too). That is a pull request on `kp-toy`, made by the later stage that turns the gate on. The nightly's
time is a line of dsk's `schedule` in `pool/offices.yaml`, `nightly: "02:00"`; until it is there the nightly never runs.

**What you will notice.** On `kp-toy` a pull request shows a status `kp/gate` beside GitHub's own checks, written by
`kp-merger`. `kp holds` may show a hold on `kp-toy` or `keporkak` after a red master, the TeamLead's. A red nightly is a copy in
your inbox and an issue on `kp-toy`. Nothing of this holds a stage of `keporkak`.

**What not to do.** Do not give the office's gate to `keporkak`, do not point the engine's unit at your own `docker.service` or
its socket, and do not make the wrapper yours (`chown`): the engine would refuse to start, and rightly.

## 30. A merge done by your hand (S6.6, Amendment 135)

**What changed (S6.6, D-494, D-495).** S5.8 passed, its merge conflicted with master, and its coder's `master-taken` was refused:
`take-master`'s judgement observed no head, so the office could not count the branch's new commits. You merged its pull request
#365 by hand (`57f1c7e`), and the stage stood in `taking_master`, where no arrow led to `merged`: its exit was refused. Now
`take-master` observes the head (T-116), and a merge by your hand is recorded by your word — the one line:

    sudo kp rule <a message id of the stage> merged commit=<the merge's commit>

For a stage in `passed` or `taking_master` the office reads the pull request: observed merged, the stage moves to `merged`
(T-126, T-127), the commit on the log in your word, and its exit then goes as any other — it frees the stage's seats. Open, or
closed and not merged: refused, with what was observed. No seat can send it. A TeamLead's `stage-exit` refused in those states
prints this line. Take a message of the stage that is no ticket you already answered — its `take-master`, or the `merge` that
failed; a ticket answered once refuses a second answer.

**For S5.8, once this stage is installed:**

    sudo kp rule m-dsk-036686 merged commit=57f1c7e3ee6c9f3b0f5b2667fcb45bf32432f2eb

`m-dsk-036686` is S5.8's `take-master`. Then its TeamLead sends `stage-exit` as for any merged stage.

**What you will notice.** The ruling is delivered with the transition T-127, and `kp status` shows S5.8 `merged`, then
`exited`. Its exit's build of the office finds no `git.merge` of the stage that ended `ok` — the merge was yours, not the
office's — and says so; you install by hand, as the list of S6.6 says.

## 31. The phase (S5.9, Amendment 136)

**What changed (S5.9, D-353 to D-356, D-364, D-383, D-387, D-427, D-428).** You approved every stage, and the Planner wrote
every list. Now a phase can be handed over to the office as one file, `phase-p<n>.md` in the effort's folder: its goal, its
`done` sentences, its first stages, its budget in stages, tokens and days and a reserve. Inside that budget the Principal
writes and changes the lists itself, by `re-plan`, and the office writes the phase's overview and chart in the plan. You
still approve each stage (S5.12 changes it). A phase never handed over keeps today's rules — P5 itself ends as it began.
Your four lines:

    kp handover <file> --dry
    sudo kp handover <file>
    sudo kp replan <file> [--completed] --reason <text…>
    sudo kp reverse <copy>

**What you will notice.** `kp status` has a line `phases:` and `kp plan` a phase's line with what is left of its budgets;
`kp budgets` shows each. At a budget's last quarter the Principal is woken and owes you a re-plan; at its end the phase
stops — a hold of yours, in `kp holds` — until you top it up (`sudo kp budget phase_tokens +<n> <phase>`) or sign a
re-plan. A re-plan that changes a `done` sentence reaches your inbox with both wordings; `sudo kp reverse <it>` puts them
back until the company's midnight. A gauge moved without `--now` now waits for the next hand-over instead of being
refused. What each is: `docs/wow/97-the-phase.md` (PH-1 to PH-5).

**What not to do.** Do not send this for a stage the office can still merge: a passed stage whose master moved takes master
in (§27). Do not name a commit other than the merge's: the office reads that the pull request is merged, not which commit
merged it.

## 31. A refusal says what to mend (S6.7, Amendment 138)

**What changed (S6.7, D-496).**
- A fact the office cannot read — a remark in a cell of the plan — is refused with its file, line and words, in the refusal,
  `kp show` and once in `kp status`; such a refusal pauses nobody, and `just list-check` finds the same fault before it is pushed.
- An alarm you answered `wait` stays quiet until something happens to the stage and it goes quiet again, or twelve hours pass;
  a ticket's `kp` lines are the office's own commands, and a merge by hand is refused with the office's way.
- On `keporkak` each head that goes to review runs GitHub's `check-full.yml`; the merge waits for it green, and `kp status` says
  so. Red, it runs again once; red twice, back to its coder; the second time in a stage, the Principal is asked.
- Cancelled or not started twice, you get a ticket (TL-7) whose one line passes over it: `sudo kp rule <the ticket> pass-over`.
