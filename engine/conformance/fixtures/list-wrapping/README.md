# List wrapping fixtures

These conformance fixtures cover list wrapping. A case is a design file and its
canonical form: which lists canonical form writes on one line, which on several, and the layout of
each. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The design file |
| `canonical.ae` | The canonical form of `design.ae`, a file the grammar reads |
| `variant.ae` | Optional. Another layout of the same tokens, whose canonical form is `canonical.ae` |

`commented-limit`, `commented-list`, `comment-in-a-short-list` and `records-with-lists` hold
comments and records in lists. The member shapes checks cover those inputs as well.

Every design here matches the grammar and has no finding, so each case holds a canonical form. A
design that has no list wrapped keeps its canonical form.

A line of 120 code points includes the indentation, the member name and
` = `, the list written on one line, and the comma that follows an item that is not the last. The
cases that sit on the limit are built so that each part is the one that decides: `fits-at-limit`
and `past-limit-by-one` differ by one code point of a member name, `name-counts` takes the line past
the limit with the name alone, `nested-record` with two more spaces of indentation, and
`comma-counts` with the comma.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `fits-at-limit` | `R-WRAP-1`, `R-WRAP-8` | A list whose line is exactly 120 code points stays on one line, and a layout with extra spaces, 152 as written, has the same canonical form |
| `past-limit-by-one` | `R-WRAP-1`, `R-WRAP-2`, `R-WRAP-4`, `R-WRAP-8` | The same list under a name one code point longer makes a line of 121 and takes one item to a line, and a layout with no spaces after the commas, 105 as written, has the same canonical form |
| `name-counts` | `R-WRAP-2` | A list of 102 code points is wrapped when the name and the equals sign take the line past 120 |
| `long-points` | `R-WRAP-1`, `R-WRAP-4`, `R-WRAP-5` | A list of positions wraps to one position to a line, a short list in the next block stays on one, and comments and blank lines fall as the language has them |
| `nested-record` | `R-WRAP-2` | The indentation of a record counts: the list is 119 in a block and 121 in a record |
| `comma-counts` | `R-WRAP-2`, `R-WRAP-5` | An inner list before another is wrapped by the comma that follows it |
| `last-item-has-no-comma` | `R-WRAP-2` | The last inner list is on one line at exactly 120, since no comma follows it |
| `inner-too-long` | `R-WRAP-4`, `R-WRAP-5` | An inner list too long for a line is wrapped again, one level deeper |
| `kept-multibyte` | `R-WRAP-3` | A line of 120 code points and 130 bytes stays on one line |
| `kept-astral` | `R-WRAP-3` | A line of 120 code points and 130 UTF-16 units stays on one line |
| `past-limit-by-a-mark` | `R-WRAP-3` | A combining mark is a code point: a line of 121 that reads as 120 characters is wrapped |
| `empty-list-long-line` | `R-WRAP-6` | An empty list stays `[]` on a line past 120 |
| `single-item` | `R-WRAP-1`, `R-WRAP-4` | A list of one string too long for a line is wrapped to three lines and the string is not broken |
| `hand-wrapped-fits` | `R-WRAP-8` | Lists the author broke over lines come back onto one line when they fit, and another layout has the same canonical form |
| `hand-wrapped-long` | `R-WRAP-4`, `R-WRAP-8` | A list wrapped by hand, five to a line, takes one item to a line, as the same list on one line does |
| `commented-list` | `R-WRAP-7` | A list with a comment is written on several lines, and each inner list in it is judged by its own line |
| `commented-limit` | `R-WRAP-7` | In a list with comments the first inner list is wrapped by its comma at 121, and the last stays on one line at exactly 120 with a comment after it |
| `comment-in-a-short-list` | `R-WRAP-7` | A list with a comment takes a line for each item and comment although its line would fit |
| `records-with-lists` | `R-WRAP-7` | A list in a record that is an item of a list is indented by the braces and the list around it |
| `short-lists-unchanged` | `R-WRAP-9` | A file whose lists all fit keeps its canonical form |
| `already-wrapped` | `R-WRAP-8` | A wrapped list in canonical form is its own canonical form |
