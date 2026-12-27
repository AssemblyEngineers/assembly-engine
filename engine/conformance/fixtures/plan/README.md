# Plan fixtures

Behavior fixtures for `ae plan`, which compiles the site in the working directory against a stored
snapshot and a stored registry dump and writes a plan directory. They show the event stream, the finding lines and the exit
status. A plan with findings is written and exits 0, and blocks unless each of its errors is
downgraded, and a run that cannot make a plan is refused with exit 1. These cases state what this
engine build does. The bytes of a plan without findings are covered by the plan
directory fixtures. These cases and the `fmt` and `fetch` cases specify the event shapes.
Every file here is exact bytes, so `.gitattributes`
turns off line-ending conversion for the directory.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `base.txt` | The path under `engine/conformance/fixtures` of a site to start from, without its `.ae/plans/`; absent for a case that reads nothing |
| `site/` | Files laid over the base site before the run; absent when the base is enough |
| `receipts.base` | The receipt fixture case whose `receipts/` the site holds, as `receipt/<case>`; absent for a site with no receipts |
| `index.base` | The index fixture case whose `index/` the site holds, as `index/<case>`; absent for a site with no index |
| `planned.txt` | The plan directory the run writes, relative to the site; absent when the run writes no plan |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |
| `protections.json` | The bytes the run leaves at `.ae/protections.json`; absent when the run leaves the base site's file as it was |
| `reports/` | The files of the written plan's `reports/` directory, byte for byte; absent when the plan has none, and then the plan has no such directory |
| `downgrades.json` | The written plan's `downgrades.json`, byte for byte; absent when the plan has none (`R-PLAN-383`) |
| `floating.json` | The written plan's `floating.json`, byte for byte; absent when the plan has none (`R-PLAN-127`) |
| `blocking.txt` | `true` or `false`, the written plan's `blocking`; absent when the plan blocks exactly when the run prints a finding, which a case with a downgraded finding, an `AE4091`, an `AE4175`, an `AE5470` or an `AE5007` is not |

A conformance test in `cli` runs every case in a copy of its site, and expects every file outside
`.ae/plans/` but `.ae/protections.json` to be unchanged, the receipts and the index among them, `.ae/protections.json` to be the case's
`protections.json` or else unchanged, and the plan directory in `planned.txt` to be the only one
written. The copy of a site that holds `.ae/snapshots/` holds the snapshot store's three empty lock
files too, as a store a fetch made does, so the lock
a plan takes creates no file there.
Every case that plans uses the `one-box` site of the plan directory fixtures, but `planned-payload`,
which uses their `chest-payload` site, `planned-released-extension`, `planned-data-file`,
`planned-data-file-changed`, `planned-data-file-unnamed`, `planned-data-file-library`,
`planned-kit`, `refused-kit`, `refused-kit-unbound`, `refused-kit-library`, `planned-claim`,
`planned-released-claim`, `planned-released-claimed`, `blocking-claimed`, `blocking-claimed-merge` and `doorway-ground-read`, which use the base site of the lowering fixtures,
`blocking-lone-half` and `blocking-lone-half-shifted`, which use their
`tall-grass-stacked` site, `blocking-cells-invalid-state`, `blocking-lone-half-properties` and `door-half-cut`, which
use their `tall-grass-to-door` site, `blocking-lone-half-removed`, which uses their `door-removed` site, and
`blocking-floating-cut`, `downgrade-floating-cut`, `blocking-floating-mixed`, the three
`blocking-support-` cases and `planned-staged-units`, which use
their `door-and-floor-removed` site, `refused-stage-unit-cells`, which uses their `door-removed`
site, and `sand-over-pit`, `sand-over-water`, `sand-over-grass`,
`sand-over-pre-trait-liquids`, `log-over-water` and `leaf-far-from-log`, which use their
`vanilla-lines` site, and
`blocking-post-neighbor` and `blocking-post-shape`, which use their `vanilla-walls` site, whose
stored snapshot is `bda5...` and stored registry dump `d824...`, so they lay no dump over it, and
`blocking-post-unset-above`, `blocking-post-unset-side`, `blocking-post-causes`,
`blocking-post-kept-wall`, `blocking-post-edge-raised`, `blocking-undescribed` and
`planned-beside-undescribed`, which use their `vanilla-walls-unset` site, whose stored snapshot is
`2e53...` and stored registry dump `2798...` (`blocking-post-edge-raised` lays the snapshot
`7cb8...` of `snapshot-edge-walls` over it), and `blocking-post-unset-cap`,
`blocking-post-turned-stair`, `blocking-post-gate`, `blocking-post-turned-cap`,
`blocking-post-replaced-stair`, `kept-cap-arms`,
`blocking-post-kept-stair` and `blocking-post-kept-fence`, which use their `capped-walls` site, whose
stored snapshot is `d142...` and stored registry dump `2798...`. `blocking-post-replaced-stair` and
`kept-cap-arms` lay the snapshot `6a41...` of `snapshot-moved-caps` over it, and the last two lay the
snapshot `d68d...` of `snapshot-chained-caps` over it.
The first three sites' stored snapshot is `bda5...`, the stored
registry dump of the `one-box` and `chest-payload` sites is `0fd2...` and that of the lowering base
site is `9e13...`, and those of the door sites are `7bdb...` and `f72c...`, but the stored snapshot
of the `tall-grass-stacked` site, `d325...`, holds a stone under the tall grass. The `vanilla-lines`
site's stored snapshot is `bda5...` too, and its registry dump lists no sand, log or leaves, so its
`sand-over-pit` and `leaf-far-from-log` lay over it a second stored dump, `505d...`: the same dump
with the entries of `minecraft:sand`, `minecraft:oak_log` and `minecraft:oak_leaves` from the
vanilla 1.20.1 dump added, written in the same canonical form, the leaves without
`connection_exception`, as that dump gave them before the trait (`R-SYNC-300`), so `505d...` and
the two dumps built on it are pre-trait dumps that the current 1.20.1 dump does not reproduce.
`sand-over-water`, `sand-over-grass` and `log-over-water` lay over it a third, `4b69...`: the `505d...` dump with the entries of
`minecraft:grass` and `minecraft:water` added the same way, whose traits hold `replaceable`
(`R-SYNC-280`). `sand-over-pre-trait-liquids` lays over it a fourth, `fdab...`: the `505d...` dump
with the entries of `minecraft:water`, `minecraft:lava` and `minecraft:fire` added the same way
but with no `replaceable`, as a dump fetched before the trait gave it. The `condition-` cases use
the site of the extension condition fixtures (`engine/conformance/fixtures/conditions`), whose
component declares the conditions they show, with the snapshot `bda5...` and the dump `505d...`,
and they leave its `.ae/protections.json` as it is, `{"protections":[],"site":"yard"}`, but `condition-held`,
whose run writes its own. `span-carried`, `span-uncarried`, `span-shared` and `downgrade-span` use
that site too, with the snapshot and dump of the `condition-` cases, and lay over it a `site.ae` and
an `ae.lock` that use the component `fixture.spans` of the carried spans fixtures alone
(`engine/conformance/fixtures/carried-spans`). The `rule-` cases use the site of the extension rule fixtures
(`engine/conformance/fixtures/rules`), whose component registers the rules they show, with the
same snapshot and dump, and leave its `.ae/protections.json` as it is. The `report-` cases use the
site of the report fixtures (`engine/conformance/fixtures/reports`), whose component registers the
report contributors they show, with the same snapshot and dump, and leave its
`.ae/protections.json` as it is, but `report-written`, whose run writes its own. The two
`report-replaced-` cases use the `piers` site of the report fixtures instead, whose stored snapshot
`5871...` holds water and whose stored registry dump is `4b69...`.

`ae plan` loads the components a site locks before it compiles the site,
so the jar of a case whose load is accepted holds an
entry class that registers nothing: the output of `javac --release 25 -g:none` for a class
`fixture.<name>.Entry` that implements `Component` with an empty `register`, laid out as the
block-packs fixtures lay a jar out. The jar of `refused-block-pack` is refused before any class
loads (`R-PACK-8`), so its entry class throws when it is initialized. The two `-solved-over-file`
cases lock `fixture.looks`, which registers the kind they show. Its source is under
`planned-solved-over-file/sources`.

## Shapes

The shapes of `fmt` and `fetch` hold, with these events for a plan. A stream is `started`, then
exactly one of `finished`, `refused` or `failed`: a plan is one compile, so it has no `progress`.

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`plan`), `snapshot` and `registry`, each the digits of the prefix the command line gave, without `sha256:` |
| `finished` | `findings` (empty when the plan has none, downgraded ones and `AE5470` included), `path`, the plan directory relative to the site, and `plan_id` |

Without `--json`, a plan that is written, or found already there with the bytes it would have (its
`info` aside, which a published plan keeps), prints one finding line for each finding and then
`planned: <path>`. If the existing plan retains a different snapshot, a line before the path
gives the digest used for rendering and review. JSON clients read the full effective digest from
`info.snapshot` in `<path>/manifest.json`, using the site-relative `path` of the `finished` event.
The `started` event's `snapshot` gives the requested prefix. A refusal prints one finding line for
each finding.

Cases with blocking findings include:

- An element with a finding of `AE5001` gets no cells, and the other elements are planned. The
  plan blocks, and its findings are in the command's output only, since the plan directory has no
  file for them. An
  element with a finding of `AE5004`, `AE4090`, `AE4160`, `AE4161`, `AE4170`, `AE4171`, `AE4173` or
  `AE4174` keeps its cells, and its finding is in the output only too, but a downgraded finding,
  which `downgrades.json` records with its reason (`R-PLAN-385`). `AE4091` is a warning.
- A finding of the language stage stops the compile before any element exists, and a file with a
  syntax finding has no canonical form for the model hash, so no plan is made and the run is
  refused. This is `refused-syntax`.
- A finding of `AE8003` with a cause other than `other_dimension` is a stored snapshot or registry
  dump that cannot be used, so there is no content to plan from and no `registry.json` to copy.
  The run is refused. A snapshot of another dimension than the site's is stored and readable, so
  the plan is written without cells and blocks. This is
  `blocking-other-dimension`; its finding is the only record of the plan's blocking, like those
  of `AE5001`.

## Floating components

A game lets most blocks stand with nothing under them, so a plan may build in the air. What the
rule guards is a block that the plan cuts away from its support and that is not the design's to
move.

A component is a set of known blocks that are not air, joined face to face (`R-PLAN-120`). It
floats newly when it floats once the plan is written and was not whole inside a floating component
of the snapshot (`R-PLAN-121`).

`R-PLAN-126`. The design owns a cell when one of its elements owns it once the plan is written: a
cell the plan writes for an element, a cell an element adopts, and a cell the plan does not write
that the ownership index records under an element the site still has, where the snapshot holds what
the apply of that record's receipt left. The two are compared under the masks that `ae index diff`
compares them under. A recorded cell that cannot be compared is not the design's: one whose receipt
or plan cannot be read or does not account for it, one whose record a later scoped claim retains,
and every recorded cell while a receipt is not merged into the index yet. Air is never a block of
the design. A record of an element the plan releases owns nothing. A snapshot does not say which
server it is from, so a block that the design wrote or adopted on one server counts as the design's
in a plan against another server that holds the same content in that cell.

`R-PLAN-124`. A component that floats newly and holds at least one block that the design does not
own and that was supported in the snapshot is `AE4090` `newly_floating`, which a `downgrade` block
of its element can make a warning. Its finding lists those blocks and no other. Every other
component that floats newly is `AE4091` `built_in_air`, a warning, whose finding lists the
component's cells. Both are raised once for each component, at the element `R-PLAN-122` names, and
leave the element its cells (`R-PLAN-123`). A component that floated whole before the plan raises
neither.

`R-PLAN-127`. A plan that leaves a component newly floating, under either code and whether or not
the finding is downgraded, has one more file, `floating.json`, valid against
`schemas/plan-floating.schema.json`: the cells of each such component, from the bottom up (y, then
z, then x), and the components in the order of their lowest cells, with no cell in two of them. A
plan with none has no `floating.json`. `ae check` reads from it what the plan showed floating.

## Elements that still stand

A plan releases an element of which the ownership index holds records and which the site no longer
has (`R-INDEX-190`), and a release writes nothing. A component can say how its elements are taken
out of the world, so that a plan does not give up the record of blocks that still stand without
saying so. The cases are in [`still-built/`](../still-built/).

`R-PLAN-400`. A component declares its take-out in `register`, once and for the whole component: a
member, a value of it, and the roles whose blocks count as built. The load refuses with `AE8008` a
second take-out (`duplicate_take_out`), one that lists no role (`empty_take_out`), a role twice
(`duplicate_take_out_role`) or a role the component did not register (`unknown_take_out_role`), and
one whose member no element kind of the component, part kinds and data-only kinds among them,
declares as a choice that has the value (`unknown_take_out_member`). All but the first are judged
once `register` returns. The elements of a component that declares no take-out, and of a component
the lock no longer loads, are released without a finding.

Two things are the component's to keep, since a record does not say which kind built it and the load
cannot see what a take-out writes. A component lists a role only when every element kind that writes
under it declares the member, or a deleted element is told to set a member its kind does not have.
A block that the take-out leaves on purpose is written under a role that is not listed, or the
finding never ends.

`R-PLAN-401`. A released element is judged by the live records of the plan's dimension that hold it
as owner. One that holds none as owner is judged by those that hold it as co-owner, so an element
of another component that owns no cell and shares cells with an element of a component that
declares a take-out is judged by the roles of those cells. It is still built when one of the
records judged is of a role that the take-out of the role's component lists, no element of the
design takes its cell over (`R-PLAN-405`) and it counts as standing (`R-PLAN-402`).

`R-PLAN-402`. A record counts as standing unless the plan can show that its block is gone. It can
when a later scoped claim retains the record (`R-INDEX-180`), or when all of these hold:

- the record's receipt accounts for it;
- the stored snapshot holds its cell, inside its box and height, in a chunk that is `ok`;
- the snapshot's `tick` is later than the `finished_tick` of the receipt that established the
  recorded content, of the receipt of the record's source, and of every merged rollback;
- the cell holds other content, as `ae index diff` compares it.

While a receipt of the site is not merged into the index, every record counts as standing, a
retained one with the rest. A block equal to what the take-out restores in its cell counts as
standing, since the plan cannot tell the two apart, so the finding can come after a take-out that
was applied.

`R-PLAN-403`. Each released element that is still built gets one `AE5009` `blocks_stand`, with no
place, the findings in code point order of the element names, and the plan blocks. The plan still
names the element in `releases`. The finding lists the cells of the records that are still built, at
most 16 of them in ascending order of y, then z, then x, with the count of those left out. It
refuses no solve (`R-SOLVEADMIT-7` of the
[solve admission fixtures](../solve-admission/README.md)). For an element judged by the records it
owns, the message goes on
to say how to take it out, with the member and value of the first component, in code point order of
ids, that has a standing record of it: `to take it out, put it back, set <member> = <value>, solve,
apply the plan, then delete it.` A renamed element is a deleted one and a new one, so the old name gets the finding. An
element that was never applied has no record and gets nothing. Each path that compiles a plan gives
the finding: `ae plan` with and without `--stage`, the editor's compile and `ae serve`. `ae apply`,
`ae check` and `ae rollback` judge nothing and load no extension code. A solved file that is left
of a deleted element refuses the site with `AE2342` before any of this.

`R-PLAN-404`. A `downgrade` block of `AE5009` may name an element that no design file has, which is
how a deleted element is released with its blocks left standing. It makes the finding a warning,
and `downgrades.json` lists it like any other. A `downgrade` block of any other code still names an
element of the design (`AE2470` `unknown_element`). A block of `AE5009` whose element has no such
finding gets `AE5470` `not_raised`: the element is released, was never built, still stands in the
design, or has no block standing.

`R-PLAN-405`. An element of the design takes a cell over from a released element when the cell is
planned with its content or it co-owns the cell, whether the plan writes the cell, confirms it or
leaves it because it is in place, and the element has at least one live record of its own as owner,
in any cell of the plan's dimension. The released element's record of that cell then does not count
as standing, since the block there is one the design still needs: a road that crossed one that was
taken out keeps the blocks of the crossing. An element that owns no record takes nothing over, so
the new name of a renamed element does not, and neither does an element that was never built. An
element that a finding of its own holds out of the plan takes nothing over either.

Two limits follow. A released element every standing block of which other built elements take over
is released without a finding, although it may not have been taken out. And a block that another
element of the design also sets can stay in place when the released element is taken out as it
should be. If that other element owns no record, as one does not that a later element covered when
both were built, or one added over blocks already in place, it takes nothing over, so the finding
comes back although the take-out was applied, and a `downgrade` block releases the element.

## Cases

| Case | What it shows |
|---|---|
| `planned-text` | A plan is written, named by the full digests, and its path is printed |
| `planned-json` | The same plan as a JSON event stream, named by a prefix and by a prefix with `sha256:` |
| `planned-partly-unchanged` | An element with only some cells already in place is planned with the cells that differ and no finding (`R-PLAN-32`, `R-PLAN-33`) |
| `refused-syntax` | A syntax finding of a design file stops the compile: it is printed, the run is refused and nothing is written |
| `refused-unknown-snapshot` | A digest no stored snapshot starts with is `AE8003` `unknown`, and the site is not compiled |
| `refused-ambiguous-registry` | A prefix two stored registry dumps share is `AE8003` `ambiguous` |
| `refused-block-pack` | A locked block pack whose `families.json` is not a value is `AE8010` `not_a_value` (`R-PACK-2`), placed at its jar, and the run is refused and nothing is written |
| `planned-payload` | Each chest of a row is planned with its family's `default_payload` as its payload (`R-PLAN-62`) |
| `blocking-unlisted-block` | A block the registry dump does not list is `AE5001` `unlisted_block`; the plan is written without cells and blocks |
| `blocking-block-entity` | A block with a block entity, in a site with no block pack, is `AE5001` `block_entity`; the plan is written without cells and blocks |
| `blocking-block-entity-no-payload` | A block with a block entity whose family in a locked block pack gives no `default_payload` is `AE5001` `block_entity`; the plan is written without cells and blocks |
| `blocking-no-block-entity` | A block with no block entity whose family in a locked block pack gives a `default_payload` is `AE5001` `no_block_entity`; the plan is written without cells and blocks |
| `blocking-conflict` | Two elements of two design files, `ceiling.ae` and `floor.ae`, whose boxes meet conflict in each cell they share, so each gets `AE3004` `structure` (`R-LOWER-104`, `R-LOWER-433`); the plan is written with a `conflict` cell for each shared cell and no other cell, and blocks |
| `door-half-cut` | An oak door of two cells, then in the same file an element of air in its upper cell only: the later element takes that cell, so the door would leave its lower half alone and gets `AE5001` `lone_half` (`R-PLAN-70`, `R-PLAN-395`); the plan is written and blocks |
| `adopt-lost-cells` | The element `floor` adopts a floor of stone in place, and `pad`, written after it in the same file, sets four of its cells to grass: `pad` takes them, so `floor` confirms only the 252 cells it keeps and `pad` writes the four (`R-PLAN-33`, `R-PLAN-395`); neither has a finding and the plan does not block |
| `doorway-ground-read` | The `cells` element `cap` sets a cell to stone and the `piece` `alpha`, written after it in the same file, sets it to dirt, which takes it. The `lamp` `delta` reads down that column past dirt: the cell it passed is still passed, so `delta` gets no `AE3003` `unseen_ground` and the plan has no finding (`R-LOWER-87`, `R-PLAN-395`). The site locks `fixture.joins` of the lowering fixtures too, which describes the sides of the fence that `delta` sets without writing them |
| `warning-nothing-written` | An element each of whose cells already holds in the snapshot what it sets is `AE5007` `nothing_written` (`R-PLAN-32`, `R-PLAN-33`, `R-BUILT-3`); the plan is written without cells and does not block |
| `blocking-protected` | An element whose box shares a cell with a `protection` is `AE5001` `protected` (`R-PLAN-47`); the plan is written without cells and blocks, and `.ae/protections.json` lists the protection (`R-PLAN-43`) |
| `blocking-lone-half` | Tall grass, a block two cells tall, in a box three cells tall leaves its top cell a lone half, so the element is `AE5001` `lone_half` (`R-PLAN-63`); the plan is written without cells and blocks |
| `blocking-support-removed` | An element that sets air in the stone under the lower half of an oak door, and not in the door, removes the support of a block the plan does not write, so it is `AE5004` `unwritten_dependent` (`R-PLAN-72`) and keeps its cell (`R-PLAN-73`); the door, cut from the ground, also floats, so the same element is `AE4090` `newly_floating` (`R-PLAN-121`, `R-PLAN-122`); the plan is written with that cell and blocks. `door-and-floor-removed` in the plan directory fixtures removes the door too and gets no finding |
| `planned-floating-build` | An element that sets two stones at y 5 over air builds a component of blocks in the air, which holds no block of anybody else, so it is `AE4091` `built_in_air` (`R-PLAN-120` to `R-PLAN-122`, `R-PLAN-124`) and keeps its cells (`R-PLAN-123`); the floor of the site stands on stone and gets none; the plan is written and does not block |
| `blocking-floating-cut` | An element that sets air in the stone under the grass block that carries tall grass writes no cell of that component, and cuts it from the ground, so it is `AE4090` `newly_floating` as the element that owns the cell touching it (`R-PLAN-121`, `R-PLAN-122`, `R-PLAN-124`), and no block depends on the cell by its `support`, so it is not `AE5004`; the plan is written and blocks |
| `downgrade-floating-cut` | The plan of `blocking-floating-cut` with a `downgrade` block for the element that names `AE4090`: the finding is printed as before but downgraded, so the plan is written and does not block, and `downgrades.json` holds its reason (`R-PLAN-124`, `R-PLAN-380`, `R-PLAN-385`) |
| `blocking-floating-mixed` | The cut of `blocking-floating-cut` with a second element that sets a stone in the air against the tall grass: the one component holds that new stone and the grass block that the cut left, which the design does not own, so it is `AE4090` once, at the element that owns the stone, and not `AE4091` (`R-PLAN-122`, `R-PLAN-124`, `R-PLAN-126`) |
| `planned-own-build-cut-loose` | The one-box floor, applied and recorded in the index, is left standing while the element `floor` now sets air in the whole layer under it. The floor's cells are not written, the index records them under `floor` and the snapshot holds there what the apply left, so the design owns them: `AE4091`, and the plan does not block (`R-PLAN-124`, `R-PLAN-126`) |
| `blocking-renamed-build-cut-loose` | The same world with the element renamed: the plan releases `floor`, whose records own nothing, so the floor left standing is not the design's and it is `AE4090` (`R-PLAN-124`, `R-PLAN-126`) |
| `blocking-replaced-build-cut-loose` | The world of `planned-own-build-cut-loose` with dirt where the design had built stone at `[5, 0, 5]`: the record there names stone, so the dirt is somebody else's, and the floor is `AE4090`, listing that cell alone (`R-PLAN-124`, `R-PLAN-126`, `R-PLAN-127`) |
| `sand-over-pit` | Sand, of the vanilla pack's `falls` family, set over a cell another element sets to air is `AE4160` `falling` (`R-PLAN-160`, `R-PLAN-161`) and keeps its cell (`R-PLAN-166`); the sand stands beside stone on the floor, so it does not float; the plan is written and blocks |
| `sand-over-water` | Sand set over a cell another element sets to water is `AE4160` `falling` (`R-PLAN-160`, `R-PLAN-161`, `R-PLAN-221`) and keeps its cell (`R-PLAN-166`), since the game lets a falling block fall into water; sand set on the stone floor gets none; the water stands on the lowest layer, so nothing floats; the plan is written and blocks |
| `sand-over-grass` | Sand set over a cell another element sets to short grass, which the dump marks replaceable, is `AE4160` `falling` (`R-PLAN-160`, `R-PLAN-161`, `R-PLAN-221`) and keeps its cell (`R-PLAN-166`); sand set on the stone floor gets none; the grass stands on the lowest layer, so nothing floats; the plan is written and blocks |
| `sand-over-pre-trait-liquids` | Sand set over a cell another element sets to water, to lava or to fire is `AE4160` `falling` (`R-PLAN-160`, `R-PLAN-161`, `R-PLAN-220`) and keeps its cell (`R-PLAN-166`) although the dump lists the three without `replaceable`, as a dump fetched before the trait does; sand set on the stone floor gets none; the three stand on the lowest layer, so nothing floats; the plan is written and blocks |
| `log-over-water` | An oak log, of the vanilla pack's `log` role, set over a cell another element sets to water does not fall, so the water holds nothing back and the plan writes it last (`R-WATER-4`, `R-WATER-9`); sand set on the stone floor gets none; the plan is written with no finding and does not block |
| `leaf-far-from-log` | Oak leaves in their default state, not persistent, set 11 and 12 steps from the only log are `AE4161` `decaying` (`R-PLAN-162`, `R-PLAN-163`) and keep their cells (`R-PLAN-166`); a leaf set on the log gets none; the plan is written and blocks |
| `blocking-post-neighbor` | A cobblestone wall, whose vanilla pack family declares the post `up`, set at the east edge of the snapshot's one read chunk has a side the snapshot gives no content, so its element is `AE5270` `unknown_neighbor` (`R-PLAN-307`) and keeps its cell (`R-PLAN-310`) with the `up` the design sets (`R-PLAN-309`); the plan is written and blocks |
| `blocking-post-shape` | An oak fence set on the middle of a straight run of cobblestone wall, in a site on a vanilla pack that declares no `raises_post` for it (`R-NEAR-16`), is a block the post rule cannot read the shape of, so the run's element is `AE5270` `unknown_shape` (`R-PLAN-308`) and keeps its cell (`R-PLAN-310`) with the `up` the design sets (`R-PLAN-309`); the run's other middles, under air, are lowered; the plan is written and blocks |
| `blocking-post-unset-above` | A cobblestone wall set between two walls at `[2, 0, 5]`, lined west and east, under a lowered wall that the design does not set and the snapshot holds, with the cell beside that lowered wall set to air, is next to a write: the game recomputes the lowered wall as an end and raises it, and its shape update then raises the wall below, so the element is `AE5270` `unsettled_neighbor` (`R-PLAN-311`) and keeps its cell (`R-PLAN-310`) with the `up` the rule tells from the snapshot, `false` (`R-PLAN-312`); the base site's wall at `[2, 0, 2]`, under the same course with no write beside it, gets none; the plan is written and blocks |
| `blocking-post-unset-side` | A cobblestone wall set at `[8, 0, 8]`, with an oak stair that the snapshot holds beside it, in the inner left shape that shows its west face sturdy, and another stair behind that one set to air: the game recomputes the stair as a straight one, which shows no sturdy face to the wall, so the stair beside the wall is an unset cell whose faces depend on its state and the element is `AE5270` `unsettled_neighbor` (`R-PLAN-311`), keeping its cell with the `up` the rule tells from the snapshot (`R-PLAN-310`, `R-PLAN-312`); the plan is written and blocks |
| `blocking-post-causes` | Three elements of one plan that break the post rule in three ways, each the one element with the finding: a wall beside an unset stair is `AE5270` `unsettled_neighbor` (`R-PLAN-311`), a wall at the east edge of the snapshot's one read chunk is `unknown_neighbor` (`R-PLAN-307`), and a straight run under an oak fence, which the site's vanilla pack declares no `raises_post` for (`R-NEAR-16`), is `unknown_shape` (`R-PLAN-308`); the plan lists each finding, keeps every cell (`R-PLAN-310`), is written and blocks |
| `blocking-post-gate` | An oak fence gate set on the middle of a straight run of cobblestone wall, in a site whose pack declares fences as raising a post, is still a block the post rule cannot read the shape of, since a gate raises one only while it is closed (`R-NEAR-20`): the run's element is `AE5270` `unknown_shape` (`R-PLAN-308`); the plan is written and blocks |
| `blocking-post-turned-cap` | A wall under a fence that the design sets, with beside the fence an oak stair that the snapshot holds and a write turns: the fence is planned with an arm to the stair's west face, which the turned stair no longer has, so the element of the wall is `AE5270` `unsettled_neighbor` (`R-NEAR-21`, `R-NEAR-23`); the plan is written and blocks |
| `blocking-post-replaced-stair` | A wall under a fence that replaces a stair, which had given the stair beside it its outer shape: that stair turns straight and the fence takes an arm to it that the plan does not give it, so the element of the wall is `AE5270` `unsettled_neighbor` (`R-NEAR-21`, `R-NEAR-23`); the plan is written and blocks |
| `kept-cap-arms` | Two walls under fences that are in place and are not written, whose arms are not what their neighbors give: with no write beside them they keep their arms, so one wall is planned lowered under arms over nothing and the other raised under a fence with no arm between two stones (`R-NEAR-3`); the fences write nothing (`AE5007`) and the plan has no `AE5270` and does not block |
| `blocking-post-kept-stair` | A wall under a fence that no element sets, beside an oak stair that the design sets as it stands and that turns with a second stair the design turns: the first stair is in place and is not written, and the chain to a write runs through it, so the wall's element is `AE5270` `unsettled_neighbor` (`R-NEAR-21`, `R-NEAR-23`); the plan is written and blocks |
| `blocking-post-kept-fence` | A wall under a wall that no element sets, under a fence that the design sets as the snapshot holds it, with stone set on both sides of the fence: the fence is in place and is not written, and the chain to a write runs through it, so the element of the lowest wall is `AE5270` `unsettled_neighbor` (`R-NEAR-21`); the plan is written and blocks |
| `blocking-post-unset-cap` | A straight run of wall under an oak fence that the snapshot holds with no arm and the design does not set, with a fence set on each end of the run beside it: the fence between them gets arms along the wall, so the run's element is `AE5270` `unsettled_neighbor` (`R-NEAR-21`), keeping its cell with the `up` the rule tells from the snapshot, `true` (`R-PLAN-312`); the plan is written and blocks |
| `blocking-post-turned-stair` | A wall beside an oak stair that the snapshot holds in the inner left shape and the design does not set, with the stair behind it set to air: the corner rule over what the plan leaves gives another shape than the stair holds, so it is not settled and the element is `AE5270` `unsettled_neighbor` (`R-NEAR-23`), keeping its cell with the `up` the rule tells from the snapshot, `false` (`R-PLAN-312`); the plan is written and blocks |
| `blocking-post-edge-raised` | A wall at the east edge of the snapshot's one read chunk, under a raised wall that no element sets and that a write beside it lowers: the raised post no longer tells the one below, whose sides can still form a line under its arms, so the element is `AE5270` `unsettled_neighbor` (`R-NEAR-24`), keeping its cell with the `up` the rule tells from the snapshot, `true` (`R-PLAN-312`); the plan is written and blocks |
| `blocking-post-kept-wall` | A wall under a lowered wall that the design sets as the snapshot holds it, under an oak fence gate that the plan writes: the game works out the post of the wall in place again under a shape nothing describes, so the element of the wall under it is `AE5270` `unsettled_neighbor` (`R-NEAR-25`) and the element of the wall in place is `AE5007` `nothing_written` and nothing else; the plan is written and blocks |
| `blocking-undescribed` | Two oak stairs in a site whose packs declare none: the element that writes no shape is `AE5271` `undescribed_state` and the element that writes it has no finding; both cells are planned and the plan is written and blocks (`R-NEAR-10`, `R-NEAR-11`, `R-NEAR-12`, `R-NEAR-14`) |
| `planned-beside-undescribed` | An oak fence set beside an oak stair that the stored snapshot holds and no pack describes: no element sets the stair, so the plan has no finding and writes the fence alone beside it, connected to the stair's sturdy face (`R-NEAR-15`) |
| `condition-seam-open` | A `lane` whose two seam cells nothing owns is `AE4170` `open_seam` once (`R-EXTCOND-8`, `R-EXTCOND-9`) and keeps its cells (`R-EXTCOND-18`), while a `strip` of the same shape, of a kind with no condition, gets none (`R-EXTCOND-6`); the plan is written and blocks, and its identity holds `rule_margin` 1 (`R-EXTCOND-5`, `R-EXTCOND-16`) |
| `condition-seam-met` | A `lane` whose seam cells are owned by a `port`, an element of a listed kind, and set to a listed block by a `cells` element has no finding (`R-EXTCOND-7`, `R-EXTCOND-9`); the plan is written, does not block and holds `rule_margin` 1 (`R-EXTCOND-16`) |
| `condition-seam-in-place` | A `lane` whose seam cells hold the stone that two `port` elements set and the floor holds already is met, though the ports write nothing and are `AE5007` `nothing_written` (`R-EXTCOND-7`, `R-EXTCOND-9`); the plan is written and does not block |
| `condition-seam-outside` | A `lane` that ends in the last column of the bounds has a seam cell outside them, which meets nothing, so it is `AE4170` `open_seam` though the seam cell at its other end is met (`R-EXTCOND-9`); the plan is written and blocks |
| `condition-support-unmet` | A `lamp` on stone that its condition does not list, a `hook` with an oak fence to its north that has no sturdy face, and a `rim` in the last column whose east neighbor the snapshot does not hold are each `AE4171` `unmet_support` (`R-EXTCOND-10` to `R-EXTCOND-14`), and keep their cells (`R-EXTCOND-18`); the plan is written and blocks |
| `condition-support-met` | A `lamp` two cells tall on a listed bedrock block, whose upper cell leans on the lower of the same element, a `hook` with stone to its north, whose south face is sturdy, and a `rim` beside a listed block have no finding (`R-EXTCOND-10`, `R-EXTCOND-11`, `R-EXTCOND-13`); the plan is written, does not block and holds `rule_margin` 1 (`R-EXTCOND-16`) |
| `condition-held` | A `lamp` whose cell a `protection` covers is `AE5001` `protected`, and the plan holds it out, so it gets no `AE4171` (`R-EXTCOND-17`); the plan is written and blocks, and `.ae/protections.json` lists the protection |
| `downgrade-seam-open` | The site of `condition-seam-open` with a `downgrade` block for the `lane` that names `AE4170`: the finding is printed as before but downgraded, so the plan is written and does not block, and its `downgrades.json` holds the finding's code, cause and element and the block's reason with its escapes undone (`R-PLAN-380`, `R-PLAN-381`, `R-PLAN-383` to `R-PLAN-385`) |
| `downgrade-not-raised` | The site of `condition-seam-met` with a `downgrade` block for the `lane` and one for a `cells` element, neither of whose codes the plan raises: each is `AE5470` `not_raised` at its code, a warning, so the plan is written, does not block and has no `downgrades.json` (`R-PLAN-381` to `R-PLAN-383`) |
| `downgrade-support-partial` | The site of `condition-support-unmet` with `downgrade` blocks for two of its three `AE4171` elements and one for the third that names `AE4170`, which is `AE5470` `not_raised`: the third's finding is not downgraded, so the plan is written and blocks, and `downgrades.json` lists the two downgraded findings in order of element (`R-PLAN-380` to `R-PLAN-385`) |
| `span-carried` | A `deck` that lies on the stone floor has a span over part of it, and a `bridge` that names it in `carries` carries the whole span, so there is no finding (`R-CARRY-6`); the plan is written, does not block and its identity holds no `rule_margin` |
| `span-uncarried` | The site of `span-carried` without the `bridge`: the `deck` is `AE4173` `uncarried` with the span's label in the message, though the cells under the span are solid stone (`R-CARRY-7`, `R-CARRY-10`); the plan is written and blocks |
| `span-shared` | The site of `span-carried` with a copy of the `bridge` after it in the same file: each is `AE4175` `shared_stretch` with the other and the `deck` in the message, a warning, so the plan is written and does not block (`R-CARRY-12` to `R-CARRY-14`) |
| `downgrade-span` | The site of `span-uncarried` with a second span, whose label is another, and a `downgrade` block for the `deck` that names `AE4173`: both findings are printed as before but downgraded, so the plan is written and does not block, and `downgrades.json` has one entry for the element and the code (`R-CARRY-11`, `R-PLAN-380` to `R-PLAN-385`) |
| `rule-fires` | A `slab` with stone one step east of its box, where its rule `east` looks, is `AE4360` `failed` once, placed at the element, with the message `fixture.rules/east: stone to the east`; the `slab` beside it, and two `plain` elements side by side, whose kind has no rule, get none (`R-PLAN-340`, `R-PLAN-342`, `R-EXTRULE-6`, `R-PLAN-346`); the plan is written and blocks, and its identity holds `rule_margin` 3 |
| `rule-two-elements` | Three slabs in a row, of which the first two fail: the findings are in the order of `R-LANG-2` and then of their messages, not of the calls, which go by element name, and not of the order a rule returned its texts in (`R-PLAN-340`, `R-PLAN-343`); the plan is written and blocks |
| `rule-margin-3` | A rule registered with margin 3 reads the cell three steps east of a slab and finds stone, so the slab is `AE4360` `failed` for each of its two texts; the identity of the plan holds `rule_margin` 3, the largest margin of a rule the component registered (`R-PLAN-341`, `R-PLAN-342`, `R-PLAN-125`, `R-PLAN-345`); the plan is written and blocks |
| `rule-throws` | A rule that throws an `IllegalStateException` aborts the compile with no plan: an engine fault, exit status 3 (`R-PLAN-344`) |
| `rule-reads-outside` | A rule that reads the cell two steps from its element, with a margin of 1, makes the view throw an `IllegalArgumentException`, which aborts the compile with no plan: an engine fault, exit status 3 (`R-PLAN-341`, `R-PLAN-344`) |
| `rule-pass` | A slab with air on both sides, whose rules return empty lists, has no finding: the plan is written, does not block and holds only the `rule_margin` 3 of the rules (`R-PLAN-348`, `R-PLAN-125`, `R-PLAN-345`) |
| `rule-held` | A slab with a protection over its cells is `AE5001` `protected` and held out, so its rules are not called and it gets no `AE4360`, though stone stands beside it (`R-PLAN-347`); the plan is written and blocks, and `.ae/protections.json` lists the protection |
| `rule-claimed` | A `latch` whose scoped role meets the active claim of another is `AE5001` `claimed` and held out, and its rule, which throws, is not called: the rules run once, on the pass that holds it, so the plan is written and blocks and does not end in an engine fault; two `tally` elements are each passed to their counting rule once (`R-PLAN-340`, `R-PLAN-347`, `R-INDEX-181`) |
| `rule-margin-unused` | A site whose only element is of a kind with no rule, with no `slab`, holds `rule_margin` 3 all the same, the largest margin of the rules the component registered (`R-PLAN-345`, `R-PLAN-125`); the plan is written and does not block |
| `report-written` | Two shelves whose two contributors each write a report file: `reports/reports.outline.json` and `reports/reports.summary.json` are one canonical JSON object each, keyed by element name, with the keys of every object in code point order. The shelf under a protection is held out and in neither file, a `plain` whose kind has no contributor is in neither, and the plan blocks and still has both files (`R-LOWER-330`, `R-LOWER-331`, `R-LOWER-332`, `R-LOWER-333`, `R-LOWER-335`, `R-LOWER-340`) |
| `report-key-order` | A contributor whose map is built by `Map.ofEntries`, whose order changes from run to run, gets its keys written in code point order, in the object and in the one inside it (`R-LOWER-333`) |
| `report-absent` | A site whose only element is of a kind with no contributor has no `reports/` directory and the plan id it has without contributors (`R-LOWER-334`) |
| `report-in-plan-id` | The manifest lists the report files with the fingerprint of their bytes, so the plan id covers them (`R-LOWER-335`, `R-PLAN-6`, `R-PLAN-7`, `R-PLAN-9`) |
| `report-throws` | A contributor that throws an `IllegalStateException` aborts the compile with no plan: an engine fault, exit status 3 (`R-LOWER-336`, `R-LOWER-337`) |
| `report-too-large` | A report that makes its file larger than 1 MiB aborts the compile with no plan: an engine fault, exit status 3 (`R-LOWER-339`) |
| `report-replaced-water` | A `pier` of stone over the edge of a pool, whose contributor reads the replaced cells, counts five cells that hold water in `reports/piers.water.json`, four of water and a waterlogged fence, and not the dry fence beside it: the water, the fences and the air it writes are replaced, and its cells that hold stone already are not (`R-REPORT-9`, `R-REPORT-10`, `R-REPORT-11`, `R-REPORT-13`) |
| `report-replaced-none` | A `pier` on the bank beside the same water replaces none, and its report counts no cell (`R-REPORT-10`, `R-REPORT-11`, `R-REPORT-12`) |
| `blocking-support-replaced` | The site of `blocking-support-removed` with an element that sets dirt in the stone instead of air: replacing the support of a block the plan does not write is `AE5004` `unwritten_dependent` as removing it is (`R-PLAN-72`); the plan is written and blocks |
| `blocking-support-removed-adopted` | The site of `blocking-support-removed` with an element that adopts the door in place: a `confirm` cell is not written, so the element under it is still `AE5004` `unwritten_dependent` (`R-PLAN-72`); the door floats, and the element that adopts it owns it, so no block of anybody else is cut loose and that element is `AE4091` `built_in_air` (`R-PLAN-122`, `R-PLAN-124`, `R-PLAN-126`); the plan is written and blocks for `AE5004` alone |
| `blocking-lone-half-removed` | Air in the upper cell of the snapshot's oak door and not in its lower cell would leave the lower half beside air, so the element is `AE5001` `lone_half` (`R-PLAN-70`, `R-PLAN-71`); the plan is written without cells and blocks |
| `blocking-cells-invalid-state` | A cells element whose `properties` member names a property its block lacks, `colour` on an oak door, is `AE5001` `invalid_state` (`R-PLAN-394`); the plan is written without cells and blocks |
| `blocking-lone-half-properties` | An oak door given `properties` in a box three cells tall is still `AE5001` `lone_half` (`R-PLAN-63`, `R-PLAN-394`); the plan is written without cells and blocks |
| `blocking-lone-half-shifted` | Tall grass over the upper half of the snapshot's tall grass and the air above it would put a lower half above the old lower half, which stays, so the element is `AE5001` `lone_half` (`R-PLAN-70`, `R-PLAN-71`); the plan is written without cells and blocks |
| `planned-adopted-unchanged` | The element of `warning-nothing-written` with `adopt = "in_place"` adopts every one of its cells and gets no finding (`R-PLAN-54`); the plan is written and does not block |
| `blocking-unknown-content` | An element in a chunk the snapshot did not read is `AE5001` `unknown_content`; the plan is written without cells and blocks |
| `blocking-other-dimension` | A stored snapshot of another dimension than the site's is `AE8003` `other_dimension`; the plan is written without cells and blocks |
| `planned-released` | An element that sets cells the ownership index holds for elements the site no longer has has no finding, since the plan names those elements in its manifest's `releases` (`R-INDEX-190`); the plan is written and does not block, and the receipts and the index are left as they were |
| `planned-released-extension` | An extension element, a `pillar` of the lowering fixtures' base site, that sets a cell the ownership index holds for elements the site no longer has has no finding either; the plan releases them whatever kind of element takes their cells (`R-INDEX-190`) |
| `planned-data-file` | A `reader` element of the lowering fixtures' base site names a data file, so the plan lists it in `data_files` and its model hash covers the file's bytes; an unnamed raw file is in neither (`R-LANG-130`, `R-LOWER-372`, `R-LOWER-296`). The other cases that use the base site name no data file, so their manifests have no `data_files` and their plan ids are those they had before the member type existed |
| `planned-data-file-changed` | The same design and cells over a changed data file that a member names: the plan id differs from `planned-data-file`'s (`R-LANG-130`, `R-LOWER-296`) |
| `planned-data-file-unnamed` | The same design over changed and added files that no member names: the plan id is `planned-data-file`'s (`R-LANG-130`, `R-LOWER-372`) |
| `planned-data-file-library` | The site's element names a locked library's file by the library's id, so `data_files` lists it at its path inside the library's directory and the model hash covers its bytes (`R-LIBFILE-1`, `R-LIBFILE-4`) |
| `refused-kit-library` | A kit with findings in a locked library, named by the site's element: the findings are placed in the library's file, and the member has `AE2340` `unreadable_kit` (`R-LIBFILE-5`) |
| `planned-solved-over-file` | An element of the component `fixture.looks` names a raw data file `look` and a solved file whose payload starts with that file's digest. Its lowerer compares the two with `dataFileDigest` and no hash of its own, and they agree, so the plan is written and does not block (`R-DIGEST-20`, `R-DIGEST-23`) |
| `refused-solved-over-file` | The same site with one byte of the `look` file changed: the lowerer refuses with `stale_solution`, so the element is `AE3005` `stale`, the run is refused and nothing is written (`R-DIGEST-20`) |
| `planned-kit` | A kit without a finding that a `reader` element names is planned as any data file is, and a kit with findings that no member names is not read (`R-KIT-22`) |
| `refused-kit` | A kit with findings that two elements name: the run is refused with the kit's findings, each once and in the kit, and `AE2340` `unreadable_kit` at each member that names it (`R-KIT-22`, `R-KIT-23`) |
| `refused-kit-unbound` | A finding of binding stops the compile before the kits are read (`R-KIT-24`) |
| `planned-claim` | A `piece` element of the lowering fixtures' base site whose scoped overlay under `shapes:glaze` sets a cell where the index fixture `merged-claim` holds a live record of an element the site no longer has under `core:base` has no finding: the claim retains the record of another role (`R-INDEX-180`) and the plan releases the element (`R-INDEX-190`); the plan is written with its write cell and does not block |
| `planned-released-claim` | The same element, at a cell where the index also holds a live record of a removed element under `shapes:glaze`, the claim's own role, has no finding either: both elements are released (`R-INDEX-190`, `R-INDEX-180`), so the plan is written and does not block |
| `blocking-claimed` | A scoped surface under `shapes:surface` at that cell, which holds the active claim of `shapes:glaze`, is `AE5001` `claimed`, since the claim retains the records of both other roles (`R-INDEX-179`, `R-INDEX-181`) and the element that holds the active claim, `paint`, is one the site still has (a `cells` element the case's `site/` adds), so the plan does not release it; the plan is written without cells and blocks |
| `blocking-claimed-merge` | The case `blocking-claimed` with the component `fixture.merges` of the lowering fixtures and the `lap` elements `ant` and `bee`, whose fence overlays share a cell. The claimed element makes the plan compose a second time, and that composition merges the overlays as the first does (`R-LOWER-350` to `R-LOWER-352`), so the plan has no `AE3004` |
| `planned-released-claimed` | The same claim in a site that has neither `paint` nor `doorway`: the plan releases `paint`, whose record is the cell's active claim, so it is no second claim (`R-INDEX-181`, `R-INDEX-190`); the plan is written with its write cell and does not block |
| `refused-receipt-store` | A receipt store the reader refuses is `AE6008`, named in words by what is wrong with it; the run is refused and nothing is written (`R-INDEX-72`) |
| `refused-index` | An index whose chunk file of the floor's chunk is not the file the manifest fingerprints is the `AE5003` finding of the partial read; the run is refused and nothing is written (`R-INDEX-73`) |
| `usage-missing-option` | A plan without one of its two options |
| `usage-invalid-value` | A digest prefix that is not lowercase hexadecimal digits |
| `usage-repeated-option` | An option given twice |
| `usage-unknown-option` | An option the command does not take |
| `planned-staged` | `--stage 100` splits the 256 one-cell units of the one-box floor into stages of 100, 100 and 56 cells, and the plan id names the `stages.json` that records it (`R-PLAN-280`, `R-PLAN-284`, `R-PLAN-286`, `R-PLAN-287`) |
| `planned-staged-max` | `--stage 2000000`, the most cells a transaction holds, is accepted, and the option may come before the others (`R-PLAN-287`, `R-PLAN-290`) |
| `planned-staged-units` | The units of a door and the stone under it, 3 cells, and of a pillar of 2, with `--stage 4`: the pillar goes whole to the second stage, where a split by cell position would cut its unit (`R-PLAN-284`, `R-PLAN-286`). The `site/` adds the pillar to the door site |
| `blocking-staged` | A plan that blocks is split all the same, into the stages of the units of the elements that get cells (`R-PLAN-280`). The `site/` adds an element with an unlisted block to the one-box site |
| `refused-stage-unit-cells` | A unit of 2 cells with `--stage 1` fits no stage: `AE5260` `unit_cells`, named by the number, placed nowhere, and the run writes no plan and leaves the protections file as it was (`R-PLAN-288`) |
| `usage-stage-twice` | `--stage` given twice (`R-PLAN-287`) |
| `usage-stage-no-value` | `--stage` with no number after it (`R-PLAN-287`) |
| `usage-stage-zero` | `--stage 0` (`R-PLAN-290`) |
| `usage-stage-leading-zero` | `--stage 05` (`R-PLAN-290`) |
| `usage-stage-too-large` | `--stage 2000001` (`R-PLAN-290`) |
| `planned-after-release-empty` | The adopting site against `merged-index-only` has only tombstones for absent floor and tuft: both release fields are omitted, and the plan is byte-identical to `adopt-all-in-place`, p-fc7110c982cd8fce (`R-INDEX-190`, `R-INDEX-191`, `R-PLAN-9`, `R-PLAN-270`, `R-PLAN-272`) |
| `planned-table-only-empty` | The no-element design against `unmerged` retains the element table but has no live record and no releases, cells, units or findings; its identity equals the no-index control (`R-INDEX-11`, `R-INDEX-190`, `R-PLAN-9`) |
| `planned-no-index-empty` | The same no-element design without an index or receipts is the identity control for `planned-table-only-empty` (`R-INDEX-190`, `R-PLAN-9`) |
| `planned-co-owner-only-release` | Gone holds only co-ownership of keeper's live far record and is selected through 2 despite no planned cells or readable snapshot coverage at that position (`R-INDEX-190`, `R-INDEX-191`, `R-PLAN-270`, `R-PLAN-272`) |
| `planned-co-owner-after-release-empty` | The unchanged keeper-only design after release omits both fields because gone holds only tombstones, with no cells, units or findings (`R-INDEX-190`, `R-INDEX-191`, `R-PLAN-9`) |
| `planned-co-owner-returned` | A newly compiled design containing returned gone does not release it; the original IDs persist, and gone has only a live co-owner record since 4 (`R-INDEX-11`, `R-INDEX-187`, `R-INDEX-190`, `R-PLAN-271`) |
| `planned-co-owner-removed-again` | A new removal of the returned co-owner captures exactly gone through 4, with a different plan ID from the stale release through 2 (`R-INDEX-187`, `R-INDEX-190`, `R-INDEX-191`, `R-PLAN-9`, `R-PLAN-272`) |
| `release-dimension-isolated` | Only an Overworld tombstone and a live Nether gone record at captured receipt 2: neither release field, no cells or units (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-live` | An additional live Overworld gone record at [33,0,0], outside snapshot/planned-cell coverage: releases [gone] through 2 with no cells or units (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-replanned` | After Overworld release receipt 3, the Nether gone record remains live: neither release field and exactly the isolated empty plan identity (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-nether` | The equivalent Nether site and matching Nether snapshot select gone through 3 from the still-live Nether record (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-mixed-selected` | At receipt 2, present keeper confirms one stone. Absent far owner live and coowner-only coowner qualify; tombstone, table-only table, and Nether-only elsewhere do not. Canonical releases exactly [coowner,live] through 2 (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-corrupt-nether` | A corrupt manifest-listed Nether chunk remains unread by Overworld planning; the empty plan is published and all index/receipt bytes stay unchanged (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-missing-nether` | A missing manifest-listed Nether chunk remains unread by Overworld planning; the empty plan is published and all index/receipt bytes stay unchanged (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-corrupt-overworld` | A corrupt manifest-listed Overworld far chunk outside snapshot/planned-cell coverage refuses AE5003 fingerprint_mismatch, exits 1, publishes no plan, and changes no index/receipt bytes (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
| `release-dimension-missing-overworld` | A missing manifest-listed Overworld far chunk outside snapshot/planned-cell coverage refuses AE5003 fingerprint_mismatch, exits 1, publishes no plan, and changes no index/receipt bytes (`R-INDEX-190`, `R-INDEX-191`, `R-INDEX-73`, `R-INDEX-90`) |
