# property-name-too-long

A property name longer than 64 characters, the most a block state carries. The advice is about the name and does not tell the author to keep it.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`door.ae`

```
cells door {
  box = {
    min = [5, 1, 1]
    max = [5, 2, 1]
  }
  block = "minecraft:oak_door"
  properties = {
    nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn = north
  }
}
```

## Diagnostics

### AE2004 wrong_type at `door.ae` 8:5 (error, source)

Before: The value of nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn is not accepted: wrong_type.

After:

> A property name in the `properties` of `cells door` is 65 characters long, but a block state carries at most 64.
> Use the name the block's property has, which is at most 64 characters.

Facts:

- member = nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn
- expected_type = 
- actual = the word `nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn`

Next steps:

1. Use the name the block's property has, which is at most 64 characters.

Details:

- Each member takes one kind of value: an integer, a decimal or a fraction (only for a member that declares a number), a string, a list of three integers, a list of integers or a box. A resource id names its namespace, such as minecraft:stone, and has at most 256 characters, its namespace and colon included. A member that names an element holds a word, such as pulse_2, in lower case letters, digits and underscores, and so do the slot of a part element and a member that takes a choice. A string where a word belongs is quoted word, and a word where a string belongs is wrong type, and each has a mechanical fix that removes or adds the quotes. A box's min is at or below its max on every axis. The language member names a version this engine reads. The adopt member names the cells an element adopts, and in_place, the cells that already hold what the element sets, is the only value this engine reads. The look member of a view block names the direction ae render looks from, top or iso.
