# member-duplicate

A member given twice with different values, a decision only the author can make.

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
  block = "minecraft:stone"
  block = "minecraft:dirt"
}
```

## Diagnostics

### AE2003 duplicate at `floor.ae` 6:3 (error, source)

Before: The member block is duplicate.

After:

> `cells floor` gives `block` 2 times, so the design does not say which value applies: line 6 says `"minecraft:stone"`; line 7 says `"minecraft:dirt"`.
> Keep the `block` you mean and delete the others. This is your choice, so no edit is offered.

Facts:

- member = block
- block = cells floor
- declared_members = `box` (BOX), `block` (RESOURCE_ID), `adopt` (ADOPTION), `properties` (PROPERTIES)
- occurrences = 2

Next steps:

1. Keep the `block` you mean and delete the others. This is your choice, so no edit is offered.

Related:

- `floor.ae` 7:3: `block` is also given here.

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.

### AE2003 duplicate at `floor.ae` 7:3 (error, source)

Before: The member block is duplicate.

After:

> `cells floor` gives `block` 2 times, so the design does not say which value applies: line 6 says `"minecraft:stone"`; line 7 says `"minecraft:dirt"`.
> Keep the `block` you mean and delete the others. This is your choice, so no edit is offered.

Facts:

- member = block
- block = cells floor
- declared_members = `box` (BOX), `block` (RESOURCE_ID), `adopt` (ADOPTION), `properties` (PROPERTIES)
- occurrences = 2

Next steps:

1. Keep the `block` you mean and delete the others. This is your choice, so no edit is offered.

Related:

- `floor.ae` 6:3: `block` is also given here.

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.
