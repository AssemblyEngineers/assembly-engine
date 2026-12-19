# member-typo

A misspelled member: the misspelling is unknown, and the member it was meant to be is missing.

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
  blok = "minecraft:stone"
}
```

## Diagnostics

### AE2003 missing at `floor.ae` 1:1 (error, source)

Before: The member block is missing.

After:

> `cells floor` is missing `block`, and `blok` on line 6 looks like `block` misspelled.
> Rename `blok` to `block`; that clears this finding and the one on `blok`.

Facts:

- member = block
- block = cells floor
- declared_members = `box` (BOX), `block` (RESOURCE_ID), `adopt` (ADOPTION), `properties` (PROPERTIES)
- expected_type = RESOURCE_ID
- misspelled_as = blok

Next steps:

1. Rename `blok` to `block`; that clears this finding and the one on `blok`.

Related:

- `floor.ae` 6:3: This is the root cause: The member blok is unknown.

Code actions:

- (preferred) Rename `blok` to `block`: The value written for `blok` becomes the value of `block`.

Root cause: AE2003 unknown

Details:

- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.

### AE2003 unknown at `floor.ae` 6:3 (error, source)

Before: The member blok is unknown.

After:

> `cells floor` has no member `blok`. Did you mean `block`, a resource id in quotes, such as `"minecraft:stone"`?
> Rename `blok` to `block`.

Facts:

- member = blok
- block = cells floor
- declared_members = `box` (BOX), `block` (RESOURCE_ID), `adopt` (ADOPTION), `properties` (PROPERTIES)

Next steps:

1. Rename `blok` to `block`.

Code actions:

- (preferred) Rename `blok` to `block`: The value written for `blok` becomes the value of `block`.

Details:

- An unknown member is refused rather than ignored, so a misspelled name cannot silently leave out part of a design.
- Each block type and each box has a fixed set of members, and every one of them is required. An unknown member is refused because a misspelled name would otherwise be ignored, and a repeated member is refused because the design would not say which value it means.
