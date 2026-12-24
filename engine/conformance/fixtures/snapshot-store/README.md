# Snapshot store fixtures

These conformance fixtures cover the snapshot store. Each case is one file as a site or
a machine keeps it. Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

## Layout

A case is a directory that stands for a site directory or a machine, and holds exactly one of:

- a stored snapshot at `.ae/snapshots/<digest>.json`;
- a stored registry dump at `.ae/registry/<digest>.json`;
- a `servers.json` at the top of the case.

The table below gives what each case breaks: `none`, or the one requirement the file breaks. A
case written from an answer of the sync protocol fixtures names that case under From. Its file is
the bytes of that case's `response.json` when it breaks `none`, and other bytes when it breaks
`R-STORE-4`.

A conformance test of a reader reads each case's file and expects it accepted exactly when the
case breaks `none` or `R-STORE-4`. `R-STORE-9` refuses a file only for what its bytes and name
show, and a changed answer can be a valid file: an `ok` air chunk is what the mod sends for a chunk
that is air.

A conformance test of the snapshot store answers its fetch with the From case's answer. For a case
that breaks `none` it expects the case's file at the case's path, and for a case that breaks
`R-STORE-4` it expects any file but the case's.

From `engine/`, run `./gradlew :engine:conformance --tests '*SnapshotStoreConformanceTest'`.
The test covers the readers and the files produced by fetch. The game version's registry
has its own check in
`./gradlew :sync-mod-1.20.1:conformance --tests '*RegistryFixtureConformanceTest'`.
Use these rules to verify the case files directly.

- a stored file is canonical JSON (`R-STORE-3`), is named by its digest (`R-STORE-2`), and
  matches its kind's schema (`R-STORE-5`, `R-STORE-8`);
- a stored snapshot lists its chunks in order for its own box (`R-SYNC-23`), and gives each `ok`
  chunk distinct palette entries in first-use order, all used, and runs that are pairs of a
  palette index and a count of at least 1, with no repeated adjacent index, covering the chunk
  for its own height (`R-SYNC-53` to `R-SYNC-55`);
- a stored file with a From case is the bytes of that case's answer (`R-STORE-4`);
- a `servers.json` is JSON of a value (`R-STORE-10`) and matches its schema (`R-STORE-11`);
- the file breaks exactly the requirement its row gives, and no other.

Compare the stored schemas' shared definitions with the
[sync protocol](../../../../contracts/sync-protocol.openapi.yaml).

## Cases

| Case | Breaks | From | Requirements | What it shows |
|---|---|---|---|---|
| `snapshot` | none | `snapshot` | `R-STORE-1`, `R-STORE-2`, `R-STORE-3`, `R-STORE-4`, `R-STORE-5`, `R-STORE-6`, `R-STORE-7`, `R-STORE-9` | The `snapshot` answer stored unchanged, with an `ok` chunk and one chunk of each other status, whose cells a reader holds as unknown |
| `snapshot-many-chunks` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | A box of 2,115 chunks, more than one answer holds, is a stored snapshot all the same |
| `snapshot-two-cell-blocks` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | One `ok` chunk of stone over bedrock below y 0 and air above, but for grass on a grass block at `[1, 0, 1]`, an oak door from `[3, 0, 1]` up, and tall grass from `[5, 1, 1]` up on a grass block: each half of a block two cells tall is its own palette entry |
| `snapshot-lone-half` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | One `ok` chunk of stone over bedrock below y 0 and air above, but for a stone at `[5, 1, 1]` and the upper half of tall grass on it at `[5, 2, 1]`, a half whose lower half is not there, as `/setblock` can leave one |
| `snapshot-two-cell-blocks-nether` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunk of `snapshot-two-cell-blocks` as a snapshot of `minecraft:the_nether`, with the same height and `min_y`, which nothing reads against a server's `info` here: the dimension is what a plan of the Nether is made against |
| `snapshot-two-cell-blocks-supported` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunk of `snapshot-two-cell-blocks` with a stone at `[7, 0, 1]`, on the stone below it, so that tall grass set at `[7, 1, 1]` stands on a block and does not float (`R-PLAN-120`) |
| `snapshot-two-cell-blocks-nether-supported` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunk of `snapshot-two-cell-blocks-supported` as a snapshot of `minecraft:the_nether` |
| `snapshot-lone-half-supported` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunk of `snapshot-lone-half` with a stone at `[5, 0, 1]` under the stone at `[5, 1, 1]`, so that the stone and the half on it stand on the ground |
| `snapshot-floating-floor` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | One `ok` chunk of stone over bedrock below y -1, with air at y -1, dirt in every cell of y 0 and air above: the dirt floor stands on nothing, so it floats before any plan (`R-PLAN-120`) |
| `snapshot-hanging-column` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | One `ok` chunk of stone over bedrock below y -1 and air above, but for a column of stone at `[8, 1, 8]` up to `[8, 319, 8]`, the top layer of the snapshot: the column stands on nothing, and the cell above its top lies outside the snapshot, so it is unknown and at least 320 steps from any cell at y 0 (`R-PLAN-120`) |
| `snapshot-double-slab` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot` with an oak slab of type `double` at `[9, -1, 8]` in place of the stone, so that a neighbor is sturdy on a face only through the `when` of a sturdy rule (`R-PLAN-180`) |
| `snapshot-leaves` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot` with an oak log at `[4, 0, 12]` and an oak leaf on each side of it, at `[3, 0, 12]` and `[5, 0, 12]`, each at distance 1 and not persistent, so that the leaf rule counts a log and leaves of the stored world (`R-PLAN-200`) |
| `snapshot-walls` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot` with three layouts the post rule reads, each in the settled states the game gives them (`R-PLAN-311`). Two courses of cobblestone walls at `[1, 0, 2]` to `[3, 1, 2]` and at `[1, 0, 5]` to `[3, 1, 5]`: a wall each end at y 0 with stone between, and at y 1 a wall each end with a lowered wall between whose arms run along the course. And at y 0 a stone at `[7, 0, 8]`, an oak stair facing north in the inner left shape at `[9, 0, 8]`, whose west face is sturdy for that shape only, and an oak stair facing west at `[9, 0, 9]` behind it that gives it the shape |
| `snapshot-caps` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot` with blocks beside which the post rule reads an unset cell, each in the state the game settles it in: at y 0 a bottom stone slab at `[7, 0, 14]`, a stone at `[10, 0, 14]`, an oak stair facing north in the inner left shape at `[12, 0, 14]`, whose west face is sturdy for that shape only, and an oak stair facing west at `[12, 0, 15]` behind it that gives it the shape, and at y 1 an oak fence with no side connected at `[2, 1, 14]` |
| `snapshot-moved-caps` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot-caps` with more blocks in chunk `[0, 0]`: a stone at `[4, 0, 5]`, `[6, 0, 5]` and `[4, 1, 5]`, an oak stair facing south at `[5, 1, 5]` and one facing west in the outer left shape at `[6, 1, 5]`, which the first gives that shape, and two oak fences whose arms are not what their neighbors give, as a block placed without an update holds them: one with every side connected at `[13, 1, 3]`, with air beside it and a stone below at `[12, 0, 3]` and `[14, 0, 3]`, and one with none at `[2, 1, 12]`, with a stone at `[1, 1, 12]` and `[3, 1, 12]` and below them |
| `snapshot-chained-caps` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot-caps` with more blocks in chunk `[0, 0]`: a stone at `[4, 0, 5]`, `[6, 0, 5]`, `[6, 0, 6]` and `[4, 1, 5]`, an oak fence connected west at `[5, 1, 5]`, an oak stair facing north in the inner right shape at `[6, 1, 5]` and one facing east at `[6, 1, 6]`, which gives the first that shape, and a raised cobblestone wall with arms west and east at `[13, 1, 3]` between a stone at `[12, 1, 3]` and `[14, 1, 3]`, under an oak fence with no side connected at `[13, 2, 3]`, with a stone below at `[12, 0, 3]` and `[14, 0, 3]` |
| `snapshot-edge-walls` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot-walls` with raised cobblestone walls at the east edge of chunk `[0, 0]`, in the settled states the game gives them: one with arms west, north and east at `[15, 1, 12]`, one with an arm east at `[14, 1, 12]` over a stone at `[14, 0, 12]`, and one with an arm south at `[15, 1, 11]` |
| `snapshot-turned-stairs` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | One chunk of bedrock under stone and air, with an outer corner of oak stairs that stands at `[2, 0, 2]`, facing west, and `[2, 0, 3]`, facing north in the outer left shape |
| `snapshot-not-canonical` | `R-STORE-3` | none | `R-STORE-3`, `R-STORE-9` | A final newline makes a stored file not canonical JSON, so a reader refuses it |
| `snapshot-misnamed` | `R-STORE-2` | none | `R-STORE-2`, `R-STORE-9` | A stored file whose name is not its digest is refused |
| `snapshot-cells-in-unknown-chunk` | `R-STORE-5` | none | `R-STORE-5`, `R-STORE-7`, `R-STORE-9` | An `unsafe` chunk carrying a palette and runs does not match the schema: a chunk that is not `ok` has no cells |
| `snapshot-chunk-order` | `R-STORE-6` | none | `R-STORE-6`, `R-STORE-9` | Chunks out of order for the snapshot's box are refused |
| `snapshot-runs-short` | `R-STORE-6` | none | `R-STORE-6`, `R-STORE-9` | Runs that cover one cell fewer than the chunk's height are refused |
| `snapshot-unknown-as-air` | `R-STORE-4` | `snapshot` | `R-STORE-4`, `R-STORE-7`, `R-STORE-9` | A store that writes an `unsafe` chunk as air changes the answer it stores, and a reader cannot tell: the file is a valid snapshot |
| `registry` | none | `registry` | `R-STORE-1`, `R-STORE-2`, `R-STORE-3`, `R-STORE-4`, `R-STORE-8`, `R-STORE-9` | The `registry` answer stored unchanged |
| `registry-support` | none | `registry-support` | `R-STORE-4`, `R-STORE-8`, `R-STORE-9` | The `registry-support` answer stored unchanged: a block's traits may hold its `support` rules |
| `registry-partner` | none | `registry-partner` | `R-STORE-4`, `R-STORE-8`, `R-STORE-9` | The `registry-partner` answer stored unchanged: a block's traits may hold its `partner` rules and its `replaceable` flag |
| `registry-sturdy` | none | `registry-sturdy` | `R-STORE-4`, `R-STORE-8`, `R-STORE-9` | The `registry-sturdy` answer stored unchanged: a block's traits may hold its `sturdy` rules |
| `registry-exception` | none | `registry-exception` | `R-STORE-4`, `R-STORE-8`, `R-STORE-9` | The `registry-exception` answer stored unchanged: a block's traits may hold its `connection_exception` flag |
| `registry-exception-pre-trait` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | The `registry-exception` answer without the `connection_exception` flag on the oak leaves and the pumpkin, as a dump fetched before the trait gave it, the registry of the plan-directory case `fence-exception-pre-trait` |
| `registry-connections` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | A dump of the game's air, bedrock, chest, oak fence, oak fence gate and stone, whose fence has the four side properties a connection rule predicts, the registry of the plan-directory case `fence-line` |
| `registry-vanilla-lines` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | The dump of `registry-connections` with the game's glass pane, iron bars and cobblestone wall added, each as the 1.20.1 registry dump the vanilla block pack is checked against gives it, and the stone and the bedrock as that dump gives them, with their `sturdy` traits (`R-SYNC-220`), the registry of the plan-directory case `vanilla-lines` |
| `registry-vanilla-physics` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | The dump of `registry-vanilla-lines` with the game's sand, oak log and oak leaves added, as the 1.20.1 registry dump gives them, the sand and the log with their `sturdy` traits, and the leaves without `connection_exception`, as that dump gave them before the trait (`R-SYNC-300`), the registry of the plan-directory case `vanilla-leaves` and the dump the plan fixtures `sand-over-pit` and `leaf-far-from-log` lay over their site |
| `registry-vanilla-walls` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | The dump of `registry-vanilla-lines` with the game's stone slab and torch added, as the 1.20.1 registry dump gives them, the slab with its `sturdy` traits, which give its bottom face as sturdy only in a state that is not a top slab, the registry of the plan-directory case `vanilla-walls` |
| `registry-vanilla-stairs` | none | none | `R-STORE-2`, `R-STORE-3`, `R-STORE-8`, `R-STORE-9` | The dump of `registry-vanilla-walls` with the game's oak stairs added, as the 1.20.1 registry dump gives them, with the `sturdy` traits that follow the stair's facing, half and shape, the registry of the plan-directory case `vanilla-walls-unset` |
| `registry-no-traits` | `R-STORE-8` | none | `R-STORE-8`, `R-STORE-9` | A block without its traits does not match the schema |
| `registry-block-dropped` | `R-STORE-4` | `registry` | `R-STORE-4`, `R-STORE-9` | A store that leaves a block out of the answer it stores changes it, though the dump it writes is valid and a reader accepts it |
| `servers` | none | none | `R-STORE-10`, `R-STORE-11`, `R-STORE-12`, `R-STORE-13` | Two servers, one a sandbox, laid out by hand with members out of order and a final newline. `main` lists two sites and `sandbox-1` one, the sites a command run in that directory may use each for: the `refused-site-not-listed` cases of the fetch, apply and rollback fixtures show a command run in any other directory refused |
| `servers-repeated-name` | `R-STORE-10` | none | `R-STORE-10`, `R-STORE-12` | A server name given twice is a repeated key, so the file is not a value and is refused |
| `servers-repeated-site` | `R-STORE-11` | none | `R-STORE-11`, `R-STORE-12` | A site given twice for one server does not match the schema |
| `snapshot-fence-masked` | none | none | `R-STORE-5`, `R-STORE-6`, `R-STORE-9` | The chunks of `snapshot` with an oak fence in place of the air at `[3, 0, 3]` with `east` true, at `[6, 0, 6]` with `north` true and at `[12, 0, 6]` with `waterlogged` true, each other property false: the plan directory case `fence-masked` plans against it, where the game's connections are masked and the water is not |
