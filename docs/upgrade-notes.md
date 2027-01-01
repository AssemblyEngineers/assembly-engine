# Upgrade notes

What to do before and after an update of `ae`, what changes for extensions that use newer calls,
and what an older `ae` can no longer read.

## Inherited settings

After upgrading the Engine, old solved files with omitted members that inherit settings
may need one more solve, even on an unchanged built site. Upgrade the Engine first, and
convert the site with `ae world convert` if the new version asks for it. Then run
`ae solve --assembly <name> --stale` and accept the results before replacing components
that change inherited bindings. If you already changed both, explicitly solve the affected elements
and their readers before planning.

To return to an older Engine, keep a backup, restore compatible components and remove
the affected newer solved files before solving again. An older Engine reports `AE3005 invalid`
for the new evidence. Removing a file loses its reviewed answer. Follow these steps for
served jobs too, since an older client can offer to replace a newer file.

## Written ends

Authoring API 0.2.15 adds `peersAtEnds`. Upgrade the Engine before installing solvers
that use it. Solved files under `data/solved` can contain `peerEnds` in the context or
its `proposed` part. Older Engines report `AE3005 invalid` for these files. Back them
up before downgrading, restore compatible components and files, or remove the affected
files and solve again. Refuse older served replacements over unreadable evidence.

Proposed views require guarded acceptance of the entire review, including empty answers.
The client must hold the checked inputs through commit and run `ae check-solve` again
at acceptance. Studio needs guarded acceptance support (ASS-598) before an extension
producing such offers ships. Studio at `7300f797` cannot read `solveGuard` and leaves
the job at “Solving”. Other older clients may report a generic invalid result.

## New element protections

Authoring API 0.2.16 adds `Problem.protectionsForNewElement()`. Upgrade the Engine before
installing solvers that use it. The question requires guarded acceptance, including when
the list is empty. Older Engines report `AE3005 invalid` for solved files that record the
answer. Back up these files before downgrading and restore compatible components and files
before solving again.

## Kit references

Authoring API 0.2.17 adds `Problem.kitReference(member)` so a solver can reuse the
target's kit reference in a proposed edit. A change to the reference makes the solution
stale even when the files have identical bytes.

Upgrade the Engine before installing solvers that ask for kit references. Solved files
record these answers in `kitReferences` even when the kit is absent. Older Engines reject
these files. Back them up before downgrading and restore compatible components and solved
files before solving again.

## Kit surface heights

Version 2 kits add partial heights to existing roles through `surfaces`. Each role
still supplies the full block for ordinary lookup and painting. A move to version 2
requires an `ae` that reads version 2 for the entire kit, including every ordinary
use. Keep version 1 for kits without partial heights.

Extension API 0.5.29 adds `Kit.surfaces()`, `Kit.surface(name)` and
`Kit.wholeSurface(name)`. A solve that asks for a surface records its kit reference,
file digest and the registry evidence of every candidate. Older engines reject
solved files with this evidence. Existing version 1 kits need no new solve.

Run `ae kit heights bay/data/kits/sample.aekit --registry <digest> --role top --height 4/3`
to inspect the declared variants and nearest stack, where `bay` is the assembly that has
the kit. Without a registry the command
shows unverified values. The [surface heights contract](../contracts/surface-heights.md)
describes the workspace request and exact rounding.

## Tool peers

Authoring API 0.2.18 adds overloads of `Tool.begin` and `Tool.scratch` that take a
`ToolView`. If the capture cannot supply a complete peer view, `ToolView.peers()`
returns an empty optional. A present view can answer a query with no matches.
Use `ToolView.setting(group, setting)` to read a setting of the assembly from the same capture
as the picks. An empty optional means the capture cannot answer. A present setting
can be unwritten, in which case a scalar `OrDefault` read uses its registered default.
Setting availability is independent of peer availability.

The draft with only peers used a single-component `ToolView` record. The record now
also carries a settings reader. Update single-component record patterns when compiling
against this draft. The original constructor and `peers()` accessor remain available.

## Published values

Extension API 0.5.35 and authoring API 0.2.22 add [published values](../contracts/published-values.md).
Set the component's API levels before using these declarations and solver calls.
Enable `published_values` in the world's feature list after checking client support.
A solver can read a declared integer or position set from another element in the
same assembly. When the producer solves again, a reader can keep its solution
if the requested values and its other inputs still match.

## Sequence previews

Authoring API 0.2.20 adds [aspect picks](../contracts/aspect-picks.md). Update the
client before publishing tools that use qualified matches or empty candidate lists.
Existing kind-only picks keep their constructor and wire format.

Authoring API 0.2.19 adds [sequence previews and explicit heights](../contracts/sequence-preview.md).
Declare a sequence with a `SequencePreviewTool` and return a `SequencePreviewSession`.
The worker uses the opening capture for each draft. Studio supported them before the
Engine release that added this API.
