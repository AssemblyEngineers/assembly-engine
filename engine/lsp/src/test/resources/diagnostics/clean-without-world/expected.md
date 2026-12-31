# clean-without-world

A correct world with no stored file selected: no diagnostic, every source check passed, and the world checks are reported as unavailable rather than passed.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source passed, references passed, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`floor.ae`

```
cells floor {
  box = {
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

None.
