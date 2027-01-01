# 80 — Seats and offices

> What is ruled so far (D-17…D-19, D-27, the spikes `05`, `06`, `06b`). Open items are listed at the end and are **not
> rules yet**.

- **SE-1 The seat is the identity** (`coder-1`); the process is replaceable. Messages address seats. `D-20`
- **SE-2 One driver.** V1 runs Claude Code through the pinned Claude ACP adapter behind a vendor-neutral driver
  interface. A handshake contract test runs on every upgrade. Codex and OpenCode adapters and their configuration
  paths are deferred until a second vendor is planned. `D-18, D-44`
- **SE-3 A seat never inherits the vendor's global configuration.** Each seat has its own config home
  (`CLAUDE_CONFIG_DIR` in v1), Claude mode `default`, and the assigned model/effort. Persona tools, denies, skills and
  hooks are compiled per session; MCP servers are injected. Unmatched permissions allow inside the working directory
  and deny outside, always as a one-time answer. Other vendors’ homes and permission joins are deferred. `D-18, D-19, D-44`
- **SE-4 Seats reach Keporkak only through the injected messaging MCP.** No other bus, no vendor cross-session
  messaging (denied in every seat). `D-17, KP I-3`
- **SE-5 Credentials.** Long-lived vendor tokens live in the seat's config home, never in a shell profile. Seats hold
  no credential that can move master; merge, tag, roll and issue-filing run through the daemon. `D-19, D-27 n`
- **SE-6 The daemon reports, the Pool Manager decides.** The driver reports a closed protocol or a dead process at
  once; the Pool Manager's robot half (`robots/pool.yaml`) turns the fact into `seat-gone` and a re-seat; a long silent
  command with an open tool call is *busy*. Re-seat replays the list, STATUS and the unread inbox; at most three
  seat-gone events per stage. A death past them pauses the stage and leaves the seat gone, and the Pool Manager asks
  Bora with a `ruling-request` (default `reseat`): his `reseat` grants one more re-seat and the stage goes on, his
  `recut` ends the stage; each later death asks him again. A death that the daemon's own stop or restart caused is
  re-seated and does not count against the stage's three. Pause, resume, compact, kill and retire are rows of the
  matrix. `D-20, D-27 k, D-118, D-141`
- **SE-7 Watching.** A seat's tmux pane tails the daemon's transcript of that seat; the Pool Manager owns the windows. `D-18`
- **SE-8 Ranks.** `pool/roster.yaml` explicitly orders (model, effort) pairs, model before effort, and maps skill level
  × thinking size to a pair. V1 uses Claude only; a reviewer is a different seat in a fresh session, ranks at or above
  the coder’s pair, and meets the model review floor. The roster holds the actual CLI model names. `KP C3.3, D-44, D-45`
- **SE-9 An office** has git, the Claude CLI, the daemon and roots for worktrees, scratch, seat homes and secrets.
  V1’s one office is dsk — Panda until 2026-11-24: Linux, terminal only, reached by Bora over ssh. The Mac runs no
  daemon or seat; its watcher carries class-B notices and an ssh port forward exposes the board. The live target
  remains bp-dsk. Each office keeps its roster; the project repo is the channel between offices. `D-27 m, D-46, D-112`
- **SE-10 Conformance before a seat.** A new vendor or version runs the sandbox probes (`06b`) and the handshake test
  before it gets a seat. V1 is the Claude-only office, with Bora present for the tail. The office check verifies
  root-peer command authentication; the OS-user split remains v1.1 work. `D-19, D-43, D-44, D-46`

- **SE-11 One QA seat per office,** with the live target's context, the stored credentials and a browser profile of its
  own. The office sets the vendor and the computer-use class (`A | B | C | off`; Bora's Mac: **B**). QA runs one job at
  a time and cleans up after each. `D-30, D-31`

- **SE-24 Tests with containers run on the office's second engine, never a seat's** (S5.11, architecture.md §10.8). A seat
  holds no container engine and sees no engine's socket. QA asks the office (`container-run`); the daemon runs the named tests
  outside every seat's fence, behind one of its own, handed the engine's socket by path and nothing of the office's secrets,
  and answers with a record and the report. The engine is a second rootless Docker of the office's user, never its own
  `docker.service`, whose root a root-owned wrapper builds anew: system folders and the engine's own folder only. It does not
  start when anything it binds belongs to the office's user or is writable by it. A container gets a test's files by copy; a
  bind of the worktree gives it an empty folder. `D-436, D-437, D-451`
- **SE-25 The office's gate on a code repository** (S5.11, D-443). Where the rules give a repository the office's gate
  (none yet; `kp-toy` once the Admin's steps are made — a plain rule value until its gauge), the coder's hand-off asks QA for the component run
  (`component-request`) and the office dispatches the gate's run with the stage's gate tests; when the run ends,
  `kp-merger` writes the commit status `kp/gate` on the commit it ran on, and the repository's ruleset requires that status
  from that App. `merge` then asks three things: `kp/gate` green on the head, QA's component run passed on it, and the
  coder's word that every unit test and lint ran. **Never on the repository that builds the office**: there the required
  check stays GitHub's own, on its own trigger, so the office can be mended without the office. `D-443, D-450, D-453`
- **SE-26 The nightly run and a red master** (S5.11, D-384; architecture.md §10.2, §10.13). On the office's clock the
  office runs a code repository's integration tests and, apart from them, one run for each spec the repository takes out
  (a mark that names its issue); each such result is written to its issue, and blocks nothing. A red nightly opens an issue
  and tells the TeamLead (class C): it holds nothing. A red master after a merge is a hold on the repository whose release
  is the TeamLead's; a later green check of master releases it. `D-384, D-410`

- **SE-21 Working seats start fresh.** Coders, Reviewers, QA jobs, Retro, Deputy and Reaper get a new session for
  every stage or job — the seat name stays; what they need is in `reads_at_start`. The Principal, the TeamLead and the
  Pool Manager's seat live as long as their effort and are compacted. `D-39`
- **SE-22 The daemon owns worktrees.** It creates a stage's worktree at assignment (one per stage and repository,
  under the office's root) and removes it, with its scratch, at exit or close. A Reviewer gets a throwaway worktree of
  the PR head. Nobody creates a worktree by hand. `D-39`
- **SE-23 A stage never spans offices.** Its coder, reviewer and QA are the office's own. Only managers' traffic
  crosses offices, and it travels through the project repo. Version 1 is one office. `D-39`

## Tools
- **SE-12 Least tools per seat.** A seat gets the tools its modes need and no others; each is listed in its persona. `D-36`
- **SE-13 The daemon injects a seat's tools** at session start from the persona — never from a vendor's global config. `D-36, D-18`
- **SE-14 `just` first.** Where a repo has a `just` recipe for a job, a seat calls the recipe, not the commands under
  it. A job seats repeat gets a recipe. `D-36 a`
- **SE-15 A command line before an MCP server** where one exists and the seat has a shell (`gh`, `kubectl`, `git`). An
  MCP server where a sandbox blocks the network, where results must be structured, or where the tool is ours. `D-36`
- **SE-16 A tool that changes the world belongs to exactly one role** — or is a requested operation of the daemon. `D-36`
- **SE-17 Do not poll.** `gh run watch`, `gh pr checks --watch`; never a loop of status calls. `D-36`
- **SE-18 A skill is a seat's procedure;** a skill no mode names is not installed. `D-36`
- **SE-19 Browser work is scripted** (Playwright, QA's own profile) and needs no approval; **computer use** is the
  fallback and has a class per office. The office is terminal only: computer use is `off` and QA uses headless Playwright.
  The class-B Mac policy belongs to a later Mac office. `D-36 c, D-46`
- **SE-20 Credentials are injected, never handled.** A seat obtains no token by itself: no copied headers, no
  clipboard, no "sign in for me". It names an identity; `kp-cred` puts a short-lived token into the command's
  environment. `D-36 d` (the mechanism: KP `16`)

- **SE-24 Root peers distinguish Bora from a seat.** State-changing commands use `sudo kp`. The office check must
  verify no `NOPASSWD` for Bora, no cached sudo ticket for `kp`, a root-owned `kp`, and `kp`/`sudo` on every seat’s
  deny list. The root helper only sends; the office-user daemon writes the log. Unsigned reads never change presence.
  Office bootstrap files are S0.3’s; a coder never installs them or runs sudo. `D-43`
- **SE-25 The office files and thresholds have owners.** `pool/` holds roster, office and budget configuration;
  `robots/pool.yaml` holds the ratified watchdog, open-call watch and compaction thresholds. A running seat is never
  stopped for a slot cap. The Pool Manager retires an idle seat; a seat that holds a slot and will not work — ready and
  never assigned, provisioned with a failed start, gone in a recut stage — only when its stage is neither active nor
  paused, so that no re-seat is in flight. The office user’s readable App key files are an accepted v1 risk; user
  separation is v1.1 work. `D-46, D-47, D-50, D-118`

## Implementation boundaries
S0.3 supplied the office's configuration — Panda's, then — and bootstrap templates. The roster uses actual CLI model strings. S2.2
packages Claude seat homes and defines the stop-gate requirements against a real hook; S0.1 declares its empty block
and cap only. The engine evaluates rules data while the daemon supplies observations and operations. `D-41, D-49, D-50`
