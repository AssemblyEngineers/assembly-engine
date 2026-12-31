# syntax-unclosed

An edit in progress: the block's closing brace has not been typed yet.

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
```

## Diagnostics

### AE1001 unexpected_end at `floor.ae` 7:1 (error, source)

Before: Expected `}` to close `floor`.

After:

> Expected `}` to close `floor`.
> Add the missing `}` where `cells floor` should end. Only you know where that is, so no edit is offered.

Facts:

- open_line = 1
- unclosed = 1

Next steps:

1. Add the missing `}` where `cells floor` should end. Only you know where that is, so no edit is offered.

Related:

- `floor.ae` 1:13: This `{` is never closed.

Details:

- Every .ae file must be UTF-8 and match the .ae grammar, and every integer must fit in 64 bits (a decimal or a fraction has the finding AE1004 instead). The finding is placed at the first character at which the file stops being the start of any valid file, so the mistake is at or just before that place. A file gets one grammar finding, and the compile reports every file's findings before it stops. Lists and records nest at most 64 deep, the value of a member being at depth 1, and excessive nesting is placed at the opening bracket or brace of the first one that is deeper.
