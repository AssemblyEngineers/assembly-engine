# Curved sweeps fixtures

These conformance fixtures cover curved paths. A case gives a
sweep's corners with their radii, its profile and its slots, and the expected outcome of
them: the cells `Path.cells` gives for the path and for the line of each section, the cells the
sweep sets and the points of its slots; the finding of a curved path that cannot be laid; or the
exception of corners and radii the records refuse. The cases state no site, design or plan
directory: a sweep's anchors resolve to positions before the sweep rules apply, and the
rules of the plan are those of the lowering fixtures. Every file here is exact bytes.

The `curvedSweepsFixtures` task checks each case independently of the implementation. It
works the outcome out with a model of its own, holds the cells a case gives to the properties of
`R-LOWER-388`, to stations counted from 0, to each cell set once and to a point at each `every`th
station, each on its own, and fails when this directory holds no case, when a case disagrees, when
this index and the cases disagree, or when a required case is missing. The record rules are
verified by `ApiValuesTest` of `extension-api`, and walked paths have their
cases under `engine/conformance/fixtures/walked-paths/`. No case here names a laying, so each path
is walked when a radius is above 0 and segmented otherwise.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `sweep.txt` | The sweep: its corners, then the sections of its profile, then its slots, one to a line |
| `cells.txt` | For corners and radii the records hold and that can be laid: the cells, as below |
| `again.txt` | Beside `cells.txt`, a second run of the same sweep, which is byte for byte `cells.txt` |
| `findings.txt` | For a curved path that cannot be laid, at all or at an `across` of 0 or of a section: the one line `AE3003 unfit_path` |
| `thrown.txt` | For corners and radii the records refuse: the one line `java.lang.IllegalArgumentException` |

A case holds exactly one of `cells.txt`, `findings.txt` and `thrown.txt`.

The lines of `sweep.txt` are these, every number a decimal integer:

| Line | Means |
|---|---|
| `corner <x> <y> <z> <radius>` | A corner of the path, an `Anchor.At` of the position, and its radius |
| `section <across> <up> <tag>` | A `Section` of the profile whose part has the tag, a word |
| `slot <name> <across> <up> <every>` | A `Slot` of the name, a word |

Every part is of one role of class `body`, so of two parts that reach one cell the one of the later
tag in code point order ranks higher, and of one tag the part of the later section (`R-LOWER-80`).

## The cells

The lines of `cells.txt` come in this order, a facing being `east`, `south`, `west` or `north`:

| Line | Means |
|---|---|
| `station <index> <x> <y> <z> <facing>` | The cell of `cells(0)` of that index, from 0: the path's numbered cells |
| `line <across> <index> <x> <y> <z> <facing>` | The cell of `cells(across)` of that index, for each `across` other than 0 of a section of the profile, in ascending order of `across` |
| `set <x> <y> <z> <tag>` | A cell the sweep contributes to and the tag of the part it contributes there, in ascending order of y, then z, then x |
| `point <slot> <index> <x> <y> <z> <facing>` | A point of the slot, at the station of that index, for each slot in the order of `sweep.txt` and its points in the order of their indices |

The curved sweeps conformance test builds a `Path` of the corners and radii and calls `cells` for 0
and each `across` of the `line` lines, and plans an element whose lowerer gives the `Sweep` of
`sweep.txt`, comparing its cells and its slots' points with the `set` and `point` lines. For a case
with `again.txt` it does all of that twice, in one run, and compares the second time with
`again.txt`. For `findings.txt` it expects the element to get the finding, and either `new Path` to
throw an `IllegalArgumentException`, when the path cannot be laid at all, or else `cells` to throw
one for each `across`, 0 or a section's, at which it cannot be laid. For `thrown.txt` it expects
both `new Path` and `new Sweep` to throw it.

## Cases

The name of a turning case gives the octant its first leg runs in, by the two compass points nearer
it, and its radii.

| Case | Verifies |
|---|---|
| `exact-fit` | `R-LOWER-379`, `R-LOWER-382` |
| `fold-at-bound` | `R-LOWER-385`, `R-LOWER-394` |
| `fold-back` | `R-LOWER-385`, `R-LOWER-388` |
| `fold-into-next-corner` | `R-LOWER-385`, `R-LOWER-394` |
| `fold-over-walk-start-at-bound` | `R-LOWER-385`, `R-LOWER-394` |
| `invalid-negative-radius` | `R-LOWER-376` |
| `invalid-terminal-radius` | `R-LOWER-376` |
| `meet-at-far-ends` | `R-LOWER-382`, `R-LOWER-390`, `R-LOWER-393` |
| `overlap-rank` | `R-LOWER-80`, `R-LOWER-390` |
| `quarter-ene-r12` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-ese-r1` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-nne-r8` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-nnw-r6` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-r32-every-48` | `R-LOWER-384`, `R-LOWER-390`, `R-LOWER-391` |
| `quarter-r64-exact-fit` | `R-LOWER-379`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-388` |
| `quarter-sse-r2` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-ssw-r3` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-wnw-r5` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `quarter-wsw-r4` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390` |
| `radius-one` | `R-LOWER-383`, `R-LOWER-385` |
| `repeat` | `R-LOWER-387` |
| `s-curve-ene-r16-r16` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-ese-r1-r2` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-nne-r8-r1` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-nnw-r2-r6` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-sse-r2-r3` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-ssw-r3-r1` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-wnw-r5-r3` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `s-curve-wsw-r4-r4` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-391` |
| `slot-beside` | `R-LOWER-391` |
| `straight-on-corner` | `R-LOWER-382` |
| `straight-slope` | `R-LOWER-380`, `R-LOWER-381` |
| `straight-unchanged` | `R-LOWER-79`, `R-LOWER-377`, `R-LOWER-380`, `R-LOWER-381` |
| `tie-right` | `R-LOWER-383` |
| `undo-cascade` | `R-LOWER-385`, `R-LOWER-388` |
| `unfit-across` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-across-right` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-at-stations` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-bend-negative` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-fold-deep` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-fold-into-next-corner` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-fold-past-bound` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-fold-world-long` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-hairpin` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-level` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-meet-beyond-first-leg` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-meet-beyond-second-leg` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-meet-degenerate` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-radius` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-reach` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-repeated-corner` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-tangent-infinite` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-tangent-long` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-turn-back` | `R-LOWER-379`, `R-LOWER-389` |
| `wide-diagonal` | `R-LOWER-383`, `R-LOWER-388`, `R-LOWER-390` |
| `wide-r2-inside-point` | `R-LOWER-382`, `R-LOWER-390` |
| `wide-r4` | `R-LOWER-80`, `R-LOWER-382`, `R-LOWER-388`, `R-LOWER-390` |
| `wide-sharp-corner` | `R-LOWER-382`, `R-LOWER-390` |
