# Conditions on solves and proposals

One question has three uses. A solver can require a current input before it starts. A proposal
can require an answer to hold when accepted. A reviewer can ask how an earlier proposal stands.
Only questions the solution relies on belong in its solved file.

Each addition can ship separately. ASS-496 adds the design query and its condition. ASS-492 adds
name conditions and reports. ASS-493 adds current inputs. The first of these to ship provides
the common checks and their acceptance interface. The implementing issues fix Java signatures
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
applying earlier jobs in memory.
Check the continuing conditions of every job again against the whole proposed site. Refuse the
entire set on a difference, a missing check or an answer that cannot be verified. No design,
solved file, history or store changes. An intervening edit stays. Unrelated elements may still
be pending under [R-SOLVEEDIT-18](../solve-design-edits/README.md).

R-SOLVECHECK-3. Asking a link question, applying a current input mark or requiring either
name condition guards the offer. This includes an empty answer, a marked optional reference
left out and a creation with no continuing question. Reports alone need no guard.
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

## Elements that name the target (ASS-496)

R-LINK-1. A solver asks for one component, kind, top-level `ELEMENT` or `ELEMENTS` member and
an explicit list of distinct design members to inspect. The kind must belong to the solver's
component or one it requires directly or transitively, in the site's `uses` (R-SOLVEEDIT-2).
Reject unknown or inaccessible declarations and requests for data files, kits, solved members or digests.
The question gives no further lookup rights.

R-LINK-2. Use the membership rule of [R-NAMEDBY-1](../solver-named-by/README.md) within that
kind. Include every other matching element from every design file and library, once, in code
point order of name. A default reference counts. Return component, kind, name and the reference
and requested values as written, with omission distinct from an empty list or an explicit default.
Return immutable values. An element reference gives names only. This read adds no digest edge,
so a matching element can itself read the target's solved file.

R-LINK-3. The condition is that the answer before editing equals the captured answer, including
none. A solver proposing new matches must identify the added names for each question. The Engine
derives their projected values from the proposed `NewElement` edits. Require each to be a real
addition and the answer after editing to be exactly the captured rows plus those additions.
Reject an extra, missing, changed or already occupied row. Never replace the expected answer
with whatever the edited site happens to contain.

R-LINK-4. Save the question, its declarations and the checked answer after editing. Order
questions by component, kind, reference and requested member names, all in code point order.
Record each question once, even for an empty answer. Replay on every compile, with or without a
snapshot. A change of scope, membership, identity, declaration or projected value gives
`AE3005 stale`. File layout, unrequested values and the matching element's own solution have no
effect on this question. The original `peers` and `namedBy` proposal restrictions still apply.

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
separate unaccepted offer counts for nothing. Repeat the check after edits and at acceptance
under R-SOLVECHECK-2. A change to the answer used, or an edit that makes it stale, refuses
the whole set even if a later run could repair it.

R-CURRENT-4. Record the marked references, resolved names, required members and named digests
of the answers used in reference and list order. Compare the mark and answers again on compile.
A change, including a changed source with equal bytes, gives `AE3005 stale`. An input that
ceases to lower still blocks its readers under the usual dependency rules. An older solve that
lacks evidence for a newly applicable mark must be solved again. A kind with no mark keeps its
existing reads.

## Fixtures

The [cases](cases.jsonl) are independent, one per line. Each names its requirements. The
[inputs](inputs.md) define the small sites and how to read the rows. Compare the observations,
job starts, offers and final site, including byte equality where specified. The implementing
issues add the runners.
