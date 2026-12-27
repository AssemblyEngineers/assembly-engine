# Checking a guarded review

These cases specialize [R-SOLVECHECK-1 through 4](../solve-conditions/README.md) for
the first guarded feature. The host checks the whole set, including jobs with no questions
of their own. A solver runs once. Checking its answer never calls it again.

## Command

Run `ae --json check-solve [--snapshot <hash>] [--registry <hash>]` in the site.
The command takes one UTF-8 JSON object on standard input, up to end of input. It takes no
positional arguments. Use the same selectors as the solve, including any omitted selection.
Each supplied prefix must resolve uniquely to the captured stored file. A different selection,
a missing or unreadable file, or an omitted selection that was made for the solve refuses
the review. The order of the two options is free. The ordinary CLI rules for usage errors,
help and version apply.

The object has exactly two members. `offers` is a nonempty array of the complete successful
results in review order, as returned by `ae solve`, `ae solve --stale` or `ae/job/result`.
Use the result objects themselves. `open` maps each open design or kit path to an object
with exactly `version` (a signed 32-bit integer) and `text` (the current document).
Paths are site-relative, use `/`, and name the file with its exact spelling. Use an empty
object when all documents are closed. Include new buffers and all unsaved edits. Open text
takes precedence over disk as in an editor compile. A version on an edited file must agree
with the offer. A file to create must be absent on disk and in the editor.

The input has no duplicate keys, extra fields, unknown operations or trailing values.
Every result satisfies its job schema. Every change list ends in exactly one version 1
`solveGuard` whose job is the result's job. An unguarded or mixed review, an unknown
guard, a repeated job, or a guard missing from any job refuses the check.

An approval writes one canonical JSON line with `event` equal to `approved` and
`fingerprint` equal to the guard fingerprint, and exits 0. A refusal writes one such
line with `event` equal to `refused` and a nonempty `reason`, and exits 1. Name the
first failed condition and the element to solve again when known. In text mode print
the same verdict and fingerprint or reason on one line. A malformed request, an
incomplete capture or a missing artifact refuses the check. The host requires an
approval of the exact fingerprint and a successful exit. It refuses on any other
outcome, including process failure or an unsupported command.

The command writes nothing to the site. Hold the same exclusion for its inputs, all
the checks and the host's commit. A check for a preview cannot authorize a later
write. The command takes no lock on behalf of its caller. If the caller cannot
exclude concurrent changes through commit, it must refuse.

## Evidence and review order

A guarded result lists `.ae/jobs/<job>/evidence.json` in `files`. Its bytes are canonical
JSON. Each file holds the job id, the digest of the ordered array of all job ids, the
retained acceptance facts, the captured inputs and the exact design text the job leaves
in each edited file. The acceptance facts include each condition even when it adds no
continuing dependency. The captured inputs identify the component load and selections,
the target and its directly named inputs. For each of those elements compare the
component, kind, written members and ordered digests supplied by its declared reads. For each
returned peer compare the written optional members visible through that view. A peer
can distinguish an omitted element default from the same explicit reference even when
its digest agrees. Its data file members always appear absent. Check all builder,
own-block and first-block answers before the edit, including cells with no owner or
no recorded first block. Compare the answers even for ordinary jobs in a guarded set.
These checks add no continuing dependency. The staged solved envelopes carry the continuing
observations. Retain the evidence with the job and remove it with the job. A review set
with a guarded job requires evidence for every job. An ordinary review has none.

In job order, form one object per job with `job`, `evidence` (the SHA-256 fingerprint
of that file) and `edit` (the exact result edit without its final guard). The fingerprint
in every guard is the SHA-256 fingerprint of the canonical JSON array of those objects.
The array order and length matter. Reconstruct the edits from the retained acceptance
facts and current versions, and check their exact equality. An offer with a recomputed
fingerprint cannot change the retained facts, remove a job or turn a set into a single
offer. A changed report or artifact list also refuses. A served result uses the versions
at its take. No successful batch result reaches a reviewer before the whole set passes.

At offer and acceptance verify the captured inputs and the existing file, version,
destination and store guards. Check staged artifact bytes against their fingerprints.
Verify each job against the current site with all earlier jobs' proposals in memory.
Replay the observations on the edited site, including predictions, and check the
creation assertions once more on the whole proposed site. A missing solved directory
may be created, but a non-directory or link blocking either ancestor refuses even
when the job never used its private store. Never offer a replacement
for an unreadable solved file in a guarded review. Refuse the entire set on the
first failed check. An earlier result may become pending as a consequence of a later
authorized change. Keep the earlier job's actual answer.

## Cases

The [cases](cases.jsonl) extend the `guarded-paths`, `mixed-set`, `bad-guard`,
`unreadable` and `gaps` sites of the [conditions fixtures](../solve-conditions/inputs.md).
Perform each change separately after obtaining an offer unless the case specifies a
change at offer. Each check compares the whole site before and after, including any
intervening edit. All checks start zero solver jobs. A refusal leaves the site untouched.
For `guarded-paths` check the saved and streamed guards and check the served result at
the versions it holds. Obsolete a served version after preview and repeat the check.

The [fingerprints](fingerprints.jsonl) pin the grouping operation alone. There are two
jobs, `a` and `b`, each id its letter repeated 64 times. Use the evidence fingerprint
`sha256:` followed by 64 `e` digits for each. Each edit has one `solvedFile` whose old URI
is `file:///site/.ae/jobs/<job>/solution`, new URI `file:///site/data/solved/<letter>.line`,
design URI `file:///site/test.ae`, null version and null previous fingerprint. The design
and solution fingerprints repeat `c` and `d` respectively. The rows name the order and
any changed version of job `a` alone. `set` hashes the job ids alone. These synthetic
digests test grouping only. Both jobs name the same design, so they do not model a
valid combination of open document versions.
