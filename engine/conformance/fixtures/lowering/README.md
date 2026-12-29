# Lowering fixtures

These conformance fixtures cover lowering. Each case is a site that `ae plan`
plans, the forms each of its extension elements lowers to, and the outcome of planning it. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

`base/` is what every case shares:

- `base/site/` is a site directory: `site.ae`, an `ae.lock` that locks the component
  `fixture.shapes`, its jar at `.ae/components/<digest>.jar`, the stored snapshot of the plan
  directory case `one-box` at `.ae/snapshots/`, and at `.ae/registry/` a stored registry dump of
  canonical JSON named by its digest, which is `one-box`'s with the mod `fixture` and the blocks
  `minecraft:oak_stairs`, `minecraft:oak_log`, `minecraft:oak_fence`, `minecraft:rail`,
  `fixture:dial` and `fixture:vane` added, so that the stamp cases have directional properties to
  turn;
- `base/kinds.txt` is the element kinds `fixture.shapes`, `fixture.merges` and `fixture.composed`
  register, written as a language fixture case's `kinds.txt` writes them, though the base site
  locks only `fixture.shapes`: the `merge` cases lock `fixture.merges` too, and the `composed`
  cases `fixture.composed`;
- `base/reads.txt` is the features and reads those kinds declare, one per
  line, as one of `<kind> feature <name> <type>`, `<kind> read <member> feature <name>`,
  `<kind> read <member> facet <role>` and `<kind> read <member> composed <role>`, where a type is
  `box`, `integer` or `resource_id`;
- `base/roles.txt` is the roles it registers, one per line, as the role's name, the `text()` of
  its spatial class and its scoped flag, `true` or `false`, in code point order of the names;
- `base/sources/fixture.shapes/` is the Java source of the classes in the jar, which no plan reads,
  `base/sources/fixture.merges/` is that of the jar the `merge` cases lock, and
  `base/sources/fixture.composed/` is that of the jar the `composed` cases lock.
  `base/sources/fixture.follows/` and `base/sources/fixture.joins/` are those of two block packs
  that say how the stairs, the rail and the fence follow their neighbors, so that a case that sets
  them without their sides or shape is not stopped for an undescribed block. `fixture.follows`
  gives the stairs and the rail a rule that no case's blocks meet, so each keeps the default shape,
  and `fixture.joins` lists the fence's sides under `merge`. A case locks the packs it needs in its
  own `ae.lock`, and holds their jars at `site/.ae/components/`.

A case is a directory beside `base/` that holds:

- `site/`, whose files are laid over `base/site/` to make the case's site: a file of the same path
  replaces the base's, and every other file is added;
- `lowered.txt`, the forms each extension element's lowerer gives, in the order the engine lowers
  the elements, which is empty when no lowerer is called;
- the outcome, which is one of three:
  - a published plan: `plan.txt`, with `findings.txt` when the plan has findings;
  - a refusal: `findings.txt` alone;
  - a thrown exception: `thrown.txt`, each line the binary name of a throwable in the chain of
    causes, the thrown one first.

Other files a case's site holds, such as `load-refused`'s own lock and jar, replace or add to the
base's like any other. A jar's source is then under the case's `sources/`.

## Formats

A content is written as its block, with its properties after it in code point order of their
names when it has any: `minecraft:grass_block[snowy=true]`. A box is its two corners' x, y and z,
`min` first. A list of blocks is `-` when it is empty, and otherwise its blocks in its order,
joined by commas. An anchor holds no space, and is one of these:

| Anchor | Means |
|---|---|
| `at(<x>,<y>,<z>)` | An `Anchor.At` of the position |
| `named(<element>,<mark>)` | An `Anchor.Named` of the element and the mark |
| `ground(<anchor>,<block>,...)` | An `Anchor.GroundBelow` whose `from` is the anchor and whose `passes` are the blocks after it, in their order |

Each line of `lowered.txt` starts with an element's name, and is one of these:

| Line | Means |
|---|---|
| `<element> <index> solid <box> <role> <part>` | The form of the index is a `Solid` |
| `<element> <index> guarded <box> <blocks> <role> <part>` | The form of the index is a `GuardedSolid` of the box over the blocks, which gives the part |
| `<element> <index> clear <box>` | The form of the index is a `Clear` |
| `<element> <index> cell <x> <y> <z> <role> <part>` | The form of the index is a `Cells`, which gives the part to the cell at that position |
| `<element> <index> mark <name> <anchor>` | The form of the index is a `Mark` of the name at the anchor |
| `<element> <index> stamp <anchor> <turns> <x> <y> <z> <role> <part>` | The form of the index is a `Stamp` whose origin is the anchor and whose `turns` is the integer, which gives the part at that offset |
| `<element> <index> sweep <anchor>;<anchor>;... <across> <up> <role> <part>` | The form of the index is a `Sweep` whose path is the anchors, which holds a section of that `across`, `up` and part |
| `<element> <index> slot <anchor>;<anchor>;... <name> <across> <up> <every>` | The form of the index is a `Sweep` whose path is the anchors, which holds a `Slot` of that name, `across`, `up` and `every` |
| `<element> <index> columns <box> <blocks> <role> <part>` | The form of the index is a `Columns` of the box, whose passes are the blocks, which gives the part |
| `<element> <index> removal <box> <blocks>` | The form of the index is a `Removal` of the box and the blocks |
| `<element> <index> feature <name> <type> <value>` | The form of the index is a `Form.Feature` of the name, whose value is of the type: a box, an integer, or a resource id written as its characters |
| `<element> <index> null` | The list holds null at the index, and the element has no later form |
| `<element> part <x> <y> <z> <role> <part>` | The part lowerer of a part kind gives the part at that offset |
| `<element> refused` | The lowerer throws a `LoweringRefusal` |
| `<element> none` | The lowerer gives an empty list, or a part lowerer an empty map |
| `<element> null` | The lowerer returns null |
| `<element> throws unchecked <binary name>` | The lowerer throws an unchecked exception of that class |
| `<element> throws error <binary name>` | The lowerer throws an error of that class |
| `<element> throws checked <binary name>` | The lowerer throws a checked exception of that class |

A `<role>` is the role's name, the `text()` of its spatial class and its scoped flag, and a
`<part>` is the part's tag and content, then `firm` or `yielding` when the part has a firmness.
A section of more than one cell writes its `<up>` as `<up>..<toUp>`. The keys and braces of a
`Sweep` have no line, so what they set is in `plan.txt` alone.
An element's lines are together, its forms in index order. A `Cells` or a `Stamp` of more than one
part has a line for each, every line of a `Stamp` with the same origin and turns, in order of the
positions or offsets from the bottom up, by y, then z, then x. A `Sweep` of more than one section
has a line for each, every line with the same path, in the order of its profile, and then a `slot`
line with that path for each of its slots, in their order, so a `Sweep` with no section has only
`slot` lines. An element of a part kind has only `part` lines, or one of the lines below them in
the table, and its `part` lines are in order of the offsets from the bottom up, by y, then z, then
x. An element that throws, or whose forms hold null, is the last element of the file, since the
plan ends there. An element whose output is invalid is not: it gets the cause
of the rule it breaks (`R-LOWER-34`), and the elements after it are lowered.

Each line of `plan.txt` is one of these, the `element` lines first, then the `role` lines, then
the `data` lines, then the `write` and `clear` lines, together from the bottom up, then the
`conflict` lines:

| Line | Means |
|---|---|
| `element <name>` | The manifest's `elements` holds the name, in that order |
| `role <name> <class> <scoped>` | The manifest's `roles` has a member for the role, in that order |
| `data <path>` | The manifest's `data_files` holds the path, such as `data/tablet.txt`, in that order (`R-LOWER-372`) |
| `write <x> <y> <z> <to> <from> <element> <role>` | The plan has a `write` cell at the position, from the bottom up, whose owner is the element under the role, both `-` when the cell has no owner, and which has no `co_owners` |
| `write <x> <y> <z> <to> <from> <element> <role> <co-owner>...` | The same, for a `write` cell whose `co_owners` is an array of the one or more names `<co-owner>`, in the order they follow the role (`R-LOWER-106`) |
| `clear <x> <y> <z> <from> <element> <role>` | The plan has a `clear` cell at the position, from the bottom up, a cell planned to air (`R-PLAN-260`), whose owner is the element under the role, both `-` when the cell has no owner |
| `conflict <x> <y> <z> <element> <element>...` | The plan has a `conflict` cell at the position, from the bottom up, whose `elements` are the names given, in that order |

A plan has no `confirm` cell in these cases. Its `blocking` is true exactly when the case has
`findings.txt`.

Each line of `findings.txt` is a finding: its code, its cause, the path of its place, the place's
line and column as `<line>:<column>`, or `-` for a whole file, and its named part, separated by
single spaces, in the order of `R-LANG-2`, or of `R-COMP-49` for a load's.

A published plan's case may also hold `messages.txt`, each line the message of a finding, in the
order of `findings.txt`.

## The jar

`fixture.kits` is the jar of the `kit-` cases, laid out as `fixture.shapes` is below:
`component.json` at API level `0.5.24`, and the classes of `base/sources/fixture.kits/`. It
registers the role `kits:shell`, the kinds `wall`, `curve`, `truss`, `stamp` and `ask`, the part
kind `peg`, and a rule and a report contributor for `ask`. Every kind has a kit member, and what it
builds comes from the kit a design names: a `wall` sweeps the kit's first section along a straight
leg, a `curve` does so along a corner with a key at each station, a `truss` lays the kit's brace
between two chords, a `stamp` places the kit's first part and a `peg` does so at the points of a
`wall`'s slot. An `ask` asks its kit every question `Asks` lists and throws when an answer is not
the one `asked.aekit` should give.

`fixture.shapes` is the jar of stored entries `component.json`, then the classes `Shapes$Kind`,
`Shapes` and `Shapes$Fitting` of the package `fixture.shapes`, each dated 1980-01-01 00:00, as the
components fixtures lay a jar out. Each class entry is the output of
`javac --release 25 -g:none` for the source under `base/sources/`, compiled against the classes of
`org.assemblyengine.extension.api`. `fixture.roles`, the jar of `load-refused`, is laid out the
same way from the case's own `sources/`. The test build materializes these jars from their sources.

`unsettled-unread` locks its own `fixture.shapes` jar, with only the three kinds that case uses.
Its `shadow` returns a fixed cell without reading its supplied facet. Its jar is laid out and
rebuilt the same way from the case's `sources/`.

`fixture.merges` is the jar of the cases `merge` and `merge-conflicts`, laid out the same way:
`component.json`, the classes `Merges$Lap` and `Merges`, and `families.json`, the block pack data
of the component. It registers the roles `merges:overlay` and `merges:glaze`, an overlay under a
scoped role, and the kind `lap`, and its `families.json` declares the `merge` of
`minecraft:oak_fence` (`east`, `north`, `south`, `waterlogged`, `west`, so every property of the
fence), `minecraft:grass_block` (`snowy`) and `minecraft:oak_stairs` (`waterlogged`), each with an
empty mask, since a masked property is the game's and cannot also be merged (`R-PACK-150`). A
`lap` element is one `Solid` of its `at`, whose part is of the block `block` with the tag `lap`,
under `merges:overlay` for a `role` of 0 and `merges:glaze` for any other, and with the properties
that the bits of its `sets` set to `true`: 1 `north`, 2 `east`, 4 `south`, 8 `west`, 16
`waterlogged` and 32 `snowy`, and with `facing` at `south` for 64 and `half` at `top` for 128. The
jar of `merge-refused` is `fixture.chests`, a component that registers nothing, laid out the same
way on the entry class of the plan directory case `chest-payload`, with a `families.json` whose
three families break `R-LOWER-355` to `R-LOWER-357`. Verify those refusals from the
families' declarations and the case's registry dump. The class entries are immaterial
to those rules.

`fixture.composed` is the jar of the `composed` cases, laid out the same way: `component.json`,
the classes `Composed$Echo`, `Composed$Slab` and `Composed`, and a `families.json` that declares
the `merge` of `minecraft:oak_fence` as `fixture.merges` does. Its `component.json` has the API
level `0.5.0`, since it calls `Element.composedFacet`, which level `0.1.7` added. It registers the
roles `composed:body`, `composed:shell`, an envelope, and `composed:overlay`, and the kinds `slab`
and `echo`. A `slab`
element is one `Solid` of its `at` of the block `block`, tagged `slab`, under `composed:body` for a
`role` of 0, `composed:shell` for 1 and `composed:overlay` for 2, and a refusal for any other, with
the properties that the bits of its `sets` set to `true`: 1 `north`, 2 `east`, 4 `south` and 8
`west`. An `echo` element reads the composed facets of `composed:shell` and `composed:overlay` of
the element its `on` names. For each cell of its `at` box that the shell facet holds it gives one
`Solid` of the cell above, tagged `echo`, under `composed:body` with the facet's content, and for
each that the overlay facet holds the same under `composed:overlay`. When both facets are empty it
gives one `Solid` of `minecraft:bedrock`, tagged `empty`, under `composed:body` in the cell above
the top corner of `at`. It probes `R-READ-20`, `R-READ-21`, `R-READ-22`, `R-READ-32` and
`R-READ-35` while lowering, with the throws of a null, a role and a member it does not read, and
the cells and bounds of a facet that is full and one that is empty. The conformance test
runs the component. Use `lowered.txt` to trace phases, lowering order and the effects
of the forms independently of the component.

`fixture.blocks` is the jar of the case `bad-blocks`, laid out the same way: `component.json` at
API level `0.5.25`, which a brace's joints need, and the classes `Blocks$Probe`, `Blocks$Peg` and
`Blocks` of the case's `sources/`. It registers the role `blocks:body`, the kind `probe` and the
part kind `peg`. The `fault` of an element picks the block of its part: 0 `minecraft:stone`; 1 an id
with brackets, `minecraft:stone[bad]`; 2 an id of 257 characters; 3 `minecraft:stone` with a
property named `Bad Name`; and 4 `minecraft:stone` with the value `TOP` for the property `half`. A
`probe` gives the part through the form its `way` picks, at the cell of `at`: 0 a `Solid`, 1 a
`Cells`, 2 a `Stamp`, 3 the profile of a `Sweep`, 4 a key of a `Sweep`, 5 a brace, 6 the joints of
a brace whose line is of stone, 7 a `Columns`, 8 a `GuardedSolid` over air, and 9 a `Sweep` two
cells long with the slot `posts`. A `peg` gives the part at each point of its slot.

`fixture.masks` is the jar of the case `masked`, laid out the same way: `component.json`, the class
`Entry`, which registers nothing, and a `families.json` that gives `minecraft:air` and
`minecraft:stone` a mask with no property or payload tag, each listing the other under
`transition`. The stored snapshot of the lowering cases holds only stone, air, bedrock and a chest
inside the bounds, so a pair of blocks that the mask joins is the one way a case can set a cell
that differs from the snapshot's and is still in place. Look up the masks in the locked
jars' `families.json` to judge whether a cell is in place.

A `piece` element is one `Solid` of its `at`, whose part is of the block `block` with the tag
`piece`, under the role its `role` picks: 0 `shapes:body`, 1 `shapes:surface`, 2 `shapes:overlay`,
3 `shapes:envelope`, 4 `shapes:earth` and `firm`, 5 `shapes:earth` and `yielding`, and 6
`shapes:glaze`, an overlay under a scoped role. The `shapes:surface` role is scoped too. The cases
of composition across elements are made of them.

A `track` element is one `Sweep` along the corners `start.min`, `bend.min` and `end.min`, with one
section of dirt on the path, tagged `rail`, and one slot named `posts` of its `across`, `up` and
`every`. A `twin` element gives two slots named `posts` and no section, in one sweep when its
`mode` is 0 and in two otherwise. `bollard` is the part kind, whose part lowerer is the class
`Shapes$Fitting`. By its `mode` it gives: 0, the block `block` at offset (0, 0, 0) and
`minecraft:oak_stairs[facing=east]` at (1, 0, 0), both tagged `bollard`; 1, null; 2, a part of
`shapes:body` scoped; 3, a refusal; and any other, an empty map.

The class `Shapes` probes the lowering and read behavior that
its own calls can see: `R-LOWER-15` in `register`, `R-LOWER-19`, `R-LOWER-26` and `R-LOWER-27`
while lowering `pillar` elements, `R-READ-7` to `R-READ-9` and `R-READ-17` to `R-READ-22` while
lowering `statue` elements, `R-READ-8` while lowering `shadow` elements, `R-LOWER-19`,
`R-LOWER-26` and `R-READ-8` for the members `on` and `slot` while lowering `bollard` elements, and
`R-LOWER-170`, `R-LOWER-171`, `R-READ-13` and `R-READ-14` in each lowerer. For the last four it
holds the names of the elements the cases lower, in the order the engine lowers them in each case,
so a new element a case lowers needs a place in that list. A broken rule throws an
`IllegalStateException`, which ends the plan, so a case that expects a plan or a refusal fails in
the conformance test. The callback itself verifies these rules. Every kind it
registers follows the component registration rules, so the load of `base/site/` has no
finding; the components fixtures show each registration that rule refuses.

A `reader` element is one `Solid` of its `at` under the role `shapes:body`, tagged `reader`, whose
block the first byte of its data file `data` picks: `a` is `minecraft:stone`, `b` is
`minecraft:dirt`, and any other byte is `minecraft:bedrock`. An empty file is refused. It
probes `R-LOWER-26`, `R-LOWER-290` to `R-LOWER-293` while lowering: `dataFile` of a box member and
of a member the kind does not declare throws an `IllegalArgumentException`, `box` of the data
member does too, `dataFile(null)` throws a `NullPointerException`, a read from one buffer moves no
other, and a buffer starts with every byte of the file left. For `R-LOWER-372`, trace the
file paths from the designs to the `data` lines. For `R-LOWER-374`, `R-LOWER-296` and
`R-LOWER-297`, run
`./gradlew :engine:test --tests '*DataFileTest' --tests '*PlanReaderTest'`. The plan fixtures
`planned-data-file`, `planned-data-file-changed` and `planned-data-file-unnamed` show
`R-LOWER-296` in their plan ids. The jar's `component.json` has
the API level `0.5.0`, since it calls `Element.dataFile`, which level `0.1.6` added.

The kinds `bridge` and `pit` name an element for an `Anchor.Named` by an integer member, an index
into a list of names `Shapes` holds. The list is `alpha`, `beta`, `gamma`, `delta`, `zeta`,
`stub`, `nobody` and `road`, from index 0.

The jar names only what the allow-list permits, which is why its
lowerers are one class rather than lambdas and why its unchecked exception, its error and its
checked exception are of classes of `java.lang`. For the same reason no case shows a lowerer
whose list holds null: no member the allow-list gives builds one. For `R-LOWER-33`, `returns-null`
shows a lowerer that returns null, and the engine's unit tests show a list that holds null. In the
same way, for `R-LOWER-197` `part-null` shows a part lowerer that returns null, while the engine's
unit tests show a map that holds a null part.

## Run the checks

From `engine/`, run `./gradlew :engine:conformance --tests '*LoweringConformanceTest'`.
It runs planning with the generated components and checks the plan, findings or exception
against the case. Start with the site's design and the forms in `lowered.txt` to
verify an expectation independently.

- Use `reads.txt`, element members and earlier forms to trace the lowering order
  (`R-READ-13`, `R-READ-14`). Before any language stages, a refused load yields
  `AE8012` at the component jar (`R-LOWER-20`).
- Compare each part's role and firmness with `roles.txt`. Check the forms in order for
  `R-LOWER-34` and `R-LOWER-367`. A refused element provides no forms, and its readers
  get `dependency`. In a thrown case the first form or lowerer that aborts planning
  supplies the cause chain recorded in `thrown.txt`.
- Resolve anchors, apply each element's `owns` selection and compose forms inside the site's
  bounds. Use the standings and family merges to find write cells, co-owners in code point
  order and conflicts (`R-LOWER-350` to `R-LOWER-353`). For `AE5380`, compare the
  families' `merge` declarations with the registry dump (`R-LOWER-355` to `R-LOWER-358`).
- An element that reads a composed facet goes in phase 2 (`R-READ-33`). Compose the
  `cells` elements and the resolved phase-1 elements for that facet (`R-LOWER-310`).
  Check the `composed_chain` and `composed_unsettled` causes
  (`R-READ-37`, `R-READ-38`) and compose again without a refused element.

Derive `AE4090` and `AE4091` findings (`R-PLAN-121`, `R-PLAN-122`, `R-PLAN-124`) from the
written cells and the case's snapshot. A case that sets blocks in the air over the
snapshot's air, which `stamped`, `swept`, `read`, `unseen`, `unsettled`, `kit-slopes` and
`kit-braces` do to show what their forms lower to, has those findings in its `findings.txt` beside
the findings the case is about, and keeps every cell (`R-PLAN-123`).

## The block of a part

`R-LOWER-439`. The block of every part a lowering gives, whether or not the part wins a cell, has
an id that is a resource location of at most 256 characters, its namespace and colon included,
such as `minecraft:stone`, and each property it sets has a name and a value of 1 to 64 lowercase
letters, digits and underscores. These are the states that a plan and the server can hold. The
parts are those of a `Solid`, a `GuardedSolid`, a `Cells`, a `Stamp`, a `Columns` and a sweep's
profile, keys, braces and joints, and those a part lowerer gives. A part that breaks this breaks a
rule of the lowering as `R-LOWER-34` says: its element gets `AE3003`, of cause
`malformed_resource_id` for an id and `malformed_property` for a property name or value, sets no
cell, and the plan goes on. Of the rules that one form breaks, a foreign role comes first, then a
slot named twice, then an id, then a property, then a payload text, then a tag (`R-TEXT-2` of the
[broken text fixtures](../broken-text/README.md)). Whether the registry dump lists the block and
takes each property is judged afterwards, of blocks that keep this rule (`AE5001`).

## Conflicts and design files

Elements of one design file that set a cell in common do not conflict: the one written later,
by the line and then the column of its name, takes the cell alone and the others lose it without a
conflict (`R-PLAN-395`). Where that takes a block from a solved element, which then cannot be
solved again, both get the warning `AE3006` (the
[taken cells fixtures](../taken-cells/README.md)). Elements of more than one file still conflict
(`R-LOWER-433`). So in each case below that shows an `AE3004` conflict, the contenders of a pair sit in two files: the
later element of each pair is in `rivals.ae`, written unchanged, and the others stay in the file
the case names.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `composed` | The `ranked` element `alpha` lowers to seven forms over a row of nine cells at y -1, over stone: a part above a clear, `surface` above `body`, the tag `c` above `b`, the later of two parts of one class and tag, `body` above `earth`, a lone clear, an `earth` part of air and one of dirt. The `pillar` element `beta` reads its members and lifts its body by one, so its upper cell is a write and its lower is stone in place. The `cells` element `delta` is planned beside them under `core:base`, and `roles` lists the roles of the owners | `R-LOWER-15`, `R-LOWER-19`, `R-LOWER-24`, `R-LOWER-25`, `R-LOWER-26`, `R-LOWER-27`, `R-LOWER-36`, `R-LOWER-37`, `R-LOWER-38`, `R-LOWER-39`, `R-LOWER-40`, `R-LOWER-41`, `R-LOWER-42`, `R-LOWER-43`, `R-LOWER-44`, `R-LOWER-45`, `R-LOWER-46`, `R-LOWER-47`, `R-LOWER-57`, `R-LOWER-170`, `R-LOWER-171` |
| `claims` | Scoped parts over stone at y -1, at z 2: the scoped surface of `road` and the scoped overlay of `glow` share a cell, and so do the scoped overlay of `rim` and the unscoped overlay of `spot`, so each of the four gets `AE3004` of the cause `structure` and the plan has a `conflict` cell for each pair. The scoped surface of `lane` and the unscoped overlay of `mark` share a cell as a surface and an overlay do, `mark` owning it with `lane` as its co-owner, and the scoped overlay of `shine` alone on stone is a `write` cell owned under `shapes:glaze`, which the manifest's `roles` declares scoped | `R-LOWER-101`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-255`, `R-LOWER-256` |
| `unchanged` | A `marker` element, of a kind registered as `ElementKind(Name)`, sets no cell, and a `pillar` of stone over stone has every cell in place: each gets `AE5007`, the `marker` with `sets_no_cells` and the `pillar` with `nothing_written` | `R-LOWER-366`, `R-LOWER-39`, `R-LOWER-96` |
| `unchanged-held` | Two `cells` elements of stone over the stone below the ground, so every cell of both is in place: `open` gets `AE5007` `nothing_written`, and `shielded`, whose cell is in a protection, gets `AE5001` `protected` and no `AE5007`, since a held element writes nothing and is held for another reason. The plan writes no cell (`R-BUILT-3`) | `R-LOWER-105`, `R-LOWER-96` |
| `masked` | The site locks `fixture.masks`, a block pack whose `families.json` lists stone and air under each other's `transition`, so stone and air are equal by the equality of `R-SYNC-56`. The `cells` element `aired` sets stone over the snapshot's air and is in place: it gets `AE5007` `nothing_written` and no cell. The `cells` element `dug` sets dirt over air, which no mask joins, and is a `write` cell (`R-BUILT-1`, `R-BUILT-3`) | `R-LOWER-96` |
| `refused-element` | The `refusing` element `beta` refuses between two pillars: it gets `AE3003` and sets no cell, and the plan is published with the other two | `R-LOWER-28`, `R-LOWER-29`, `R-LOWER-66` |
| `plan-findings` | One element for each cause beside one that is planned: a chest, which has a block entity, a chest across a protection and a chunk that is not `ok`, a grass block with a property it does not have and one with a value it does not have over two cells, a pillar lifted above the bounds, a pillar in a protection, a pillar in a chunk that is not `ok`, and glass, which the registry dump does not list. Each element gets each cause once, the one outside the bounds gets no other, and only `clean` sets a cell. A pillar on a `cells` element's box conflicts with it: both get `AE3004` of cause `structure`, and the cell is a `conflict` cell | `R-LOWER-48`, `R-LOWER-49`, `R-LOWER-50`, `R-LOWER-52`, `R-LOWER-53`, `R-LOWER-54`, `R-LOWER-55`, `R-LOWER-56`, `R-LOWER-59`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-107` |
| `huge-form` | The `huge` element `everything` gives one solid of every cell a `Box` holds: it gets `outside_bounds` and no other cause of `AE5001`, and its cells inside the bounds conflict with the `cells` element and the pillar they meet, so all three get `AE3004` and the plan has a `conflict` cell for each such cell | `R-LOWER-48`, `R-LOWER-59`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-107`, `R-LOWER-108` |
| `across` | Elements that share cells and compose without a finding, in three rows at y -1 over stone. A `cells` element's bedrock takes a cell from a `firm` earth, a body takes one from an envelope's air, an envelope of dirt takes one from a `firm` earth of grass, a `firm` earth takes one from an `EARTH` part of air, and an `EARTH` part of air takes one from a `yielding` earth. Two `EARTH` parts of air, two `yielding` earths of different blocks, two envelopes of air and two `firm` earths of dirt each go to the first by name. The air of an `EARTH` part is written unowned, while an envelope's air is owned. A dirt overlay on a surface, and a bedrock overlay on another, each take the cell owned by the overlay's element and co-owned by the surface's, and every other write has no co-owner | `R-LOWER-46`, `R-LOWER-47`, `R-LOWER-97`, `R-LOWER-98`, `R-LOWER-99`, `R-LOWER-100`, `R-LOWER-101`, `R-LOWER-103`, `R-LOWER-106`, `R-LOWER-250` |
| `conflicts` | Each way a cell conflicts, in three rows at y -1 over stone: two bodies, two envelopes of different contents, two `firm` earths of different contents, a surface under an overlay of air, a surface under two overlays, and a `cells` element's block under an overlay. Every contender gets `AE3004` of the cause of its standing, and each conflict is one `conflict` cell naming its contenders in code point order. A `yielding` earth that loses one cell to a conflict writes its other. In the third row an overlay on a surface that has `AE3004` elsewhere, and one on a surface in a protection, write nothing though their own elements have no finding. A chest's body, which has a block entity, takes a cell from a `yielding` earth that writes its other cell, and a body over a `yielding` earth whose one cell it takes leaves that earth with `AE5007` `nothing_written`. In a fourth row, at z 11, three `cells` elements share one cell, and two `cells` elements and a body of an extension element share another, each contender named once in its `conflict` cell | `R-LOWER-50`, `R-LOWER-54`, `R-LOWER-96`, `R-LOWER-97`, `R-LOWER-98`, `R-LOWER-101`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-105`, `R-LOWER-107`, `R-LOWER-108` |
| `other-dimension` | A site in the nether over a snapshot of the overworld, with a `throwing` element: no lowerer is called, and the plan is published with no cells and `AE8003` | `R-LOWER-22` |
| `load-refused` | A component that registers the role `frame` three times, with other classes and scopes: the plan is refused with one `AE8012`, though the site's one design file does not parse | `R-LOWER-18`, `R-LOWER-20` |
| `throws-unchecked` | The `throwing` element `beta` throws an unchecked exception after `alpha` lowered, and `zeta` is never lowered | `R-LOWER-31`, `R-LOWER-35` |
| `throws-error` | The `erring` element `beta` throws an error | `R-LOWER-31`, `R-LOWER-35` |
| `throws-checked` | The `sneaky` element `beta` throws a checked exception that `lower` does not declare, which ends the plan inside an `UndeclaredThrowableException` | `R-LOWER-32`, `R-LOWER-35` |
| `returns-null` | The `nothing` element `beta` returns null | `R-LOWER-33`, `R-LOWER-35` |
| `foreign-role` | The `stranger` element `beta` gives a part of the role `shapes:body` scoped, which the component registered unscoped: it gets `foreign_role` and sets no cell, and the plan is published with `alpha` and `zeta` | `R-LOWER-34`, `R-LOWER-66`, `R-LOWER-94` |
| `stamped` | The `stamp` elements `alpha`, `beta`, `gamma` and `delta` place five parts from an origin each, turned 0, 1, 2 and 3 times: the stairs' `facing`, the log's `axis`, the dial's `rotation` and the fence's sides turn with their offsets, the stairs' `half` stays as the part sets it, and the stairs that set no `facing` turn it from its default | `R-LOWER-67`, `R-LOWER-76`, `R-LOWER-77` |
| `undeclared` | Four `single` elements of one part each. `alpha` turns a rail, whose `shape` has values with `north` as a segment, once: it gets `undeclared_direction` and sets no cell, so the `cells` element `road` under it has no conflict. `beta` sets a rail unturned and is planned. `gamma` turns a vane, whose `facing` holds only `north` and `south`, twice outside the bounds, and gets `undeclared_direction` and no `outside_bounds`. `delta` turns glass, which the registry dump does not list, and gets only `unlisted_block` | `R-LOWER-52`, `R-LOWER-77`, `R-LOWER-78`, `R-LOWER-94`, `R-LOWER-95` |
| `swept` | The `swept` elements lay a profile of six sections along paths of two segments: on the path `surface` outranks `body`, to its right the tag `c` outranks `b` and gives stone, and above it the later of two sections of one class and tag wins and gives bedrock, so the parts to its right and above it differ. `alpha` faces east, then south, so its right turns from south to west, and the cell right of its second segment that is on its first keeps the path's part. `beta` faces west, then north, with a coordinate half a cell from two rounded up. The anchors of `gamma` are one position, so each segment is one cell and faces east | `R-LOWER-67`, `R-LOWER-79`, `R-LOWER-80` |
| `columns` | `fill` elements of dirt down to the ground: `alpha` passes dirt and stops above the stone, `beta` passes stone and fills to its box's bottom, and `gamma` reaches a chunk that is not `ok` and gets `unknown_ground`. `zeta` fills down through the cell of the `pillar` element `delta`, since a columns reads only the stored snapshot, and both set a structure part there, so both get `AE3004` and the cell is a `conflict` cell | `R-LOWER-75`, `R-LOWER-81`, `R-LOWER-82`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-107` |
| `removal` | `strip` elements: `alpha` clears the stone of its box and leaves the air above it, `beta` clears the cells of a chunk that is not `ok` and gets `unknown_content`, and `gamma` strips dirt from stone, sets no cell and gets `AE5007` `sets_no_cells` | `R-LOWER-49`, `R-LOWER-83`, `R-LOWER-96` |
| `anchored` | Two `beacon` elements of stone publish the mark `top` above them, and the `bridge` element `beta` sweeps a deck of dirt from the `top` of `alpha` to that of `gamma`, with its own `top` at that of `alpha`. The `lamp` element `delta` stands a fence on the ground below a position: its read passes the air down to the deck of `beta`, so it depends on `beta`, and the fence lands on the deck. The lamp `zeta`, whose read meets no element's cells, stands on the stored stone | `R-LOWER-67`, `R-LOWER-68`, `R-LOWER-69`, `R-LOWER-70`, `R-LOWER-73`, `R-LOWER-86`, `R-LOWER-87`, `R-LOWER-90`, `R-LOWER-91` |
| `hole` | The `pit` element `beta` sets to air, below the mark of the `beacon` element `alpha`, the cell that `alpha` sets to stone over stone. The `lamp` element `zeta` reads down that column: it depends on `beta`, whose air is not ground where the stored stone is, and not directly on `alpha`, whose stone the snapshot holds too. Its read takes the air of `beta`, resolved after `alpha`, and finds the ground one cell lower, so its fence is on that cell, where its structure part conflicts with the stone of `alpha`: both get `AE3004`, the cell is a `conflict` cell, and the air of `beta`, of a lower standing, loses it | `R-LOWER-86`, `R-LOWER-87`, `R-LOWER-90`, `R-LOWER-91`, `R-LOWER-97`, `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-107` |
| `unseen` | The `strip` elements `alpha` and `beta` clear the stone of two cells, one over the other. The `lamp` element `zeta` reads down their column: its candidate read stops on the stone of `alpha`'s cell, so it depends on `alpha` alone, and its read takes the air of `alpha` and stops on the stone of `beta`'s cell, which `beta` clears, so it gets `unseen_ground`. The lamp `delta` passes the air of a cell that the `cells` element `cap` sets to stone, and gets `unseen_ground` too. The lamp `gamma` stops on stone that the `cells` element `floor` sets to grass, which is ground for its read as well, and is planned. Each element that gets `AE3003` sets no cell | `R-LOWER-87`, `R-LOWER-91`, `R-LOWER-94`, `R-LOWER-111` |
| `anchor-failures` | The `bridge` element `alpha` names `nobody`, which is no element, and the `cells` element `road`, and `beta` names the `marker` element `stub`, which has no mark: each gets one `unknown_anchor`, and `stub` gets `AE5007` `sets_no_cells`. The `lamp` element `delta` passes stone and bedrock and reads below the snapshot's lowest y, and gets `no_ground`, and `gamma` reads into a chunk that is not `ok` and gets `unknown_ground`. The lamp `zeta` reads the cell of the `beacon` element `clean` in such a chunk, so it depends on `clean` and stands its fence on the stone of `clean`, and both get `unknown_content` | `R-LOWER-72`, `R-LOWER-74`, `R-LOWER-75`, `R-LOWER-87`, `R-LOWER-91`, `R-LOWER-92` |
| `cycle` | `bridge` elements that name others: `alpha` names itself, and `beta` and `gamma` name each other, so each gets `cycle`. `delta` names `beta` and `nobody`, and gets only `dependency`, `zeta` names `delta` and gets `dependency` through it, and `post` names the `refusing` element `stub` and gets `dependency`. The `beacon` element `clean` is planned beside them | `R-LOWER-66`, `R-LOWER-86`, `R-LOWER-88`, `R-LOWER-89`, `R-LOWER-93`, `R-LOWER-94` |
| `duplicate-mark` | The `twice` element `alpha` gives two marks named `top`: it gets `duplicate_mark` and sets no cell. The `bridge` element `beta` names its mark and gets `dependency`, and the `beacon` element `zeta` is lowered and planned | `R-LOWER-66`, `R-LOWER-71`, `R-LOWER-89`, `R-LOWER-93` |
| `reach-outside` | Forms that reach past the bounds over the `cells` element `road`: a sweep to z 100, a columns to z 100 and a removal of air from z -5 each contribute to no cell, so `road` gets no `overlap`, and a stamp at the largest x a `long` holds places parts past it. Each of the four gets only `outside_bounds` | `R-LOWER-48`, `R-LOWER-59`, `R-LOWER-84`, `R-LOWER-85` |
| `read` | The `statue` element `bust` names the `plinth` element `podium`, which sets a column of two cells and gives the feature `level` of 2. `bust` reads the feature and the `shapes:body` facet of `podium`, and places a copy of the facet's top cell as many cells above it as the feature says. The engine lowers `podium` before `bust`, though `bust` comes first by name. Its lowerer also probes the reads that throw: a member it does not declare, a null argument, a feature or a facet it does not read, and the cells and bounds of a full facet and of an empty one. No kind of the site reads a composed facet, so the lowering is what it was before composed reads | `R-READ-7`, `R-READ-8`, `R-READ-9`, `R-READ-12`, `R-READ-13`, `R-READ-16`, `R-READ-17`, `R-READ-18`, `R-READ-19`, `R-READ-20`, `R-READ-21`, `R-READ-22`, `R-READ-39`, `R-LOWER-170`, `R-LOWER-171` |
| `read-unknown` | The `statue` element `ghost` names `nobody`, which is no element, and the `statue` element `idol` names the `beacon` element `lantern`, which publishes no feature `level`: each gets `unknown_read`, and neither is lowered. The `shadow` element `echo` reads the facet of `ghost` and gets `dependency`, and `lantern` is planned | `R-READ-10`, `R-READ-11`, `R-READ-12`, `R-READ-14`, `R-READ-24` |
| `read-cycle` | `shadow` elements that read facets: `narcissus` reads itself, and `mirror` and `pane` read each other, so each gets `cycle` and no lowerer of the three is called. The `beacon` element `obelisk` is planned beside them | `R-READ-12`, `R-READ-14` |
| `unsettled` | The `lamp` elements `pyre` and `torch` read down a column each, and the `beacon` elements `cinder` and `slab` are planned beside them. The candidate read of `torch` stops on the stone the stored snapshot holds, but its resolution meets the stone of `slab`, so its fence stands higher and its candidate facet differs from its resolved cells. The `shadow` elements `veil` and `wisp` read that facet and each gets `unsettled_facet`, `wisp` though it refused, and neither sets a cell. `pyre` reads down past a cell that the `cells` element `ash` sets to stone and gets `unseen_ground`, so `smoke`, which reads its facet, gets `dependency`, and so does `mist`, which reads it too and refused. The lamp `scout` reads down past a cell that the `cells` element `ember` sets to stone, and no element's cells change its read, so its facet is the one its resolution sets: it gets `unseen_ground`, and the `shadow` element `rook`, which reads that facet and refused, gets `dependency` rather than `refused` | `R-READ-8`, `R-READ-23`, `R-READ-24`, `R-LOWER-28`, `R-LOWER-89`, `R-LOWER-93`, `R-LOWER-111` |
| `unsettled-contents` | The `tower` element `spire` fills two cells with stone and stands grass on the ground below them. Its candidate read stops on the stored stone below the cells, so its grass is in the lower cell, over the stone, and the upper cell is stone. The `piece` element `scree`, a `yielding` earth of stone, sets the lower cell and the cell beside it, so the resolution of `spire` stops on that stone, its grass is in the upper cell and the lower is stone: the same two cells with their contents swapped. The `shadow` element `watch` reads the facet of `spire`'s candidate and gets `unsettled_facet`. `scree` loses the lower cell to `spire`'s body and writes the other | `R-READ-23`, `R-LOWER-87`, `R-LOWER-91`, `R-LOWER-97` |
| `unsettled-unread` | The same `spire` and `scree` change the contents of the candidate facet. `watch` is supplied that facet but returns a fixed cell without reading it. It gets `unsettled_facet` and sets no cell | `R-READ-23`, `R-LOWER-94` |
| `feature-missing` | The `herald` element `crier` declares the feature `level` and gives no form: it gets `missing_feature` and sets no cell, and the plan is published | `R-READ-15` |
| `feature-twice` | `crier` gives the feature `level` twice, and gets `duplicate_feature` | `R-READ-15` |
| `feature-type` | `crier` gives the feature `level` as a box, though it declares an integer, and gets `feature_type` | `R-READ-15` |
| `feature-undeclared` | `crier` gives the feature `level` and then the feature `height`, which it does not declare, and gets `undeclared_feature` | `R-READ-15` |
| `feature-missing-last` | `crier` gives two marks named `top` and never the feature `level` it declares: it gets `duplicate_mark`, since `missing_feature` is the cause only of an element whose forms break no other rule | `R-LOWER-34`, `R-LOWER-71`, `R-LOWER-367` |
| `breach-earliest` | `crier` gives a part of the role `shapes:body` scoped, which the component registered unscoped, and then two marks named `top`: it gets `foreign_role`, the cause of the earliest form that breaks a rule, and not `duplicate_mark` | `R-LOWER-34`, `R-LOWER-71`, `R-LOWER-367` |
| `slotted` | `track` elements lay a rail of dirt with the slot `posts`, and a `bollard` element on each stands a block at each point of the slot with stairs one cell ahead of it. `causeway` runs east, then north, `across` 1 and `every` 3, so `cleat` has five points, the one of index 6 the last cell of the first segment, facing east and moved south, and the stairs face east, then north. `quay` runs west, then south, with `up` 1 and `every` 1, so the stairs of `fender` face west and south, and each point's block takes the cell of the stairs of the point before, the two parts of one class and tag ranked by their stamps' order. The path of `verge` lies one cell west of the bounds, so `verge` gets `outside_bounds` and sets no cell, and its slot, one cell to the right of its path facing north, is inside them, so `stake` is planned there. Each part element is lowered before its host, by name, and depends on it | `R-LOWER-19`, `R-LOWER-26`, `R-LOWER-43`, `R-LOWER-48`, `R-LOWER-76`, `R-LOWER-77`, `R-LOWER-79`, `R-LOWER-84`, `R-LOWER-85`, `R-LOWER-199`, `R-LOWER-202`, `R-READ-8`, `R-READ-13` |
| `slot-failures` | `bollard` elements whose binding fails. `ghost` names `nobody`, which is no element, `hull` the `cells` element `ditch`, `peg` the part element `husk`, whose forms hold no slot, and `rivet` the slot `rungs`, which `spine` does not have: each gets `unknown_slot`. `loop` names itself and gets `cycle`, and `tack` names the `refusing` element `wreck` and gets `dependency`. `scrap` refuses. `husk` binds to `spine` and its part lowerer gives no part, so it sets no cell and gets `AE5007` `sets_no_cells`. The slot of `brink` is five cells to the left of its path, which keeps the one point, of index 0, inside the bounds, and moves the path's second segment one cell west of them, so `nail` gets only `outside_bounds` and sets no cell, while `brink` and `spine` are planned | `R-LOWER-28`, `R-LOWER-88`, `R-LOWER-89`, `R-LOWER-93`, `R-LOWER-96`, `R-LOWER-199`, `R-LOWER-201`, `R-LOWER-203`, `R-LOWER-204` |
| `slot-corner` | Paths whose later segment is moved by its own right. The path of `quay` lies one cell past the bounds, at z 16, and its slot is one cell to the left, every cell: the corner (8, 0, 16) moved by the second segment's right is (7, 0, 16), outside the bounds, though the corner is a cell of the first segment, which moves it to (8, 0, 15). Every cell of the path moved by its own segment's right is inside, so `stake` is planned with a point at each, and `quay`, whose own cells lie outside, gets `outside_bounds`. The path of `causeway` repeats its last anchor: the second segment has one cell, which is the first segment's last cell, so it adds no cell to the path and no point, and the two points, of indices 0 and 2, are the first segment's | `R-LOWER-79`, `R-LOWER-84`, `R-LOWER-199`, `R-LOWER-202`, `R-LOWER-203` |
| `part-null` | The part lowerer of the `bollard` element `hollow` returns null, which ends the plan before its host `spur` is lowered | `R-LOWER-35`, `R-LOWER-197` |
| `part-foreign-role` | The part lowerer of the `bollard` element `knob` gives a part of the role `shapes:body` scoped, which the component registered unscoped: `knob` gets `foreign_role` and sets no cell, and its host `quay` is lowered and planned | `R-LOWER-66`, `R-LOWER-198` |
| `slot-twice` | The `twin` element `pair` gives one sweep with two slots named `posts`, and gets `duplicate_slot` | `R-LOWER-200` |
| `slot-twice-across` | The `twin` element `twins` gives two sweeps with a slot named `posts` each, and gets `duplicate_slot` | `R-LOWER-200` |
| `owns` | The `ranked` element `alpha` owns `shapes:surface` alone, so the parts of its other forms under `shapes:body` and `shapes:earth` are dropped, and the contributions to a cell are ranked among those left: the cell at its corner keeps only a clear, which a body would have outranked, its surface cell stays, and the cells where its bodies would have conflicted with the `piece` element `beta` are `beta`'s alone. The `cells` element `wall` owns only `shapes:body`, not `core:base`, so it sets nothing where the `piece` element `post` sets its cells. The plan is clean, and `roles` lists the roles of the cells that are written | `R-LOWER-270`, `R-LOWER-271`, `R-LOWER-272`, `R-LOWER-273`, `R-LOWER-274`, `R-LOWER-276` |
| `owns-absent` | The designs of `owns` without their `owns` blocks: every form of `alpha` contributes, `alpha` and `beta` conflict where their bodies meet, and `wall` and `post` conflict where theirs do, so the plan has a `conflict` cell for each pair, `AE3004` for each of the four, and no written cell. It shows that a design with no `owns` block composes as it did before the block existed | `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-105`, `R-LOWER-107` |
| `owns-read` | The designs of `read` with an `owns` block that gives `podium` only `shapes:surface`, so `podium` sets no cell and gets `AE5007` `sets_no_cells`. `bust` still reads the `shapes:body` facet of `podium` and places a copy of its top cell as before, since a facet is of what the publisher lowers to, and `bust` is not `unsettled_facet` | `R-LOWER-96`, `R-LOWER-275` |
| `owns-ground` | The `beacon` element `cairn` fills a cell of stone in the air and owns only `shapes:surface`, so it sets no cell and gets `AE5007` `sets_no_cells`. The `lamp` element `torch` reads down that column: it does not depend on `cairn` and gets no `unseen_ground`, and its read passes the cell of `cairn` and finds the stored ground, where it stands its fence | `R-LOWER-96`, `R-LOWER-277` |
| `owns-roles` | The `ranked` element `alpha` lists `shapes:body` and `shapes:surface`, so the parts under each stay: the surface part outranks the body part in its cell, the bodies compose as they do without an `owns` block, and the `shapes:earth` parts alone are dropped, leaving the cells they would have set unset | `R-LOWER-270`, `R-LOWER-272` |
| `owns-marks` | The `strip` element `alpha` and the `beacon` element `gamma` own `shapes:surface` alone. A removal and a mark are not dropped: `alpha` still clears its cell, and the `bridge` element `beta` sweeps from the mark of `gamma`, whose stone is dropped, so `gamma` sets no cell and gets `AE5007` `sets_no_cells` | `R-LOWER-70`, `R-LOWER-83`, `R-LOWER-96`, `R-LOWER-271` |
| `owns-parts` | The `track` element `causeway` owns `shapes:surface` alone, so the dirt of its profile is dropped and its slot is kept, and the `bollard` element `cleat` on it stamps its parts at the slot's points. The `bollard` element `peg` owns `shapes:surface` alone too, so the parts it would stamp on the slot of `quay` are dropped, while the dirt of `quay` stays. `causeway` and `peg` set no cell and get `AE5007` `sets_no_cells` | `R-LOWER-96`, `R-LOWER-202`, `R-LOWER-270` |
| `owns-cells` | The `cells` element `wall` owns `shapes:body` and not `core:base`, so it sets no cell and takes no part in a ground read: the `lamp` element `torch` reads down the column of `wall`, gets no `unseen_ground`, and stands its fence on the stored ground | `R-LOWER-274`, `R-LOWER-277` |
| `data-file` | The `reader` element `tablet` names `data/tablet.txt`, whose first byte is `a`, so it lowers to a solid of stone over two cells, and the manifest's `data_files` holds that path. The file `data/spare.txt`, which no member names, is not in `data_files`. The lowerer probes the element and the buffer it gets | `R-LOWER-26`, `R-LOWER-290`, `R-LOWER-291`, `R-LOWER-292`, `R-LOWER-293`, `R-LOWER-374`, `R-LOWER-372`, `R-LOWER-296`, `R-LOWER-297` |
| `data-file-other` | The same design as `data-file` over a `data/tablet.txt` whose first byte is `b`, so `tablet` lowers to dirt: what the lowerer reads is the bytes of the file in the site | `R-LOWER-290`, `R-LOWER-374` |
| `data-file-library` | `tablet` reads the locked library's `data/tablet.txt` and lowers to dirt, not the site's stone. The manifest lists the library path. Replay matches that manifest, refuses after a new `data/solved/tablet.grade` appears in the library, and matches again after removal. | `R-LOWER-290`, `R-LOWER-374`, `R-LOWER-372`, `R-LOWER-297`, `R-LOWER-298`, `R-LOWER-299` |
| `data-file-library-named` | The site's own `tablet` names `fixture.tablets:tablet.txt`, so it reads the locked library's file and lowers to dirt, not the site's stone. The manifest lists the library path, and replay goes as in `data-file-library`. | `R-LIBFILE-1`, `R-LIBFILE-4` |
| `data-file-several` | Three `reader` elements: `slate` names `data/boards/slate.txt`, and `tablet` and `tile` both name `data/tablet.txt`. The manifest's `data_files` holds each path once, in code point order | `R-LOWER-290`, `R-LOWER-372` |
| `data-file-empty` | The `reader` element `tablet` names an empty `data/empty.txt` and refuses it with a `LoweringRefusal`: it gets `AE3003` and sets no cell, and the manifest still lists the file, since the plan read it and its model hash covers it | `R-LOWER-28`, `R-LOWER-29`, `R-LOWER-374`, `R-LOWER-372` |
| `merge` | Overlays of the fence, whose family declares a `merge` of all its properties, in three cells at y -1 over stone, each a `lap` element of `fixture.merges`. `ant` sets `north` and `bee` `east`: the fence has both, `ant` owns the cell and `bee` co-owns it. At the next cell `fin2`, `fin_a`, `fina` and `finz` set one side each, so the fence has all four, `fin2` owns it because the digit comes before the underscore in code point order, where a locale's collation puts the underscore first, and its co-owners are the other three in that order. At the third cell the `piece` element `road` is a surface under the overlays of `dab` and `dib`: the merged overlay is `dab`'s, and its co-owners are `dib` and `road` in code point order. No cell has a finding | `R-LOWER-106`, `R-LOWER-350`, `R-LOWER-351`, `R-LOWER-352`, `R-LOWER-353` |
| `merge-conflicts` | Overlays that do not merge, in seven cells at y -1: `ant` and `bee` are stairs that differ in `facing`, which the stairs' `merge` does not list; the overlay of `dog` is under a scoped role; `elk`'s fence and `fox`'s grass block are overlays of two blocks that each declare a `merge`, and `mac`'s fence and `nan`'s dirt are overlays of two blocks that agree on every property the fence's `merge` leaves out, there being none, so only the blocks differ; `gnu` and `hen` are overlays of a log, whose family declares none; `ivy` and `jay`, which would merge, share their cell with the body of `post`; and `kit` and `lob`, which would merge, share theirs with the surface `rim` and the body `road`, so the surface is not the one other contender. Every contender gets `AE3004` of the cause `structure`, and each cell is a `conflict` cell naming its contenders | `R-LOWER-102`, `R-LOWER-104`, `R-LOWER-107`, `R-LOWER-108`, `R-LOWER-256`, `R-LOWER-350` |
| `merge-refused` | A block pack whose three families break the rules of a `merge` against the registry dump: the chest, which has a block entity, merges `waterlogged`, the fence merges `north` and `reach`, which it does not have, and the stairs merge `facing`, which has four values. The plan is refused with one `AE5380` for each family and its cause, at the pack's jar, though the site's `pillar` element would be lowered and planned without them, and no lowerer is called | `R-LOWER-355`, `R-LOWER-356`, `R-LOWER-357`, `R-LOWER-358` |
| `composed-loses-cell` | The `slab` element `mid` sets three cells of stone under the envelope role `composed:shell` at y 0, and the `slab` element `zap` sets the middle one to dirt under `composed:body`, which takes it, since a structure part outranks an envelope. The `echo` element `ant` reads the composed facet of `mid` under `composed:shell` and copies it one cell up, so it gives the cells at x 1 and 3 and not the cell at x 2, which `mid`'s candidate facet would also hold. `ant` comes first by name and is lowered last. Its lowerer also probes the reads that throw: a null argument, a role or member it does not read, and the cells and bounds of the facet | `R-LOWER-310`, `R-READ-31`, `R-READ-32`, `R-READ-34` |
| `composed-phase-order` | Two `echo` elements, `aa` and `cc`, that read the composed facets of the `slab` elements `bb` and `dd`, and a body `ee` that takes the cell at x 6 from `dd`. The engine lowers `bb`, `dd` and `ee`, which read nothing composed, and then `aa` and `cc`, though `aa` comes before `bb` by name and `cc` before `ee`, so `cc` reads a facet without the cell `ee` takes and nothing is unsettled | `R-READ-33` |
| `composed-chain` | The `echo` element `dd` reads the composed facet of the `slab` element `mm` and is lowered after it. The `echo` element `ee` reads that of `dd`, which is in phase 2 itself, so its lowerer is never called and it gets `composed_chain`, where an element whose lowerer is not called gets `unsettled_facet` | `R-READ-36`, `R-READ-37` |
| `composed-unsettled` | The `echo` element `ec` reads the composed facet of the envelope `mm` at y 1 and copies its cell up. The `echo` element `ow`, lowered after `ec`, copies the cell of the envelope `pp` at y 0 up to the cell of `mm`, which it takes as a body. So `mm` loses the cell `ec` was given, `ec` gets `composed_unsettled` and sets no cell, and the composition is made again without it, which changes nothing more | `R-READ-38` |
| `composed-unsettled-unseen` | The design of `composed-unsettled` with the `lamp` element `zeta`, whose ground read passes the air above the cells of the column at x 5, z 2, and the `cells` element `cap`, of stone at y 3. `zeta` depends on `mm`, `pp`, `ow` and `ec`, whose candidate cells change that read, and its read takes the stone of `ec` at y 2 and stops there, so `cap`, which `zeta` does not depend on, changes a cell the read passed and `zeta` first gets `unseen_ground`. Then `ec` gets `composed_unsettled` once every element is lowered, so `zeta`, which depends on a failed element, gets `dependency` and no `unseen_ground`. `cap` floats once `ec` sets no cell | `R-LOWER-87`, `R-LOWER-89`, `R-LOWER-111`, `R-READ-38` |
| `composed-two-readers` | A column at x 5 of the `slab` elements `ss`, `sp` and `sq`, one envelope cell each at y 0, 1 and 2. The `echo` element `cc` reads `ss` and copies its cell up to y 1, taking `sp`'s cell. `aa` reads `sp` and copies its cell up to y 2, taking `sq`'s, and `bb` reads `sq` and copies its cell up to y 3. Both the facet `aa` was given and the one `bb` was given differ from the composition in the first pass, so both get `composed_unsettled` in that pass, though `sq` would keep its cell once `aa` fails and `bb`'s facet would then match. The cells that `aa` and `bb` would have set are not written, and `sq` keeps y 2. `cc` gets no finding | `R-READ-38` |
| `composed-two-readers-renamed` | The design of `composed-two-readers` with the element that takes `sq`'s cell named `zz` in place of `aa`, so that it is lowered last. `bb` and `zz` get `composed_unsettled`, as `bb` and `aa` do there: which readers fail does not depend on the names | `R-READ-38` |
| `composed-conflict` | The `slab` elements `pp` and `qq` set one cell at y -1 as overlays of two blocks, a fence and stone, which conflict: each gets `AE3004` of the cause `structure` and the plan has a `conflict` cell. The `echo` element `ee` reads the composed overlay facet of `pp`, which holds nothing, since a conflict has no owner, so it is empty and `ee` puts bedrock above its box | `R-READ-34`, `R-READ-35`, `R-LOWER-102`, `R-LOWER-104` |
| `composed-empty` | The `echo` element `ec` reads the composed facet of the `slab` element `mm`, whose only cell the body of `zz` takes. The facet is empty and not null, and `ec` puts bedrock above its box, as its lowerer does for an empty facet | `R-READ-35` |
| `kit-headings` | `wall` elements sweep the section of `walls.aekit` east, south, west and north: its stairs and log turn to the way each runs, the three cells of one paint in a column are one section, and the cell the painter leaves out is empty. `vaned` sweeps a block that cannot be turned along a leg that runs east, and keeps it as written. `hooks` is a part element whose part lowerer gives a part of its own kit at the points of a wall's slot | `R-KIT-25`, `R-KIT-26`, `R-KIT-28`, `R-KIT-31`, `R-KIT-33` |
| `kit-curve` | A `curve` sweeps a section along a corner with a key at each station, and each station's blocks are turned to the way the line runs there | `R-KIT-31`, `R-KIT-33` |
| `kit-slopes` | A section of one brace cell on legs that rise 1 in 4 and fall 1 in 4, on a flat leg, on diagonal legs and on steep ones: each takes the block of its band, turned against the path where the leg falls | `R-KIT-32`, `R-KIT-33` |
| `kit-braces` | A `truss` gives the four blocks of a kit's brace to a sloped sweep's braces, and the kernel picks a block for each line and turns it the way the line climbs | `R-KIT-29` |
| `kit-stamps` | A part stamped at each of the four sides, and its `else` part where there is no room | `R-KIT-30` |
| `kit-ask` | An `ask` reads the names of its kit, asks each question, catches the exception of each name the kit lacks and of each argument it refuses, records the order the painter is asked in and the block of each band, and sets one cell. Its rule reads the kit and gives the finding that says so | `R-KIT-26`, `R-KIT-27`, `R-KIT-28`, `R-KIT-29`, `R-KIT-30`, `R-KIT-32`, `R-KIT-33` |
| `kit-missing-entry` | An `ask` reads a role its kit lacks without asking first, which ends the plan | `R-KIT-27` |
| `kit-report` | A report contributor reads the kit of its element, and then throws to show that it got it | `R-KIT-26` |
| `kit-unturnable-section` | A `wall` sweeps a block that cannot be turned along a leg that runs south, so its lowerer's section is refused and the element gets `AE3003` `refused` | `R-KIT-33` |
| `kit-unturnable-part` | A part with a block that cannot be turned is stamped facing south and gets `AE3003` `undeclared_direction` | `R-KIT-30` |
| `kit-broken` | A kit member names a kit with a finding, so no lowerer runs and the member gets `AE2340` `unreadable_kit` | `R-KIT-23`, `R-KIT-25`, `R-KIT-26` |
| `kit-not-a-kit` | Kit members name a data file whose path does not end in `.aekit`, though it holds a kit, such a path of a library, and a malformed path that does not end in `.aekit` either. The first two get `AE2340` `not_a_kit` and the third `malformed_path` | `R-KIT-25` |
| `composed-merged` | The `slab` elements `aa` and `bb` set the north and the east of a fence in one cell as overlays, which merge: `aa` owns the merged fence and `bb` co-owns it. The `echo` element `ra` reads the overlay facet of `aa` and gets the merged fence, and `rb`, which reads that of `bb`, gets an empty facet | `R-LOWER-310`, `R-READ-34`, `R-READ-35` |
| `composed-refused` | The `slab` element `mm` refuses its `role` of 9, and the `echo` element `ec` reads its composed facet. `mm` gets `refused`, and `ec` is not ready and gets `dependency` | `R-READ-36` |
| `bad-blocks` | Elements of `fixture.blocks` whose part has a block that a plan cannot hold, one through each form that takes a part and one through the part lowerer of `peg`: an id with brackets, an id of 257 characters, a property name with a capital and a space, and a value in capitals. Each gets `AE3003` and sets no cell, and the plan is published with the `probe` elements `good` and `host`, on whose slot the `peg` element `part_long` sits | `R-LOWER-34`, `R-LOWER-66`, `R-LOWER-439` |
