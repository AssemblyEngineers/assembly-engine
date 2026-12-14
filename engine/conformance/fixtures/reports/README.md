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

A case of the plan fixtures names the `base` site as its `base.txt`, adds its design files, and
plans it against the snapshot `bda5` and the registry dump `505d`. A case of the render fixtures
names the `planned` site.
