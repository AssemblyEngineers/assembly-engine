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

## Repeating a kit reference

`R-KIT-36`. A solver can ask `Problem.kitReference` for a kit member of its target. Supply
the exact declaration, including whether it is optional. A different declaration or one that
does not name a kit throws `IllegalArgumentException`. A null declaration throws
`NullPointerException`. The answer is the string a design can use for the same file, without
quotes. It is the written string, the registered default when omitted, or empty when the
member has neither. A site path starts below the site's `data/` in every editable design file.
A library path keeps its id and colon. Use `Edit.string` to assign the answer. The usual design
checks apply to the assignment and its destination.

`R-KIT-37`. A solved context records only the questions asked, in `kitReferences` between
`inheritance` and `links`. The field is absent for no questions. Otherwise it is a nonempty
array of `[member, reference]` pairs, once per member in code point order. The reference is a
valid kit path or null for an empty answer. A malformed field makes the envelope invalid.
Replay against the target's current kit declarations and effective references. A missing kit
declaration or a changed answer makes the solve stale, even when both files have identical
bytes. Writing out the same default preserves the answer. A proposal that would change an
answer fails the edited design check. A guarded review repeats that check. This question alone
requires no guard. It changes no digest or earlier solution.

For the `copy` solver, start with `kit-solve-library` and keep only `eastward`. Use the original
library reference, or copy the library file below the site's `data/` and name that copy.
The offer writes a second wall to `more/walls.ae`. Accept the offer and solve the new wall
with `cells`. Its cells are those of `eastward` shifted 6 blocks along z. Change the original
reference to the other file and check that only the original solve is stale. For `sample`,
leave out the optional members `kit` and `extra`. Only `kit` has a default, the library file.
The new wall must name it explicitly. Check the missing answer for `extra` and its replay.

For `rename`, start with the library reference and its site copy. The solver asks for the
library reference and proposes the site copy on the same member. Refuse the offer as stale.
For `plain`, the solver reads the loaded kit and writes its name. Check the entire version 1
frame against the original context and the five payload bytes of `walls`. The `copy` solver
also checks that an unknown member, a different presence and a solved member are refused
without recording a question.
