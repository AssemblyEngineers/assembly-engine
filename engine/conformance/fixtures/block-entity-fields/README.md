# Block entity fields fixtures

These conformance fixtures cover block entity fields. A case states the block packs
of a site, the blocks of its registry, the parts each lowerer returned, the world before the plan
and, for the steps after an apply, the packs at apply, the readback of a sample and the world after
the apply. The expected results are the findings of the read and of the plan, the cells the plan
writes with their planned payloads, the masks an apply sends, the families it refuses as stale, the
verdicts of a sample and of `ae check`, the plan of the applied site again, and the rollback. The
cases do not hold a plan directory, whose bytes are the business of the plan directory fixtures, and
they state no composition beyond the two classes below. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

The directory `site/` holds the registry and the packs that a case uses unless it states its own.
Every other directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `packs/` | The block packs the plan and the apply read, one file to a pack named by the component id and `.json`, each the `families.json` of that pack; absent when the case uses `site/packs/` |
| `apply-packs/` | The block packs apply reads, when they differ from the plan's; absent when they are the same |
| `registry.txt` | The blocks of the registry dump, one to a line as the block id, `be` or `plain`, and the properties of its default state as `name=value` separated by semicolons or `-`, in ascending order of block id; absent when the case uses `site/registry.txt` |
| `parts.txt` | The parts the lowerers returned, one form with one part to a line, the lines of one element together and the elements in ascending order of name; absent when the case only reads packs |
| `world.txt` | The contents cells hold before the plan, one to a line as a position, a block id, properties and a payload in base64 or `-` separated by vertical bars, in ascending order of y, then z, then x; a cell not listed holds `minecraft:air` |
| `readback.txt` | The readback of the sample of a payload family, one to a line as a block id, properties and a payload, in ascending order of block id |
| `after.txt` | The contents cells hold after the apply, with the changes the game and players made, in the form of `world.txt` |
| `expected.txt` | The expected outcome, as the sections below give it |

A line of `parts.txt` is one of these, where a position is `x,y,z`, a class is `body` or `envelope`,
the properties are `name=value` separated by semicolons or `-`, and the text is a payload text
or `-` for a part that gives none. The text is the last field
and may hold vertical bars.

```
element|cell|position|class|block|properties|text
element|solid|min|max|class|block|properties|text
element|stamp|origin|turns|offset|class|block|properties|text
```

A `cell` sets one cell, a `solid` every cell of the box between two corners, and a `stamp` the cell at
its offset turned `turns` quarter turns from its origin, which also turns the property `facing` of its
part from north to east, east to south, south to west and west to north (the model turns no other
directional property). The model gives an element one part for a cell. A cell that several elements set is composed by the classes only: a `body` outranks an
`envelope`, one contender wins, envelopes of one content tie and the first by name wins, and any
other contenders conflict. The kernel's other classes, and the forms the model does not have, are
named by the fixture.

The sections of `expected.txt` come in this order, and a section with no row is left out:

| Section | Rows |
|---|---|
| `reads:` | The findings of the read, `code cause place named`, in code point order. A case with a finding of the read goes no further |
| `fingerprints:` | A case with no `parts.txt` and no finding: `pack block fingerprint` for each family, the declaration fingerprint of `R-PACK-12` |
| `findings:` | The findings of the plan, `code cause named`, in code point order of the whole line, which has no file, line and column to order by |
| `cells:` | A cell of the plan: `position|owner|kind|payload`, in ascending order of y, then z, then x. The kind is `write`, `in_place` or `conflict`, the owner is `-` for a conflict, and the payload is the planned payload in base64 or `-` |
| `masks:` | The apply's masks, `block|mask`, one for each family of the read at apply, the mask as canonical JSON |
| `fidelity:` | `block|ok` or `block|stale_family` for each payload family of the plan's written cells, in code point order of block ids |
| `sample:` | `block|passes` or `block|differs` for each payload family with a readback |
| `check:` | `position|landed` or `position|differs` for each written cell, from `after.txt`, under the masks of the apply |
| `replan:` | `position|in_place` or `position|write` for each cell of the plan, the plan of the same site made again against `after.txt` |
| `rollback:` | `position|restored|payload` or `position|left` for each written cell. A restored cell holds the payload of the cell before the apply, but for the tags its mask names, which keep the values the cell has |

A case with `apply-packs/`, `readback.txt` or `after.txt` continues through apply and rollback.
A stale family refuses the apply, so such a case states no readback and no world after
it. The model does not state the other rules of step 7, the sample's requests or a family that apply
finds without a default payload, as the fidelity fixtures check.

## The check

The `blockEntityFieldsFixtures` task checks each case with a model of its own, independent of every
implementation. It reads each pack as a value and checks the schema
members of `design_set`, the rules of the read and the order in which a pack with a finding mutes
them, the payload text with its grammar and limits, the first cause each part gives, the overlay and
the encoding of the planned payload in the form of `R-SYNC-52`, the in-place test by the masks, the
stale comparison, the sample, `ae check`, the second plan and the rollback with the tags its mask
keeps. It compares the result with `expected.txt`, and it fails for a supported situation that
no case shows, such as a text that is out of range in a byte, a short, an int and a long. It reads
the expected causes against the catalog: a code and a name must be the catalog's, and each
new or changed cause needs a case. Each case states its expected causes in `expected.txt`.

A conformance run maps a case to the inputs of the engine's planner and of the apply steps: the
packs, a registry dump with the traits of `registry.txt`, a lowerer for each element that returns
the form of its lines with a `Part.withPayload` for a text, and the snapshot of `world.txt`.
Additional behavior is verified by engine tests.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `declared` | `R-BEF-8` | A read with no finding gives each family a declaration fingerprint that covers its design_set |
| `shapes` | `R-BEF-1`, `R-BEF-2` | Ten packs, each with a design_set the schema refuses: not a list, a path that is not a list, an empty path, a name that is not a string, an empty name, a first name of id, x, y or z, or no default payload |
| `refusals` | `R-BEF-3`, `R-BEF-4`, `R-BEF-5`, `R-BEF-6`, `R-BEF-7` | An empty list, overlapping paths in each order, a path that equals, prefixes or extends a masked field, a path with no tag, through a leaf or at an empty list, and a default payload that is no payload; one finding of a cause however many paths break it |
| `counting-not-a-value` | `R-BEF-7` | A pack that is not a value mutes the rules of the read |
| `counting-invalid-members` | `R-BEF-7` | A pack that does not validate mutes the rules of the read |
| `counting-shared` | `R-BEF-7` | A block that two packs declare mutes the rules of the read |
| `planned-default` | `R-BEF-25` | A part with no text is planned with the default payload as declared, one that is no payload included when no design_set reads it |
| `planned-overlay` | `R-BEF-26` | A text replaces the design-set tags, one of them nested, and the other tags keep their bytes; an empty text writes the default again |
| `planned-order` | `R-BEF-26` | Names in code point order, which is not the UTF-16 order of Java strings |
| `planned-types` | `R-BEF-26` | A tag of each kind the text can give, written in the form of R-SYNC-52, beside a fixed float and double and design-set paths named id, x, y and z below the root |
| `invalid-syntax` | `R-BEF-11`, `R-BEF-12` | Texts out of the grammar: a missing value, trailing text, a leading zero, a negative zero, another digit, a raw tab, a bad escape, a point, a space, an array element with the wrong suffix |
| `invalid-values` | `R-BEF-11`, `R-BEF-13`, `R-BEF-14`, `R-BEF-15`, `R-BEF-16` | A repeated name, numbers one past each end of the four ranges, a mixed list, nesting of 33, and the ends of the ranges and nesting of 32 that are texts |
| `block-entity` | `R-BEF-20`, `R-BEF-21` | A text on a block with no block entity, a family with no default payload, no family, with a text and without |
| `undeclared` | `R-BEF-22` | Tags that no design-set path allows, a string where a compound must be, a family with no design_set, and a nested path that is allowed |
| `field-type` | `R-BEF-23` | A tag of another type than the default's, and a list of another element type, both refused; a list of the default's element type and a list with no element are planned |
| `cause-order` | `R-BEF-24` | The first cause alone; one finding of each cause an element gives, and one for a cause that two parts give; the cause needs the text |
| `composition` | `R-BEF-27` | Envelopes of one payload tie, envelopes of two payloads conflict, and bodies conflict |
| `turned-stamp` | `R-BEF-19` | A turned stamp with a text is undeclared_direction, an unturned one is planned, and a bad text outranks the turn |
| `in-place` | `R-BEF-28` | A cell is in place when it differs in a masked tag and is written when it differs in a design-set or a fixed tag |
| `non-default-state` | `R-BEF-37` | Parts in states other than their block's default, turned stamps included, are not stale, and the sample is of the default state |
| `in-place-properties` | `R-BEF-28` | A cell that holds the planned payload is written when it differs in a property no mask names and is in place when it differs in a masked property |
| `stale-fixed` | `R-BEF-29`, `R-BEF-30` | A pack that changed a fixed tag after the plan makes the family stale; the masks name no design-set path |
| `stale-design-removed` | `R-BEF-30` | A pack that stopped declaring a design-set path after the plan makes the family stale |
| `sample-masked` | `R-BEF-31` | A readback that differs in a masked tag passes the sample |
| `sample-design` | `R-BEF-31` | A readback that differs in a design-set tag fails the sample |
| `round-trip` | `R-BEF-28`, `R-BEF-29`, `R-BEF-30`, `R-BEF-32`, `R-BEF-33` | A restyled road is written over an old design and over air, is not stale, passes check with a masked tag the game added, is in place again, and rolls back to the old design and to air |
| `edited` | `R-BEF-28`, `R-BEF-32`, `R-BEF-33` | A design-set tag changed after the apply is a difference for check, written again by a plan and left by a rollback; a masked tag changed is none of these |
