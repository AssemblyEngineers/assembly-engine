# Report fixtures

The sites that the `report-` cases of the plan fixtures and the report cases of the render fixtures
start from. They show the report contributors that a component registers and the plan calls and writes
as `reports/<segment>.<name>.json` (`R-REPORT-5` to `R-REPORT-8`, `R-LOWER-330` to `R-LOWER-342`,
`R-PLAN-360`, `R-PLAN-361`, `R-PLAN-370`). The cases are in `engine/conformance/fixtures/plan` and
`engine/conformance/fixtures/render`. Every file here is exact bytes, so `.gitattributes` turns
off line-ending conversion for the directory.

## Layout

`base/site/` is a site directory:

- `site.ae`, a site `yard` that uses `fixture.reports`, with bounds from [0, -1, 0] to [15, 15, 15];
- `ae.lock`, which locks the component `fixture.reports` alone, and its jar at
  `.ae/components/<digest>.jar`;
- at `.ae/snapshots/` the stored snapshot `bda5...` of the extension rule fixtures, whose chunk at
  the origin is stone from y -63 to -1 over bedrock and air above but for a chest at [0, 0, 0];
- at `.ae/registry/` the stored registry dump `505d...` of the plan fixtures;
- `.ae/protections.json`, which holds no protection.

`base/sources/fixture.reports/` is the Java source of the classes in the jar, which no plan reads.
The jar is stored entries `component.json`, then `Contribution`, `Entry` and `Kind` of the package
`fixture.reports`, each dated 1980-01-01 00:00 and each class the output of
`javac --release 25 -g:none` compiled against the classes of `org.assemblyengine.extension.api`.
Its `component.json` has the API level `0.5.0`, since it calls `Registry.report`, which level
`0.1.9` added.

`planned/site/` is the `base` site with the design file `solo.ae` and the plan `ae plan` writes
for it against the snapshot `bda5` and the dump `505d`, without the `ir/` directory. The render
cases start from it.

`piers/site/` is a second site `yard` with the same bounds, for the cases about the blocks a plan
replaces:

- `site.ae`, which uses `fixture.piers`;
- `ae.lock`, which locks the component `fixture.piers` alone, and its jar at
  `.ae/components/<digest>.jar`;
- at `.ae/snapshots/` the stored snapshot `5871...`, whose one chunk at the origin is bedrock at
  y -64, stone from y -63 to -2, at y -1 water in the rows z 0 to 3, a waterlogged oak fence at
  [5, -1, 4], a dry oak fence at [6, -1, 4] and stone in the other cells, and air above;
- at `.ae/registry/` the stored registry dump `4b69...` of the plan fixtures, which lists water;
- `.ae/protections.json`, which holds no protection.

`piers/sources/fixture.piers/` is the Java source of the classes in its jar, which no plan reads.
The jar is laid out and compiled as that of `fixture.reports` is, with the classes `Entry`, `Pier`
and `Water` of the package `fixture.piers`. Its `component.json` has the API level `0.5.24`, since
its contributor reads the replaced cells (`R-REPORT-9`) and calls `BlockState.property`
(`R-REPORT-13`). `fixture.piers` registers the role `piers:body`, of class `body`, and the element
kind `pier`, which has the one member `at`, a box, sets that box to `minecraft:stone` and has the
contributor `water`. That contributor's report on an element is an object whose `water` counts the
replaced cells that hold water, those of `minecraft:water` and those whose `waterlogged` is `true`,
and its file is `reports/piers.water.json`.

## The component

`fixture.reports` registers the role `reports:body`, of class `body`, and these element kinds,
each with the one member `at`, a box, and each setting that box to `minecraft:stone`:

| Kind | Contributors | What a contributor reports |
|---|---|---|
| `shelf` | `summary`, `outline` | `summary` an object of the element's name, whether its planned cells are empty, the bounds of the planned cells, the block of the lowest, a negative integer, a string with escapes and an array of two strings; `outline` an array of the three coordinates of the lowest planned cell |
| `jumble` | `jumble` | An object of ten keys in no order, one of them an object of three keys |
| `bomb` | `bomb` | Throws an `IllegalStateException` with the message `the report bomb failed` |
| `fat` | `fat` | A string of 2 MiB |
| `plain` | none | |

The contributors of `shelf` are registered out of the order of their names, so a plan that called
them in the order of registration would show it. A class of the jar builds each report with
`Map.ofEntries`, whose iteration order changes from one run to the next, since the allow-list of
the allow-list gives a component no map that keeps an order. The file of the
component's contributor named `summary` is `reports/reports.summary.json`, because the last
segment of the id `fixture.reports` is `reports`.

## The blocks a plan replaces

A contributor that counts what a plan removes, such as the water a pier displaces, needs the world
the plan was made against. These rules say what it is given. What it counts is its own business.

`R-REPORT-9`. The plan calls a contributor with the element, its `planned` cells and the `replaced`
cells. A contributor written for the element and its `planned` cells alone is called as it always
was, and its reports keep their bytes. One that reads `replaced` declares extension API 0.5.24 or
later.

`R-REPORT-10`. `replaced` holds each cell the plan writes for the element: every cell of `planned`,
and each cell of air that a clear or an `EARTH` part of the element writes, which no element owns and
`planned` leaves out. An `EARTH` part of any other block owns its cells, so they are in both. A
cell two elements co-own is in the `replaced` of both. A cell that is already in place, one the
element lost to another element and one only another element writes are in neither. Of two elements
that clear one cell, the first by name writes it.

`R-REPORT-11`. The content of a cell of `replaced` is the block and the properties the plan's
snapshot gives it, before anything is written. Air is a block like any other. A block entity's
payload is left out, as it is in `planned`. The world as it is while the plan is made is not read.

`R-REPORT-12`. Which elements a contributor is called for stays as it was: those with a cell in
`planned`. An element whose only writes have no owner gets no report, so what it clears is in no
report, and neither is a cell it clears before another element that has one.

`R-REPORT-13`. A component reads one property of a cell's state with `BlockState.property`, and gets
the value it passed when the state does not hold that property. This is how a contributor counts
waterlogged blocks.

A case of the plan fixtures names the `base` site as its `base.txt`, adds its design files, and
plans it against the snapshot `bda5` and the registry dump `505d`. A case of the render fixtures
names the `planned` site. The plan cases `report-replaced-water` (`R-REPORT-9` to `R-REPORT-11`
and `R-REPORT-13`) and `report-replaced-none` (`R-REPORT-10` to `R-REPORT-12`) name the `piers`
site instead, and plan it against the snapshot `5871` and the registry dump `4b69`. No case has a
write without an owner. `ExtensionReportsTest` of the engine shows those.
