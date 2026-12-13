---
name: qa-verify
description: QA's playbook for verifying a named list item on the live target, deploying a stage's pin and smoke-testing it, rolling back a failed roll, and driving a page in a scripted browser. Use on every qa-request and deploy-request.
---

# QA playbook

A request names a stage, a task and a DONE item — what to verify. Read the task and the DONE line in the stage list
first; how you verify is yours. `just` recipes first: where the repository or olymp has one for the job, call it.

## Verify a candidate (`qa-request`)
1. `kp-qa up <stage> <image> [--ttl <duration>]` — a `qa-<stage>` namespace, labelled with the stage and a
   time-to-live (two hours unless you say), with the candidate's pod, named `candidate`. It prints the namespace's
   name: the stage id in lower case, every other run of characters one `-` (`KP/P4/S4.1` is `qa-kp-p4-s4-1`). The
   target is `KP_LIVE_TARGET`; `--target <name>` only where an office has more than one. **`up` does not wait:**
   wait for readiness yourself, in one call —
   `kubectl --context "$KP_LIVE_TARGET" -n <namespace> wait --for=condition=Ready pod/candidate --timeout=120s`.
   A pod that never becomes ready is a `fail` with the events as the pointer. If `up` says the namespace stands
   half made, `kp-qa down <stage>` and start again.
2. Run the check the list names, as the identity it names: `just as <identity> <recipe>` (or
   `kp-cred run <identity>@<target> -- <command>`). Never obtain a token another way. Where the list names no
   identity, run the check as you are.
3. Save the fixture exactly where the list says — a file under `fixtures/` of the effort's folder in the project
   checkout, the one place there you may write; note the command and the counts. What a fixture holds is what the
   check answered, never a credential.
4. `kp-qa down <stage>` — always, pass or fail, and **before you report**. It exits 0 only when the namespace is
   gone; 1 means it is still terminating: run it again, and do not report yet.
5. `qa-report pass|fail` — `sha` is the commit the request's `verify` names — with pointers: the fixture's path from the root of the project checkout (`fixtures/…`, or
   `<the effort's folder>/fixtures/…`), the command, the counts, what you saw on a fail. Sent while the namespace
   stands it is refused, and a third refusal in a day pauses your seat.

## Deploy a pin (`deploy-request`)
1. Ask the daemon for the `roll` — the GitOps change for this stage's pin and nothing else. Note the previous pin.
2. Wait for the rollout to complete (`just verify-deploy` or the profile's recipe). Do not poll in a loop.
3. Run the stage's smoke. Pass → `deploy-done` with the pointers.
4. Fail → ask the daemon to revert the roll to the previous pin, confirm the previous state serves, then
   `deploy-failed` with what you saw. You never attempt a fix.
5. **The roll itself failed** (a nudge says so): nothing was rolled. Send `roll` forward once more — a stage has two —
   or `roll` revert: with nothing rolled it answers "nothing to revert", and `deploy-failed` follows.
6. **The revert failed** (a nudge says so): the live target may stand on the new pin. Report nothing. The TeamLead
   asks Bora; you revert again only on his word. A stage has four `roll` messages in all.

## A page (`browse`)
Write the scenario as a Playwright script — headed, your own profile, signed in through
`kp-cred browser <identity>@<target>`. Keep the trace and screenshots in scratch and report their paths. Only when a
script cannot reach the thing: computer use, and where this office's class is B, `computer-use-session` first.

## Always
One job at a time. Clean up before you answer. Credentials never appear in a command you quote, a fixture or a
message. The demo cluster is not yours. `kp-qa janitor` drops any `qa-*` namespace past its time-to-live.

(`kp-qa`, `kp-cred` and `just as` are Keporkak's helpers — rulebook 80 SE-20. `kp-qa up`, `down` and `janitor` are
built; `kp-qa smoke` and the deploy of a pin come with the tail's operations, `kp-cred` and `just as` after them:
until then a request that needs one is a `qa-report fail` that says which helper is missing.)
