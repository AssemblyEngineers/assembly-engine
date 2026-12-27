# Reference place cases

These are expected results for the [proposal](reference-places.md).
Run each edit from an accepted baseline. Compare against an independent
full scan of the written design and a fresh solve of every reader, including
those skipped by stale selection. Check the accepted payloads, stores,
findings and planned cells as well as the fresh results. A skipped reader
with a different fresh result fails the test.

## Long contact and a type change

Use one component `fixture.near`. A joint `j` at the origin references two
spans with coincident written lines from (0,0,0) to (70,0,0), one in a library.
The joint references style `t` with integer `pad = 9`. Declare both
lines and the path through the style to `pad`. The joint
occupies their common interval extended by `pad` in X only. Its computed
box is [-9,79] on X, with Y and Z zero. The anchor alone misses the far end.

Three point readers `a`, `b`, `c` at X 70, 80, 120 have zero reach and ask
once for joints at their own cell. Repeat the same call with the box doubled.
For every returned joint project both lines and the style's pad using
R-PEERNEAR-18. Write one byte, 1 for actual contact and 0 otherwise.
Only the readers solve.

For the independent scan, intersect the two written intervals. For each
reader compute its distance to that intersection and compare to the style
value. Change only `t.pad` to 10. The joint's own digest J stays fixed.
The full scan gives 1,0,0 then 1,1,0. For `b`, let P be
`[[80,0,0],[80,0,0]]`. Its first context contains

```text
peersNear = ["fixture.near",[["joint",[P],[]]]]
referencePlaces = [1,[["joint",[P]]],[]]
```

After the edit the answer is `[["j",J]]`. The earlier empty answer is stale
even though it read no style. Reader `a` stays in range and is stale through
its style read. Reader `c` stays current. Repeat with the old broad kind,
using an ordinary anchor declaration with uncovered references. It returns
`j` to all three readers and records no `referencePlaces`. All three read
the style. The actual contact bytes must still agree with the full scan.

| Registration and pass | Spatial capture | Spatial replay of all files once | Starts | Unchanged payloads among starts | Unchanged complete files among starts |
| --- | ---: | ---: | ---: | ---: | ---: |
| Computed, initial | 3 | 3 | 3 | 0 | 0 |
| Computed, type edit | 2 | 3 | 2 | 1 | 0 |
| Broad, initial | 3 | 3 | 3 | 0 | 0 |
| Broad, type edit | 3 | 3 | 3 | 2 | 0 |

Measure one replay of the initial files after initial acceptance and one
of the same files after editing, before replacement. Count any additional
offer, acceptance and compile passes separately. After each acceptance a
second stale run starts zero jobs. Reverse the type edit to test departure.
Change only an unobserved style field and confirm that an excluded reader
stays current. Repeat with the style on the first span instead. Project
the written style name with the line and look it up with `peer(style, t)`.
Add one comparison per lookup under R-PEERNEAR-17. This digest read sees
the whole style, including an otherwise unobserved field.

## Inputs and replay

R-REFPLACE-1 through 7. Repeat the boundary test with the style reference
defaulted and with the pad supplied by a member default, a written setting
and a setting default. Change each effective value from 9 to 10 without
touching the joint. Repeat with a reference in a record list and a repeated
span name. Test a missing or ambiguous value, an undeclared populated
reference, a missing library entry, a wrong kind, an unresolvable cycle,
an unavailable implementation after restore, a thrown calculation, empty
or reversed output, a negative reach and overflow at either signed limit.
For each, the entire place is unknown. Test both subject and candidate,
including an empty direct box list. Every eligible peer matches. A separate
binding error still blocks the solve. An omitted optional reference and an
empty list work only with an explicit rule for that case.

In a separate job for `j`, give it reach 2 in X and Z and zero vertically.
Ask directly at X 78 for ordinary points at 80 and 81. Only 80 matches.
Ask from `c` at X 120 with zero reach for the joint above. The joint stays out
even with repeated boxes. Ask around `j` returned to `a` for readers.
The automatic row for `j` has the full box [-9,79] and answer `a`, including
the original target. With A the digest of `a` and Q its point box, save

```text
peerNeighborhoods = ["fixture.near",[["j","reader",[[[-9,0,0],[79,0,0]]],[["a",A]]]]]
referencePlaces = [1,[["joint",[Q]]],[["j","reader"]]]
```

With pad 10 the box is [-10,80] and the answer is `a,b`. One
comparison per reader gives three on each pass. Remove `b` and verify that
the box change alone still makes the row stale. Repeat with a point at 81
to catch double expansion of the computed box. Unknown `j` gives null and
all readers. A repeated question adds no row or comparisons.

Restore the original declaration and change only an excluded candidate's
geometry while keeping it excluded. The direct answer remains current.
Remove the computed declaration or introduce it on the broad baseline.
Only files whose question keys change need the one-time refresh. Reject
a duplicate, wrong version, missing parent or empty marker as invalid.
An extra key with a valid parent but no participating declaration is stale.
Keep an unrelated solved file byte identical. On the unmodified stack at
`976281dd` require early invalid refusal for the marked file, a blocked
plan and no replacement by either CLI solve command. Keep the old file
readable. Run the published Earthworks 0.1.4 component and authoring binary
unchanged on both Engines with the same compatible fixture. Record package
hashes. Compare registrations, peer answers, solved bytes,
findings and plan bytes. No new field or rebuild is allowed for that control.

## Moving follower

Let one span follow another line. While its placement can still move through
an unchecked solution, `j` is unknown even if the follower has an old line.
Use a checked proposed edit to supply the actual line. With the other span
fixed at [0,70] and pad 9, copy [0,70] into the follower, then shorten it
to [0,20]. The joint's right edge moves from 79 to 29. The reader at 70
loses `j` and must refresh. A solution or `digestWith` alone cannot narrow it.

In the follower job ask at 70 for joints on the proposed view. The answer
changes from `j` to empty on shortening. Ask at 20 for `j` and around that
returned joint for spans. Verify the edited follower's own digest in the
answer. An original question at 70 that would change refuses the offer.
Between offer and acceptance change just the pad to 50, restoring contact
at 70. Refuse the set without writes. Repeat with the type change staged
first by a job for `t` and require the restored match in the next job.
Replay after acceptance, on an open buffer and without a snapshot.
Keep empty answers and reject
creation of another joint even outside the query.

## Six explicit crossings

Use the private Roadways fixture and `ASS-604-junction-grid.py` with
`PYTHONPATH=tests` and `AE_RUNTIME` pointing to each tested runtime.
Use disposable offline sites with identical terrain, registry and snapshot.
At each (32+64i,65,32+64j) for i = 0,1,2 and j = 0,1 place two
`std_street` lines of width 13, each extending 22 blocks either way
along X or Z. Repeat with a `std_crossing` junction naming each pair.
After initial acceptance move only the first X line's start from
(10,65,32) to (8,65,32), keeping its end at (54,65,32).

The measured control at `64a51034` starts six of twelve roads on the move
without junctions. With broad junctions all twelve roads and six junctions
start. Both settle. Reproduce both controls before testing computed places.
For each initial and moved site record the names started, comparisons by
capture and replay, unchanged payloads and unchanged complete files.
Count actual job starts, including retries. The script's offer list alone
cannot establish these counts.

For each crossing independently enumerate the complete approach contacts,
widest widths, corners, exterior, ring, markings and parts using the full
design. Check every affected cell against the bound. Compare every question
with an exhaustive scan and every result with a fresh broad solve from the
same history. Require no missed dependencies, equal decisions and plans,
no findings and a second stale run with zero starts. A useful bound must
reduce starts from 18 on the moved site. Keep the broad queries until the
checks pass. The six starts without junctions give a separate baseline.

## Separate endpoint discussion

The 36-crossing grid without junctions at Roadways `495adb1` and Engine
`64a51034` moved `township_z_2` from X 34 to 38. Eleven roads solved,
including all six cross streets, the moved street and four parallels,
among them `z_6` at X 114. An end at X 11 was 23 blocks from the old line,
inside the combined reach of 24. The spatial match is correct. An exact
end question would exclude that line at both positions.

For the proposed separate test use opposing written ends at (0,65,0)
and a third line passing through that point as a written interior corner.
Include the third line in the spatial answer only. A same-XZ end at Y 66
does not match. Record both ends of the returned crossing road, including
the empty far end. Insert a new matching end there, then remove it. Change
width, direction and type independently. Recheck the complete answers and
the wider road's choice of an opposing continuation, breaking width ties
by name. Repeat with an edited follower excluded from the return question.
This is separate from the six-junction acceptance test.
