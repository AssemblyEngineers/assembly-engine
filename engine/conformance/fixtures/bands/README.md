# Bands fixtures

These conformance fixtures cover bands. A case gives either a
path and two offsets, and their expected outcome: the cells of the band between
them, each with its offset, or the exception that refuses them; or a sweep, written as the varying
profiles fixtures write one (their `README.md`, under `engine/conformance/fixtures/varying-profiles/`),
and the outcome of that sweep with the holes of the bands of its runs of sections filled. Every file
here is exact bytes.

The `bandsFixtures` task checks each case independently of the implementation. It works
the outcome out with a model of its own, which lays the lines of a walked or a segmented path with
the model of the walked paths fixtures and a sweep with the model of the varying profiles fixtures,
and holds the cells of a band case to the properties of `R-LOWER-423` to `R-LOWER-425` each on its
own: each cell once, in ascending order of y, then z, then x, every cell of each line listed, and
each with an offset no greater in size than a line it is on, of one size the negative one. It holds
a keyed sweep whose keys all hold one list to the cells its model gives that list as a fixed profile,
holes filled alike (`R-LOWER-419`). It fails when this directory holds no case, when a case
disagrees, when this index and the cases disagree, or when a required case is missing. The record
types have their own checks.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `path.txt` | For a band case: the path and the two offsets, as below |
| `band.txt` | For a band that is given: its cells, as below |
| `sweep.txt` | For a sweep case: the sweep, as a varying profiles case gives it |
| `cells.txt` | For a sweep that is laid: the cells, as a varying profiles case gives them |
| `findings.txt` | For a sweep that is refused: the findings, as a varying profiles case gives them |
| `thrown.txt` | For a band or a sweep a record refuses: the one line `java.lang.IllegalArgumentException` |

A case holds exactly one of `path.txt` and `sweep.txt`. A band case holds exactly one of `band.txt`
and `thrown.txt`, and a sweep case exactly one of `cells.txt`, `findings.txt` and `thrown.txt`.

The lines of `path.txt` come in the order of this table, every number a decimal integer:

| Line | Means |
|---|---|
| `walked` or `segmented` | The laying of the path, as in the walked paths fixtures. A case without it has the laying a constructor without one gives: walked when a radius is above 0, and segmented otherwise |
| `corner <x> <y> <z> <radius>` | A corner of the path, at that position with that radius |
| `band <from> <to>` | The one call `band(from, to)` on the path, the last line |

The lines of `band.txt` are `cell <x> <y> <z> <across>`, one for each `Path.BandCell` of the list
that `band` gives, in its order.

The bands conformance test builds the `Path` of each band case with the laying its
`path.txt` names, or without one when it names none, and compares the list that `band` gives with
`band.txt`, or expects the exception of `thrown.txt` from it. It plans each sweep case as the
varying profiles conformance test does, and compares its outcome with the files the same way.

## Cases

| Case | Verifies |
|---|---|
| `acute-pocket` | `R-LOWER-423`, `R-LOWER-426` |
| `bound-edge` | `R-LOWER-422`, `R-LOWER-423` |
| `deck-fixed` | `R-LOWER-428`, `R-LOWER-429` |
| `deck-keyed` | `R-LOWER-419`, `R-LOWER-428`, `R-LOWER-429` |
| `deck-wide` | `R-LOWER-428`, `R-LOWER-429` |
| `distance-along-a-diagonal` | `R-LOWER-423`, `R-LOWER-426` |
| `fill-heights` | `R-LOWER-428` |
| `fill-rank` | `R-LOWER-428`, `R-LOWER-429` |
| `fill-segmented` | `R-LOWER-428` |
| `fill-station` | `R-LOWER-428` |
| `fill-station-after` | `R-LOWER-428` |
| `hole-edge-touch` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-hairpin` | `R-LOWER-423`, `R-LOWER-424`, `R-LOWER-425`, `R-LOWER-426`, `R-LOWER-427` |
| `hole-round-apex-outside` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-key-tie-to-negative` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-rounded-apex` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-rounds` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-sharp-apex` | `R-LOWER-423`, `R-LOWER-424`, `R-LOWER-425`, `R-LOWER-426`, `R-LOWER-427` |
| `hole-sharp-apex-wide` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-turn-back` | `R-LOWER-423`, `R-LOWER-426` |
| `hole-zigzag` | `R-LOWER-423`, `R-LOWER-426` |
| `level-segmented` | `R-LOWER-423` |
| `no-holes-curve` | `R-LOWER-423`, `R-LOWER-424`, `R-LOWER-425` |
| `over-under` | `R-LOWER-423`, `R-LOWER-424`, `R-LOWER-426` |
| `reach-rounds-down` | `R-LOWER-423`, `R-LOWER-426` |
| `refused-from-above-to` | `R-LOWER-422` |
| `refused-past-bound` | `R-LOWER-422` |
| `refused-sweep-past-bound` | `R-LOWER-430` |
| `refused-unfit-across` | `R-LOWER-422` |
| `ring-four-lines-filled` | `R-LOWER-423`, `R-LOWER-426` |
| `ring-four-lines-open` | `R-LOWER-423` |
| `ring-one-line-filled` | `R-LOWER-423`, `R-LOWER-426` |
| `ring-one-line-open` | `R-LOWER-423` |
| `segmented-diagonal` | `R-LOWER-423`, `R-LOWER-425` |
| `sliver-between-legs` | `R-LOWER-423`, `R-LOWER-426` |
| `sloped-hole` | `R-LOWER-423`, `R-LOWER-426` |
| `sloped-segmented` | `R-LOWER-423` |
| `tie-to-negative` | `R-LOWER-425` |
