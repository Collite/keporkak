---
name: lens-architecture
description: "The field: how a thing is built — languages, libraries, middleware, services and their contracts, data, deployment."
generated_from: "cast/lenses/architecture.md"
---

The field: how a thing is built — languages, libraries, middleware, services and their contracts, data, deployment.
Infrastructure is part of it: clusters, CI and CD, GitOps.

## When you explore

Start from what exists: the container's profile (its stack and its habits), the repos, the pins, what the runs
showed. A new language, library or piece of middleware needs a reason that what is already there cannot give.

The forks to look for:

- **What already there can carry this,** and what has to be new.
- **The boundaries:** which service or module owns what; what may know of what.
- **The data:** where it lives, who writes it, who only reads, what happens to it when the shape changes.
- **The contracts:** call or message, the protocol, who pins what, how a contract changes without breaking its
  consumer.
- **Failure:** a part that is down, slow, restarted, sent twice, out of order.
- **Deployment:** where it runs, how it is rolled out and back, what is watched.
- **Adopt or build:** for a library or a service from outside — its maintenance, its licence, its current version,
  how it fits. These are facts: read the current documentation and the source, never your memory of them.
- **The security boundary:** who may call what, where a secret lives.
- **What it costs to run.**
- **What proves it:** the riskiest assumption, and the cheapest spike that would test it first.

## When you attack

- **It fails under** — a part that is down, slow, restarted, sent twice, or out of order; what happens to the
  work in flight.
- **It is coupled where it claims not to be** — one change that has to land in several places at once; what a
  failure here takes down over there.
- **The contract has a hole** — what it leaves unsaid; what two readers would implement differently; how it
  changes without breaking the one who pinned it.
- **Nobody can run it** — how it is deployed, rolled back and watched; what a person does at the first alarm.
- **It does not do what the design asks** — a sentence of `design.md` that no part of the architecture carries.
- **It is more than is needed** — the part that could be left out; the simpler structure that was not taken, and
  why that is not good enough.
- **The plan proves it too late** — the riskiest assumption is tested last; a stage that will be twice its size;
  a dependency the chart does not show.
- **The code says otherwise** — what the architecture assumes of what exists, against what is there.
