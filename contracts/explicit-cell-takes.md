# Explicit cell takes

An element can take a cell from one other element in its assembly. The lowerer
declares the take for a set of positions of one cells form. The element that declares
the take is the taker. The element whose cell it takes is the target.
The [conformance cases](../engine/conformance/fixtures/explicit-cell-takes/README.md)
give the inputs and expected results.

## Declaration

The declaration names a single element member of the taker's own kind. Resolve
that member on the taker, including its default when the member is omitted.
The value must name one other element in the same assembly. A list, a record
field, a free name or a member from another kind cannot declare a take.
Between assemblies the rule is `yields`.

Naming an element alone gives no precedence. The lowerer must declare each
take. Check each listed position separately. Other cells of the form keep
their ordinary precedence.
Each stamped copy carries its declaration through placement and rotation to
its final position.

Check the setters at that position after each element has settled its own
cells and before the elements compose. The target can be any setter in the
assembly, including a box, an element of a locked library or a part bound
to a host. A skipped form sets no cell. A matching block in the world or a
cell set by another element cannot supply the target's cell.

If the target sets nothing there, the plan blocks. Report the member, target
and position at the taker. Group the positions for one pair in one finding.
If another finding holds or refuses the target, report that reason alone
for the failed take. A partial view during lowering can lack a setter that
the complete design supplies. Check absence against the complete design.

## Composition

At equal standing the taker wins over its target in either source order,
whether the elements are in one file or different files. This applies even
where the ordinary rules would choose the first name, select equal content,
merge overlays or share ownership of a surface and an overlay.

When the taker has higher standing it wins by standing alone. When it has
lower standing the plan blocks with a finding at the taker. A declaration
never raises a cell's standing.

At each position collapse identical declarations. Refuse a self reference,
a cycle, two different targets of one taker or two takers of one target.
Report the error at the earliest stage that can establish it. The finding
and its text are the same in every order. A declaration error blocks the
plan and holds the offending element out of placement. Each message names
the problem and says how to change the design. Use a new finding code where
none fits. AE3004 is for a conflict between contenders.

Among setters of the highest standing, remove each target of an equal-standing
take. Compose the survivors by the ordinary rules, including merging, overlay
co-ownership, source order and AE3004. A take gives no priority over an
unrelated setter. If the survivors conflict, the plan blocks and each
conflicting survivor gets AE3004. For example, in `d a / b`, with `d` and
`a` in that order in one file and `b` in another, `a` takes `b` and wins
over `d` by source order. Removing `a` exposes the conflict between `d`
and `b`.

A chain can have several direct steps. If `a` takes `b` and `b` takes `c`,
`a` wins over both. The declaration by `a` names only `b`. Apply the same
composition to facets, editor cells and placement whenever they have the
same setters.

Keep the [ordinary rules for AE3006](../engine/conformance/fixtures/taken-cells/README.md).
A pair linked by a take already meets the naming exclusion. The warning
continues to cover ordinary losses by source order. A take leaves all
checks for paired blocks, support, scoped claims, adoption and held
elements in force.

## Plan and review

The plan and its review show the position and both element names for every
direct take leading to the final winner. In a chain show each step. If an
unrelated setter wins or the cell conflicts, there is no take to show.
Include a take even when the block is already in place.

Store the evidence in a dedicated optional plan file. Order records by
position (y, z, x), then by taker and target in code point order. Use
canonical JSON and include the file's fingerprint in the plan ID. Check
the positions, names, order, uniqueness and consistency with the recorded
outcome when reading the plan. Omit the file when there are no takes.
Ordinary designs keep their existing bytes for identical inputs. Existing
plans remain readable.

## World feature

A design that declares a take requires the world feature for explicit cell
takes, even when no take wins. Without the feature the plan blocks and says
how to enable it. Ordinary designs need no such feature. An `ae` or Studio
that lacks support refuses the world and names the version needed before
reading its history. A reader that lacks support for the plan file refuses
that plan and names the version needed.

For a converted world, verify the sealed conversion against the canonical
form of `format.json` with `features` set to `[]`. Only the features list
may differ. Preserve the archive and check the world and assembly identities.
Before enabling the feature, tell the user that conversion cannot be undone
afterward.

Receipts keep the plan ID and ownership record. Ownership history preserves
the target's evidence independently of the taker's plan. Applying, checking
and rolling back use stored evidence without running the lowerer or resolving
the member again.

Components that declare takes require the next free extension API level
at release. They declare that level in `component.json`. An older engine
refuses the component under the usual version rule. Existing components
keep their previous behavior.

## Ownership, solve and rollback

The winner supplies the cell's content and ownership under its ordinary
role, with any co-owners awarded among the survivors. A take grants the
target no share. When the winner changes and the content stays equal, use
the shared claims handover. Move ownership without a block write, keep the
original and record the handover in history. This applies in both directions.
Without a take the ordinary rule for equal content continues to apply.

The target sees the taken cell as its own even when both elements were
built in one plan and the target never wrote there. The snapshot gives
the target's own block and state. `ownBlocks` includes the cell.
`firstBlocks` gives the ground before any build under the rules for the
target's other cells. `builders` has no entry there. The solve sees neither
the taker's identity nor its design. Other elements see the taker and
its block. Record and replay the target's reads against these same answers.
Taking, moving or giving back a cell alone leaves the result of solving
the target unchanged and its saved solution current. The same holds
through an equal handover.

The engine predicts neighbor states across elements, including connections.
A neighboring cell of the target stays its own when a take changes that
state. The predicted change causes neither drift nor a stale solution.

Check and drift compare the cell with the taker's block while the take
holds. The target has no drift there. When the taker moves or goes away,
the next plan gives the cell back to the target and restores its block.
The original remains what stood there before any build. If the target
later leaves and the cell is restored, the restoration uses that original.

Each rollback restores the content immediately before the plan, including
state and payload, and reverses the corresponding ownership change. A
handover alone needs no block write in either direction. A partial or
staged rollback uses the changes actually applied. The ordinary checks
for intervening changes still apply.
