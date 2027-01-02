# Solver builder fixtures

A solver sees the blocks of the snapshot. `Problem.builders(positions)` also tells it which of
them another element of the design built, so that a solver can tell a block that the design will
move by itself from one that somebody placed. `Problem.ownBlocks(positions)` tells it which of them
its own target wrote. `Problem.firstBlocks(positions)` tells it what a cell held before the design
built there.

The [whole-element cases](whole.md) cover `Problem.ownBlocks()` without a position list.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-BUILDER-1` through `R-BUILDER-16`.

## Requirements

**R-BUILDER-1.** The answer names, for each asked position, the element that built the block
there, when all of these hold. Any other position has no entry.

- The ownership index has a live record at the position in the dimension of the snapshot, with
  the element as its primary owner, and no later scoped claim retains it.
- The element wrote the block, or carries such a share through a release. A block that an element
  adopted because it already stood there has no entry, since somebody else placed it.
- The snapshot holds what the write left, compared with the masks of that write.
- The design as it is being solved has an extension element of that name. It is not the target.

A block that was broken and put back in the same state counts as the element's while its record
stands, since nothing tells the two apart.

**R-BUILDER-2.** An entry says whether the element follows the target: whether the references that
it reads by digest reach the target, directly or through the elements they reach. A run of
`ae solve --stale` solves such an element after the target. An element that does not follow the
target is named all the same.

**R-BUILDER-3.** The receipts and the ownership index of the site are the store. It cannot be
judged while a receipt is not merged into the index, or when a receipt or the index cannot be read.
Then no position has an entry, and neither has one without a snapshot. A share carried through a
release is read from the plan of that release, so without that plan in `.ae/plans` it has no entry,
while other shares keep theirs. Each asked cell is judged by itself: a plan that is there and cannot
be read leaves unjudged only the cells whose shares are read from it. The query does not fail and
reports no finding.

**R-BUILDER-4.** The query is part of the solve's inputs. Each asked position is recorded as a
read of its block state, and the answer is recorded in the context as `builders`, an array of
`[position, answer]` in the order y, z, x with each position once. `answer` is `null`, or
`[element, follows]` with a string and a boolean, or `false` when the position could not be judged
when it was asked. A solve that never asks has no `builders`.

**R-BUILDER-5.** Replay compares the recorded block states with the snapshot as for any other
read, and each answer that names an element with the design: an extension element of that name
still exists, and it follows the target or does not, as recorded.

A compile that judges a saved solve with the ownership index at hand also asks again about the
cell of each named answer, by the judgment of `R-BUILDER-1`, which covers the owner, the block, its
properties and its payload. `ae plan` has the index at hand, and so has an editor compile that
plans with a stored snapshot and a stored registry dump. The solve is stale when the element is no
longer the answer for its cell. A cell answered `null` is not asked again, since a solve that missed
an element there costs nobody a block.

A `false` says that the solve was told less than it might have been, so the solve is stale once
such a cell can be judged. While the store cannot be judged, a solve with a named answer is stale, since
nothing confirms the name, and a solve without one is not, since a new solve would be told no more.
`ae apply` and `ae rollback` compile nothing, so a stale solve does not keep them from settling a
receipt.

A compile without the index at hand compares the block states and the design only. Without a
snapshot the recorded block states already differ, and a snapshot of another dimension than the
site's blocks the plan without a look at the index. An editor compile of a design that the source
checks refuse plans nothing and reads no index. Stale is `AE3005` `stale`, as for any other changed
input.

**R-BUILDER-6.** The query gives no permission. A plan that takes a block of another element is
judged by the rules for contested cells, and stays blocked while a solution that the plan needs is
stale.

**R-BUILDER-7.** A list that is empty is answered with nothing and records nothing. A null list or
position is a `NullPointerException`. Asking for a position twice, in one call or in two, gives the
same answer and one record.

**R-BUILDER-8.** `Problem.ownBlocks(positions)` gives the asked positions whose block its own target
wrote, in the order y, z, x: those where `R-BUILDER-1` would name the target if it were another
element. A world where the target's material also grows by itself, such as a pier of logs beside a
tree, does not show it, and a solve that was accepted and never applied, or a plan applied in part,
leaves the solver's own record of its cells ahead of the world.

A cell that already held what the target wants is not in the answer, since a plan does not write
such a cell of an extension element and records nothing about it. A block that the design did build
can therefore be missing from the answer for good: after its element was renamed, or was left out of
the design for a plan and brought back. A solver that needs to know such a cell keeps its own
record. A cell that the target wrote and that a later plan left unchanged is in the answer. A
renamed target has written nothing under its new name. `R-BUILDER-3` and `R-BUILDER-7` hold for
this query too.

Ownership goes by name. An element that takes over a name takes over what the element that had the
name built, until a plan is applied in which no element has the name.

**R-BUILDER-9.** Each asked position is recorded as a read of its block state, and the answers are
recorded in the context as `ownBlocks`, an array of `[position, answer]` in the order y, z, x with
each position once. `answer` is `true` for a position in the answer, `null` for any other, and
`false` when the position could not be judged when it was asked. A solve that never asks has no
`ownBlocks`.

**R-BUILDER-10.** A compile with the ownership index at hand asks again about each cell answered
`true`, and the solve is stale when the target's block is no longer there, since it may take a block
that somebody else placed. A cell answered `null` is not asked again: the plan of the solve itself
writes such cells, and applying it must not make the solve stale by that alone. `false`, and a store
that cannot be judged, are treated as in `R-BUILDER-5`.

**R-BUILDER-11.** `Problem.firstBlocks(positions)` gives the asked positions what each cell held
before the design built there, as a map in the order y, z, x. A position has an entry when all of
these hold.

- The ownership index has a live record at the position in the dimension of the snapshot. Its
  element may be the target, another element of the design or of the site, one that is gone from the
  design, or an element of the kernel.
- The snapshot holds what the last write of the cell's run left, compared with the masks of that
  write.
- The run can be followed back to its start through the receipts, and it starts with a write.
- Where the run starts after a gap, that write found something other than what the run before the
  gap left there (`R-BUILDER-12`).
- What that first write found has no payload.

The entry is the block state that the first write of the run found, the `expect` of the cell in its
request. It is what stood when the unbroken run began, which need not be older than the design:
where the design itself had cleared the cell to air before that, as the cut of an earthwork does,
the entry is air and not the ground from before the cut. Any other position has no entry. That says
nothing about the ground there: it is a position of which the design knows nothing beyond the
snapshot. An entry, or none, gives no permission to write anything.

**R-BUILDER-12.** The run of a cell is its ownership without a gap up to now. It holds the live
records of the cell and, going back from them, each record of the cell, of any role and element,
that was still owned when a record of the run began: one that ended with the receipt that the later
record dates from, or one that lasted past it under a scoped claim. Where no record was, the cell
was nobody's, and the run starts after the gap.

The writes and adoptions of a run are those of the receipts that its records date from, in the
order of the receipts. A receipt that only carried a share through a release neither wrote nor
adopted, so the run passes through it. A receipt that was rolled back left no record, so it is no
part of a run, and neither is a record that accepting drift removed.

A write or an adoption that found something other than what the one before it in the run left did
not find the design's block, so the run starts with it. That is a block that somebody set, or that
the game changed in a way no mask allows for, which a plan then took by a downgrade. What a write
left is compared under the masks of that write, and what an adoption left under the masks of the
last write before it in the run, or exactly where there is none.

A gap alone does not show that anything but the design's block stood there. Where the run starts
after a gap, and the block that its first write found is what the run before the gap left there,
compared as above under the masks of that earlier run, the position has no entry. A plan made in
stages releases its elements in its first stage, so a cell whose element it releases and that a
later stage writes has such a gap, as does a cell that was released with nothing written and built
over later. Accepting drift can leave one too, and the run before it is then made of the records
that remain. Where something else stood after the gap, as where a structure was moved away, its
ground given back and the structure built there again, the entry is what stood there then. So is it
where the run before the gap left the very block that it had found, as where an element gave the
ground back itself and was released later, unless that block was the design's by this same rule,
applied to that run. Where a run before a gap that the rule asks about cannot be followed through
the receipts, the position has no entry.

A run that starts with an adoption has no entry, even where a later receipt wrote the cell: the
block that was adopted was somebody's.

**R-BUILDER-13.** The store is that of `R-BUILDER-3`, judged as there, and the index and each
request and plan are read once however many questions follow. While the store cannot be judged, or
without a snapshot, no position has an entry. A run is followed through the request of each receipt
that its records date from, and through the plan of one that adopted the cell, carried a share of it
through a release, or wrote it again under the same role in a plan that releases. Without such a
plan in `.ae/plans` the position has no entry. A plan that is there and cannot be read leaves
unjudged only the cells whose runs are read from it, and only for this query. The query does not
fail and reports no finding.

**R-BUILDER-14.** `R-BUILDER-7` holds for this query, and a position that no snapshot can hold is
refused as by the other two. Each asked position is recorded as a read of its block state, and the
answers are recorded in the context as `firstBlocks`, an array of `[position, answer]` in the order
y, z, x with each position once. `answer` is `[block, properties]`, the form of a block state in the
world reads of the context, for a position with an entry, `null` for any other, and `false` when the
position could not be judged when it was asked. A solve that never asks has no `firstBlocks`.

**R-BUILDER-15.** A compile with the ownership index at hand asks again about each cell that has an
entry. The entry holds when the store gives the cell the same first block now, or when no live
record is there any more and the snapshot holds the recorded block without a payload, which is a
plan that put the ground back. The snapshot is compared with that block under the masks of the
request that ended the last record of the cell, or exactly where the index keeps no record of the
cell, as after a rollback. Otherwise the solve is stale. A cell answered `null` is not asked again.
`false`, and a store that cannot be judged, are treated as in `R-BUILDER-5`: the solve is stale once
this query can judge a cell answered `false`, and a solve with an entry is stale while the store
cannot be judged. The recorded block states are compared as `R-BUILDER-5` compares them, apart from
this.

**R-BUILDER-16.** Applying the plan of the solve itself does not make the solve stale by this query
where the plan writes the cell and an element owns it afterwards, since a write over what the design
left continues the run, or where it writes the first block back. Two plans do, because they leave a
cell to no element while something other than the first block stands there: one that releases the
element of a cell and writes nothing there, since what stands is what the design wants, and one
that clears a cell as earth, which no element owns. The first block goes with the record, so a new
solve has no entry there either. So does a plan made in stages, where it releases the element of a
cell in its first stage and writes the cell in a later one (`R-BUILDER-12`).

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `answers` | Written, carried, adopted, retained and changed blocks, a changed payload, a co-owned cell, a renamed and a deleted element, the target's own blocks, another dimension, and cells left unchanged by a later plan | `R-BUILDER-1` |
| `follows` | A direct reference, one through a third element, none, one that points the other way and one not read by digest | `R-BUILDER-2` |
| `unavailable` | No snapshot, no index, a damaged index, an unreadable receipt, a receipt that is not merged or not ended, a carried share without its plan, and one whose plan cannot be read | `R-BUILDER-3`, `R-BUILDER-4`, `R-BUILDER-9` |
| `recorded` | Order, duplicates, `null` answers, several calls and an empty list | `R-BUILDER-4`, `R-BUILDER-7` |
| `replay` | A changed block or payload, another owner, a removed, renamed or newly dependent element, and a store that cannot be judged | `R-BUILDER-4`, `R-BUILDER-5` |
| `invalid` | Contexts with positions out of order or repeated, an empty array, answers of another shape, and own blocks beside member defaults | `R-BUILDER-4`, `R-BUILDER-9` |
| `own-answers` | The target's written, carried, retained and changed blocks, a cell that already held the block, a co-owned cell, another element's block, a renamed target, and cells left unchanged by a later plan | `R-BUILDER-8` |
| `own-recorded` | Order, duplicates, every answer, an empty and a refused list, a store that cannot be judged, and a solve that asks both queries | `R-BUILDER-7`, `R-BUILDER-8`, `R-BUILDER-9` |
| `own-replay` | A cell gained by the solve's own plan, a changed block, a write by another element, one of two own blocks lost, a rollback under a block of the same state, a renamed target, a store or a plan that cannot be read, and solves that asked both queries | `R-BUILDER-3`, `R-BUILDER-5`, `R-BUILDER-9`, `R-BUILDER-10` |
| `first-answers` | One write, two and three elements in a row, the block a second element finds already there, scoped claims, gaps after which the cell holds the run's block or another, releases by an earlier stage, an adoption, drift accepted or taken by a downgrade, a masked change, a deleted and a kernel element, a rolled back receipt, another dimension and payloads | `R-BUILDER-11`, `R-BUILDER-12` |
| `first-recorded` | Order, duplicates, `null` answers, several calls, an empty and a refused list, and a solve that asks every query | `R-BUILDER-14` |
| `first-unavailable` | A store that cannot be judged, and the plan of a release or an adoption, also one before a gap, that is missing or cannot be read | `R-BUILDER-12`, `R-BUILDER-13`, `R-BUILDER-14` |
| `first-replay` | A write by the solve's own plan and by another, a block given back with and without an owner, masked properties, also of the last of two records to end, a release and an earth clear that write no ground, a plan in stages, a changed block, a rolled back run, and a store or a plan that cannot be read | `R-BUILDER-15`, `R-BUILDER-16` |
| `first-invalid` | Contexts with positions out of order or repeated, an empty array and answers of another shape | `R-BUILDER-14` |

The lifecycle tests run `ae` on a site and judge saved solves with `ae plan`: after the design's
own plan and its rollback, after accepted drift, after a release and its revert, after an adoption,
around an apply that did not end, and as one element builds over another and both leave.
