# Solver builder fixtures

A solver sees the blocks of the snapshot. `Problem.builders(positions)` also tells it which of
them another element of the design built, so that a solver can tell a block that the design will
move by itself from one that somebody placed. `Problem.ownBlocks(positions)` tells it which of them
its own target holds.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-BUILDER-1` through `R-BUILDER-10`.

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
while other shares keep theirs. The query does not fail and reports no finding.

**R-BUILDER-4.** The query is part of the solve's inputs. Each asked position is recorded as a
read of its block state, and the answer is recorded in the context as `builders`, an array of
`[position, answer]` in the order y, z, x with each position once. `answer` is `null`, or
`[element, follows]` with a string and a boolean, or `false` when the position was asked while the
store could not be judged. A solve that never asks has no `builders`.

**R-BUILDER-5.** Replay compares the recorded block states with the snapshot as for any other
read, and each answer that names an element with the design: an extension element of that name
still exists, and it follows the target or does not, as recorded.

A compile that judges a saved solve with the ownership index at hand also asks again about the
cell of each named answer, by the judgment of `R-BUILDER-1`, which covers the owner, the block, its
properties and its payload. `ae plan` has the index at hand, and so has an editor compile that
plans with a stored snapshot and a stored registry dump. The solve is stale when the element is no
longer the answer for its cell. A cell answered `null` is not asked again, since a solve that missed
an element there costs nobody a block.

A `false` says that the solve was told less than it might have been, so the solve is stale once the
store can be judged. While the store cannot be judged, a solve with a named answer is stale, since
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

**R-BUILDER-8.** `Problem.ownBlocks(positions)` tells a solver which blocks its own target holds. A
world where the target's material also grows by itself, such as a pier of logs beside a tree, does
not show it, and a solve that was accepted and never applied, or a plan applied in part, leaves the
solver's own record of its cells ahead of the world. An asked position has an entry when all of
these hold.

- The ownership index has a live record at the position in the dimension of the snapshot, with
  the target as its primary owner, and no later scoped claim retains it.
- The snapshot holds what that record says of the block, compared with the masks of the write that
  the record rests on.

The entry is `WRITTEN` when `R-BUILDER-1` would name the target there if it were another element,
and `ADOPTED` when the target adopted the block because it already stood there. A renamed target
holds nothing under its new name. `R-BUILDER-3` and `R-BUILDER-7` hold for this query too.

**R-BUILDER-9.** Each asked position is recorded as a read of its block state, and the answers are
recorded in the context as `ownBlocks`, an array of `[position, answer]` in the order y, z, x with
each position once. `answer` is `"written"`, `"adopted"`, `null`, or `false` when the position was
asked while the store could not be judged. A solve that never asks has no `ownBlocks`.

**R-BUILDER-10.** A compile with the ownership index at hand asks again about each cell answered
`"written"` or `"adopted"`, and the solve is stale when the answer is another one, since it may take
a block that the target no longer holds. A cell answered `null` is not asked again: the plan of the
solve itself gives the target such cells, and applying it must not make the solve stale by that
alone. `false`, and a store that cannot be judged, are treated as in `R-BUILDER-5`.

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `answers` | Written, carried, adopted, retained and changed blocks, a changed payload, a co-owned cell, a renamed and a deleted element, the target's own blocks, another dimension, and cells left unchanged by a later plan | `R-BUILDER-1` |
| `follows` | A direct reference, one through a third element, none, one that points the other way and one not read by digest | `R-BUILDER-2` |
| `unavailable` | No snapshot, no index, a damaged index, an unreadable receipt, a receipt that is not merged or not ended, and a carried share without its plan | `R-BUILDER-3` |
| `recorded` | Order, duplicates, `null` answers, several calls and an empty list | `R-BUILDER-4`, `R-BUILDER-7` |
| `replay` | A changed block or payload, another owner, a removed, renamed or newly dependent element, and a store that cannot be judged | `R-BUILDER-5` |
| `invalid` | Contexts with positions out of order or repeated, an empty array and answers of another shape | `R-BUILDER-4`, `R-BUILDER-9` |
| `own-answers` | The target's written, carried, adopted, retained and changed blocks, a co-owned cell, another element's block, a renamed target, and cells left unchanged by a later plan | `R-BUILDER-8` |
| `own-recorded` | Order, duplicates, every answer, a store that cannot be judged, and a solve that asks both queries | `R-BUILDER-8`, `R-BUILDER-9` |
| `own-replay` | A cell gained by the solve's own plan, one lost by a rollback under a block of the same state, one adopted and later written, and a store that cannot be judged | `R-BUILDER-10` |

The lifecycle tests run `ae` on a site and judge saved solves with `ae plan`: after the design's
own plan and its rollback, after accepted drift, after a release and its revert, after an adoption,
and around an apply that did not end.
