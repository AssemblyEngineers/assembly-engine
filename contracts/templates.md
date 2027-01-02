# Templates and named rows

A template supplies one block of one kind. An instance fills its inputs and can add fields. Expansion substitutes values before classification. The existing checks, lowering and solvers receive ordinary blocks and rows. Named rows use the same expansion and follow in a separate change.

## Spelling

```ae
template cells column(at, material = "minecraft:stone") {
  box = { at = $at size = [1, 4, 1] }
  block = $material
}

cells amber = column(at = [4, 2, 5])
cells blue = column(at = [11, 2, 5], material = "minecraft:glass")
```

A definition is a top-level entry in a design file. Write `template`, the kind, a name, an optional parenthesized list of input declarations and a body. A declaration is a name, optionally followed by `=` and a literal default. A definition may itself use another template of the same kind, with arguments and an optional body of additions. Definitions never create elements on their own.

After the two words of an ordinary block, `=` introduces a template name, followed by optional arguments and an optional body. An argument is a name, `=` and one value. Use commas between declarations or arguments, with no trailing comma. Empty parentheses and omission both mean no entries. Use the existing spacing and comment rules. Keep braces for an ordinary block. A nested instance stands where the corresponding nested block can stand. The same kind and parent restrictions apply.

Recognize a definition by its three-word header. The two-word header `template tint { ... }` still names a block of kind `template`. A member named `template` or `each` followed by `=` remains a member. A dollar sign followed immediately by a name stands for a whole value inside a definition, including an argument to another template or an item of a list. It cannot change a name, kind, field, order, spelling inside a string or part of a number. There is no interpolation, expression, condition, world read or user-defined function. Permit only this substitution in the language rule on functions.

Preserve the written form, comments and order in formatting. Keep one space around `=`, one after each comma and none inside the parentheses at their edges. Use existing indentation, line length and comment rules. A body with children takes one entry per line. Never print the expansion in place of its source. Formatting twice gives the same bytes.

## Inputs and boxes

An input is one integer, decimal, fraction, word, string or position. A position is exactly three integers in brackets, in x, y, z order. Use existing numeric, coordinate and string limits. A default is a literal of the same type as the input. An omitted argument takes the default, or is an error if there is none. Reject repeated or unknown declarations and arguments. Each declared input must be used. An explicit argument replaces a default.

Infer the required type from all uses, including through other templates. A substitution must meet every declared field and item constraint. A word can be constrained by a choice or a name scope. A position fills a position as a unit, including an item in a list of positions. A scalar can fill one coordinate. An input cannot splice a list of rows or stand for a whole record. Reject incompatible uses at the definition, even if no instance exists. Check literal defaults there too. A caller passing an input on to another template inherits the callee's requirements. Check each explicit value at the call that supplies it.

For a box accept either exactly `min` and `max`, both inclusive positions, or exactly `at` and `size`. The latter gives the low corner and the number of cells along each axis. All three sizes are positive integers. On each axis the kernel computes the inclusive high corner as the low corner plus the size less one, with checked arithmetic and the existing coordinate and bounds checks. The example gives `min = [4, 2, 5] max = [4, 5, 5]`. Reject mixing forms, missing or repeated fields, zero or negative sizes and overflow. A box in an ordinary design can use either form. Normalize to the same box before binding, projection, solving and planning. Keep the written form in source and edits. Existing canonical values and wire formats still use the two corners.

## Names and expansion

Collect definitions before resolving calls, across files in the selected assembly and its locked libraries. Use the existing library prefixes, file boundaries and local identity rules. A template shares the declaration namespace with elements and other unique block names. A reference to an element still requires an element. A template call uses a local template name, including its library prefix when required. A different assembly is never a fallback. Reserve `shared.name` for the world shared folder when that folder exists. Until then reject it. A shared definition will see only shared designs.

Check the definition in its own scope, including unused definitions. A literal name resolves there or within the names it defines. A name from the caller must be an explicit input. Preserve the scope of supplied words through forwarding. Do not capture a caller's name through a default, a nested block or a spelling collision. Apply local path rules after substitution. Reject direct and indirect cycles at the call that completes the cycle, linking the preceding calls in order. Check the graph before expanding.

A template can supply part of a block. Check its written fields, child words, dependencies and inputs once. Check required fields on the completed instance. The caller may supply missing fields or additional children. It cannot replace a field already supplied, including through another template. Apply the existing list versus nested-block conflict rule. Report the attempted assignment with the earlier assignment linked. A bad definition gives its own findings once, regardless of the number of uses. Do not report missing fields or unknown names caused only by a failed expansion. Keep independent errors.

Replace an instance at its written position. Retain the surrounding file and block order, including where order decides which overlapping block wins. Within an instance, keep the template's entries in order, followed by the caller's additions in order. Apply the existing parent-before-children traversal and path construction to the expanded tree. Use declaration order for the final row fields. An instance's block name is its own, never the name of the definition. No definition becomes an extra block.

Check expansion limits before allocating the expansion. Admit at most 10,000 expanded rows per element, counting nested rows and literal records together in an element using the new forms. Bound expansion work as well, including chains with no rows and unused definitions. Count visits to definitions and emitted blocks, with a limit of 10,000 per written top-level instance, and use the existing nesting limit of 64 for the expanded body. Check counts without wrapping and stop at the first excess. Report the call that crosses the limit and its definition. A failed expansion produces no partial element. Ordinary designs retain their existing limits.

## Named rows

The first change reserves the grammar and the representation below. Until named rows ship, refuse their use with a diagnostic at `each`. Only the named-row change relaxes the rule against loops, and only for the following finite list of explicit names.

```ae
cells beacon = column {
  each first(at = [4, 2, 5]) {}
  each second(at = [11, 2, 5]) {}
}
```

A block made from a template can contain one or more entries of the form `each name(inputs) { fields }`. Arguments are optional and the body takes ordinary additions. Only such a block can contain these entries. They work at the top level or in a named nested block. A block whose name can repeat cannot use them. There are no counters, ranges, arithmetic or conditions.

If rows are present, the block contributes one instance per row, in written order, and no unsuffixed instance. Each gets the template's entries and the block's common arguments and additions, then its own additions. A row can supply an argument left open by the block, including one with a template default. A row cannot assign an argument or field already set by the block, or a field already supplied by the template. Link the earlier assignment. Check each row independently for missing inputs and fields.

Join the block name and explicit row name with an underscore. The example gives `beacon_first` and `beacon_second`. Use the same rule before constructing a nested path. Check row names within the block and all generated names against written and expanded names, including collisions across underscore boundaries. Removing a row leaves the identities and relative order of the others intact. Count each expanded instance against the limits. A block with no rows remains an ordinary instance.

## Source and diagnostics

Build one index of expanded declarations and their written origins for binding, site construction, names in use and design printing. Include generated names in every reservation and collision check. A name such as `beacon_first` cannot be taken twice. A written block can map to several elements or rows. Do not use a source offset as an element identity.

Keep the original source range and a separate ordered chain of labelled origins. Start with the row when present, then the written instance, then the template and any further definitions in order. Keep the actual token for the value, argument, default or inferred field and the corresponding call sites. Preserve the chain across files, including for each row of a list. Use the expanded row order for zero-based solver subjects. Two instances can share a token without sharing their identities.

| Problem | Primary place | Related evidence |
| --- | --- | --- |
| Unknown input reference or unused input | Reference or declaration in the template | Relevant declaration when known |
| Conflicting uses or invalid default | Conflicting use or default | First use or required field |
| Recursive template | Call closing the cycle | Other calls in the cycle |
| Unknown or wrong-kind template | Template name at the instance | Known definition for a wrong kind |
| Missing, repeated or unknown argument | Call or offending argument | Declaration or first argument |
| Bad supplied value | Value at the instance or row | Template use that requires its type |
| Field or argument set twice | Later assignment | Earlier assignment and its owner |
| Repeated row or generated name collision | Conflicting name | Other written origin |
| Solver stop | Written instance or row and the supplied value when present | Definition and the field that supplied it |

Use the shared finding ranges and labels in the editor, terminal, JSON, LSP and live job links. Keep one AE2005 per conflicting element identity, primary at the first declaration in binding order and all other declarations linked. The existing nested-name check points to the later local name. Preserve the solver reason and original report. A stop on a fixed value links the instance to the exact template field. An absent field has no fabricated value token. An error in a literal definition is reported once, not once per use.

Offer visible templates of the required kind after `=`. In an argument list offer the remaining input names and the values allowed by their uses. In the body omit fields already supplied. Include the applicable template and row context in incomplete input, navigation and highlighting. Never offer a caller's names in a definition as if they were local. Keep the existing behavior for ordinary blocks.

## Tools, checkpoints and compatibility

Until tools understand these origins, refuse a write to any element or nested row produced from a template or named row before nested editing. Check every requested target before writing any file, including a batch that also touches an ordinary element. Reject an attempt to bypass the guard by using a generated name, an enclosing list or a shared token. Show the written origin. Keep ordinary edits available.

Give checkpoints containing the origin chain an explicit format version independent of buffer versions and compile numbers. Check it before reading bound data in every consumer, including restart, retained publications and tool bindings. Discard and rebuild older or unversioned captures from the original buffers and current inputs. Never interpret an old range as a chain. Refuse an unsupported capture when a rebuild is unavailable. Round-trip the new chain without changing solver inputs.

A design using none of the new forms keeps its text, canonical bytes, plan and payload hashes and freshness. A template and its written-out form give the same ordered values and solver inputs, including the inclusive box. A change to the expanded values affects only the instances that use them and their existing dependents. Spelling, location, unused definitions and the origin chain do not enter solver inputs. Removing a named row preserves other instances' freshness unless their recorded reads change. Keep the existing rules for written design identity.

## Fixtures

Compare the written and expanded designs, including overlapping blocks in one file with a different winner when the order is reversed. Compare old fixture plan and payload hashes and check existing solved data without a rebuild. Cover a library definition, a call in another file, nested calls with forwarded inputs, defaults, a position used in a box and in a list, both box forms, overflow and invalid sizes. Test the old two-word `template` kind and an ordinary `each` member.

Exercise every diagnostic above with exact primary and related ranges, including one faulty definition used twice, a cycle, a wrong kind, a caller-only name and a stop on a field from a nested template. Check completion in an unfinished call. Exercise the limit and one over it, including a branching graph that would otherwise expand exponentially.

For named rows, compare a whole element and a nested list with their written-out forms. Cover common and row-specific inputs, forbidden overrides, duplicate rows, generated name collisions, an ordinary block with `each`, a repeatable name, order and removal. Prove that an edit of one of two instances sharing a token is refused before nested editing and leaves both unchanged. Test old and missing checkpoint versions, rebuild and the new round trip.
