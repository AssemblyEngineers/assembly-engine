# Seam terminals fixtures

These conformance fixtures cover seam terminals. A case states the extension elements
of a site with the seam conditions of each element's kind, the forms each element's lowerer
returned, in order, the roles an element's `owns` block lists, the site's bounds, and the contents
that cells hold in the world after the plan. The expected results are the cells each element sets,
the findings, and the seam cells the plan tests. The cases do not hold a plan directory, whose
bytes are the business of the plan directory fixtures, and they state no composition among
elements: no two elements of a case set one cell. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `elements.txt` | The elements, one to a line, in ascending order of name, with the fields below separated by vertical bars |
| `forms.txt` | The forms the lowerers returned, one to a line, the lines of one element together in the order the lowerer returned them and the elements in ascending order; absent when no element has a form |
| `contents.txt` | The block ids that cells hold, one to a line, as a position and a block id separated by a vertical bar, in ascending order of y, then z, then x; absent when the world holds none of interest |
| `owns.txt` | The roles an element's `owns` block lists, one element to a line as the name and the roles separated by commas, in ascending order of name; absent when no element has a block, and an element with no line owns every role |
| `bounds.txt` | The site's bounds as one line, the lowest and the highest cell inside them as two positions separated by a vertical bar; absent when the case states none |
| `expected.txt` | The expected outcome, as the table below gives it |
| `findings.txt` | The lines of `AE4170` and `AE4172` the plan prints, in order of path, line and column: code, cause, file, line:column; absent when there are none |

The fields of an element, in this order:

| Field | Holds |
|---|---|
| `name` | The element's name |
| `kind` | The element kind, a word |
| `seam` | `-` when the kind has no seam condition, otherwise its conditions joined by `+`, each as `kinds/blocks`, each of those `-` or names separated by commas, and not both `-` |
| `held` | `-`, or `AE5001` for an element held out of the plan by that finding, which the case states and the check works out only for a cell outside the bounds |
| `place` | `file:line:column` of the element's name in its design file |

A line of `forms.txt` is one of these, where a position is `x,y,z`:

```
element|solid|min|max[|role]
element|cells|position;position;...[|role]
element|sweep|path|profile
element|terminal|position|side
```

A `solid` is a `Solid`, the cells of the box between two corners. A `cells` is a `Cells`. A `sweep`
is a `Sweep` with a path of at least two positions separated by semicolons and a profile of
`across,up` or `across,up,role` sections separated by semicolons, or `-` for an empty profile,
which the API allows: the sweep then sets no cell and gives no seam cell. A `terminal` is a
`Terminal` whose side is `up`, `down`, `north`, `east`, `south` or `west`. The role of a part, a
word, is `main` when a line names none. A `Terminal` takes a `Position`, so a case places it at a
cell by its coordinates, and an element placed through an `Anchor.Named` or an
`Anchor.GroundBelow` cannot state one: its cells are known only when the plan resolves it.

The site's bounds are those of `bounds.txt`. A case with none gets the smallest box that holds
every position it names: the cells its forms set before any drop of roles, the position of each
`Terminal` and the positions of `contents.txt`. So the bounds of such a case hold each cell an
element sets and each cell its contents list, a seam cell met by an owner or a block is inside
them, and no element of it reaches out of them. A case that wants the bounds to matter states them.

The first line of `expected.txt` is `blocking: true` or `blocking: false`: whether an element has a
finding or is held out. Each line after it is one element, in the order of `elements.txt`, as
`name|sets|finding|tested`.

The `sets` of an element are the cells its forms set once the roles its `owns` block does not list
are dropped, which are none for an element with a finding of `AE3003`. A sweep that would set a
cell outside the bounds sets none (`R-LOWER-84`), while a solid or a cells form counts each of its
cells, as the element's finding of `AE5001` is for a cell it sets there (`R-LOWER-48`). A terminal
is judged by the cells its forms set before the drop and the bounds, as the lowerer returned them,
and then follows its cell: it gives its seam cell only while its position is among the `sets` and
inside the bounds. The check holds an element that sets a cell outside the bounds and has no finding
of `AE3003` to state `AE5001` in `held`, and an element with a finding of `AE3003` to state none
(`R-LOWER-95`); it works out no other cause of `AE5001`. The `finding` is `-`, or the code and
cause: `AE3003 terminal_outside`, `AE3003 terminal_inward`, `AE4172 no_seam` or `AE4170 open_seam`.
The `tested` are the seam cells the plan tests with the seam conditions of the element's kind, as
positions separated by semicolons in ascending order of y, then z, then x, or `-` for an element
with a finding of `AE3003`, one held out, one whose kind has no condition, and one with no seam
cell. A seam cell meets a condition when it lies inside the bounds and an element of a listed kind
owns it, which an element that is neither held out nor invalid does for each cell it sets, or when
`contents.txt` gives it a listed block; an element gets one `AE4170` when some seam cell fails some
condition of its kind.

`findings.txt` holds no line of `AE3003`. The causes `terminal_outside` and `terminal_inward` are
stated in `expected.txt`, since `findingCatalogCheck` refuses a fixture line
for a cause the catalog lacks.

The `seamTerminalsFixtures` task checks each case with a validator of its own, independent of every
implementation, and checks the expected finding against the catalog entry of
`AE4172`. A conformance run maps a case to the inputs of the engine's cell planner: the site's
bounds, which are those of `bounds.txt` or, with none, the box that holds every position the case
names, the snapshot, the registry with each seam condition of each kind that has one, and a
lowerer for each element that returns its forms. It compares the findings, the cells set and the
seam cells tested with `expected.txt` and `findings.txt`. The cases keep to cells, roles and the
blocks of `contents.txt`, so a run gives each form a part of the role the form names, or of one
role the kind registers when it names none, an element with a line in `owns.txt` the `owns` block of
those roles, and each cell the block it needs. The clauses the cases cannot state are named, with
the engine test that verifies each.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `sweep-seam` | `R-SEAM-4` | A sweep's two ends are seams, one cell past each end for each section of its profile, and a junction or a listed block meets them |
| `terminal-seam` | `R-SEAM-3`, `R-SEAM-4` | A Terminal at each end of a solid marks a seam without setting a cell, and the cell past each is tested: the one nothing owns is `AE4170` |
| `all-sides` | `R-SEAM-3`, `R-SEAM-6` | A Terminal on each of the six sides of a cell moves it one step its own way, and six open seam cells give one `AE4170` |
| `all-sides-bounded` | `R-SEAM-3`, `R-SEAM-6` | The same six terminals in stated bounds that hold every seam cell, so the plan tests all six cells inside the bounds and each side is told apart by the cell it tests |
| `sweep-and-terminal` | `R-SEAM-4`, `R-SEAM-6` | An element with a sweep and a Terminal has the seam cells of both, and an open one of each kind gives one `AE4170` |
| `two-terminals` | `R-SEAM-3`, `R-SEAM-4`, `R-SEAM-5` | Two terminals at one cell facing different sides are two seams, a repeated side is one, and the order of the forms changes nothing |
| `terminal-outside` | `R-SEAM-2`, `R-SEAM-7` | A Terminal at a cell the element does not set, or on an element that sets none, is `AE3003` `terminal_outside` and the element sets no cell |
| `terminal-inward` | `R-SEAM-8` | A Terminal whose seam cell is a cell the element sets is `AE3003` `terminal_inward` |
| `cause-order` | `R-SEAM-7`, `R-SEAM-8`, `R-SEAM-9` | The first terminal in the list that breaks a rule names the cause, and one that breaks both is `terminal_outside` |
| `no-seam` | `R-SEAM-10`, `R-SEAM-11`, `R-SEAM-12` | An element that sets cells, with a seam condition and no sweep or terminal, is `AE4172` and blocks the plan, while a kind with no condition is not |
| `no-cells` | `R-SEAM-10` | An element that sets no cell is exempt, with a seam condition or without |
| `held-out` | `R-SEAM-13` | An element held out of the plan gets neither `AE4172` nor `AE4170` and tests no seam cell |
| `empty-profile` | `R-SEAM-10` | A sweep with an empty profile gives no seam cell, so the element that also sets a cell has the finding of an element with no sweep, and one that sets nothing else is exempt |
| `two-conditions` | `R-SEAM-10` | A kind with two seam conditions gives one `AE4172` for an element with no seam, and one `AE4170` when a seam cell fails one of them |
| `owns-drop` | `R-SEAM-8`, `R-SEAM-10`, `R-SEAM-14` | A terminal is judged before the drop of `owns` and then follows its cell: a dropped cell gives no seam and the element gets `AE4172`, a cell a kept part also sets keeps it, and a seam cell only a dropped part sets is still inward |
| `site-bounds` | `R-SEAM-4`, `R-SEAM-14` | A seam cell outside the bounds is open whatever the world holds there, and a terminal of an element that reaches out of the bounds is valid and gives no seam cell |
| `not-owners` | `R-SEAM-7` | An invalid element and a held out one own no cell, so a seam cell that either sets is open |
| `sweep-facing` | `R-SEAM-4` | A segment whose differences tie, or that has one cell, faces east, and the seam cells of its sweep follow |
