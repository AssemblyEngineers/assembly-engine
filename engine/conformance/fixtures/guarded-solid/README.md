# Guarded solid fixtures

Each plan case uses one extension element named `fill`, optionally with a `cells` peer named `peer`. The cells lie on one row at `y = 0`, `z = 0`; the numbers in the fixture are x offsets from the row's origin. The row has solid support beneath it.

- `shows` lists the requirements the case verifies.
- `snapshot` lists block states from offset 0. A state can have one property, as in `minecraft:water[level=4]`. `?` is a cell outside the captured chunk, not air. The last entry also sets the site's high x bound.
- `owns` lists the roles the element owns; omit it to own all its roles.
- `guard` and `solid` give the inclusive low and high offsets, role class, role name, tag and output block. A `guard` then lists its permitted snapshot block ids. `clear` gives just the endpoints. Form rows are in emission order.
- `terminal` gives an offset and `WEST` or `EAST`. `seam` gives the offset of a seam available to the plan's seam conditions. This may be outside the site. A held-out element has no such seam.
- `check-seam` declares a seam condition that accepts air. The plan reports an open seam if a tested cell lies outside the site.
- `peer` gives the inclusive low and high offsets of the peer's box and its block.
- `read-facet` names a role whose candidate cells another element reads. `facet` gives each offset and block that read returns.
- `source` overrides the position of `fill` with a path, a 1-based line, and a 1-based column. The default is `fill.ae 1 6`.
- `write` gives the offset, snapshot state, planned state, owner, and role for each changed cell, in offset order. `- -` denotes no owner. No row means the plan writes no cell.
- `findings.txt`, when present, gives `code cause element` in finding order. An `AE5008` row adds `path:line:column` and `-` for no cell positions and no omitted count.

The constructor cases have an `api` row instead of a plan. `null` gives each argument position to replace with null in a separate constructor call; `copy` gives a list that the caller changes after construction, testing that the original entries remain unchanged and cannot be edited through the accessor.

## Cases

| Case | Requirements |
|---|---|
| `constructor-copy` | `R-GFILL-2` |
| `constructor-null` | `R-GFILL-1` |
| `empty-list` | `R-GFILL-4`, `R-GFILL-9` |
| `empty-list-unknown` | `R-GFILL-5`, `R-GFILL-9`, `R-GFILL-11` |
| `legacy` | `R-GFILL-3` |
| `mixed` | `R-GFILL-4`, `R-GFILL-9`, `R-GFILL-10` |
| `outside` | `R-GFILL-6`, `R-GFILL-11` |
| `peer-loss` | `R-GFILL-4`, `R-GFILL-7`, `R-GFILL-9` |
| `peer-skip` | `R-GFILL-4`, `R-GFILL-7`, `R-GFILL-9`, `R-GFILL-10` |
| `seam-at-edge` | `R-GFILL-11` |
| `seam-held-unknown` | `R-GFILL-5`, `R-GFILL-11` |
| `terminal-skipped` | `R-GFILL-9`, `R-GFILL-11` |
| `unowned` | `R-GFILL-8`, `R-GFILL-11` |
| `unknown` | `R-GFILL-5`, `R-GFILL-9`, `R-GFILL-11` |
| `winners` | `R-GFILL-4`, `R-GFILL-7` |
