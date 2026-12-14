# Extension rule fixtures

The site that the `rule-` cases of the plan fixtures start from. They show the rules that
a component registers and the plan calls (`R-EXTRULE-6`, `R-PLAN-340` to `R-PLAN-348`). The cases are in
`engine/conformance/fixtures/plan`, and the registration rules that need no plan are in the `rule-`
cases of the components fixtures and in `ApiValuesTest` of `extension-api` (`R-EXTRULE-7`,
`R-EXTRULE-8`). Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

## Layout

`base/site/` is a site directory:

- `site.ae`, a site `yard` that uses `fixture.rules`, with bounds from [0, -1, 0] to [15, 15, 15];
- `ae.lock`, which locks the component `fixture.rules` alone, and its jar at
  `.ae/components/<digest>.jar`;
- at `.ae/snapshots/` the stored snapshot `bda5...` of the extension condition fixtures, whose chunk
  at the origin is stone from y -63 to -1 over bedrock, air above but for a chest at [0, 0, 0], and
  whose chunks to the east hold no cells;
- at `.ae/registry/` the stored registry dump `505d...` of the plan fixtures;
- `.ae/protections.json`, which holds no protection.

`base/sources/fixture.rules/` is the Java source of the classes in the jar, which no plan reads.
The jar is stored entries `component.json`, then `Check`, `Entry` and `Kind` of the package
`fixture.rules`, each dated 1980-01-01 00:00 and each class the output of
`javac --release 25 -g:none` compiled against the classes of `org.assemblyengine.extension.api`.
Its `component.json` has the API level `0.5.0`, since it calls `Registry.rule`, which level `0.1.8`
added.

## The component

`fixture.rules` registers the roles `rules:body` and `rules:latch`, both of class `body` and the
second scoped, and these element kinds, each with the one member `at`, a box, and each setting that
box to `minecraft:stone`, under `rules:latch` for `latch` and under `rules:body` for the rest:

| Kind | Rules (margin) | What a rule does |
|---|---|---|
| `slab` | `far` (3), `east` (1) | `east` returns `stone to the east` when the cell one step east of the box, at the height and depth of its lowest corner, holds stone. `far` returns `stone three cells east` and `also: stone three cells east`, in that order, when the cell three steps east holds stone |
| `crash` | `boom` (1) | Throws an `IllegalStateException` with the message `the rule boom failed` |
| `peek` | `outside` (1) | Reads the cell two steps east of the box, past its margin |
| `tally` | `count` (1) | Returns `call N`, where N counts the calls of this rule in the load, this one included. A class of the jar holds the count in a static field, which one load's class loader keeps apart from another's |
| `latch` | `boom` (1) | Throws as `crash`'s rule does, for an element under a scoped role |
| `plain` | none | |

The rules of `slab` are registered with `far` before `east`, but nothing in a plan's output shows
the order the rules ran in, since the findings are sorted by message (`R-PLAN-343`); the unit test
`ExtensionRulesTest` pins the call order. A class of the jar compares a block with
`Object.equals` and not `String.equals`, since the allow-list gives
a component no member of `String`.

A case of the plan fixtures names this site as its `base.txt`, adds its design files, and plans it
against the snapshot `bda5` and the registry dump `505d`. Every plan of the site holds
`rule_margin` 3, the largest margin of the component's rules.
