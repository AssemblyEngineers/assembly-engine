# Receipt fixtures

These conformance fixtures cover receipts. Each case is a site's receipt store of the
receipts of the plan its Plan column names, at a point in their life or broken in one way. Every
file here is exact
bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

Older engines refuse a receipt with `running_water`. The
[running water cases](../running-water/README.md) exercise that field.

## Layout

A case is a directory that stands for a site directory, and holds only its `receipts/`: one
directory per receipt, each with `receipt.json` and `request.json` (an index-only receipt, which
sent no transaction, has `receipt.json` alone), and in `reviewed`, `applied-live` and the stores of a
live rollback a `review.json` that is no file of the receipt. Its Plan column names the plan directory fixture case
whose plan its apply receipts apply, or several cases separated by commas when its apply receipts
apply different plans, each receipt being checked against the plan its `plan_id` names. Its
Follows column names the case whose store it grows from, if any. Its Breaks column gives `none`, or the one requirement the store breaks.

Every receipt was sent to the server that the apply's `servers.json` names `sandbox`, so its
`server` is `sandbox`, except in `applied-live` and the stores of a live rollback, the rows below
that name `applied-adopted-live`, `applied-staged-live`, `applied-turned-stairs-live` or `applied-vanilla-walls-unset-live`, whose receipts were sent to `live`, the first two
receipts of `staged-sandbox-after-live` and of its rolled back case, which were sent to `live` too, and
the rollback receipt of `rolled-back-sandbox-copy`, whose rollback was sent to `sandbox-copy`, a second sandbox
of the rollback fixtures' `servers.json`. The answers the conformance test's sync mod gives are
fixed:

- `GET /v1/info` answers `tick` 1728000 before the apply and 1728100 before the rollback, so the
  apply's `not_after_tick` is 1728600 and the rollback's 1728700, and it gives protocol 0.2.0,
  but 0.3.0 to the apply of `applied-turned-stairs-predicted` and to the rollback of
  `rolled-back-turned-stairs-old-receipt` and of `rolled-back-predicted-widened`;
- in `applied` and `rolled-back` the apply transaction ends `done` at tick 1728003, writing all 256
  cells;
- in `applied-adopted` it ends `done` at tick 1728003, writing all 3 cells, in
  `applied-fence-line` it ends `done` at tick 1728003, writing all 8 cells, and in
  `applied-chest-payload` it ends `done` at tick 1728003, writing both cells;
- in `failed` it ends `failed` with `expectation_failed` at `[0, 0, 0]` at tick 1728001, writing
  none, and in `failed-fence-line` the same at `[8, -1, 8]`;
- in `applied-vanilla-lines` the apply ends `done` at tick 1728003, writing all 17 cells, and in
  `rolled-back-vanilla-lines` its rollback ends `done` at tick 1728103, writing all 17;
- in `applied-vanilla-walls-unset` the apply ends `done` at tick 1728003, writing its one cell, and
  in `rolled-back-vanilla-walls-unset`, `rolled-back-wrong-post`, `rolled-back-masks-widened` and
  `live-rolled-back-vanilla-walls-unset` its rollback ends `done` at tick 1728103, writing it;
- in `applied-turned-stairs` and `applied-turned-stairs-predicted` the apply ends `done` at tick
  1728003, writing all 3 cells, in `live-rolled-back-turned-stairs` its rollback ends `done` at
  tick 1728103, writing the 2 cells it sends, and in `rolled-back-turned-stairs-old-receipt`,
  `rolled-back-turned-stairs-old-server` and `rolled-back-predicted-widened` it ends `done` at tick
  1728103, writing all 3;
- in `applied-two-layers` the apply ends `done` at tick 1728003, writing all 8 cells, and in
  `rolled-back-turned-soil` its rollback ends `done` at tick 1728103, writing all 8;
- in `refused` the mod answers the request 422 `request_expired`, which reserves no key;
- in `prepared` it never answers;
- in `rolled-back` the rollback transaction ends `done` at tick 1728103, and in
  `rolled-back-sandbox-copy` it ends the same way;
- in `rolled-back-fewer-changed` it ends as in `rolled-back`, but the answer counts 255 cells
  changed of the request's 256;
- in `rollback-retried` the first rollback ends `failed` with `expectation_failed` at `[15, 0, 15]`
  at tick 1728101, writing none; `GET /v1/info` answers `tick` 1728200 before the second rollback,
  so its `not_after_tick` is 1728800, and it ends `done` at tick 1728203;
- in `rollback-failed` the rollback ends as the first rollback of `rollback-retried` does;
- in `rollback-failed-support-removed` the rollback ends `failed` with `support_removed` at
  `[7, 1, 1]`, a block above the floor cell `[7, 0, 1]`, at tick 1728101, writing none, and in
  `rollback-failed-neighbor-unavailable` it ends `failed` with `neighbor_unavailable` at the
  chunks `[1, 0]` and `[0, 1]`, writing none;
- in `rollback-prepared` the rollback request is never answered;
- in `rollback-refused` the mod answers the rollback request 422 `request_expired`;
- in `rollback-interrupted` the rollback ends as in `rolled-back`, and the client stops before it
  sets the applied receipt to `rolled_back`, and in `rollback-interrupted-unmerged` it ends the same
  way and the client stops after the unmerge, which gave the rollback receipt its `index`;
- in `applied-twice` the second apply ends as the first does, and in
  `applied-twice-unmerge-interrupted` its rollback ends as the rollback of `rolled-back` does;
- in `adopting-prepared` the first apply ends `done` at tick 1728003, writing both its cells, and
  the second is never answered;
- in `adopting-done-unmerged` the first apply ends as in `adopting-prepared` and the second ends
  `done` at tick 1728003, writing all 3 cells;
- in `doorway-twice` the first apply ends `done` at tick 1728003, writing all 3 cells, and the
  second ends the same way, writing both its cells, and in `doorway-twice-unmerge-interrupted` its
  rollback ends as the rollback of `rolled-back` does, writing both its cells;
- in `doorway-twice-claimed` both applies end as in `doorway-twice`;
- in `doorway-unreconciled` the first apply ends as in `doorway-twice`, the second is never
  answered, and the third and fourth end `done` at tick 1728003, writing both their cells;
- in `planted-on-floor-done` the first apply ends as in `applied` and the second ends `done` at
  tick 1728003, writing both its cells, and in `planted-elsewhere` and `planted-in-nether` the
  first apply ends as in `applied` and the second is never answered;
- in `applied-staged` both stage transactions end `done` at tick 1728003, writing all the cells of
  their request, 2 and then 1, and `GET /v1/info` answers `tick` 1728000 before the first and
  1728100 before the second, so their `not_after_tick` are 1728600 and 1728700; in `staged-failed`
  the second ends `failed` with `expectation_failed` at `[3, -1, 1]` at tick 1728001, writing none;
  in `staged-resumed` the info answers `tick` 1728200 and the third receipt's transaction ends
  `done` at tick 1728003; in `staged-first-rolled-back` the rollback ends `done` at tick 1728003,
  writing both cells; in `staged-last-rolled-back` the rollback of the floor ends `done` at tick
  1728003, writing its cell, after a `GET /v1/info` that answers `tick` 1728000; in
  `staged-rolled-back` the rollback of the door follows it after a `GET /v1/info` that answers
  `tick` 1728100 and ends `done` at tick 1728003, writing both cells; in
  `staged-rollback-second-failed` the rollback of the door ends `failed` with `expectation_failed`
  at `[3, 1, 1]` at tick 1728101, writing none;
- in `staged-sandbox-after-live` the third receipt's transaction, the door's stage sent to the
  sandbox after both stages of `applied-staged-live`, ends `done` at tick 1728003, writing both its
  cells, and the fourth, the floor's, ends `failed` with `expectation_failed` at `[3, -1, 1]` at
  tick 1728001, writing none, with `GET /v1/info` answering `tick` 1728000 and then 1728100; in
  `staged-sandbox-after-live-rolled-back` the rollback of the door ends `done` at tick 1728103,
  writing both cells, after a `GET /v1/info` that answers `tick` 1728100;
- in `failed-not-put-back` the apply ends `failed` with `expectation_failed` at `[0, 0, 4]` at tick
  1728002, after 64 cells, and the mod could not put back `[1, 0, 0]` and `[2, 0, 0]`; in
  `failed-not-put-back-capped` it could not put back 20 cells, and in
  `rollback-failed-not-put-back` the rollback fails as `rollback-failed` does but for its 64 cells
  written and the two it could not put back;
- in `staged-failed-not-put-back` the second stage ends `failed` with `durability_stalled` at tick
  1728001, having written its cell and not put it back, and in
  `staged-rollback-second-not-put-back` the rollback of the door does at tick 1728101, having written
  both its cells and put back `[3, 1, 1]` alone;
- in `staged-floor-prepared` the floor's request is never answered; in
  `staged-first-failed-not-put-back` the door's stage ends `failed` with `durability_stalled` at
  tick 1728001, having written both its cells and not put back `[3, 0, 1]`; and in
  `staged-failed-not-put-back-first-rolled-back` the rollback of the door ends `done` at tick
  1728003, writing both cells, after a `GET /v1/info` that answers `tick` 1728100;
- in `planted-on-floor-both-prepared` and `planted-on-floor-done-first-prepared` the first apply is
  never answered; in the three `planted-on-floor` stores whose names end in `not-put-back` it ends
  as in `failed-not-put-back`, and in `planted-on-floor-both-not-put-back` the second apply ends
  `failed` with `durability_stalled` at tick 1728001, having written both its cells and not put back
  `[7, 1, 1]`.

A done apply receipt and a done rollback receipt hold the `index.after` of the merge or unmerge
in every case but `applied-not-merged`, the second apply
receipt of `adopting-done-unmerged`, of `planted-on-floor-done` and of the two stores that start
from it, the rollback receipt of
`applied-twice-unmerge-interrupted` and `doorway-twice-unmerge-interrupted`, and the third and
fourth apply receipts of `doorway-unreconciled`.
The index each names is a case under `engine/conformance/fixtures/index/`, except in
`adopting-prepared` and `adopting-done-unmerged`, whose first apply merged the plan of
`door-removed` into an empty index that no index case holds: its `index.after` is the fingerprint
of the manifest that merge writes, which names the element `doorway` and the role `core:base` and
fingerprints the one chunk file of the two records of its cells.

A conformance test of apply runs on `prepared`, `applied`, `applied-adopted`, `failed`,
`failed-fence-line` and `refused`: it copies the
plan case's site, gives the client that mod, runs the apply and expects the case's `receipts/`, the
same directory names and the same bytes. A conformance test of rollback does the same for
`rolled-back` and `rolled-back-sandbox-copy`, from the case it follows with the plan's directory removed. A conformance test of a
reader expects it to refuse each case that breaks a requirement `R-RCPT-45` lists and accept every
other case: those that break `none`, and `rollback-interrupted` and `rollback-interrupted-unmerged`,
whose `R-RCPT-40` is not on that list.

Run the receipt reader and the command tests that exercise the store from `engine/`.

```sh
./gradlew :engine:conformance --tests '*ReceiptStoreConformanceTest'
./gradlew :cli:conformance --tests '*ApplyConformanceTest' --tests '*RollbackConformanceTest'
```

Use the case files to verify a saved store.

- the case holds only receipt directories with their two files and perhaps a `review.json`
  (`R-RCPT-1`, `R-RCPT-2`, `R-RCPT-5`), numbered from `r-000000000001` up
  (`R-RCPT-3`);
- each file is canonical JSON and matches its schema (`R-RCPT-6`, `R-RCPT-7`, `R-RCPT-10`,
  `R-RCPT-11`), the receipt names its directory and fingerprints its request (`R-RCPT-8`,
  `R-RCPT-9`), and the key, transaction id, cell count and request fingerprint agree (`R-RCPT-12`,
  `R-RCPT-23` to `R-RCPT-25`, `R-RCPT-47`);
- an apply receipt's request is computed from the plan: its id, dimension, units, `expect` and
  `write` (`R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19` to `R-RCPT-21`), and so is its `confirm_chunks`
  (`R-RCPT-81`, `R-RCPT-82`). The exact observed `expect` may replace the planned one only for
  [turned soil or leaf distance](../apply/README.md#changes-since-the-snapshot). The masks come
  from a read of the block pack data of the plan case's
  site (`R-RCPT-83`), in the form of the server the request goes to: for one of protocol 0.2.0
  without the corner property of a block that a cell of the request writes over the same block
  (`R-NEAR-17`), and for one of 0.3.0 with each corner and post property under `predicted`
  (`R-NEAR-18`). The receipt fixtures here derive
  `supports` from the plan's `registry.json` (`R-RCPT-100`, `R-RCPT-101`). Apply also records
  the cell below each written block whose block pack declares the `falls` role, when that cell
  lies outside the request.
- an apply receipt that has a request has a `rollback_order` that holds every position of the
  request's units once (`R-RESTORE-4`), and when no cell of that request has a liquid in its
  `expect` or its `write` (`R-WATER-1`, `R-WATER-2`) the order is plain reverse, from the last unit
  down to the first (`R-RESTORE-7`). The requests in these stores use plain reverse order.
  The [rollback liquid cases](../rollback-liquids/README.md) exercise the holds that can
  change that order;
- the units of a rollback receipt's request are the named receipt's units, each with its cells
  reversed, without the units that `left` holds, in the order of the named receipt's
  `rollback_order` or in plain reverse order when it has none (`R-RCPT-200`, `R-RESTORE-15`);
- a rollback receipt's masks are those of the named receipt's request, for the same blocks with
  the same fields and transitions, each with the properties a rollback adds, in the form of the
  server the rollback goes to (`R-RCPT-33`, `R-ROLLBACK-160`, `R-NEAR-19`). A reader has no block
  pack data, so it holds them to these counts (`R-RCPT-175`). A mask that lists nothing under
  `predicted` has the named mask's `properties`, followed by what the named mask lists under
  `predicted` when the named request does not write that block over itself, and then at most one
  added property, or two for a block that the named request writes over the same block and the
  rollback's request does not. A mask that lists something under `predicted` has there what the
  named mask lists under `predicted`, followed by at most two more, and has as `properties` the
  named mask's without those, in the same order, with nothing added;
- a rollback receipt's request is computed from the receipt it names, which is an earlier apply
  receipt that is done (`R-RCPT-28` to `R-RCPT-36`), and the state of every receipt agrees with
  the rollback receipts that name it (`R-RCPT-38` to `R-RCPT-40`);
- the rollback exchanges the two contents of each cell exactly, except that the apply's
  `running_water` ordinals allow an expectation of running water for a marked air write,
  and that a cell where the apply wrote grass, mycelium or dirt may expect any of the
  three ([turned soil](../turned-soil/README.md#reading-a-rollback-receipt)). A vanilla leaf
  may differ only in `distance`. None of these exceptions goes with `running_water_of`.
  The rollback's own ordinals serve only for later
  comparisons of restored air;
- a case's store keeps every receipt of the case it follows, with the same request and members,
  and with a valid state transition (`R-RCPT-41` to `R-RCPT-44`);
- the store breaks exactly the requirement its row gives, and no other.

The [apply fixtures](../apply/README.md) show reconciliation (`R-RCPT-67` to
`R-RCPT-80`) starting from receipts without `index`. See `refused-empty-plan`
for a refusal before a receipt is written (`R-RCPT-46`), and `failed-fence-line`
and `refused-block-pack-read` for pack reads (`R-RCPT-84`, `R-RCPT-85`).
`refused-key-used` records the 409 response (`R-RCPT-26`).
`refused-another-request` and `refused-without-request` record 202 responses
that leave the new receipt prepared (`R-RCPT-22`). Compare those responses with
the saved `result-of-another-request` and `result-without-request` cases below.

## Cases

| Case | Breaks | Plan | Follows | Requirements | What it shows |
|---|---|---|---|---|---|
| `prepared` | none | `one-box` | | `R-RCPT-1`, `R-RCPT-2`, `R-RCPT-3`, `R-RCPT-4`, `R-RCPT-5`, `R-RCPT-6`, `R-RCPT-7`, `R-RCPT-8`, `R-RCPT-9`, `R-RCPT-10`, `R-RCPT-11`, `R-RCPT-12`, `R-RCPT-14`, `R-RCPT-15`, `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-45`, `R-RCPT-65`, `R-RCPT-66`, `R-RCPT-82`, `R-RCPT-83`, `R-RCPT-101` | The first receipt of the one-box apply, written before the request is sent: 256 single-cell units, the chest at `[0, 0, 0]` as the first cell's `expect`, no `confirm_chunks`, since the plan has no `confirm` cell, and `masks` empty, since the site has no `ae.lock` |
| `applied` | none | `one-box` | `prepared` | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-41`, `R-RCPT-42`, `R-RCPT-43`, `R-RCPT-44`, `R-RCPT-45`, `R-RCPT-47`, `R-RCPT-181` | The mod answers `done` for the receipt's request, and the receipt gains that answer as `result`; its plan releases nothing, so it has no `release_chunks` |
| `applied-adopted` | none | `adopt-partly-in-place` | | `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-81` | The apply of a plan whose element `footing` adopts two cells in place: the request's units are the plan's three units of `write` cells, the chest at `[0, 0, 0]` as the first cell's `expect`, and hold no `confirm` cell, the receipt's `confirm_chunks` is the one chunk `[0, 0]` of the two `confirm` cells, and the mod answers `done` for 3 cells |
| `failed` | none | `one-box` | `prepared` | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-44` | The chest is gone when the mod checks, so the transaction fails with `expectation_failed` and the receipt keeps the failure |
| `failed-fence-line` | none | `fence-line` | | `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-83` | The apply of a fence line whose block pack declares one family, `minecraft:oak_fence`: `masks` holds that family's mask, its four side properties, and the stone at `[8, -1, 8]` is gone when the mod checks, so the transaction fails with `expectation_failed` |
| `failed-not-put-back` | none | `one-box` | `prepared` | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-44` | The transaction fails after it wrote 64 cells, and the `result` lists two of them in `skipped`, which the mod could not put back |
| `failed-not-put-back-capped` | none | `one-box` | `prepared` | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-44` | The same failure with 20 cells in `skipped`, more than a finding lists |
| `applied-fence-line` | none | `fence-line` | | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-83` | The request of `failed-fence-line`, with its `masks` of the one family `minecraft:oak_fence`, and the mod's `done` answer for all 8 cells, which the check fixtures compare their snapshots under; the receipt has no `index`, as an apply made before the site had an ownership index left it |
| `applied-chest-payload` | none | `chest-payload` | | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-83` | The apply of the two chests of `chest-payload`, with its `masks` of the one family `minecraft:chest`, whose mask names the tag `Items` under `fields`, and the mod's `done` answer for both cells, which the check fixtures compare their snapshots under; the receipt has no `index` |
| `applied-two-layers` | none | `two-layers` | | `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-83` | The apply of the two layers of grass of `two-layers` from air, the lower layer under the upper one, with the mod's `done` answer for all 8 cells; the receipt has no `index` |
| `applied-vanilla-lines` | none | `vanilla-lines` | | `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-83` | The apply of the three lines of `vanilla-lines`, whose site locks the vanilla block pack: `masks` holds the 138 families that pack declares, whether or not the plan names their blocks, each with its sides, for a wall its `up`, for a gate its `in_wall`, for a leaf its `distance` and for a falling block or a log no property, and the mod's `done` answer is for all 17 cells. The receipt holds the `index` of the merge of the index case `merged-vanilla-lines` |
| `applied-vanilla-walls-unset` | none | `vanilla-walls-unset` | | `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-83` | The apply of the one wall of `vanilla-walls-unset`, whose site locks the vanilla block pack as it is now, which gives a wall the post `up` and leaves it out of the wall's mask: `masks` holds the 211 families that pack declares, a wall's with its four sides alone, and the mod's `done` answer is for the one cell. The receipt holds the `index` of the merge of the index case `merged-vanilla-walls-unset` |
| `refused` | none | `one-box` | `prepared` | `R-RCPT-26`, `R-RCPT-27`, `R-RCPT-44` | The mod refuses the request with a refusal that reserves no key, so the receipt is `failed` with no `result`, the store a transaction treated as failed by `R-SYNC-33` also leaves |
| `applied-turned-stairs` | none | `turned-stairs` | | `R-RCPT-16`, `R-RCPT-17`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-83` | The apply of `turned-stairs`, whose site locks a block pack with a `corner` for the oak stair. Its second cell writes an oak stair over an oak stair, so `masks` holds the four families of that pack with no property for the stair, though the pack masks its `shape` (`R-NEAR-17`). The mod's `done` answer is for all 3 cells. The receipt holds the `index` of the merge of the index case `merged-turned-stairs` |
| `applied-turned-stairs-predicted` | none | `turned-stairs` | | `R-RCPT-45`, `R-RCPT-83` | The apply of `applied-turned-stairs` sent to a mod of protocol 0.3.0: `masks` lists the stair's `shape` and the wall's post `up` under `predicted`, though a cell writes its stair over a stair (`R-NEAR-18`) |
| `rolled-back-turned-stairs-old-receipt` | none | `turned-stairs` | `applied-turned-stairs` | `R-RCPT-33`, `R-RCPT-45`, `R-RCPT-175`, `R-RCPT-200` | The receipt of an apply to a mod of 0.2.0 rolled back on one of 0.3.0: the rollback's `masks` lists `shape` and `up` under `predicted`, which the apply's lists nowhere (`R-NEAR-19`) |
| `rolled-back-turned-stairs-old-server` | none | `turned-stairs` | `applied-turned-stairs-predicted` | `R-RCPT-33`, `R-RCPT-45`, `R-RCPT-175`, `R-RCPT-200` | The receipt of an apply to a mod of 0.3.0 rolled back on one of 0.2.0: the wall's `up` goes back under `properties`, and the stair's `shape` is listed nowhere, since the apply writes that block over itself (`R-NEAR-19`) |
| `rolled-back-predicted-widened` | `R-RCPT-175` | `turned-stairs` | `applied-turned-stairs` | `R-RCPT-45`, `R-RCPT-175` | The rolled-back store of `rolled-back-turned-stairs-old-receipt` with the rollback's mask for the stair also adding `waterlogged` under `properties`, which a reader refuses whatever the pack declares, since a mask that lists something under `predicted` adds nothing there |
| `rolled-back` | none | `one-box` | `applied` | `R-RCPT-28`, `R-RCPT-29`, `R-RCPT-30`, `R-RCPT-31`, `R-RCPT-32`, `R-RCPT-33`, `R-RCPT-200`, `R-RCPT-35`, `R-RCPT-36`, `R-RCPT-37`, `R-RCPT-38`, `R-RCPT-39`, `R-RCPT-40`, `R-RCPT-41`, `R-RCPT-42`, `R-RCPT-43`, `R-RCPT-44` | A rollback of the applied receipt, built from it alone: the units reversed, writing the chest back last and expecting stone, and the applied receipt set to `rolled_back` |
| `rolled-back-turned-soil` | none | `two-layers` | `applied-two-layers` | `R-RCPT-31`, `R-RCPT-32`, `R-RCPT-33`, `R-RCPT-200`, `R-RCPT-35`, `R-RCPT-36`, `R-RCPT-37`, `R-RCPT-38` | A rollback after the game turned soil: it expects `minecraft:dirt` in the four covered cells, where the apply wrote grass, and `snowy` `true` in one open cell, and the apply's write everywhere else ([turned soil](../turned-soil/README.md)). The applied receipt is set to `rolled_back` |
| `rolled-back-vanilla-lines` | none | `vanilla-lines` | `applied-vanilla-lines` | `R-RCPT-31`, `R-RCPT-32`, `R-RCPT-33`, `R-RCPT-200`, `R-RCPT-35`, `R-RCPT-36`, `R-RCPT-37`, `R-RCPT-38` | A rollback of the applied receipt, built from it alone: the 17 cells in reverse order, each expecting the content the apply wrote and writing back air, and `masks` the 138 families of the applied receipt's request, so the game's own values of the sides, walls' `up` and gates' `in_wall` are no difference. The applied receipt is set to `rolled_back` |
| `rolled-back-vanilla-walls-unset` | none | `vanilla-walls-unset` | `applied-vanilla-walls-unset` | `R-RCPT-31`, `R-RCPT-32`, `R-RCPT-33`, `R-RCPT-200`, `R-RCPT-35`, `R-RCPT-36`, `R-RCPT-37`, `R-RCPT-38`, `R-RCPT-175` | A rollback of the applied receipt, built from it and one read of its site's block pack data: the one cell expecting the wall the apply wrote and writing back stone, and `masks` the 211 families of the applied receipt's request with `up` added after the four sides in the mask of each of the 22 wall families, which declare it as their post, so the game's settling of a wall's `up` as the rollback clears the walls beside it is no difference (`R-ROLLBACK-160`). The applied receipt is set to `rolled_back` |
| `rolled-back-wrong-post` | `R-RCPT-33` | `vanilla-walls-unset` | `applied-vanilla-walls-unset` | `R-RCPT-33`, `R-RCPT-45`, `R-RCPT-175` | The rolled-back store of `rolled-back-vanilla-walls-unset` with the rollback's mask for `minecraft:andesite_wall` adding `waterlogged` in place of `up`, the post its family declares. The mask adds exactly one property after its own, so a reader, which has no block pack data, accepts the store, and only a writer that reads the data can tell it breaks `R-RCPT-33` |
| `rolled-back-masks-widened` | `R-RCPT-175` | `vanilla-walls-unset` | `applied-vanilla-walls-unset` | `R-RCPT-45`, `R-RCPT-175` | The rolled-back store of `rolled-back-vanilla-walls-unset` with the rollback's mask for `minecraft:andesite_wall` adding two properties, `up` and `waterlogged`, which a reader refuses whatever the pack declares: the apply writes its wall over stone, so it wrote no block over itself and a second property is no corner |
| `rolled-back-sandbox-copy` | none | `one-box` | `applied` | `R-RCPT-65` | The rollback of `rolled-back` sent to `sandbox-copy` instead: its rollback receipt names `sandbox-copy`, the server it sent the request to, while the applied receipt keeps `sandbox` |
| `rolled-back-fewer-changed` | none | `one-box` | `applied` | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45` | The rolled-back store with the rollback's `done` answer counting `written` 255, below its `cells`: `result.cells` is the count of the request's cells whatever the mod changed, and a reader accepts it |
| `reviewed` | none | `one-box` | | `R-RCPT-5`, `R-RCPT-45` | The applied store with a `review.json` that is not JSON beside the receipt's files: the receipt reader neither reads nor refuses the inspection record |
| `applied-live` | none | `one-box` | | `R-RCPT-5`, `R-RCPT-45` | The store a live apply leaves: the applied store with, as `review.json`, the inspection record of the `noted-text` case of the inspection record fixtures, which the apply fixture `applied-live` copies into the receipt |
| `unknown-member` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The applied receipt with a `note` member the schema does not define, which a reader refuses |
| `prepared-with-result` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | A prepared receipt that holds the mod's `done` answer, though the schema gives a prepared receipt no `result` |
| `result-not-a-state` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The applied receipt with a `result` that has no `finished_tick`, so it is not the protocol's `TransactionState` for `done` |
| `rollback-of-nothing` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | A prepared rollback receipt without `rolls_back`, beside the applied receipt it would undo |
| `rollback-rolled-back` | `R-RCPT-38` | `one-box` | | `R-RCPT-38`, `R-RCPT-45` | The rolled-back store with the two states swapped: the apply receipt `done` and the rollback receipt `rolled_back`, which no done rollback names |
| `apply-with-rolls-back` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The applied receipt with a `rolls_back` member, which only a rollback receipt has |
| `done-without-result` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The applied receipt without its `result`, though a done receipt holds the mod's answer |
| `rolled-back-without-result` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The rolled-back store with the apply receipt's `result` removed, though a rolled_back receipt holds the answer that ended it as done |
| `done-with-failed-answer` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The applied receipt holding the `failed` answer of the `failed` case, though a done receipt holds a `done` answer |
| `failed-with-done-answer` | `R-RCPT-7` | `one-box` | | `R-RCPT-7`, `R-RCPT-45` | The `failed` case's receipt holding the `done` answer of the applied receipt, though a failed receipt holds a `failed` answer |
| `review-by-another-name` | `R-RCPT-5` | `one-box` | | `R-RCPT-5`, `R-RCPT-45` | The reviewed store with the record named `last-review.json`: only the name `review.json` is left out of the files of a receipt, so this is a file a receipt does not list |
| `result-without-request` | none | `one-box` | | `R-RCPT-47`, `R-RCPT-45` | The applied receipt with a `result` stored before the mod answered `request`, which a reader accepts |
| `result-of-another-request` | `R-RCPT-47` | `one-box` | | `R-RCPT-47`, `R-RCPT-45` | The applied receipt holding a `done` answer whose `request` is the fingerprint of another body, as a state of another site's transaction with the same key has it |
| `rollback-retried` | none | `one-box` | | `R-RCPT-39`, `R-RCPT-45` | The applied receipt `rolled_back` by a second rollback after a first rollback ended `failed`: two rollback receipts name it, and only one is not failed |
| `rollback-failed` | none | `one-box` | `applied` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45` | The first rollback of `rollback-retried` alone: it ended `failed` with `expectation_failed`, so the applied receipt stays `done` and a new rollback may follow |
| `rollback-failed-support-removed` | none | `one-box` | `applied` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45` | The rollback ended `failed` with `support_removed`: a block no receipt placed stands on a floor cell the rollback clears, so the applied receipt stays `done` |
| `rollback-failed-neighbor-unavailable` | none | `one-box` | `applied` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45` | The rollback ended `failed` with `neighbor_unavailable`: chunks beside its cells are not safe to read, so the applied receipt stays `done` |
| `rollback-failed-not-put-back` | none | `one-box` | `applied` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45` | The rollback ended `failed` with two cells in `skipped`, so the applied receipt stays `done` |
| `rollback-prepared` | none | `one-box` | `applied` | `R-RCPT-39`, `R-RCPT-45` | The rollback of `rolled-back` written but not yet answered: the rollback receipt is `prepared` and the applied receipt is still `done` |
| `rollback-refused` | none | `one-box` | `rollback-prepared` | `R-RCPT-26`, `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45` | The prepared rollback refused with a refusal that reserves no key, so the rollback receipt is `failed` with no `result` and the applied receipt stays `done` |
| `rollback-interrupted` | `R-RCPT-40` | `one-box` | `rollback-prepared` | `R-RCPT-40`, `R-RCPT-45` | The rollback of `rolled-back` done, with a stop before the applied receipt was set to `rolled_back`: it is still `done`, which a reader accepts and reconciliation completes |
| `rollback-interrupted-unmerged` | `R-RCPT-40` | `one-box` | `rollback-interrupted` | `R-RCPT-40`, `R-RCPT-43`, `R-RCPT-45` | The same rollback with its unmerge made but the applied receipt still `done`: the rollback receipt has `index`, the fingerprint of the manifest of the index fixture `unmerged`, which a reader accepts and reconciliation leaves as it is, since the rollback receipt is merged (`R-RCPT-80`); the engine never writes this store, and a copy of a site taken while a rollback ran can hold it |
| `applied-not-merged` | none | `one-box` | `prepared` | `R-RCPT-45` | The applied receipt without `index`, as an apply made before the site had an ownership index left it, which a reader accepts |
| `applied-floating-floor` | none | `floating-floor` | | `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-25`, `R-RCPT-45` | The apply of the plan of `floating-floor` done at tick 1728003, with no `index` as in `applied-not-merged`: the request's 256 units each have dirt as the `expect` of their one cell and stone as its `write`, and the mod answers `done` for 256 cells |
| `applied-role-changed` | none | `one-box` | | `R-RCPT-45` | The applied receipt with an `index.after` of another manifest, the index of `role-changed` among the index fixtures, in which `core:base` has the class `surface` |
| `applied-twice` | none | `one-box` | `applied` | `R-RCPT-45` | The one-box plan applied a second time over the first: a second done apply receipt with its own key and transaction id, whose `index.after` names the index holding both applies |
| `applied-twice-unmerge-interrupted` | none | `one-box` | `applied-twice` | `R-RCPT-38`, `R-RCPT-45` | A rollback of the second apply done and that apply set to `rolled_back`, with a stop before the unmerge gave the rollback receipt `index` |
| `applied-twice-rolled-back` | none | `one-box` | `applied-twice-unmerge-interrupted` | `R-RCPT-43`, `R-RCPT-45` | The same rollback with its unmerge made: the rollback receipt gains `index`, and no member it had changes |
| `adopting-prepared` | none | `door-removed`, `adopt-partly-in-place` | | `R-RCPT-16`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-81` | The door of `door-removed` removed and merged, and then the plan of `adopt-partly-in-place` applied over other cells of the same chunk and not yet answered: the second receipt is `prepared` with `confirm_chunks` the chunk `[0, 0]`, which holds the cells of the first apply's request, and no request of the first apply and the second has a cell in common |
| `adopting-done-unmerged` | none | `door-removed`, `adopt-partly-in-place` | `adopting-prepared` | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-44`, `R-RCPT-45` | The same two applies with the mod's `done` answer to the second stored and the stop before its merge: the second receipt is `done` with a `result` and no `index`, as an apply interrupted between the answer and the merge leaves it, and it keeps `confirm_chunks` the chunk `[0, 0]` |
| `doorway-twice` | none | `door-and-floor-removed`, `door-removed` | | `R-RCPT-45` | The floor and the door of `door-and-floor-removed` removed and merged, and then the door of `door-removed` removed again over the same two cells and merged: the second receipt's `index.after` names the index in which the second apply retired the first's records at the door and the first's record at the floor is still live |
| `doorway-twice-claimed` | none | `door-and-floor-removed`, `door-removed` | | `R-RCPT-45` | The receipts of `doorway-twice` with the second receipt's `index.after` naming the index fixture `merged-claim`, in which the second apply's two records at the door are an element's scoped claim that retired none of the first's, so the first apply's records at the floor and the door are still live beside them |
| `doorway-twice-unmerge-interrupted` | none | `door-and-floor-removed`, `door-removed` | `doorway-twice` | `R-RCPT-38`, `R-RCPT-45` | A rollback of the second apply done and that apply set to `rolled_back`, with a stop before the unmerge gave the rollback receipt `index`; the cells of the second apply are a part of the first's, so the first apply is touched by the records the index still holds |
| `doorway-twice-rolled-back` | none | `door-and-floor-removed`, `door-removed` | `doorway-twice-unmerge-interrupted` | `R-RCPT-43`, `R-RCPT-45` | The same rollback with its unmerge made: the rollback receipt gains `index`, the manifest of the index that the unmerge leaves over an index with an acceptance file, and no member it had changes |
| `doorway-unreconciled` | none | `door-and-floor-removed`, `door-removed` | | `R-RCPT-22`, `R-RCPT-45` | The floor and the door removed and merged, and then three more applies of the door that the index does not show: the second `prepared`, the third and fourth `done` with a `result` and no `index`, as applies stopped between the answer and the merge leave them |
| `planted` | none | `tall-grass-stacked` | | `R-RCPT-16`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-45`, `R-RCPT-100` | The tall grass of `tall-grass-stacked` prepared and not yet answered: the lower half at `[7, 1, 1]` stands on `[7, 0, 1]`, which is no cell of the request, so the receipt's `supports` is that one position, while the upper half at `[7, 2, 1]` has no support of its own (the `tall-grass-stacked` registry gives tall grass a support only when its `half` is `lower`) and adds none |
| `planted-on-floor` | none | `one-box`, `tall-grass-stacked` | | `R-RCPT-45`, `R-RCPT-100` | The applied store of `applied`, and then the same tall grass prepared as its second receipt: its `supports` position `[7, 0, 1]` is a cell of the floor the first receipt wrote |
| `planted-on-floor-both-prepared` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor` | `R-RCPT-45`, `R-RCPT-100` | The store of `planted-on-floor` with the floor's apply still `prepared` too, so two applies were never answered |
| `planted-on-floor-first-not-put-back` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-both-prepared` | `R-RCPT-22`, `R-RCPT-45`, `R-RCPT-100` | The floor's apply settled as `failed` with two cells in `skipped`, and the tall grass still `prepared` |
| `planted-on-floor-both-not-put-back` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-first-not-put-back` | `R-RCPT-22`, `R-RCPT-45`, `R-RCPT-100` | The tall grass settled as `failed` too, with one cell in `skipped` |
| `planted-on-floor-done-first-prepared` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-done` | `R-RCPT-45`, `R-RCPT-100` | The store of `planted-on-floor-done` with the floor's apply still `prepared`, before a second receipt that is `done` with no `index` |
| `planted-on-floor-done-first-not-put-back` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-done-first-prepared` | `R-RCPT-22`, `R-RCPT-45`, `R-RCPT-100` | The floor's apply of that store settled as `failed` with two cells in `skipped`, the second receipt left as it was |
| `planted-on-floor-done` | none | `one-box`, `tall-grass-stacked` | | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-100` | The store of `planted-on-floor` with the mod's `done` answer to the second receipt stored and the stop before its merge: the second receipt is `done` with a `result` and no `index`, and keeps `supports` `[7, 0, 1]`, a cell of the floor |
| `planted-on-floor-merged` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-done` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-100` | The store of `planted-on-floor-done` with the second receipt merged, as a reconciliation that settled it leaves it: the second receipt gains `index`, whose `after` is the manifest of the index case `merged-planted-on-floor`, and no member it had changes, so it keeps `supports` `[7, 0, 1]` |
| `planted-far-merged` | none | `one-box`, `tall-grass-stacked` | `planted-on-floor-done` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-100` | The store of `planted-on-floor-done` with the second receipt merged into the index case `merged-planted-far`, a hand-made index that is `merged-planted-on-floor` and four records beyond the first chunk: the second receipt's `index.after` is that manifest. The index is where the release fixtures start from, with records of `floor` and `tuft` in the chunks `[0, 0]`, `[0, 1]` and `[1, 0]` |
| `planted-far-again-merged` | none | `one-box`, `tall-grass-stacked` | `planted-far-merged` | `R-RCPT-43`, `R-RCPT-45` | The store of `planted-far-merged` with the `one-box` plan applied again, `r-000000000003`, merged into the index case `merged-planted-far-again`: `floor` has records with a `since` of 3 |
| `applied-released` | none | `one-box`, `tall-grass-stacked`, `tall-grass-stacked-released` | `planted-far-merged` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-100`, `R-RCPT-180` | The apply of a plan that releases `floor`, `r-000000000003`, merged: the records of `floor` are in three chunks, which the receipt keeps as `release_chunks`, `[[0, 0], [0, 1], [1, 0]]`, in ascending order of `cx` and then of `cz`, though the plan's request is in the first alone. The plan has no `confirm` cell, so it has no `confirm_chunks`, and the cell below its tall grass is in the plan's `supports` |
| `applied-released-rolled-back` | none | `one-box`, `tall-grass-stacked`, `tall-grass-stacked-released` | `applied-released` | `R-RCPT-31`, `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-180` | The store of `applied-released` with the apply rolled back by `r-000000000004`, which, a rollback receipt, has no `release_chunks`; the apply receipt keeps its own |
| `released-rollback-interrupted` | `R-RCPT-40` | `one-box`, `tall-grass-stacked`, `tall-grass-stacked-released` | `applied-released` | `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-180` | The rollback of the apply that released, `r-000000000004`, done, with a stop before the applied receipt was set to `rolled_back` and before the rollback's own `index`: the apply receipt, which keeps its `release_chunks`, is still `done`, which a reader accepts and reconciliation completes |
| `applied-released-later` | none | `one-box`, `tall-grass-stacked`, `tall-grass-stacked-released` | `applied-released` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-181` | The store of `applied-released` with the `one-box` plan applied after it, `r-000000000004`, merged: the plan releases nothing and so the receipt has no `release_chunks`, and no cell of its request is a cell of the request of `r-000000000003` |
| `applied-index-only` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `planted-far-merged` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-81`, `R-RCPT-180`, `R-RCPT-190`, `R-RCPT-191`, `R-RCPT-192`, `R-RCPT-195` | The apply of a plan that releases `floor` and `tuft` and writes no cell, `r-000000000003`, merged: it sent no transaction, so its directory holds `receipt.json` alone, which has no `request` and no `result`, and so no `finished_tick`, and names the `dimension`, and keeps the one chunk of its `confirm` cells and the three chunks that held the records it released |
| `prepared-index-only` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `planted-far-merged` | `R-RCPT-45`, `R-RCPT-191`, `R-RCPT-192`, `R-RCPT-194` | The same apply stopped between `prepared` and `done`: `r-000000000003` is `prepared` with no `request` and no `index`, and reconciliation settles it with no lookup |
| `rolled-back-index-only` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-31`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-191`, `R-RCPT-197` | The store of `applied-index-only` with the apply rolled back by `r-000000000004`, which sent no transaction either: it has no `request` and no `result`, names the `dimension` of the receipt it undoes, and is `done` |
| `index-only-with-result` | `R-RCPT-7` | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-7`, `R-RCPT-191` | The store of `applied-index-only` with a `result` in `r-000000000003`, which sent no transaction and so has no answer of the mod to keep |
| `index-only-rollback-of-sent` | `R-RCPT-202` | `one-box`, `tall-grass-stacked` | `planted-far-merged` | `R-RCPT-202` | A rollback receipt `r-000000000003` with no `request` and no `left` that names `r-000000000002`, an apply receipt that sent a transaction |
| `sent-rollback-of-index-only` | `R-RCPT-197` | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-197` | A rollback receipt `r-000000000004` that has a `request` and names `r-000000000003`, an index-only apply receipt that sent no transaction, so there are no cells for it to reverse |
| `index-only-rollback-other-dimension` | `R-RCPT-32` | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-32`, `R-RCPT-197` | An index-only rollback receipt `r-000000000004` whose `dimension` is `minecraft:the_nether`, not that of `r-000000000003`, the overworld |
| `sent-with-dimension` | `R-RCPT-7` | `one-box`, `tall-grass-stacked` | `planted-far-merged` | `R-RCPT-7`, `R-RCPT-191` | The apply receipt `r-000000000002`, which has a `request`, with a `dimension` beside it: only a receipt with no request names its dimension |
| `index-only-with-stage` | `R-RCPT-7` | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-7`, `R-RCPT-191` | The store of `applied-index-only` with `stage` 0 in `r-000000000003`, which sent no transaction and so is the receipt of no stage |
| `index-only-with-supports` | `R-RCPT-7` | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-7`, `R-RCPT-191` | The store of `applied-index-only` with `supports` in `r-000000000003`, which wrote no cell for a block to stand on |
| `applied-index-only-twice` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-81`, `R-RCPT-181`, `R-RCPT-190`, `R-RCPT-191` | The same plan applied again, `r-000000000004`, merged: `floor` and `tuft` have no live record, so it has no `release_chunks`, and it keeps the chunk of its `confirm` cells |
| `applied-index-only-staged` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released-staged` | `planted-far-merged` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-180`, `R-RCPT-190`, `R-RCPT-191` | The apply of the plan of `adopt-all-in-place-released-staged`, which was made with `--stage` and holds no unit, so its `stages` are `[]`: `r-000000000003` is an index-only receipt with no `stage` |
| `applied-index-only-live` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `planted-far-merged` | `R-RCPT-45`, `R-RCPT-190`, `R-RCPT-191` | The store of `applied-index-only` with the receipt sent to `live` and `review.json` beside `receipt.json`, which a live apply keeps |
| `done-index-only-staged` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released-staged` | `planted-far-merged` | `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-190`, `R-RCPT-191` | The staged index-only apply stopped after `done` and before its merge: `r-000000000003` is `done` with no `index` and no `stage`, and reconciliation merges it |
| `rolled-back-index-only-staged` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released-staged` | `applied-index-only-staged` | `R-RCPT-31`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-197` | The store of `applied-index-only-staged` with the apply rolled back by `r-000000000004`, an index-only rollback receipt of the same plan |
| `prepared-index-only-rollback` | none | `one-box`, `tall-grass-stacked`, `adopt-all-in-place-released` | `applied-index-only` | `R-RCPT-45`, `R-RCPT-191`, `R-RCPT-194`, `R-RCPT-197` | The rollback of the index-only apply stopped between `prepared` and `done`: `r-000000000004` is `prepared` with no `request`, and reconciliation settles it with no lookup |
| `applied-staged-released-first` | none | `one-box`, `tall-grass-stacked`, `staged-released` | `planted-far-merged` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162`, `R-RCPT-180` | The first stage of `staged-released`, which releases `tuft`, applied and merged: `r-000000000003` has `stage` 0 and the 200 units of that stage, and its `release_chunks` are the three chunks that held `tuft`'s records, `[[0, 0], [0, 1], [1, 0]]`. Its `index.after` is the manifest of the index case `merged-staged-released-first` |
| `applied-staged-released` | none | `one-box`, `tall-grass-stacked`, `staged-released` | `applied-staged-released-first` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162`, `R-RCPT-180` | The second stage added: `r-000000000004` has `stage` 1 and the 56 units that remain, and no `release_chunks`, since only the first stage releases. Its `index.after` is the manifest of the index case `merged-staged-released` |
| `planted-elsewhere` | none | `one-box`, `tall-grass-shifted` | | `R-RCPT-45`, `R-RCPT-100` | The applied store of `applied`, and then the tall grass of `tall-grass-shifted` prepared as its second receipt: its `supports` position `[5, 1, 1]` is no cell of the floor, which is all at y 0 |
| `planted-in-nether` | none | `one-box`, `tall-grass-nether` | | `R-RCPT-17`, `R-RCPT-45`, `R-RCPT-100` | The applied store of `applied`, and then the tall grass of `tall-grass-nether` prepared as its second receipt: its request is in `minecraft:the_nether`, the plan's dimension, and its `supports` position `[7, 0, 1]` is the position of a cell of the floor, which is in the overworld |
| `lever-on-wall` | none | `lever-on-wall` | | `R-RCPT-16`, `R-RCPT-19`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-45`, `R-RCPT-100`, `R-RCPT-101` | The lever and the wall of `lever-on-wall` prepared and not yet answered, the wall's stone first: the lever at `[1, 0, 1]` stands on `[1, 0, 2]`, which is a cell of the request, so that position is not recorded and the receipt has no `supports`, since no other cell of the request has a support outside it |
| `applied-staged` | none | `staged-door-and-floor` | | `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162` | The plan of `staged-door-and-floor`, whose two stages are the door and the floor, applied stage by stage with every transaction `done` at tick 1728003: `r-000000000001` has `stage` 0 and the door's unit, and `r-000000000002` `stage` 1 and the floor's unit. Each has its own `index.after`, the second the manifest of the index case `merged-staged`, and the `GET /v1/info` before the second answers `tick` 1728100, so its `not_after_tick` is 1728700 |
| `staged-failed` | none | `staged-door-and-floor` | | `R-RCPT-22`, `R-RCPT-23`, `R-RCPT-24`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162` | The same apply with the second stage's transaction ended `failed` with `expectation_failed` at `[3, -1, 1]` at tick 1728001: the first receipt is `done` with the `index.after` of the index case `merged-staged-first`, and the second is `failed`, so the floor is the stage that is not applied |
| `staged-floor-prepared` | none | `staged-door-and-floor` | | `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162` | The store of `staged-failed` with the floor's transaction never answered, so its receipt is `prepared` |
| `staged-first-failed-not-put-back` | none | `staged-door-and-floor` | | `R-RCPT-22`, `R-RCPT-45`, `R-RCPT-161` | The door's transaction ended `failed` with `[3, 0, 1]` in `skipped`, so no stage is applied |
| `staged-failed-not-put-back-first-rolled-back` | none | `staged-door-and-floor` | `staged-failed-not-put-back` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The door's receipt rolled back after the floor's apply failed: `r-000000000003`, whose `index.after` is the manifest of the index case `unmerged-staged-first` |
| `staged-failed-not-put-back` | none | `staged-door-and-floor` | | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-162` | The store of `staged-failed` with the floor's transaction ended `failed` with `durability_stalled` and its cell in `skipped` |
| `staged-resumed` | none | `staged-door-and-floor` | `staged-failed` | `R-RCPT-43`, `R-RCPT-44`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-166` | An apply after `staged-failed` starts at the floor, the stage that is not applied, and writes a third receipt with `stage` 1 and its own key; `GET /v1/info` answers `tick` 1728200 before it, so its `not_after_tick` is 1728800. The failed receipt keeps its id and its members, and the third receipt's `index.after` is the manifest of the index case `merged-staged-resumed` |
| `staged-first-rolled-back` | none | `staged-door-and-floor` | `applied-staged` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The door's receipt rolled back while the floor's is still `done`: a rollback receipt `r-000000000003` without `stage` undoes `r-000000000001`, which is `rolled_back`, and the plan is left in `stage_order` |
| `staged-last-rolled-back` | none | `staged-door-and-floor` | `applied-staged` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The floor's receipt, the last stage, rolled back while the door's is still `done`: a rollback receipt `r-000000000003` without `stage` undoes `r-000000000002`, which is `rolled_back`, and the rollback receipt's `index.after` is the manifest of the index case `unmerged-staged-last`. Its `not_after_tick` is 1728600 |
| `staged-rolled-back` | none | `staged-door-and-floor` | `staged-last-rolled-back` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The door's receipt rolled back after the floor's: a second rollback receipt `r-000000000004` without `stage` undoes `r-000000000001`, which is `rolled_back`, so every stage is rolled back, and its `index.after` is the manifest of the index case `unmerged-staged-all`. `GET /v1/info` answers `tick` 1728100 before it, so its `not_after_tick` is 1728700 |
| `staged-rollback-second-failed` | none | `staged-door-and-floor` | `staged-last-rolled-back` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45`, `R-RCPT-161` | The door's rollback ended `failed` with `expectation_failed` at `[3, 1, 1]` after the floor's was done: `r-000000000004` is a failed rollback receipt without `index`, so the door's receipt stays `done` and the floor's `rolled_back`, and a rollback of the door may follow |
| `staged-rollback-second-not-put-back` | none | `staged-door-and-floor` | `staged-last-rolled-back` | `R-RCPT-39`, `R-RCPT-44`, `R-RCPT-45`, `R-RCPT-161` | The store of `staged-rollback-second-failed` with the door's rollback ended `failed` with `durability_stalled` and `[3, 0, 1]` in `skipped` |
| `staged-first-unmerged` | `R-RCPT-40` | `staged-door-and-floor` | | `R-RCPT-40`, `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-161` | The store of `staged-first-rolled-back` with the door's receipt still `done`: the rollback of it is done and has `index`, the manifest of the index case `unmerged-staged`, but a stop came before the door's receipt was set to `rolled_back`, which a reader accepts and reconciliation leaves as it is, since the rollback receipt is merged (`R-RCPT-80`); the engine never writes this store |
| `staged-first-unmerged-last-rolled-back` | `R-RCPT-40` | `staged-door-and-floor` | `staged-first-unmerged` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The floor's receipt rolled back after that, `r-000000000004` without `stage`: the floor's receipt is `rolled_back` and the door's is still `done` with a done rollback naming it. The rollback receipt's `index.after` is the manifest of the index case `unmerged-staged-all`, and its `not_after_tick` is 1728600 |
| `staged-and-other-plan` | none | `staged-door-and-floor`, `staged-adopt-lever` | `applied-staged` | `R-RCPT-16`, `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-45`, `R-RCPT-81`, `R-RCPT-161`, `R-RCPT-163` | The two stages of `staged-door-and-floor` and then the first stage of `staged-adopt-lever`, another plan, as `r-000000000003`: stage 0 with the `confirm_chunks` `[[0, 0]]` of its plan, `done` at tick 1728003, and its `index.after` the manifest of the index case `merged-staged-other-plan`. The plan has a stage 0 of its own beside the door's |
| `staged-and-other-plan-rolled-back` | none | `staged-door-and-floor`, `staged-adopt-lever` | `staged-and-other-plan` | `R-RCPT-31`, `R-RCPT-200`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161` | The two stages of `staged-door-and-floor` rolled back, floor first, by `r-000000000004` and `r-000000000005`, which have no `stage`, while the other plan's receipt stays `done`. Their `index.after` are the manifests of the index cases `unmerged-staged-other-plan-last` and `unmerged-staged-other-plan-all`, and the `GET /v1/info` before the second answers `tick` 1728100 |
| `staged-sandbox-after-live` | none | `staged-door-and-floor` | `applied-staged-live` | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-65`, `R-RCPT-161`, `R-RCPT-166`, `R-RCPT-204` | The two stages of `applied-staged-live` sent to `live`, and then the plan applied to the sandbox: `r-000000000003` is the door's stage 0, `done` with the `index.after` of the index case `merged-staged-sandbox-after-live`, and `r-000000000004` is the floor's stage 1, `failed`. The live receipts do not make either stage applied on the sandbox, so the sandbox's run began at its stage 0 |
| `staged-sandbox-after-live-rolled-back` | none | `staged-door-and-floor` | `staged-sandbox-after-live` | `R-RCPT-31`, `R-RCPT-38`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-161`, `R-RCPT-200` | The sandbox's door receipt rolled back by `r-000000000005`, which has no `stage`: `r-000000000003` is `rolled_back` and the live receipts are `done` as they were. The rollback receipt's `index.after` is the manifest of the index case `unmerged-staged-sandbox-after-live`, and its `not_after_tick` is 1728700 |
| `staged-without-stage` | `R-RCPT-161` | `staged-door-and-floor` | | `R-RCPT-161`, `R-RCPT-45` | The store of `applied-staged` with the first receipt's `stage` removed, though its plan has `stages.json`; a reader accepts it, since it reads no plan |
| `stage-on-unstaged-plan` | `R-RCPT-161` | `one-box` | | `R-RCPT-161`, `R-RCPT-45` | The store of `applied` with its receipt's `stage` set to 0, though its plan has no `stages.json`; a reader accepts it, since it reads no plan |
| `stage-past-count` | `R-RCPT-161` | `staged-door-and-floor` | | `R-RCPT-161`, `R-RCPT-45` | The store of `applied-staged` with the second receipt's `stage` changed to 2, though its plan has two stages, 0 and 1; a reader accepts it, since it reads no plan |
| `staged-units-of-another-stage` | `R-RCPT-162` | `staged-door-and-floor` | | `R-RCPT-162`, `R-RCPT-45` | The store of `applied-staged` with the second receipt's `stage` changed to 0, though its request holds the units of stage 1 |
| `staged-late-release-chunks` | `R-RCPT-180` | `one-box`, `tall-grass-stacked`, `staged-released` | | `R-RCPT-180`, `R-RCPT-45` | The store of `applied-staged-released` with `release_chunks` `[[0, 0]]` on the second receipt: only the receipt of stage 0 keeps the chunks of the records the plan's releases retire, and a stage after the first keeps none |
| `staged-late-confirm-chunks` | `R-RCPT-163` | `staged-door-and-floor` | | `R-RCPT-163`, `R-RCPT-45` | The store of `applied-staged` with `confirm_chunks` `[[0, 0]]` on the second receipt: only the receipt of stage 0 keeps the chunks of the plan's `confirm` cells, and a stage after the first keeps none |
| `applied-adopted-live` | none | `adopt-partly-in-place` | | `R-RCPT-45`, `R-RCPT-65` | The apply of `applied-adopted` sent to `live`, with `review.json` beside its files, which a rollback on that server starts from |
| `live-rolled-back` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-200` | A rollback on `live` that left nothing: the request is the whole reversed request, the rollback receipt holds `review.json` too, and its rollback ends `done` at tick 1728103, writing all 3 |
| `live-rolled-back-left` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-38`, `R-RCPT-200`, `R-RCPT-201` | A rollback on `live` that left `[1, 0, 0]`, which a player changed: `left` names it with the cause `changed`, and the request holds the other two units, the named receipt `rolled_back` |
| `live-rolled-back-all-left` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-191`, `R-RCPT-202` | A rollback on `live` that left every cell: no `request` and no `request.json`, the dimension of the named request, and `left` holding all three, with the named receipt `rolled_back` |
| `live-rolled-back-support` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-39`, `R-RCPT-201` | A rollback whose first receipt failed with `support_removed` naming `[3, 1, 0]`, and whose second left `[3, 0, 0]` with the cause `support` and ended `done`: the failed one blocks nothing (`R-RCPT-39`) |
| `live-rollback-failed` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-30`, `R-RCPT-45` | A rollback on `live` ended `failed` with `expectation_failed`: the named receipt stays `done` |
| `live-rollback-support-failed` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-30`, `R-RCPT-45` | A rollback on `live` ended `failed` with `support_removed` naming `[9, 9, 9]`, beside no cell of its request |
| `live-rollback-support-stopped` | none | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-30`, `R-RCPT-45`, `R-RCPT-201` | A rollback on `live` that left `[1, 0, 0]`, which a player changed, and ended `failed` with `support_removed` naming `[3, 1, 0]`: `left` and the request of two units are kept, and the named receipt stays `done` |
| `applied-turned-stairs-live` | none | `turned-stairs` | | `R-RCPT-45`, `R-RCPT-65` | The apply of `applied-turned-stairs` sent to `live`, with `review.json` beside the receipt |
| `live-rolled-back-turned-stairs` | none | `turned-stairs` | `applied-turned-stairs-live` | `R-RCPT-33`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-175`, `R-RCPT-200` | A rollback on `live` that leaves the turned stair at `[2, 0, 3]`, which holds stone, and writes air back over the other two cells. Neither writes a block over the same block, so the rollback's `masks` adds `shape` to the stair's mask, which the apply's request left without it (`R-NEAR-17`), and `up` to the wall's |
| `applied-vanilla-walls-unset-live` | none | `vanilla-walls-unset` | | `R-RCPT-45`, `R-RCPT-65` | The apply of `applied-vanilla-walls-unset` sent to `live`, with `review.json` beside its files, which a rollback on that server starts from |
| `live-rolled-back-vanilla-walls-unset` | none | `vanilla-walls-unset` | `applied-vanilla-walls-unset-live` | `R-RCPT-33`, `R-RCPT-40`, `R-RCPT-45`, `R-RCPT-175`, `R-RCPT-200` | A rollback on `live` that left nothing, built as `rolled-back-vanilla-walls-unset` is, with `up` added to the 22 wall masks, and `review.json` in both receipts; its rollback ends `done` at tick 1728103, writing the one cell |
| `applied-staged-live` | none | `staged-door-and-floor` | | `R-RCPT-45`, `R-RCPT-65` | The two stages of `applied-staged` sent to `live`, each with `review.json` beside its files |
| `staged-rolled-back-live` | none | `staged-door-and-floor` | `applied-staged-live` | `R-RCPT-200`, `R-RCPT-202`, `R-RCPT-203` | The floor's stage rolled back whole, and the door's left whole, the upper half `changed` and the lower `unit`, so the door's rollback receipt has no request |
| `left-not-in-request` | `R-RCPT-201` | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-201` | A rollback receipt whose `left` holds `[9, 0, 0]`, no cell of the request it names |
| `left-still-sent` | `R-RCPT-200` | `adopt-partly-in-place` | `applied-adopted-live` | `R-RCPT-200` | A rollback receipt whose `left` holds `[1, 0, 0]` and whose request still sends that cell |
| `left-part-of-unit` | `R-RCPT-203` | `staged-door-and-floor` | `applied-staged-live` | `R-RCPT-203` | A rollback receipt whose `left` holds the upper half of the door, whose unit holds the lower half too, and whose request sends the whole door |
| `applied-staged-adopting` | none | `staged-adopt-lever` | | `R-RCPT-20`, `R-RCPT-21`, `R-RCPT-45`, `R-RCPT-81`, `R-RCPT-100`, `R-RCPT-161`, `R-RCPT-162`, `R-RCPT-163` | The plan of `staged-adopt-lever` applied in its two stages, each `done` at tick 1728003: `r-000000000001` has `stage` 0, the wall's unit and `confirm_chunks` `[[0, 0]]`, the chunk of the plan's two `confirm` cells, and `r-000000000002` has `stage` 1, the lever's unit, no `confirm_chunks`, and `supports` `[[1, 0, 2]]`, the wall's cell, which the lever stands on and is no cell of its request. The info before the second answers `tick` 1728100 |
| `staged-adopting-failed` | none | `staged-adopt-lever` | | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45`, `R-RCPT-81`, `R-RCPT-161`, `R-RCPT-163` | The same apply with the second stage's transaction ended `failed` with `expectation_failed` at `[1, 0, 1]` at tick 1728001: the first receipt is `done` and merged, with its `confirm_chunks`, and the second is `failed` and keeps the lever's `supports` |
| `co-owner-held` | none | `door-and-floor-removed`, `door-removed` | | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45` | Two indexed seed applies, with the second `index.after` naming the independently specified far co-owner index, as in the hand-made far-record fixtures |
| `co-owner-released` | none | `door-and-floor-removed`, `door-removed`, `co-owner-only-release` | `co-owner-held` | `R-RCPT-180`, `R-RCPT-190`, `R-RCPT-191`, `R-RCPT-192`, `R-RCPT-193` | Receipt 3 releases only gone's co-ownership, with dimension Overworld and `release_chunks` `[[2,0]]`, no confirm chunks, request or result |
| `co-owner-unmerged` | none | `door-and-floor-removed`, `door-removed`, `co-owner-only-release` | `co-owner-released` | `R-RCPT-194` | Receipt 4 rolls back the release-only receipt without a transaction, and receipt 3 is rolled back |
| `co-owner-returned` | none | `door-and-floor-removed`, `door-removed`, `co-owner-only-release` | `co-owner-released` | `R-RCPT-22`, `R-RCPT-25`, `R-RCPT-45` | A fourth indexed apply accounts for the hand-made reintroduction companion, whose gone name again co-owns a live record |
| `release-dimension-isolated` | none | `one-box` | | `R-RCPT-43`, `R-RCPT-45` | Valid applied-twice receipt store with receipt2 index.after matching independently specified release-dimension-isolated manifest |
| `release-dimension-live` | none | `one-box` | | `R-RCPT-43`, `R-RCPT-45` | Valid applied-twice receipt store with receipt2 index.after matching independently specified release-dimension-live manifest |
| `release-dimension-released` | none | `one-box`, `release-dimension-live` | `release-dimension-live` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-180`, `R-RCPT-190`, `R-RCPT-191`, `R-RCPT-192` | Keeps both captured seed receipts byte-for-byte and appends index-only release receipt3, release_chunks [[2,0]], with no transaction. It has no confirm_chunks |
| `release-mixed-held` | none | `one-box` | | `R-RCPT-43`, `R-RCPT-45` | Valid applied-twice receipt store with receipt2 index.after matching independently specified release-mixed-held manifest |
| `release-mixed-released` | none | `one-box`, `release-mixed-selected` | `release-mixed-held` | `R-RCPT-43`, `R-RCPT-45`, `R-RCPT-180`, `R-RCPT-190`, `R-RCPT-191`, `R-RCPT-192`, `R-RCPT-81` | Keeps both captured seed receipts byte-for-byte and appends index-only release receipt3, release_chunks [[2,0]], with no transaction. Its confirm_chunks is [[0,0]] |
