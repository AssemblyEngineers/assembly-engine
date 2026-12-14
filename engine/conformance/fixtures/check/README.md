# Check fixtures

These conformance fixtures cover `ae check`, which
answers whether the build of one apply receipt of the site in the working directory landed. They
show the event stream, the finding lines and the exit status of each run. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

`snapshots/` holds the stored snapshots every case starts with, and every other directory is a
case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `base.txt` | The site of the plan directory fixtures to start from, as `plan-directory/<case>`; absent for the `one-box` site |
| `receipts.base` | The receipt fixture case whose `receipts/` the site starts with; absent for a usage error |
| `site/` | Files laid over the starting site, each replacing the file at its path, the files of an ownership index in `index/` among them; absent when the case changes none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json` that prints findings, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test runs every case in a copy of a site with these starting files, in this order,
each later one replacing a file at the same path:

- the site of the plan directory fixtures the case's `base.txt` names, or else the `one-box`
  site, with its `.ae/`: for `one-box`, the designs, the applied plan `p-fa33de085ac59a25`, the
  stored snapshot `bda5` that plan was made from and the stored registry dump `0fd2`, which the
  check does not read;
- the files of `snapshots/`, in `.ae/snapshots/`;
- the `receipts/` of the case's `receipts.base`;
- the files of the case's `site/`.

The receipt fixture case `applied` holds the done receipt `r-000000000001` of the plan
`p-fa33de085ac59a25`, whose transaction finished at tick 1728003. That plan writes stone to each of
the 256 cells of the floor, from `[0, 0, 0]` to `[15, 0, 15]`. The case `applied-adopted` holds
the done receipt `r-000000000001` of the plan `p-0d8de32b011a9134` of the `adopt-partly-in-place`
site, which writes stone at `[0, 0, 0]`, `[1, 0, 0]` and `[3, 0, 0]`, holds the footing's two
cells in place, `[0, -1, 0]` and `[1, -1, 0]`, as `confirm` cells, and whose transaction finished
at tick 1728003. After the run, every file the site started with must be unchanged and no file may
be added (`R-CHECK-35`).

The receipt fixture case `doorway-twice-claimed` holds the done receipt `r-000000000001` of the
plan `p-992437b4bcb6525f` of the `door-and-floor-removed` site, which writes air at the floor cell
`[3, -1, 1]` and at the door cells `[3, 0, 1]` and `[3, 1, 1]`, and the done receipt
`r-000000000002`, whose scoped claim of `paint` retains the first receipt's records at the two door
cells in the index fixture `index/merged-claim`. Both transactions finished at tick 1728003. The
cases that read an index lay the files of that fixture's `index/` in `site/index/`, because the
index is not part of the starting site.

The receipt fixture cases `applied-staged` and `staged-failed` hold the receipts of the plan
`p-1642bd70e9e7f1b2` of the `staged-door-and-floor` site, whose first stage is the door, `[3, 0, 1]`
and `[3, 1, 1]`, and second stage the floor cell `[3, -1, 1]`, each of which writes air. In
`applied-staged` both stages are `done`, as `r-000000000001` and `r-000000000002`, at tick 1728003.
In `staged-failed` the second stage's transaction failed, so only `r-000000000001` is `done`. The
case `staged-without-stage` holds the first receipt without its `stage`, which a receipt reader
accepts.

## Stored snapshots

Each snapshot but `fd3b`, `85cd` and `43df` is of the four chunks from `[0, 0]` to `[3, 0]`, with `min_y` -64 and
`height` 384, and chunk `[1, 0]` `unsafe`, `[2, 0]` `ungenerated` and `[3, 0]` `unreadable`. In
chunk `[0, 0]` the layer at y -64 is bedrock and every cell above the layers named is air.

| Snapshot | What it shows |
|---|---|
| `bda5`, in the plan directory fixtures | The world the plan was made from, at tick 1728000: stone from y -63 to -1, and a chest at `[0, 0, 0]` with the rest of y 0 air |
| `3490` | The world after the apply, at tick 1728100: stone from y -63 to 0, so the floor holds stone |
| `276d` | The world of `3490` with air at `[5, 0, 5]` |
| `b0ba` | The world of `3490`, read at tick 1728002, before the apply finished |
| `3f58` | The world of `3490`, read at tick 1728003, the tick the apply finished in |
| `8a19` | The world of `3490` with the floor's stone in the state `{"waterlogged": "false"}` |
| `e70a` | The world of `3490` in `minecraft:the_nether` |
| `f6e1` | The world of `3490` with chunk `[0, 0]` `unsafe` |
| `168c` | The world after the apply of the `fence-line` plan, at tick 1728100: the plan's eight `write` cells hold their `to`, but the post at `[5, 0, 2]` has `north` true, as a shape update by the game leaves it. The chest at `[0, 0, 0]` and the stone below y -1 are as in `bda5` |
| `1cc8` | The world after the apply of the `vanilla-lines` plan, at tick 1728100: the plan's 17 `write` cells hold their `to`, but the middle wall of the wall line at `[3, 0, 8]` has `up` false and the fence gate between two walls at `[5, 0, 8]` has `in_wall` true, as the game leaves them, and the post at `[8, 0, 2]` has `east` true, as the plan predicts from the stone beside it. The chest at `[0, 0, 0]` and the stone below y -1 are as in `bda5` |
| `ba6d` | The world of `168c` with the fence at `[2, 0, 1]` also changed in a property no mask names: `north` and `waterlogged` true, where the plan writes both false |
| `6bdb` | The world after the apply of the `chest-payload` plan, at tick 1728100: both chests hold what the plan writes, except that the chest at `[1, 0, 0]` holds the payload `AAAA`, which is valid base64 but no NBT compound. The chest at `[0, 0, 0]` and the stone below y -1 are as in `bda5` |
| `d4ed` | The world of `6bdb` with the chest at `[1, 0, 0]` holding a valid payload whose `Items` list has one item, where the plan writes the empty list |
| `e81b` | The world of `3490` with the layer at y -1 air, as if dug out after the plan was made: stone from y -63 to -2, air at y -1, and the floor's stone at y 0 |
| `e3ec` | The world of `e81b`, read at tick 1728002, before the apply finished |
| `fd3b` | The world of the `door-and-floor-removed` site after both receipts of `doorway-twice-claimed`, at tick 1728100, of chunk `[0, 0]` alone: air at the floor cell `[3, -1, 1]`, where receipt 1 wrote air, and stone at both door cells `[3, 0, 1]` and `[3, 1, 1]`, where receipt 1 wrote air and receipt 2 also wrote air, so the stone is neither receipt's content, and stone at `[4, 0, 1]` so the door cells stand on the floor beside them. The rest is stone from y -63 to -1 and air above |
| `85cd` | The world of the `staged-door-and-floor` site after its first stage alone, at tick 1728100, of chunk `[0, 0]` alone: stone from y -63 to -1, so the floor cell `[3, -1, 1]` still holds stone, and air above, so both door cells hold the air the first stage wrote |
| `43df` | The world of the `staged-door-and-floor` site after both its stages, at tick 1728100, of chunk `[0, 0]` alone, with a block left standing on a cell the second stage clears: bedrock at y -64, a pillar of stone at `x` 3, `z` 1 from y -63 to -2 that stands on it, air at the door cells and at the floor cell `[3, -1, 1]`, and a block of stone at `[4, -1, 1]`, placed after the plan was made to rest on the floor cell, which touches no other block. Everything else is air |

## Shapes

The shapes of `fmt` hold, with these check events:

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`check`), `receipt_id`, `snapshot` |
| `finished`, landed | `not_checked` (`[]`), `plan_id` (the receipt's), `receipt_id`, `verdict` (`landed`) |
| `finished`, landed with a claimed written cell | the members of landed, and `cells_claimed` and `cells_judged` |
| `finished`, differs by a cell | `cells_differing`, `plan_id` (the receipt's), `receipt_id`, `verdict` (`differs`) |
| `finished`, differs by a physical finding | `physical_findings`, `plan_id` (the receipt's), `receipt_id`, `verdict` (`differs`) |
| `finished`, not checked | `findings`, `receipt_id`, `verdict` (`not_checked`) |

Without `--json`, a check prints one line for landed or differs, and the finding lines and then
`not checked: <receipt-id>` for not checked. The line of a landed verdict with a claimed written
cell ends with `, cells claimed: <c>, cells judged: <j>`.

## The check

The `checkFixtures` task checks every case with a validator of its own, independent of every
implementation. It reads the command line. For a command line it accepts,
it builds the starting site above and decides the verdict, planning nothing. A store
is one the reader refuses exactly when its receipt fixture case breaks a requirement `R-RCPT-45`
lists. It finds the stored snapshot by prefix and checks that it is named by its content hash. It
holds the applied plan to the reader's checks of its manifest and the fingerprints of its files,
and reads the `write` cells of its cell files. For a receipt with `stage` it keeps the cells of the
units of that stage, which `stages.json` counts from the first unit of `order.json`, and it
answers `wrong_plan` when the receipt and the plan disagree about stages (`R-CHECK-100`,
`R-CHECK-101`). It reads the `masks` of the receipt's `request.json`
and compares each of those cells with the content the snapshot gives it under them, by the
equality of `R-SYNC-56` that it computes itself (`R-CHECK-51`), parsing the payloads as
`R-SYNC-52` gives them, and computes the model hash of the site's design files with the grammar's
parser and canonical form, a file with a syntax finding counting as changed
designs, and adds the raw bytes of each data file the applied plan's `data_files` lists, a listed
file that is missing counting as changed too (`R-CHECK-402`). No plan fixture can have `data_files`,
since a plan directory case is a site of `cells` elements, which name no data file, so no case shows
a listed file that changed. `VerifierTest` in `engine` does: it plans, applies and checks a site
with a `reader` element of the lowering fixtures' component, in one transaction and in stages, and
the check answers `landed` until the listed file changes or goes, while a file the plan does not
list changes nothing. `ModelHashTest` and `DesignsChangedTest` show the hash itself. It reads the site's `index/` with the reference reader of the index fixtures against the
store's receipts, and sets aside each `write` cell where that index holds a live record of the
receipt and a live record of another, scoped role of a later receipt (`R-CHECK-90`, `R-CHECK-91`);
an index the reader refuses sets none aside. It reads the receipt's result for the tick. For a build that would land, it decodes every cell the snapshot gives and finds the components that newly float by `R-PLAN-120` and `R-PLAN-121`, taking the world before the plan from the `from` of each `write` cell (`R-CHECK-400`). From the verdict and the catalog's message
templates it computes the exact standard output, standard error, exit status and finding lines, and
holds the case's files to them. It also checks that the table below lists exactly the case
directories, that each requirement a row cites is recognized, and that every
requirement has a case, and it fails when there are no cases.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `landed-text` | `R-CHECK-24`, `R-CHECK-2`, `R-CHECK-25`, `R-CHECK-6`, `R-CHECK-14`, `R-CHECK-400`, `R-CHECK-34`, `R-CHECK-35`, `R-CHECK-40`, `R-CHECK-23` | The snapshot after the apply: every `write` cell of the applied plan holds its `to` and the designs are those applied, and the floor stands on stone, so no component newly floats and the build landed with `not_checked` empty |
| `landed-json` | `R-CHECK-24`, `R-CHECK-25`, `R-CHECK-17`, `R-CHECK-37`, `R-CHECK-38`, `R-CHECK-23` | The same check as a JSON event stream, with the snapshot named by its whole digest with `sha256:` |
| `landed-claimed-text` | `R-CHECK-90`, `R-CHECK-91`, `R-CHECK-92`, `R-CHECK-93`, `R-CHECK-14`, `R-CHECK-40` | The case `doorway-twice-claimed` with the index `merged-claim` and the snapshot `fd3b`: receipt 2's scoped claim retains receipt 1's records at the two door cells, which hold stone where receipt 1 wrote air and receipt 2 also wrote air, so the claim's own records drifted there and `ae index diff` would report them. Those cells are claimed and not judged, the floor cell holds its air, and the build landed with 2 cells claimed and 1 judged. A check that judged the door cells would answer `differs` |
| `landed-claimed-json` | `R-CHECK-93`, `R-CHECK-17`, `R-CHECK-23` | The same check as a JSON event stream: `cells_claimed` and `cells_judged` are members of the finished event beside those of a landed verdict |
| `differs-claimed-index-refused` | `R-CHECK-90`, `R-CHECK-31`, `R-CHECK-32` | The same site with a file `notes.txt` in the index, which the reader refuses (`R-INDEX-82`): no cell is claimed, so the two door cells are judged and differ, and the refusal is no finding of the check |
| `differs-floating` | `R-CHECK-400`, `R-CHECK-40` | The snapshot `e81b`: every cell of the floor holds stone, but the layer under it is air. The floor is one component that floats and it did not float before the plan, since its cells were air there, so the build differs by one physical finding |
| `differs-floating-json` | `R-CHECK-400`, `R-CHECK-401`, `R-CHECK-17`, `R-CHECK-23` | The same check as a JSON event stream: `physical_findings` is 1 and there is no `cells_differing` |
| `landed-floating-floor` | `R-CHECK-400`, `R-CHECK-14` | The `floating-floor` site and the receipt case `applied-floating-floor`, whose plan sets stone over a floor of dirt that stood over air, with the snapshot `e81b`: each `write` cell holds its `to`, and the stone floor floats as the dirt floor did, since the layer under it is air. The world before holds each `write` cell at its `from`, dirt, so the floor was whole in a component that floated before and no component newly floats: the build landed |
| `differs-before-apply` | `R-CHECK-31`, `R-CHECK-32`, `R-CHECK-40` | The snapshot the plan was made from: all 256 cells differ, and the difference is the verdict although that snapshot was read before the apply finished |
| `differs-one-cell` | `R-CHECK-31`, `R-CHECK-32`, `R-CHECK-39` | Air at `[5, 0, 5]`: that is the one cell of the applied plan that differs |
| `differs-properties` | `R-CHECK-32`, `R-CHECK-40` | The snapshot `8a19`: every cell holds stone, but not the `properties` the plan writes, so all 256 cells differ |
| `differs-designs-changed` | `R-CHECK-31` | A floor one row shorter than the floor applied, and air at `[5, 0, 5]`: the difference outranks the changed designs |
| `landed-index-only-staged` | `R-CHECK-100`, `R-CHECK-33`, `R-CHECK-14` | The `adopt-all-in-place-released-staged` site, whose plan has `stages.json` with no stage, and the receipt case `applied-index-only-staged`, which has no `stage`: that is the plan the receipt applied, not a pair that breaks `R-RCPT-161`, so the plan is not unreadable and the build landed (`R-RCPT-190`) |
| `landed-index-only` | `R-CHECK-33`, `R-CHECK-50`, `R-CHECK-14` | The `adopt-all-in-place-released` site and the receipt case `applied-index-only`, an apply that sent no transaction, with a snapshot of the overworld: there is no `request.json` to take masks from, no `result` to take a finished tick from and no written cell to judge, so the build landed with 0 cells judged (`R-RCPT-195`) |
| `landed-adopted-in-place` | `R-CHECK-29`, `R-CHECK-32`, `R-CHECK-14` | The `adopt-partly-in-place` site and the receipt case `applied-adopted`, with the snapshot after the apply: the plan reader reads the applied plan with its two `confirm` cells, the check compares only its three `write` cells, each holds its `to`, and the designs are those applied, so the build landed |
| `landed-masked-property` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-32`, `R-CHECK-14` | The `fence-line` site and the receipt case `applied-fence-line`, whose request masks `oak_fence` by its four side properties, with the snapshot `168c` in which the game changed only a masked property of one cell: the content is equal to the cell's `to` under the masks, so no cell differs and the build landed |
| `differs-unmasked-property` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-31`, `R-CHECK-32` | The same check with the snapshot `ba6d`, in which one cell also holds a property no mask names, `waterlogged`, changed: that cell differs and the cell with only a masked change does not, so the count is 1 |
| `landed-vanilla-lines` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-32`, `R-CHECK-14` | The `vanilla-lines` site and the receipt case `applied-vanilla-lines`, whose request masks the 138 families of the vanilla block pack, with the snapshot `1cc8` in which the game worked out a wall's `up` and a gate's `in_wall` otherwise than the plan: each cell is equal to its `to` under the masks, so no cell differs and the build landed |
| `landed-block-pack-changed` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-32`, `R-CHECK-14` | The case `landed-masked-property` with an `ae.lock` that locks no component, so the site's block pack data as the check runs declares no family: the check compares under the masks of the receipt's request, so the content is still equal to the cell's `to` and the build landed |
| `landed-masked-payload` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-32`, `R-CHECK-14` | The `chest-payload` site and the receipt case `applied-chest-payload`, whose request masks `minecraft:chest` by the tag `Items` under `fields`, with the snapshot `d4ed`, in which one chest holds an item in its `Items` list: the payloads are equal once that tag is removed, so no cell differs and the build landed |
| `differs-malformed-payload` | `R-CHECK-50`, `R-CHECK-51`, `R-CHECK-31`, `R-CHECK-32` | The same site and receipt with the snapshot `6bdb`, in which one chest holds a payload that is no NBT: a payload that is not in the form of `R-SYNC-52` equals no payload, so that cell differs and the check answers `differs` with a count of 1 and does not fail |
| `not-checked-receipt-store` | `R-CHECK-6`, `R-CHECK-35`, `R-CHECK-40` | A store the reader refuses is `AE6008`, named in words by what is wrong with it, before the snapshot is read |
| `not-checked-unknown-receipt` | `R-CHECK-7`, `R-CHECK-15` | An id with no receipt is `AE6010` `unknown`, placed at a receipt directory that does not exist |
| `not-checked-not-apply` | `R-CHECK-7`, `R-CHECK-15` | A rollback receipt is `AE6010` `not_apply` |
| `not-checked-failed` | `R-CHECK-7` | A failed apply receipt is `AE6010` `not_done` |
| `not-checked-prepared` | `R-CHECK-7` | A prepared apply receipt is `AE6010` `not_done` |
| `not-checked-rolled-back` | `R-CHECK-7` | An apply receipt that was rolled back is `AE6010` `not_done` |
| `not-checked-unknown-snapshot` | `R-CHECK-28`, `R-CHECK-17`, `R-CHECK-21`, `R-CHECK-23` | A prefix no stored snapshot has: `AE8003` `unknown` is the one finding, and the check still finishes |
| `not-checked-ambiguous-snapshot` | `R-CHECK-28` | The prefix `3`, which `3490` and `3f58` both have: `AE8003` `ambiguous` |
| `not-checked-unknown-snapshot-unreadable-plan` | `R-CHECK-28`, `R-CHECK-29` | A prefix no stored snapshot has, with the applied plan's manifest `{}`: the snapshot is found first, so `AE8003` `unknown` is the one finding |
| `not-checked-designs-changed` | `R-CHECK-402`, `R-CHECK-33` | A floor one row shorter than the floor applied, with every cell of the applied plan in place: the model hash differs, so `AE6010` `designs_changed` |
| `not-checked-design-syntax` | `R-CHECK-402` | A floor file with no closing brace has no canonical form, so `AE6010` `designs_changed` |
| `not-checked-new-design-syntax` | `R-CHECK-402` | A new file `lamp.ae` with no closing brace beside the applied designs, which are as they were: it has no canonical form on its own, so `AE6010` `designs_changed` |
| `not-checked-lock-refused` | `R-CHECK-402`, `R-CHECK-33` | An `ae.lock` of a lone brace, which the registry refuses, with every design as applied: the check counts the designs as changed, so `AE6010` `designs_changed` |
| `not-checked-library-missing` | `R-CHECK-402`, `R-CHECK-33` | A valid `ae.lock` that locks a library whose directory `.ae/libraries/<digest>/` the site lacks, with every design as applied: `AE6010` `designs_changed` |
| `not-checked-library-design-changed` | `R-CHECK-402`, `R-CHECK-33` | A locked library whose design file `walls.ae` the applied plan's model hash does not hold, with every other design as applied: a library's design files are among the files the site reads, so `AE6010` `designs_changed` |
| `landed-layout-change` | `R-CHECK-402`, `R-CHECK-14` | The floor file laid out again with the same canonical form is no change: landed |
| `landed-data-file-unnamed` | `R-CHECK-402`, `R-CHECK-14` | A file added under `data/` that the applied plan does not list in `data_files` is no change: landed |
| `not-checked-unreadable-plan` | `R-CHECK-29` | The applied plan's manifest is `{}`, which the plan reader refuses at its schema: `AE5006` `invalid_members`, named by the plan and placed at its directory |
| `not-checked-stage-mismatch` | `R-CHECK-100` | The `staged-door-and-floor` site and the receipt case `staged-without-stage`, whose first receipt has no `stage` though its plan has `stages.json`: the plan has no stage the receipt answers for, so `AE6010` `wrong_plan` |
| `not-checked-stage-unstaged-plan` | `R-CHECK-100` | The `one-box` site and the receipt case `stage-on-unstaged-plan`, whose receipt has `stage` 0 though its plan has no `stages.json`, with the snapshot `3490` after the apply: the plan has no stage the receipt answers for, so `AE6010` `wrong_plan` |
| `not-checked-stage-past-count` | `R-CHECK-100` | The `staged-door-and-floor` site and the receipt case `stage-past-count`, whose second receipt has `stage` 2 though the plan has the stages 0 and 1, with the snapshot `fd3b`: `AE6010` `wrong_plan` |
| `landed-stage-later-floats` | `R-CHECK-400`, `R-CHECK-101`, `R-CHECK-14` | The `staged-door-and-floor` site and the receipt case `applied-staged` with the snapshot `43df`, in which a block at `[4, -1, 1]` rests on the floor cell the second stage clears: receipt 1 restores only the door's cells to their `from`, so the block floats before and after and no component newly floats, and the build landed. A check that restored the second stage's cell too would answer `differs` |
| `differs-stage-floating-json` | `R-CHECK-400`, `R-CHECK-401`, `R-CHECK-101`, `R-CHECK-17` | Receipt 2 of `applied-staged` with the snapshot `43df` as a JSON event stream: the floor cell holds air, and with it restored to stone the block at `[4, -1, 1]` is supported before and floats after, so one component newly floats and `physical_findings` is 1 |
| `landed-stage-interrupted` | `R-CHECK-101`, `R-CHECK-14` | The `staged-door-and-floor` site and the receipt case `staged-failed`, where the floor's stage failed, with the snapshot `85cd` that holds the door's stage and not the floor's: receipt 1 answers for the door's two cells, which hold their planned content, so the build landed. A check of the whole plan would count the floor cell and answer `differs` |
| `landed-stage-later` | `R-CHECK-101`, `R-CHECK-14` | The same site and the receipt case `applied-staged` with the snapshot `fd3b`, which holds stone at the door cells: receipt 2 answers for the floor cell alone, which holds air, so the build landed. A check of the whole plan would count the two door cells and answer `differs` |
| `differs-stage-first` | `R-CHECK-101`, `R-CHECK-31`, `R-CHECK-32` | Receipt 1 of `applied-staged` against the snapshot the plan was made from: the two door cells differ and the floor cell, the second stage's, is not counted, so the count is 2 and not the plan's 3 |
| `differs-stage-later-json` | `R-CHECK-101`, `R-CHECK-39`, `R-CHECK-17` | Receipt 2 of `applied-staged` against the same snapshot as a JSON event stream: `cells_differing` is 1, the floor cell, and not 3 |
| `not-checked-early-snapshot` | `R-CHECK-33` | Every cell holds its `to`, but the snapshot was read at tick 1728002, before the apply finished: `AE6010` `early_snapshot` |
| `not-checked-early-snapshot-floating` | `R-CHECK-33`, `R-CHECK-400` | The snapshot `e3ec`, read at tick 1728002: every cell holds its `to` and the floor floats over the air at y -1, but the snapshot is early, so `AE6010` `early_snapshot` is the only finding and the unsupported-component rule is not run |
| `landed-at-finished-tick` | `R-CHECK-33`, `R-CHECK-14` | The snapshot was read at tick 1728003, the tick the apply finished in, which is not early: landed |
| `not-checked-other-dimension` | `R-CHECK-32`, `R-CHECK-33` | A snapshot of the nether whose cells match the build: `AE6010` `unread_cells`, since it reads no cell of the applied plan, then `AE6010` `other_dimension` |
| `not-checked-unread-cells` | `R-CHECK-32`, `R-CHECK-33` | Chunk `[0, 0]` `unsafe` reads no cell of the floor: `AE6010` `unread_cells` |
| `landed-component-locked` | `R-CHECK-36`, `R-CHECK-35` | An `ae.lock` naming a component whose class initializer throws, with its jar stored: the check loads no component, so it lands as `landed-text` does |
| `check-without-jar` | `R-CHECK-36`, `R-CHECK-35` | An `ae.lock` naming `fixture.rules`, a component with extension rules, with no jar in `.ae/components/`: the check loads no component and runs no rule, so it lands as `landed-text` does |
| `failed-snapshot-unreadable` | `R-CHECK-40`, `R-CHECK-23` | The stored snapshot the prefix names is a directory, so reading it fails: an I/O failure at its path, exit status 4 |
| `usage-missing-receipt` | `R-CHECK-24`, `R-CHECK-27` | No arguments after `check` is `missing_option` |
| `usage-invalid-receipt` | `R-CHECK-2`, `R-CHECK-27` | A receipt id that is not `r-` and 12 digits is `invalid_value` |
| `usage-servers-option` | `R-CHECK-26`, `R-CHECK-27` | `--servers` is `unknown_option` |
| `usage-registry-option` | `R-CHECK-26`, `R-CHECK-27` | `--registry` is `unknown_option` |
| `usage-repeated-option` | `R-CHECK-24`, `R-CHECK-27` | `--snapshot` given twice is `unexpected_argument` |
| `usage-missing-value` | `R-CHECK-24`, `R-CHECK-27` | `--snapshot` with no value after it is `missing_option` |
| `usage-invalid-snapshot` | `R-CHECK-25`, `R-CHECK-27` | A snapshot hash with uppercase digits is `invalid_value`, found once every option is read |
