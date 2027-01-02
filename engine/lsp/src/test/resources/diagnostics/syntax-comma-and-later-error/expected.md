# syntax-comma-and-later-error

A stray comma comes before an unrelated missing value in the next block.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`score.ae`

```
score round {
  level = 2,
}
score final {
  width =
}
```

## Diagnostics

### AE1001 unexpected_character at `score.ae` 2:12 (error, source)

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

- Every .ae file must be UTF-8 and match the .ae grammar, and every integer must fit in 64 bits (a decimal or a fraction has the finding AE1004 instead). A strict read reports the first grammar failure. In a world design, the check can continue at a clear block boundary and report the first failure in each unread block. A missing value points to its member and a missing closing brace to the opening brace. The design still has to parse before it can be used. Lists and records nest at most 64 deep, the value of a member being at depth 1, and excessive nesting is placed at the opening bracket or brace of the first one that is deeper.
