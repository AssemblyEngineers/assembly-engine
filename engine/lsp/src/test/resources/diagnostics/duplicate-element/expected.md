# duplicate-element

Two design files declare an element of the same name.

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
}
```

`upper.ae`

```
cells floor {
  box = {
    min = [0, 8, 0]
    max = [15, 8, 15]
  }
  block = "minecraft:dirt"
}
```

## Diagnostics

### AE2005 duplicate_name at `floor.ae` 1:7 (error, source)

Before: Another block of the design files is also named floor.

After:

> More than one block is named `floor`: `cells floor` in `floor.ae` line 1 and `cells floor` in `upper.ae` line 1. Element names are shared by all design files, so a reference to `floor` would be ambiguous.
> Rename all but one of them, and update any member that names the renamed element. The new name is your choice, so no edit is offered.

Facts:

- name = floor

Next steps:

1. Rename all but one of them, and update any member that names the renamed element. The new name is your choice, so no edit is offered.

Related:

- `upper.ae` 1:7: Also named `floor`.

Details:

- The name of an element or a protection identifies it across the whole assembly, in plans, ownership and findings. Two blocks of one name in the design files, in one file or in two, would make every reference to that name ambiguous, so cells, protection and view blocks share one set of names. The two headers have separate names.

### AE2005 duplicate_name at `upper.ae` 1:7 (error, source)

Before: Another block of the design files is also named floor.

After:

> More than one block is named `floor`: `cells floor` in `floor.ae` line 1 and `cells floor` in `upper.ae` line 1. Element names are shared by all design files, so a reference to `floor` would be ambiguous.
> Rename all but one of them, and update any member that names the renamed element. The new name is your choice, so no edit is offered.

Facts:

- name = floor

Next steps:

1. Rename all but one of them, and update any member that names the renamed element. The new name is your choice, so no edit is offered.

Related:

- `floor.ae` 1:7: Also named `floor`.

Details:

- The name of an element or a protection identifies it across the whole assembly, in plans, ownership and findings. Two blocks of one name in the design files, in one file or in two, would make every reference to that name ambiguous, so cells, protection and view blocks share one set of names. The two headers have separate names.
