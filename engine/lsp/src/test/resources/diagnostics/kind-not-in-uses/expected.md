# kind-not-in-uses

Blocks of a kind whose component is locked but missing from the world's `uses`.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`podium.ae`

```
plinth podium {
  at = {
    min = [2, 0, 2]
    max = [2, 1, 2]
  }
  level = 2
}
```

`site.ae`

```
site yard {
  language = 1
  dimension = "minecraft:overworld"
  bounds = {
    min = [0, -8, 0]
    max = [47, 15, 15]
  }
  uses = []
}
```

## Diagnostics

### AE2002 not_accepted at `podium.ae` 1:1 (error, source)

Before: The plinth block is not accepted: not_accepted.

After:

> `plinth` is a kind of `fixture.shapes`, which is locked but not in the world's `uses`, so this file cannot use it.
> Add `"fixture.shapes"` to `uses` in `site.ae`.

Facts:

- block_type = plinth
- file = podium.ae
- component = fixture.shapes

Next steps:

1. Add `"fixture.shapes"` to `uses` in `site.ae`.

Code actions:

- (preferred) Add `fixture.shapes` to the world's uses: Every design file of the assembly can then use the kinds `fixture.shapes` registers.

Details:

- world.ae holds only the world block and assembly.ae only the assembly block, and design files hold elements: cells and protection blocks, and blocks of an element kind that a component in uses in world.ae registers. not accepted is a block whose type the language does not accept in its file, which is refused rather than ignored, so a misspelled type cannot silently drop part of a design. ambiguous is a block of a design file whose type two or more components in uses register, so no one component's kind can be chosen for it.
