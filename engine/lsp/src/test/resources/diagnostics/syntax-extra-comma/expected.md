# syntax-extra-comma

A stray comma follows the last member of a block.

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
  level = 2,
}
```

## Diagnostics

### AE1001 unexpected_character at `podium.ae` 6:12 (error, source)

Before: The file cannot be read as the .ae language: unexpected_character.

After:

> `,` does not separate members. Members of a block are separated by line breaks.
> Remove `,`.

Facts:

- character = `,`
- expected = a member such as `block = "minecraft:stone"`, or `}` to close the block

Next steps:

1. Remove `,`.

Code actions:

- (preferred) Remove `,`: Nothing else changes; the members stay as written.

Details:

- Every .ae file must be UTF-8 and match the .ae grammar, and every integer must fit in 64 bits (a decimal or a fraction has the finding AE1004 instead). The finding is placed at the first character at which the file stops being the start of any valid file, so the mistake is at or just before that place. A file gets one grammar finding, and the compile reports every file's findings before it stops. Lists and records nest at most 64 deep, the value of a member being at depth 1, and excessive nesting is placed at the opening bracket or brace of the first one that is deeper.
