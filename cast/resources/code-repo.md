---
form: 1
kind: resource
id: code-repo
granted_by: project-owner
border: read-write
---
## What it is
The code repo: the repository that holds the cast and the program that reads it, beside the code an effort
builds. A path into it is written `Collite/keporkak:<path>`.

## How a worker reaches it
As a checkout of it. A craft names it by its id; before a job starts it is checked as granted to the job's
effort, and a job with a resource not granted does not start, and says which.
