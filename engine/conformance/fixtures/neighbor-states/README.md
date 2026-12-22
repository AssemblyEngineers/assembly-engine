# Properties that follow a block's neighbors

The game works some of a block's properties out from the blocks around it: which sides of a wall
connect and how high, and whether a stair turns a corner. The plan predicts them from what the
locked block packs declare, so that it writes the state the game would settle on. A block whose
neighbors decide its state in a way that no pack describes stops the plan, unless the author wrote
that state out.

The `block-packs` fixtures cover how a pack is read. These rules cover what the two newer
declarations, `covered` and `corner`, predict, which blocks count as undescribed and when a request
masks a corner's property.

## Rules

### Sides that something covers

`R-NEAR-1`. A connection rule can have `covered`: the value its property takes when the neighbor
matches and the block above covers that side. For a wall of the vanilla pack it is `tall`, beside
`low` for a side that connects and `none` for one that does not. A rule whose direction is `up` or
`down` cannot have it, which the schema says.

`R-NEAR-2`. The block above covers a side in two cases:

- its family has a `post`, and its own side property for the same direction is at another value
  than that rule's `unconnected`, as when one wall stands on another and both run the same way;
- the registry dump gives its state a sturdy `down` face, as a full block, a bottom slab or an
  upright stair has.

Any other content above covers nothing, and the side takes `connected`. That is right for air, a
liquid, a torch, a sign or a top slab. The registry dump does not give the shape of a block such as
a fence or leaves, so a side under one can be planned `low` where the game makes it `tall`. The
mask lists the property (`R-PACK-15`), so neither a check nor an apply takes that for a
difference.

`R-NEAR-3`. The content above is what the design leaves there: a set cell with its predicted sides,
or else what the snapshot holds. When it is unknown, the side takes `connected`. Whether a side of
the wall above connects never depends on what is above that wall, so a column of walls is worked
out one cell at a time.

`R-NEAR-4`. `covered` changes no post. The post rule reads whether a side connects, and a side that
is covered connects.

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

### What a request masks

`R-NEAR-17`. A cell writes a block over the same block when the content that the request expects
there and the content that it writes have one block id. When some cell of a request does so for a
block whose family declares a `corner`, the request's mask for that block does not list the corner's
property. Every other request lists it. This holds for each request the Engine sends to the mod: an
apply, each stage of a staged one, a fidelity run and a rollback. The order of the units plays no
part.

The reason is that the mod keeps a cell's own value of each masked property when it writes the same
block there (`R-SYNC-58`), and the game does not work the written cell out again. Under a masked
shape, a stair that a design turns or flips would keep the shape it had. Everywhere else the mask
keeps a shape that the game reworks while the request runs from failing an expectation, as when a
corner that was built on air is rolled back.

A receipt holds the masks that its request had. A rollback starts from the masks of the apply
receipt it undoes and takes the corner properties from the block pack data it reads for the posts
(`R-ROLLBACK-160`). Where none of its own cells writes a block over the same block, it adds that
block's corner property to a mask that does not list it. That is the case of a live rollback that
leaves each such cell. It takes no property out, so a corner property that the apply masked stays
masked. A block with no mask in the apply gets none. When the site no longer locks the pack, the
rollback adds nothing, and a newer pack can only add.

A receipt has no block pack data, so a reader takes one added property in a rollback's mask for any
block, and a second only for a block that the apply writes over the same block and the rollback
does not (`R-RCPT-33`). A rollback therefore leaves the corner property out in one more case: its
family declares both a post and a corner, the rollback adds the post, and the apply, made before the
pack declared the corner, masked neither and wrote the block over no block of its own.

A check compares under the receipt's masks (`R-CHECK-51`), so after a request that writes a stair
over the same block it also compares the shape of every stair of that block in the receipt. The
comparisons the Engine makes before it sends a request, of the cells a plan confirms and of the
supports of earlier stages, use the packs' masks, since they write nothing.

The limits of the rule. A request that writes a stair over the same block compares the shape of
every stair of that block that it reaches. When the game has reshaped one since its content was
planned or recorded, the request fails with `EXPECTATION_FAILED` at that stair. Two things reshape
one:

- An earlier unit of the same request that writes beside it. A ring of eight stairs written upside
  down over itself is such a request. So is a rollback that takes down a stair of any kind and then
  turns the stair it shaped back.
- The rollback of a later stage, when the shape that an earlier stage wrote comes from a stair that
  the later stage built. On a sandbox the rollback of the earlier stage then fails. A live rollback
  reads the world first, takes the reshaped stair for one that someone changed, and leaves it.

A failed request restores the cells it wrote, except one that the game reshaped while it was
restoring: the mod takes that one for changed by someone else, and lists it as skipped. Removing
these limits needs the mod to tell a property that a comparison ignores from one that a write keeps,
which this rule does not ask for.

## The vanilla pack

The pack's source lists every block with the properties and values of a stair as `stairs`, and the
generator fails when the registry dump has one that is missing. A stair's mask lists `shape`, which
a request leaves out when it writes that stair's block over itself (`R-NEAR-17`). Each rule for a
side of a wall has `covered` `tall`.

The pack does not describe rails, redstone wire, tripwire, mushroom blocks and stems, chorus
plants, glow lichen, sculk veins, vines or fire. A design that uses one writes its sides or shape
out, as in `minecraft:rail[shape=east_west]`.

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
| `apply` | `applied-turned-stairs` | The apply of that plan, whose mask for the stair lists no shape | `R-NEAR-17` |
| `rollback` | `live-rolled-back-turned-stairs` | A live rollback that leaves the turned stair, whose mask lists the shape again | `R-NEAR-17` |

The expected states of the corner and wall cases are worked out from `R-NEAR-2` and `R-NEAR-6` and
from the game's `WallBlock` and `StairBlock` of 1.20.1, not copied from a plan.
