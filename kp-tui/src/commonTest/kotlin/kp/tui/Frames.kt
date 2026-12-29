package kp.tui

/*
 * The frames the specs are fed, as an office writes them: one a line. Their lines are those of the drawings of the detailed
 * design (project kb/design/detailed-design.md §7.2, §8), with the drawings' made-up names and numbers.
 */

private const val SEVEN = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "holds", "stages", "seats", "messages", "budgets", "plan"], "first": ["inbox", "holds", "stages"], "goes": {"inbox": "first", "stages": "first"}}}"""

/** §7.2, the first screen: seven kinds, three bands. The same lines are `kp-tui/fixtures/first-screen.frames`. */
val FIRST_SCREEN: List<String> = """
$SEVEN
{"head": {"seq": 48211, "at": "2026-12-25T13:02:07Z", "line": "office dsk · rules 278b46af6c93 · log at seq 48211", "presence": "Bora: present", "counts": "1 ticket · 1 told · 1 hold · 1 stage · 2 seats", "sitting": {"gives": true, "accepted": ["fence.written-and-run"]}}}
{"view": {"name": "inbox", "seq": 48211, "title": "inbox · 2", "empty": "nothing waits for Bora", "rows": [{"key": "#4127", "line": "#4127 · B · ruling-request · KP/P5/S5.9 · from principal", "enter": ["view", "item", "#4127"], "prints": ["show", "4127"], "hands": [{"key": "R", "name": "rule", "words": ["rule", "4127"], "first": 1, "tail": ["seat=reviewer-5"], "text": true, "default": "cleared", "reaches": "principal", "signed": "signed by Bora"}]}, {"key": "m-0512", "line": "m-0512 · status-report · KP/P5/S5.9 · from teamlead-1", "enter": ["view", "item", "m-0512"], "prints": ["show", "m-0512"], "hands": [{"key": "R", "name": "rule", "words": ["rule", "m-0512"], "first": 1, "tail": [], "text": true, "reaches": "teamlead-1", "signed": "signed by Bora"}, {"key": "S", "name": "seen", "words": ["seen", "m-0512"], "first": 0, "tail": [], "text": false, "note": "sends no message", "signed": "signed by Bora"}]}]}}
{"view": {"name": "holds", "seq": 48211, "title": "holds · 1", "empty": "no hold is open", "rows": [{"key": "h-77", "line": "reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04", "enter": ["view", "hold", "h-77"], "prints": ["status", "reviewer-5"]}, {"line": "solved in the last day"}, {"key": "h-71", "line": "coder-9 waits ← grant asked of principal · solved by principal", "enter": ["view", "hold", "h-71"]}]}}
{"view": {"name": "stages", "seq": 48211, "title": "stages · 1", "empty": "no stage is in flight", "rows": [{"key": "KP/P5/S5.9", "line": "KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100", "enter": ["run", "status", "KP/P5/S5.9"], "prints": ["status", "KP/P5/S5.9"]}]}}
{"view": {"name": "seats", "seq": 48211, "title": "seats · 2", "empty": "no seat is in use", "rows": [{"key": "coder-9", "line": "coder-9 · idle · KP/P5/S5.9 · opus · high · 3.10 USD", "enter": ["transcript", "coder-9"], "prints": ["status", "coder-9"], "transcript": "coder-9"}, {"key": "reviewer-5", "line": "reviewer-5 · ready · KP/P5/S5.9 · opus · high · 2.74 USD", "enter": ["transcript", "reviewer-5"], "prints": ["status", "reviewer-5"], "transcript": "reviewer-5"}]}}
{"view": {"name": "messages", "seq": 48211, "title": "messages · 48211", "empty": "the log holds no message", "shown": [2, 48211], "rows": [{"key": "m-0512", "line": "m-0512 · status-report · KP/P5/S5.9 · teamlead-1 → bora · 13:58", "enter": ["view", "message", "m-0512"], "prints": ["show", "m-0512"]}, {"key": "m-0511", "line": "m-0511 · ruling-request · KP/P5/S5.9 · principal → bora · 13:57", "enter": ["view", "message", "m-0511"], "prints": ["show", "m-0511"]}]}}
{"view": {"name": "budgets", "seq": 48211, "title": "budgets · 1", "empty": "no budget is set", "rows": [{"line": "refusals · reviewer-5 · 3 given · 3 spent · light on · teamlead tops it up"}]}}
{"view": {"name": "plan", "seq": 48211, "title": "plan · 2 stages", "empty": "no effort has a plan", "rows": [{"line": "KP/P5 · 1 of 2 exited"}, {"key": "KP/P5/S5.8", "line": "   KP/P5/S5.8 · exited · after S5.7", "enter": ["run", "status", "KP/P5/S5.8"], "prints": ["status", "KP/P5/S5.8"]}, {"key": "KP/P5/S5.9", "line": "   KP/P5/S5.9 · re_review · after S5.8", "enter": ["run", "status", "KP/P5/S5.9"], "prints": ["status", "KP/P5/S5.9"]}]}}
""".trim().lines()

/** §8, two offices: what dsk feeds, and what the Mac does. */
val DSK_OF_TWO: List<String> = """
$SEVEN
{"head": {"seq": 48211, "at": "2026-12-25T13:02:07Z", "line": "office dsk · rules 278b46af6c93 · log at seq 48211", "presence": "Bora: present", "counts": "1 ticket · 0 told · 1 hold · 1 stage · 5 seats", "sitting": {"gives": true}}}
{"view": {"name": "inbox", "seq": 48211, "title": "inbox · 1", "empty": "nothing waits for Bora", "rows": [{"key": "#4127", "line": "#4127 · B · ruling-request · KP/P5/S5.9 · from principal", "enter": ["view", "item", "#4127"], "prints": ["show", "4127"], "hands": [{"key": "R", "name": "rule", "words": ["rule", "4127"], "first": 1, "tail": ["seat=reviewer-5"], "text": true, "default": "cleared", "reaches": "principal", "signed": "signed by Bora"}]}]}}
{"view": {"name": "holds", "seq": 48211, "title": "holds · 1", "empty": "no hold is open", "rows": [{"key": "h-77", "line": "reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04", "enter": ["view", "hold", "h-77"]}]}}
{"view": {"name": "stages", "seq": 48211, "title": "stages · 1", "empty": "no stage is in flight", "rows": [{"key": "KP/P5/S5.9", "line": "KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100", "enter": ["run", "status", "KP/P5/S5.9"], "prints": ["status", "KP/P5/S5.9"]}]}}
""".trim().lines()

val MAC_OF_TWO: List<String> = """
{"hello": {"feed": 1, "office": "mac", "beat": "5s", "kinds": ["inbox", "holds", "stages", "seats", "messages", "budgets", "plan"], "first": ["inbox", "holds", "stages"], "goes": {"inbox": "first", "stages": "first"}}}
{"head": {"seq": 9120, "at": "2026-12-25T13:02:05Z", "line": "office mac · rules 278b46af6c93 · log at seq 9120", "presence": "Bora: absent", "counts": "0 tickets · 1 told · 0 holds · 1 stage · 4 seats", "sitting": {"gives": false, "reason": "fence.hides: the office has no fence"}}}
{"view": {"name": "inbox", "seq": 9120, "title": "inbox · 1", "empty": "nothing waits for Bora", "rows": [{"key": "m-0031", "line": "m-0031 · status-report · TOY/P1/S1.2 · from teamlead-1", "enter": ["view", "item", "m-0031"], "prints": ["show", "m-0031"]}]}}
{"view": {"name": "holds", "seq": 9120, "title": "holds · 0", "empty": "no hold is open", "rows": []}}
{"view": {"name": "stages", "seq": 9120, "title": "stages · 1", "empty": "no stage is in flight", "rows": [{"key": "TOY/P1/S1.2", "line": "TOY/P1/S1.2 · building · 0:31 · coder-2 busy · 1.12 USD", "enter": ["run", "status", "TOY/P1/S1.2"], "prints": ["status", "TOY/P1/S1.2"]}]}}
""".trim().lines()

/** What dsk feeds since KP's S5.16: five kinds and two bands, no sitting, no hands (PF-9). Its lines' form is the office's. */
val AS_DSK_FEEDS: List<String> = """
{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "stages", "seats", "messages", "plan"], "first": ["inbox", "stages"], "goes": {"inbox": "first", "stages": "first"}}}
{"head": {"seq": 51007, "at": "2026-12-28T19:41:30Z", "line": "office dsk · rules 278b46af6c93 · log at seq 51007", "presence": "Bora: present", "counts": "1 ticket · 0 told · 1 stage · 1 seat", "sitting": {"gives": false, "reason": "this office gives no sitting yet"}}}
{"view": {"name": "inbox", "seq": 51007, "title": "inbox · 1", "empty": "nothing waits for Bora", "rows": [{"key": "#51002", "line": "12-28 20:40 · #51002 · B · stage-exit · KT/P3/S3.2 · from teamlead-2", "enter": ["view", "item", "#51002"], "prints": ["show", "51002"]}]}}
{"view": {"name": "stages", "seq": 51007, "title": "stages · 1", "empty": "no stage is live", "rows": [{"key": "KT/P3/S3.2", "line": "stage KT/P3/S3.2: in_review", "enter": ["run", "status", "KT/P3/S3.2"], "prints": ["status", "KT/P3/S3.2"]}]}}
{"view": {"name": "seats", "seq": 51007, "title": "seats · 1", "empty": "no seat is in use", "rows": [{"key": "coder-12", "line": "seat coder-12: idle · KT/P3/S3.2", "enter": ["transcript", "coder-12"], "prints": ["status", "coder-12"], "transcript": "coder-12"}]}}
{"view": {"name": "messages", "seq": 51007, "title": "messages · 0", "empty": "the log holds no message", "rows": []}}
{"view": {"name": "plan", "seq": 51007, "title": "plan · 0 stages", "empty": "the office reads no plan", "rows": []}}
""".trim().lines()
