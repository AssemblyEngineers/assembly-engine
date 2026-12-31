# Tuned syntax fixtures

These conformance fixtures cover syntax. A case is a design file and its syntax finding or canonical form, binding findings and fixes, print output, and language server answers. Or it is a list of calls of the authoring API and what each gives. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

`base/kinds.txt` holds the components and element kinds every design is bound against. Every other directory is a case, holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The design file |
| `site.ae` | The site file bound with the design, when the case needs its `uses`. Without it, the site uses every component of `base/kinds.txt` |
| `canonical.ae` | The canonical form of `design.ae`, present exactly when the grammar reads it |
| `variant.ae` | Another layout of the tokens of `design.ae`, with the same canonical form |
| `findings.txt` | For a design the grammar refuses, its syntax finding. Otherwise its presence makes the case bind the design, and it holds the findings of binding, empty when there are none |
| `fixes.txt` | The fix of each finding that has one the catalog lists, in the order of the findings, as `line:column \| title \| effect \| text` |
| `print.txt` | Values printed into the first block, one `member value \| text` to a line |
| `editor.txt` | Queries of the editor, one `query \| answer` to a line |
| `edit.txt` | Calls of the authoring API, one `call \| answer` to a line. A case with it holds `case.txt` alone besides |

`site.ae`, `fixes.txt`, `print.txt` and `editor.txt` belong to a case that binds, and `print.txt` and `editor.txt` to a design that binds without a finding.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `component <id>` | Starts a component the site's lock holds |
| `kind <name> [part]` | Starts an element kind of the component before it, a part kind with `part`, which takes `on` and `slot` |
| `group <name>` | Starts the settings group of the component before it, at most one to a component. A `settings` block named for it holds its members |
| `member <name> <type> <presence> [words]` | A member of the kind or the group before it, with the type `BOX`, `INTEGER`, `NUMBER`, `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `SOLVED`, `POSITIONS`, `CHOICE`, `RECORDS` or `ELEMENTS`, the presence `required` or `optional`, and for a `CHOICE` its words in declaration order. `SOLVED` is a member of type `DATA_FILE` whose file a solve writes |
| `field <member> <name> <type> <presence> [words]` | A field of the `RECORDS` member just before it |

A line of `findings.txt` is a finding as the language fixtures write it, `code cause path line:column` and for `AE2003` the member, in language finding order. In `fixes.txt`, the place is the finding's, the title and the effect are those `findings.json` gives the fix, and the text is what replaces the finding's token. A fix the catalog does not list, such as the rename an editor offers for a member spelled one edit from a declared one, has no line.

A line of `print.txt` is a member of the first block's kind, a value as `ae/workspace/print` takes it in JSON, and the `text` of its result as a JSON string.

A query of `editor.txt` is one of these, with places counted in code points from `1:1`:

| Query | Answer |
|---|---|
| `value <member>` | The value of the first block's member as `ae/workspace/members` gives a word or a string, in JSON |
| `completion <line:column>` | In a word that names an element, the elements whose names start with the characters before the place, as `name/18/kind` in code point order. In a choice, its words as `word/20/CHOICE` in declaration order |
| `empty <line:column>` | Completion at the place once the word that starts there is taken away, so that nothing is typed after the member's `= `: every element, or every word of the choice, as `completion` writes them |
| `definition <line:column>` | At a word that names an element, the range of that element's block, as `start-end` |
| `references <name>` | The `line:column` of each word that names the element, in order |
| `hover <line:column>` | At a word that names an element, the element's kind and name, and the word's range |

A call of `edit.txt` is `level`, `word <member> <word>`, `words <member> [<word>,...]` or `string <member> <text>`, with `null` for a null argument and the text as a JSON string. Its answer is the edit's text, the level, or the name of the exception the call throws.

Run the design and edit cases from `engine/`.

```sh
./gradlew :engine:conformance --tests '*TunedSyntaxConformanceTest'
./gradlew :authoring:conformance --tests '*EditConformanceTest'
```

The Engine test checks parsing, formatting, binding, printing and editor queries with
the fixture kinds. The authoring test runs the calls recorded in `edit.txt`. To review
syntax expectations independently, compare the design and canonical text with the
[language grammar](../../../../contracts/language.ebnf).

## Cases

| Case | Requirements |
|---|---|
| `edit` | `R-WORD-27`, `R-WORD-28`, `R-WORD-29`, `R-WORD-30` |
| `editor` | `R-WORD-22`, `R-WORD-23`, `R-WORD-24`, `R-WORD-25`, `R-WORD-26` |
| `print` | `R-WORD-21` |
| `quoted-not-a-name` | `R-WORD-10`, `R-WORD-11` |
| `quoted-unchecked` | `R-WORD-10`, `R-WORD-11`, `R-WORD-19` |
| `quoted-word` | `R-WORD-10`, `R-WORD-11`, `R-WORD-18`, `R-WORD-19`, `R-WORD-20` |
| `record-comment` | `R-WORD-3` |
| `record-empty` | `R-WORD-7` |
| `record-limit` | `R-WORD-3`, `R-WORD-5`, `R-WORD-6` |
| `record-limit-wide` | `R-WORD-3`, `R-WORD-5` |
| `record-list-of-records` | `R-WORD-3`, `R-WORD-6` |
| `record-one-line` | `R-WORD-3`, `R-WORD-4`, `R-WORD-8` |
| `settings-words` | `R-WORD-9`, `R-WORD-10`, `R-WORD-12` |
| `word-in-roles` | `R-WORD-12`, `R-WORD-14` |
| `word-in-solved-member` | `R-WORD-12` |
| `word-in-string-member` | `R-WORD-12`, `R-WORD-13`, `R-WORD-19`, `R-WORD-20` |
| `word-in-uses` | `R-WORD-12`, `R-WORD-14` |
| `word-not-a-name` | `R-WORD-1` |
| `word-not-declared` | `R-WORD-15`, `R-WORD-16`, `R-WORD-17` |
| `word-then-member` | `R-WORD-1`, `R-WORD-7` |
| `word-values` | `R-WORD-1`, `R-WORD-2`, `R-WORD-8`, `R-WORD-9` |
