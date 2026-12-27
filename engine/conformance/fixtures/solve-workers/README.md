# Reusing a standalone worker

The command owns a child Java process. It can ask that process for the list of
solvers and then run each selected job in order. Each job still has one registration,
one solve and one result. The worker's process identity never enters a result.

R-SOLVE-38. A stale run with jobs starts one worker for the listing and all its
elements. The worker serves at most one job at a time. A new request supplies the
absolute site, checkpoint, component, solver, element and any earlier proposals.
Within one stale command a job can supply the [checked capture reference](stale-capture.md)
instead of repeating the checkpoint.
Use the site's own paths, including for the ledger, store, logs and staged files.
Every job loads the captured parts afresh, including their classes and static fields.
Only the earlier proposals that the request supplies carry forward. A run with no
pending elements starts no worker. A standalone solve can still run in a worker
of its own.

R-SOLVE-39. A host can keep a successful worker for another request, even for
a different site. The next request supplies a new capture and site. Every solve
has the same heap limit as a fresh worker. Compare status, standard output,
standard error and the names and bytes of every file to fresh processes on the
same site paths. The listing, progress, results, review and proposal bytes keep
their existing formats. No worker is shared across simultaneous requests.

Authoring parts run as trusted Java code. The isolation here covers each
registration, its class loaders and its captured inputs. A solver takes its
site data from the problem and supplies writes through its proposal. Relative
file access, other mutable process-wide settings and background work that outlives
the solver can depend on state outside that capture. Finish tasks before the
callback returns and use the supplied APIs for site access.

R-SOLVE-40. Cancel only the active job. Reap the worker before releasing ownership
on cancellation or a failed request. A cancelled worker and one that outlives
the cancellation deadline each give the result of R-SOLVE-13 and R-SOLVE-14.
An error that the solver reports as a failure retains its failed result. A worker
that dies without a result gives the existing engine fault and leaves no proposal.
After any of these, the next request starts a new process. A failed batch starts
no later job and retains only the artifacts allowed by R-SOLVE-31 and R-SOLVE-32.

## Cases

Each row of [cases.txt](cases.txt) describes one sequence. Run each sequence on
fresh temporary sites with the same one-chunk snapshot and registry as
[the pending cases](../pending-solve/README.md). A site uses `fixture.reuse`, which
registers a kind `item` with solved member `answer` and solver `check`. Two
versions register the same names. In version `one` the solver writes byte 1, in
version `two` byte 2. It increments a static counter, reports the count as
progress and writes the count as its second byte. The lowerer waits for the
answer. Each job starts at count 1. The site has `item a {}` unless stated below.

Registration and the solver each set a distinct property in the disposable
child. A later registration must see no earlier value. The solver reports
`Previous null` and its log holds `joined 1` from a joined asynchronous task
and `direct 1` from the call, in that order. Check both lines in every job.
`encoder` leaves a high surrogate in the output encoder, and `closed` closes
a writer around standard error. Each subsequent job must still give the same
log bytes as a fresh worker. Compare the original job's log too.

The `defaults` job changes the default locale, both display and format locales
and the time zone. The next job, `observed`, logs each of those settings. They
must agree with a fresh worker. Version `two` also logs the value of
`user.dir` in registration and solve. Both values name this request's
physical site. The process can still have a different working directory.

Run single and stale commands through an alias. Switch it to a different site
upon the started event, before capture. Both commands use the first physical
site for their inputs, results and ledger. The second site's files stay intact.

The first field names the case. The second gives the requests in order.
`one` and `two` solve `a` at different sites. `batch` solves `a`, `b` and `c`
in a stale run with version `one`. `empty` has no elements. Other names
use version `one` with the indicated solver outcome. `failed` throws an
ordinary exception. `cancelled` waits for the cancellation request and
`timeout` keeps running past the deadline. `heap` exhausts a small, fixed
child heap. `crash` ends the child during a solve. Interrupt or end the child
after the first progress event. `batch-failed` fails at `b`, and `batch-crash`
ends the worker there. Neither reaches `c`.

The third field gives the expected process number of each request, starting
at 1. Zero means no worker. Count starts at the real launcher and check process
identity. The fourth gives the exit statuses. The fifth gives the saved payload
bytes as hexadecimal in solve order, or `-` for no answer. For failures also
check the diagnostic and job directory. Compare the complete events and files
with a fresh worker for every request. Restore the same inputs at the same
paths before the second run so the absolute URIs need no substitution.
After the last request, compare all earlier sites again. A worker can hold a
different working directory from the site it is solving, even on a failed job.
