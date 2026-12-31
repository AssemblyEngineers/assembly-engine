# Solving afresh

The comparison starts with a saved site after an edit. It checks the answers an extension
offers against the answers already there. A reference solver can check a question the
ordinary solver never asked. Run the fixture from `engine/`.

```sh
./gradlew :cli:conformance --tests '*FreshSolvesConformanceTest'
```

## Checking an extension

Start with a single-assembly world, including the accepted solutions, binding table and stored world
inputs. Make the edit to test. Close any editor writing to the site. The tool uses a
temporary copy, rejects symbolic links in its inputs and checks the copied files after
each command. It skips old job directories, repository metadata and `servers.json`.
It only runs `ae solve` with the selected assembly. It verifies the staged binding
table's path and fingerprints, including the previous fingerprint, and checks
that all jobs of the stale review name the same table and guard. It leaves
every offer unaccepted.

Write an inventory outside the site, one line per solvable element. Give the element's
local name, the component that registers its solver and that solver's name. To compare a
second solver, add its component and name on the same line. The example below compares
two solvers of `a`. Use one solver per kind when the stale command needs to run that kind.

```text
a fixture.fresh narrow fixture.fresh broad
```

Use Java 25, a path to the installed Engine directory and the full lowercase digests
of the snapshot and registry. Run from `engine/`, keeping the report outside the site.

```sh
java -cp "$runtime/lib/canonical-json.jar" tools/fresh/org/assemblyengine/tools/FreshSolves.java \
  "$runtime/ae" "$site" "$snapshot" "$registry" "$inventory" > "$report"
```

Exit 0 means all comparisons passed. Exit 1 means the report contains counterexamples.
Exit 2 means the comparison was incomplete. The report begins with the elements
marked at the start, then the counts for the stale, fresh and reference paths.
Each count lists starts, unchanged payloads, unchanged solved files, completely
unchanged offers, changed stores and design edits. A changed store alone is reported
for inspection. Each `unmarked` or `reference` line gives the element, the solved
member or edit, the kind of difference and the fingerprints of the two answers.
Keep the report and the smallest synthetic site that reproduces any discrepancy.
The report contains no solution bytes, store contents or absolute file names.

## Checks

R-FRESH-1. Take one private copy of the saved inputs, including the design, component
locks, data files, accepted answers, solver stores, selected snapshot and registry. Use
the same inputs for each command. Run `ae solve --stale` once. Its job events give the
elements marked for solving at the start. Its final `pending` list describes the proposed
site. Then solve each element in the supplied inventory explicitly, irrespective of its
standing. Leave every offer unaccepted. Check that the commands kept their inputs intact.

R-FRESH-2. The inventory gives one ordinary solver per element and optionally an
independent reference solver. Require it to cover every accepted solved file and every
stale job. Check the selected solver against the stale run. Refuse a duplicate target,
an omitted element, an orphan file, an unaccounted member, a failed job or an unusable
offer. An element with no saved answer must appear among the stale jobs. A new answer
for it counts as changed. A caller must list every element to solve. The check cannot
establish coverage for an optional target with neither a file nor a pending finding.
Refuse such a target when listed.

R-FRESH-3. Compare all solved members by the exact payloads and by complete envelope
bytes. A changed answer, including a change to its recorded inputs alone, needs a mark.
An unmarked design edit is also a discrepancy. Compare proposed store files with their
existing bytes, including absence. Report a changed store separately. A store can record
which solver last wrote a file even when the answer is current. Report unsupported changes
or review conditions as an incomplete check. Each mismatch identifies the element, member
and differing parts. Keep a small example using content fingerprints, without copying a
user's site or files into the report.

R-FRESH-4. Run any reference solver on the same saved inputs. Require it to agree with
the ordinary fresh solver on the payloads. Its observations and therefore its envelopes
can differ. Reject a disagreement even if the ordinary solver gives the old bytes again.

R-FRESH-5. Count starts, jobs with unchanged payloads, jobs with unchanged solved files,
jobs with unchanged complete offers, jobs changing a store and jobs editing the design
on each path. A job counts once for all its members. To count a completely unchanged
offer every file must be unchanged and the offer must make no design or store change.
Count stale offers against the saved files, with the latest staged store file as the
baseline for any later write of the same path. Compare fresh offers against the original
store. A later job in the stale run may see earlier proposals.

## Sites

Each site uses one stored chunk and a locked fixture component. Every solved trace saves
its own digest followed by a signed 64-bit width. Its lowerer checks the digest. The
first run is accepted by the fixture before the edit. The comparison never accepts an
offer. In each case the same selected snapshot and registry are used throughout.

The setting cases start with two traces, `a` and `b`, with optional integer `width`.
The registered settings `style.small` and `style.large` supply 3 and 17. The solver
of `a` reads its omitted width through `integerOrSetting`. The solver of `b` reads
the same width on `a` through `peers(trace)`. Both initially inherit `small`. In the
redirect cases, change only the component registration to inherit `large`. Use
written settings for `redirect-written` and registration defaults for `redirect-default`.
Both solves retain the same own digest. On Engine `f2224567`, both answers were still
current and both fresh payloads changed to 17. The historical comparison returned
these rows for both cases.

~~~text
redirect-written|0,0,0,0,0,0|2,0,0,0,0,0|0,0,0,0,0,0|a:unmarked,b:unmarked
redirect-default|0,0,0,0,0,0|2,0,0,0,0,0|0,0,0,0,0,0|a:unmarked,b:unmarked
~~~

With the inheritance evidence in [nearby peers and inherited settings](../solver-peers-near/README.md),
both jobs run. Compare the exact bytes of each explicit answer with the corresponding
stale offer. Accept the stale set and check that the next run starts zero jobs.
For `redirect-equal`, write both settings as 3. Both payloads stay the same and
both contexts change. For `redirect-overrides`, write widths 8 and 9 on `a` and
`b`. Both readers see 8. Their saved files stay byte-identical across the redirect.

For `absent`, start the comparison before accepting any answers. Both jobs must be
listed even though neither target has a solved file. For `changed-setting`, change
the written value of `small` to 19 under the original
registration. For `other-setting`, change only `large` to 19. Both contexts change,
but the observed width stays at 3 in the second case. For `unchanged`, run without
an edit.

The shape cases use a solved trace `a` covering 0 through 4, and two design-only spans
`b` and `c` covering 4 through 8 and 8 through 12. The trace names `b` as its neighbor.
All widths start at 7. The saved shape of `b` is the smallest width of the spans meeting
it, including its own width and that of `a`. The faulty solver reads only `a` and `b`.
The reference solver uses `peers(span)` and inclusive interval intersection. Change
only the width of `c` to 5. The faulty solver gives 7 again while the reference gives
5. The faulty site has no pending job, so both solvers can be registered for the same
kind. For `broad`, register the broad solver alone. For `missing-evidence`, start with
that broad solver and remove the `peers` observation from the saved envelope, leaving
the payload unchanged. The broad solver sees the new width in both cases.
For `missing-context`, remove the same observation without changing the width. For
`agreeing-reference`, use the same two solvers as in `missing-neighbor` without
changing the width. Their payloads match, despite the different observations.

The effects cases start with `trace a` of width 7 and `trace b` naming `a` as its
neighbor. Each solver saves both `answer` and a second solved file `note`. The answer
of `b` copies the saved width of `a`. Each solver writes the same byte 7 to the shared
store. The solver of `a` proposes a new design-only span `side`. After accepting the
initial set, make just one of these changes.

* For `store-only`, replace the store byte with 1. Both fresh offers change the store.
* For `design-only`, remove `side`. Both solved files still match for each job, but
  `a` proposes the missing span again.
* For `staged`, change the width of `a` to 5 and the store byte to 1. Both jobs run.
  In the stale run `b` sees the staged width of 5 and a store byte of 7. Its fresh
  solve sees the original width of 7 and a store byte of 1. Neither run accepts anything.
* For `second-member`, replace the payload of `a.note` with byte 1. The lowerer reads
  only `answer`. A fresh solve gives the original byte 7 and the missed change is
  identified on the second member.

## Expected results

Each line of [cases.txt](cases.txt) gives the case, the stale, fresh and reference
counts, then any misses. Each count follows the six columns of R-FRESH-5 in order.
A dash means no misses. Each miss names an element and the reason.
The fixtures assert the verdict as well as the counts. A failure of the comparison
is the expected verdict for the examples that reproduce a missed dependency.
