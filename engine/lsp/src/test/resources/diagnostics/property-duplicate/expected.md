# property-duplicate

A property of a properties member given twice.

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
    open = true
    open = false
  }
}
```

## Diagnostics

### AE2003 duplicate at `door.ae` 8:5 (error, source)

Before: The member open is duplicate.

After:

> The `properties` of `cells door` give `open` 2 times (line 8, line 9), so the design does not say which value applies.
> Keep the `open` you mean and delete the others. This is your choice, so no edit is offered.

Facts:

- member = open
- block = cells door
- occurrences = 2

Next steps:

1. Keep the `open` you mean and delete the others. This is your choice, so no edit is offered.

Related:

- `door.ae` 9:5: `open` is also given here.

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.

### AE2003 duplicate at `door.ae` 9:5 (error, source)

Before: The member open is duplicate.

After:

> The `properties` of `cells door` give `open` 2 times (line 8, line 9), so the design does not say which value applies.
> Keep the `open` you mean and delete the others. This is your choice, so no edit is offered.

Facts:

- member = open
- block = cells door
- occurrences = 2

Next steps:

1. Keep the `open` you mean and delete the others. This is your choice, so no edit is offered.

Related:

- `door.ae` 8:5: `open` is also given here.

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.
