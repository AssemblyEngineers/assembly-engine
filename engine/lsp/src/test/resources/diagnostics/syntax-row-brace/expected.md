# syntax-row-brace

The first row is missing its closing brace. The comma belongs between the rows.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`score.ae`

```
score round {
  rows = [{ points = 1, { points = 2 }]
}
```

## Diagnostics

### AE1001 unexpected_character at `score.ae` 2:23 (error, source)

Before: The file cannot be read as the .ae language: unexpected_character.

After:

> The comma is inside an open record.
> Check whether the record needs a closing `}` before the comma.

Facts:

- character = `,`
- expected = a member such as `block = "minecraft:stone"`, or `}` to close the block

Next steps:

1. Check whether the record needs a closing `}` before the comma.

Code actions:

- Close the record before `,`: The next record becomes a separate list item.

Details:

- Every .ae file must be UTF-8 and match the .ae grammar, and every integer must fit in 64 bits (a decimal or a fraction has the finding AE1004 instead). A strict read reports the first grammar failure. In a world design, the check can continue at a clear block boundary and report the first failure in each unread block. A missing value points to its member and a missing closing brace to the opening brace. The design still has to parse before it can be used. Lists and records nest at most 64 deep, the value of a member being at depth 1, and excessive nesting is placed at the opening bracket or brace of the first one that is deeper.
