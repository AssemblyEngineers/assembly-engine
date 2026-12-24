# Solver lowering fixtures

A solver can hand the Engine forms and get back the cells they lower to, through
`Problem.lower(List<Form>)`. It lets a solver check the structure it is about to propose against
the finished cells instead of against its own working. These rules say what the call answers and
what it may and may not see. `Form`, `Part` and the other types it takes are those a lowerer uses.

From `engine/`, run `./gradlew :engine:conformance --tests '*SolverLoweringConformanceTest'` for
the cases here. The curved sweeps, walked paths and varying profiles conformance tests make the
same call with every sweep they plan and compare the two results (`R-FORMS-1`, `R-FORMS-3`).
`./gradlew :cli:conformance --tests '*SolverLoweringSolveConformanceTest'` makes the call from a
solver in the worker and compares its answer with the plan's cell files.

## What it answers

- `R-FORMS-1`: The forms are lowered by the code that lowers an element's forms in a plan. The
  answer is either the cells and the slots, or a refusal.
- `R-FORMS-2`: Each cell the forms set has the state a plan gives it: the block, the properties its
  part sets, and every other property at the registry's default. It also has the part that won it,
  turned as a stamp, a brace or a slot turns it. A cell a `Clear` won is air and has no part. Cells
  come in order by y, then z, then x.
- `R-FORMS-3`: Each slot of a sweep has its points in the order of its path, each a position and the
  side it faces. They are the points at which a plan stamps a part element bound to the slot, with
  its east turned to that side. A slot is marked `outside` and has no points when a plan would
  refuse a part element bound to it with `outside_bounds`, and the sweep itself stands. On a walked
  path that is when a point lies outside the site. On a segmented path, and for a slot that follows
  a section, it is when any cell the slot passes does, even one between two points.
- `R-FORMS-4`: A refusal holds the causes a plan's finding would name, in the order a plan gives
  them, and no cells. The first group of this list that has a cause is the refusal:
  1. The first rule of `AE3003` the forms break as a lowerer's answer: `foreign_role`,
     `duplicate_mark`, `duplicate_slot`, `malformed_resource_id`, `malformed_property`,
     `invalid_payload`, `malformed_tag`, `undeclared_feature`, `duplicate_feature` or
     `feature_type`. A block that breaks `R-LOWER-439` of the
     [lowering fixtures](../lowering/README.md) is refused here, so it is not `unlisted_block` or
     `invalid_state`, and so is a text that breaks `R-TEXT-2` of the
     [broken text fixtures](../broken-text/README.md).
  2. Every cause of `AE3003` that resolving the forms gives, such as `unfit_path`,
     `inverted_run`, `undeclared_direction` or `terminal_inward`.
  3. `outside_bounds`, when a cell lies outside the site.
  4. Every cause of `AE5001` that a cell's own block gives: `unlisted_block`, `invalid_state`,
     `no_block_entity`, `block_entity`, `undeclared_field` or `field_type`.
- `R-FORMS-5`: The forms are judged as those of the target element's kind: its component's roles and
  the kind's declared features. They need not be everything the kind's lowerer returns, so a
  declared feature that is missing is not a refusal.

## What it may see

- `R-FORMS-6`: The call reads the forms, the site's bounds, the registry selected for planning and
  the block packs' default payloads and design sets.
- `R-FORMS-7`: It reads no world. A `Columns`, a `Removal`, a `GuardedSolid` or an
  `Anchor.GroundBelow` throws `IllegalArgumentException`, since what it lowers to depends on the
  ground. A solver that needs one reads `Problem.world()` and gives the cells it decides on.
- `R-FORMS-8`: It sees no other element. An `Anchor.Named` throws `IllegalArgumentException`. The
  cells are those the forms set before a plan settles what several elements set in one cell.
- `R-FORMS-9`: It does not apply what a design adds around the element. Roles the element's `owns`
  block leaves out keep their cells, and a cell inside a protection is answered like any other.
  `Problem.protections()` gives the boxes to compare with.
- `R-FORMS-10`: A state is the one the forms give, before a plan predicts connections, posts or
  liquids from neighboring cells. A payload is answered as the part's text.
- `R-FORMS-11`: Without a registry the call throws `IllegalStateException`, as
  `Problem.defaultBlockState` does. It needs no snapshot.

## What a saved solve records

- `R-FORMS-12`: The solved context holds `loweredBlocks`. It is an object with a member for each
  block id a part of the forms names, and for `minecraft:air` when the forms hold a `Clear`. A name
  that is no block id is left out, since no registry lists one. The value is a fingerprint of what
  lowering reads of the block, or null when the registry does not list it.
  It is null as a whole when there was no registry, and true when the calls named no block. A saved
  solve is stale when any of these changes. A solver that catches a refusal or an exception still
  has the read recorded. A block that a kit turns for a solver is recorded here too, as `R-KIT-35` of
  the [kit fixtures](../kits/README.md) says.
- `R-FORMS-13`: The fingerprint is that of the canonical array of whether the block has a block
  entity, its properties with their values, its default properties, its default payload or null, and
  its design set. A change to any other block leaves the solve current. The site's bounds are part
  of every solved context already.

## Cases

Each line of `cases.jsonl` is a case. All of them use one registry and one kind.

| Block | Properties, with the default first |
|---|---|
| `minecraft:air`, `minecraft:stone` | None |
| `minecraft:oak_stairs` | `facing`: north, east, south, west. `half`: bottom, top |
| `fixture:lever` | `side`: north, east, which no rule turns |
| `minecraft:chest` | None. It has a block entity and no default payload |
| `fixture:sign` | None. Its default payload holds the string `label` and the integer `lines`, and its design set is `label` alone |

The site's bounds are `[0, 0, 0]` to `[15, 15, 15]`. The kind's component registers the role
`deck` of class `body`, and the kind declares the integer feature `span`.

A part is `[role, tag, block, properties]`, with its payload text as a fifth entry when it has one.
A form is an array of its name and its values:

| Form | Values |
|---|---|
| `solid`, `guarded`, `columns` | A box and a part |
| `clear`, `removal` | A box |
| `cells` | An array of positions, each with its part |
| `stamp` | A position, the quarter turns, and offsets, each with its part |
| `mark` | A name and an anchor: a position, `named` or `ground` |
| `sweep` | The corners, the radii, sections of `[across, up, part]`, and slots of `[name, across, up, every]` |
| `keyed` | The corners, and keys of `[station, sections]`, on a segmented path |
| `braced` | The corners, the sections, and braces of `[from, to, step, every, start, part]`, on a segmented path. A section has its name as a fourth entry, and every slope band of a brace has the one part |
| `feature` | A name and an integer |

`cells` in the expected result holds `[position, block, properties, tag]`, with a null tag for a
cell a clear won. `slots` maps a name to its points, `[position, side]`, or to `outside`. `refused`
holds the causes, and `throws` the exception's simple name. `blocks` lists the blocks the context
records, with false for one the registry does not list.
