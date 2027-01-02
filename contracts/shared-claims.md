# Separate assemblies and shared claims

This is an internal proposal. The shared claim records and activation protocol
may change before release. No public command enables `shared_claims`.
The commands below describe proposed behavior.

Read with [world files and shared
history](worlds.md) and the [synthetic cases](../engine/conformance/fixtures/shared-claims/README.md).

## Scope

Require the opt-in feature `shared_claims` in `.ae-world/format.json` before
admitting siblings or yields. Keep format 2, one world lock, one receipt sequence
and one ownership index. Key a cell by dimension and position. Each assembly
compiles, solves, plans, applies and rolls back separately. Keep local names,
bindings, data paths and releases local. A receipt identifies the acting assembly
even when the result restores a foreign owner.

Use the [world feature handshake](worlds.md#studio-handshake). Preserve the
existing rules for worlds without `shared_claims`. Enable only after the
readers support it. The default remains off. This feature can coexist
with [published values](published-values.md). A value is still readable
only within its own assembly.

## Commands

Run these commands in the world root. Creating or opening a world with
one assembly never asks to enable shared claims. Its files stay unchanged
by this feature. Adding the second assembly enables it as part of the
same operation. There is no separate enable command.

```sh
ae world add-assembly --assembly loft --dimension minecraft:overworld --min 0,16,0 --max 15,31,15 --preview
ae world add-assembly --assembly loft --dimension minecraft:overworld --min 0,16,0 --max 15,31,15 --confirm <fingerprint>
```

Use the name, dimension, inclusive corners and path checks of
[`ae world create`](worlds.md). Require a new assembly name and an absent
directory. Create `loft/assembly.ae` with the same spelling as creation.
Leave the other assemblies' designs and data alone. On first use, show
the new header, the change to `.ae-world/format.json`, the protection
record and the ownership files to be created or updated. Name the
assembly whose earlier cells need another apply before sharing. Say
that later work will depend on this feature and that undoing a conversion
will be refused once it is enabled. Adding further assemblies keeps the
existing feature list and history.

The first preview says: “Deleting an element used to leave its blocks
standing, but from now on in every assembly of this world it takes
them out and brings back what stood there or what another element
still claims.”

For add-assembly, return the canonical object in `preview`. Include the
operation `add-assembly`, root, world, assembly, dimension, min, max, inputs,
changes, warnings and refusals. Use inclusive position arrays. Inputs name
the checked files by path and fingerprint in `files`. On first use also bind
the complete checked design inventory and retained evidence by their
`design` and `retained` fingerprints. Give the exact new header in
`changes.header` and the before and after file fingerprints in
`changes.files`, using null for absence.

On first use include `changes.existing` for the original assembly,
`changes.features` with the before and after lists, and `changes.protections`
with the current named protections and exceptions in `share`, the added
unconditional boxes in `added` and the earlier boxes still protected in
`retained`. For later additions check all headers, the complete protection
pair and the ownership and history evidence. Publish only the new header
in its own directory. Do not reuse a name with a surviving protection share.

On success give the fingerprint of the preview alone and `confirmed` beside
it. Give the exact confirmation command in `next` only for a successful
preview. Confirmation reports the same checked changes. A refusal omits
the fingerprint and next command.

Check the first assembly's current design before enabling the feature.
Bind its declarations and check its components. Use that design alone
to determine its protections, even before the first fetch. Planning
still checks the snapshot and solved state. If a box depends on a
snapshot or a solved file, refuse and name the protection. Verify all
existing ownership evidence even when no current element needs it.

If the current boxes differ from the last published list, show the
unconditional boxes added and the earlier boxes still protected, by
dimension and inclusive corners. Show the current named protections
and their exceptions separately. Keep the previously published boxes in
force until that assembly's next plan replaces them. The server keeps
its list until the next apply publishes the replacement.

If it fails, show its own findings and the command to check it again,
for example `ae plan --assembly bay --snapshot <hash> --registry <hash>`.
Refuse the addition without changing any files.

Removing an assembly directory leaves its protections in force. To
remove those protections explicitly, name the absent assembly.

```sh
ae world drop-protections --assembly loft --preview
ae world drop-protections --assembly loft --confirm <fingerprint>
```

Show which boxes cease to protect cells in planning and which leave the
server list. Refuse a present assembly or a missing or unverified record.
This command leaves ownership and history alone.

The server keeps its previous list until the next apply publishes the
updated one. Print `ae apply <plan> --servers <file> --server <name>`
with the instruction to use a current plan of a remaining assembly.
Neither a preview nor a dry run updates the server.

If the removed assembly still owns built blocks, count their distinct
positions, including shared ownership. Say that the blocks stay in the
world and their records stay in history. To take them out, restore the
assembly folder, empty its design, plan and apply the removal, then
delete the folder. Other assemblies' surviving claims still apply.

Count each dimension and position once if the assembly owns the built
result or is one of its co-owners. Check the entire ownership index and
replay the applied changes. A hidden contribution alone does not own the
block. Refuse unverifiable ownership even when the count would be zero.

For drop-protections, return the canonical preview object in `preview`
with its fingerprint alongside it. Include the operation, root, world,
assembly, inputs, changes, warnings and refusals. Inputs map paths to
fingerprints of the checked headers, format, protection files and
ownership and history evidence. Changes give the resulting fingerprints
of both protection files, the number of built blocks and separate
`planning` and `server` lists of uncovered boxes with dimension and
inclusive corners. A blocked preview gives the refusal and omits the
fingerprint and confirmation command. For a successful preview give the
exact confirmation command in `next`, outside the fingerprint. On
confirmation report the checked changes and the next apply command.

Both commands use the [assembly change schema](schemas/world-assembly-change.schema.json)
and the preview and confirmation rules of
[`ae world convert`](worlds.md). Require exactly one of `--preview` and
`--confirm <fingerprint>`. With `--json`, return the preview as data with
the fingerprint and require the same explicit confirmation. Show the
operation, world, assembly, inputs, changes, warnings, refusals and exact
next command when confirmation is possible. The preview writes nothing.
Bind the fingerprint to the operation, arguments and checked inputs and
proposed changes. Recheck them under the world lock and then the publication
lock. Refuse pending work, changed evidence or a different fingerprint
before making the change. Neither command writes blocks or contacts a server.

## Protection shares

Keep one versioned record at `.ae-world/protection-shares.json` with the
world's publication and recovery data. At activation seed the existing
assembly from its checked current design. Refuse activation if the check
fails. The old server list omits protections with `allows`. Preserve
its unconditional boxes separately when they differ from the current
design. Keep them in the combined list and enforce them in planning
until the original assembly publishes its next plan. Never infer
exceptions from the old server list. Include the record in conversion
and undo with the same publication boundary.

Use canonical JSON with `format` equal to 1, the `world` name, and two
objects keyed by assembly. Each value of `shares` holds a `dimension`
and `protections` in protection name order. Each protection has `name`,
inclusive `min` and `max` positions, and optional `allows` with a
nonempty, sorted set of full element names of that assembly. Use code
point order. Keep an empty array for a published assembly with no boxes.
When activation finds a nonempty earlier server list different from
the current unconditional list, include that entire list in the
assembly's share as `previous`. Use the original server box format,
including each box's dimension and order. These unnamed boxes admit no
exceptions. Add them after the named protections when forming the
combined list. Omit `previous` on the next publication of that assembly.
The `published` object maps each publishing assembly to the fingerprint
of its canonical share. The root `fingerprint` covers the canonical
object with that member omitted.

Check the inventory and every share before replacing anything. Refuse
missing, unreadable or altered data, naming the affected assembly to
plan again when identifiable. An assembly absent from both objects has
no published share. Name it in planning only when it is a candidate.
Under the world lock replace only the acting assembly's share. Keep
shares of removed or renamed assemblies. To drop one, preview the
assembly and the boxes that would lose server protection and planning
protection separately. Count all boxes for planning. Require confirmation
by that name against the same record and check that the assembly is
still absent.

Preview and confirm under the world lock followed by the publication
lock. Reopen the assembly inventory and check the complete record and
server list each time. Refuse pending work. Confirmation must match both
sets of boxes as well as the name and fingerprint. A removed assembly's
share can be dropped even when both sets are empty.

For a foreign write check all published boxes and the current design of
each candidate. Either can block the write. Name both assemblies.
Only local elements can use `allows`. Send the server only unconditional
boxes under the world name. In assembly and protection name order, subtract
the already covered cells from each new box, cutting on x, y and z in
that order. Sort the disjoint result by minimum y, z, x and then dimension.
Use the dimension tie break only with `shared_claims`. A single assembly
produces the ordinary site bytes for the same protection identity.

### Interrupted publication

The durable decision at `.ae-world/.protection-shares-pending` commits
the shares, server list, coverage and plan together. With `shared_claims`
enabled, report it as `publish` for the whole world. Block new plans and
plan checks until `ae world settle` completes the decision. Editing,
design checks and solving keep their own input checks.

Settle from the world or any assembly under the world lock and then the
publication lock. Use the recorded bytes without compiling designs,
loading extensions or contacting a server. Verify all sources and
destinations before moving anything. Accept only a prefix of the order
shares, server list, coverage, new plan directory. On renewal keep the
original directory. Bind the previous coverage fingerprint or its absence
in the decision. For an older decision without that evidence, refuse to
replace a surviving coverage file. Refuse conflicting pending operations
or contradictory evidence and leave the decision in place. Retry from
the same decision until the files are durable, then remove it.

For confirmed removal use the same marker and canonical fingerprint
envelope. The payload contains only `remove` (the assembly name),
`before` and `after` (the share record fingerprints) and
`server_before` (the previous server list fingerprint). Install only
the shares and server list in that order. While the old record remains,
check that deleting exactly the named share produces the staged record.
Once installed, require that the new record omits the named share.
Settlement completes the recorded decision even if the assembly has
since returned. Leave all plans and coverage intact.

## Planning

Compare the selected assembly's finished contributions with finished foreign
designs at the same cells, including unbuilt ones. An unfinished element offers
no design claim. Check the latest relevant results against their inputs. If
coverage or freshness is uncertain, require the named assembly to refresh its
results before planning. Never start a foreign solve or give a solver access
to another assembly's claims.

Use both the new footprint and the acting assembly's previous contributions,
including hidden ones. Include affected units and supports. Read the files
under the world lock at plan and again before the transaction at apply.
Read each assembly's name, dimension and inclusive bounds once per check.
Keep the nested-world check even for distant assemblies. Read files named
`world.ae` inside them only to distinguish a nested world from ordinary
files. Count these reads separately from assembly headers. Other distant
designs and data require no content reads. Never hash or compile a distant
design for coverage, including an ordinary design named `world.ae`.

The design bound is separate from the cost of history. Use
[history selection](#history-selection-for-planning) for a new shared
comparison. Share each read within that plan across settlement checks,
saved solutions, claim replay and ownership checks. Discard the evidence
when planning ends. Start each new plan from disk. Before an apply
transaction, check the evidence again under the world lock.

Check the bounds of every design claim and its unit. For the candidate
test widen each bound by the longest direct support offset in the Engine
rules, currently one cell on each side. A support can lie outside the
assembly. Exclude a foreign design only when its dimension differs or
none of the affected cells meets the widened bounds. Check actual claims
and dependencies for each candidate. The existing physical checks on the
snapshot, including the search for a grounded component, still run.
Look up applied claims and dependencies by cell in ownership, regardless
of whether the current header has changed or disappeared.

For each remaining assembly hash all inputs its claims depend on. Reuse its
spatial index only on an exact fingerprint match. Otherwise recompute its
claims without solving and replace its part of the index. A stale or missing
solution blocks with AE4403 naming the assembly and what to solve. File size
and modification time cannot prove freshness. The index is a cache. Deleting
it changes speed only. An empty result must prove absence, including after a
move into the area. A design edit after the second read affects subsequent
plans and cannot change what this apply writes.

Bind only relevant foreign evidence to the plan, in canonical order.
A change outside this set leaves the plan bytes and ID identical with
otherwise identical inputs. Keep coverage evidence in a separate file
beside the plan, naming its ID and checked as strictly as the plan.
Exclude this file from the plan's bytes and ID. Planning again with the
same relevant evidence renews the coverage file for that ID.

Record the closed footprint and every admitted candidate, including
empty projections. Fingerprint the checked headers, source and data
inventories including absences, kits, bindings, component inputs,
snapshot and registry. Recheck coverage, claims, yields and the affected
history under the world lock before apply. Read every header again,
select candidates against the recorded footprint and compare their
exact fingerprints. Refuse any new, missing or changed candidate or
missing or invalid coverage evidence before any transaction, including
index-only work. Apply never runs extension code.

After a failed coverage check the caller may plan again once outside
the apply lock. Retry the apply only for the same plan ID. If the ID
changes, stop and show the new plan for review. If the second coverage
check fails, stop and name the assembly that keeps changing.

Use the existing composition rules across assembly boundaries. From weakest to
strongest the standings are yielding earth, air, firm earth, envelope and
structure. Keep existing name ties, equal content, merge and overlay rules.
Use full names in code point order. File order can settle a tie only within
one design file. A remaining conflict blocks the plan and names every
contender and cell in either build order.

The parent may settle a cross-assembly conflict in `world.ae`.

```ae
yields amber { to = [blue] }
```

At a conflict, require a direct yield in one direction for every pair of
distinct assemblies among the contenders before setting any aside. Report
AE4401 for all missing pairs. With complete pairs, set aside the contenders
that yield to a rival in this conflict and compose again. A yield through
an intermediate assembly has no effect. Warn each losing element with its cells and
the winner. Preserve ordinary ranking and local conflicts. Reject unknown,
repeated or self references and cycles before planning. A missing direct
yield leaves an unresolved conflict blocking.

## Applying and removing

Separate design comparison from the built result. For an apply, replace only
the acting assembly's contributions in the affected scope and compose with
surviving applied contributions. A finished foreign design can block a plan
but cannot place a block. Show the proposed built result and any difference
from the design winner in the review. Check both compositions for conflicts.

Keep the original content from before the first claim and every applied
contribution, including hidden and empty placements. Preserve full claimant,
role, standing, content, unit, support and receipt evidence. Record the
effective owner and shares separately. A gap contributes nothing. A clear
claims air. A hidden claimant can update or release its contribution even
when the visible cell stays unchanged. Record that change in history.

On release, recompute from remaining applied contributions. Restore the
winning content and ownership, or the exact original when none remain.
Never infer a contribution from the original or a current design. For an
equal block with a different winner, confirm ownership without a block write
and preserve the original. Validate foreign winners against checked
history. A foreign name alone never authorizes a placement or release.

Deleting a declaration releases its claims in every assembly, including
at a cell only that assembly ever claimed. In the plan review list
these take-outs separately from ordinary changes, by full element name
and distinct cell count. Count only cells where the visible block is
replaced by the surviving result or the original. Report an equal
handover as an ownership change. Do not report a hidden release as a
block removal.

Do not issue AE5009 for a complete restoration. The component's own
take-out remains available for its intended changes. When a block would
actually stand, keep the ordinary warning and remedy for a registered
take-out. Never say a block will stand when the plan removes it.
Before restoring a cell, require the recorded visible content in the
snapshot and the ordinary live check at apply. A hand edit stops the
write. A world without this feature keeps its ordinary release rule.

Use built supports and the ordered changes in this plan. A missing support
blocks the dependent and identifies the required apply when known. Preserve
unit, protection, drift and live checks. Refuse a change that strands an
existing dependent. Record support positions even when the request leaves
them untouched. Commit the contribution changes with the existing transaction
and recovery rules, including offline index-only changes.

Check each visible dependent and share against the proposed built support.
Keep hidden conditions for later exposure. Use only the contribution's
recorded conditions, never the dependent's current design, to prove a
change of content or primary owner. Check every condition independently.
An older contribution without conditions can retain an unchanged support
if the dependent was already visible and neither cell has drifted. For an
unproved change name both assemblies and both positions. Ask for a repeat
apply of the dependent first, with removal as the last remedy.

Changing only the conditions replaces the contribution and records a new
source without writing the block. An identical repeat preserves that source.
An inverse restores the exact earlier evidence, including missing conditions.

## Rolling back

Use recorded before and after evidence, including hidden claims, shares and
supports. Restore the exact preceding contribution set, visible content and
ownership. Check later surviving applies in the whole world for writes,
claim-only changes and dependencies on affected cells. Include local and
foreign receipts even if the visible state matches. Report the blocking
receipts, assemblies, cells and causes in history order and identify the
one to undo first. A refusal creates no receipt or transaction.

Order blockers by receipt, then position and cause. Distinguish writes,
claim-only changes, support and unit dependencies, later stages and refresh
boundaries. Include higher surviving stages of a blocking apply on the same
plan and server. Name the latest blocker to undo first. If it already left
cells behind or is an undone refresh, identify the obstacle without suggesting
another undo. Use the recorded assembly and dimension even if the header is
gone. A partial reversal retains only its skipped changes. Keep receipt-wide
supports when their assignment to individual surviving units is unknown.

Include support requirements of owners and shares that the inverse would
restore, even if the target released the dependent without writing. A later
handover can expose a hidden dependent while retaining its original source.
Attribute that dependency to the handover. For a partial reversal, check
the combined retained and restored cells in both directions. Require proof
for each changed support input, including the primary owner. An unchanged
input preserves the previous evidence. Without checked physics, only a
recorded block or same-owner alternative can prove a changed input. Refuse
unproved selections before preparing the inverse and when replaying it.

Keep existing settlement, reversal order and partial reversal rules. Require
complete evidence for the affected units. A later failed or fully undone
apply does not block. A rollback never recompiles or edits either design.

## Earlier history

For every enabled feature, verify the original conversion declaration by
rebuilding canonical `format.json` with `features` set to `[]`. Compare
its fingerprint with the sealed conversion inventory. Check every other
field, the original assembly identity and archive as before. Keep the
original identity in history even if its header disappears. Before enabling
a feature, tell the person that later work depends on it and undoing the
conversion will be refused. Undo requires the exact converted layout and
names the enabled features in the refusal.

Conversion alone establishes no hidden claims. Keep the checked original,
visible owner, content and supports of earlier records. Treat their
contribution sets as incomplete. An assembly can still plan and apply
alone where no other assembly claims the affected cells. Before sharing
such a cell, require the older assembly to apply again. Allow that refresh
even with a finished foreign design present, subject to the normal conflict
and support checks. A different assembly cannot perform the refresh.

The refresh covers every earlier live position of the acting assembly,
including releases, and records all its current contributions. Confirm
unchanged cells without writing. Warn before confirmation that earlier
applies cannot be undone past the refresh at shared cells. Refuse rollback
across that boundary even after later releases. Keep the boundary in history
if the refresh itself is undone. Check the immutable receipt rows, including
rolled-back applies, for a committed transition from non-null `before.legacy`
to `after.refresh` equal to that apply's ID. This transition alone establishes
the boundary. An inverse restores the exact earlier state, including null
`refresh`, without erasing the transition. Refuse undo of a pre-refresh
apply touching that position with AE4408 naming the refresh, even after
its inverse. Ignore failed and uncommitted refreshes. Never reconstruct the old
hidden set from current files or live blocks. If an original or visible
record cannot be proved, refuse instead of refreshing. Preserve earlier
receipts byte for byte.

## Records

Use canonical JSON and the world contract's strict checks. The following
lists give exact member sets. Every member is required, including empty
arrays and explicit nulls. Reuse `Position`, `Content` and `Owner` from
`schemas/plan-cells.schema.json`, with full names. Use receipt IDs from
`schemas/receipt.schema.json`. Sort positions by y, z, x, names by code
point and pairs lexicographically. Reject duplicates. All positions use
the enclosing dimension.

| Record | Members |
| --- | --- |
| Contribution | `element, role, standing, content, unit, supports, source, place`, optionally `conditions` |
| Result | `content, owner, co_owners` |
| State | `original, claims, result, legacy, refresh` |
| Plan row | `at, stage, design, intended, yields, before, after` |
| History row | `at, before, after` |
| Plan file | `format, features, world, assembly, dimension, rows, states, comparisons` |
| Receipt file | `format, features, world, assembly, dimension, roles, rows, states` |

Each contribution has a full element name, role resource ID or null for
an ownerless clear, and standing `yielding_earth`, `air`, `firm_earth`,
`envelope` or `structure`. Use the complete resolved content. The unit
is the sorted array of positions that must change together, including
the cell itself. Supports is the sorted array of required positions.
Source is the receipt that introduced this contribution, null for a
design or a new contribution awaiting the current apply. Sort claims by
element, one per element per cell. Retain the existing role declarations
and merge and overlay inputs in the checked registry and role table.

For a contribution with supports, record a nonempty `conditions` array in
declaration order, with physical rules first. Deduplicate identical conditions.
Each has exactly `side, non_free, blocks, sturdy, same_owner`. Side is the
lowercase direction from the dependent. Its one-step offsets must give
exactly the supports, allowing several conditions on one support. Blocks
is a sorted distinct array of block IDs. If a declaration uses a name
that cannot be recorded as a resource ID, refuse shared capture with
AE4407 and identify the declaration and name. For direct physical support and
gravity set `non_free` true, use empty blocks and set both other flags false.
The support must then be non-free under the checked physics rules. Otherwise
require a listed block, a sturdy face toward the dependent when allowed,
or the same primary element when `same_owner` is true. Require at least one
listed block or the sturdy alternative. Omit conditions for empty supports.
Older records can omit the array even with supports. Preserve that absence
when reading and writing those records.

Place is `[path,line,column]` for the element name in its design, using
the checked world-relative design path and one-based source coordinates,
or null when no source position exists. Capture it even for hidden claims.
For a same-file tie use the unique last position by line then column
only if every contender has a place in that file. Missing places, different
files or a tied last position leave the conflict unresolved. Recompose
applied claims using their recorded places, even after edits or deletion.
Never substitute current design order for the order at apply.

A result has complete content, an owner or null and a sorted array of
full co-owner names. A state has the original content, all contributions
and their composed result. With no claims the result restores the original
with null owner and no shares. Use null for a state with no ownership or
claims. For incomplete earlier evidence use an empty claims array and
the recorded result, with `legacy` the last earlier receipt for that cell.
Otherwise `legacy` is null. `refresh` is the receipt that closed the gap,
null before refresh or where no gap existed. Keep a refreshed empty state
as a boundary marker. Preserve the marker on subsequent changes. A plan
that refreshes a cell has a non-null before.legacy and null after.legacy
and after.refresh. Resolve after.refresh at receipt creation. A missing
before state takes its original from the checked pre-claim snapshot.

### Coverage proof

Use one canonical JSON file at `.ae-world/plans/<id>.coverage.json` for
each new shared plan. The file is a sibling of the plan directory. Never
look for it in imported history. Require a regular file without links in
the path. The exact members are `payload` and `fingerprint`, the SHA-256
fingerprint of the canonical payload bytes. The payload has exactly these
members.

| Member | Value |
| --- | --- |
| `format`, `world`, `assembly`, `dimension`, `features` | Format 2 and the exact checked world and plan identity |
| `plan_id` | Full plan ID from the directory and manifest |
| `manifest` | Fingerprint of the complete canonical manifest including `info` |
| `snapshot`, `registry` | Manifest `info.snapshot` and the fingerprint of `registry.json` |
| `footprint` | Sorted distinct positions of all checked claim rows across stages, including empty lookups |
| `candidates` | Map from each admitted assembly name, including the acting assembly, to an object with exactly `fingerprint` and `absent_data` |

Fingerprint the canonical object with exactly `files` and `reserved` for
each candidate. Files is the complete checked input inventory. Use triples
`[kind,path,fingerprint]` in code point order by kind then path. Use the
captured paths and kinds `design`, `data`, `lock`, `jar`, `snapshot` and
`registry`. Use the locked design bytes without editor buffers.
Include the world and assembly headers, designs, kits, data
and the assembly's bindings table. Use null for each observed absence,
including a missing table or lock. Require the selected snapshot and
registry once each, with the same fingerprints as in the payload.
Reserved is the complete solved-file inventory, with triples
`[path,regular,required_spelling]` in code point path order. Retain the
captured path, boolean and spelling string, including an empty spelling.
Reject duplicate keys in either inventory.

Use the inventory fingerprint for each candidate's `fingerprint`. Its
`absent_data` array lists every null data path in code point order,
including a missing bindings table. Binding can discover absent members
that a directory walk alone cannot name. On recheck, enumerate all data
independently and use these names only as keys for checking absences.
Never open a path supplied by the proof.

Build only from the locked comparison that produced the plan. Check the
full plan, including the claim rows, independently of the proof. On reuse
compare the complete plan identity and all covered files with the new
build. Require the stored snapshot to equal the one used for the new
comparison. Bind the proof to the manifest that actually stands. Replace
the whole proof atomically under the publication lock, even for an
unchanged ID. Never bless an old comparison by updating just its checksum
or fingerprints. A missing or invalid proof precludes apply until a fresh
comparison publishes a replacement.

Use the checked claim rows as the independent source of the footprint.
Select again from all current headers and compare the exact candidate
set. Capture all their inventories again without running extension code.
Require the proof to equal the canonical bytes regenerated from these
checks. Report AE4407 with the path and reason for invalid or missing
evidence. For a candidate difference name the assembly and require a
new plan. The checksum detects damage. As for other world records, the
store must be trusted against deliberate replacement of both the payload
and its checksum. The checksum alone cannot authenticate a comparison.

### Plan

Add `features` to the manifest and cover `claims.json` in `files` and
the plan ID. File identity matches the manifest, with `format` 2 and
the exact sorted world features. Include one row per touched position,
including support reads and unchanged competitors. The stage is the
zero-based stage index, 0 for an unstaged plan. Repeat a read in each
stage that needs it. Sort by stage then position. A change belongs to
one stage, together with its entire unit. An index-only plan uses stage 0.

Earlier records can lack the unit and support details needed to divide
reads between stages. If a plan with write stages touches such a record
of another assembly, require that assembly to apply again first. If the
acting assembly's refresh needs multiple stages, refuse the plan before
publication. Ask the person to apply the last built design again, or split
the change into separate plans. A refresh of an unchanged design records
the claims without sending a transaction. A plan with no write stages
uses the same checks as an unstaged plan, even with `--stage`.

Design lists the finished contributions. Intended is their composed result,
null for no design or a blocking conflict. Yields lists the applicable
direct pairs of assembly names, each `[loser,winner]`, for assemblies
represented in either composition at that position. Before and after
are the built states.
Carry forward unchanged sources. Leave the after state equal to before
on a conflict and mark the plan blocking. Cross-check every row against
the plan cells, order, stages and role declarations. Allow foreign names
only as checked contenders, contributions, results and shares. Keep
manifest elements, releases and data paths local. Include declarations for
all referenced roles. A foreign result must
follow from surviving applied evidence. Reject an unproved foreign name.

Bind releases to the affected before states in place of the global
`released_through` counter. Omit that field for this feature. For each
released name, the plan's before rows must cover its entire applied
footprint, including hidden and ownerless claims, live ownership and
shares. Under the lock compare that full set of positions with the
current set by name, including additions outside the plan rows. Exclude
only changes already committed by preceding stages of this plan. Reject
any difference with AE4406 before sending a request or changing the index.
Recheck the exact rows for the selected stage at apply, using preceding committed
stages for earlier changes. Check the same cells for new claims, including
previously empty lookups. A changed projection blocks even an offline
apply. Unrelated receipts do not invalidate the plan.

### Packed rows

Use one packed form for shared plans and one for shared receipts,
including inverses and failed proposals. Keep the chunk and acceptance
forms unchanged. Earlier records without this feature keep their
existing readers. A table belongs only to the file that contains it.

Write each receipt position as `[x,y,z,beforeId,afterId]` in the usual
position order. Write each plan position as
`[x,y,z,beforeId,afterId,comparisonId]` in stage then position order.
Use integer IDs. Zero means an absent state. Positive IDs are one-based
indices into the file's `states` array. Each entry is a state as above,
with the same recorded or proposed rules as its logical row. In each contribution,
write `unit` as null for a singleton unit consisting of the row's own
position. For a larger unit keep the full sorted list of absolute
positions. All other fields, including supports and source receipts,
keep their exact values.

The plan's `comparisons` array holds exactly `stage, design, intended,
yields` for each distinct comparison. Apply the same singleton unit
rule to design contributions. A comparison ID is always positive and
one-based. Each plan row expands to the full comparison and both states
at its own position. Preserve empty lookups and repeat all reads required
by each stage. Check the source and refresh rules on every use, even if
another row has already used the same state.

Visit the rows in order, before then after. Assign the next ID on the
first use of a distinct normalized state. Reuse that ID for every equal
state in this receipt. Compare the canonical bytes after replacing the
singleton unit with null. Assign comparison IDs independently in
first-use order by the same rule. Empty rows require empty tables.

On reading, require the exact tuple shape and valid positions. Reject
duplicate or unordered positions within each stage, negative or out-of-range IDs, unused
or duplicate entries, noncanonical first use and explicit singleton
units. Expand each null unit to the position in its row. Validate the
expanded states, role coverage, unit membership, transitions and
history exactly as for the logical rows. The plan and receipt fingerprints
cover the packed bytes. The [byte-exact example](../engine/conformance/fixtures/shared-claims/first.jsonl)
gives the plan, receipt and chunk in that order, one file per line.

### History and recovery

Add `features` and `claims` to each new receipt. The latter is the
fingerprint of `claims.json` beside the receipt. Use the same file identity
as the receipt and its request or index-only dimension. Store the exact
changed rows of the selected stage, sorted by position, with sources and
refresh markers resolved to this receipt where introduced. An inverse
exchanges the target's before and after states, retaining original source
IDs. Include all changes even when no request exists. A failed receipt
retains its proposed rows but contributes nothing. The receipt file's
`roles` is the exact map of role IDs referenced in its before and after
states, using the plan manifest's role declarations, including class,
scope and any running water permission. Copy declarations into the
fingerprinted file before sending. For an inverse use the target's
declarations referenced by the reversed rows. Validate them against the index and use them to complete
recovery without the plan. Missing or inconsistent declarations are
AE4407. Only a format 2 receipt with `shared_claims` and its checked
claim file may record a failed index-only change.

At apply, compare the result exactly with the checked plan. For a first
claim with a write, resolve its original to the request's observed
expectation if the only change is turned soil or leaf distance. Keep
the earlier original for an existing claim. A later release restores
the saved original. A later stage reads the committed state, and failed
proposals leave it alone. A claim can change without a write when the
visible block differs only by one of these game changes. Validate the
inverse against the named request's exact preimage and the reversed rows.
When reading
history, require the highest standing, eligible shares and a winner that
could have won among the recorded contenders. Check ordinary ranking and
file order first. A yield can settle only a conflict among the highest
contenders. Check that the winning assembly can resolve its own contenders.
For an overlay merge, check the participants and the recorded content.
The receipt carries neither the historical yield directions nor the family's
merge declarations. With the checked plan named by the receipt, a message
may say the result “was decided by” its recorded rule. Without that plan,
say the recorded winner “could have won”. A missing plan alone does not
invalidate complete shared history. Never use current rules to explain a
past result.

Add `features` and `claims` to the ownership manifest. Here `claims`
maps each companion path to its fingerprint. Use the chunk path from
`files` with `.own` replaced by `.claims.json`. Include chunks with only
hidden claims or refresh markers as well. Each companion has exactly
`format, features, world, dimension, rows`. Its rows have exactly
`at, state`, sorted by position. Require agreement with live ownership,
the original evidence and the last surviving receipt change. Keep
earlier incomplete records until refreshed. At feature activation, seed
incomplete states from verified live records under the world lock, using
the same pending publication protocol. A missing companion, bad
fingerprint or broken chain refuses use. Never accept a missing feature
record as a legacy gap.

At activation preserve the earlier receipt and acceptance bytes. Verify
the preceding manifest by reconstructing its canonical bytes without
the added features, companions, heads and `last`. Use the last acceptance's fingerprint
when it replaced the manifest while keeping the receipt pointer. Use the
sealed conversion identity and original local names for a manifest still
in the imported format. Historical names and confirmation plans retain
their recorded assembly and dimension when a sibling opens the world.

Prepare activation from exactly one existing assembly. Under the world
lock check the entire receipt sequence, acceptances, manifest and chunks.
Derive each incomplete state from its surviving numerical span and checked
history, in the recorded dimension. Retired and accepted spans contribute
no rows. For a reclaimed cell, activation and replay use only evidence
after the last ordinary acceptance at that position in that dimension.
Refuse missing originals or ambiguous live ownership. Prepare no
manifest for an unwritten index. For a written index keep the receipt
pointer, counters, IDs and numerical files, even when the companion table
is empty. Replace an imported manifest with full names and remove its
scope sidecar in the same publication. A preview only prepares these bytes
and the checked protection share. Recheck the inputs under the lock before
publication.

### Ownership history heads

For a written shared index require `heads` in
[`manifest.json`](schemas/index-manifest.schema.json). It is an ordered
array of `[id,fingerprint]` pairs, one per indexed change. Use the existing
receipt and acceptance IDs. Read receipts in sequence, placing acceptances
immediately after their receipt pointer in acceptance sequence order.
Include rolled-back applies and every committed inverse, even one leaving
all units in place. Failed, prepared and other uncommitted proposals have
no head. Check them as before. Only the proposed committed change can
extend the list during pending verification.

Store each [head](schemas/index-head.schema.json) at
`.ae-world/ownership/heads/<id>.json`. Fingerprint its complete canonical
JSON bytes, with no trailing newline. All fingerprints here use SHA-256
with the `sha256:` prefix. Derive the exact members from checked evidence.

| Member | Value |
| --- | --- |
| `format`, `world` | 2 and the checked world name, including for imported history |
| `id`, `kind` | The record ID and `apply`, `rollback` or `acceptance` |
| `dimension` | The request dimension, the offline receipt dimension or the acceptance dimension |
| `complete` | True when checked evidence establishes both path lists in full, independently of whether the record has claim rows |
| `body` | Fingerprint of the canonical record projection below |
| `claims`, `request` | Exact fingerprints of the receipt's `claims.json` and `request.json`, respectively, or null for each absent file. Both are null for an acceptance |
| `chunks`, `dependencies` | The two path lists below, including empty lists |
| `previous` | The preceding indexed change on each affected chunk, as specified below |

For a receipt retain every member except `ae_version` and `index` and set
`state` to `done`. Include the result, when present, and the original
spelling of imported names. For an acceptance retain every member except
`after`, including any inline claims. This keeps the head stable when an
apply is marked rolled back and avoids hashing the manifest through its
own head. Verify the actual states, target links and manifest fingerprints
separately. A null file fingerprint requires absence, including on disk.
Refuse a missing file where the record requires one.

Use distinct numerical chunk paths relative to `ownership/`, sorted by
code point in each list. For a position use the enclosing dimension and
floor division of x and z by 16 for the chunk, then of the chunk coordinates
by 32 for the region. Use the `.own` spelling even for a companion alone
or a path with no surviving file. Keep a path in both lists when applicable.

- `chunks` includes each claim row, every request cell, every confirmation
  and release chunk, all skipped positions in `left`, and every accepted
  record. Include all numerical spans started, retired, removed or reopened
  by the change, including earlier changes without claim rows. Use the
  recorded transition, including an inverse's checked selection, even
  when a later change erased the span. For a shared change require every
  numerical or companion path put or removed by the decision to be in
  this set, using the corresponding numerical spelling.
- `dependencies` includes every request unit member, every recorded receipt
  support, and all unit members and supports of every contribution on
  either side of every changed row, including hidden contributions.
  For a skipped unit include all its members from the target request.
  Use the recorded positions even outside the assembly bounds. A null
  unit supplies no additional positions.

At activation derive a head for every earlier indexed change from the
checked history. Keep the old record bytes. An ordinary apply can establish
its paths through the request, recorded supports, confirmations, releases
and numerical spans. An ordinary acceptance lists its retired records.
For an earlier inverse check the target, the whole skipped units and the
spans the inverse actually changed. An ordinary inverse can change spans
only in the target's request, confirmation and release chunks. When the
inverse's request and skipped positions already cover all those chunks,
the path list is complete even without the exact span selection. Otherwise
the target's chunks alone cannot identify which spans an inverse reopened.
If the checked transition leaves affected paths unknown,
set `complete` to false and include all known paths. Preserve existing
refusals for gaps. A missing shared record cannot become incomplete.
An unwritten index has no manifest or heads. A first indexed change starts
from an empty list. Worlds without `shared_claims` have no heads.

#### Per-chunk history

The head is the indexed part of a receipt or acceptance. It binds the
record and its links together without changing the recorded request,
result or earlier receipt bytes. Use the same dimension, region and chunk
key as the numerical index. A chunk link covers every section of that
chunk. A position within it uses the section containing its y coordinate
(floor division by 16). Never join coordinates across dimensions.

In each head require `previous`, an object keyed by the union of
`chunks` and `dependencies`. For an incomplete earlier inverse include
every possible affected path of its target as well. Use the same canonical
paths as above and include each key exactly once. A value is null for the
first change on that path. Otherwise it is the immediately preceding
`[id,fingerprint]` pair from the ordered heads, using the fingerprint of
that earlier head's complete bytes. No change on any path gives `{}`.

In the shared ownership manifest require `last`, an object on the same
keys, covering the union over the whole history. Its value for each path
is the last such pair, even when a release, acceptance or inverse emptied
that chunk and no numerical or companion file remains. An empty history
has `last: {}`. These objects use canonical JSON key order. For example,
if the first apply writes P and the next one removes it, the first head
maps P's chunk to null. The second maps it to the first head's pair, and
`last` maps it to the second. A write in another dimension starts its own
chain. The links contain only paths, change IDs and fingerprints.

Given the checked heads in order, rebuild `last` from those heads alone.
For each key of each `previous` object, replace the current value with
that head's pair. No receipt or chunk file is needed to derive this map.
This rule does not permit repairing a missing or incorrect map during
verification. A future ownership format can store the same entries by
region without changing any head or receipt.

Derive the links in checked history order, starting with an empty map.
For each change take the previous values before replacing them with its
own pair. Include every indexed inverse, without erasing the apply it
reversed. An indexed acceptance advances the paths it touches. A failed
or uncommitted apply advances none. Treat a committed change recovered
after interruption exactly once, using the retained preceding manifest.
Verify the exact keys, order, pairs and digests from checked evidence.
Refuse a missing, extra, stale or substituted link with AE4407, including
one that skips a change, points forward or refers to another chunk.

An ordinary world written by ae 0.6.0 or 0.7.0 has no links. Use its full
history and existing checks. At activation derive the links for the
checked earlier history without rewriting those records. A missing link
in a shared world is never a reason to try an older format. An absent
key means no indexed change touched that chunk only after checking the
complete inventory. For incomplete earlier evidence, read the whole
record and its target as above. If the extent cannot be proved, use full
replay. Planning still checks every head and the manifest. A future
reader may follow the links to select bodies, but the links alone do not
authorize omitting any checks here.

For a full check read the entire history, including all bodies, requests,
claim files, acceptances and ownership evidence. Independently derive the
ordered pairs and compare the exact head bytes, paths and fingerprints.
Refuse missing, extra, linked, noncanonical, duplicated, reordered or
inconsistent evidence with AE4407. Require this check for apply, including
offline work and preflight, rollback, settlement, recovery, activation,
drift acceptance and world changes. Only the following planning exception
permits omitting evidence.

### History selection for planning

Use this exception only while compiling a shared plan, including preview,
publication and renewal of an existing plan ID. Keep the world lock
throughout. A plan check outside compilation retains its existing checks.
Selection changes the amount read. For intact evidence require the same
comparison, findings, plan bytes, ID and coverage as full replay.

**Inventory**

First check settlement across the world. Refuse pending publication,
index work, prepared or unindexed successful receipts and other unresolved
operations as before. Never use selection to settle a decision.
Check the exact history and ownership trees, including the converted
prefix where applicable. Require the usual regular files, safe paths,
sequence numbers and file sets. Check all receipts, including failures,
for identity, state, kind, index status, declarations and links. Require
all declared files and check every declared absence, even for a change
outside the area.

Read every `receipt.json`, acceptance and head. Check the manifest,
including its binding to the last indexed receipt or replacing acceptance,
the tables and every numerical and companion file. Check their exact
fingerprints, identities, layouts and records. Use the checked receipt
and acceptance sequence to match the ordered head pairs and paths.
Validate every head against its schema and canonical bytes, its manifest
fingerprint, world, ID, kind, dimension, path lists and the declarations
and body projection available from the record. Check the actual states,
inverse links and acceptance pointers separately. The head omits the
assembly, target and pointer and normalizes the receipt state. An
acceptance carries its claims inline. These facts require reading the
records even when no request or separate claims file is needed.

**Selection**

1. Start with every acting design position, including unchanged and
   hidden setters, and every previous live position of the acting
   assembly in the selected dimension. Scan the checked ownership and
   companion records for owners, shares and all contributions, including
   hidden and ownerless ones, earlier incomplete states and names being
   released. Include positions outside today's bounds and positions
   absent from the new design. A head cannot establish absence by name.
   Include empty lookups and any additional cells required by placement,
   saved solution checks or other plan inputs.
2. Close the positions under the existing comparison rules. Follow
   whole units, supports and their dependents in both directions,
   snapshot partners and original dependencies. Include the applied
   evidence even for a missing or narrowed header. Test all headers
   against the growing footprint and admit newly reached candidates.
   Use the exact input and freshness checks above. A history read alone
   grants no design access. Never read designs or results from an
   unreachable assembly beyond the required header and nested-world
   checks. Published values stay within their own assembly.
3. Convert required positions to numerical chunk paths in their
   recorded dimensions. Select every change whose `chunks` or
   `dependencies` intersects these paths, including retired spans,
   rolled-back applies, hidden changes and acceptances. Check both
   lists even if no file survives at the path. A complete earlier head
   works like any other complete head. Read every incomplete change
   in full with its target and include all possible affected paths,
   including the target's request, confirmation and release chunks.
   Treat an unknown selection as possible throughout that bound.
   For a complete head, an empty list contributes no paths.
   A missing or invalid head is an error.
4. Include all failed proposals for full verification. They have no
   head and never advance replay. Follow links in both directions
   between an apply and its inverses and between an acceptance and
   its receipt pointer. Include the receipts and changes needed to
   prove each selected transition, including sources, originals,
   refreshes, numerical span endpoints, skipped units and intervening
   acceptances. Include all evidence required by a check by name,
   plan, stage or other key that the path lists cannot answer.
   Check the permanent role declarations against the plan even when
   the role first appeared outside the footprint.
5. For each selected change add both path lists and any further paths
   required by its checked evidence. Repeat selection and dependency
   discovery until no required position, path or change remains
   unexamined. Keep whole chunks used for reading history separate
   from the exact positions used for design admission and coverage.
   If any required evidence cannot be isolated, use full replay.
   Refuse an unproved result.

**Verification**

Read the complete request and claims files of each selected change
where present. Apply all normal checks to every file read, including
exact fingerprints, canonical forms, declarations, units, supports,
results and the entire transition. Independently derive each selected
head from the checked evidence and compare all its bytes. Replay in
the original order from the checked earlier boundary, including
acceptances at their pointers. Prove the before and after states,
originals, ownership, dependencies and agreement with the installed
index for the selected evidence. Never fill a gap from the final
index or infer a transition from a head. Do not use a cache, saved
coverage or an optional check to establish absence.

Only a complete, disconnected indexed change may leave its separate
`request.json` or `claims.json` unread. With the inventory intact,
damage confined to those unread bytes can go undetected in that plan.
The plan makes no claim about those bytes. A later selection that
needs them or a full check must refuse damaged evidence with AE4407
before publication or mutation. Missing files, links, unexpected
files, changed heads and other inventory errors still refuse every
plan. As with coverage, this relies on a trusted store. A manifest
fingerprint binds the recorded projection. It cannot prove that a
deliberately replaced head and matching manifest describe an unread
body. Only reading the body and deriving the projection can check
that agreement.

### Interrupted activation

Use the world lock and then the publication lock for both checks and
confirmation. Bind the checked design inputs, the new header, the earlier
history and the exact file changes. Refuse changes even if the resulting
protections would be identical. The new assembly has no published share.

Stage the new files under `.ae-world/.activation-next`. The durable
decision at `.ae-world/.activation-pending` uses the same canonical
fingerprint envelope as protection publication. Its payload names the
world, both assemblies, the checked inputs, the retained history and
the before and after fingerprints of each target. Absence is explicit.
While that marker exists, refuse ordinary opening and writing, including
through a retained view. Recovery takes the same existing locks from the
world root, without opening a partial world or compiling a design.

Check all remaining sources, destinations and retained evidence before
moving anything. Accept only a prefix of this order: shares, server list,
companions in path order, heads in path order, manifest, removal of the
imported scope if present, new assembly directory containing only its
header, format.
Refuse competing pending work, missing locks, extra files or inconsistent
evidence. Force each change and its parents before advancing. Remove the
marker only after the whole result is durable. A retry completes the same
decision, or finds it already complete. Uncommitted staging alone changes
no world data.

Bind every new head, its prior absence and the manifest in the preview and
activation decision. Recheck the retained inputs, including absent files,
and derive the same heads before confirmation and recovery. Verify the
original manifest fingerprint even after installation by projecting away
`features`, `claims`, `heads` and `last` as above. Refuse a changed prefix or
unexpected head before moving any file.

### Pending history

Durably publish the receipt evidence with the prepared receipt before
sending any request. Under the world lock use the existing pending index
protocol for both chunk types, the new head and the manifest. Cover every
companion put or removal in `pending.json`. Publish chunks and any acceptance
before the head, then the manifest. Mark the receipt indexed before
clearing the marker. For an index-only change the durable pending marker
commits the change. Before that point discard
uncommitted staging and settle the prepared receipt as failed.

For each shared decision add `before` to
[`pending.json`](schemas/index-pending.schema.json). Use the exact previous
manifest fingerprint, or null for an unwritten index. Before publishing
the pending marker, retain the previous bytes under
`ownership/staged/<digest>` using the
same 64 hexadecimal digits as for a staged put. Force them with the other
staged files. This copy has no destination in `files`. Keep it until the
marker is durably cleared, then remove it with the remaining staging.
Without a marker, leftover staging authorizes no action.

For a receipt exclude the proposed receipt from the preceding history.
For an acceptance exclude only the proposed acceptance. Check the previous
manifest against that history, including its last receipt or acceptance
fingerprint and the activation projection where applicable. Require the
retained bytes for non-null `before` even when the new manifest is already
installed. For null require an unwritten preceding index. Accept only the
exact preceding manifest or its absence as recorded, or the exact proposed
manifest at the destination.

Check all prior heads against the preceding history and require their
ordered pairs unchanged in the proposal. Require exactly one appended
pair and exactly one new head put in `files`, matching the proposed
record. For apply, rollback and acceptance, bind its `previous` and the
resulting `last` in the same decision as the head and manifest. Keep all
unaffected entries unchanged. Activation publishes the whole map in
its own decision. Check both maps again during recovery, never advancing
one without the other. Verify the staged or installed head against the checked body,
the full proposed history and the exact chunk puts and removals. Require
the new path absent before publication or already installed with the
decision's exact bytes during recovery. Refuse an altered prefix, missing
prior bytes, unexpected file or inconsistent result before moving anything
or clearing the marker. Repeat these checks on every recovery, even after
the receipt is indexed or the target marked rolled back.

### Receipt decisions

For a write, prepare the original transaction and the claim file together.
Keep the world lock from the final comparison through submission and
publication. Record a known result before staging the index. A done
receipt with its recorded request fingerprint commits the write, even
if staging has yet to begin. Its pending marker names that receipt and
the proposed files and manifest. Use the same `prepared` fingerprint as
for an offline change, also removing `result` when reconstructing the
prepared form. A prepared sent receipt requires a
lookup of its original key. A pending write requires the done receipt
and never authorizes a second submission.
Use the selected request's stage, supports, rollback order, confirmations
and releases. Record the transaction fingerprint and the claim fingerprint
in the same receipt. With the checked plan, compare the ordered units and
their boundaries, the selected changes and their role declarations, and
the chunks against the ownership before this request. Check failed
proposals too. Without the plan, match each write to a change of visible
content and each confirmation to an unwritten change of ownership.
Require a plan transaction with distinct positions and a complete rollback
order. Check the transaction's expectations against the visible before
states before preparing it. Stage zero records every live release chunk,
including those with writes in later stages.

For an offline shared change, the marker also carries `prepared`, the
fingerprint of the canonical prepared `receipt.json` without the
informational `ae_version` label. Preserve the label on disk. On recovery
reconstruct that form from the checked receipt by setting `state` to
`prepared` and removing `index` and `ae_version`. Verify its fingerprint
even if the receipt has already been indexed. This binds the recorded assembly,
dimension, plan, server and claims to the decision. The receipt omits
`stage` because it sends no request, even if the plan used `--stage`.

Record the plan's confirmation chunks and the chunks holding live owners
or shares of released names. Check both against the plan and the previous
index before the decision. The receipt's claim rows cover hidden and
ownerless changes too. Without the plan, verify confirmations from the
visible transitions and check releases against the earlier ownership.
The prepared fingerprint binds the exact release selection, since a name
can remain declared without placing a block.

Retire the old numerical span and start a new one when the primary owner,
role or shares change. Keep the old span for hidden changes. Retain retired
records in `.own` and remove a companion when its last state disappears.
Keep a companion with an empty refresh boundary. A first claim can create
the manifest and both kinds of chunk in one decision.

On recovery verify the receipt, its file, request and pending fingerprints.
For an uncertain transaction reconcile the original key first. A failed
transaction leaves the old index. A committed transaction completes the
recorded change once, even without the plan. Resume a pending publication
from verified staged or already installed bytes. Refuse inconsistent,
missing or ambiguous evidence and leave the root unsettled. Never derive
missing claims from a design, issue another apply or silently drop a
hidden contribution. Apply the same rules to rollback.

For a sent inverse, use the target's recorded assembly, dimension, plan
and server. Reverse the request in its recorded undo order, with each
unit reversed. Retain the usual live checks and record any skipped units
in `left`. Omit their rows from the inverse, including their ownership
changes. Reverse all other rows, including unwritten changes. Check the
inverse against the original request and exact claims before submission
and during recovery. A permitted water or soil observation changes the
request expectation alone. The restored owner's recorded role determines
running water permission for the inverse's writes.

If all units stay, record the skipped cells and publish the remaining
reversal without a request, using the offline decision. A sent inverse
uses the write marker. Its receipt identifies the target. A failed
inverse leaves the target done and the index intact. A committed inverse
marks the target rolled back and restores only the selected spans, even
where a skipped cell shares their chunk. The same decision covers any
emptied chunks. Recovery checks the target, selection and dependencies
before lookup or publication and never sends another inverse.

For an index-only inverse, check the whole history under the world lock.
Use the target's assembly, dimension, plan ID and server, even when a
sibling opens the world. Record a rollback naming the apply in
`rolls_back`, with no request, skipped cells or stage. Restore the
preceding spans by removing the target's starts and reopening its
retirements. Keep the numerical tables and counters. Include removal of
an emptied numerical chunk in the same decision as the companion changes.
Only an offline inverse adds `rolls_back` to the marker. It must match the
receipt's target. Removing a numerical chunk requires a checked inverse.
Before that decision a failed inverse leaves the target done. After it,
complete the inverse, mark the target rolled back and record the new
index before clearing the marker. On replay, check the original target,
the exact inverse and the intervening dependencies again. A repeated
rollback of the same apply is refused.

## Drift acceptance

Use `ae index diff --snapshot <hash>` to check the world against the
stored snapshot. Name the assembly of each drifting record and the
other contributors at shared cells. This comparison writes nothing.

Use `ae index accept-drift --assembly bay --snapshot <hash>` to retire
only eligible records of bay. With one assembly its name is optional.
With several assemblies, an omitted name refuses and prints the complete
command for each available assembly with the supplied snapshot. An
unknown name refuses and lists the available names. Use the selected
assembly regardless of the working directory. Check the complete
history under the world lock, then restrict the acceptance to that
assembly. Report shared cells involving it, including the other assembly
names, without changing any contribution or ownership at those cells.
Leave records belonging only to another assembly untouched.

Before changing any record, classify each selected cell under the lock
using its complete applied contributions, including hidden and empty
claims. Include the visible owners of incomplete earlier records.
Refuse acceptance at a cell claimed by several assemblies with AE4410.
Leave all its records intact. Name the cell and assemblies and give both
options. Put the block back, or change the designs and apply until only
one assembly claims it, then accept. Unbuilt designs alone do not make
an applied cell shared.

Accept eligible unshared cells in the same step. Retire their ownership
and all contributions together, including hidden claims from the same
assembly. Keep the receipt pointer and the existing acceptance sequence.
Extend the acceptance record with `features` and `claims`, the sorted
history rows for accepted cells only. Keep the existing dimension.
A retired state becomes
null, except that a refresh marker survives with empty claims, the
observed content as original and result, null owner and no shares.
Publish the acceptance and companion changes together using the pending
index protocol. Include accepted rows in evidence checks so retired
contributions cannot reappear through replay or rollback. If every cell
is refused, create no acceptance or pending change.

Read the accepted rows at their receipt pointer, in acceptance order,
before the next receipt. Each row must match the complete preceding
state and exactly one retired live record in the same dimension.
Check the owner, role, shares, start receipt and expected content.
The acceptance closes that span even if a later apply restores the
same block. Block an inverse crossing the acceptance at that cell.
The pending decision names the acceptance, manifest and changed chunks
and companions. It has no receipt, prepared fingerprint or rollback
target. Verify the proposed history before installing it or clearing
the decision on recovery.

## Findings

Use these codes for this feature. Report full names and dimension and
position where applicable. Sort by position then full name. Keep existing
local conflict, support, protection and live-state findings.

Use the words assembly, element, cell, plan and applied change in messages.
Give the next command with the assembly or applied change filled in when
known. For a new plan use `ae plan --assembly bay --snapshot <hash> --registry <hash>`.
For another apply, give that command followed by
`ae apply <plan> --servers <file> --server <name>` using the new plan.
For a missing or stale solution, name the element and use
`ae solve --assembly bay --stale`. For a later change that can be undone,
give `ae rollback <receipt> --servers <file> --server <name>` with its ID.
For drift, use `ae index accept-drift --assembly bay --snapshot <hash>` with a fresh snapshot
after the changes. During recovery, give `ae world settle` after the repair.

For AE4404 and AE4405 say that applying the unchanged design again writes
no blocks when nothing changed. Name the earlier applied change at each
cell. The repeat apply prevents undo of that change and earlier changes
touching the cell, even if the repeat apply itself is undone.

| Code | Severity | Condition and required message |
| --- | --- | --- |
| AE4400 | Error | Invalid yield. Name the declaration and reason. |
| AE4401 | Error | Cross-assembly conflict. List contenders and both possible yield lines for each unresolved pair. |
| AE4402 | Warning | Yielded cells. Name the losing element and winner. |
| AE4403 | Error | Missing or stale solution for a relevant assembly. Name the assembly and what to solve. |
| AE4404 | Error | Incomplete earlier claims. Name the older assembly to apply again before sharing. |
| AE4405 | Warning | Refresh limits rollback. Name affected cells and earlier receipts before confirmation. |
| AE4406 | Error | Blocks or records of applied changes differ from the plan. Identify the cell and require a new plan. |
| AE4407 | Error | Unprovable claim evidence. Name the offending path and reason. |
| AE4408 | Error | Rollback blocked by a later claim change or refresh boundary. Identify the receipt and cause. |
| AE4409 | Error | Missing or lost support across assemblies. Name the dependent, support and required apply or removal. |
| AE4410 | Error | Shared drift. Name the cell and assemblies and give both remedies above. |
