# Nearby peer and inheritance fixtures

Each line of a JSONL file is one case. The tables below give the remaining inputs and
expected results. All cases use the bound design, with no world reads. Each replay
starts with the saved answer, applies only the stated changes and checks the same
question. Compare compile and editor states, including a compile without a snapshot.

## Places and answers

In [geometry.jsonl](geometry.jsonl), the solver of `fixture.near` asks for `trace`.
The target `current` and each key in `candidates` name separate traces. A case with
`subjectReach` or `subjectDefaults` uses a `mark` target with that override. The target
defaults to `{"path":[[0,0,0]]}`. The query defaults to one cell at the origin.

The declaration defaults to `{"path":"POSITIONS"}` for geometry and `[0,0,0]` for
horizontal, up and down reach. Null geometry omits the declaration. `distances`
lists integer contributions, `lists` lists integer lists, and `zero` identifies
optional lists with zero contribution when omitted. `defaults` gives registered
member defaults. `inherits` maps members to optional integer settings of group
`style`. The settings have `settingDefaults` and `settings` for defaults and written
values. Missing maps and lists are empty.

`style`, `anchor` and `link` are optional element references. `supports` holds
a list of references. `parts` holds records with an optional `link` reference.
Every named element exists outside the queried kind. `reads` lists digest reads.
`covered` lists the references the place declaration covers. Cases with malformed
values exercise projection on a supplied binding independently of design admission.
The reference classification applies to each reference member of the kind.

The expected `answer` and `replay` give ordered peer names. Give each candidate a
fixed own digest and change it on a written member edit. `after` replaces the named
inputs in full. `state` compares this question alone. For `curve`, a trace's center
can leave its segments by at most the sum of the listed distances, and its outer
edge by another `span` plus one. The nearest segment is nine cells from the subject.
The two reaches are two and seven. With the radii omitted or empty they are two
and two. A curve without a proven bound uses the unknown-place case. In
`all-references-covered` the four traces use the same style. Replay with
the three reference classifications withdrawn makes every place unknown.
In `point-and-approaches` the point stays fixed, but the style and the
named supports can enlarge the footprint independently. Classifying the
style as covered leaves the supports unbounded.

### Unresolved distances and references

R-PEERNEAR-4, R-PEERNEAR-9 and R-PEERNEAR-11. In addition to the JSONL cases, use
a singleton path at X = 40, omitted integer `span` inheriting `wide` from the
`style` group, zero fixed reach and a query at X = 0 with zero reach. The owner's
setting defaults to 3 and its block writes 7. A known place has the stated reach
and misses the query. An unknown place matches, even for a query with no boxes.

| Change in the supplied binding | Expected reach |
|---|---|
| No change | 7 |
| Remove the block | 3 |
| A second used component declares the same group with a different setting | Unknown |
| A second unused component declares the same group | 7 |
| Only the other component uses the group and writes 9 | 3 |
| A second block claims the same group | Unknown |
| The owner has two groups or the setting has the wrong type | Unknown |
| The written setting is negative or unreadable | Unknown |
| The member itself gives 1 despite an ambiguous group | 1 |

Keep the geometry and use a constant reach of zero for the reference controls.
An omitted optional record reference and an empty records list leave the place
known. A present record reference, a nonempty uncovered reference list or an
omitted top-level reference with a default makes it unknown. A covered top-level
reference still leaves a record reference uncovered. These cases are independent
of the declared digest reads.

## Registration and API

R-PEERNEAR-2, R-PEERNEAR-9, R-PEERNEAR-11 and R-PEERNEAR-12. Register the kind with
`Registry.elementKind(ElementKind, PeerPlace)`. The default method on an older registry
implementation registers the kind alone. The Engine retains the bound separately from
the lowerer and presentation. A plain registration omits it.

Construct `PeerPlace` with geometry names, horizontal, up and down constants, distance
names, the optional distance lists that count as zero when omitted, and covered reference
names, in that order. All four lists are immutable copies in declaration order. Reject
null lists or entries with `NullPointerException`. Reject empty geometry, repetitions,
overlapping roles, negative constants or a zero rule outside the distances with
`IllegalArgumentException`. The registry checks declared types and optionality after
the existing member and feature checks. A mismatch gives `AE8014 invalid_peer_place`
for the kind, and the load registers nothing.

An optional `peerPlace` on the retained kind holds exactly these keys. Each typed pair
must agree with the corresponding member in the retained shape. A geometry pair of type
`INTEGERS` declares a point. A distance pair of that type declares a list. A zero rule
must name an optional list among the distances.

~~~json
{"geometry":[["path","POSITIONS"],["pad","BOX"],["point","INTEGERS"]],"reach":[1,2,3],"distances":[["span","INTEGER"],["list","INTEGERS"]],"omittedAsZero":["list"],"coveredReferences":[["anchor","ELEMENT"],["supports","ELEMENTS"]]}
~~~

Restore rejects a malformed declaration, including a missing or extra key, a wrong row
length, a changed type in a pair or the shape, or a bad name. No declaration gives the
same retained bytes as before.

Start with a kind with a `POSITIONS` path, a `BOX` pad, an optional `INTEGERS`
point, an optional `INTEGERS` list, an optional integer span, a number, an element
reference and an element list. Register geometry path, pad and point, distances
span and list, zero on list, covered reference and list of references, constants
1, 2 and 3. The declaration registers. Reopen the retained binding and get every
role and constant back. Reopening a binding without a declaration gives unknown.

| Requirements | Change one input at a time | Expected |
|---|---|---|
| R-PEERNEAR-2, R-PEERNEAR-12 | Remove the declaration | Registers. All candidates match |
| R-PEERNEAR-2, R-PEERNEAR-12 | Empty geometry, repeated or missing name in any role, negative constant on any axis | Reject each declaration and its equivalent retained binding |
| R-PEERNEAR-9, R-PEERNEAR-12 | Number for distance, span for geometry, point for both geometry and distance, reference for zero, required list for zero, geometry member for covered reference | Reject each declaration and its equivalent retained binding |
| R-PEERNEAR-1 | Ask for trace at the origin with the target, library peer `a`, site peer `b` and a same-name kind of a second component there | Give `a,b` in that order, with the same read results and refusals as the [peer members cases](../solver-peers/members/cases.jsonl). Mutation throws `UnsupportedOperationException` |
| R-PEERNEAR-12 | Load an extension compiled with the previous public constructors, which uses only `peers` and has no eligible omissions | Registers without a place and gives the same full answer and file bytes |
| R-PEERNEAR-1 | Null kind, boxes or entry, then unknown or foreign kind | Three `NullPointerException` and two `IllegalArgumentException` outcomes. Save no query |
| R-PEERNEAR-13 | Pass a named element, an invented view or one from a previous job as the subject | Three `IllegalArgumentException` outcomes. Save no additional query |

## Canonical observations

The direct queries are default methods on `Problem`. An implementation lacking a
query refuses it with `UnsupportedOperationException` after checking null arguments.
The engine counts one candidate per distinct nearby or membership question and one
lookup per distinct kind and name. Repeated calls return the recorded result. Only
returned views extend the scope of reads. A membership answer or a miss grants none.

In a file with several peer observations, all component IDs must agree. A mismatch
is invalid. A new element of a queried kind is refused even if it would fall outside
every saved box. Repeating an existing element and kind remains a no-op.

Let `p` be the single cell at the origin, `q` the cell at X = 1 and `r` the cell at
Y = 1. Set the target's reach to zero. Traces `a` and `b` stand at `q` and `p`,
with own digests `A` and `B` of 64 lowercase `a` and `b` characters respectively.
Call `peersNear` for trace with `[r,q,p,q]`, `[p]`, `[]`, `[p,q,r]`, then ask
`peers(trace)`. R-PEERNEAR-1, R-PEERNEAR-5 and R-PEERNEAR-15 require

~~~text
peersNear = ["fixture.near",[["trace",[],[]],["trace",[p],[["b",B]]],["trace",[p,q,r],[["a",A],["b",B]]]]]
peers = ["fixture.near",[["trace",[["a",A],["b",B]]]]]
~~~

Count six comparisons at capture and six on each replay. Changing only the solved
bytes or kit of `a` keeps the observation current. Changing its own digest, removing
either peer, replacing the solver component or unregistering `trace` makes it stale.
Moving the saved file to the name `a` makes it stale. R-PEERNEAR-7.

R-PEERNEAR-6 and R-PEERNEAR-14. Change one item in the saved context above at a time.
Use the following replacements. Each gives `AE3005 invalid` before any replay.

| Input | Replacement |
|---|---|
| Component or kind | `"Bad"` |
| Queries | `[]`, repeat the first row, reverse the rows, or append an extra value to the last row |
| Boxes | Repeat `p`, reverse `[p,q,r]`, use `[[1,0,0],[0,0,0]]`, or use a coordinate of 9223372036854775808 |
| Peers | Repeat `a`, reverse `a,b`, use name `"2"`, or replace `A` with 63 lowercase `a` or 64 uppercase `A` |
| Neighborhoods | Add a row for `c` with no path from a direct answer, or repeat the row for `a` in `around-a` |

## Distant peers and a vacated place

R-PEERNEAR-16 and R-PEERNEAR-17. The target `b` is a trace. The library gives
trace `a` and the design gives trace `z`, both far away. The design also gives
mark `m` and a trace `outside` of another component. Ask for trace names twice,
then look up `a`, `b`, `m`, `outside` and `lost` as traces. Only `a` returns a
view. Its file, kit and digest through a reference are unavailable as for
`peers`. Asking around that view is allowed. A name alone grants no such view.
With `A` as above, save

~~~text
peerNames = ["fixture.near",[["trace",["a","z"]]]]
peerByName = ["fixture.near",[["trace","a",A],["trace","b",null],["trace","lost",null],["trace","m",null],["trace","outside",null]]]
~~~

Count two membership comparisons and five lookups at capture and replay.
Moving `z` or changing its digest leaves both questions current. Changing
`a`'s digest stales only the lookup. Removing `a`, renaming it or changing
its kind stales both. Adding trace `lost` stales both. With only the target
present, save an empty membership answer and a null lookup for `lost`.
Adding `lost` stales each observation independently. Null arguments and
unknown or foreign kinds give the same refusals as R-PEERNEAR-1. In each
saved field, repeat a row. Reverse the membership names `a,z` or add a
digest to a membership name. In the lookup reverse the rows or replace
a digest with an empty string. Each is invalid.
An empty membership or a failed lookup for `lost` still forbids a new trace,
including a new trace of a different name. A new mark is allowed.

Use a separate design with active traces `a` and `b`. The original at P
`[0,64,0]` is dirt. The accepted catalog has `a` as keeper and writer of
stone there. Move `a` to Q `[100,64,0]` while `b` stays at X = 200. Accept
the first solve of `a`, then move `b` to P.
Use zero reach and the same stone witness at P throughout the unapplied
handover. Ask for trace names, for the recorded keeper or writer by name,
and around the current and vacated footprints. Each query excludes its
target. The history checks and decisions belong to the fixture solver.

| Step | Expected evidence and decision |
|---|---|
| Solve `a` after the move | No peer at Q or old P. Retain the original and record a pending restoration to dirt. The keeper is `a` and there is no current writer at P. |
| Solve `b` before applying the restoration | No nearby `a`. Membership and the lookup still find `a` at Q. Check the stone witness, put brick at P and keep dirt as original. Keeper `a`, writer `b`. Only the keeper claims the original. |
| Solve `a` again and repeat both | The empty answer at P now finds `b` and makes `a` stale. Withdraw the restoration and hold the dirt claim. Only `b` writes at P. Repeating with the same inputs keeps that decision and the same keeper and writer. |
| Move `b` away instead | The query at P is empty. A lookup of the recorded writer still finds `b` with a new digest. Keep the earlier target until `b` solves and its accepted footprint proves withdrawal. Then solve `a` to restore dirt. Deleting the active writer instead stops the check. |
| Delete active `a` instead | Membership loses `a` and its lookup becomes empty. The history check stops and names the missing keeper. A distant but present `a` never gives this stop. |
| Withdraw `a` by its removal flag, with `b` still at P | Keep `a` present through the handover. Both choose the accepted winner `b` as successor. Transfer the dirt claim to `b`, which remains the sole writer. After withdrawal and settlement, drop `a` only with an empty footprint and no outstanding keeper, writer or successor duty. |
| Withdraw the last writer | With P vacant, the keeper restores dirt once. Repeating the settled withdrawal gives no second restoration. |

Run the move, withdrawal and deletion alternatives from separate copies. A store
change alone need not start a new solve. Explicitly repeat the keeper's solve
after the writer's accepted change. A solver that needs a whole type digest
to verify a historical row must ask for it, even when a partial projection
would suffice for geometry.

## A neighbor's shape

R-PEERNEAR-13, R-PEERNEAR-14 and R-PEERNEAR-15. Three traces have zero reach and
one segment each along X at Y = Z = 0. Trace `a` spans 0 through 4, `b` spans
4 through 8, and `c` spans 8 through 12. Their written widths are 7, 7 and 3.
The fixture shape is the smallest width among the subject and its immediate
neighbors. Width is a scalar stored at the meeting point, with no geometric
extent in this fixture. The solver for `a` saves the shape of `b` there.

| Question | Raw X interval | Saved names | After changing only the width of `c` to 5 |
|---|---|---|---|
| Around `a` for trace | 0 through 4 | `b` | `b` with the same digest |
| Around returned `b` for trace | 4 through 8 | `a,c` | `a,c` with a new digest for `c` |

The answer changes from 3 to 5. The second row makes `a` stale. Count four
comparisons at capture and four at replay.

For the solve-afresh test, start again with all three widths at 7. Change only
`c` to 5. Compare the saved payload for `a`, the stale list and a fresh solve
against an independent reference. The reference takes `a` and all traces from
`peers(trace)`, finds the segment meeting `a` at X = 4, then finds every
segment meeting that segment by inclusive interval intersection. It takes
the minimum of those widths and the width of `b`. It returns 7 before the
edit and 5 after it. Within each variant, use the same frozen design and
accepted files for both fresh solves, without accepting any new offers.

| Solver or saved file | Replay for `a` | Fresh narrow result | Fresh reference result |
|---|---|---|---|
| Both questions recorded | Stale | 5 | 5 |
| Faulty solver asking only around `a` | Current, still 7 | 7 | 5 |
| Correct solver with the second observation removed from its saved context | Current, still 7 | 5 | 5 |

The test must flag `a` in both faulty cases. In the second row, a fresh run
of the same faulty solver misses the third segment too. In the third row,
remove the entire `peerNeighborhoods` field and update the context length,
leaving the payload intact. Comparing only the fresh narrow result with the
saved payload catches this third case.

Move `c` to 20 through 24 instead. The second row becomes `a` and the shape
becomes 7. Move it back and the row again includes `c`. Give `b` an uncovered
reference instead. Its neighborhood now records null boxes and both other traces.
With a fourth trace at X = 50, that row includes the fourth trace too. Ask around
returned `c` for trace, then around `b` again. The row around `c` holds `b`
alone and the repeated row adds no work. No query creates a solve cycle.

## Real taper and vertical extent

R-PEERNEAR-2, R-PEERNEAR-9, R-PEERNEAR-13 and R-PEERNEAR-14. Use three
straight single-strip decks at Y = 64. B runs from X = 0 to 100 at Z = 0,
width 9. C continues from X = 100 to 140, width 3. A crosses at X = 70
from Z = -9 to 9, width 3. Use the full width plus two cells of horizontal
margin for each trace. A sees only B. Around B, A sees A and C. The taper
on B starts at the meeting with C and reaches full width 80 stations inward.
At A's crossing the inward distance is 30. Interpolate the half-width,
rounding to nearest with halves up.

| C width | Half-width at the meeting | B half-width at X = 70 | B offsets there |
|---|---|---|---|
| 3 | 1 | 2 | -2 through 2 |
| 5 | 2 | 3 | -3 through 3 |

Change only C's width to 5. A's first answer remains B. Its second answer
changes C's digest and makes A stale. The full search and the narrow solve
both find the two extra edge columns. Tapering narrows the bare deck, so
the declared width still covers it. An acute curve whose departure from
the segments has no proven bound uses `unbounded-curve`, even with a
radius list. The author must account for the swept band and rounding.

For the vertical control, a deck at Y = 64 can affect cells from 62 through
72, including a raised strip, a step and a rail at 72. Declare down 2 and
up 8. Ask with a point on the deck for a different kind with zero reach.
At the same X and Z, candidates at Y = 62 and 72 match, while 61 and 73
do not. An up distance of four for clearance alone would miss the rail.
If the author cannot guarantee the full range, leave the place unknown.

## Projection through a peer

R-PEERNEAR-11 and R-PEERNEAR-18. Use ASS-591 `solve-conditions`
R-LINK-1, R-LINK-2 and R-LINK-4 with its `peer-type` case. The returned
peer `under` has an optional style reference defaulting to `low`. Its
style kind has no place. The solver of `main` projects only the style's
`height`, the strip's rise. The ordinary outgoing question has no guard.
Cover the style reference by a bound that accounts for every legal rise.

At a shared column, `under` has deck Y = 64 and `main` has deck Y = 69.
Four empty cells are required. With `low.height` zero, the empty cells
are 65 through 68 and 69 suffices. Change only `low.height` to one.
The lower surface now reaches 65. The upper deck must reach 70 to leave
66 through 69 empty. Both line digests and the nearby answer stay fixed.
The projection makes `main` stale. A distant third line uses `spare`
and stays current. Changing only `spare.height` from 7 to 8 leaves
`main` current. Writing the default reference explicitly changes its
source. Repeat with a meeting's type reference and a projected corner
size instead of height. The meeting can remain broad while the style
read stays narrow.

For the history check, use an explicit `under.style = low`. Read the name
from the returned peer and call `peer(profile, low)` in the same component.
Compare the returned type's own digest with the accepted row's type digest.
They agree initially. After the rise changes to one, the comparison fails
and the lookup makes the reader stale. Changing only a different written
member of `low` leaves the height projection current but changes the
lookup. The only type observation from this lookup names `low`. Changing
`spare` alone leaves it current. File and kit reads and a digest through
another reference are refused on the returned type.

For the ambiguous meeting control use a point at X = 0 and two approaches
that share X = 0 through 80. The type can extend the outline from X = 80
to X = 84. A line at X = 83 meets the extended outline only. The meeting's
approach and type references are uncovered. Its answer includes the line
both times, and the projected type edit makes the reader stale. A point
alone would miss the line. Leave the meeting unknown until a bound covers
the whole connected contact and all permitted extensions.

## Questions about a proposed move

R-PEERNEAR-8, R-PEERNEAR-13, R-PEERNEAR-14 and R-PEERNEAR-19. Use
ASS-591 `solve-conditions` R-VIEW-1 and R-VIEW-2 with its
`moved-contact`, `new-contact` and `different-edit` cases. Each line
has three X coordinates at Y = 1, Z = 0 and zero reach. The initial
lines are `a` at 0, 2, 4, `b` at 3, 4, 5 and `c` at 7, 8, 9.
The target `a` reads a current plan. The kind declares this reference
covered under R-PEERNEAR-11. Only the written line and declared reach,
or those of the exact proposed view, determine place. The plan alone
cannot move or enlarge it. The proposed Members edit copies a line and
changes the radius from zero to one. Here radius is a scalar in the own
digest. Ask around the proposed `a`, then around returned `b`.

| Case | Raw X intervals of proposed `a` | First answer | Around `b` |
|---|---|---|---|
| `moved-contact` | 0 through 3, 3 through 5 | `b` | `a` with edited digest |
| `new-contact` | 0 through 4, 4 through 7 | `b,c` | `a` with edited digest |

With the reference covered, the original query gives only `b` and the
original neighborhood of `b` includes the old digest of `a`. Both proposed
cases count four comparisons in each pass. Check the raw boxes, answers and
edited digest at offer, acceptance and replay. The exact edit passes
and replay is current. In `different-edit` change the radius to two
or omit the edit. Each fails before an offer. Moving `c` to 8, 9, 10
between offer and acceptance of `new-contact` refuses the set.

For the uncovered control, remove only the coverage declaration for the
plan reference. The place of `a` is unknown. Its original query gives
both `b` and `c` even before the move.

For a reach control, keep the proposed line of `moved-contact` and
declare radius as a horizontal distance for the kind. Give `b` and
`c` radius zero. Place `c` at 6, 7, 8. With the proposed raw boxes
0 through 3 and 3 through 5, the edited reach of one brings in `c`.
The old reach of zero would miss it. A reference that can replace the
line stays uncovered until the component can prove the edited place.
An unknown place gives the broad answer.
An ordinary query followed by `digestWith` cannot silently replace
the original answer with either proposed one.

## Solving and replay

In the four-trace and 200-trace fixtures, each solver saves its own digest
followed by the names of its matches. The lowerer compares the saved digest
with the current own digest and refuses with `stale_solution` on a mismatch.
This gives `AE3005 stale` even when the edited trace's peer answer stays
identical, including the isolated move below.

R-PEERNEAR-7, R-PEERNEAR-11 and R-PEERNEAR-15. Four traces lie on X at Y = Z = 0.
`west` spans 0 through 4, `lane` 4 through 8, `far` 30 through 34 and `island`
60 through 64. Each names the same style by a digest read. Each asks for traces
with its own segment and zero reach. Move `far` to 34 through 38. Compare two
independent registrations with the same geometry, type and read declarations.

| Style reference | Answers before and after the move | Stale traces |
|---|---|---|
| Uncovered | Each gives the other three | `far,island,lane,west` |
| Covered by the declared envelope | `west` gives `lane`, `lane` gives `west`, both others give empty answers | `far` |

Both registrations count twelve comparisons on full replay. Replay uses
`far`'s saved box `[[30,0,0],[34,0,0]]` and gives the same answer for `far`.
The lowerer detects the changed own digest. The fresh solve records
`[[34,0,0],[38,0,0]]`, changing `far`'s context in both registrations.

The uncovered case starts four solves. Only `far` changes payload. All four
contexts change because the other three record `far`'s new digest. The covered
case starts one solve. Only `far` changes payload and context. All started
solves change their complete files. Both settle on the next run.

R-PEERNEAR-5, R-PEERNEAR-7, R-PEERNEAR-8 and R-PEERNEAR-15. Start with a trace
at the origin and no peers. Its empty answer survives a compile. A proposed new
trace at X = 80 fails even with empty query boxes. A new mark there succeeds.
Repeat an existing trace's name and kind alongside a new mark. Only the mark
is added. An edit that increases the target's reach to meet a previously excluded
trace fails before an offer, even with `digestWith`. Accept a change to an
existing peer's own members in a separate solve and the target goes stale.
Solving the peer again without changing those members leaves the target current.
Repeat the new-trace refusal with a query around a returned peer.

Each of 200 traces numbered 0 through 199 stands at X = four times its number.
Each asks with its own single cell. Give each a horizontal integer contribution
of two. The first run starts 200 solves and saves 398 peer rows. One full replay
counts 39,800 comparisons. Change only the contribution of trace 100 to ten.
Exactly 97 through 103 are stale. The next run starts seven solves and the
following run starts zero. With a constant reach of two instead, a change to
an unrelated written member of trace 100 makes only 99, 100 and 101 stale.
The two edits start seven and three solves. In both runs, traces 99 and 101
retain their payloads because the names of their matches stay the same.
The width edit changes all seven contexts. The unrelated edit changes
only the contexts of 99 and 101 and only the payload of 100. All seven
and all three complete files change respectively. Compare both counts
separately.

## Independent full search

In [networks.jsonl](networks.jsonl) generate traces in index order. Start at the
positive seed. For each draw multiply the state by 48271 and take the remainder
modulo 2147483647. A draw in `[0,n)` gives the new state modulo `n`. Draw X and Z
in `[0,span)`, Y in `[0,levels)`, then two offsets in `[-step,step]` by drawing in
`[0,2*step+1)` and subtracting `step`. The path is
`(x,y,z), (x+dx,y,z), (x+dx,y,z+dz)`. Draw the width in `[0,small)` and add one.
At indices divisible by `every`, replace it with `wide` after the draw.

Each trace asks with one raw box per segment. Width contributes its full value.
Compare every ordered pair of different traces against an independent search over
the two axis-aligned segments of each. The closest X and Z intervals must each be
at most the sum of the two widths apart, and the Y separation at most up plus
down, for the same pair of segments. Compare the exact contacts before and after
replacing the width of index `change` with `newWidth`. Count directed contacts,
changed contact pairs and stale observers, including the changed trace and all
that see its new digest. Each complete pass counts the given comparisons and
misses zero contacts. R-PEERNEAR-4, R-PEERNEAR-9, R-PEERNEAR-10, R-PEERNEAR-15.

## Inheritance

In [inheritance.jsonl](inheritance.jsonl) the target `a` has optional `width`
of type `INTEGER` unless overridden. The component and group default to
`fixture.near` and `style`. Declare both settings `small` and `large` as optional
of the same type. `binding` names the inherited setting. Null means no binding.
Use `settings` for written values and `defaults` for the registered defaults.
The `after` fields replace their corresponding inputs. In record cases the
input `path` identifies the declaration. Read the listed zero-based indexes
in order and insert each observed index before the field name in the saved
path. `out-of-range` means the requested record no longer exists. Otherwise
read the member once unless `reads` is empty. A null answer means a caught
refusal. A null `saved` means the field is absent, while an empty list is present.

Run each lookup on the target, through a direct reference from `b`, and on a
peer returned by each of the two peer queries. In `named-component` use only
the direct reference, with the same setting names under a different component
on `b`. The returned values and rows identify `a` in all cases. For the record
case repeat a read of one omitted field among two differently named records
members with the same field name. Save two different paths, in path order.
For `one-field-written` and `omission-moved`, run the target and named reader
separately. Neither reads its own digest or checks the named element's digest.
Use a lowerer that accepts both payloads. Only index 2 was read. Both readers
must be stale even though index 1 is still omitted or has become omitted.
For `record-removed`, replay makes both stale before a fresh worker can
attempt the now out-of-range read. The removed index was valid at capture.

R-INHERIT-1 through R-INHERIT-3. In the redirect cases with unchanged settings
and own digests, solve `a` reading its own width and `b` reading `a` as a peer.
Both save 3. Replace only the registered binding. Both are stale, both explicit
and stale solves give 17, and the next stale run starts zero jobs. With equal
values the same two jobs run, each with unchanged payload and a different
source. A control element writing its own width and exposing no other eligible
slot stays current. Changing the written setting itself still follows the
existing group rules. A direct setting lookup alone has no inheritance row.

R-INHERIT-2 and R-INHERIT-3. In the saved row of `redirect-written`, replace
the path with `["a"]`, the source with `["fixture.near","small"]`, the type
with `"BOX"`, the value with `"3"`, or the source alone with null. Repeat the
row, reverse two distinct rows, use `[4,2]` for the fraction or `-1` for the
choice. Each is invalid. For `record-field` remove the index, move it after
the field, append another index, or replace it with `-1`, `2147483648`,
`"2"`, `null` or `1.5`. Reverse the two rows, or repeat the same index and
field with a different source. Each is invalid. In `numeric-order`, place
index 10 before index 2 and expect invalid. A currently missing declaration,
a lost direct reference, a missing peer or a written replacement of the
omitted slot instead makes the valid original stale.

## Old and new files

[files.jsonl](files.jsonl) gives exact canonical contexts and byte lengths.
Frame each as ASCII `AEJOBDAT`, byte 1, four big-endian unsigned length bytes,
the context in UTF-8 and payload hex `0041454a4f42444154ff`. The `unchanged`
case must give the exact [standalone envelope](../solve/envelope.hex).
The old reader is the version 1 reader before these additions. Both readers
use the same binding and compatible component. The target is `a`, of kind
`mark`, with a solved member `route`. It stands at the origin. The trace
kind is registered and empty. In `around-a` and `named-peer` the target is `current` and
the only trace is `a` at the origin, with the stated digest.

Where the group is present, `a` has optional integer width inheriting
`small`, omitted except in `legacy-written` where it is written as 8.
The old files share their context bytes. The lowerer accepts the payload
independently of width. For `legacy-omission` accept the new solve and
compare against `inherited-only` if the solver reads width, or
`empty-evidence` if it does not. Each settles on the next run.

R-INHERIT-4 and R-INHERIT-6. Build a site with the old Engine and a solved
element with an omitted inherited width. Use a lowerer that writes a block
and retain the completed build, its ownership and the resulting snapshot.
Keep the design, settings, component, registry and snapshot fixed. Upgrade
only the Engine. Require one stale job for the old file. Accept the new
answer and check that its payload is identical and its context records
the binding. The next stale run starts zero jobs. Plan against the built
site and require a successful plan with zero block writes, including clears.

R-INHERIT-4 and R-INHERIT-5. Repeat migration with the omission on a named
element, on a recorded peer and on a field of one existing record. Each
is stale once. A file with only written fields, an empty list, a distant
excluded peer with an omission or an unrelated element with an omission
stays current. Check byte identity for both `peers(kind)` alone and no
peer queries on a site without eligible omissions.

R-INHERIT-5 and R-INHERIT-6. For each old-reader refusal, the earlier CLI
at `f2224567` exits 0 from `ae plan` and writes a blocked plan with
`AE3005 invalid`. Both CLI solve commands refuse with zero starts and
leave the file byte for byte intact. Reopen the original file with the new
reader and get the stated result. On a separate copy, start a served job
with the earlier Engine and a solver that ignores history. The replacement
offer carries the newer file's fingerprint as `previousFingerprint`.
Discard the offer. For a served client, follow the backup and removal
steps before starting a job. With a backup and compatible components,
remove the newer file and solve with the older Engine. A reviewed legacy
answer is available again only after accepting the new offer. Apply the
release note order to the redirect cases. If the old binding has already
been removed, an explicit solve of both readers must precede planning.
