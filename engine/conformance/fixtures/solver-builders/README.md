# Solver builder fixtures

A solver sees the blocks of the snapshot. `Problem.builders(positions)` also tells it which of
them another element of the design built, so that a solver can tell a block that the design will
move by itself from one that somebody placed.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-BUILDER-1` through `R-BUILDER-7`.

## Requirements

**R-BUILDER-1.** The answer names, for each asked position, the element that built the block
there, when all of these hold. Any other position has no entry.

- The ownership index has a live record at the position in the dimension of the snapshot, with
  the element as its primary owner, and no later scoped claim retains it.
- The element wrote the block, or carries such a share through a release. A block that an element
  adopted because it already stood there has no entry, since somebody else placed it.
- The snapshot holds what the write left, compared with the masks of that write.
- The design as it is being solved has an extension element of that name. It is not the target.

**R-BUILDER-2.** An entry says whether the element follows the target: whether its references
reach the target, directly or through other elements. A run of `ae solve --stale` solves such an
element after the target. An element that does not follow the target is named all the same.

**R-BUILDER-3.** Without a snapshot, without a readable index, or while a receipt is not merged
into the index, no position has an entry. The query does not fail and reports no finding, since
planning reports a store it cannot read.

**R-BUILDER-4.** The query is part of the solve's inputs. Each asked position is recorded as a
read of its block state, and the answer is recorded in the context as `builders`, an array of
`[position, answer]` in the order y, z, x with each position once. `answer` is `null`, or
`[element, follows]` with a string and a boolean. A solve that never asks has no `builders`.

**R-BUILDER-5.** Replay compares the recorded block states with the snapshot as for any other
read. It then compares each answer that is not `null` with the design: an extension element of
that name still exists, and its references reach the target or do not, as recorded. Replay does
not read the receipts or the index. What an element wrote can only stop being its own when the
block, the element's name or the design changes, and those are compared.

**R-BUILDER-6.** The query gives no permission. A plan that takes a block of another element is
judged by the rules for contested cells, and stays blocked while a solution that the plan needs is
stale.

**R-BUILDER-7.** A list that is empty is answered with nothing and records nothing. A null list or
position is a `NullPointerException`. Asking for a position twice, in one call or in two, gives the
same answer and one record.

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `answers` | Written, carried, adopted, retained and changed blocks, a renamed and a deleted element, the target's own blocks, another dimension, and cells left unchanged by a later plan | `R-BUILDER-1` |
| `follows` | A direct reference, one through a third element, none, and one that points the other way | `R-BUILDER-2` |
| `unavailable` | No snapshot, no index, a damaged index and a receipt that is not merged | `R-BUILDER-3` |
| `recorded` | Order, duplicates, `null` answers, several calls and an empty list | `R-BUILDER-4`, `R-BUILDER-7` |
| `replay` | A changed block, a removed, renamed or newly dependent element, and an index that is gone | `R-BUILDER-5` |
| `invalid` | Contexts with positions out of order or repeated, an empty array and answers of another shape | `R-BUILDER-4` |
