# The first block before the design (ASS-613)

Proposed extension to [solver builders](../README.md). A survey needs the hill that stood before
the site cut it. A repair needs the block to put back under the present owner. At (43, -52, 43)
on the saddle, a cut at Z 36 took stone to air with no owner. A fill at Z 84 put stone there for
`grade`. The survey gets stone at both steps. `firstBlocks` gets no entry, then air under
R-BUILDER-11 and R-BUILDER-12. Keep that rule, the current ownership and replacement checks.

## The question

**R-BUILDER-17.** Add the opt-in default method `Problem.originalBlocks(List<Position>)` returning
an unmodifiable `Map<Position, BlockState>`. Unsupported implementations throw
`UnsupportedOperationException`. Apply R-BUILDER-7 and the coordinate limits of R-BUILDER-14.
The answer is the exact plain state before the site's first surviving change at each position.
On a proven untouched cell it is the snapshot state itself. An omitted position means unknown.
Air is a state. A solver that needs the original must stop on unknown. The snapshot alone could
show the bottom of an old cut. No answer grants a claim, a
release, permission to replace a block or a downgrade.

## Evidence

**R-BUILDER-18.** Use one consistent capture of the site, its snapshot, receipt store, plans and
ownership index. Require the site's world and dimension, readable snapshot coverage and the
complete receipt sequence from the start of that site. A verified new site with no transactions
or index changes has empty history. A missing store on a previously used site, an unverified
starting point or a truncated sequence cannot prove an untouched cell. If the site cannot
distinguish a new store from a lost one, require a trusted starting point before answering.
Assume the site's recorded world identity is sound. Identical content replaced between observations
is indistinguishable.

Check receipt identities, request fingerprints, transaction results, rollback links and the
manifest, chunks and acceptances against the receipts. Prepared, unmerged, unfinished, pending
index changes, interrupted reversals or contradictory history leave the affected scope unknown.
Where coverage cannot be bounded, withhold every answer. Failed attempts proved to have left
nothing contribute no change. Unrestored or skipped cells are unknown. A snapshot must be strictly
later than the finish tick of every relevant transaction, including undo, and cover any later
acceptance evidence. Index-only events have no finish tick. A stale snapshot cannot certify a
current answer even when the visible block matches.

**R-BUILDER-19.** Follow events in receipt order for this dimension and position. Bind each apply
to its checked plan and actual stage, including request units, ordered cells, both contents,
confirmation and release coverage. Account for every ownership span, including retired and scoped
shares, carries, adoptions and index-only changes. A missing, damaged or mismatched plan leaves
its affected cells unknown. A verified request and coverage can rule out unrelated positions.
Use the full transaction history across ownership gaps, including unowned earth clears. A plan,
proposal, accepted solve or index entry alone cannot establish a write.

The first surviving change supplies its request's `expect`. An identical `expect` and `write`
can confirm continuity but cannot establish a change. A transaction's aggregate write count
cannot identify individual changes. If a masked comparison permits a no-op and the evidence
cannot distinguish it from a change of the first state, withhold the answer. At every subsequent
write require the previous output to match the next `expect` under the previous write's masks.
A confirmation must match the standing content under the same masks, or exactly before any write.
A carry or release
without a write preserves the standing content and its masks. A gap, handover, repeated write,
staged release or refill preserves the first state only with this continuous evidence. An adoption
alone establishes no origin. With no changes, use the verified snapshot, including after a
matching adoption. An unmatched handover, accepted drift or foreign change breaks the proof even
if a later downgrade writes the old material back. Never restart at a later `expect`.

Check the last output against the snapshot under its own request masks. Compare full content,
including payloads, with the protocol's equality rules. Require a plain first state and plain
current content. A payload in the chain, an unknown cell or a broken link leaves the answer
unknown. Masks permit continuity only. Return the original properties exactly.

**R-BUILDER-20.** Check each rollback against the named apply, its reversed units, masks, result,
left cells and index unmerge. In receipt order, verify the standing content at undo and the
restoration of the named input. Cancel the restored change for that cell and expose the preceding
surviving write, if any. Check the restored content against that predecessor under its masks.
An intervening change that prevents this proof, an unaccounted undo or a cell left behind breaks
the chain. A clean undo of the only write returns to untouched, with the restored state verified
against the snapshot. A later first write must still agree with that restoration. An index-only
undo changes ownership alone. An undo never supplies a new first block.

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
untouched and unknown rows. Compare the effective states exactly. An untouched baseline may become
historical only through a verified chain starting at that exact state. A historical answer may
become untouched only through verified cancellation and restoration of that same state.
A missing answer, changed first state, lost proof or unavailable store makes the
solve stale (`AE3005`). Unknown is insufficient for planning even if still unknown. A compile
without the store cannot certify these rows. Applying or rolling back a plan settles receipts
without compiling a solve. A solve's own cut or refill can preserve its survey, but an explicit
read of the changing block still goes stale.

**R-BUILDER-23.** The `prefix` is `[count, fingerprint]` of the checked receipt sequence at capture,
including count zero for a verified new site. Use null only when the store cannot be checked and
every row is unknown. Bind the fingerprint to the trusted site identity and dimension and the
canonical receipt records through that count in ID order, including request fingerprints and
index results. Normalize an apply later marked `rolled_back` to its original `done` record only
after verifying the linked reversal. On replay check the prefix, including each row's origin at
that boundary, then the later changes. Reject a shorter, substituted or unverifiable prefix.
A historical row whose first write was canceled and replaced by another first write is stale even
when the material agrees. Unrelated appended receipts alone cause no staleness.
An untouched row records the snapshot state as evidence of its baseline. A later chain must start
there even if it ends back there. Recheck all intervening changes, including a cut undone before
replay. A foreign change followed by a write and undo cannot pass on final equality alone.

## Cost and integration

**R-BUILDER-24.** No history work for a solver that never asks. On a new site check emptiness once,
then do one snapshot lookup per distinct cell, with sorting for output. On a long history an
unowned clear may be in the first request. Scan the validated history once per capture, sharing
work across batches and saved solves. A full scan costs the bytes of the receipts, requests,
needed plans and index, plus lookup and ordering of the distinct questions. A per-dimension
projection may retain one entry per touched cell and surviving change. Report that memory cost
and measure a long history with repeated single-cell calls. Never rescan the store for each
question or truncate the search into an apparent untouched answer.

The [cases](cases.jsonl) specify independent expected answers. The [build comparisons](builds.md)
are acceptance checks for the extensions. Agree with Infrastructure and Roadways on the query
name, untouched baseline, refusal on uncertain history, replay after application and the cost
of a site-wide scan before adopting it. Both must keep their existing evidence for replacement
and restoration. Only the survey uses this answer.

## Reading the cases

Each line is a separate site and a single asked position at (0, 64, 0) in the Overworld unless
given explicitly. Names abbreviate `minecraft:` states with empty properties. `log:x` and `log:z`
mean oak logs with that axis. `chest+` has a payload. `?` is unreadable. Each history entry is a
checked merged receipt in sequence, numbered from one, with a matching plan, index and snapshot
after the last transaction unless the case changes that evidence. Use the actual receipt ID for
the number. Writes are `[expect, write, owner]` with null for no owner. An optional fourth field
names a variation. `mask-axis` masks the log axis in that request only. `stage-1` and `stage-2`
are consecutive stages of the same plan, with a write elsewhere in stage one. `nether` puts the
whole event in the Nether. An adoption
confirms the state and gives it to the named owner. A release removes the named owner without a
write. A carry removes just the co-owner. An undo names the apply by number. An acceptance is
index evidence between receipts and does not consume a receipt number.

`answer` is the expected row after the position, with the receipt number or null and state, or
false alone for unknown. Assert the map entry for a state and omission for false. `first` checks
the separate `firstBlocks` answer, with null for no entry. `later` appends to the checked history
and `now` replaces the snapshot. Check `replay` against the original saved solve, with `read`
adding an ordinary state read. An evidence fault applies before the question unless named
`laterFault`. Test each listed fault separately. For all cases also ask twice, including duplicate
positions, and require identical answers and one recorded row. Repeat with an untouched neighbor
in a different chunk, a different Y and reversed question order. Check the exact sorted rows,
proposal acceptance,
malformed row refusal, the empty call and the old reader's refusal of the new member. For each
fault also check its scope. A damaged request with unknown coverage invalidates the neighbor too.
A missing plan whose verified request, confirm chunks and release chunks exclude the neighbor's
chunk leaves that neighbor's answer intact.
