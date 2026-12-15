# Sloped joins fixtures

These conformance fixtures cover sloped joins. A case gives a
keyed sweep on a segmented path that climbs, written as the varying profiles fixtures write one
(their `README.md`, under `engine/conformance/fixtures/varying-profiles/`), whose section moves from
a station to the next where the two ends of its join differ in y, and the cells it sets with each
join set at every y from the lowest cell either end sets to the highest. Every file here is exact
bytes.

From `engine/`, run `./gradlew :engine:conformance --tests '*SlopedJoinsConformanceTest'`.
The test compares the laid sweep with `cells.txt`. To check a join against `R-LOWER-418`,
trace the two end sections and check that the join fills every y between their lowest and
highest cells. The [varying profile](../varying-profiles/README.md) and [band](../bands/README.md)
guides give the commands for their own sweep expectations.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `sweep.txt` | The sweep, as a varying profiles case gives it |
| `cells.txt` | The cells, as a varying profiles case gives them |

## Cases

| Case | Verifies |
|---|---|
| `gap-closed` | `R-LOWER-432` |
| `one-column` | `R-LOWER-405`, `R-LOWER-432` |
| `sloped-run` | `R-LOWER-405`, `R-LOWER-432` |
| `sloped-step` | `R-LOWER-403`, `R-LOWER-432` |
