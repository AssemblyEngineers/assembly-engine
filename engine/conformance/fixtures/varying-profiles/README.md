# Varying profiles fixtures

These conformance fixtures cover varying profiles. A case gives
a sweep's corners, its laying when it names one, its fixed profile or its keys, its slots and its
braces, and the site's bounds when they matter, and the expected outcome: the
stations, the sections at each station of a keyed sweep, the instances of each brace with their
slope bands, the cells the sweep sets and the points of its slots; the findings of a sweep that is
refused; or the exception of a record that refuses its arguments. The cases state no site, design or
plan directory: a sweep's anchors resolve to positions before the sweep rules apply, and
the rules of the plan are those of the lowering fixtures. Every file here is exact bytes.

From `engine/`, run `./gradlew :engine:conformance --tests '*VaryingProfilesConformanceTest'`.
The test compares the laid sweep or its refusal with the case files. To review the expected
cells, count stations from 0, check the slope band against both ends of each brace line,
and look for each cell once. When all keys carry one profile, compare the cells with the
fixed profile (`R-LOWER-419`). Cases with `thrown.txt` give examples of record rules, which
also have checks in `./gradlew :extension-api:test --tests '*ApiValuesTest'`.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `sweep.txt` | The sweep, one line to its laying, the bounds, each corner, section, key, slot and brace |
| `cells.txt` | For a sweep that is laid: the cells, as below |
| `findings.txt` | For a sweep that is refused, or a part element bound to one of its slots that is: the findings, as below |
| `thrown.txt` | For a sweep a record refuses: the one line `java.lang.IllegalArgumentException` |
| `seams.txt` | For some sweeps that are laid: the seam cells, as below |

A case holds exactly one of `cells.txt`, `findings.txt` and `thrown.txt`, and may hold `seams.txt`
beside `cells.txt`.

The lines of `sweep.txt` come in the order of this table, every number a decimal integer, and a
word being a name of lower-case letters, digits and `_` that starts with a letter:

| Line | Means |
|---|---|
| `walked` or `segmented` | The laying of the sweep, as in the walked paths fixtures. A case without it has the laying a constructor without one gives: walked when a radius is above 0, and segmented otherwise |
| `bounds <x> <y> <z> <x> <y> <z>` | The site's bounds, from the first corner to the second, both included. A case without it has bounds that hold every cell |
| `corner <x> <y> <z> <radius>` | A corner of the path, an `Anchor.At` of the position, and its radius |
| `section <across> <up> <toUp> <part> [<name>]` | A `Section` with its name, if it has one: of the fixed profile before any `key` line, and of the last key after one |
| `key station <index>` | A `Key` at a `Place.Station`, whose sections are the `section` lines after it |
| `key fraction <numerator>/<denominator>` | A `Key` at a `Place.Fraction` of that `Rational`, in lowest terms |
| `slot <name> <across> <up> <every> [<follows>]` | A `Slot`, and the name of the section it follows, if it follows one |
| `brace <from> <across> <up> <to> <across> <up> <step> <every> <start> <flat> <gentle> <diagonal> <steep>` | A `Brace`: its end `from`, a section name and its offsets, its end `to`, then `step`, `every` and `start`, then its parts for the four bands |
| `joints <flat> <gentle> <diagonal> <steep>` | The joints of the brace on the line before it, a part for each band. A brace with no such line has none |
| `unturned <part>` | A part or a joint of a brace whose block has a directional property that no rule turns, after the braces |

A part is a tag, a word, which may be followed by `+` and a variant of letters and digits, such as
`chord+top`. Every part is of one role of class `body`, so of two parts that reach one cell the one
of the later tag in code point order ranks higher (`R-LOWER-42`), and of one tag the later of the
two (`R-LOWER-416`). The variant makes two parts of one tag different, so that the case shows which
of them a cell takes, and two keys whose parts differ only in their variants are not joined. The part
`air` of a section is of the block `minecraft:air`.

## The cells

The lines of `cells.txt` come in this order, a facing being `east`, `south`, `west` or `north`:

| Line | Means |
|---|---|
| `station <index> <x> <y> <z> <facing>` | A station, from 0 |
| `place <station> <index> <across> <up> <toUp> <part> <name> <x> <y> <z>` | For a keyed sweep, the section of that index at that station, with its values there, `-` for no name, and its place there, the station's cell on the line of its across at its top; by station, then index |
| `brace <brace> <station> <band> <facing> <x> <y> <z> <x> <y> <z>` | An instance of the brace of that index in `sweep.txt` at that station, its slope band, the way it faces, and its ends `from` and `to`; by brace, then station |
| `set <x> <y> <z> <part> [<facing>]` | A cell the sweep contributes to and the part it contributes there, then the way the part faces when a brace's instance gives it, turned from east; in ascending order of y, then z, then x |
| `point <slot> <index> <x> <y> <z> <facing>` | A point of the slot, at the station of that index, for each slot in the order of `sweep.txt` and its points in the order of their indices |

## Joined braces

The cells of a brace's line can meet at an edge or at a corner alone. Cells hold each other up only
where they share a face, so the middle of such a line floats unless something else holds it
(`R-PLAN-121`), and a brace built in the air gets the warning `AE4091` `built_in_air`
(`R-PLAN-124`). A brace that gives joints asks for the cells that close the line.

`R-LOWER-434`. A brace can give joints, which are a second part for each slope band. A brace that
gives none lays its line alone. The joints have no effect on the cells of the line, on their parts
or on the points of a slot.

`R-LOWER-435`. The line is followed from its lower end to its higher one, and from its end `from`
when both are at one height. Where a cell and the next share no face, the joints between them are
the cells of a walk from the one to the other that moves one axis at a time: first along the longer
of the line's runs in x and in z, x when they are equal, then along the other of the two, then up.
The walk leaves out an axis along which the two cells do not differ. So a joint is at the height of
the lower of the two cells and inside the box of the line's ends, and the line with its joints is
joined face to face from end to end.

`R-LOWER-436`. A joint takes the part of the slope band of its line, turned as the line is
(`R-LOWER-415`). A part it cannot turn that way is `undeclared_direction` as in the line, for an
instance that has a joint.

`R-LOWER-437`. A joint gives way to every other block of its sweep. In a cell where the sections,
joins, filled holes and brace lines of the sweep settle on a part, the joint does not take the cell,
whatever the ranks of the two, unless that part is air (`minecraft:air`, `minecraft:cave_air` or
`minecraft:void_air`). Air holds nothing up, so against it a joint ranks as a cell of a brace does
(`R-LOWER-416`), by the class and the tag of the joint's own part and then by the place of its
brace. A section that clears the space of a truss therefore has to rank below the joints as well as
below the lines. Where joints alone meet in a cell, they rank in the same way. A part that the
element's `owns` block leaves out gives nothing, so it does not keep a joint away.

`R-LOWER-438`. A sweep reaches the cells of its joints as it reaches any other, so a terminal on one
is on the sweep. Joints put their sweep outside the bounds when an end of their line is outside,
even if every joint is inside. A line that runs along one axis has no joints, so it does not. Joints
have no seams.

## The seams

The lines of `seams.txt` are `seam <x> <y> <z>` for each seam cell of the sweep that lies inside the
site's bounds (`R-LOWER-431` and `R-EXTCOND-8`), each once, in
ascending order of y, then z, then x, and then the one line `outside` when a seam cell lies outside
them. The seam cells of a fixed profile of one-cell sections on a segmented path are those of
`R-EXTCOND-8`, and of every other sweep those of `R-LOWER-431`. For a separate check of
a fixed profile of one-cell sections on a segmented path, derive its seam cells from
the terminals. Keep the cells inside the bounds and append `outside` if any lie beyond them.

## The findings

The lines of `findings.txt` are the findings of the sweep's element, `AE3003` with each of its
causes in code point order; or else, for a sweep with a brace instance that does not face east and
whose part an `unturned` line names, `AE3003 undeclared_direction` alone; or else `AE5001
outside_bounds`, then `AE5001 outside_bounds slot <name>` for each slot, in the order of
`sweep.txt`, whose part element gets that finding by `R-LOWER-412` or `R-LOWER-203`. A case whose sweep gets `AE3003` holds no slot, since a part element
bound to it gets `dependency` (`R-LOWER-89`).

The varying profiles conformance test plans an element whose lowerer gives the `Sweep` of `sweep.txt`,
with each part a block named for the part, and a part element bound to each slot, and compares the
cells the element sets with the `set` lines and the stamps of each part element with the `point`
lines, as the curved sweeps conformance test does. Each part of a brace is a block of its test
registry with a declared `facing` property, set to `east` in the part, except a part that an
`unturned` line names, whose block's `facing` property has the values `north` and `east` alone, so
that no rule turns it, and the test compares the
`facing` of each cell a brace gives with the facing of its `set` line. It compares the stations,
the places and the brace lines with what it works out from the plan's cells and the `Path` of the
corners, and holds the two ends of each instance of a brace with joints to be joined face to face
through cells of the sweep between them. For
`findings.txt` it expects those findings and no cell from a refused element, and for `thrown.txt`
the exception from the record that the refused line makes. For `seams.txt` it compares the lines
with the seam cells of the element and whether one lies outside the bounds.

## Cases

| Case | Verifies |
|---|---|
| `arch-curved` | `R-LOWER-405`, `R-LOWER-406`, `R-LOWER-409`, `R-LOWER-410`, `R-LOWER-432` |
| `arch-straight` | `R-LOWER-402`, `R-LOWER-404`, `R-LOWER-405`, `R-LOWER-406`, `R-LOWER-410`, `R-LOWER-432` |
| `brace-alternating-curved` | `R-LOWER-410`, `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415` |
| `brace-alternating-straight` | `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415` |
| `brace-band-diagonal` | `R-LOWER-414`, `R-LOWER-415` |
| `brace-band-flat` | `R-LOWER-414`, `R-LOWER-415` |
| `brace-band-gentle` | `R-LOWER-414`, `R-LOWER-415` |
| `brace-band-steep` | `R-LOWER-414`, `R-LOWER-415` |
| `brace-facing-curved` | `R-LOWER-415` |
| `brace-negative-step` | `R-LOWER-413`, `R-LOWER-415` |
| `brace-outside-bounds` | `R-LOWER-417` |
| `brace-overlap-rank` | `R-LOWER-416` |
| `brace-skipped` | `R-LOWER-403`, `R-LOWER-413` |
| `brace-unturned` | `R-LOWER-415` |
| `brace-vertical-keyed` | `R-LOWER-405`, `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415` |
| `brace-walked-diagonal` | `R-LOWER-402`, `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415` |
| `follow-and-brace-curved` | `R-LOWER-410`, `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415` |
| `invalid-brace-every` | `R-LOWER-399` |
| `invalid-brace-start` | `R-LOWER-399` |
| `invalid-fraction` | `R-LOWER-398` |
| `invalid-profile-and-keys` | `R-LOWER-400` |
| `invalid-station-key` | `R-LOWER-398` |
| `inverted-run-fixed` | `R-LOWER-408` |
| `inverted-run-keyed` | `R-LOWER-408` |
| `join-needs-names-and-parts` | `R-LOWER-403` |
| `joints-air` | `R-LOWER-437` |
| `joints-curved` | `R-LOWER-435`, `R-LOWER-436` |
| `joints-diagonal` | `R-LOWER-435`, `R-LOWER-437` |
| `joints-flat` | `R-LOWER-435`, `R-LOWER-436` |
| `joints-gentle` | `R-LOWER-435`, `R-LOWER-436` |
| `joints-order` | `R-LOWER-416`, `R-LOWER-437` |
| `joints-overlap` | `R-LOWER-434`, `R-LOWER-437` |
| `joints-steep` | `R-LOWER-435` |
| `joints-unturned` | `R-LOWER-436` |
| `joints-unturned-unused` | `R-LOWER-436` |
| `key-beyond-path` | `R-LOWER-402`, `R-LOWER-405` |
| `keyed-outside-bounds` | `R-LOWER-417` |
| `keyed-rank-order` | `R-LOWER-416` |
| `keyed-unfit` | `R-LOWER-420` |
| `keyed-unfit-beyond` | `R-LOWER-406`, `R-LOWER-420`, `R-LOWER-432` |
| `moving-outside-turn` | `R-LOWER-405`, `R-LOWER-406`, `R-LOWER-410`, `R-LOWER-432` |
| `ring-moving-brace` | `R-LOWER-405`, `R-LOWER-406`, `R-LOWER-413`, `R-LOWER-414`, `R-LOWER-415`, `R-LOWER-432` |
| `ring-step-follow` | `R-LOWER-403`, `R-LOWER-406`, `R-LOWER-410` |
| `round-half-up` | `R-LOWER-405` |
| `run-fixed-curved` | `R-LOWER-407` |
| `run-fixed-straight` | `R-LOWER-407` |
| `run-keyed` | `R-LOWER-405`, `R-LOWER-406` |
| `same-position` | `R-LOWER-402`, `R-LOWER-405`, `R-LOWER-432` |
| `seams-fixed-run-walked` | `R-LOWER-407`, `R-LOWER-431` |
| `seams-keyed-run` | `R-LOWER-405`, `R-LOWER-431` |
| `seams-keyed-step` | `R-LOWER-403`, `R-LOWER-404`, `R-LOWER-431` |
| `seams-one-cell-bounded` | `R-LOWER-380` |
| `seams-one-cell-brace` | `R-LOWER-413` |
| `seams-one-cell-walked-diagonal` | `R-LOWER-382`, `R-LOWER-431` |
| `seams-outside-bounds` | `R-LOWER-405`, `R-LOWER-431` |
| `single-key` | `R-LOWER-404` |
| `slot-follows-absent` | `R-LOWER-403`, `R-LOWER-410` |
| `slot-follows-curved` | `R-LOWER-410` |
| `slot-follows-fixed` | `R-LOWER-410` |
| `slot-follows-outside-bounds` | `R-LOWER-412` |
| `slot-follows-run` | `R-LOWER-410` |
| `slot-follows-walked` | `R-LOWER-406`, `R-LOWER-410`, `R-LOWER-432` |
| `slot-keyed` | `R-LOWER-409` |
| `step-change` | `R-LOWER-403`, `R-LOWER-404` |
| `unchanged-keys-curved` | `R-LOWER-406`, `R-LOWER-419` |
| `unchanged-keys-segmented-corner` | `R-LOWER-406`, `R-LOWER-419` |
| `unchanged-keys-walked-corner` | `R-LOWER-406`, `R-LOWER-419` |
| `unchanged-keys-walked-diagonal` | `R-LOWER-406`, `R-LOWER-419` |
| `unknown-section-brace-from` | `R-LOWER-411` |
| `unknown-section-brace-to` | `R-LOWER-411` |
| `unknown-section-slot` | `R-LOWER-411` |
