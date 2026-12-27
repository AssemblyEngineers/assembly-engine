# Properties that follow a block's neighbors

The game works some of a block's properties out from the blocks around it: which sides of a wall
connect and how high, and whether a stair turns a corner. The plan predicts them from what the
locked block packs declare, so that it writes the state the game would settle on. A block whose
neighbors decide its state in a way that no pack describes stops the plan, unless the author wrote
that state out.

The `block-packs` fixtures cover how a pack is read. These rules cover what the two newer
declarations, `covered` and `corner`, predict, what a block with `raises_post` does to the wall
under it, which blocks of unset cells a write can change, which blocks count as undescribed and when
a request masks a corner's property.

## Rules

### Sides that something covers

`R-NEAR-1`. A connection rule can have `covered`: the value its property takes when the neighbor
matches and the block above covers that side. For a wall of the vanilla pack it is `tall`, beside
`low` for a side that connects and `none` for one that does not. A rule whose direction is `up` or
`down` cannot have it, which the schema says.

`R-NEAR-2`. The block above covers a side in two cases:

- its family has a `post` or declares `raises_post`, and its own side property for the same
  direction is at another value than that rule's `unconnected`, as when one wall stands on another
  and both run the same way, or a fence runs along the top of a wall;
- the registry dump gives its state a sturdy `down` face, as a full block, a bottom slab or an
  upright stair has.

Any other content above covers nothing, and the side takes `connected`. That is right for air, a
liquid, a torch, a sign or a top slab. The registry dump does not give the shape of a block such as
a fence gate or leaves, and a pack declares no arms for one, so a side under one can be planned
`low` where the game makes it `tall`. The mask lists the property (`R-PACK-15`), so neither a check
nor an apply takes that for a difference.

`R-NEAR-3`. The content above, for a side and for the post, is what the game holds there once the
plan is written. A set cell that the plan writes holds its planned content. A set cell that is
already in place is not written, and the game reworks an arm only when the block at that side
changes. The plan changes the block at a side when it writes it, and also when that block has arms
or is not settled (`R-NEAR-22`) and the plan writes a cell at one of its sides, or above it when it
has a `post`, as with a stair that is not written and turns. So of a block with arms (`R-NEAR-21`)
that is in place, a side whose neighbor the plan changes in neither way has the arm the snapshot
holds, whatever its connection rule would say. A cell that no
element sets holds what the snapshot holds. When the content is unknown, the side takes
`connected`.

`R-NEAR-4`. `covered` changes no post. The post rule reads whether a side connects, and a side that
is covered connects. It reads the block above for itself, so the two opposite sides that the block
above makes `tall` lower the post there (`R-NEAR-20`).

### The post under a block with arms

`R-NEAR-20`. A family that declares `raises_post` says that the middle of its block covers the post
of a wall under it, as a torch, a sign, a fence or a pane does. Its connection rules for sides, when
it has any, are the block's arms: a side property of the block is read as that of a wall above is
(`R-NEAR-2`), at the sides the family has a rule for and at no other. Under such a block, a wall
whose sides form a line has a lowered post when the block has arms at two opposite sides that the
wall connects on too, since both those sides of the wall are then `tall`, and a raised post
otherwise. So a block with no arm there raises the post, unlike a lowered wall above with no arm,
which covers nothing. A family with `raises_post` and no connection rules raises the post always. A
wall whose sides form no line is raised whatever is above it.

A fence gate raises the post only when it is closed, and a chain only when it stands upright. No
pack can declare that, so the vanilla pack declares neither, and a straight wall under one is
`AE5270` `unknown_shape` (`R-PLAN-308`), as under any block whose shape no pack or registry dump
gives.

### Unset cells that a write can change

`R-NEAR-21`. A block with a `post`, or with `raises_post` and a connection rule for a side, is a
block with arms. It takes them from its neighbors, so the game can change it, and with it the wall
under it, as the plan writes near it. The game changes such a block only in these ways. An arm
changes only when the block at that side changes. A change below the block changes nothing. A change
above it matters only when the block has a `post`. An arm that changes does not change the arm of a
block with arms beside it. These rules take the arms that the world holds to match their neighbors,
and arms that an editing tool left out of step can be reworked by the game in ways the plan does not
foresee.

A wall whose sides form a line is unsettled from above (`R-PLAN-311`) when the block with arms over
it is one that no element sets and a write can reach that block. A write reaches a block with arms
when a written cell other than the wall is at one of its sides, or above it when it has a `post`, or
when a chain that starts there is reached. A chain runs through cells that the plan does not write:
those that no element sets, and set cells that are in place, which the game changes from the content
the snapshot holds, so they are settled or not by that content. The chain goes on from a block with
arms to a block that is not settled (`R-NEAR-22`) at one of its sides, and from a block with a
`post` to a block with arms or one that is not settled above it. From a block that is not settled it
goes on to such a block at any of its six sides, and a written cell at any of them reaches it. The
wall's element gets `AE5270` `unsettled_neighbor`.

A block with arms that an element sets has a finding of its own only when it has a `post` and is
written. Otherwise, over a wall whose sides form a line, it is judged for that wall. When it has no
`post`, the cells at its sides are judged as those at the wall's sides are: one that no element sets
and that is not settled gives the wall's element `unsettled_neighbor`. When it has a `post`, and so
is in place, it is judged in full as the wall is, by the cells at its sides and by what is above it,
and its own post is judged by `R-NEAR-25`. Beside a block that is in place, such a cell counts only
when a write reaches it.

`R-NEAR-22`. A block of an unset cell whose `sturdy` faces follow its state can show a wall beside
it other faces after a write, so it is not settled, and the wall's element gets `AE5270`
`unsettled_neighbor`. It is settled when its registry dump entry has a property `type` with exactly
the values `bottom`, `double` and `top`, as a slab has, and its `sturdy` rules name no other
property, since nothing beside a slab changes its type. The name is the registry dump's, as in
`R-NEAR-10`.

`R-NEAR-23`. Such a block is also settled when its family declares a `corner`, its `sturdy` rules
name no property but the corner's `property`, `facing` and `half`, and the corner rule
(`R-NEAR-6`), read over what the plan leaves beside it, gives the value of `property` that the
snapshot holds. It is not settled when the rule gives another value, or can give none (`R-NEAR-7`),
or has to read a cell whose content is unknown. A block with a `shape` that no pack describes
(`R-NEAR-10`, `R-NEAR-11`) may turn the block as a partner would, so for this rule its cell is
unknown too. Every other block whose faces follow its state, such as a trapdoor, a piston or a door,
is not settled.

A settled block gives no `unsettled_neighbor` beside a wall and is no cell of a chain.

### Walls with sides that are not read, and walls in place above

`R-NEAR-24`. For `R-NEAR-21`, the sides of a wall that the plan writes form a line also when they
can form one with a side that is not read, one whose neighbor no element sets and the snapshot
gives no content. Such a side may connect or not. A wall above lowers a line only when its arms run
over both ends of it, so a wall with a side that is not read is unsettled from above only when, at
each end of one line it can form, the wall above has an arm or the plan changes the block beside the
wall above (`R-NEAR-3`). At a side that is not read no write does, so the wall above needs an arm
there already. A wall in place has at every side the arm it keeps. So a wall at the edge of the
chunks that were read, under a raised wall with arms over such a line that a write can reach, is
`AE5270` `unsettled_neighbor`, since only that raised post told its own. Under a raised wall with
arms over no such line, its post stays raised whatever the writes do to the wall above.

`R-NEAR-25`. A wall that an element sets above a wall and that is in place has no finding of its
own, since the plan does not write it. The game works its post out again only when one of its arms
or the block above it changes, as `R-NEAR-3` uses the word, and then from the arms it has and the
block that is above it once the plan is written. So while neither changes, it keeps the post the
snapshot holds, which is taken to match them as arms are. When one changes, the wall under it is
`AE5270` `unknown_neighbor` when that post turns on a block above that the snapshot gives no content,
and `unsettled_neighbor` when neither a pack nor the registry dump gives the shape of the block
above (`R-PLAN-308`), or when the post is then another than the snapshot holds. By this rule the wall
under it gets neither when its sides can form no line (`R-NEAR-24`), nor when the wall above has an
arm and has no two arms over both ends of a line that the wall under it can form, since that raises
the post under it whichever post the wall above has. In the second case `R-NEAR-21` still holds and
decides the finding: it judges the wall above in full, by the cells at its sides and by what is above
it, so where one of those is a block that a write can change, the wall under it is
`unsettled_neighbor` all the same. Walls in place one above another are each judged in this way for
the wall under them.

### Corners

`R-NEAR-5`. A family can declare a `corner`, as each stair of the vanilla pack does. It names three
properties of the block and the five values of the first:

| Member | Holds | For a stair |
|---|---|---|
| `property` | The property the corner rule predicts | `shape` |
| `facing` | The property whose value is the side the block faces, as `north`, `south`, `west` or `east` | `facing` |
| `half` | The property that two blocks must agree on to form a corner | `half` |
| `straight`, `inner_left`, `inner_right`, `outer_left`, `outer_right` | The values of `property` | The same words |

Any two blocks whose families declare a corner can form one, whichever packs declare them, as any
two stairs do in the game.

`R-NEAR-6`. The shape comes from the cells beside the block, by the first of these that holds.
Front is the side the block faces and back is the opposite side. A partner is a block with a corner
and an equal `half`. Left is a quarter turn counterclockwise from the front, seen from above.

1. The cell in front holds a partner that faces left or right, and the cell on the side opposite to
   where that partner faces holds no partner that faces the way the block does. The corner is
   outer: `outer_left` when the partner faces left, `outer_right` when it faces right.
2. The cell in back holds a partner that faces left or right, and the cell on the side where that
   partner faces holds no partner that faces the way the block does. The corner is inner:
   `inner_left` or `inner_right` in the same way.
3. The block is `straight`.

`R-NEAR-7`. The rule reads the `facing` and `half` of its neighbors and never their shape, so the
order in which blocks are planned does not matter. When it has to read a cell whose content is
unknown before one of the three holds, the property stays as the design sets it. It also stays so
when the registry dump does not give the block the property and all five values, or when the
block's `facing` is none of the four sides.

`R-NEAR-8`. A rule that reads the sturdy faces of a set cell reads the cell with its corner
predicted, since a corner changes which faces of a stair are full. A fence beside the full face of
an inner corner connects to it.

`R-NEAR-9`. A corner's property is listed by the family's mask, or the family is `AE8011`
`unmasked_connection`, as one with an unmasked connection rule is. A corner's property that a
connection rule or the post of the family also predicts is `AE8011` `predicted_corner`. Both are
checked with the connection rules (`R-PACK-16`).

### Blocks that no pack describes

`R-NEAR-10`. These properties of a block follow its neighbors:

- `north`, `south`, `west` and `east`, when the registry dump gives the block all four;
- `shape`.

The names are the registry dump's. The Engine does not know what the values mean, so a block that
uses such a name for something else is judged in the same way, and `R-NEAR-12` is the way out.

`R-NEAR-11`. A pack describes such a property when the block's family has a connection rule for it,
names it as the property of its `corner`, or lists it under `merge`.

`R-NEAR-12`. A block is undescribed where the design uses it with a property that follows its
neighbors, that no locked pack describes and that the design does not give. The design gives a
property by writing it: in the block string of a kit, in the `properties` of a `cells` element or
in the state of a part that a lowerer returns. A property that is written out is taken as the
author's word and planned as written.

`R-NEAR-13`. In a kit, an undescribed block is `AE2601` `undescribed_state`, placed at the string's
opening quote and naming the string, after `unlisted_block` and `invalid_state`, of which the
string has none. It is judged when the kit is read with a registry and the families of the site's
locked packs. A kit that is read with no registry, or without the families, does not get it. A
solve does not start over a kit with a finding (`R-KIT-23`), so it stops before it writes a file.

`R-NEAR-14`. In a design, an undescribed block is `AE5271` `undescribed_state`, placed at the name
of the element that sets it and naming the block. An element has one finding for each such block,
in code point order of their ids, however many of its cells hold the block. The element keeps its
cells, and the plan is written and blocks. A block that the registry dump does not list, or a state
it does not give, has only the finding for that (`AE5001`).

`R-NEAR-15`. The judgment looks at what the design uses, not at what the world holds. A block of
the snapshot that no element sets has no finding, whatever it is.

### Recipes

`R-NEAR-16`. The design recipe that a plan keeps for a later check copies `covered` and `corner`
with the other rules. Each is written only when a family declares one, so the recipe of a site
whose packs declare neither has the bytes it had before, and a recipe without them is still read.
`raises_post` and the connection rules are in every recipe already, so an arm (`R-NEAR-20`) needs
no member of its own. A recipe made with a pack whose fences and panes declare no `raises_post` is
read as it was.

### What a request masks

The game works out some properties of a block from the blocks around it, and reworks them when one
of those changes: the property of a family's `corner`, a stair's `shape`, and the property of its
`post`, a wall's `up`. A plan states both, as the game would settle them. How a request masks them
depends on the protocol of the server it goes to, and holds for each request the Engine sends to the
mod: an apply, each stage of a staged one, a fidelity run and a rollback.

`R-NEAR-18`. In a request to a server of protocol 0.3.0, the mask of each block whose family
declares a `corner` or a `post` lists those properties under `predicted` and does not list them
under `properties`, though the pack's mask does.

A comparison with expected content then ignores them, so a block that the game reshapes while the
request runs fails no expectation and is restored like any other (`R-SYNC-56`). A write keeps
nothing of them, so the written cell holds what its `write` gives (`R-SYNC-58`), and a cell of which
only a shape or a post differs is written (`R-SYNC-307`). What this gives up is that a check, a live
rollback's reading and a fidelity run compare under these masks too, and so take a stair that has
another shape, or a wall that has another post, for the same content.

`R-NEAR-17`. A server of protocol 0.2.0 takes no `predicted` (`R-SYNC-310`). A cell writes a block
over the same block when the content that the request expects there and the content that it writes
have one block id. When some cell of a request to such a server does so for a block whose family
declares a `corner`, the request's mask for that block does not list the corner's property. Every
other request to it lists it. The order of the units plays no part. A post is left out of an apply's
mask, unless the pack's mask names it.

The reason is that the mod keeps a cell's own value of each masked property when it writes the same
block there, and the game does not work the written cell out again. Under a masked shape, a stair
that a design turns or flips would keep the shape it had. Everywhere else the mask keeps a shape that
the game reworks while the request runs from failing an expectation, as when a corner that was built
on air is rolled back.

A receipt holds the masks that its request had. A rollback starts from the masks of the apply
receipt it undoes and takes the corner and post properties from the block pack data it reads
(`R-ROLLBACK-160`). A block with no mask in the apply gets none. When the site no longer locks the
pack, the rollback adds nothing, and a newer pack can only add.

`R-NEAR-19`. A rollback takes the receipt's masks to the form of the server it goes to, so that a
receipt made by either rule rolls back on either. To a server of 0.3.0, each corner and post
property goes under `predicted` and out of `properties`, and what the apply listed under `predicted`
stays there. To a server of 0.2.0, each property the apply listed under `predicted` goes back to
`properties`, after the names there, unless the apply writes that block over itself, where it is
left out. The rollback to that server then adds each post to `properties`, and adds the corner to a
mask that does not list it where none of the rollback's own cells writes a block over the same
block, which is the case of a live rollback that leaves each such cell. It takes no property out of
`properties`.

A receipt has no block pack data, so a reader holds a rollback's masks to the apply's by count
(`R-RCPT-33`). A rollback to a server of 0.2.0 therefore leaves the corner property out in one more
case: its family declares both a post and a corner, the rollback adds the post, and the apply, made
before the pack declared the corner, masked neither and wrote the block over no block of its own.

A check compares under the receipt's masks (`R-CHECK-51`). After a request to a server of 0.3.0
that compares no shape and no post. After a request to a server of 0.2.0 that writes a stair over
the same block, it compares the shape of every stair of that block in the receipt.

The Engine also reads the world before it sends a request: the cells a plan confirms, and the
supports that earlier stages wrote. To a server of 0.3.0 it compares them under the request's masks,
so that a corner or post the game has worked out again is no difference. A wall of a run that a
later write of its stage lowered still holds up the torch of the next stage. To a server of 0.2.0 it
compares them under the packs' masks. A support that is gone, or holds another block that no
`transition` of the masks allows, is a difference under either.

The limits on a server of 0.2.0. A request that writes a stair over the same block compares the
shape of every stair of that block that it reaches. When the game has reshaped one since its content
was planned or recorded, the request fails with `EXPECTATION_FAILED` at that stair. Two things
reshape one:

- An earlier unit of the same request that writes beside it. A ring of eight stairs written upside
  down over itself is such a request. So is a rollback that takes down a stair of any kind and then
  turns the stair it shaped back.
- The rollback of a later stage, when the shape that an earlier stage wrote comes from a stair that
  the later stage built. On a sandbox the rollback of the earlier stage then fails. A live rollback
  reads the world first, takes the reshaped stair for one that someone changed, and leaves it.

An apply that changes joined walls in place can fail the same way at a wall's post, which an earlier
unit beside the wall has raised or lowered. A failed request restores the cells it wrote, except one
that the game reshaped while it was restoring: the mod takes that one for changed by someone else,
and lists it as skipped. A later stage that stands on a wall whose post the game has lowered since
an earlier stage wrote it is refused with `stage_support_changed`, since the pack's mask does not
list the post.

Two limits remain that a server of 0.3.0 does not remove, because they follow from masks that
receipts already hold:

- A live rollback reads the world and judges it under the receipt's masks. With a receipt that lists
  no shape for a stair, one made on a server of 0.2.0 by writing that block over itself, it takes a
  stair that the game reshaped for one that someone changed and leaves it, on a server of 0.3.0 too.
- A receipt made on a server of 0.3.0 and rolled back live on one of 0.2.0 can fail at a stair with
  `EXPECTATION_FAILED`: the reading ignores a shape that the request then compares. The failed
  request can leave some stairs turned back, those that the game reshaped while the mod was
  restoring them. Every retry then leaves those as they are and fails at the same place. The way out
  is to update that server's mod to 0.3.0 and run the rollback again.

## The vanilla pack

The pack's source lists every block with the properties and values of a stair as `stairs`, and the
generator fails when the registry dump has one that is missing. A stair's mask lists `shape`, which
a request to a server of 0.3.0 lists under `predicted` (`R-NEAR-18`) and one to a server of 0.2.0
leaves out when it writes that stair's block over itself (`R-NEAR-17`). Each rule for a side of a
wall has `covered` `tall`. Bars, panes, the wooden fences and the nether brick fence declare
`raises_post` beside their connection rules (`R-NEAR-20`), since the post in their middle covers the
post of a wall and their arms cover its sides.

The pack does not describe rails, redstone wire, tripwire, mushroom blocks and stems, chorus
plants, glow lichen, sculk veins, vines or fire. A design that uses one writes its sides or shape
out, as in `minecraft:rail[shape=east_west]`.

`R-NEAR-26`. The pack also declares a family for every block of its registry dump with a property
`snowy`, `grass_block`, `mycelium` and `podzol` in 1.20.1, and the generator takes the list from the
dump. Its mask names `snowy` under `properties` and lists no `transition`, so dirt and grass stay
different blocks, and the source does not list these blocks. The game sets `snowy` from the block
above. A transaction that takes a snow layer off such a block, or lays one on it, changes the
property before the mod checks the block's cell against its `expect` (`R-SYNC-59`, `R-SYNC-61`), so
if the property were compared, a plan that also writes that cell could not be applied. A cell that
differs only in `snowy` is in place, so nothing is written to it, and a write over the same block
keeps the value the world holds (`R-SYNC-56`, `R-SYNC-58`). A receipt whose request sent this mask
is read without the property by drift, check and rollback. A cell that a receipt only adopted, and
that no earlier receipt of the site wrote, is still compared exactly, so snow that comes or thaws
there is drift. A receipt keeps the masks its request sent, so one made without this mask still
compares the property.

## Cases

The implementation adds the cases below and names here the requirement each one shows.

| Fixture | Case | What it holds | Shows |
|---|---|---|---|
| `block-packs` | `covered-wall` | A wall whose rules have `covered` | `R-NEAR-1` |
| `block-packs` | `invalid-members-covered-up` | `covered` on a rule for `up` | `R-NEAR-1` |
| `block-packs` | `corner` | A stair with a `corner` | `R-NEAR-5` |
| `block-packs` | `invalid-members-corner` | A `corner` without `outer_left` | `R-NEAR-5` |
| `block-packs` | `unmasked-corner` | A corner whose property the mask leaves out | `R-NEAR-9` |
| `block-packs` | `predicted-corner` | A corner whose property a connection rule or a post predicts too | `R-NEAR-9` |
| `plan-directory` | `covered-walls` | A wall under a wall that runs the same way, one that crosses it and one that ends on it | `R-NEAR-2`, `R-NEAR-3`, `R-NEAR-4` |
| `plan-directory` | `covered-walls` | A wall under a full block, a bottom slab, a top slab and a torch | `R-NEAR-2` |
| `plan-directory` | `stair-corners` | A stair run that turns a corner each way, inside and outside, in both halves | `R-NEAR-6` |
| `plan-directory` | `stair-corners` | A stair beside one in the snapshot, and one at the edge of the chunks that were read | `R-NEAR-7` |
| `plan-directory` | `stair-corners` | A fence beside the full face of an inner corner | `R-NEAR-8` |
| `plan` | `blocking-undescribed` | An element with a block that no pack describes, and one that writes the same block's sides out | `R-NEAR-12`, `R-NEAR-14` |
| `plan` | `planned-beside-undescribed` | An undescribed block in the snapshot beside a planned fence | `R-NEAR-15` |
| `kits` | `undescribed`, `written-state` | A kit with an undescribed fence, stair and rail, and the same kit with their properties written out | `R-NEAR-10`, `R-NEAR-12`, `R-NEAR-13` |
| `kits` | `no-families` | A kit read with a registry and no families | `R-NEAR-13` |
| `plan-directory` | `turned-stairs` | A plan that writes one stair over another and builds a corner on air | `R-NEAR-17` |
| `apply` | `applied-turned-stairs` | The apply of that plan to a server of 0.2.0, whose mask for the stair lists no shape | `R-NEAR-17` |
| `apply` | `applied-turned-stairs-predicted` | The apply of that plan to a server of 0.3.0, whose mask for the stair lists `shape` under `predicted` | `R-NEAR-18` |
| `rollback` | `live-rolled-back-turned-stairs` | A live rollback that leaves the turned stair, whose mask lists the shape again | `R-NEAR-17` |
| `rollback` | `rolled-back-turned-stairs-old-receipt` | The receipt of `applied-turned-stairs` rolled back on a sandbox of 0.3.0 | `R-NEAR-19` |
| `rollback` | `rolled-back-turned-stairs-old-server` | The receipt of `applied-turned-stairs-predicted` rolled back on a sandbox of 0.2.0 | `R-NEAR-19` |
| `check` | `landed-predicted-shape` | A check under the receipt of `applied-turned-stairs-predicted` of a world where a stair has another shape | `R-NEAR-18` |
| `check` | `differs-turned-stair-shape` | The same world under the receipt of `applied-turned-stairs`, which lists no shape | `R-NEAR-17` |
| `neighbor-states` | `wall-posts` | The post of a wall for every set of arms of the block above and every set of sides the wall connects on | `R-NEAR-2`, `R-NEAR-20` |
| `plan-directory` | `capped-walls` | A fence, a pane and bars on the middle, the end and the corner of a wall, and lines of them that run along a wall and cross one | `R-NEAR-2`, `R-NEAR-20` |
| `plan-directory` | `capped-walls` | A slab and a stair that no element sets beside a wall, and a wall under a fence that no element sets with no write near it | `R-NEAR-21`, `R-NEAR-22`, `R-NEAR-23` |
| `plan` | `blocking-post-unset-cap` | A write beside a fence that no element sets, above a straight wall | `R-NEAR-21` |
| `plan` | `blocking-post-turned-stair` | A write that turns a stair that no element sets, beside a wall | `R-NEAR-23` |
| `plan` | `blocking-post-gate` | A fence gate above a straight wall | `R-NEAR-20` |
| `plan` | `blocking-post-shape`, `blocking-post-causes` | A fence above a straight wall in a site on a vanilla pack that declares no `raises_post` for it | `R-NEAR-16` |
| `plan` | `blocking-post-turned-cap` | A write that turns a stair beside a fence that the design sets, above a straight wall | `R-NEAR-21`, `R-NEAR-23` |
| `plan` | `blocking-post-replaced-stair` | A fence that replaces the stair which gave the stair beside it its shape | `R-NEAR-21`, `R-NEAR-23` |
| `plan` | `kept-cap-arms` | Fences in place above walls, whose arms are not what their neighbors give | `R-NEAR-3` |
| `plan` | `blocking-post-kept-stair` | A stair that the design sets as it stands and that turns with another, beside a fence that no element sets | `R-NEAR-21`, `R-NEAR-23` |
| `plan` | `blocking-post-kept-fence` | A fence in place that takes arms from writes, above a wall that no element sets | `R-NEAR-21` |
| `plan` | `blocking-post-edge-raised` | A wall with a side in a chunk that was not read, under a raised wall that no element sets and a write lowers | `R-NEAR-24` |
| `plan` | `blocking-post-kept-wall` | A wall under a wall in place whose post the game works out again, under a fence gate that the plan writes | `R-NEAR-25` |

The expected states of the corner and wall cases are worked out from `R-NEAR-2`, `R-NEAR-6` and
`R-NEAR-20` and from the game's `WallBlock` and `StairBlock` of 1.20.1, not copied from a plan.
`:sync-mod-1.20.1:conformance` asks the game's own classes for every row of `wall-posts`, and
`:engine:test` asks a plan with the vanilla pack for the same rows.

`R-NEAR-26` has no fixture case. `:build-logic:test` shows the families the generator writes,
`:sync-core:test` the expect check after an earlier unit changes a masked property and a compared
one, and `:engine:test` the masks and expects of an apply with the vanilla pack and of its
rollback.
