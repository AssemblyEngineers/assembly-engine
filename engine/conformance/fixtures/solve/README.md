# Standalone solve cases

Each row of `cases.txt` is a case name, independent facts and its expected terminal result and
effects. Facts are comma-separated, and `none` is an empty set. Effects name observable files,
worker calls and cleanup, rather than implementation classes. The checker models selection before
the job, then the outcome and cleanup. The JSON lines are exact examples of command events.
`usage.txt` fixes argument parsing and precedence, and `help.txt` fixes the command help bytes.
The ordered stops in `stopped.json` and `stopped-human.txt` fix the report and its text rendering.

| Other fixture | Requirements |
|---|---|
| `usage.txt`, `help.txt` | R-SOLVE-1, R-SOLVE-2, R-SOLVE-3, R-SOLVE-4 |
| `models.txt` | R-SOLVE-2, R-SOLVE-6, R-SOLVE-8, R-SOLVE-19 |
| `context.txt`, `payload.hex`, `envelope.hex` | R-SOLVE-8, R-SOLVE-19, R-SOLVE-18 |
| `started.json`, `progress.json` | R-SOLVE-15, R-SOLVE-17 |
| `proposed.json`, `done.json` | R-SOLVE-19, R-SOLVE-15, R-SOLVE-16, R-SOLVE-17 |
| `refused.json` | R-SOLVE-7, R-SOLVE-15, R-SOLVE-16 |
| `stopped.json`, `stopped-human.txt` | R-SOLVE-12, R-SOLVE-15, R-SOLVE-16, R-SOLVE-17 |
| `failed.json` | R-SOLVE-12, R-SOLVE-15, R-SOLVE-16 |
| `stopped-files.json`, `failed-files.json` | R-SOLVE-12, R-SOLVE-15, R-SOLVE-16 |
| `cancelled.json`, `timeout.json` | R-SOLVE-13, R-SOLVE-14, R-SOLVE-15, R-SOLVE-16 |

| Case | Requirements |
|---|---|
| `done` | R-SOLVE-1, R-SOLVE-2, R-SOLVE-8, R-SOLVE-9, R-SOLVE-10, R-SOLVE-19, R-SOLVE-14, R-SOLVE-15, R-SOLVE-16, R-SOLVE-17, R-SOLVE-18 |
| `collision` | R-SOLVE-19 |
| `no-snapshot` | R-SOLVE-2, R-SOLVE-8 |
| `snapshot-unique` | R-SOLVE-2, R-SOLVE-8 |
| `snapshot-missing` | R-SOLVE-2, R-SOLVE-6 |
| `snapshot-ambiguous` | R-SOLVE-2, R-SOLVE-6 |
| `pinned` | R-SOLVE-8 |
| `usage` | R-SOLVE-3, R-SOLVE-4, R-SOLVE-5 |
| `compile` | R-SOLVE-6 |
| `capture` | R-SOLVE-7, R-SOLVE-8 |
| `solver` | R-SOLVE-7 |
| `target` | R-SOLVE-7 |
| `kind` | R-SOLVE-7 |
| `library` | R-SOLVE-7 |
| `precedence` | R-SOLVE-7 |
| `compile-capture` | R-SOLVE-6, R-SOLVE-7 |
| `capture-solver` | R-SOLVE-7 |
| `solver-target` | R-SOLVE-7 |
| `target-kind` | R-SOLVE-7 |
| `kind-library` | R-SOLVE-7 |
| `stopped` | R-SOLVE-12, R-SOLVE-15, R-SOLVE-16 |
| `failed` | R-SOLVE-12, R-SOLVE-15, R-SOLVE-16 |
| `cancelled` | R-SOLVE-13, R-SOLVE-14, R-SOLVE-16 |
| `timeout` | R-SOLVE-13, R-SOLVE-14, R-SOLVE-16 |
| `io` | R-SOLVE-14, R-SOLVE-16 |
