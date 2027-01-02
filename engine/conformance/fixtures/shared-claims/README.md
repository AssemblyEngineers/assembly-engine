# Shared claim fixtures

Cases for [separate assemblies and shared claims](../../../../contracts/shared-claims.md).
Use a fresh isolated world per case. These tables supply synthetic lowered
cells and expected observations. They need no live server or extension.

## Adding a second assembly

Create an empty world and inspect it before the first fetch. Expect an
empty feature list and the same files. Run `ae world add-assembly` with
`--preview`. Preview leaves every file untouched. Confirm the same
fingerprint and expect both headers, `shared_claims`, an empty protection
list and no invented ownership. Add a third assembly and check that the
feature list and existing headers stay unchanged.

Run `ae world drop-protections` for a present assembly and expect refusal.
Remove its directory and preview again. Confirm the displayed fingerprint
and check that only the absent assembly's protections are removed.

Repeat with a named protection whose box cannot be determined without
a snapshot or solved file. Expect refusal naming the protection and no
change. For a design error retain the original finding.

Publish a box at P, then edit the design to protect Q instead. Preview
shows the difference. After confirming, a sibling still cannot write P.
The original assembly's next plan replaces the previous boxes. The
server receives the replacement on apply.

Repeat with a nonempty history and damage an ownership chunk outside
the new assembly's bounds. Refuse before publishing the new header,
including when the current design no longer declares the owner.

## Deleting an element

Check the first addition preview for the change in deletion behavior.
Build one element at P in amber, with no other assembly ever claiming
P. Delete its declaration. Expect a separate take-out of one cell for
that element, restoring the original. Repeat with a registered take-out
and expect no AE5009 for the complete restoration. An equal handover
and a hidden release are not block removals.

Change P by hand after planning. Expect the live check to stop the
restoration and leave the changed block and the previous ownership in
place. Without the feature, deletion leaves standing blocks in place
under the ordinary release rule.

## Interrupted publication

For a shared publication, interrupt after the decision and after each
rename. Inspect at the world root. Expect `publish` at
`.ae-world/.protection-shares-pending` and `ae world settle`. Refuse a
new plan. Break the publishing design and settle from the sibling.
Compare the exact plan, coverage and combined protections with an
uninterrupted publication. Retry settlement. Repeat with a conflicting
pending index or an altered source and expect refusal before any move.

## Removing a published share

Publish amber with an unconditional box from [4,1,1] to [5,1,1] and
blue with an unconditional box at [4,1,1] in the same dimension.
Remove amber's folder. Preview amber and expect only [5,1,1] to lose
protection in both lists. Refuse a different confirmation name, a
restored amber header or a changed share record. Confirm the fresh
preview. Keep blue's box and all existing plan and coverage bytes.
Interrupt at each prefix of the two renames and settle as above.

## Inputs

Use this `world.ae` and `.ae-world/format.json` (canonical JSON without a
trailing newline).

```ae
world hall {
  format = 2
  language = 1
}
```

```json
{"features":["shared_claims"],"format":2,"world":"hall"}
```

Use this `amber/assembly.ae` and substitute `blue` for `amber` in
`blue/assembly.ae`.

```ae
assembly amber {
  dimension = "minecraft:overworld"
  bounds = {
    min = [0, 0, 0]
    max = [4095, 15, 15]
  }
}
```

Let P be [1, 1, 1], Q be [2, 1, 1] and R be [1, 2, 1]. Start with
`minecraft:stone` at P and Q and air at R. Use a fixed registry, complete
snapshot and identical settings in paired runs. The made-up kinds `dab`
and `pin` each set a single cell with one owner. Use these defaults.

| Element | Kind | Position | Standing | Content |
| --- | --- | --- | --- | --- |
| amber.a | dab | P | yielding earth | minecraft:dirt |
| blue.b | dab | P | structure | minecraft:gold_block |
| blue.c | pin | R | structure | minecraft:torch |

Use `test:soil` for yielding earth, `test:body` for structure and
a clear for air. The pin requires P as its support. Use only the listed
elements for each case. Unless stated otherwise they are finished. Compile
and solve each assembly separately. Plan and apply only the named assembly
at each step, with a fresh snapshot after each write. Use A, B and C for
the respective full element names above. A dash means an empty claim set.

## Ranking and removal

Use A and B. In each order compare the plan with both designs present.
The design winner is B throughout. Check the applied records after every
step, including the hidden set and the saved original at P.

| Order | Step | Visible content | Owner | Hidden | Writes at P |
| --- | --- | --- | --- | --- | --- |
| A then B | Apply A | dirt | A | - | 1 |
| A then B | Apply B | gold_block | B | A | 1 |
| B then A | Apply B | gold_block | B | - | 1 |
| B then A | Apply A | gold_block | B | A | 0 |
| Both | Remove B and apply blue | dirt | A | - | 1 |
| Both | Remove A and apply amber | stone | none | - | 1 |

Repeat through the second apply, then remove A first. Expect one index-only
receipt, B alone and gold_block. Removing B now restores stone. Repeat with
A an ownerless clear. Removing B must expose air claimed by A with null
owner. Removing A restores stone.
With A a gap, expect no A contribution and stone on removal of B.

After both applies, change A to yielding earth with `minecraft:granite`.
Apply amber with zero writes. Removing B must now expose granite. Roll
back the removal, then the update. Removing B again after restoring A's
design to dirt must expose dirt. Check the original stone throughout.

## Conflicts and handover

Change A to structure. Plan each assembly first in a fresh world. Both plans
block at P with AE4401 and ordered contenders `amber.a`, `blue.b`. Expect
both `yields amber { to = [blue] }` and `yields blue { to = [amber] }`. Neither
can apply. Repeat with B unfinished. A alone can apply. Finish B and repeat
the conflict check against the built A.

Append `yields amber { to = [blue] }` to `world.ae`. In both build orders
expect the ranking table, with AE4402 for A at P naming B. Reverse the
yield and expect A to win. Remove the yield after planning and refuse the
stale apply with AE4406 before a transaction. Reject self yields, missing
targets and the two opposite directions together with AE4400. Add a third
assembly `cyan` with a structure at P alongside A and B. With amber yielding
to blue and blue yielding to cyan, expect AE4401 for amber and cyan in
all six planning orders. No contender is set aside. Add cyan to amber's
targets and expect cyan to win with warnings for A and B.

For a local tie put structure A and a second structure `amber.d` in
`amber/dabs.ae`, with A at line 1 column 5 and d at line 8 column 5.
Both set P, A to dirt and d to granite. Apply amber, then blue with
amber yielding to blue. Check that both hidden places survive. Reverse
the two definitions without applying amber. Remove B and apply blue.
The intended winner is A. The restored winner is d with granite. Repeat
after deleting the amber file. Expect d again. With the two definitions
in different files, expect the ordinary local conflict.

With the original yield, give A and B the same gold_block. Apply A then B.
The second receipt confirms B with zero writes, keeps A hidden and preserves
stone. Remove B and confirm A with zero writes. Remove A and restore stone
with one write. Repeat in reverse build order and compare the final owner
before removal. In a separate run remove A and add a new same-content
`amber.d` at P in one plan with no B. Expect the same confirmation rule.

## Support and history

Use B and C with initial air at P. Plan C in blue with B instead in amber
as `amber.b`. Before the support is built, C blocks at R, naming P and
the required amber apply in AE4409.
Apply amber, then blue. The second request writes R and records P as a
support. Refuse rollback of the first receipt with the second receipt,
blue, P and the support cause. Removing B while C stands must also block.
Undo blue first, then amber. Expect air at R
and air at P. Repeat with both elements in blue, applied in separate
steps. Repeat with both added in one plan. Place P before R and undo R
before P.

Give C a condition allowing gold or dirt at P. With C already built, change
P from gold to dirt. Allow the change even if an edit to C's design now
requires gold. With only gold in C's applied condition, refuse the same
change even if today's design allows dirt. Repeat with an earlier receipt
that records only P. Keep an unchanged support, but refuse a change,
naming both assemblies and positions. Apply blue again to record C's
condition without writing R. Expect no change on the next identical
repeat. Undo the condition change and check that the earlier evidence
is restored exactly.

Use the B then A ranking run. Refuse rollback of B while the later
index-only A receipt survives. Expect AE4408 naming that receipt, amber,
P and the claim change. Undo A offline, then undo B. Expect stone and no owner.
Repeat with the later A receipt in blue as `blue.a`. For A then B,
undo B first and check that A and dirt return. Edit both designs before
undo and check that their bytes stay unchanged. A failed later apply or
one fully undone leaves no blocker. A later claim at P in another dimension
also leaves no blocker.

## Isolation and refusal

Move B to Q. Save amber's plan bytes and ID. Change only B's content,
refresh blue and plan amber again against the same snapshot. Compare all
plan files byte for byte, with zero amber solves. Expect the separate
coverage file for that ID to retain blue and its changed fingerprints
even though blue contributes no row. Apply with the old coverage file
and require refusal before a transaction. Replan outside the apply lock
and retry once with the same ID. Change blue again before the retry and
require refusal naming blue. Repeat with a missing coverage file, a
damaged file and a file naming another plan. Move B to P with
structure A and require a conflict. An earlier amber plan must now refuse
apply. Require the new plan to be shown for review if replanning changes
the ID. With a stale or missing solution for the overlap, require AE4403
naming blue and what to solve and start no blue solve. In the A then B ranking run,
remove the record of hidden A after both applies. Refuse removal and rollback of B
without writing, with AE4407.

Apply A at P and save the amber plan releasing A. In a second plan
extend A to Q and apply. Restore the saved plan's design inputs and
snapshot, leaving the extended ownership intact. Require AE4406 at Q
before any transaction or index change. Repeat with the added claim
hidden by an applied structure at Q, so even the visible snapshot can
stay identical. Repeat with a separate receipt touching only R and
expect the original release to remain valid.

Measure moving A from P to Q with no blue elements, then with 24 finished
dabs at [256 + 16i, 1, 1] for i from 0 through 23. Put each dab in its own
assembly named `far_0` through `far_23`, with bounds from [256 + 16i, 0, 0]
to [271 + 16i, 15, 15]. Keep these bounds disjoint from P and Q. Warm all
runs and alternate the move and its reverse. Require identical amber plans
for each direction.

For each direction count from plan entry through publication, then separately
from apply entry through the last preflight check. Include coverage checks
on cache hits. Count spatial queries, visited cell keys, candidate rows,
assembly headers, foreign design and result reads, history rows inspected,
lowerings and solves. Count every visit, including repeated visits. Exclude
setup and maintenance of the index before the move. Use the same fixed
snapshot and applied A for each paired plan. Require exactly 24 additional
header reads at each check, with zero distant design hashes, result reads,
cell visits, compiles or solves. Change a distant design and repeat. Add
ordinary files at `far_0/sub/world.ae` and `far_0/data/world.ae`. Count one
additional read of each for nested-world validation, with no other distant
design or data reads. Edit both as ordinary files and compare every plan
byte and the ID again. Replace either file with a world header and require
refusal. Restore the ordinary files. Delete
the spatial cache and compare plan bytes, findings and apply decisions again.
As a positive control move one distant dab to Q and extend its bounds to
include Q. Require its candidate to be visited and the earlier plan to
refuse apply. Repeat with a same-size edit and restored modification time
inside already overlapping bounds.

Repeat with distant applies in the receipt sequence. Count history files
separately from design reads. Require identical results on a second plan.
Check the reads and damage cases under [history selection](#history-selection).

## Coverage proof

Use [coverage.jsonl](coverage.jsonl) for the proof codec alone. The first
line supplies synthetic manifest members for identity and fingerprint
checks. It stands for an already checked plan with P as its only claim
row. The next two lines give the complete captured inventories for amber
and blue. The last line gives the exact bytes of
`.ae-world/plans/p-9c9ddb0e22b5d93f.coverage.json`. Omit line endings.
The input fingerprints use the literal UTF-8 strings `snapshot`,
`registry`, `claims`, `test`, `world hall`, `assembly amber` and `assembly blue`.
Blue has no row. The empty reserved arrays and the absent lock and tables
are part of the evidence. Each candidate's `absent_data` lists its
missing bindings table. The absent lock is checked independently.

Recompute each inventory fingerprint, the full manifest fingerprint and
the payload fingerprint separately. Refuse a missing proof, a link, a
noncanonical spelling, an unknown member, a changed fingerprint or a
different plan. With a recomputed payload fingerprint, omit blue, add a
candidate, duplicate P, remove P or change an identity field. Require
refusal against the independent plan and current headers. Add an empty
reserved directory to blue's inventory. Require refusal with
the old proof. A real undeclared solved entry can also block planning.
Add a bindings table to blue and require a different proof after a fresh
comparison. Move blue out of reach and require refusal even though it
supplied no row.

## Bounds at a dependency

Set blue's minimum y to 2. Place C at R with its support P outside blue's
bounds. Expect a candidate at P and allow the placement with P built.
Repeat with a built-in cell using the same support rule and with a falling
block that needs P. Check that a plan removing A at P cannot strand the
dependent. Move the dependent two cells above P and verify the exact
support check excludes P. A different dimension never qualifies.

With blue's minimum y restored to 0, place C at R and apply. Narrow the
header to y = 3 through 15, then repeat with the header removed. Require
the same dependency check at P from applied evidence even when the
current header excludes blue. Compare the receipt and ownership records
before and after refusal.

Open the feature world with a reader lacking shared claims and initialize
with a format 2 client that omits feature support. Both refuse before any
edit, job or recovery. Compare the entire tree before and after. Repeat
with an unsupported feature on a plan or receipt. A plain single-assembly
world with an empty feature list keeps its previous behavior.

## Earlier evidence

Convert a world with one owner, accept drift in format 2 and enable
shared claims. Keep the imported receipt pointer. Check the previous
manifest against the acceptance fingerprint, and compare the earlier
receipt and acceptance bytes before and after activation. Repeat with the
original assembly header removed and a sibling reading the imported plan.
Expect the original full names.

Give A and B the same content with A yielding earth and B structure.
Rehash the receipt and companion with A as winner and move the numerical
ownership to A. Require AE4407 even though the visible content agrees.
Repeat with a hidden clear and a structure claiming air, and with an
ineligible co-owner. For a valid cross-assembly tie remove the original
plan after applying. Reopen and check that the winner could have won.
With the plan present the explanation may name the recorded yield.

Reject a null source in a plan's before state, either side of a history
row or a chunk state. A new contribution in a plan's after state may
still await a receipt. Reject repeated yield pairs and pairs out of
lexicographic order, including a reversed order of winners for one loser.

Start with an earlier amber receipt `r-000000000001` for A at P, stone
original and dirt visible. Enable the feature and add blue. With B at Q
both assemblies can work independently. Reset, then put B at P. Blue
blocks with AE4404 naming amber. Plan amber with B finished. Show AE4405
for P and the earlier receipt before confirmation. Apply amber with no
write. Expect a complete A contribution, source and refresh both
`r-000000000002`, original stone and an unchanged first receipt.
Apply B, remove B and check dirt. Refuse undo of the first receipt with
AE4408 naming the refresh. Remove A and check stone. Repeat with a second
hidden amber contribution at P. The refresh must retain it too. Omit the
original evidence and require AE4407 before refresh.

Reset to the refresh with B finished. Undo the refresh before applying B.
Check the exact earlier state with null refresh and the rolled-back
receipt's intact transition. Attempt to undo the first receipt. Expect
AE4408 identifying `r-000000000002` and no further receipt or transaction.
Repeat after reopening the world. A failed refresh alone establishes no
boundary.

## Drift acceptance

Apply A and B at P and `amber.d` alone at Q. Change both blocks in the
snapshot to granite. Accept drift for both cells in one step. Expect
AE4410 naming P, amber and blue, with advice to put the block back or
leave one claiming assembly and accept again. Compare P's ownership,
original and hidden records byte for byte. Expect Q alone in the
acceptance, with its before state and null after. Check no receipt was
created and the pointer stays fixed. Reopen and verify that Q's retired
claim stays retired. Repeat with a hidden second amber claim at Q and
check that both retire. Select P alone and expect no mutation. Restore P
and release B, then change P again and accept it with only A remaining.

## Publication and recovery

Use both ranking orders and the inverse of the second apply. Interrupt
after preparing the receipt, after transaction success, after publishing
the pending marker, after installing each chunk type, after installing the
manifest and after marking the receipt indexed. Settle twice. Compare
claims, ownership, history and live content with the uninterrupted run.
Require one transaction at most. For a prepared index-only change without
a marker expect failure and the preceding state. For one with a marker
expect the complete new state. For an uncertain request use the original
key and test both server outcomes. Delete the plan after transaction success
and repeat. Corrupt the receipt's claim file or a staged companion and
expect AE4407, no new transaction and an unsettled root.

Use B then A and interrupt the second apply before the pending marker.
Validate the failed index-only receipt against the receipt schema with
`features` and `claims` present. Reject it with either field missing,
without format 2, or with only `published_values` in features. Reject
a failed index-only receipt in the plain world. For a first apply with
no existing role table, remove the plan after transaction success and
recover the exact role declarations from the checked receipt file.
Repeat with a missing role or an inconsistent declaration and require
AE4407 before installing any index change.

## Exact records

In the A then B run, compare the first amber apply with
[first.jsonl](first.jsonl). Each line supplies one complete file without
its line ending. Use `amber/dabs.ae` and `blue/dabs.ae`, each with the
element name at line 1 column 5. In order these are plan `claims.json`, receipt
`claims.json` and `ownership/minecraft/overworld/r.0.0/c.0.0.claims.json`.
Check the SHA-256 of each line against the corresponding manifest or
receipt entry. The design winner is B while the applied winner is A.
Retain the same first receipt when B takes the visible cell. Check that
the second receipt's before state equals the first receipt's after state
and the hidden A still names the first receipt.

## Ownership history heads

Use [heads.jsonl](heads.jsonl) for the record codecs. Take the receipt
claim file and companion from lines two and three of [first.jsonl](first.jsonl).
Use the synthetic plan ID and transaction result given here. Each line
gives the exact canonical bytes without its line ending.

1. The request for the first amber apply.
2. Its indexed receipt.
3. `heads/r-000000000001.json`.
4. The resulting manifest.
5. The pending decision for that apply.
6. `accepted/a-000000000001.json`, accepting granite at P. Use the
   SHA-256 of the UTF-8 string `snapshot` as the snapshot fingerprint.
7. `heads/a-000000000001.json`.
8. The manifest after acceptance.
9. The pending decision for acceptance.

For the numerical chunk use `AEO1` followed by count 1, position
[1,1,1], role and element IDs 1, since 1, until 0 and co-owner count 0,
in the usual big-endian widths. Acceptance removes both chunk files.
Check that the first head has a null predecessor and the acceptance
names the first head's pair. Both paths lists cover the same chunk,
so each map has one entry. The final manifest still names the acceptance
on that chunk. Repeat with the same coordinates in a second dimension
and check that its first predecessor is null.
Recompute every fingerprint independently, including the receipt without
`index` and the acceptance without `after`. Verify the second decision
retains the exact fourth line in staging under its digest. Reopen with
the eighth line installed and verify the same prefix before clearing.

Repeat the support case with R at [16,2,1] and P at [15,2,1]. Require
both chunk paths in C's dependencies, including the support alone in
the first chunk. Repeat with a unit crossing the boundary, a hidden
contribution and an inverse that skips the entire unit. Check the
earlier head stays byte identical. In the B then A case check the
index-only receipt with null request, then its inverse and the failed
proposal with no head. Check the complete bodies for this connected run.

On activation compare heads for all earlier indexed changes, including
ordinary acceptances and inverses. Require `complete:true` when the checked
history proves both path lists, including earlier records without shared
rows. Require `complete:false` only when affected paths remain unknown.
Preserve the original bytes and check
the preceding manifest with the new fields omitted. Repeat with an
imported manifest and after an ordinary acceptance replaced it.

Interrupt before and after each head installation and after manifest
installation. Repeat for activation, apply, rollback and acceptance.
Compare the settled tree with the uninterrupted result. Remove a head,
add an unrelated one, substitute a link, change a body, supply a file
where the head records absence or corrupt the retained manifest. Repeat
with reordered pairs, a missing pair, a duplicated ID, a changed world
or dimension and a missing dependency. Recompute the head and manifest
fingerprints and the last record's manifest fingerprint for each
applicable case. Require refusal before any move or marker removal.
Repeat with missing, extra, stale or forward links in `previous` and
`last`, including the retained manifest and a chunk with no remaining
files. For an incomplete inverse check the links on the target's
possible paths as well as the inverse's declared paths.

## History selection

Use the [planning rules](../../../../contracts/shared-claims.md#history-selection-for-planning).
In each intact case compare a fresh shared preview, publication and
renewal with full replay on the same inputs. Compare findings, review,
every plan byte, ID and coverage. Count actual content reads from entry
through publication, including settlement and solution checks. Count
each required history file once per plan, even when several checks use
it. Repeat with the spatial cache removed and with a stale cache restored.

### Disconnected changes

Use A at P and the 24 distant dabs from the isolation case. Apply A
first in both runs so its source is `r-000000000001`. In one run
append a separate apply for each distant dab. Move A to Q and plan
amber in both runs with the same snapshot and designs. Expect identical
plan bytes and ID. In the run with distant applies require
25 receipt records, 25 heads, the manifest and all 25 pairs of numerical
and companion files. Read the request and claims for A once each and
none of the 24 distant requests or receipt claim files. Check each
distant header and nested-world inventory. Read no other distant design,
data, solution or published value. Repeat with an invalid distant design
and a stale distant solution. Move one header and its dab to Q and
require a fresh candidate check, including refusal for a stale solution.

Restore the distant inputs. Add a separate change at [15,1,1] with
bounds confined to that cell. Its request and claim file must be read
because it shares P's chunk. Its design is outside the widened test
at P and Q. Require no new candidate or change in coverage. Repeat
with identical coordinates in a different dimension. Expect no body
read for that change. Extend the bounds for negative coordinates.
Plan at x = -1 with a separate change at x = 0 and repeat at
x = -512 with a change at x = -513. Require distinct chunks and
no separate body read in either run. Move the change into the
plan's chunk and require the read. Use the recorded dimension and
floor division throughout.

In a fresh world apply all 24 distant dabs separately before A.
Move A to Q and expect A's source to be `r-000000000025`. Compare
the plan only with full replay of that same history.

### Reaching more evidence

Apply A at [256,1,1], then B there, with A hidden. Delete A and narrow
amber's bounds to P. Plan amber with a new dab at P. Require the old
position in the footprint and both receipt bodies, even though the
old position has no visible amber owner. Check the release and the
unchanged gold block. Repeat with A an ownerless clear, with an
unchanged contribution and with an earlier live owner awaiting refresh.
For B then A, include the index-only A change and its claims even
without a request. Remove the blue header and repeat the release.

Place an amber dab at [15,1,1] and apply it. Apply a blue pin at
[16,1,1] requiring that dab as support, then a cyan pin at [17,1,1]
requiring the blue pin. Use solid content for both pins and a
one-step support condition to the west. Remove the blue header and
narrow cyan's header away from the pins. Plan removal of the dab.
Read all three changes and require the same support refusal as full
replay. Repeat
from the dependent end with a plan at [17,1,1]. Replace the first
pin with a unit spanning both chunks, then repeat with a hidden
contribution whose unit and support occur only on the before side
of a later change. Check that a newly reached position admits a
candidate even if its header was visited first.

Apply a single request at P and [256,1,1] in blue. Apply separate
changes in other assemblies at [257,1,1] and [272,1,1]. Plan amber
at P. Read the first two changes in full, including the second
change outside the exact footprint. Leave the third request and
claims unread. Reverse the
order of the first two changes and repeat. Require identical selection
by position. Corrupt the unrelated row at [256,1,1] in the first
request and require refusal even though the row at P is intact.

### Links and earlier records

Apply at P and Q in one receipt, then at [256,1,1] in a separate
receipt. Accept drift at P and then at Q.
Keep the second receipt as the pointer for both acceptances.
Plan at P. Require both acceptance records in order and the full
second receipt evidence. Plan at [256,1,1] and require the first
receipt evidence too. Reclaim P and check the original after the
acceptance. Repeat with an ordinary acceptance before activation.

Roll back an apply at P and plan there after its files disappear
from the index. Require the target and inverse, including a skipped
unit in a separate run. Repeat for a hidden-only apply and its
offline inverse. Check a refresh followed by its inverse and retain
the earlier boundary. Add an independent distant apply and inverse.
Leave both separate bodies unread when neither is reached.

Before activation apply a dab at Q. In a second receipt release
that name and apply at P. Roll back the second receipt with the
unit at P left in place. The target's release chunk [0,0] is covered
by the skipped position. Expect a complete inverse head. Plan only
at [256,1,1] in a sibling with no links to P. Leave both earlier
requests unread. Repeat with the first dab at [64,1,1] instead
of Q, giving a release in [4,0] and no independently known inverse
selection. Expect an incomplete head and read the target and inverse
in full even from [256,1,1]. Include [4,0] when planning at [64,1,1].
Check the same selection when the reopened span has since retired.
An incomplete head never permits a missing request or a broken chain.

### Damage and mandatory checks

In the disconnected run change one byte of a distant request,
then separately of its receipt claim file. Keep the same length,
restore the modification time and leave all declarations untouched.
Require the same amber plan and zero content reads of the damaged
file. Plan at the damaged change or reach it through a support.
Require AE4407 naming the damaged file before publishing. Repeat
on renewal of an existing plan ID. With the damage still distant,
require refusal on apply, including an index-only apply, rollback,
settlement and recovery before any transaction, file move or marker
removal. Repeat before activation with a damaged ordinary request.
Check that a plain world still follows its original history rules.

Instead delete a declared file, link it, add an undeclared file,
remove a receipt, change its state or change its request fingerprint.
Repeat with a missing, extra, linked or noncanonical head, a wrong
world or dimension, reordered pairs, a stale manifest binding,
a damaged acceptance and a damaged distant numerical or companion
file. Require refusal for every plan. Recompute the head, manifest
and last record's binding after dropping a dependency from a selected
head. Require refusal against the independently derived projection.
Use a selected position in its remaining chunks so the body is read.

Add a distant failed write and a failed index-only proposal. Require
no heads, full verification and no change to the compared state.
Damage each proposal's claims and the failed write's request separately.
Require refusal. Replace each failure in turn with a prepared receipt
or a successful unindexed receipt. Add a pending decision in a
separate run. Require refusal to plan and no settlement side effect.
