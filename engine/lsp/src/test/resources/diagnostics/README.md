# Diagnostic review corpus

Each directory is one case: `case.txt` says what it shows and which stored files are selected,
`site/` holds its designs, and `expected.md` is the rendering a person reviews: the context, the
source, and every diagnostic as the language server publishes it, with the catalog message it
replaces (`Before`), the explained message (`After`), its facts, next steps, related places, code
actions, root cause and details.

`DiagnosticCorpusTest` compiles each case through the language server's workspace, compares the
rendering with `expected.md` exactly, then applies every preferred fix to the buffers it edits and
compiles again; the finding it was offered for must be gone. Run it with
`AE_WRITE_DIAGNOSTIC_CORPUS=1` set to write the renderings after a deliberate change, and review the
diff of `expected.md` as the change's main evidence.

## The standard

A diagnostic meets the standard when someone who reads only it can act:

1. It identifies the right problem at the right place.
2. It explains it in the language's own terms: blocks, members, kinds, reads, stored files.
3. Its next step is concrete and backed by evidence the compile holds.
4. It gives enough context to choose among alternatives.
5. It offers no misleading fix and adds no consequence the reader cannot act on.

For a comma where the grammar expects a member or a closing brace, offer to remove it
only if the file parses without it. Explain an extra comma even when another mistake
prevents that edit. In a list, an open row followed by a comma and a new row points to
a missing closing brace. If the next token leaves the choice unclear, name both possibilities.

For a list without its `]`, reading stops at the next member or at `}`. Mark the `[` and name
what the `]` belongs before. If the list is closed further on, the mistake is another one.

## Review

Reviewed against the five points on 2026-10-31. A point marked `partly` is explained under the
remaining gaps.

| Case | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| `syntax-colon` | yes | yes | yes, preferred fix | yes | yes |
| `syntax-semicolon` | yes | yes | yes, preferred fix | yes | yes |
| `syntax-unclosed` | yes, at the end with the open brace related | yes | yes, no edit since the place is a choice | yes | yes |
| `syntax-open-list` | yes, at the next member with the open bracket related | yes | yes, no edit since an item can be missing too | yes | yes |
| `block-type-typo` | yes | yes | yes, preferred fix | yes, lists the types the file accepts | yes |
| `kind-not-in-uses` | yes | yes | yes, fix adds the component to `uses` | yes | yes |
| `member-typo` | yes | yes | yes, one rename clears both findings | yes | yes, the missing member points at the misspelling as its root |
| `member-missing` | yes | yes | yes, example with a marked placeholder | yes, declared members listed | yes |
| `member-duplicate` | yes, both places | yes | yes, the decision is named | yes, both values shown | partly |
| `resource-id-too-long` | yes | yes | yes, says the 256 character limit, no edit is offered | yes | yes |
| `property-wrong-type` | yes | yes | yes, says what a property takes | yes | yes |
| `property-too-long` | yes | yes | yes, says the 64 character limit | yes | yes |
| `property-name-too-long` | yes | yes | yes, asks for a shorter name | yes | yes |
| `property-quoted-too-long` | yes | yes | yes | yes | yes, offers no unquote fix |
| `property-duplicate` | yes, both places | yes | yes, the decision is named | yes, both lines shown | partly |
| `value-wrong-type` | yes | yes | yes | yes | yes |
| `resource-id-namespace-checked` | yes | yes | yes, fix checked against the registry | yes | yes |
| `resource-id-namespace-unchecked` | yes | yes | yes, says why no edit is offered | yes | yes |
| `inverted-box` | yes | yes | yes, the swap is offered but not preferred | yes | yes |
| `duplicate-element` | yes, both places | yes | yes, the decision is named | yes | partly |
| `uses-typo` | yes | yes | yes, preferred fix to the locked id | yes | yes |
| `read-kernel-target` | yes | yes | yes, a checked candidate with an example | yes | yes |
| `read-feature-missing` | yes | yes | yes, only kinds publishing the feature | yes | yes |
| `read-undeclared-target` | yes | yes | yes, preferred fix to the near name | yes | yes |
| `read-dependency` | yes | yes | yes | partly | yes, the dependent names its root |
| `read-cycle` | yes, both elements | yes | yes | yes | yes |
| `outside-bounds` | yes | yes | yes, the decision is named | yes, the axis and both ranges | yes |
| `unlisted-block` | yes | yes | yes, fix checked against the registry | yes | yes |
| `unknown-snapshot` | partly | yes | yes | yes | yes, source checks still run |
| `data-file-typo` | yes | yes | yes, preferred fix to the existing file | yes | yes |
| `owns-unknown-element` | yes | yes | yes, preferred fix | yes | yes |
| `invalid-state-property` | yes | yes | yes, preferred fix to the near property | yes, lists the properties | yes |
| `invalid-state-value` | yes | yes | yes, preferred fix to the near value | yes, lists the values | yes |
| `invalid-state-stateless` | yes | yes | yes, a step and no fix | yes | yes |
| `clean-without-world` | not a finding: the status says which checks did not run | | | | |

## Before and after

`read-kernel-target`, the example the editor work started from:

> Before: bust cannot be lowered: unknown_read: no extension element is named floor, so correct
> the name or declare it

> After: `bust` cannot read `floor` through `on`: `shadow` reads the `shapes:body` facet of the
> element `on` names, and `floor` is a `cells` block, which is not an extension element and
> publishes no facets or features.
> Name an element that can be read instead, such as `podium` (`plinth podium` in `podium.ae`).

The step's example is `bust` with `on = podium`; a detail says that naming another element
changes what `bust` is built from, and that whether `podium` sets cells under `shapes:body` is
known only once it is lowered against a snapshot. `podium` is offered because it passes the same
read test lowering applies; in `read-dependency`, `echo` is not offered for `bust`, since `echo`
reads `bust` and naming it would close a loop.

`member-typo`:

> Before: The member block is missing. / The member blok is unknown.

> After: `cells floor` is missing `block`, and `blok` on line 6 looks like `block` misspelled.
> Rename `blok` to `block`; that clears this finding and the one on `blok`.

`syntax-colon`:

> Before: The file cannot be read as the .ae language: unexpected_character.

> After: Members are written with `=`, so `block:` should be `block =`.
> Write `block =` instead of `block:`.

`unknown-snapshot`:

> Before: The stored file ffff cannot be used: unknown.

> After: No stored snapshot has a digest that starts with `ffff`.
> Select a stored snapshot the site has, or fetch one with `ae fetch snapshot` (see `ae fetch --help`).

## Remaining gaps

These do not yet meet the standard, and each says why:

- `member-duplicate` and `duplicate-element` publish one diagnostic for each place, as the
  findings do. Each names the other place, but the reader sees the same problem twice.
- `read-dependency`: when the only extension element is excluded because it reads the reader, the
  step says no element can be read, without saying that `echo` was left out to avoid a loop.
- `unknown-snapshot`: a stored file finding has no place, so the diagnostic sits at the start of
  `site.ae`. The status reports the same problem on the selection itself, which is where a client
  should show it.
- `AE3003` `refused`: the lowerer's refusal text is not part of the finding, so the explanation
  lists the element's members but cannot say which value the component rejected.
- `AE3004`, the physical codes `AE4090` to `AE4171`, `AE5001` causes other than `unlisted_block` and
  `invalid_state`, `AE5380` and the component load and registration codes are explained from the catalog's message,
  remedy and background with the right category, but name no further evidence. They have no case
  here, since most need purpose-built component jars.
- A component whose lowerer throws, and a defect of the engine itself, end the compile with an
  exception instead of a finding, and the language server session ends with it, as it did before
  this work. A client sees the server exit rather than an explanation that names the component or
  asks for a report. Turning them into findings needs a catalog code for a failed component call
  and an engine fault, and the build forbids catching every runtime exception, so it is its own
  slice.
