# inverted-box

A box whose min is above its max on one axis.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`floor.ae`

```
cells floor {
  box = {
    min = [0, 4, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

### AE2004 inverted_box at `floor.ae` 2:3 (error, source)

Before: The value of box is not accepted: inverted_box.

After:

> The box of `cells floor` is inverted on y (min 4, max 0). A box's `min` must be at or below its `max` on every axis.
> Swap `min` and `max` on that axis if the corners are right but in the wrong order, or correct the number that is wrong.

Facts:

- member = box
- expected_type = BOX
- inverted_axes = y (min 4, max 0)

Next steps:

1. Swap `min` and `max` on that axis if the corners are right but in the wrong order, or correct the number that is wrong.

Code actions:

- Swap min and max on the inverted axis: The box then covers the cells between the two corners as written. If one number is a typo instead, correct that number rather than swapping.

Details:

- Each member takes one kind of value: an integer, a decimal or a fraction (only for a member that declares a number), a string, a list of three integers, a list of integers or a box. A resource id names its namespace, such as minecraft:stone, and has at most 256 characters, its namespace and colon included. A member that names an element holds a word, such as pulse_2, in lower case letters, digits and underscores, and so do the slot of a part element and a member that takes a choice. A string where a word belongs is quoted word, and a word where a string belongs is wrong type, and each has a mechanical fix that removes or adds the quotes. A box's min is at or below its max on every axis. The language member names a version this engine reads. The adopt member names the cells an element adopts, and in_place, the cells that already hold what the element sets, is the only value this engine reads. The look member of a view block names the direction ae render looks from, top or iso.
