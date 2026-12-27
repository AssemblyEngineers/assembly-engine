# The first block before the design (ASS-613)

Proposed extension to [solver builders](README.md). A survey needs the hill that stood before
the site cut it. A repair needs the block to put back under the present owner. At (43, -52, 43)
on the saddle, a cut at Z 36 took stone to air with no owner. A fill at Z 84 put stone there for
`grade`. The survey gets stone at both steps. `firstBlocks` gets no entry, then air under
R-BUILDER-11 and R-BUILDER-12. Keep that rule, the current ownership and replacement checks.

## The question

**R-BUILDER-17.** Add the opt-in default method `Problem.originalBlocks(List<Position>)` returning
an unmodifiable `Map<Position, BlockState>`. Unsupported implementations throw
`UnsupportedOperationException`. Apply R-BUILDER-7 and the coordinate limits of R-BUILDER-14.
The answer is the exact plain state recorded in the planning snapshot as `from` and sent as
`expect` for the site's first surviving direct change, by any element. See R-PLAN-23 in
[plan cells](../plan-directory/README.md). Untouched means no surviving direct recorded change. Its answer
is the current snapshot state. Neighbor updates, settling and other collateral effects may have
changed it. An omitted position means unknown. Air is a state. A solver that needs the original
must stop on unknown unless independent evidence suffices. The snapshot alone could show the
bottom of an old cut. No answer grants
a claim, a release, permission to replace a block or a downgrade.

## Evidence

**R-BUILDER-18.** Trust the site's checked store as for rollback and `firstBlocks`. Existing sites
need no migration. An empty store means no recorded change. Deleting the newest records by hand
can make a store indistinguishable from an earlier one, as with rollback.

Check receipt and acceptance sequences, request fingerprints, results, rollback links and the
index against the receipts. Visible gaps, index disagreement, damaged evidence, pending changes,
unfinished or unmerged transactions and interrupted reversals leave the affected scope unknown.
Withhold every answer if history coverage is uncertain or there is no snapshot. Use the site's
dimension and require a matching
snapshot strictly later than relevant transactions, including undo, and at least as recent as
relevant acceptance evidence. Index-only changes have no finish tick.

**R-BUILDER-19.** Follow events in receipt order for this dimension and position. Bind each apply
to its checked plan and actual stage, including request units, ordered cells, both contents,
confirmation and release coverage. Account for every ownership span, including retired and scoped
shares, carries, adoptions and index-only changes. A missing, damaged or mismatched plan leaves
its affected cells unknown. A verified request and coverage can rule out unrelated positions.
Use the full transaction history across ownership gaps, including unowned earth clears. A plan,
proposal, accepted solve or index entry alone cannot establish a write.

Prove the first surviving direct write and resolve any earlier undo. An adoption, carry or release
alone supplies no write. Distinguish a change from a no-op using the request masks and result.
If either could have occurred, the origin is unknown. A transaction's aggregate write count need
not identify individual changes. A first state with a payload gives no entry.

Later builders, ownership gaps, refills, foreign changes and accepted drift leave a proved original
intact. Successive writes need no matching contents. The standing block may differ from the last
write. Historical answers require no current cell reading. Untouched cells need a readable
plain snapshot state. Current content and ownership remain separate inputs to the replacement guard.

Under R-SYNC-56, R-SYNC-60 and R-SYNC-61 the mod can accept a live log with axis z for a recorded
axis x, or grass for dirt under a transition mask. A clear then answers the recorded log with
axis x or dirt. The receipt proves the design's input. The live state at removal may differ.

**R-BUILDER-20.** Check each rollback against the named apply, reversed units, masks, result,
left cells and index unmerge. Cancel the restored change at each cell. A clean undo of the only
write returns to untouched. A later first write supplies its own `expect`. If undo of the first
change left the cell behind, the origin is unknown even after a later write. An undo never supplies
a new first block. Failed attempts that left nothing contribute no change. A skipped cell with no
earlier surviving change leaves its origin uncertain.

## Recording and replay

**R-BUILDER-21.** Record a separate `originalBlocks` context member only when asked. Its fields
are `dimension`, `prefix` and `rows`. Use unique positions in y, z, x order and the canonical
world-read state form. Each row is exactly one of `[position, receiptId, [block, properties]]`
for a historical answer, `[position, null, [block, properties]]` for the exact untouched baseline,
or `[position, false]` for unknown. The receipt ID names the first surviving write. Reject empty
arrays, duplicates, disorder, invalid coordinates, malformed states and other shapes. Include the
whole member in proposal review and recompute it on acceptance. A change requires a new review.
The question observes the original alone. Independent reads of the current world retain their
ordinary replay rules. Older solves omit this member and keep their existing behavior. A reader
that lacks support must refuse the new context.

**R-BUILDER-22.** Rejudge every row at planning and in an editor compile that plans, including
untouched and unknown rows. Compare effective states exactly. An untouched baseline can become
historical when the first surviving write found that state. A clean undo can return it to
untouched. A known answer lost or changed, or an unknown becoming known, makes the solve stale
(`AE3005`). Unknown that stays unknown remains current. The solver decides whether independent
evidence suffices or it must stop. An explicit read of the changing block still goes stale.
Applying and rolling back settle receipts without compiling a solve.

**R-BUILDER-23.** The `prefix` is `[receiptCount, acceptanceCount, fingerprint]`. Use null only
when the store cannot be checked and every row is unknown. Both counts are nonnegative integers.
Fingerprint the canonical JSON bytes of `[dimension, receipts, acceptances]` with
R-FINGERPRINT-1. The arrays hold the complete receipt and acceptance JSON objects through their
respective counts, each in
ascending ID order. Normalize only an apply's `rolled_back` state to `done` after verifying its
linked reversal. Keep failures, skipped cells and all other fields.

Recompute the visible prefix at both saved counts. Check each row's origin at that boundary,
then later changes. A shorter, substituted or unverifiable prefix invalidates known answers.
A later acceptance at the same receipt number leaves a proved original intact.
A historical row whose first write was canceled and replaced by another first write is stale even
when the material agrees. Unrelated appended receipts alone cause no staleness.

## Cost and integration

**R-BUILDER-24.** No history work for a solver that never asks. On a new site check emptiness once,
then do one snapshot lookup per distinct cell, with sorting for output. On a long history an
unowned clear may be in the first request. Scan the validated history once per capture, sharing
work across batches and saved solves. A full scan costs the bytes of the receipts, requests,
needed plans and index, plus lookup and ordering of the distinct questions. A per-dimension
projection may retain one entry per touched cell and surviving change. Never rescan the store
for each question or truncate the search into an apparent untouched answer.

At implementation, measure a history of 1,000 merged receipts. The first clears 10,000 distinct
cells from stone to air without owners. The rest write elsewhere. Ask for all 10,000 in one call,
then repeat as single-cell calls in another capture. Require 10,000 stone answers and one shared
scan per capture. Report history bytes, elapsed time and peak memory for each run.

The [histories](original-histories.jsonl) specify independent expected answers.
The [build comparisons](original-builds.md) are acceptance checks for the extensions.
Infrastructure and Roadways keep their existing evidence for replacement and restoration.
Only the survey uses this answer.

## Reading the cases

Each line is a separate site and a single asked position at (0, 64, 0) in the Overworld unless
given explicitly. Names abbreviate `minecraft:` states with empty properties. `log:x` and `log:z`
mean oak logs with that axis. `chest+` has a payload. `?` is unreadable. Each history entry is a
checked merged receipt in sequence, numbered from one, with a matching plan, index and snapshot
after the last transaction unless the case changes that evidence. Use the actual receipt ID for
the number. Writes are `[expect, write, owner]` with null for no owner. An optional fourth field
names a variation. `mask-axis` masks the log axis in that request only. `stage-1` and `stage-2`
are consecutive stages of the same plan, with a write elsewhere in stage one. `nether` puts the
whole event in the Nether. An adoption confirms the state and gives it to the named owner.
Include an unrelated write in each adoption plan, or an eligible release for an index-only
adoption. Confirmations alone cannot be applied. A release removes the named owner without a
write. A carry removes just the co-owner. An undo names the apply by number. An acceptance is
index evidence between receipts and does not consume a receipt number. `scoped` retains the
preceding share under a later scoped claim. `failed` names a failed transaction with the asked
cell restored or skipped. `mask-transition` joins dirt and grass_block in the request. `live`
gives an alternate accepted pre-write state. For a failed receipt, use an unmerged failure result with
the applicable `skipped` list. A `neighbor` write at an adjacent cell changes this cell only
through settling.

The `predicted-pair` case asks both listed positions in one transaction with two single-cell
units in that order. Use protocol 0.3.0 and the following mask and cell at each position.

```json
{"minecraft:oak_stairs":{"fields":[],"predicted":["shape"],"properties":[],"transition":[]}}
```

```json
{"at":[0,64,0],"expect":{"block":"minecraft:oak_stairs","properties":{"facing":"north","half":"bottom","shape":"straight","waterlogged":"false"}},"write":{"block":"minecraft:oak_stairs","properties":{"facing":"north","half":"bottom","shape":"outer_left","waterlogged":"false"}}}
```

Change only `at` for the second unit. The mask ignores shape for expectation checks and counts
it for writes (R-NEAR-18, R-SYNC-307). Either stair may already have settled to `outer_left`
before its turn. Run both orders of the live inputs `straight` and `outer_left`. Both give
`done`, two cells, one written and the same final snapshot. Neither position has a provable
first change. Record `false` at both and return an empty map. An ordinary masked property such
as a log axis is ignored for both checks (R-SYNC-57) and cannot produce this ambiguity.

`answer` is the expected row after the position, with the receipt number or null and state, or
false alone for unknown. Assert the map entry for a state and omission for false. `first` checks
the separate `firstBlocks` answer, with null for no entry. `later` appends to the checked history
and `now` replaces the snapshot. Check `replay` against the original saved solve, with `read`
adding an ordinary state read. An evidence fault applies before the question unless named
`laterFault`. Test each listed fault separately. For all cases also ask twice, including duplicate
positions, and require identical answers and one recorded row. Repeat with an untouched neighbor
in a different chunk, a different Y and reversed question order. Check the exact sorted rows,
proposal acceptance, malformed row refusal, the empty call and the old reader's refusal of the
new member. For each fault check its scope. A damaged request with unknown coverage invalidates
the neighbor too. A missing plan whose verified request, confirm chunks and release chunks exclude the neighbor's
chunk leaves that neighbor's answer intact.

## Exact prefix cases

Use dimension `minecraft:overworld`. For the first receipt use
`receipt/applied-adopted/receipts/r-000000000001/receipt.json` from the fixture
root. For the first acceptance use `index/drift-accepted/index/accepted/a-000000000001.json`.
The prefix fingerprints in order are

| Receipts | Acceptances | Fingerprint |
|---|---|---|
| 0 | 0 | `sha256:9fed2b589a063dbc76b280b6918a5b8fdbace8ffbb41331e35046f3bf1fe3fc7` |
| 1 | 0 | `sha256:f9e903cf7e2e7b892961a2321bcda14c19590e2c5b43ef19ab764a9633eb0ae9` |
| 1 | 1 | `sha256:dd6d032b9d199d4c533e56a225fef4a95bc91fef34a269d97e4ab071d680d838` |

After a verified reversal of the first receipt, the prefix at counts (1, 0) must still match.
Changing a request fingerprint, skipped cell, acceptance record or dimension must
break the corresponding match. Reject a missing, inconsistent or malformed prefix on replay.
