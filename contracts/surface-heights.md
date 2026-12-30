# Surface heights (ASS-780 proposal)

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

Keep version 1 kits and their JSON byte for byte. In version 2 add a required
nonempty `surfaces` record to the kit entry. Keep the other fields and rules.

```
kit sample {
  version = 2
  roles = { base = "demo:solid" }
  legend = { b = base }
  surfaces = {
    top = [
      { block = "demo:solid" height = 1 },
      { block = "demo:tile[side=bottom]" height = 1/2 },
      { block = "demo:layer[count=1]" height = 1/8 }
    ]
  }
}
```

Each surface name denotes a nonempty list of records with required `block` and
optional `height` only. Require exactly one full block and at most one block per
distinct effective height. Heights are exact numbers in (0, 1]. Use the existing
kit block checks and complete omitted properties from the captured registry for
lookup and placement. Reject repeated names, duplicate completed states, duplicate
heights and missing full blocks at the offending entry. A surface name is distinct
from every ordinary role and brace. It cannot paint a legend or a part cell.
An ordinary role still names one block, including when used in a version 2 kit.

Version 2 `kit.schema.json` adds `surfaces` as a file-order array of
records with `name` and a `variants` array of `block` and optional `height`. Use the existing
block representation as written. Omit absent heights and write present ones as
reduced numerator/positive-denominator strings, including `1/1`. Keep derived
values separate from the written kit. Formatting, editing and capture preserve
variant order and omitted fields. Older readers refuse version 2.

## What the registry can establish

At Engine revision 9fc6bcc4, `registry-dump.schema.json` and sync `Registry.Family`
give property domains, defaults and traits. `Registry.Traits` covers block entities,
support, partners, sturdy faces, replaceability and connection exceptions. The
versioned `SturdyTrait` tests faces. None supplies a top coordinate or proves a flat
shape. A block name, a layer count or a sturdy face alone cannot establish height.

For existing dumps, require a kit author's explicit height for each surface variant.
This is an assertion about the completed state, including a flat, full-width shape
from the cell base to that top. Show its source as `declared`. Without a registry,
show written values as unverified and withhold resolved answers. Never guess a
height or silently discard an unusable variant.

Propose an optional `surface` trait in a future negotiated dump format. Use a
canonical list keyed by complete state, with at most one result per state.
The result is a reduced rational height or `unsupported`. Versioned sync code
may supply a height only for a proven context-independent outline shape whose
union is exactly the unit footprint times [0, height]. Use the block's outline
for the visible top, including thin layers. Collision height can differ. Reject
empty, offset, stepped, overhanging or context-dependent shapes as unsupported
when known. For unknown shapes omit the evidence. Convert coordinates exactly
or leave them unknown if outside the `Rational` range. A sample in an empty world
alone cannot prove independence.

Prefer registry evidence for the completed state. A matching declaration is
allowed, a conflicting one or an unsupported state is a finding. Missing
evidence requires an explicit declaration. Report the source as `registry` or
`declared`. Keep game types in versioned sync modules. Agree on the shape source,
proof of independence, dump negotiation and family fingerprints before adding
this trait. The current closed schema cannot accept it unchanged.

## Extension API and rounding

Add default methods to extension `kit.Kit` under a new minimum API version.
Existing implementations may report unsupported operations. Keep `roles()`,
`hasRole` and `role` unchanged. Ownership roles registered through `Registry.role`
are separate. An extension package can ship a kit and expose its height member
without registering a new ownership class.

- `surfaces()` returns the explicit surface names in file order.
- `surface(Name)` returns the resolved variants in ascending height order.
- `wholeSurface(Name)` adapts an ordinary role the caller knows is a full block.
  It offers only 1, with the same evidence check when available. Without shape
  evidence the caller's assertion is declared. Never infer this for every role.

Use immutable results. Missing names fail as for `Kit.role`. A surface exposes
its sorted variants (height, completed block, source) and `nearest(Rational)`.
The latter gives the requested and actual heights, the signed difference
actual minus requested, and the blocks bottom to top. Use a reduced signed
fraction with arbitrary precision for the difference, since two valid
`Rational` values can have a difference outside its long fields.

For each integer n >= 0 and offered top t, a candidate is n full blocks followed
by one block of height t. Its height is n + t. Partial blocks never fill the
interior or combine inside a cell. The possible heights repeat every block and
can have gaps. A whole number uses only full blocks. For requests at or below
the smallest positive height, return that height. Zero and negative requests
are invalid. Never return an empty stack for a positive request.

For a positive request compare the closest candidates below and above it, using
exact integer cross products with arbitrary precision. Include the preceding
whole height when positive. Pick the smaller absolute error, choosing the higher
candidate at equality, as in `Rational.round()`. Return an exact match unchanged.
Refuse an unrepresentable result or a stack outside the applicable cell budget
before allocating it. Apply the existing placement limits to the resulting cells.
Show any nonzero difference with its sign. Do not round a second time.

## Capture and display

Use one resolver for `SiteKits`, `OpenKits`, `CapturedKits` and `KitView`. Both
solver and lowerer see the same frozen answers. Record the kit bytes, effective
reference and registry evidence for all candidates, including unchosen ones.
A change that could alter the answer invalidates reuse. Check the corresponding
family evidence before applying a plan. Keep existing files and extension
packages readable. Apply, check and rollback use recorded data without loading
extensions.

Propose `ae kit heights <path> [--role <name> --height <number>] [--json]` and
`ae/workspace/kitHeights` for Studio. Pass the site-relative path, optional
open text and optional role and height together. A named ordinary role in
such a query explicitly requests the whole-block adapter. Resolve against the
same captured site and open kit text. Show each surface's sorted heights within
a block, the full-block
repeat, block states and sources. Show ordinary roles as single blocks, with
whole-only heights when confirmed or explicitly requested as full. For an
optional exact request show the stack, actual height and signed difference.
Use reduced fraction strings throughout the resolved response, with a leading
plus for positive differences in human output. Return findings
with source locations for invalid inputs. With no registry, show only written
values and the missing evidence. The existing `ae/workspace/kit` accepts text
alone and returns `KitRead`. It can expose the written version 2 data but cannot
resolve registry facts. Studio should use the resolved response, including after
an unsaved edit, and discard stale answers.

## Conformance to add before implementation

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
1 bytes and old binaries, missing evidence, default properties, conflicts,
unsupported shapes, duplicate states and heights, missing full blocks, nonpositive
requests, large denominators, cell limits and both sides of a tie. Check identical
answers under reordered variants, different locales and seeds. Check solve reuse
after kit, reference and evidence changes. Compare CLI and Studio output for the
same saved and unsaved input. Verify the new role alongside the line role of
ASS-574 without changing line sampling or orientation.

From `engine/`, run the affected extension API, engine, CLI, LSP, sync protocol
and versioned sync tests and conformance suites, then `./gradlew check`. Run
Studio's client and display checks in its repository through GitHub.

Before implementation agree on the version 2 syntax, explicit fallback, full
block requirement, upward ties, positive-only requests, the stack limit and
the CLI and Studio protocol. Coordinate the API version and registry changes
with Engine maintainers and the line-role boundary with ASS-574.
