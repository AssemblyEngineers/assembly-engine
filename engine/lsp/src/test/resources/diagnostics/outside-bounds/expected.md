# outside-bounds

An element whose box reaches past the site's bounds, with both stored files selected.

## Context

- Stored files selected: both
- Snapshot: loaded bda553f6
- Registry: loaded 0fd2c7ae
- Checks: components passed, source problems, references blocked, registry passed, world blocked

## Source

`floor.ae`

```
cells floor {
  box = {
    min = [0, 0, 0]
    max = [20, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

### AE3001 outside_bounds at `floor.ae` 2:3 (error, source)

Before: The element's box reaches outside the site's bounds.

After:

> `cells floor` reaches outside the site's bounds on x: it covers 0 to 20, the site 0 to 15. A plan may only set cells inside the bounds in `site.ae`.
> Move or shrink the element so it fits, or widen `bounds` in `site.ae` if the site really is larger. Which one is right is your decision.

Facts:

- outside = x: it covers 0 to 20, the site 0 to 15

Next steps:

1. Move or shrink the element so it fits, or widen `bounds` in `site.ae` if the site really is larger. Which one is right is your decision.

Details:

- The site's bounds are the cells the site may write. A plan never writes outside them, so an element whose box reaches past them is refused before any cell is planned.
