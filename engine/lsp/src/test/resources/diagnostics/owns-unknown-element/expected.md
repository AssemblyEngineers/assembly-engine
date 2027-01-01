# owns-unknown-element

An `owns` block that names an element by a misspelled name.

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

owns flor {
  roles = ["core:base"]
}
```

## Diagnostics

### AE2320 unknown_element at `floor.ae` 9:6 (error, source)

Before: The owns block for flor cannot be used: unknown_element.

After:

> `owns flor` names `flor`, which no design file declares. Did you mean `floor`?
> Change `flor` to `floor`.

Facts:

- name = flor

Next steps:

1. Change `flor` to `floor`.

Related:

- `floor.ae` 1:7: `floor` is declared here.

Code actions:

- (preferred) Change `flor` to `floor`: The block applies to the element `floor`.

Details:

- An owns block names an element of the assembly and lists the roles whose output that element composes. Output under any other role is dropped before composition, so a role that does not exist would silently drop or keep the wrong output, and the block is refused instead. unknown element is an owns block whose name is no cells element or extension element, several is an element with two or more owns blocks, so the design would not say which list means, no roles is an empty roles list, which would drop everything the element emits, unknown role is a string that is neither core:base nor a role of a component in uses, and duplicate role is a role listed twice. The finding names the element for unknown element, several and no roles, and the role for the other two. It is placed at the name of the owns block, at the start of the roles value for no roles, and at the opening quote of the role's string.
