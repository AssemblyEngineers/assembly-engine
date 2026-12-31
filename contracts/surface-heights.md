# Surface heights

A surface role answers a height above the bottom of one cell. The kit supplies the
blocks. The extension supplies the exact request and decides where to place the
answer. A surface is a flat top across one cell, such as the top of a platform.
The answer describes geometry. Normal placement, support, ownership and world
limits still apply.

## Kit and design

Use the existing `Member.number` and `Element.number` for a design height, in blocks.
Integers, decimals and fractions read as the same reduced `Rational` when equal.
Use `Member.kitFile` and the existing effective kit lookup, including defaults.
No new design syntax is needed.

Version 1 kits keep their bytes, JSON, fingerprints and receipts. They need no
new solve. Use version 2 exactly when the kit has a nonempty `surfaces` record.
Editing a kit invalidates solves that recorded its bytes, including when adding surfaces.
Moving to version 2 requires a new minimum `ae` for the entire file.

```
kit sample {
  version = 2
  roles = { top = "demo:solid" }
  legend = { b = top }
  surfaces = {
    top = [
      { block = "demo:tile[side=bottom]" height = 1/2 },
      { block = "demo:layer[count=1]" height = 1/8 }
    ]
  }
}
```

Each surface name must name an existing role. Report a missing role at that name.
Its block is the full block, at height 1. Each surface adds a nonempty list of
partial variants with required `block` and `height` only. Heights are exact numbers
strictly between 0 and 1. Reject repeated names, duplicate heights and duplicate
completed states at the offending entry, including repeats of the full block.
Use the existing kit block checks. Complete omitted properties from the captured
registry only for comparison. Return blocks as written, including the full block.
Role lookup, legends, braces, sections and parts keep their ordinary meaning.

Version 2 `kit.schema.json` adds `surfaces` as a file-order array of
records with `name` and a `variants` array of `block` and `height`. Use the existing
block representation and reduced numerator/positive-denominator strings. Keep
derived values separate from the written kit. Formatting, editing and capture
preserve variant order and omitted properties. Older readers refuse version 2.

## What the registry can establish

A block name, a layer count or a sturdy face alone cannot establish height.
The kit author declares the height of each surface variant.
This is an assertion about the completed state, including a flat, full-width shape
from the cell base to that top. Show its source as `declared`. Without a registry,
show written values as unverified and withhold resolved answers. Never guess a
height or silently discard an unusable variant.

## Extension API and rounding

The surface methods on extension `kit.Kit` require API 0.5.29.
`hasSurface(Name)` requires API 0.5.30.
Existing implementations inherit an empty `surfaces()` and a `surface(Name)`
that fails as for a missing role. Keep `roles()`,
`hasRole` and `role` unchanged. Ownership roles registered through `Registry.role`
are separate. An extension package can ship a kit and expose its height member
without registering a new ownership class.

- `surfaces()` returns the explicit surface names in file order.
- `hasSurface(Name)` returns true for a role with declared partial heights and
  false for a role without partial heights or a missing role. It requires no
  registry. The default checks membership in `surfaces()`, so older implementations
  with the empty default list answer false for every name.
- `surface(Name)` returns the resolved variants in ascending height order.
- `wholeSurface(Name)` adapts a role without a list. The caller declares that its
  block is full. It offers only 1.

Use immutable results. Requests for a missing surface fail as for `Kit.role`. A surface exposes
its sorted variants (height, written block, source) and `nearest(Rational)`.
The latter gives the requested and actual heights, the signed difference
actual minus requested, the full block and its count, the optional partial top
and the blocks bottom to top. Use a reduced signed
fraction with arbitrary precision for the difference, since two valid
`Rational` values can have a difference outside its long fields.

For each integer n >= 0 and offered top t, a candidate is n full blocks followed
by one block of height t. Its height is n + t. Partial blocks never fill the
interior or combine inside a cell. The possible heights repeat every block and
can have gaps. A whole number uses only full blocks. For requests at or below
the smallest positive height, return that height. Zero and negative requests
are invalid. Handle an empty stack before asking. For heights below a reference
level, ask from a lower cell. Never return an empty stack for a positive request.

For a positive request compare the closest candidates below and above it, using
exact integer cross products with arbitrary precision. Include the preceding
whole height when positive. Pick the smaller absolute error, choosing the higher
candidate at equality, as in `Rational.round()`. Return an exact match unchanged.
Refuse an unrepresentable result or a stack outside the applicable cell budget
before allocating it. A single answer holds at most 262144 cells. A caller may
pass a smaller remaining budget to `nearest`. Apply the existing placement limits
to the resulting cells.
Show any nonzero difference with its sign. Do not round a second time.

## Capture and display

Use one resolver for `SiteKits`, `OpenKits`, `CapturedKits` and `KitView`. Both
solver and lowerer see the same frozen answers. When a solver asks for a surface
or whole surface, record the effective kit reference and digest before lookup.
Record the same kit evidence for either answer to `hasSurface`. A membership
question alone needs no registry evidence.
For a found surface, record registry evidence for all candidates, including
unchosen ones. With no registry, record its absence and refuse the resolved answer.
These observations survive a refusal the solver catches. A change to
any of these makes the solve stale. Ordinary role lookup keeps the existing
`dataFileDigest` contract for extensions that save a kit's digest in their payload.
A change that could alter the answer invalidates reuse. Keep existing files and extension
packages readable. Apply, check and rollback use recorded data without loading
extensions.

Use `ae [--json] kit heights <path> [--registry <digest>] [--role <name> --height <number>]` and
`ae/workspace/kitHeights` for Studio. Pass the project-relative path, optional
open text and optional role and height together. A named ordinary role in
such a query explicitly requests the whole-block adapter. Resolve against the
same captured site and open kit text. Show each surface's sorted heights within
a block, the full-block
repeat, block states and sources. Show ordinary roles as single blocks, with
whole-only heights when explicitly requested as full. For an
optional exact request show the stack, actual height and signed difference.
Use reduced fraction strings throughout the resolved response, with a leading
plus for positive differences in human output. Return findings
with source locations for invalid inputs. With no registry, show only written
values and the missing evidence. The CLI selects a stored dump by digest or prefix.
The workspace uses the current registry selection. Its params are `path` and optional
`text`, `role` and `height` strings. A role and its height must come together.

The workspace result and the CLI finished event's `result` hold the same object.
It gives `path`, `kit` as written, the selected `registry` digest or null, and
`surfaces` in file order. Each entry has `name` and ascending `variants` with
`block`, `height` and `source`. Height `1/1` supplies the repeat. A requested
ordinary role appears last. The optional `answer` has `role`, `requested`,
`actual`, `difference`, `fullCount`, `fullBlock`, `top` (variant or null)
and `stack`. Without a registry the surfaces array is empty and the answer is
null. The workspace returns parameter errors for malformed requests and request
failures with findings for invalid kits or requests.

The existing `ae/workspace/kit` accepts text alone and returns `KitRead`.
It can expose the written version 2 data but cannot
resolve registry facts. Studio should use the resolved response, including after
an unsaved edit, and discard stale answers.

## Conformance

Use a synthetic extension and synthetic families. Let F denote the full block,
H a half and E1 through E7 the seven partial eighths. Lists run bottom to top.

| Offered tops | Request | Stack | Actual | Difference |
| --- | --- | --- | --- | --- |
| F | 2 | F, F | 2 | 0 |
| F | 3/2 | F, F | 2 | +1/2 |
| F, H | 5/4 | F, H | 3/2 | +1/4 |
| F, H | 7/4 | F, F | 2 | +1/4 |
| F, E1 through E7 | 1.375 | F, E3 | 11/8 | 0 |
| F, E1 through E7 | 1/32 | E1 | 1/8 | +3/32 |
| F, H, E1 | 1/4 | E1 | 1/8 | -1/8 |
| F, H, E1 | 5/16 | H | 1/2 | +3/16 |
| F, 1/3 | 4/3 | F, 1/3 block | 4/3 | 0 |

Add golden fixtures under `engine/conformance/fixtures` for kit text, canonical
JSON, findings, registry evidence and extension answers. Cover unchanged version
1 bytes and solve reuse, old binaries and default implementations, missing evidence,
default properties, duplicate states and heights, missing roles, partial height 1,
ordinary lookup with and without a list, unused variants, nonpositive
requests, large denominators, cell limits and both sides of a tie. Check identical
answers under reordered variants, different locales and seeds. Check solve reuse
after kit, reference and evidence changes. Compare CLI and Studio output for the
same saved and unsaved input. Verify the new role alongside the line role of
ASS-574 without changing line sampling or orientation.

Check the project-relative query in a converted world when world support lands.
