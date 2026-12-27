# Solving afresh

The comparison starts with a saved site after an edit. It checks the answers an extension
offers against the answers already there. A reference solver can check a question the
ordinary solver never asked. Run the fixture from `engine/`.

```sh
./gradlew :cli:conformance --tests '*FreshSolvesConformanceTest'
```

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
Compare proposed store files with their existing bytes, including absence. A design edit
also counts as a change. Report unsupported changes or review conditions as an incomplete
check. Each mismatch identifies the element, member and differing parts. Keep a small
example using content fingerprints, without copying a user's site or files into the report.

R-FRESH-4. Run any reference solver on the same saved inputs. Require it to agree with
the ordinary fresh solver on the payloads. Its observations and therefore its envelopes
can differ. Reject a disagreement even if the ordinary solver gives the old bytes again.

R-FRESH-5. Count starts, jobs with unchanged payloads and jobs with unchanged complete
answers on each path. A job counts once for all its members. To count a completely
unchanged answer every file must be unchanged and the offer must make no design or
store change. Count stale offers against the saved files, with the latest staged store
file as the baseline for any later write of the same path. Compare fresh offers against
the original store. A later job in the stale run may see earlier proposals.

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
Both solves retain the same own digest. On Engine `f2224567`, both answers are still
current and both fresh payloads change to 17. The fix for ASS-563 must instead mark
both, produce the same two payloads and leave the next stale run empty. The test
expects the misses on this revision. Change those expectations when the fix lands.

For `changed-setting`, change the written value of `small` to 19 under the original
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

## Expected results

Each line of [cases.txt](cases.txt) gives the case, the stale, fresh and reference
counts, then any misses. Each count is starts, unchanged payloads and completely
unchanged answers. A dash means no misses. Each miss names an element and the reason.
The fixtures assert the verdict as well as the counts. A failure of the comparison
is the expected verdict for the examples that reproduce a missed dependency.
