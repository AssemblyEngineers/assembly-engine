# Commands in one process

R-BATCH-1. Run `ae batch` with a pipe for each of standard input and output.
Write one JSON object per line in UTF-8. A request has exactly three members.
The ID is a nonempty string. Give every request a distinct ID for the life
of the session. The site is an absolute directory path. The argument array
contains strings as they would follow `ae`, including `--json` when wanted.
No string in the request may contain NUL. The order of members and whitespace
within a line are free. A line ends with LF. CR before LF is allowed.

R-BATCH-2. Run `solve` including `--stale`, `plan` without `--time-limit` and
`check`. Commands run one at a time in input order. Each command sees the
named site as on a fresh invocation. Read the site's current files, component
versions and settings every time. Resolve a site alias once for each request.
The same physical site supplies the inputs and receives the writes, even if
the alias changes during the command. For each request write one JSON line with the
same ID, the integer exit status, and the complete standard output and error
as strings. The streams include their final line feeds. Use the normal command
line parser, so an ordinary usage error gives a status and both streams too.
The launcher applies the plan heap setting to the process. A worker keeps the
standalone limit and the isolation, recovery and lifetime of R-SOLVE-39 and
R-SOLVE-40. A worker may serve several requests in sequence.

R-BATCH-3. A malformed line gives only `{"error":"invalid request"}`. Reject
invalid UTF-8, malformed JSON, duplicate or extra members, missing members,
wrong types, an empty ID, a relative or invalid path and NUL in an argument.
Do not guess the ID. With a valid request for an unsupported command, including
a timed plan, return the ID and `"error":"unsupported command"` without running
it. Continue on the next line. The cases in [requests.jsonl](requests.jsonl)
use a fixed path to illustrate the shapes. Only the last line is a supported
command. It has a usage error, so it returns status 2 and the same diagnostic
as `ae --json check`.

R-BATCH-4. A line with the single member `cancel` and a valid ID string asks
to cancel the active solve with that ID. It has no reply of its own. The
interrupted solve gives its ordinary result, including a timeout if it
ignores cancellation. A late or unmatched cancellation has no effect.

R-BATCH-5. Keep both pipes open until all wanted replies arrive. End of input
or loss of the output reader ends the session, including while idle, in a
solve, waiting on a site lock or waiting for a reader. Discard outstanding
requests and reap the worker.

## Cases

Use [the worker sequences](../solve-workers/cases.txt) for the same components,
solver modes and sites. Run `one`, `two`, `batch`, `failed`, `one`, `two`,
`timeout`, `one`, `two` in one session. Compare every status, output stream
and file to fresh commands on the same paths. For the timeout, cancel while
the solver is running. Check that a fresh worker serves the next request.
Also change the site between commands and check that the next result reflects
the edit. Close each pipe independently while the worker is idle and while a
solve waits for cancellation. Check that both processes end.

After a successful solve, let a second process hold the snapshot plan lock.
Close each pipe independently while planning waits. Both processes of the batch
must end before the lock is released. For publication, hold the first site's
publication lock and redirect its alias to a second site after compilation.
Release the lock. The first site receives both the plan and protections. The
next request through the same alias publishes at the second site.
