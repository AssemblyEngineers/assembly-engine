# block-type-typo

A misspelled kernel block type.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`floor.ae`

```
cels floor {
  box = {
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

### AE2002 not_accepted at `floor.ae` 1:1 (error, source)

Before: The cels block is not accepted: not_accepted.

After:

> `cels` is not a block type here. Did you mean `cells`?
> Change `cels` to `cells`.

Facts:

- block_type = cels
- file = floor.ae
- visible_block_types = cells, downgrade, owns, protection, settings, view

Next steps:

1. Change `cels` to `cells`.
2. Use one of the block types this file accepts: `cells`, `downgrade`, `owns`, `protection`, `settings`, `view`. A kind of another component becomes available once its id is in `uses` in `world.ae` and the component is locked in `world.lock`.

Code actions:

- (preferred) Change `cels` to `cells`: The block becomes a `cells` block, with the members that type declares.

Details:

- world.ae holds only the world block and assembly.ae only the assembly block, and design files hold elements: cells and protection blocks, and blocks of an element kind that a component in uses in world.ae registers. not_accepted is a block whose type the language does not accept in its file, which is refused rather than ignored, so a misspelled type cannot silently drop part of a design. ambiguous is a block of a design file whose type two or more components in uses register, so no one component's kind can be chosen for it.
