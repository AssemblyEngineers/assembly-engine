# Conditions on solves and proposals

One question has three uses. A solver can require a current input before it starts. A proposal
can require an answer to hold when accepted. A reviewer can ask how an earlier proposal stands.
Only questions the solution relies on belong in its solved file.

Each addition can ship separately. ASS-496 adds incoming design queries, first unused names
and matching conditions. ASS-431 adds outgoing queries. The first to need the shared query
ships its common rules. ASS-492 adds name conditions and reports. ASS-493 adds current
inputs and deferral. The first guarded feature provides the common checks and their acceptance
interface. The implementing issues fix Java signatures
and the remaining wire fields.

## Common checks

R-SOLVECHECK-1. A job sees one bound capture, including open text where applicable. In a batch
it sees the earlier jobs' design, solved files and stores in solve order. The Engine checks each
condition against that input and the proposed result before offering it. A failed condition names
the target, the input or edit and the reason. A failed job leaves no review set.

R-SOLVECHECK-2. At acceptance, under the same exclusion as the writes, the host rechecks the
existing guards and calls one Engine check for the whole review. Its inputs are the ordered
offers, their retained evidence and the current site, including new files, open buffers and
the selected snapshot and registry. It returns approval for these exact changes or a refusal
naming the first failed condition. It writes nothing. Check each job against the result of
applying exactly the earlier jobs in memory, before its own edits. At offer and acceptance
require the answers used in that capture to agree, including staged files and stores. Check
that job's own result against its edited design under R-SOLVEEDIT-9, including its predicted
additions and name conditions. Refuse the whole set on an intervening change to evidence,
a missing check or an unverifiable answer. No design, solved file, history or store changes.
An intervening edit stays.

An authorized edit may itself leave a prerequisite or an earlier job stale. Keep the evidence
of what each job actually read. Compile the final site to list all affected elements as
pending under [R-SOLVEEDIT-18](../solve-design-edits/README.md). A later change in this set
does not require the earlier answer to have been current in the final site.

R-SOLVECHECK-3. An incoming query, a name selection, a current input mark, a proposed view
or a creation condition guards the offer. This includes an empty incoming answer, a marked
optional reference left out and a creation with no continuing question. Plain outgoing reads
and reports alone need no guard. An explicit condition on an outgoing read guards the offer.
If any job needs a guard, every offer in its review set is guarded, including ordinary jobs
before and after it. A guarded offer carries exactly one final `documentChanges` entry.

```json
{"kind":"solveGuard","version":1,"job":"<result.job>","fingerprint":"sha256:<64 lowercase hex digits>"}
```

The fingerprint identifies the complete retained evidence, including the job, capture, conditions
and exact proposed changes. For a set, bind every guard to the same ordered list of job IDs and
their proposed changes. Exclude the guard entries themselves from the fingerprint input.
The host must verify completeness and refuse unknown, missing or mismatched evidence. Older
clients refuse the new kind under R-SOLVEEDIT-14. Revalidate even after a successful preview.
This applies to both CLI review sets and served jobs. Studio needs support before it can accept
such an offer. A client that cannot protect the checked inputs through commit refuses it.
Publish a Studio version that supports guarded acceptance (ASS-598) before releasing any
extension that produces an offer requiring a guard.
Release notes must name the first supporting Studio version when available and warn that older
versions may report a generic invalid result. If none supports it yet, say so.

`ae solve <element>` and `ae solve --stale` produce offers. Neither accepts them. Each
offer carries the same check in the saved `result.json`, CLI JSON stream and `ae/job/result`
where applicable. Finalize the entire set before exposing any offer. A progress event offers
nothing. Retrieving one of these, opening a review or previewing it is insufficient for
acceptance. A client accepting one job or a review set must use R-SOLVECHECK-2. Any command
that accepts an offer must do the same. A job in a set cannot be accepted separately.

R-SOLVECHECK-4. Additions are opt-in. Existing binaries and unguarded offers keep their behavior.
Each new continuing question has its own optional canonical part in each solved file the job
writes. Omit unused parts. The reader refuses malformed, duplicated or unknown parts as
`AE3005 invalid`. A guarded review must refuse to replace an unreadable solved file on any
path, including served jobs and ordinary members of a guarded set. Ordinary unguarded jobs
retain [R-SOLVEADMIT-5](../solve-admission/README.md).

Release notes must identify affected files. Back them up before downgrading. Restore compatible
copies or remove the affected files and solve again. At Engine `f2224567`, `ae plan` can exit
0 with a plan blocked by `AE3005 invalid`. Both CLI solve modes refuse. A served solver that
ignores its history can still offer a replacement with `previousFingerprint` matching the
unreadable bytes. Never accept an older served job over an unreadable file.

## Design references (ASS-496 and ASS-431)

R-LINK-1. The subject is the target or an actual peer returned to this job by a recorded peer
query. Reject another name, even if the design contains it. The solver asks for one component,
kind, top-level `ELEMENT` or `ELEMENTS` member and an explicit list of distinct design members
to inspect. The site must list the solver's component in `uses`. The kind must be registered
by that component or one it requires directly or transitively, excluding the kernel. The site
may omit the required component. Each library uses its own list. Site files and printed
additions still need the component in the site's `uses`, including at acceptance (R-SOLVEEDIT-2).
Reject unknown or inaccessible declarations and requests for data files, kits, solved members or digests.
An incoming question selects elements of that kind whose member names the subject. An outgoing
question follows that member on the subject to elements of that kind. Reject a referenced
element outside the requested component or kind. Neither direction gives further lookup rights.

R-LINK-2. Resolve the reference including defaults. For incoming queries use
[R-NAMEDBY-1](../solver-named-by/README.md) with the subject in place of the target. Include
every other match from every design file and library once, in code point order of name.
For outgoing queries preserve the referenced names in member order, including duplicates.
An absent reference without a default gives no match. Return immutable component, kind, name,
reference and requested values as written, distinguishing omission, an empty list and an
explicit default. Include the effective reference and its source. A projected element member
gives names only. Neither direction adds a digest edge or exposes a solution.

R-LINK-3. For an incoming query the answer before editing must equal the captured answer, including
none. A solver proposing new matches must identify the added names for each question. The Engine
derives their projected values from the proposed `NewElement` edits. Require each to be a real
addition and the answer after editing to be exactly the captured rows plus those additions.
An addition matching several questions must appear in each applicable prediction.
Reject an extra, missing, changed or already occupied row. Never replace the expected answer
with whatever the edited site happens to contain.

R-LINK-4. Save the direction, subject, its peer query if any, the question, declarations and
checked answer after editing. Bind a peer to the query that returned the view used, even
when another query returned the same name. Keep each such origin and replay each parent
query first. A missing peer or a subject outside
its answer makes the solve stale. Order questions by direction, subject, component, kind,
reference and requested member names, all in code point order.
Record each question once, even for an empty answer. Replay on every compile, with or without a
snapshot. A change of scope, membership, identity, declaration or projected value gives
`AE3005 stale`. File layout, unrequested values and the matching element's own solution have no
effect on this question. Record only participating declarations and answers. A change to
an unreferenced element of the projected kind has no effect. Listing a required component in
the site's `uses` without changing the answer has no effect on this question. An explicit condition on an
outgoing answer requires equality before and after the edit under R-SOLVECHECK-2.
The original `peers` and `namedBy` proposal restrictions still apply.

R-LINK-5. For a creation, the solver may require the Engine to check that no other element
of the specified kind names the subject through the specified reference, optionally with a
given written INTEGER or local NAME key. Use R-LINK-1 and R-LINK-2 scope and membership.
At offer and acceptance require no match under any name before the edit and exactly the
predicted new matches after it, including every matching edit. A keyed assertion requires
exactly one addition for that key. Each predicted name must be fresh. Check the exact matches
again on the whole proposed site before offering or accepting the set. A later job cannot
add another match. A missing or extra match refuses the whole set. This assertion gives the
solver no answer and adds no continuing dependency. Later removal or renaming alone leaves
the solution current. The existing proposal bans still apply.

R-LINK-6. The solver may ask for the first unused name in an ordered list of distinct valid
names. Check the whole namespace, including libraries, kernel blocks, earlier staged changes
and names reserved by this job's earlier selections. Reserve the answer immediately for one
fresh addition. Check all additions in this job for collisions, including those without
reservations. Exhaustion refuses the offer. At offer and acceptance repeat selections in
order and verify their corresponding additions. A newly free earlier candidate or a taken
selection refuses the whole set. Never substitute another name. The choice is for creation
only. It adds no continuing dependency.

## Questions about a proposed edit (ASS-431 and ASS-493)

R-VIEW-1. A solver can ask nearby, second-hop and design questions against an exact proposed
`Members` edit of the target. Apply the edit to the captured design before answering. Use
the edited members, geometry, reach and own digest throughout, including when a peer's
neighborhood contains the target. Use only peers returned in this view as roots. The solver
sees these answers directly. `digestWith` alone never changes a question.

R-VIEW-2. Bind the questions to the exact edit. At offer and acceptance reconstruct the
pre-edit inputs under R-SOLVECHECK-2 and repeat the questions with that edit applied.
Refuse a changed or missing edit or an unequal answer. Keep the ordinary checks on questions
asked against the original design. Keep the two views distinct even for the same question.
An original answer changed by the edit still refuses the offer under R-SOLVEEDIT-9.
Save the answers actually observed in the proposed view
and replay them on the accepted design at compile. A later authorized change can leave the
result pending. The view never bypasses the ban on proposing a queried kind.

## Names and reports (ASS-492)

R-NAME-1. A solver may require a `NewElement` name to be unused, or unused or already an exact
match for its proposal. Check the whole site's namespace, including libraries and kernel blocks.
An exact match has the same component, kind and written design members, including omissions.
It changes no text and establishes no ownership. A collision refuses the offer, including any
new history. Ordinary `NewElement` retains the same-kind no-op of R-SOLVEEDIT-3.

R-NAME-2. Check the name against the design before the edit and the exact proposed element
after the edit, both at offer and acceptance. Freshness is a creation condition. At compile,
replay any continuing questions such as R-LINK-4. An independent later deletion, rename or
detachment of a reported element alone leaves the proposer's geometry current.

R-NAME-3. A solver can request a report on an earlier name, giving the component, kind,
reference to the target and optionally a written INTEGER or local NAME key. Compare a local
name as a word within this question only (R-NAMES-11). Use the scope of R-LINK-1 and the design
before this job's edits. Resolve references as in R-LINK-2, including defaults. A default naming
the target counts as present. An old name with a reference to another target, including by
default, is unverified. A reused name, conflicting matches or insufficient evidence gives
`unverified` first. Otherwise use these rules.

| Status | Evidence |
|---|---|
| `present` | The old name matches the kind, reference and any supplied key. |
| `renamed` | The old name is absent and exactly one other name matches the reference and supplied key. |
| `detached` | The old name matches the kind and supplied key, and the reference is absent with no default. |
| `missing` | The old name is absent and no element matches the reference and any supplied key. |

Without a key, another name alone cannot establish a rename, and losing a reference alone
cannot establish detachment. A missing result says what the design lacks today. No status
proves authorship or what happened between captures.

R-NAME-4. Give the reviewer the old name, status and any replacement name in request order in
the job's `report.summary`, including in the CLI and Studio batch review. Reports give the solver
no answer, add no dependency, authorize no edit and change no solved bytes. A report can stand
beside a proposal of a different name. A report describes the capture even if the site later
changes. It is never a condition to recheck at acceptance.

## Current inputs (ASS-493)

R-CURRENT-1. A kind may mark an existing `Read.OfDigest` reference and specify the solved member
required on each named element. Resolve the reference as for lowering, including defaults and
every entry of a list. An omitted optional reference with no default names nothing. A present
reference must resolve to an extension element declaring that solved member. The mark applies
before any solver of the kind starts, including standalone, batch and served jobs.

R-CURRENT-2. Check the required member is present and valid. Follow the named element's declared
digest dependencies transitively. Replay all their solved contexts against the same capture,
including settings, world and ownership observations, and check lowering, including refusals
and pending solves. Missing, invalid, stale, refused, cyclic or unverifiable inputs block the
job before the solver runs. Identify the first blocking prerequisite in solve order, or the loop.
Unrelated stale elements do not block it. Existing admission checks still apply. A solver may
read its own earlier valid payload as history even when stale.

R-CURRENT-3. An earlier job's staged answer counts only if current in the staged design. A
separate unaccepted offer counts for nothing. At offer and acceptance repeat R-CURRENT-2
against the job's exact inputs before its own edits, including earlier staged designs, files,
stores, world and ownership. The marked answer and its evidence must agree with what the
solver used. A reviewed move or addition can make that input stale afterward under R-SOLVECHECK-2.

R-CURRENT-4. Record the marked references, resolved names, required members and named digests
of the answers used in reference and list order. Compare the mark and answers again on compile.
A change, including a changed source with equal bytes, gives `AE3005 stale`. An input that
ceases to lower still blocks its readers under the usual dependency rules. An older solve that
lacks evidence for a newly applicable mark must be solved again. A kind with no mark keeps its
existing reads.

R-CURRENT-5. In a stale run, if earlier reviewed changes alone made a previously verified
input stale, defer the blocked job and its waiting dependents without starting them. A staged
solution can establish that earlier verified state. Recheck the affected input before each
job. Keep valid earlier proposals and continue independent jobs in solve order. Name the deferred jobs
and the blocking input in the review. List the deferred jobs with the other pending elements
after the set. A preexisting blockage, failed verification or external change uses the normal
refusal path. The next run checks the inputs anew. No run promises convergence.

## Fixtures

The [cases](cases.jsonl) are independent, one per line. Each names its requirements. The
[inputs](inputs.md) define the small sites and how to read the rows. Compare the observations,
job starts, offers and final site, including byte equality where specified. The implementing
issues add the runners.

The [design questions](links.md) specify the authoring calls and saved answers for ASS-496
and the proposed views of ASS-431.
