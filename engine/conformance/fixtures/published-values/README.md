# Published value fixtures

These cases specify the results for the [published values contract](../../../../contracts/published-values.md).
Each row starts from the common binding unless it specifies a different start.
A refused attempt must leave every accepted file, binding, design and
store byte unchanged.

## Common binding

Require `["published_values"]` in the world feature list. Declare extension API
0.5.33 and authoring API 0.2.21 for the component. Use one assembly `east` in
`minecraft:overworld` with bounds
from `[0,0,0]` through `[15,15,15]`. The component `test.spark` registers
three kinds. All have one solved member `result`. The kind `source` declares
`marks` and `level` as in the first and fourth rows of
[projections.jsonl](projections.jsonl). The kind `plain` declares nothing.
The kind `reader` can ask for either value from either kind. All places are
one point with zero reach unless a case says otherwise.

`east.a` is a current source at `[1,4,2]`. Its output is the first `marks`
set and integer 6. `east.b` is a reader at the same position. A second
reader `east.d` reads neither the producer nor its values. All readers
have accepted current solutions.

The local query for `b` uses the names-only selector with one box whose
corners are both `[1,4,2]`. It requires `marks` version 1 of type
`positions`. These are its exact logical observations.

```jsonl
[["near","test.spark","source",[[[1,4,2],[1,4,2]]]],["east.a"]]
[["value",["near","test.spark","source",[[[1,4,2],[1,4,2]]]],"east.a","test.spark","marks","positions",1,"required"],["known",["east.a","result"],"sha256:2cbff2df29921e537071902f208d2ec7ecd9c0158057fb47afb83a22bb1c0bf8"]]
```

Check the value returned to the solver against the first projection.
The second reader has no observation of the source.

## Bounds and byte checks

Each line in `projections.jsonl` contains the canonical projection and its
expected fingerprint. Hash the projection alone, without the line ending.
Reversing input set iteration gives the same first projection. The last
set tests y, z, x ordering. No query may return mutable state.

| Change to declaration, output or stored bytes | Expected |
| --- | --- |
| Set limit 17, first set | Known, exactly 17 bytes |
| Set limit 16, first set | Publish `["unavailable",17,16]` and keep `level` known. Required `b` refuses with `east.a`, `marks`, 17 and 16 |
| Read the same oversized set optionally | Record `["unavailable",["east.a","result"],17,16]`. A later empty set makes this reader stale |
| Empty set with limit 2 | Known empty set |
| Integer 0 with limit 1 | Known zero |
| Integer -1 with limit 1 | Publish `["unavailable",2,1]` |
| Integer 9223372036854775808, fractional number or quoted digit | Refuse type or range |
| Stored set reversed, duplicate position, short triple or null | Refuse invalid evidence |
| Missing version, version 0, version above 2147483647 or unknown type | Refuse declaration |
| Missing limit, limit 0, limit 1048577, 65 names or combined element budget 4194305 | Refuse declaration |
| Duplicate declaration, conflicting slot, duplicate output, extra or missing output | Refuse, no partial publication |
| Split 65 names or 4194305 declared bytes across two members of one element | Refuse the element even if each member fits |
| Expand the bounds through `[199,15,15]`. Publish 200 consecutive positions from `[0,4,2]` through `[199,4,2]` with a 1891-byte limit | Known, exactly 1891 bytes. Unavailable at 1890 |

## Written references

Let `test.glow` depend on `test.spark` and supply a new kind for `east.a`.
The kind publishes `test.spark`'s `marks` on `result`. The reader in
`test.spark` has no dependency on `test.glow`. Give `east.b` a values-only
member `sources` with `east.a` as its second reference. Replace the common
observations with these.

```jsonl
[["reference","sources",1],"east.a"]
[["value",["reference","sources",1],"east.a","test.spark","marks","positions",1,"required"],["known",["east.a","result"],"sha256:2cbff2df29921e537071902f208d2ec7ecd9c0158057fb47afb83a22bb1c0bf8"]]
```

| Action | Expected |
| --- | --- |
| Remove the dependency of `test.glow` on `test.spark` | Refuse the declaration |
| Publish only `test.glow`'s own `marks` | Absent for `test.spark`'s value |
| Read the solved file through `sources` | Refuse the attempt |
| Change the target at index 1 to an equal producer | Invalidate the reader |
| Replace `a`'s file with a current solve with equal marks | Keep the values-only reader current. An ordinary reference retains its whole-file dependency |

## Answer and replay cases

For an absent name use a newly selected `plain` peer. Start fresh attempts
for the answer column. For replay use the accepted reader specified in the
row. Replaying a question never executes its solver.

| Case | Input or action | Expected |
| --- | --- | --- |
| No question | Select `east.a`, read no value | Selection only, no wait or value edge |
| No declaration | Ask optional `marks` of an unsolved `plain` peer | Absent, no payload or wait. Repeating the same question records one absence |
| Missing required | Repeat the absence as required | Refuse the reader and name the missing value. No output |
| Optional absence replay | Accept an optional absent read of `marks` on a selected `plain` peer. Declare and publish it there | Absent becomes known. The reader is stale |
| First solve | Remove the producer solution and binding together | Declared but unsolved. The reader sees stale with no payload and cannot stage |
| Old solution | Keep the file but change a checked producer input | Stale, no access to the previous set. Optional mode also blocks |
| Pending | Leave a replacement unchecked in this run | Stale for the source and its dependent readers. No preview bytes |
| Two sessions | Leave a replacement for `a` awaiting acceptance in another session. Read `a` and offer `b` | Return the committed value. Accept `b` while the replacement waits. Repeat with the replacement committed first and a changed value. Refuse `b` on replay |
| Failed | A producer attempt fails after emitting a value | No staged answer. Dependent attempts cannot use its output or fall back to old bytes |
| Transitive | `a` reads a current `east.e`. Make only `e` stale | The read blocks even if `a` has identical bytes |
| Unavailable replay | Replay the blocked first solve before and after `a` is accepted | Stale again, then known. Neither replay turns the blocked attempt into an offer |
| Reader version | Ask for version 2 of the producer version 1 | Refuse with expected 2 and producer 1, even with an unsolved producer |
| Missing version | Omit it from a request or a stored projection | Refuse, never infer 1 |
| Type | Ask for integer `marks` | Refuse before returning a value |
| New bytes | Replace `a` with a current solve having a different payload and the same projections | `b` and `d` remain current. A whole-file reader becomes stale |
| Unasked | Change only `level` to 7 in a current new solve | `b` and `d` stay current. A local reader of `level` becomes stale |
| Changed | Change `marks` to the second set in the vectors and solve `a` | `b` becomes stale. `d` remains current |
| Equal after wait | Invalidate `a`, re-solve it to the first set | Block the reader while unavailable. After replay no user solve is needed |
| Changed declaration | Bump the producer version to 2 with identical positions | Old consumers refuse, no implicit upgrade |

For the first solve replace each known answer by `["stale","missing"]`.
For an invalidated producer use `["stale","out_of_date"]`. Keep the question
and origin unchanged. These rows are evidence of the attempt only. An
unchecked local proposal blocks its readers transitively. A producer failure
ends the run.

## Membership cases

| Action | Expected |
| --- | --- |
| Add `east.e` of kind `source` inside the query with the identical set | Membership changes to `[east.a,east.e]`. Only `b` becomes stale |
| Add the same source at `[9,4,2]` | Both readers stay current |
| Increase that source's horizontal reach to 8 | It joins the local answer. `b` becomes stale |
| Ask with empty boxes, then introduce an unknown place | Empty first answer, then the unknown peer. Replay invalidates the reader |
| Change an unrelated design member on `a`, then re-solve to the same set | Names-only user remains current. An existing `peersNear` view user with a changed own digest becomes stale |
| Move `a` out of the selector and add `e` with the same set. Re-solve `a` to the original set | `b` becomes stale on identity. `d` stays current |
| Fabricate a peer, retain a handle, supply a foreign name or select the target as its own peer | Refuse. No read or authority |
| Select a name only in another problem or remove the origin row from saved evidence | Refuse. An otherwise valid projection gives no authority |
| Keep the local origin but replace its answer with an empty list or another name | Refuse the saved value row. The source must occur in the peer answer |

## Staging and loops

Give sources the same reader declarations where a source asks a question.
All stages are private until the complete set passes review and acceptance.

| Start and action | Expected |
| --- | --- |
| Rename `a` to `z`. Start with `b` and `z` unsolved and no known edges | `b` sorts first and waits for `z` with no output. Solve `z` once, recheck and retry `b`. Review order `z,b` |
| `a` stale, `b` has a prior answer. In one batch solve `a` to the original set with different payload bytes | Recheck `b` against the staged answer. Start `a` once and `b` zero times. Review only `a`. Preserve `b` byte for byte |
| Same start, stage a changed set | Solve `b` after `a`. Skip `d` |
| `a` fails or is outside the batch | Stop with the prerequisite named. No partial review or retry on unchanged input |
| `b` reads `a`, then a later edit changes `b`'s own input or selected names | Refuse the set before review. Repeat the change after review and refuse acceptance |
| `a` reads `b`, then proposes adding `c` of a kind that `b` selects. The edit makes `b` stale | Refuse the offer. Name the addition of `east.c` and the stale source `east.b` and explain that this change is unsupported. Preserve the old design, solutions and bindings |
| Change the producer's write target or substitute a different staged file with equal projection | Refuse the write or modified offer |
| Change `b`'s query to `e` with an equal set and solve `b` | Replace the edge. A later change to `e` invalidates `b`. A change to `a` alone does not |
| Two unsolved sources `east.a` and `east.e` each require the other's set | Separate attempts report waits. One run discovers both waits and refuses with `AE8029 cycle`, names `east.a, east.e` |
| Same loop with an accepted read in one direction, or one digest edge and one value read | Same refusal. A third element that only waits for the group is excluded from its names |
| A proposed edit adds a digest edge that closes a value loop | Refuse before staging. Repeat with the edit introduced after review and refuse acceptance |
| Both select one another but read no value | No new ordering edge or cycle |

## Acceptance counts

Return two solved members from one reader attempt. Both
carry the common `near` and `marks` rows. Include a second independent
job in the same review. Count only the acceptance phase, starting after
review. Count hashes of the unchanged, committed `east.a` file and
replays of the two questions in the reader's single context. Count the
final check separately. Keep the other job free of these questions.

| Action | Hashes of `a` | Near replays | Value replays | Final checks | Result |
| --- | --- | --- | --- | --- | --- |
| Accept the unchanged set | 1 | 1 | 1 | 1 | Commit both jobs and retain both members' rows |
| Repeat from the same starting binding with a fresh acceptance | 1 | 1 | 1 | 1 | No reuse across acceptances |
| Replace `a` after replay and before the final check, keeping the same projection | 1 before replacement | 1 | 1 | 1 | Refuse the whole set. Publish neither job |

Repeat the last case with a changed write target or binding table. Refuse
before committing. A change to the reader context requires independent
replay even for identical question text.

## Two solved members

Give `east.b` two solved members, `first` and `second`, each publishing a
distinct integer. Give a third reader access to both declarations. Add a
second source `east.e` outside the nearby box.
Keep the original nearby query for `a` and use a separate membership query
to select `e`.

| Action | Expected |
| --- | --- |
| Return both members in one solution after reading `a` | Both files carry the read and its origin. Changing `a`'s set makes both stale |
| From that accepted pair replace only `first` after reading `e` | Preserve `second` byte for byte, including its publication and read of `a`. The graph has both edges |
| Change `a`'s set after the partial replacement | Only `second` becomes stale. A read of its integer blocks. A read of current `first` still succeeds |
| Start without `second` and return only `first` | `second` remains unsolved. Its declared integer gives stale, never absent |
| Return `first` but omit its integer | Refuse the entire proposal. No file changes |

## Integrity and compatibility

| Action | Expected |
| --- | --- |
| Omit an opted-in record, alter a fingerprint, swap bindings or transplant publication evidence | Refuse. Never report absent or known |
| Interrupt after staging, before the commit decision | Recover the complete old generation |
| Interrupt after the decision while installing the new file or binding | Refuse reads until the complete new generation is recovered |
| Remove required recovery evidence | Refuse and identify the path. No inferred pairing |
| Open the feature with an unsupported client | Refuse before reading payloads or writing |
| Use an unknown envelope version or strip the record from an opted-in solve | Refuse before exposing the payload |
| Open a stage 2 world without the feature | Preserve the original framing. No publication is enabled |
| Use a legacy solution and a whole-file reader in a world without these features | Existing behavior, no new record required |
| Declare a publication or ask a value question with `features: []` | Refuse the feature use. Never upgrade on open |
| Inspect a world with `["published_values"]` | Report the required feature and the supported features. Keep the one assembly |
| Initialize with the exact feature list and matching world, assembly and format | Admit the session subject to the existing checks |
| Initialize without the list, with a different list or with a client that lacks support | Refuse before recovery, jobs or edits. Report that the world needs a newer Studio for an unsupported client |
| Change the required features between review and acceptance | Refuse acceptance. Leave the old binding and files intact |
| Add a second assembly header with only `published_values` enabled | Refuse the root before starting work |
