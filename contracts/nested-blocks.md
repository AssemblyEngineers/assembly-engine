# Nested blocks

An extension can give a list of records a second spelling in an element or
part. The following two designs give the same ordered records to the extension.

```ae
sequence dawn {
  pulse high {
    beats = 4
    pulse echo { beats = 2 }
  }
  pulse low { beats = 3 }
}
```

```ae
sequence dawn {
  steps = [
    { key = dawn_high beats = 4 },
    { key = dawn_high_echo parent = dawn_high beats = 2 },
    { key = dawn_low beats = 3 }
  ]
}
```

## Declaration

The component registers the syntax alongside its kind. Each declaration
identifies the kind, a writable records member, a block word, the field filled
by the block name and the allowed parents. A parent is the outer element or
another declared block word of that kind. For a nested parent the declaration
also identifies the field filled by the parent's path. A word may allow itself
as a parent. In the example, `pulse` fills `steps`, defines `key`, and may
stand inside the element or another `pulse`. The inner one fills `parent`.

The extension API adds a default registration method. A kind without a
declaration accepts its existing members alone. Existing binaries, member
constructors, equality, solver reads and the order of declared fields keep
their meaning. The registration belongs to the component that owns the kind.
The registry checks it against the final declarations. A missing kind, list,
field or parent, a duplicate block word within one kind or an incompatible
field is a registration error. Registering `each` as a block word is also an
error. The language reserves it for future named rows. Each word selects one
list. Several words may select one list. The name field defines a local name
and a parent field refers to a name in the parent's scope. Those fields must
be distinct. A parent field that can be absent at the root must be optional.

## Reading and writing

A record entry is a member or a block. The word followed by an equals sign
starts a member. Two words start a block. The same spacing, braces, comments
and separators apply at every level. A nested body counts as one record at
the existing depth limit. A block is an entry, never a list item. The grammar
recognizes the spelling without loading extensions. Binding checks the kind
and parent, including inside records where no block is allowed. A nested
block never declares a top-level element.

The formatter preserves the written form and entry order. Top-level blocks
keep their layout. A nested block without children fits on one line when the
whole line, including indentation and both words, takes at most 120 code
points and its body permits one line under the existing comment and value
rules. Use one space between entries. A block with children takes a line
for each entry, with the usual two-space indentation and its closing brace
on a line of its own. Formatting twice gives the same bytes.

## Expansion and source

Before ordinary member checks, collect blocks by target list in source order.
Visit a parent before its children, then proceed to the next sibling. Each
block contributes one row. Its fields are the written members and the
inferred fields, in declaration order. The path joins the element name and
each enclosing block name through the current one with underscores. An
immediate child of the element has no inferred parent field. A child of
another block receives its parent's entire path. The solver sees ordinary
rows, including these words. Existing local name checks and field types apply.

Names are local to their enclosing block. Reusing a name under different
parents is valid when the paths differ. Within the element, reject repeated
sibling names and equal expanded paths, including collisions across different
segment boundaries. Point to the second name. A reference from outside still
names a top-level element.

One element may use either spelling for each list. A written list, even an
empty one, conflicts with a block for the same member. Report the later
entry. Reject an explicit field that the block supplies, a block in an
undeclared position and an unknown word at the offending token. A list
without blocks keeps its existing presence and default rules. No partially
expanded list reaches a solver.

Keep the original file and block position for every row, and the original
token for each written field. A generated name points to the block name and
an inferred parent points to the child header. Use the same row order for
source lookup, including zero-based solver row indices. A missing field
points to its block. Carry this information beside the values so that changing
locations alone changes no solver input. The editor recognizes block words,
names and fields at their actual depth, including in an unfinished body.
Offer only permitted child words and available fields, omitting inferred
fields. Highlight the written tokens and place errors in the source file.

## Tool edits and compatibility

When a tool supplies a replacement list for a block spelling, match rows
against the original ordered paths and parent links. Write a changed field
back to its own block. Preserve the other blocks, comments and spelling.
Refuse an ambiguous or structural change, a change to inferred values or an
edit that cannot be checked against the original declaration and source.
Never replace blocks with a flat list. Editing an unrelated member must also
preserve the blocks.

Existing designs keep their canonical bytes, plan and payload hashes and
solve freshness. Compare the existing fixture hashes and exercise an older
extension without recompilation. For the new syntax compare the complete
ordered row values with the equivalent flat design. The written model may
have a different identity when the spelling changes. Templates and their
instances are outside this grammar change.
