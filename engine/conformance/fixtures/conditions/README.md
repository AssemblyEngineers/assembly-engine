# Extension condition fixtures

The site that the `condition-` and `downgrade-` cases of the plan fixtures start from. They show
the terminal-seam and captured-support conditions that a component declares and the plan evaluates (`R-EXTCOND-5` to
`R-EXTCOND-18`), and the `downgrade` blocks that make their findings warnings (`R-PLAN-380` to
`R-PLAN-385`). The cases are in `engine/conformance/fixtures/plan`, and the declaration rules that
need no plan are in the `condition-` cases of the components fixtures and in `ApiValuesTest` of
`extension-api`. Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

## Layout

`base/site/` is a site directory:

- `site.ae`, a site `yard` that uses `fixture.conditions`, with bounds from [0, -1, 0] to
  [15, 15, 15];
- `ae.lock`, which locks the component `fixture.conditions` alone, and its jar at
  `.ae/components/<digest>.jar`;
- the stored snapshot of the plan directory case `one-box` at `.ae/snapshots/`, whose chunk at the
  origin is stone from y -63 to -1 over bedrock, air above but for a chest at [0, 0, 0], and
  whose chunks to the east hold no cells;
- at `.ae/registry/` the stored registry dump `505d...` of the plan fixtures, with sturdy faces on
  stone, bedrock and logs;
- `.ae/protections.json`, which holds no protection.

`base/sources/fixture.conditions/` is the Java source of the classes in the jar, which no plan
reads. The jar is stored entries `component.json`, then `Entry` and `Kind` of the package
`fixture.conditions`, each dated 1980-01-01 00:00 and each class the output of
`javac --release 25 -g:none` compiled against the classes of `org.assemblyengine.extension.api`.

## The component

`fixture.conditions` registers the roles `conditions:track`, `conditions:port`, `conditions:lamp`,
`conditions:hook` and `conditions:rim`, all of class `body`, and these element kinds:

| Kind | Members | Sets | Condition |
|---|---|---|---|
| `lane` | `from`, `to` | A sweep of `minecraft:oak_log` along the straight path from the first cell of `from` to the first cell of `to` | A seam: the kind `port` or the block `minecraft:bedrock` |
| `strip` | `from`, `to` | The same sweep | None |
| `port` | `at` | `minecraft:stone` in the box `at` | None |
| `lamp` | `at` | `minecraft:oak_log` in the box `at` | A support on the cell below: the block `minecraft:bedrock` |
| `hook` | `at` | `minecraft:oak_log` in the box `at` | A support on the cell to the north: a sturdy face |
| `rim` | `at` | `minecraft:oak_log` in the box `at` | A support on the cell to the east: the block `minecraft:bedrock` or a sturdy face |

A case of the plan fixtures names this site as its `base.txt`, adds its design files, and plans it
against the snapshot `bda5` and the registry dump `505d`.
