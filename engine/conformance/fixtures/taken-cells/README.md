# Taken cells fixtures

These conformance fixtures cover `AE3006`, the warning of a cell that an element written later in
a design file takes from a solved one (`R-PLAN-395`). The design builds, but the solved data of the
element that lost the cell was made to have its own block there, so its next solve after the build
finds a block that is not its own and stops. A case states the elements of a site, the forms of
each and the findings the plan makes. Every file here is exact bytes, so `.gitattributes` turns off
line-ending conversion for the directory.

## Rules

`R-TAKEN-1`. `taken_from_solved` is a pair of elements with at least one cell where all of these
hold:

1. the two are in one design file, and the element written later, by the line and then the column
   of its name, takes the cell from the earlier one (`R-PLAN-395`). A cell that elements own
   together, as a surface and another element's overlay on it do, or overlays that merge, is not
   taken from any of them;
2. the earlier element is of a kind with a member that holds solved data, whether or not it names a
   file through it, and is not of a locked library, whose elements the site can neither solve
   (`AE8026` `locked_library`) nor edit. In the library's own source they are the site's own;
3. the earlier element sets the cell to a structure part (a body, surface, overlay, edge or
   fixture) that is not air, and the composed content of the later one there is another one: air,
   another block, another state or another payload. Both are compared as the elements set them,
   before the plan works out sides, posts and corners;
4. neither element names the other in a member that names an element: an element member, a list of
   elements or a field of a record, written or by default.

`R-TAKEN-2`. Each of the two elements gets one finding for each element it shares such a cell
with, placed at its own name, with the other element after the message in place of the final full
stop. The finding lists those cells from the bottom up (y, then z, then x), at most 16, and counts
the others.

`R-TAKEN-3`. The finding is a warning. It neither blocks a plan nor refuses a solve, and no
`downgrade` block can name it.

`R-TAKEN-4`. An element that a finding keeps out of the plan is in no pair: one that could not be
resolved, which gets `AE3003`, `AE3005` or `AE3510` and sets no cell, and one held for a conflict
or for a cause of `AE5001`. An element that only a rule or a report refuses keeps its cells and is
judged.

`R-TAKEN-5`. Elements of different design files that set one cell differently conflict (`AE3004`)
and get no `AE3006`.

`R-TAKEN-6`. A plan made again after the plan is applied has the same findings, except for cells
that depend on what stands in the world: a cell that either element gets from a `Form.Columns`,
from a `Form.GuardedSolid`, from a form placed by an `Anchor.GroundBelow` (its own anchor or that
of a mark it names), or from a form its lowerer makes from a facet of such cells. Applying the plan
can change which cells those are, and with them the finding. A `Form.Removal` reads the world too,
but the air it sets takes no structure part's cell.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `air-cut` | A `cells` element of air written after a solved one cuts two of its cells | `R-TAKEN-1`, `R-TAKEN-2` |
| `earth-and-envelope` | A solved element whose envelope part and firm earth part lose cells to later ones of other content: neither is a structure part, so there is no finding | `R-TAKEN-1` |
| `held-loser` | The earlier element also sets a block the registry does not list, so it has `AE5001` and the pair gets no `AE3006` | `R-TAKEN-4` |
| `held-winner` | The later element has `AE5001`, so the pair gets none | `R-TAKEN-4` |
| `held-conflict` | The earlier element conflicts with an element of another file in another cell, so it is held and in no pair | `R-TAKEN-4`, `R-TAKEN-5` |
| `held-beside-pair` | An element held for `AE5001` in cells of its own, beside a pair that still gets the finding | `R-TAKEN-4` |
| `loser-air` | The earlier element sets air where the later one sets stone | `R-TAKEN-1` |
| `loser-names-winner` | The solved element names the one that takes its cell | `R-TAKEN-1` |
| `locked-library` | Two solved elements in a design file of a locked library share a cell with different blocks and get no finding, while a pair in the site's own file gets it | `R-TAKEN-1` |
| `many-cells` | Twenty cells are taken, of which each finding lists the lowest 16 and counts 4 | `R-TAKEN-2` |
| `other-files` | The two elements are in two files: `AE3004` and no `AE3006` | `R-TAKEN-5` |
| `other-payload` | Two signs with different text share one cell, which is listed, and two with the same text another, which is not | `R-TAKEN-1` |
| `other-state` | The two set one block in two states, and a third cell in one state written two ways, which is not listed | `R-TAKEN-1` |
| `overlay-on-surface` | An overlay written after a solved surface lies on it, and both own the cell, so there is no finding | `R-TAKEN-1` |
| `plain-first` | An element with no solved data loses cells to a solved one written after it | `R-TAKEN-1` |
| `plain-last` | The same two elements, the solved one written first: it loses the cells and both get the finding | `R-TAKEN-1`, `R-TAKEN-2`, `R-TAKEN-3` |
| `same-block` | Two solved elements set the same block in the cells they share | `R-TAKEN-1` |
| `solved-pair` | Two solved elements with different blocks in two cells | `R-TAKEN-1`, `R-TAKEN-2`, `R-TAKEN-3` |
| `solved-pair-reversed` | The same two elements in the other order of writing: the other one loses the cells, and both still get the finding | `R-TAKEN-1`, `R-TAKEN-2` |
| `three-in-one-cell` | Three solved elements set one cell, which the last takes: it makes a pair with each of the other two, and those two make none | `R-TAKEN-1`, `R-TAKEN-2` |
| `two-takers` | A solved element loses one cell to one element and another cell to a second, so it has two findings | `R-TAKEN-2` |
| `winner-names-loser` | The element that takes the cell names the one it takes it from, as a part names its host | `R-TAKEN-1` |

A conformance test in `engine` runs every case: it lowers the elements and plans their cells over a
snapshot of air, and compares the findings. For a plan that does not block it then writes the
plan's cells into the snapshot and makes the plan again, which must write nothing and have the same
findings (`R-TAKEN-6`).

| File | Holds |
|---|---|
| `site.txt` | A line `name\|kind\|names\|path:line:column` for each element, and after those a line `element\|form\|block\|min\|max` for each form, in the order the element's lowerer returns them. The kind is `solved` or `plain`, two kinds of extension element of which the first has a member of solved data and the second a member that names a kit, or `cells`. The names are the elements a member of the element lists, joined by commas, or `-`. The form is `solid`, or `box` for the one box of a `cells` element. A block is written without its `minecraft:` namespace and with any properties in brackets. A sixth field gives the spatial class of a solid's part, `body` when it is absent, `surface`, `overlay`, `envelope` or `earth`, an earth part being firm, and a seventh the part's payload text. The registry lists air, dirt, stone, a log and an oak sign, which has a block entity whose family lets a design set `text` |
| `findings.txt` | A line for each finding of `AE3004`, `AE3006` and `AE5001`, in output order: code, cause, path and line:column. An `AE3006` line goes on with `\|name\|other\|cells`, giving every cell, joined by semicolons. Absent when there is no such finding |
