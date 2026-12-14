# Built elements fixtures

These conformance fixtures cover built elements. A case states the model of a plan
whose elements may already be built, or the live records of an index with the receipts that wrote
them, and the expected findings, cells written, elements released,
the rules and contributors called and what apply does, or what `ae index diff` answers. The cells
hold real contents and the masks are real masks, so the case does not say which cells are in place:
the check works that out with the equality of `R-SYNC-56`. The cases do not hold a plan directory,
whose bytes are the business of the plan directory fixtures. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `elements.txt` | For a plan case, one element to a line, in ascending order of name, with the fields below separated by vertical bars |
| `cells.txt` | For a plan case, the cells the elements set, one group to a line; absent when no element sets a cell |
| `masks.txt` | The masks of block pack families, one family to a line; absent when there are none |
| `dimension.txt` | For a plan case whose stored snapshot is of another dimension than the site's, the one line `other`; absent otherwise |
| `index.txt` | For a plan case, the names of the elements the index holds live records of, one to a line, in ascending order; absent for an empty index |
| `receipts.txt` | For a drift case, the receipts of the store, one to a line, in ascending order of id |
| `records.txt` | For a drift case, the live records of the index, one to a line |
| `expected.txt` | The expected outcome, as the tables below give it |
| `findings.txt` | For a plan case with findings, the `AE5007` lines the plan prints, in order of path, line and column: code, cause, file, line:column; absent when there are none. The cause is `sets_no_cells` for an element that sets no cell and `nothing_written` for any other |

A case holds `elements.txt` or `records.txt`, and not both. `cells.txt`, `dimension.txt` and
`index.txt` belong to a plan case, and `receipts.txt` to a drift case.

A content is a block id, then its properties in brackets and its payload in braces when it has
any: `minecraft:chest[facing=north]{Items=a}`. A payload is a list of tags, each a name and a
value, so `{}` is a payload with no tag and no braces is no payload. A mask path is one tag name.

The fields of an element, in this order:

| Field | Holds |
|---|---|
| `name` | The element's name |
| `kind` | `cells`, `extension`, or `cells_without_base` for a `cells` element whose `owns` block does not list `core:base` |
| `adopt` | `no` or `in_place`; an extension element adopts no cell |
| `rules` | `yes` when the element's kind registers a rule, otherwise `no` |
| `contributors` | `yes` when the element's kind registers a report contributor, otherwise `no` |
| `finding` | `-`, or `AE3003`, `AE3004` or `AE5001` for an element that has that finding and so is held out of the plan |
| `place` | `file:line:column` of the element's name in its design file |

Only an extension element has a rule or a contributor. A `cells_without_base` element sets no cell,
and a `cells` element sets at least one.

The fields of a group in `cells.txt`:

| Field | Holds |
|---|---|
| `element` | The element that sets the cells |
| `count` | How many cells the group has |
| `planned` | The content the design plans at each of them, which is the content that composition gives the cell |
| `found` | The content the stored snapshot holds at each of them |
| `owner` | `-` when the element owns the cells, otherwise the name of the element that wins them, so that the element loses them |

The fields of a family in `masks.txt`: `scope`, the block id, the `properties`, the payload `fields`
and the `transition` blocks of its mask, the last three comma separated or `-`. The scope is `site`
for the masks a read of the site's block pack data gives, and the id of a receipt for the masks of
its request. A plan case has the scope `site` alone. Every transition is listed by both blocks, and
a block with no line has the empty mask.

The fields of a receipt in `receipts.txt`: its id, `request` or `index-only`, for a receipt with a
request the positions of its cells, `x,y,z` separated by semicolons, otherwise `-`, and its state,
`done` or `failed`. The fields of a record in `records.txt`: the element, the position of its cell,
the id of its `since` receipt, the content its receipt left there and the content the snapshot
holds there.

The lines of `expected.txt` for a plan case, in this order:

| Line | Holds |
|---|---|
| `blocking` | `true` or `false`: whether an element has a finding, or the snapshot is of another dimension |
| `written` | The count of cells the plan writes: the cells that are not in place, once each, of the elements that are not held out |
| `releases` | The elements the index holds and the design lacks, comma separated, or `-` |
| `rules` | The elements a rule is called for, which are those that set a cell, are not held out and register one, comma separated, or `-` |
| `contributors` | The elements a report contributor is called for, which are those that are not held out, own a written cell and register one, comma separated, or `-` |
| `apply` | `AE5002 blocking` when the plan blocks, otherwise `transaction` when a cell is written, `index-only` when none is but an element is released, otherwise `AE5002 empty` |

A drift case has the lines `verdict` (`agrees` or `drifted`), `read` (the count of records) and
`drifted` (the count of records whose content is not in place under the masks that apply to it).

The `builtElementsFixtures` task checks each case with a validator of its own, independent of every
implementation, and checks the expected finding against the catalog entry of
`AE5007`. A conformance run maps a plan case to the inputs of the engine's cell planner: a stored
snapshot, the masks of the block pack families and the elements. It compares the findings, the
written cells, the rules and the contributors the cell planner gives with `expected.txt` and
`findings.txt`. Three things in it are not the engine's:

- The releases do not come from the planner. The run works them out from the case, as the names
  `index.txt` holds that the case's elements lack, and compares them with `releases`.
- The case `other-dimension` reaches neither the planner nor the cell planner. The run makes up the
  finding the planner stops with for a snapshot of another dimension, and plans nothing.
- An element the case plans several contents for is split as it is mapped: it is one extension
  element with a set cell for each cell, or one `cells` element for each content when a content has
  a payload, and the case's element has the finding when each of them has it.

The run publishes the plan and hands it to the real applier, and compares what comes of it with the
`apply` line: the applier's refusal of a plan that blocks or has nothing to do, as its code and
cause, and for a plan the applier accepts, `transaction` when the published plan has a unit and
`index-only` when it has none and releases a name. It builds no site on disk with a lock or jars of
components, so it does not run the applier past accepting the plan. It maps a drift case to the
receipts and live records that the judgment of drift reads, holds the receipts in memory and walks
their cells from the case, and runs the engine's choice of masks and its comparison against
`expected.txt`, which is what `ae index diff` answers. The masks reach the planner and the judgment
through the engine's own readers in `BuiltSiteTest`, which the cases cannot show.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `neighbor-built` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-5`, `R-BUILT-10` | One element is edited and its built neighbor warns with the cause `nothing_written` and writes nothing, and the plan does not block |
| `neighbor-extension` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-7`, `R-BUILT-8`, `R-BUILT-10` | An extension element with some cells in place is edited, and its built neighbor warns: the rule of both is called and the contributor of the edited element alone, so the plan does not abort |
| `everything-built` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-5`, `R-BUILT-9` | Every element is built, so the plan has no unit, the warnings come in order of path, line and column, and apply refuses it as `AE5002` `empty` |
| `no-cells` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-7`, `R-BUILT-8`, `R-BUILT-10` | An extension element that sets no cell is valid and warns with the cause `sets_no_cells`, and no rule or contributor is called for it |
| `cells-without-base` | `R-BUILT-3` | A `cells` element whose `owns` block drops `core:base` sets no cell and gets no warning |
| `held-out` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-5`, `R-BUILT-9`, `R-BUILT-10` | Elements with `AE3003`, `AE3004` or `AE5001` get no warning and have no cell written, a built element warns beside them, and the plan blocks for the other findings and apply refuses it as `AE5002` `blocking` |
| `other-dimension` | `R-BUILT-3` | A snapshot of another dimension gives a blocking plan, and a built element gets no warning |
| `adopting` | `R-BUILT-3` | An element that adopts its cells gets no warning when they are in place |
| `renamed` | `R-BUILT-3`, `R-BUILT-4`, `R-BUILT-5`, `R-BUILT-6` | A renamed built element warns, the plan releases the old name, and apply makes an index-only receipt |
| `lost-cells` | `R-BUILT-3`, `R-BUILT-7`, `R-BUILT-8` | An element loses every cell it sets to another, and the cells are not in place: it gets no warning, its rule is called and its contributor is not |
| `masked` | `R-BUILT-1`, `R-BUILT-3`, `R-BUILT-9` | Cells that differ only in a masked property, a masked payload tag or a connection property are in place, so the elements warn and the plan is empty |
| `transition` | `R-BUILT-1`, `R-BUILT-3`, `R-BUILT-9` | Dirt and grass with snowy, and a chest and a trapped chest with an Items tag only the trapped chest's mask names, are in place in either direction, since the equality takes both blocks' masks together |
| `unmasked` | `R-BUILT-1`, `R-BUILT-3` | Cells that differ in a wall's post, in a tag no mask names, in a payload that is absent, in a block with no family or in a block no transition joins are written, and their elements do not warn |
| `drift-receipt-masks` | `R-BUILT-2` | A record is judged under the masks of the request of the receipt that wrote its cell and not under the site's block pack data |
| `drift-index-only` | `R-BUILT-2` | A record whose `since` receipt is index-only is judged under the masks of the highest-numbered earlier request that wrote its cell |
| `drift-adopted` | `R-BUILT-2` | A record no request wrote is compared exactly, and a difference is drift |
| `drift-request-earlier` | `R-BUILT-2` | A record whose `since` receipt has a request with no cell at the record's position is judged under the masks of the earlier request that wrote the cell |
| `drift-request-none` | `R-BUILT-2` | A record whose `since` receipt has a request with no cell at the record's position, and that no earlier request wrote, is compared exactly, and a difference is drift |
| `drift-failed-receipt` | `R-BUILT-2` | A failed receipt whose request has a cell at the record's position is passed over, so the record is judged under the masks of the earlier receipt that is done |
