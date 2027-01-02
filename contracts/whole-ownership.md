# Whole-element ownership

The proposed authoring API adds `Problem.ownBlocks()`. A solver can discover its target's
writes after a move was undone, even when its saved payload lists only the new place. The
list overload and its replay rules remain available.

## R-BUILDER-25. Complete answers

Read the checked store for the snapshot dimension once with the other ownership queries.
Select live primary records of the full target identity in the current assembly. Ignore
retained shares as in R-BUILDER-8. Judge the remaining candidates by R-BUILDER-8, including
the masks and payload of the write. An adoption, a co-owner's share or a block that has
changed gives no entry. A carried write still counts. A rename starts with the new name's
records. The answer grants no permission and cannot recover an unrecorded write.

`OwnBlocksComplete` gives an immutable list of local positions in y, z, x order, once each.
An empty list proves that no candidate qualifies. There is no candidate limit. The solver
can ask `firstBlocks` for those positions separately.

## R-BUILDER-26. Unavailable answers

`OwnBlocksUnavailable` gives a reason and, when known, one affected position. There is no
partial list. With no snapshot the reason is `NO_SNAPSHOT`. With a refused, unmerged or
unreadable store it is `STORE`. For a candidate outside the captured area it is
`OUTSIDE_CAPTURE`. For missing or unreadable evidence of a candidate, including the plan
of a carried share, it is `EVIDENCE`. Use the first affected candidate in y, z, x order.
Repeating the question in a solve returns the same answer.

## R-BUILDER-27. Context and review

Only a solve that asks adds `wholeOwnership` to its context and ownership review. Its
`target` is the full identity, or the local name for a site without assemblies. Its
`dimension` is the snapshot dimension, or null without a snapshot.

- A complete answer has `count`, `digest` and `through`. The latter is the highest receipt
  number seen, or zero for an empty store. The digest is the SHA-256 fingerprint of the
  canonical JSON array of rows `[[x,y,z],[block,properties]]` in answer order. The state
  is the observed state, including masked properties. The digest covers the empty array
  too. No separate world rows are needed for this question.
- An unavailable answer has `reason` and `cell`. The reason is the enum name. The cell is
  `[x,y,z]` for a candidate failure and null otherwise.

The two shapes are exclusive. A guarded acceptance repeats the question against the
pre-edit store and checks the entire observation, including the boundary.

## R-BUILDER-28. Replay

Where the compile has the store, repeat the judgment. A scope, position, state or
unavailability change makes the solution stale. In particular, both transitions between
empty and unavailable are stale. A saved unavailable answer can match the same failure.
An editor compile without the store still compares snapshot selection and dimension.
Selecting or deselecting a snapshot changes the answer even without a registry dump.

For a complete answer, first compare the entire current answer. If it grew, omit only
additions proven to come from this solution's later apply and compare again. The write
must be after the saved boundary, with no live target share at that boundary, either as
primary owner or co-owner. A later rollback of an apply at or before the boundary can
erase that evidence. In this case the surviving index alone cannot excuse a gain.
The checked receipt and its archived stage must agree on the write and primary owner. The plan's
model must equal the current compiled model, which includes the exact solution bytes.
The name alone proves nothing. An unavailable proof or a changed model cannot excuse a
gain. Reverting an unrelated design change can restore the proof. A lost position or
changed observed state still makes the solve stale.

The fixtures and lifecycle cases are in [solver builders](../engine/conformance/fixtures/solver-builders/whole.md).
