# Fixture inputs

Each row starts from a fresh site. All named components are in use unless the case says otherwise.
All captures are complete and all ordinary guards pass unless the row changes them.
Unmentioned design, solved files and stores stay byte identical. On refusal compare the whole
site to its state just before the
attempt, including any intervening change. `starts` lists solver calls, in order. An empty
list means the target solver was never called. `pending` lists the next stale run's jobs.
Unless given, a successful offer is accepted. Run single jobs both by name and through
`ae/job/start`. A batch uses `ae solve --stale`.

## Links and coverage

The solver of `test.line` requires `test.cover`. It solves the element `main`, a line of stations
0 through 12 at positions `[station,1,0]`. Its two gaps are 2 through 4 and 8 through 10,
inclusive. The solver asks for `test.cover` kinds `cap` and `sleeve` through `on` (optional
ELEMENT), projecting `from`, `to` (optional INTEGER), `from_at`, `to_at` (optional INTEGERS)
and `across` (optional ELEMENTS). Both kinds have an unrequested integer `width` and a solved
member. Both read the named line's digest. A cap also reads the digests of the lines in
`across`. A separate kind `clips` has an ELEMENTS member `on`. The unrelated component
`test.other` also declares `cap`. In `scope` it has a cap `foreign` with `on = main`. The solver
cannot query that component. An answer under a kind gives rows in the order name, on,
from, to, from_at, to_at, across, with null for omitted members.

In `gaps`, `other.ae` holds a hand-written cap `oak` with `on = main`, `from = 2`, `to = 4` and
`width = 9`. The solver asks for peers of its own line kind to find crossings. The line
`under`, when present, crosses only station 3 one block lower. The solver warns when a covering
element omits that line from `across`. It proposes a sleeve `east` in `covers.ae` for the second
gap when it is uncovered, with `on = main`, `from_at = [8,1,0]` and `to_at = [10,1,0]`. It
predicts `east` as the sole addition to the sleeve answer. The solution records its own digest
and the covered intervals, including any proposed additions.
Only the fixture solver interprets intervals and crossings. It leaves a gap without a cover
open if it has no proposal for that gap. A first solve of `main` leaves `oak` and `east` pending.

`settled` is the result of accepting `gaps` and solving both covers. Its two saved answers are
the `cap` row for `oak` and the `sleeve` row for `east`, including all omitted members. A
`change` happens after acceptance and before compile. An `intervene` action happens after
preview and before accepting the original offer. A `delta` replaces the solver's predicted
addition names. The solver leaves `oak` alone in every case.

The `scope` case includes the line `under` and the locked library `lib.ae`. The `default-link`
case first accepts the solution with `oak.on` omitted. In `old-query-bans` the extra query runs
alongside the two normal questions. For the peer query the solver belongs to `test.cover` and
solves `main` without asking for line peers. Both alternatives attempt the same addition.

In `peer-cover`, solve `under` after it arrives. Its line peer query returns `main`. Ask for
caps through `on` for both subjects. The cap `oak` names only `main` and omits `under` from
`across`. Check the crossing against both answers. In `either-host`, `clips` element `pair`
has `on = [main, under, main]`. In `two-additions`, start with neither gap covered and propose
two sleeves on `main`, `west` from 2 to 4 and `east` from 8 to 10, using integer endpoints.

In `peer-type`, `main` asks about its returned line peer `under`. Follow its `style` to
`test.line` kind `profile` and project only `height`. The optional ELEMENT defaults to
`low`. The other profile is `spare`. Neither is a line. In `outgoing-list` and `outgoing-empty`
use an ELEMENTS member instead, with no default. The rows give profile names in reference
order. These fixtures ask only the indicated outgoing question and the peer query that
supplies its subject.

## Names and reports

The solver of `test.frame` element `rack` can add `pin` elements of its own component. A pin has
optional ELEMENT `on` and optional open NAME `slot`. The proposal `new` is `pin new` with
`on = rack` and `slot = top`. The other frame is `aside`. Each tuple in `pins` gives name, on
and slot, with null for an omitted value. The solver saves its geometry and the names it
proposed in its payload. A successful proposal of `new` adds that name to its history. A
declined offer leaves the previous history untouched. In a batch an independent job `alpha`
runs before `rack` and offers a solved file and store write. The rack also offers a store write.

In report cases the previous history is `old` for slot `side`. Ask for `old` with that key and the
reference `on = rack`. The solver always proposes `new` once, with a fresh name. Compare to the
same run without the report. The report must appear in the review, while the proposed geometry,
history, stores and edits are identical. After acceptance the solver never proposes `old` again.
For `later-deletion` solve `rack` again explicitly after deleting `new`. Its history still
contains both names and it proposes neither.

Where `defaultOn` is given, the declaration supplies that reference for an omitted `on`.
In `report-only` the solver only reports `old`, with no proposal of `new`, and offers its
unchanged payload. Detach `old` after preview in a separate file. Compare to the same run
without a report. In `fresh` and `exact` the only condition is on creation.

For `unused-names` and `exhausted`, a locked library holds `one`, a kernel block holds `two`,
and the earlier job `alpha` adds `three`. The rack asks in the given order and adds a pin for
each selection. For the races, use only the listed names in an ordinary file and change it
after preview.

The `two-requests` cases start with `rack` asking for slots `side` and `top`. In one job
it proposes pins `left` and `right` with those keys and `on = rack`, clears its requests,
records both names in its history and replaces its store. The only conditions are the two
keyed assertions. In the collision case `alpha` has already staged its own store and solved
file. A separate file gains `pin manual` with `on = rack` and `slot = top` after preview.
In `late-collision` the independent job `z` stages that pin after `rack` instead.
For `integer-key` use an INTEGER slot and a request for 3. For `unkeyed` require absence
of all pins through `on`, with both additions predicted together.

## Current inputs

The `guide` kind has a solved member `line`. Its solver writes payload `0100` in hex for the
setting `side = right`, or `0101` for `side = left`, and observes the block at `[1,1,1]`.
The lowerer accepts the matching payload and refuses a mismatch with `stale_solution`.
The `copy` kind reads the digest of `source` (ELEMENT) and requires its `line`. Element
`copy` names `guide` and also declares `line`. Its solver copies only the first two bytes of
the source payload and proposes the second byte as its own integer `offset`, initially 0.
This also applies to `tip` when it names `copy`. The initial guide payload and copy prefix
are both `0100` with stone at the observed position. Unless named, there are no other elements.

The copy payload starts with that two-byte prefix. Append the target's 32-byte digest from
`Problem.digestWith` using the proposed offset edits, or `Element.digest()` without edits.
Then append one 32-byte `digestOf` per resolved reference in declaration and list order.
The lowerer checks the saved digests against the edited design. The unmarked control uses the
same payload format. An omitted optional reference without a default adds no source digest.

`change` is the only difference from that capture. The cell change replaces stone with air,
leaving the design, settings and solved bytes unchanged. In a batch `guide` solves before
`copy`. A later `z` job that adds a note makes `guide` stale only in the case that makes
`guide` observe the notes by `peers(note)`. The note kind has no solved member. For
`later-edit`, `z` is pending independently. For `rebound`, `spare` is another current guide.
For `list-input`, replace `source` with an ELEMENTS member and mark every entry. The second
element `spare` lacks its required file. For `default-input` the optional member defaults to
`guide`, which lacks its file.

For `ownership`, the guide also asks for builders at `[1,1,1]`. The accepted answer names
the independent element `base` as primary owner. Remove its live index record, keeping the
stone, snapshot, design and solved bytes unchanged. The new answer is empty.
For `optional-absent`, make `source` optional without a default. The solver returns its own
prefix `0100` and its own digest without copying or editing anything. For `pending-neighbor`,
a separate element `idle` asks for peers of kind `note`. Its saved answer is empty. The copy
job also proposes one `note`. Neither the guide nor the copy depends on `idle`. The note has
no solved member. For `preexisting-block` use the `list-input` site. The pending `spare` job
supplies a second solved member, leaving `line` absent. It was never current.

## Two followers

The `source` solver reads all its line peers as written, including `a` and `b`. Its own
integer `offset` changes from 0 to 1. Its lowerer checks its saved own digest and refuses
the old answer with `stale_solution`. The `owner` solver reads the digest of `source` and
publishes offsets 1 and 0 for `a` and `b` respectively. The owner's declared digest read
leaves it pending when `source` is stale. Each follower has `on = owner` with its own name
as a local NAME key and requires the current owner's plan through that digest read.
Initially both followers have offset 0. The independent `z`
is pending. The `tail` job requires `b` and is pending through it. Each lowerer checks its
declared digests. The owner and followers save the digests of their inputs even if their
geometry is unchanged. The initial plan has offsets 0 and 0. The change to `source` leaves
both followers pending through the owner. The owner is current in the staged site just before
`a` runs. Each follower takes its offset from the corresponding plan entry.

After `source` and `owner` solve, `a` copies 1. This changes the peer answer of `source`
and leaves `owner` waiting. `b` cannot use the old owner. On the next run the offset of
`source` still gives the same plan. Neither follower needs a member edit. For `first-additions`
start with no followers. The owner also creates `a` and `b` with offsets 1 and 0 under the
two keyed conditions on `owner`, with keys `a` and `b`, once only. Omit `tail` and `z` in
this variant. In `external-change` change the snapshot the source observed after preview,
before accepting the `two-followers` set.

## Proposed members

Use lines in one component, with zero reach and a `POSITIONS` member. A triple of X coordinates
gives three points at Y = 1, Z = 0. The target `a` reads a current plan and proposes its
line and radius together. The kind declares the plan reference covered under R-PEERNEAR-11.
Only the written line and reach, or those in the explicit proposed view, determine the place.
The plan alone can never move or enlarge it. Without that declaration the place of `a` is
unknown and its query includes both `b` and `c` even before the move.

The radius is an integer design value here. It changes the own
digest even with the same contact. Ask for nearby lines from the full proposed geometry,
then ask around the returned `b`. Record names and own digests. The target is excluded from
its own answer and included around `b` when it intersects. A separate line `c` is outside the
old target's boxes. In `different-edit`, use the `new-contact` view but change the proposed
radius or omit the member edits. Both attempts fail before an offer.

## Acceptance and compatibility

Use the guarded `gaps` offer, with a changed solved file, a new design file and a store
replacement. For a set include the independent earlier `alpha` job. A client must check both
single offers and sets. The old reader and client are the versions from before the addition.
Compare an unguarded solve with its result under the same capture on the earlier Engine.

For `mixed-set`, use three independent pending jobs in name order, each offering a solved
file. Only the named trigger asks for `test.cover` elements of kind `cap` through `on`, with no
matches and no additions. Its solver requires `test.cover`. Repeat with each trigger
position. Inspect every saved result and its matching stream entry. Try the entire set and
each individual job on fresh copies. Compare the final site against the original on refusal.
For `unreadable`, put an unsupported part in the previous solved file of the named job.
The solver ignores history. In the mixed set this is the ordinary job preceding the guarded
job. Check refusal before acceptance even when all ordinary fingerprints match. A CLI solve
may already refuse at admission. For the unguarded control use a served job alone.
