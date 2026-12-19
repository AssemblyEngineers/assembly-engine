# member-missing

A required member left out, which needs a value only the author can choose.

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
}
```

## Diagnostics

### AE2003 missing at `floor.ae` 1:1 (error, source)

Before: The member block is missing.

After:

> `cells floor` is missing `block`, a resource id in quotes, such as `"minecraft:stone"`.
> Add `block` with the value you mean. The value shown is a placeholder: no edit is offered because only you know what it should be.

Facts:

- member = block
- block = cells floor
- declared_members = `box` (BOX), `block` (RESOURCE_ID), `adopt` (ADOPTION), `properties` (PROPERTIES)
- expected_type = RESOURCE_ID

Next steps:

1. Add `block` with the value you mean. The value shown is a placeholder: no edit is offered because only you know what it should be.

   ```
   cells floor {
     box = {
       min = [0, 0, 0]
       max = [15, 0, 15]
     }
     block = "<namespace>:<block>"
   }
   ```

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.
