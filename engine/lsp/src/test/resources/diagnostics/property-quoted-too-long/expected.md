# property-quoted-too-long

A quoted property value longer than 64 characters. Removing the quotes would only lead to wrong_type, so it is wrong_type and offers no unquote fix.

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
    facing = "nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn"
  }
}
```

## Diagnostics

### AE2004 wrong_type at `door.ae` 8:14 (error, source)

Before: The value of facing is not accepted: wrong_type.

After:

> `facing` in the `properties` of `cells door` must be a word, or a whole number for its value, of at most 64 characters, but it is the string `"nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn"`.
> Write `facing = north` with the word or the number the block property takes, without quotes or brackets.

Facts:

- member = facing
- expected_type = 
- actual = the string `"nnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnnn"`

Next steps:

1. Write `facing = north` with the word or the number the block property takes, without quotes or brackets.

Details:

- Each member takes one kind of value: an integer, a decimal or a fraction (only for a member that declares a number), a string, a list of three integers, a list of integers or a box. A resource id names its namespace, such as minecraft:stone, and has at most 256 characters, its namespace and colon included. A member that names an element holds a word, such as pulse_2, in lower case letters, digits and underscores, and so do the slot of a part element and a member that takes a choice. A string where a word belongs is quoted word, and a word where a string belongs is wrong type, and each has a mechanical fix that removes or adds the quotes. A box's min is at or below its max on every axis. The language member names a version this engine reads. The adopt member names the cells an element adopts, and in_place, the cells that already hold what the element sets, is the only value this engine reads. The look member of a view block names the direction ae render looks from, top or iso.
