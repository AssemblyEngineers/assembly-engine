# invalid-state-value

A value the block does not accept for a property it has, near one it does.

## Context

- Stored files selected: both
- Snapshot: loaded bda553f6
- Registry: loaded 0fd2c7ae
- Checks: components passed, source passed, references passed, registry passed, world problems

## Source

`floor.ae`

```
cells floor {
  box = {
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:grass_block"
  properties = { snowy = ture }
}
```

## Diagnostics

### AE5001 invalid_state at `floor.ae` 1:7 (error, source)

Before: The cells of floor cannot be planned: invalid_state.

After:

> `cells floor` sets `snowy` to `ture`, which `minecraft:grass_block` does not accept for it. It accepts one of `true`, `false`. Did you mean `true`?
> Use `true`.

Facts:

- block = minecraft:grass_block
- property = snowy
- value = ture

Next steps:

1. Use `true`.

Related:

- `floor.ae` 7:26: The value the block does not accept for `snowy`.

Code actions:

- (preferred) Use `true`: The element sets `snowy` to `true`, which `minecraft:grass_block` accepts.

Details:

- The plan of this engine build writes listed blocks in states the registry dump gives, over content the stored snapshot gives, inside the assembly's bounds. A cells element writes its block in the default state the registry dump gives, with each property its properties member names set to the value given, or for a block two cells tall its lower and upper halves of that state in pairs of cells from the bottom of each column, with the default payload of its block pack family when the block has a block entity, and an extension element writes a block with a block entity with that default payload too, with the tags its part's payload text gives replaced when the family's design_set names them. An element whose cells would break one of those gets no cells rather than wrong ones, and the plan blocks: unlisted_block is a block the registry dump does not list, invalid_state a property its block does not have or a value the property does not take, block_entity a block with a block entity whose family, if any, declares no default_payload, and no_block_entity a cells element's block with no block entity whose family declares one, so the block pack and the registry dump disagree, or an extension element's part that gives a payload text to a block with no block entity. undeclared_field is a part whose payload text names a tag that its family's design_set does not name, or whose family has no design_set, and field_type a part whose payload text gives a design-set tag another type than the family's default_payload has there, or a list with elements of another type than the default's list has. lone_half is a cells element's block two cells tall, one whose state has a partner in the registry dump, in a box an odd number of cells tall, which leaves one cell of each column without its other half, or a block whose registry dump gives no single partner state to set as the other half, or any element one of whose written cells, in the plan made of the cells of every element, leaves a half alone: it clears or replaces one half of a two-cell block in the stored snapshot and not the other, or sets a half beside one that is not its other half. The game would turn such a half to air in the tick it is written. protected is a cell in the box of a protection of the assembly's dimension that does not name the element in its allows member, outside_bounds is a cell an extension element sets outside the assembly's bounds, and unknown_content is a cell outside the stored snapshot's box or height, or in a chunk it did not read, whose content the plan cannot name as the cell's from. Otherwise the plan writes each cell the element gives content that does not already hold it, taken with the properties its block pack family's connection rules predict, and leaves out each cell that does, while a cell that another element also sets takes the content composition across elements gives it. A cell holds that content when the content the stored snapshot gives it equals it once the properties and payload tags its block's mask names are left out. An element every cell of which holds it, and an element that sets no cell, gets the warning AE5007 and not this finding. claimed is an element with no other cause that owns a cell it writes under a scoped role while the index holds at the cell a live record of another scoped role, a second active claim, which a cell cannot have, unless the element that holds that record is one the plan releases, whose records the apply retires first. A live record of an element the assembly no longer has is no cause: the plan releases the element, and the apply retires its records. ae plan reads the index and the receipt store for claimed and for the releases, and refuses with AE6008 or AE5003 when it cannot read them. The finding is placed at the element's name.
