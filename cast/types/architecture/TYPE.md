---
form: 1
kind: type
id: architecture
crafts: [technical-architecture]
requires: [design]
instance:
  many: false
  since: 2026-12-21
check:
  front_matter: [type, effort, state, made_from, date]
  headings: ["## Components", "## Module dependencies", "## Deployment", "## Tech stack", "## Build/test/deploy flow", "## Diagrams"]
---
## What it is
`architecture.md`: components, module dependencies, deployment, tech stack, build/test/deploy flow, diagrams.

## A reader checks
- Are the components there?
- Are the module dependencies there?
- Is the deployment there?
- Is the tech stack there?
- Is the build/test/deploy flow there?
- Are there diagrams?
