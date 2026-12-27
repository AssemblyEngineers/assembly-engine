# Solve admission fixtures

## When `ae solve` admits a solve

`ae solve <element>` compiles the site before it starts the solver, and these rules say which
blocking findings of that compile it can start over. A warning never stops a solve.

`R-SOLVEADMIT-1`. A lowerer that refuses with exactly `stale_solution` while its element has a
solved file, or with exactly `missing_solution` while it lacks one, gives `AE3005` `stale` or
`absent`. That finding waits for a solve, as one of `AE3005` `stale` or `absent` that the Engine
raises itself does.

`R-SOLVEADMIT-2`. A lowerer that refuses with exactly `re-solve <name>`, naming its own element,
while that element has a solved file, waits for a solve too, though its finding is `AE3003`
`refused`.

`R-SOLVEADMIT-3`. A solve is admitted when every blocking finding of the compile is about solved
data that waits for a solve, or is a dependency that ends at such a finding. Which elements the
findings belong to does not matter: the solve's target does not have to be one of them or to name
one of them.

`R-SOLVEADMIT-4`. Any other blocking finding but those of `R-SOLVEADMIT-6` and `R-SOLVEADMIT-7`
refuses the solve, and the refusal gives every blocking finding of the compile. No job starts and no
job directory is made.

`R-SOLVEADMIT-5`. `ae/job/start` does not ask this question: rules 1 to 4 are about `ae solve`.
After its own guards, it starts a solve of any element whose problem the checkpoint holds whole,
whatever findings other elements have. A finding of form, or in a kit, leaves no element's problem
whole, so a start then gives `Content modified`. The checkpoint is that of the last compile that
bound, so a design whose current text does not bind is solved as it last bound, and the jobs
contract still judges what the result offers: a syntax finding in the element's file refuses the
edit with `syntax`. The plan of an accepted result is judged as any plan is. The
[pending solve cases](../pending-solve/README.md) pin this.

`R-SOLVEADMIT-6`. `AE4173` `uncarried` refuses no solve, of `ae solve <element>` or of
`ae solve --stale`. It says that a deck must not be built before something carries it, and the plan
blocks on it (`R-CARRY-11`). The deck keeps its cells and every solver's problem is whole, and the
carrier that is missing may itself need solving first. A run that another finding of the compile
refuses still gives this one among the blocking findings. `AE8029` `ambiguous_solver` and
`no_solver`, which a run finds as it picks its solvers, are given alone. `AE8029` `cycle`, which
leaves the run no order, follows the blocking findings of the compile. `AE4174` says that a
component states a span wrongly, and it refuses a solve of either command by `R-SOLVEADMIT-4`.

`R-SOLVEADMIT-7`. `AE4090` `newly_floating`, `AE4160` `falling`, `AE4161` `decaying`, `AE4170`
`open_seam`, `AE4171` `unmet_support`, `AE4361` `failed` or `unknown_content` for a
[finished rule](../finished-rules/README.md), `AE5004` `unwritten_dependent`, `AE5009` `blocks_stand` and
`AE5270` of any cause refuse no solve, of `ae solve <element>` or of `ae solve --stale`. Findings
about the finished plan block the plan, not the solve, since a solver reads the world and the
design, and its answer may be what removes them, as with lamps that are left floating or hanging
where their bridge was until they are solved for its new place, or that stand over the raised
bridge's parapet, where they leave the posts of its walls untold. A deleted element whose blocks
still stand is one of these
(`R-PLAN-403` of the [plan fixtures](../plan/README.md#elements-that-still-stand)): a solve of
another element changes nothing in its blocks, and the element that replaces it may need its first
solve before the old one is taken out. A run that another finding of the compile refuses still
gives these among the blocking findings. `AE4162` judges the finished plan too and refuses a solve
by `R-SOLVEADMIT-4`: a compile that finds it reports no other finding, so nothing says whether
another one would refuse the solve.

## Cases

Each line of `cases.txt` starts with five pipe-separated fields: case name, requirement ids,
solve target, captured extensions, and expected result. In the last field `start` means
admission; otherwise the field lists the original blocking findings in output order as
`code:cause:element` entries separated by commas.
Some cases also have two fields for their `ae plan` run: `needs_solve` for the refusal of a plan
that waits for a solve, which publishes no plan (`R-PENDSOLVE-9`), or `blocked` with the number of
cell files of a published plan that must not be applied, then the ordered planning findings, in the
same notation and without the `AE5007` warning of an element that sets no cells.

`refusals.txt` pins the mixed cases independently as four pipe-separated fields: case
name, number of worker starts, job directory state and the complete canonical JSON
terminal event. The gate verifies the ordered findings, messages, places and null result.
The CLI run also verifies the worker start count and job directory state.

Each line of `stale.txt` is a case whose site `ae solve --stale` admits too, then a pipe and the
elements it starts a job for, in order, separated by commas (`R-SOLVEADMIT-7`).

The extensions field is a semicolon-separated list of `name:state:inputs` entries. An input
prefixed with `+` is declared as a lowering digest read; an input without `+` is named by
an element member but has no lowering read. Inputs are separated by commas; `-` means none.
A `+` edge to a name with no declaration gives a lowering `unknown_read`.
An input prefixed with `~` is a local name spelled as that element (`R-NAMES-11`). It names no
element, so it makes no dependency and gives a solver no access.
The generated design declares elements in name order, one per line of the same file.

| State | Captured condition |
|---|---|
| `fresh` | No stale or failed input of its own. |
| `stale` | Valid solved envelope from different bounds. |
| `invalid` | Invalid solved envelope. |
| `declared` | Valid envelope; lowerer declares the `stale_solution` cause. |
| `declared-nosolution` | Lowerer declares the cause, but no solved member is present. |
| `declared-prefix` | Valid envelope; lowerer appends words to the declared cause. |
| `legacy` | Valid envelope; lowerer gives the exact legacy reason. |
| `legacy-nosolution` | Exact legacy reason, but no present solved member. |
| `prefix` | Valid envelope; lowerer appends words to the legacy reason. |
| `wrong-name` | Valid envelope; legacy reason names another element. |
| `refused` | Ordinary lowering refusal. |
| `absent-read` | Lowerer attempts to read an absent optional input. |
| `hangs` | Lowerer sets one cell and states a span over it, which only a `bridge` carries. |
| `hangs-nowhere` | Lowerer states a span over no cell of the element. |
| `bridge` | Lowerer sets one cell beside that span and carries the element `deck` over it. Two of them give each other `AE4175`, a warning. |
| `cut` | Lowerer sets the cell of a `bridge` beside the span to air. Written after a `bridge`, it takes that cell from it, and both get `AE3006`, a warning (`R-TAKEN-1` of the [taken cells fixtures](../taken-cells/README.md)). |
| `deleted` | No line of the design: a `span` of `fixture.takeout`, the component of the [still-built cases](../still-built/README.md), was applied to the site under the name and then left out, which is `AE5009`. |
| `cuts-loose` | Lowerer sets the stone under another stone to air, so that one is `AE4090`. |
| `drops` | Lowerer sets sand in the side of a column, over air, which is `AE4160`. |
| `decays` | Lowerer sets oak leaves on the floor, where there is no log, which is `AE4161`. |
| `undermines` | Lowerer sets the stone under a sand block to air, which is `AE4162`. |
| `strands` | Lowerer sets oak log in the floor under a lantern that it does not write, which is `AE5004`. |
| `gapes` | An element of a kind with a seam condition that lists stone, with a seam cell that holds air, which is `AE4170`. |
| `overhangs` | An element of a kind with a support condition that lists sand, set on the stone floor, which is `AE4171`. |
| `unlisted` | Lowerer sets a block that the registry dump does not list, which is `AE5001`. |
| `edged` | Lowerer sets a wall on the edge of the stored snapshot, so that its post cannot be told, which is `AE5270`. |
| `ruled` | An element of a kind with a rule that faults it, which is `AE4360`. Its finding is named by the rule's text. |
| `finished` | A finished rule that faults its element, giving `AE4361` with the rule's text. The cell is distinct from the ordinary rule's cell. |

A case with one of the last ten states runs on a site of its own kind: it locks the vanilla block
pack, which says what falls and what decays, it stores the vanilla registry dump, which says what
leans on what, and its snapshot holds a stone floor with the blocks those states need.

The CLI conformance run uses these cases with an actual registered lowerer, captured binding and
solver. A successful admission starts the worker; a refusal does not create a job directory and
retains the original blocking findings.
