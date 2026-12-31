# Explicit cell takes

Draft for Coordination (ASS-420). The [fixture proposal](../engine/conformance/fixtures/explicit-cell-takes/README.md)
uses abstract inputs and expected outcomes. Decisions below need agreement before implementation.

## Required behavior

A lowerer may explicitly declare that one cell it sets takes the place of a cell set by one
other element. The lowerer's own element declaration must name that element through a member.
The declaration identifies the member and the particular cell. A reference alone, including
one used to read another element, gives no precedence. A take at one position gives no
precedence at any other position.

At equal standing the taker wins over the named setter in either source order and across
design files. Every other element keeps its ordinary relationship to both. The plan and its
review identify the position, taker and element whose cell it took. A successful rollback
restores the content from before the plan, including state and payload. A design with no
explicit takes keeps its existing output bytes for identical inputs.

## Existing rules

Source references below are relative to
[the engine package](../engine/engine/src/main/java/org/assemblyengine/engine/) at
`6b70ac90`. The [finding catalog](findings.json#L347) and [taken cells rules](../engine/conformance/fixtures/taken-cells/README.md)
describe ordinary overlaps.

* `plan/compose/Composition.java:354-412,435-457` collects setters, including boxes, and
  selects the highest standing. Air and yielding earth use first name. Envelope and firm
  earth use first name for equal content. Structure tries merge, then overlay on surface
  (`517-602`). Remaining ties go to the last name by line and column if all contenders
  share one file (`478-515)). Otherwise each contender gets AE3004 with the standing as
  cause. `plan/cells/CellPlanner.java:619-650` holds all conflicting elements.
* `Composition.taken()` at `199-204` records only final source order losses, one winner per
  loser and position. `plan/cells/TakenCells.java:36-103` issues AE3006 at both names for
  changed, non-air structure cells lost by a solved element outside a locked library, with
  neither party held and neither naming the other. `plan/cells/SpanFindings.java:139-146`
  includes lists and nested records among effective members. Keep this warning for ordinary
  losses. An explicit pair already satisfies the naming exclusion. A cross-file take needs
  its own evidence even though it produces neither finding.
* `plan/lower/Lowering.java:237,531` and `plan/lower/Settler.java:652-733` use composition
  for facets during lowering. `plan/EditorCells.java:61` and `plan/cells/CellPlanner.java:200`
  also compose. A take must give consistent awards wherever the same setters are available.
  Check missing targets against the complete set, since an intermediate view may lack one.

## Decisions for Coordination

### Declaration and validation

Propose using a single element member of the declaring kind, resolved on the declaring
instance. [Element.elementOrDefault](../engine/extension-api/src/main/java/org/assemblyengine/extension/api/Element.java#L80)
already checks the member and admits a default. Decide whether to admit defaults, list
entries and record fields, and how to select exactly one entry. Reject a foreign member,
an absent value, a self reference and a name supplied independently of that member.
Use the same site identity as composition. Decide whether a target can be a box setter,
an element in a locked library or a part bound to a host.

Propose checking the final site position after placement, transformation and selection
within each element. Require a surviving setter of the taker and a setter of the named
element at that exact position before inter-element composition. A box contains the cell
only if it actually sets it. A skipped form, an unresolved element, a nearby cell, a
matching block from a third element or existing world content cannot establish the match.
For a missing setter propose a blocking finding at the declaring element with the member,
target and position, holding the declarer and preventing apply. Decide the code, cause,
aggregation and treatment of conditional forms, held setters and already refused targets.
Decide whether to reject a standing mismatch or ignore the take and apply ordinary standing.
Either way the declaration cannot promote a lower standing.

### Shared cells and multiple contenders

Decide whether explicit precedence applies to every equal standing, including first-name
ties, equal content and normally shared overlays, or only to ties that would otherwise
use source order or conflict. The literal equal-standing requirement favors the former.
In that case propose a sole winner for the explicit pair and ordinary sharing among
remaining contenders. Preserve merge, surface co-ownership and scoped-role restrictions
for unrelated pairs. Check the consequences for adoption and the `alike` test in
`CellPlanner.java:306-332` when the content is identical.

For each position consider directed declarations from taker to target. Propose retaining
each direct relation for review and composing the highest-standing setters that have no
incoming take, using the existing rules among them. For A takes B and B takes C, A wins
and the evidence shows both steps. Decide whether the intermediate loss counts as a take
and whether to show the final winner separately. A never acquires a declaration naming C.

Removing a setter can change the outcome for an unrelated contender. For example, A and D
share a file with A last, while B is in another file. If A takes B, removing B lets A win
over D although D and B would conflict. Decide whether ordinary composition of the survivors
is sufficient or whether to preserve the conflict with B. Likewise decide whether to report
a direct take when its taker loses to an unrelated setter. Never grant the taker priority
over that setter merely because it took another cell.

Propose rejecting multiple distinct targets for one setter at one position, competing
takers of one target, self references and cycles with a deterministic blocking finding.
Decide whether identical declarations collapse, whether competing takers instead use
ordinary composition, which elements are held and whether an ordinary AE3004 can express
any of these cases. A cycle has no winner even when source order would break a tie.
Check whether existing reference or read dependency checks reject cycles before lowering.

### API and evidence

[`Lowerer`](../engine/extension-api/src/main/java/org/assemblyengine/extension/api/lowering/Lowerer.java)
returns ordered forms. [`PartLowerer`](../engine/extension-api/src/main/java/org/assemblyengine/extension/api/lowering/PartLowerer.java)
returns parts by offset. Choose the declaration site, supported lowerers and how a declaration
follows a transformed or repeated cell into `Lowered.SetCell` (`plan/compose/Lowered.java:227-247`).
Preserve existing callers and compiled components. Require a new published extension API
level for opt-in and declare it in `component.json` (`api`). The current level is 0.5.30
([version policy](../README.md#L171)). Decide the release number and refusal for an older
engine or a component declaring an older level. Check dependency ordering and facet
settlement for a forward reference without requiring an extra read.

Propose canonical plan evidence keyed by position (y, z, x), then by taker and target
in code point order. Show the same relations in review, including an effective take
whose final content was already in place. Distinguish direct takes, ordinary losses and
failed attempts. Decide the review surface and whether blocked plans show attempted
relations. `apply/InspectionRecord.java:32-54` binds a plan id, snapshot and renders.
An inspection record alone cannot explain a take.

Choose a versioned representation. A dedicated optional file can cover positions without
a write or confirmation. A field on a [plan cell](schemas/plan-cells.schema.json#L102)
alone cannot. Both the cell and [manifest](schemas/plan-manifest.schema.json#L6) schemas
are closed. `plan/PlanFiles.java:204-244` fingerprints files into the plan identity and
`plan/directory/PlanReader.java:270-302` checks file names and canonical JSON. Include the
evidence in that identity, omit it entirely for ordinary designs and keep old plans readable.
Decide format negotiation, reader validation of names, positions, duplicates and consistency
with outcomes, and behavior on unsupported evidence. Verify that changing evidence invalidates
the original plan id and review.

### Ownership and replay

A taken cell has the winning setter's ordinary content, role and ownership, including
ordinary co-owners where applicable. The displaced element gains no co-ownership from
the declaration. Retain the existing checks for held elements, scoped claims, paired
blocks and adoption (`plan/cells/CellPlanner.java:466-497,921-984`). Decide how to
represent a change of owner when the snapshot already matches, including a former
record of the displaced element. Check the index after apply, replan, release and
rollback. A reference grants no authority to bypass a live claim.

The plan's `from` is the snapshot content. The losing setter describes proposed content
and may never have been built. Use the actual applied changes and the receipt's ownership
history for reversal, including partial or staged application. Keep existing rollback
checks for intervening changes. Decide whether evidence must travel into receipts or
whether the plan id suffices. Applying, checking and rolling back must work without
loading the lowerer or resolving the member again.
