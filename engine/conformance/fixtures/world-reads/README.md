# World read fixtures

A solved file records what its solver was told of the world, so that a later plan, check or editor
session can ask the world the same questions and notice a changed answer. A long bridge asks about
more than a million cells, nearly all of them air or one kind of ground. The record therefore writes
each distinct answer once and the cells as vertical runs.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-READS-1` through `R-READS-7`.

```json
"world": {
  "cells": [
    {"entity": false, "state": ["minecraft:stone", {}]},
    {"state": ["minecraft:air", {}]}
  ],
  "runs": [[3, 20, -4, 4, 0], [3, 20, 0, 60, 1]]
}
```

## Requirements

**R-READS-1.** The `world` member of a solve's context is an object with `cells` and `runs`. It is
present exactly when `areas` is, under the same rules as before, and both of its lists are empty for
a solve that asked for the areas and read no cell.

**R-READS-2.** An entry of `cells` is what the solver was told of one cell. It is an object with one
or more of `biome`, `entity` and `state`, and holds those that the solver asked for. Their values
are the biome id, whether the cell holds a block entity, and the block with its properties. Each is
null where the snapshot does not cover the cell, and `biome` also where the snapshot covers the cell
and holds no biomes. `entity` and `state` in one entry are both null or both known.

**R-READS-3.** A run is `[x, z, y, count, cell]`: the `count` cells from `y` upward in the column at
`x` and `z` were each told the entry of `cells` at that index. Coordinates are signed 32-bit
integers, the highest cell of a run included, and `count` is at least 1.

**R-READS-4.** There is one way to write a set of reads. Runs are in order by x, then z, then y, and
no two share a cell. Two runs of one column that touch differ in their entry. The entries of `cells`
are all different, each is used, and they stand in the order in which the runs first use them.

**R-READS-5.** Replaying the record asks the current world exactly the questions that the solver
asked and no other, and the solve is stale when one answer differs. The runs therefore keep what a
summary would lose: which cells were read, and which of the three questions was asked of each.

**R-READS-6.** A record that breaks one of these rules makes the file invalid, wherever in the
record it is and whether or not an earlier cell already differs from the world. No record names more
than 67,108,864 cells over all of its runs. A file with more is invalid, found before any cell is
asked, and a solve that read more fails instead of writing a file.

**R-READS-7.** A file whose `world` is the older list, one row for each question, is read as before,
with the same rules and the same verdicts. The limit on cells is not one of them. No solve writes
that form.

The envelope around the context keeps its version, since an extension that reads the payload skips
the context by its length and is not touched by this. An Engine that knows only the older list finds
a file with runs invalid (`AE3005`), and a solve does not replace an invalid file. There the file
has to be deleted before the element is solved again.
