# Sloped joins fixtures

These conformance fixtures cover sloped joins. A case gives a
keyed sweep on a segmented path that climbs, written as the varying profiles fixtures write one
(their `README.md`, under `engine/conformance/fixtures/varying-profiles/`), whose section moves from
a station to the next where the two ends of its join differ in y, and the cells it sets with each
join set at every y from the lowest cell either end sets to the highest. Every file here is exact
bytes.

The `slopedJoinsFixtures` task checks each case independently of the implementation. It
works the outcome out with the model of the varying profiles fixtures, setting each sloped join
in place of `R-LOWER-418`. It fails when this directory holds no case, when a case disagrees,
when this index and the cases disagree, or when a required case is missing. It also
works out every sweep case of the varying profiles and the bands fixtures by both rules, and fails
when one gives another outcome for a sloped join, since those runs share the same expected results.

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
