# Walked paths fixtures

These conformance fixtures cover walked paths: paths whose
radii are all 0 and whose laying makes them walked, with only sharp corners, beside the same corners
segmented. A case gives a sweep's laying, its corners with their radii, its profile and its slots,
and their expected outcome, laid out as the curved sweeps fixtures are (their
`README.md`, under `engine/conformance/fixtures/curved-sweeps/`). Every file here is exact bytes.

The `walkedPathsFixtures` task checks each case independently of the implementation, with
the model and the properties the `curvedSweepsFixtures` task uses, and fails when this directory
holds no case, when a case disagrees, when this index and the cases disagree, or when a requirement
has no case here. The cases cover paths with only sharp corners.

## Layout

A case is a directory holding the files of a curved sweeps case. Its `sweep.txt` may start with one
line that names the laying, before its corners:

| Line | Means |
|---|---|
| The word `walked` | The `Path` and the `Sweep` are made with the laying `WALKED` |
| The word `segmented` | The `Path` and the `Sweep` are made with the laying `SEGMENTED` |

A `sweep.txt` that names no laying is made with the constructors that take none, so it is walked
when a radius is above 0 and segmented otherwise. The walked paths conformance test builds the
`Path` and the `Sweep` of a case with the laying its `sweep.txt` names, or without one when it names
none, and checks the outcome as the conformance test of the curved sweeps does.

## Cases

| Case | Verifies |
|---|---|
| `invalid-segmented-radius` | `R-LOWER-395` |
| `repeat` | `R-LOWER-387`, `R-LOWER-396` |
| `segmented-diagonal` | `R-LOWER-380`, `R-LOWER-381`, `R-LOWER-396` |
| `segmented-sharp-right` | `R-LOWER-380`, `R-LOWER-381`, `R-LOWER-395` |
| `unfit-walked-across` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-walked-fold` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-walked-fold-across` | `R-LOWER-389`, `R-LOWER-394` |
| `unfit-walked-level` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-walked-meet-beyond` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-walked-near-reversal` | `R-LOWER-389`, `R-LOWER-393` |
| `unfit-walked-reach` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-walked-repeated-corner` | `R-LOWER-379`, `R-LOWER-389` |
| `unfit-walked-turn-back` | `R-LOWER-379`, `R-LOWER-389` |
| `walked-diagonal` | `R-LOWER-383`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-396` |
| `walked-fold-across-at-bound` | `R-LOWER-385`, `R-LOWER-394`, `R-LOWER-396` |
| `walked-fold-at-bound` | `R-LOWER-385`, `R-LOWER-394`, `R-LOWER-396` |
| `walked-sharp-oblique` | `R-LOWER-382`, `R-LOWER-383`, `R-LOWER-384`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-393`, `R-LOWER-396` |
| `walked-sharp-right` | `R-LOWER-382`, `R-LOWER-386`, `R-LOWER-388`, `R-LOWER-390`, `R-LOWER-396` |
| `walked-sharp-wide` | `R-LOWER-382`, `R-LOWER-390`, `R-LOWER-396` |
| `walked-slots` | `R-LOWER-388`, `R-LOWER-391`, `R-LOWER-396` |
| `walked-straight-on` | `R-LOWER-382`, `R-LOWER-396` |
