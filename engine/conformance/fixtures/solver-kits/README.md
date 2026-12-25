# Kit solver fixtures

These conformance fixtures cover a kit read by a solver. A case is a site whose elements are
solved in the worker. The rules are `R-KIT-26`, `R-KIT-28`, `R-KIT-33` and `R-KIT-35` of the
[kit fixtures](../kits/README.md). Every file here is exact bytes.

From `engine/`, run `./gradlew :cli:conformance --tests '*SolverKitConformanceTest'`. The test
builds the component `fixture.kitsolve` from `cli/src/conformance/java/fixture/kitsolve/`, lays the
stored snapshot and registry dump of the lowering cases beside the case's files, locks the block
pack `fixture.follows` of those cases, whose jar each case holds at `.ae/components/`, so that
the kits' stairs need no shape written, and solves each `wall` with the solver `cells` unless a
case says otherwise.

A `wall` sweeps the first section of its kit along a straight leg from `from.min` to `to.min`,
turned and painted for the way the leg runs and climbs, and leaves out the paint `spare`. Its
lowerer and the solver call one method for it. The solver gives the forms to `Problem.lower` and
writes the cells it is told, one to a line, as the position, the block and each property as
`name=value`, from the bottom up, by y, then z, then x. A `probe` has the members of a `wall` and
stands one block, and its solver builds what a `wall` would, so that it runs where the kit would
refuse the wall before any solver starts. A plan warns of blocks that the design builds in the air
(`AE4091`), so `cells` elements stand stone legs under the walls that climb.

Two solvers lower nothing, so a solve with one records only what its kits turned. `turns` builds a
`probe`'s walls and saves `turned`, or the message of the kit's refusal. `beside`, the solver of a
`pair`, does the same for the element its `beside` member names.

A case holds `site.ae`, `walls.ae`, its kits under `data/kits/`, `kinds.txt`, which names the
members the designs write, and what the run gives. A case whose kit is a library's holds the library
under `.ae/libraries/` and the `libraries` of its lock in `libraries.json`:

| Entry | Holds |
|---|---|
| `<element>.txt` | What the solver saved for the element |
| `findings.txt` | For a run that solves nothing: the findings, one per line, as the code, the cause, the path and the line and column |

| Case | Shows | Requirements |
|---|---|---|
| `kit-solve-walls` | Walls that run and climb different ways, the walls of the lowering cases `kit-headings` and `kit-slopes`: the solver is told the cells a plan of the site gives the same elements | `R-KIT-26`, `R-KIT-28`, `R-KIT-33` |
| `kit-solve-library` | Walls whose kit a locked library ships, named as `fixture.walls:kits/wall.aekit`: the solver and the lowerer read the same kit | `R-KIT-25`, `R-KIT-26`, `R-LIBFILE-1` |
| `kit-solve-unturnable` | A wall that runs south with a block that cannot be turned: the solver catches the kit's refusal and saves its message. The solved file goes stale when the dump changes so that the block turns | `R-KIT-33`, `R-KIT-35` |
| `kit-solve-record` | A `probe` solved with `turns` and a `pair` solved with `beside`, which reads the kit of a `wall` it names: both solved files go stale when the dump changes a turned block, and stay current when it changes a block no kit names | `R-KIT-35` |
| `kit-solve-broken` | A kit with a finding: the run reports the kit's findings and no solver starts | `R-KIT-26` |
