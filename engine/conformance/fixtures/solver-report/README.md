# Solver report cases

The cases of `contracts/solver-report.md`. Kinds, components and elements here are made up. The
expected values come from the contract, not from a run.

## Counts

Each row of `counts.txt` is a case name, the calls a solver makes in order, then the queries and the
blocks read. Calls are separated by commas, and `none` is a solver that asks nothing. Run each case
twice in one worker and once in a fresh one, and compare the counts.

| Call | What the solver does |
|---|---|
| `state x y z`, `biome x y z`, `entity x y z` | Asks the world for that value of one cell |
| `peers` | Asks for the elements of its own kind |
| `stranded` | Asks which blocks would lose their support with no block removed |
| `world` | Takes the view of the world and asks it nothing |
| `refused` | Asks for an element that it does not name, and catches the exception |

Every cell lies inside the captured chunk. A cell that the snapshot does not know still counts as
read, since the solve records that answer too.

## Reports

Each row of `reports.txt` is a case name, the solves in solve order, then the file with the expected
report, or `none`. Solves are separated by commas. A solve is its element, its time in milliseconds,
its queries, its blocks read and its blocks made, separated by spaces, with `-` for an unknown count.
The times are given to the renderer, so no case depends on how fast a computer is. Every file ends
with a line feed. Render each case under the locales `en`, `ar-EG` and `hi-IN-u-nu-deva`, and compare
the bytes.
