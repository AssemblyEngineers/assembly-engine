# Water order fixtures

These conformance fixtures cover water ordering. A case states the units of a plan with
the content their cells plan and find, the lowest cell of each and the units each holds back, and
the expected result: which units are liquid units, the order of the units, the prior order,
whether the plan's bytes differ, the stages of a plan made with
`--stage`, and the order of a rollback. The cases do not hold a plan directory, whose bytes are the
business of the plan directory fixtures, and they take the holds as given: which unit holds another
back is a matter of the `support` trait. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `units.txt` | The units of the plan, one to a line, with the fields below separated by vertical bars, in no required order |
| `stage.txt` | For a case planned with `--stage`, the one line that is the number it is given, the most cells a stage may hold; absent otherwise |
| `expected.txt` | The expected outcome, as the table below gives it |

The fields of a unit in `units.txt`:

| Field | Holds |
|---|---|
| `name` | The unit's name, lower case words, each name once |
| `lowest` | The position of the unit's lowest cell, `x,y,z`; no two units share one |
| `planned` | The content each of the unit's cells plans, one for each cell, separated by semicolons, in the order given below |
| `found` | The content the stored snapshot holds at each of those cells, in the same order as `planned`; a unit is never judged by it |
| `holds` | `-`, or the names of the units this unit holds back, separated by commas, which go after it; a unit that holds only itself back is written `-`, since the check refuses a unit's own name |

A content is a block id, then its properties in brackets: `minecraft:oak_slab[type=bottom,waterlogged=true]`.
A cell with a block entity has no place here, since this check reads no payload. The number of
`planned` contents is the unit's cell count, which the stage bound counts. A unit that holds another
back and is held back by it is on a hold cycle with it. A liquid unit that holds another unit back is
a liquid support, and is ordered as a solid unit, so a row's `holds`, with the falling blocks below, decides how the unit is ordered.

The cells of a unit lie in one column (`R-PLAN-56`), directly above the lowest cell: a unit of n
cells has the cells `x,y,z` to `x,y+n-1,z`, where `x,y,z` is `lowest`. The contents of `planned` and
`found` list those cells in the order `R-PLAN-57` gives a unit's cells: from the lowest cell up when
the partner of the `from` of the lowest cell is a cell of the unit, as for a door that is replaced,
and from the highest cell down otherwise, as for a door or a plant that is placed over cells with no
partner. The check cannot tell which of the two a row is, since it reads no partner trait. It holds
that no two units share a cell, the lowest or any above it.

A falling block is a block the gravity rule reads as falling (`R-PLAN-160`): one whose block pack
family declares the physics role `falls`. The cases are about vanilla blocks, so the check takes
them from the `falls` lines of `engine/packs/vanilla-1.20.1/source.txt`, the source the vanilla
pack is generated from, and a conformance run reads the same lines. A row does not name the unit a
falling block makes a liquid unit hold back, since position gives it: a liquid unit holds back the
unit whose falling block lies directly over one of its cells, so a row's `holds` names only the
holds of the support trait. The check cannot tell which cell of a unit of more cells than one a
content is, so it refuses a falling block in such a unit only when the two orders of the unit's
cells disagree on whether the block lies over a cell of a liquid unit.

The `rollback` line is for a rollback that sends every unit of the apply request: a live rollback
sends no unit that holds a position of its receipt's `left` (`R-RCPT-200`), and `rollback stages` is
for a rollback of every stage, each with a receipt that is `done` (`R-ROLLBACK-143`). A rollback that
sends fewer units or stages drops them from these lines and orders the rest the same way.

The lines of `expected.txt`, in this order:

| Line | Holds |
|---|---|
| `liquid units` | The liquid units by name in code point order, separated by commas, or `-` (`R-WATER-3`) |
| `old order` | The units in the order `R-PLAN-58` and `R-PLAN-59` gave them, separated by commas |
| `order` | The units in the order of `R-WATER-4`, separated by commas |
| `plan` | `same bytes` when `order` is `old order`, otherwise `new bytes` (`R-WATER-5`) |
| `old stages` | For a staged case, the stages of `old order`, units separated by commas and stages by semicolons |
| `stages` | For a staged case, the stages of `order`, written the same way (`R-WATER-6`) |
| `rollback` | The units in the order a rollback of the apply request undoes them, which is `order` reversed (`R-WATER-7`) |
| `rollback stages` | For a staged case, the stages in the order `ae rollback --stage` rolls them back, last first, each with its units reversed (`R-WATER-8`) |

A stage takes, in order, as many units as fit within `stage.txt`'s number of cells, and a unit that
would cross the bound goes whole to the next stage. The check does not count request bytes, which the
plan directory fixtures do (`R-PLAN-285`).

The `waterOrderFixtures` task checks each case with a validator of its own, independent of every
implementation. A conformance run maps a case to the inputs of the engine's unit ordering and
compares the order, the liquid units and the stages it gives with `expected.txt`, and maps `rollback`
to the units of a rollback receipt built from the apply request. It does not compare the `plan`
line, which the task derives from the two orders: `order.json` is the canonical JSON of the units'
positions in order and holds nothing else, so its bytes change exactly when the order does, and the
change of the plan id is verified by the plan fixtures that the implementation change edits with the
code.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `no-liquid` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5` | A slab and a fence with waterlogged false, stone and a lever that the stone holds back: no liquid unit, so the order and the plan bytes are the old ones |
| `bank-and-water` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Water and a bank at one height: the water, first of the two from the bottom up, goes after the whole bank, and the plan's bytes change |
| `waterlogged-slab` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A waterlogged slab is a liquid unit though its block is no liquid, and stairs with waterlogged false are not |
| `held-by-liquid` | `R-WATER-1`, `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-6`, `R-WATER-7`, `R-WATER-8` | A lantern on a waterlogged slab, and a pool that holds nothing at a lower height than the lantern: the slab is a liquid support, so the slab, the lantern and then the pool go, and with `--stage 1` the slab is in the first stage and the pool in the last |
| `support-torch` | `R-WATER-1`, `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Water, waterlogged stairs and the wall torch the stairs hold back: the stairs and the torch go first, then the water |
| `support-chain` | `R-WATER-1`, `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A waterlogged slab holds a waterlogged fence that holds a torch: both liquid units are supports, and only the water that holds nothing goes last |
| `late-chain-end` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A waterlogged lantern on a waterlogged slab: the slab is a liquid support, and the lantern, a liquid unit that holds nothing, is late although the slab holds it back |
| `liquid-last-already` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A pool already behind the floor and bank from the bottom up: a plan with a liquid unit whose bytes are unchanged |
| `staged` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-6`, `R-WATER-7`, `R-WATER-8` | `--stage 2`: water that the old order put in the first stage goes to a last stage of its own, and `ae rollback --stage` rolls that stage back first |
| `staged-fit` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-6`, `R-WATER-7`, `R-WATER-8` | The units of `staged` with `--stage 3`, where units fill a stage exactly: the water shares the last stage with the wall, after it, and a rollback undoes that stage's water first |
| `water-removed` | `R-WATER-3`, `R-WATER-4`, `R-WATER-5` | Units that clear water, and set stone over water, plan no liquid, so they are solid units in the old order |
| `mixed-unit` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A unit of two cells that plans water in its lowest cell and air in the other is one liquid unit |
| `upper-cell` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A unit of two cells that plans air in its lowest cell and water in the cell above is a liquid unit: a unit is judged by any of its cells |
| `kelp-and-seagrass` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5` | Kelp, a kelp stem, seagrass and a tall seagrass hold no liquid: no liquid unit, so the order and the plan bytes are the old ones |
| `bottom-up` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Three solid and three liquid units whose x, y and z disagree: each group goes by y, then z, then x of its lowest cell |
| `cycle` | `R-WATER-1`, `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | A waterlogged slab and a lever on a hold cycle: the slab holds another unit, so it is ordered as a solid unit, and the water that holds nothing goes last |
| `liquid-cycle` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Two waterlogged slabs that hold each other back: both are liquid supports, so both go ahead of the stone, and the plan's bytes are the old ones |
| `rollback-liquids-first` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Lava and a bubble column between solid units: both go behind the last solid unit, and a rollback undoes them first |
| `sand-over-slab` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-6`, `R-WATER-7`, `R-WATER-8`, `R-WATER-9` | Sand over a waterlogged slab that replaces water, and stone beside the slab: the slab holds the sand back, so it is a liquid support and goes first, the plan's bytes are the old ones, and with `--stage 1` a rollback undoes the sand first |
| `stone-over-slab` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | The units of `sand-over-slab` with stone in place of the sand: stone does not fall, so the slab holds nothing back and goes last |
| `falling-not-above` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7`, `R-WATER-9` | Sand beside a waterlogged slab and gravel two cells over it: neither is directly over a cell of the slab, so the slab holds nothing back and goes last |
| `slab-held-under-sand` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7`, `R-WATER-9` | A waterlogged slab that a stone holds back, that stone held back by a second stone, and sand over the slab: the sand waits for the slab although the old order wrote it first, so the order is the two stones, the slab and the sand |
| `sand-over-inlet` | `R-WATER-1`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7`, `R-WATER-9` | Sand over the upper cell of a unit of two cells that plans water in its lower cell and air in its upper cell: the unit holds the sand back over either of its cells, so it goes first and the plan's bytes are the old ones |
| `sand-removed-over-slab` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7` | Sand removed from over a waterlogged slab that replaces water: the unit over the slab plans air, so the slab holds nothing back and goes last |
| `sand-column-over-slab` | `R-WATER-2`, `R-WATER-3`, `R-WATER-4`, `R-WATER-5`, `R-WATER-7`, `R-WATER-9` | A unit of two cells that plans sand in both over a waterlogged slab and stone beside the slab: sand lies over the slab in either order of the unit's cells, so the slab holds the unit back, is a liquid support and goes first, and the plan's bytes are the old ones |
