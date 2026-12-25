---
form: 1
kind: resource
id: project-repo
granted_by: project-owner
border: read-write
---
## What it is
The project repo: the repository that holds an effort's artefacts, each in its effort's folder. Its history
carries the marks, as trailers of its commits.

## How a worker reaches it
As the git work tree of the folder the worker works in. A craft names it by its id; before a job starts it is
checked as granted to the job's effort, and a job with a resource not granted does not start, and says which.
