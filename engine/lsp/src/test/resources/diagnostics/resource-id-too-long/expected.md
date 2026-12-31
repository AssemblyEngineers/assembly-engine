# resource-id-too-long

A block id of 257 characters, one more than a resource id may have: the message gives its length and the limit, and no edit is offered.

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
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefg"
}
```

## Diagnostics

### AE2004 malformed_resource_id at `floor.ae` 6:11 (error, source)

Before: The value of block is not accepted: malformed_resource_id.

After:

> `block` of `cells floor` holds a string of 257 characters, which is not a resource id: a resource id has at most 256 characters, its namespace and colon included.
> Write the id of the thing you mean, which is shorter than what the string holds.

Facts:

- member = block
- expected_type = RESOURCE_ID
- actual = the string `"minecraft:abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefg"`

Next steps:

1. Write the id of the thing you mean, which is shorter than what the string holds.

Details:

- Each member takes one kind of value: an integer, a decimal or a fraction (only for a member that declares a number), a string, a list of three integers, a list of integers or a box. A resource id names its namespace, such as minecraft:stone, and has at most 256 characters, its namespace and colon included. A member that names an element holds a word, such as pulse_2, in lower case letters, digits and underscores, and so do the slot of a part element and a member that takes a choice. A string where a word belongs is quoted word, and a word where a string belongs is wrong type, and each has a mechanical fix that removes or adds the quotes. A box's min is at or below its max on every axis. The language member names a version this engine reads. The adopt member names the cells an element adopts, and in_place, the cells that already hold what the element sets, is the only value this engine reads. The look member of a view block names the direction ae render looks from, top or iso.
