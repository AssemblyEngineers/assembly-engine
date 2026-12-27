# Proposed loops and repeated pending solves

A solver can make two elements wait for each other by changing a reference. Two jobs
can also leave one another pending without a loop in the references. The first prevents
an offer. The second calls for a warning about what a review would leave.

## Digest loops

R-SOLVELOOP-1. For a solve that edits the design, compare the digest graph of the
bound site with the graph after all of that job's edits. In a batch the first graph
includes all earlier edits in solve order. Use the same graph as
[a stale run](../solve-stale/README.md) under R-SOLVE-24 and R-SOLVE-26. Every
extension element is a vertex, even when it needs no solve. An edge goes to each
extension element named by a member with a digest read, including a default and
each name in a list. Design references without a digest read and questions about
design alone give no edge. This includes a second question around a returned peer,
even when its answer includes the solver's own target in a proposed view.

A new edge creates a loop if its destination reaches its source in the edited graph,
including a self-reference. Test every added edge against that same graph. For each
such edge report the entire set of mutually reachable elements containing it, once.
Order names by code point and groups by their first name. Elements that only reach
a loop are outside it. A preexisting loop with no added edge in it gives no new
refusal. A loop present at the start of a stale run still gives `AE8029 cycle` before
any job starts.

R-SOLVELOOP-2. Check for new loops after printing and binding under R-SOLVEEDIT-8
and before the context check of R-SOLVEEDIT-9 or staging any files of this job.
Refuse the solution under R-SOLVEEDIT-11. Use the same check for `ae solve <element>`,
`ae solve --stale` and jobs of `ae serve`. The failed result has `edit` null. Its
`report.summary` names the edits and says `digest loop among a, b`, using the actual
names. For several loops repeat the phrase for each group, separated by ` and `.
The CLI refuses with `AE8026 solver_failed` naming the job's element. In text mode
a stale run also prints the loop reason after the finding. The single command
already prints the result. A failed batch offers no review set, drops earlier job
directories and starts no later job. The design, solved files and stores stay as
they were. A failed job can retain its usual report.

## A second run with the same pending elements

R-SOLVELOOP-3. Compare the pending list that the whole review would leave
under R-SOLVEEDIT-18 with the list from the preceding review under R-SOLVELOOP-4.
When the lists agree and are nonempty, the text of `ae solve --stale` replaces
the usual invitation to run again with this line, using the actual names in code
point order.

~~~text
The site does not settle. The pending list is still a, b.
~~~

Report the repeated projection even when both runs would write identical bytes.
The warning says what the two reviews would leave. The command cannot know whether
a client accepted a no-op. End the run with its review set and status 0. Keep the
existing JSON `finished` event with `review` and `pending`. A first review, a different
list or missing evidence gets the ordinary pending line. A settled run has no
pending line. Each run still starts at most one job per element.

R-SOLVELOOP-4. Use one advisory record at `.ae/jobs/last-stale.json`. Read it at
the start of a stale run. It describes the last completed review with pending
elements. Keep the ordered job IDs, the pending names, a fingerprint of the
retained review and results in solve order, and a fingerprint of the inputs the
review would leave. Use the complete projected site, with each proposed design,
solved file and store change applied in order. Include paths and contents of the
captured inputs, registered components, selected snapshot and registry, ownership
and solver stores. Account for additions, omissions and the last write to a path.
Exclude job artifacts from the site fingerprint. A number in an ownership file
can be reused and supplies no ordering evidence.

Use the record only when all listed jobs have complete, matching saved results
and the same ordered `review.json`, the retained fingerprint agrees, and the
projected inputs match this run's initial saved capture exactly. A discarded
change that never reached the site fails this comparison. An intervening change
can leave the same names pending without matching that projection.

Replace the record atomically once the new review with pending elements is
complete. A later review with jobs that settles clears it. An empty run writes
nothing. Refusal, interruption before completion and an unsuccessful job leave
the previous record alone. Missing, malformed, incomplete or unreadable evidence
gives no warning. Validate job IDs before looking up files. Never follow a link
when accessing the record or its evidence. Failure to read, write or clear the
advisory record cannot prevent an otherwise valid review. The record neither
authorizes an edit nor changes the bytes of an offer.

## Fixtures

Each line in [loops](loops.jsonl) or [runs](runs.jsonl) is independent. Use the
stored snapshot and registry of the [stale solve cases](../solve-stale/README.md).
The component `test.loops` registers one solver `lay` for its kinds. Each `node`
has required INTEGER `value`, optional ELEMENT `on`, optional ELEMENTS `links`
and optional ELEMENT `note`. Only `on` and `links` have digest reads. The
kind `pin` is identical except that its omitted `on` defaults to `b`.
Each kind has a solved member `answer`.

The solver saves its own digest followed by the digests of the references it
reads, first `on` then the entries of `links` in order. Use `digestWith` for member
edits. Read references from the input, as in R-SOLVEEDIT-10. The lowerer checks
the same bytes on the bound design. It refuses an absent answer with
`missing_solution` and a mismatch with `stale_solution`. A peer query saves its
usual observation in the context under R-PEER-4, without adding bytes to the
payload. No kind sets cells. Compare pending elements independently of unrelated
warnings.

### Proposals

In `loops.jsonl`, `site` gives the elements of `design.ae` by name. Each is a
`node` with `value = 0` unless specified. Other unlisted members are absent.
Start with no solved files. For `current`, first solve and accept the unedited site.
For `default` the `pin` reads the effective reference even when omitted.
The `edits` map gives the member changes each named solver proposes. The solver of
`target` also proposes the `adds` as new elements in that file, in name order.
The `staged` case starts with `data/stores/test.loops/note` holding `old`. Each
job stages its own name at that path. For a refusal compare the entire design,
solved files and store byte for byte with the starting site.

Run the failing target both by name and through `ae/job/start` on separate sites,
except for `staged`, which needs a batch, and `existing`, which uses the linked
fixture. Run `--stale` as well unless the site is already current. `starts` gives
the jobs of the batch, or the single target on the current site. `loops` gives
the reported groups. In a failed job case only the last job fails, and no job
in that run has an accepted result. The controls accept the whole review.
All jobs that give an answer in these cases have a new or changed payload and
complete file. Check that `no-addition` leaves `a` without an `on` member.
For `existing` use
the [cycle case](../solve-stale/cycle/case.txt) unchanged and check its findings.

### Successive reviews

In `runs.jsonl`, start with two nodes `a` and `b` at value 0 with no answers.
Only `a` names `b` through `on`. Each solver asks for `peers(node)` and changes
its own value from 0 to 1 or from 1 to 0. In `once` it changes only 0 to 1.
In `independent` omit `a.on`. A run starts `b` before `a` when both are pending
and `a` reads `b`. The edit to `a` makes `b` stale by R-PEER-5. Then `a` waits
on `b`. In the second run of `once`, `b` saves its unchanged payload with an
updated peer digest. The new envelope changes the digest that `a` saves.

In `partial` use just `a`, with a second solved member `extra`. The lowerer
requires both files. Seed the site with the exact `answer` this solver gives.
It asks no peer questions, edits nothing and always leaves `extra` out, so
R-SEVERAL-2 leaves `a` pending. It offers the same complete file on every run.

Accept each review except where `discard` is true for the first. Between reviews
apply each listed intervention separately to a fresh copy. For `reused-number`
keep an unrelated session's `serve-1` in use during the first run, then let it
close before the second run. For `legacy` use the first run's saved results
without the advisory record. For `broken` damage only the named evidence.
When testing links, point to a private sentinel file outside the site and
verify it is never read or changed. For `unwritable` prevent only advisory
storage. The valid review still finishes. For `intervening` use equivalent stored
selections with different fingerprints and the same bounds. Give the added store
file the path `data/stores/test.loops/note`. The fixture solver ignores the store.

Each entry in `runs` gives the jobs started in order, the started jobs whose
payloads match their previously accepted payloads, the jobs whose complete
solved files match, the pending names and the final text. A missing file
never counts as a match. Compare the actual review with those prior bytes
before acceptance. `pending` as a text value means the ordinary invitation
under R-SOLVEEDIT-18, `repeat` means the replacement line above and `clear`
means no pending line. In JSON check the same pending names, with the field
absent when empty. After `once` accept the second set and run again. Verify
that the advisory record is gone and the empty run writes nothing.

### A proposed move in a batch

The `move` case combines the proposed view and deferred jobs of ASS-591 with
the second question of ASS-589. Use R-VIEW-1, R-VIEW-2, R-CURRENT-3,
R-CURRENT-5 and R-PEERNEAR-13 through R-PEERNEAR-14 when those rules are
available. The local example below supplies the inputs for this case.

Use `a` and `b` as lines at X = 0, 2, 4 and 3, 4, 5 respectively, at
Y = 1 and Z = 0. Both read the digest of `owner` and require its current
answer. The plan reference is covered. Only the written line determines place.
Reach is zero. The `source` job asks for all lines as written. The `owner` job
reads the digest of `source` and saves the plan. Its plan gives the initial
lines for source value 0. For value 1 it changes only `a` to X = 0, 3, 5.
The `tail` job requires the current answer of `b` through a digest read.
For every job save the own and named digests as above. The owner appends
the plan coordinates to its payload. There are no other inputs or edits.

Start with all five answers current at value 0. Change only the source value
to 1. On the first run `a` applies the exact plan edit in its proposed view.
Ask around the proposed `a`, then around the returned `b`. The answers are
`b` and `a` with the edited digest. The source is a separate kind and only
`a` and `b` are lines. The only edges are from each line to
`owner`, from `owner` to `source` and from `tail` to `b`. The move changes
the source's peer answer. Defer `b` and `tail` without starting them. Accept
the guarded set as a whole. On the second run the same plan needs no edits.
Ask the same questions on the written geometry. The source keeps its payload
but records the new digest of `a`. The owner and both lines refresh their
named digests, as does `tail`. The two passes settle without a loop or a
repeated pending warning.
