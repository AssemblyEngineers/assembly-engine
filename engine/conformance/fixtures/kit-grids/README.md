# Kit grid fixtures

These conformance fixtures cover the requests with which an editor shows a kit's sections as
grids, writes painted cells back and shows a section as the blocks a plan would place. The format of
a kit and its findings are those of the [kit fixtures](../kits/README.md). The engine reads and
writes the file, so an editor needs no reader of its own and no extension has to bring one.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `kit.aekit` | The text the request gives |
| `read.json` | Optional. The result of `ae/workspace/kit` for that text |
| `paint.json` | Optional. The `sections` of an `ae/workspace/paint` request for that text |
| `edits.json` | For a case with `paint.json` that is answered: the `edits` of its result |
| `painted.aekit` | For a case with `edits.json`: the text after the edits |
| `section.json` | Optional. The params of an `ae/workspace/section` request for that text, without `text` |
| `registry.json` | Optional, beside `section.json`. The registry dump of the retained snapshot |
| `families.json` | Beside `registry.json`. The families of the retained snapshot's block packs, as a pack's `families.json` declares them |
| `rows.json` | For a case with `section.json` that is answered: the `rows` of its result |
| `error.json` | For a case with `paint.json` or `section.json` that is refused: the error's `code`, `message` and `data` |

A case has `read.json`, `paint.json`, both of them, or `section.json` alone. With `paint.json` it
has exactly one of `edits.json` and `error.json`, and with `section.json` exactly one of `rows.json`
and `error.json`. A case with `registry.json` is one whose retained snapshot holds that dump and
those families, and one without it has no retained snapshot. Every file is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory. Positions are in UTF-32 unless
`case.txt` names another encoding.

The reference check reads each case with a reader, a painter and a model of the states of its own,
written from the rules below and those they cite. For each painted case it also applies the edits,
reads the text again and compares the kit with the painted one. The
[serve fixtures](../serve/README.md) hold the sessions that send the requests.

## The requests

`R-GRID-1`. `ae/workspace/kit` takes `{"text": <string>}` and `ae/workspace/paint` takes
`{"text": <string>, "sections": [...]}`, where `text` is the whole text of a kit. Both answer from
their params alone. They read no file, registry, lock or open document, and nothing in the session
changes either answer except the position encoding it agreed on. So an editor can ask about text it
has not saved, and about a kit that no element names.

`R-GRID-2`. Both are answered in every state in which `textDocument/formatting` of a kit is, and also
before the first compile, while a compile runs and after one was stopped at its time limit. Since
they use no open document, a session that waits for its buffers after a parse error answers them
too. Neither starts a compile, and neither result has the `compile`, `snapshot`, `versions` or
`stale` of the other workspace requests.

`R-GRID-3`. Params that do not have the form of their [read](../../../../contracts/schemas/serve-kit-params.schema.json)
or [paint](../../../../contracts/schemas/serve-paint-params.schema.json) schema, or that give one
section twice, are `-32602` `Invalid params`.

`R-GRID-4`. The engine writes nothing. The client applies the edits to the text it sent. A client
does not paint a file of a locked library, whose digest is in the lock. The engine cannot tell,
because it is given a text and not a file.

## Reading a kit

`R-GRID-5`. The result of `ae/workspace/kit` holds `kit` and `findings`. For a text with no finding,
`kit` is the kit as `kit.schema.json` has it and `findings` is empty. For any other, `kit` is null and
`findings` holds every finding, in the order of `R-KIT-19`. The kit is read with no registry, so an
unlisted block or a state the block does not have is no finding here. The findings a site publishes
for the file name those.

`R-GRID-6`. A finding holds `code`, `cause`, `name`, `message` and `range`. They are what the
diagnostic of the same finding has when a site that names the kit is compiled: its code, its message
and its range, and the `cause` and `name` of its `data`. `name` is null for a syntax finding.

## Painting

`R-GRID-7`. Each entry of `sections` holds the `name` of a section and `cells`, the whole grid as the
kit result shows it: the rows from the top down, each a list from left to right of role and brace
names, with null for an empty cell. A section that is not listed keeps its grid. An empty list asks
for no change.

`R-GRID-8`. Painting changes cells and nothing else. A grid keeps its width and height, since another
size would also have to move the section's `at`. No role, brace, part or section is added.

`R-GRID-9`. A cell whose paint is the one it has keeps its letter. Any other cell gets a dot if it is
empty, and otherwise the first letter the legend gives its paint, in the order of the file.

`R-GRID-10`. A role or a brace that a cell now needs and that has no letter is given one. Its letter
is the first letter from `a` to `z` in its name, read from the left, that the legend does not have. If
the legend has them all, it is the first letter of the alphabet that the legend does not have. When
several paints need a letter, they are served in the order in which their cells are met, with the
sections in the order of the file, the rows from the top down and each row from left to right. A
letter given to one is taken for the next. A letter the legend has is never changed or removed, also
when no cell uses it any more.

`R-GRID-11`. The result holds `edits`, LSP text edits of the given text in ascending order that do not
overlap. Applying them gives the painted text.

- Each row with a changed cell has one edit, which replaces the characters between the quotes of
  that row's string.
- New letters have one edit, an insertion into the legend's record.

Every other byte stays, so comments, spacing, line endings and the order of entries are as they were.
With no change `edits` is empty.

`R-GRID-12`. New letters are written as `letter = name`, in the order in which they were given.

- In a record whose last letter ends on the line of the closing brace, each follows a space, and the
  first stands after the last letter's word.
- In any other record that has a letter, each gets a line of its own after the line on which the last
  letter's word ends, so a comment at the end of that line stays with its letter. The line has the
  spaces and tabs that start the line of the last letter's name, and the line break is the one that
  ends the last letter's line.
- In a record with no letter, they follow the opening brace, each after a space, with one more space
  if the closing brace comes next.

The painted text is not put in canonical form. A legend can become longer than a line of the
canonical form holds, and the formatter then breaks it.

`R-GRID-13`. Reading the painted text gives exactly the kit that was painted: the given kit with the
new cells in the listed sections and the new letters at the end of the legend.

`R-GRID-14`. A paint request that cannot be answered gets the first of these errors that applies. For
one that names a section, that is the first such section in the order of the request, and for
`Unknown paint` its first such cell.

| Error | Code | When | `data` |
|---|---|---|---|
| `Invalid params` | `-32602` | `R-GRID-3` | none |
| `Unreadable kit` | `-32803` | The text has a finding | none |
| `Unknown section` | `-32602` | The kit has no section of that name | `section` |
| `Invalid grid` | `-32602` | The cells have another height, or a row of another width, than the section | `section` |
| `Unknown paint` | `-32602` | A cell names neither a role nor a brace of the kit | `section`, `paint` |
| `No letter left` | `-32803` | A paint needs a letter and the legend has all 26 | `paint` |

`No letter left` is judged once every section passed the rows above it, and names the first paint
that gets none.

## Showing a section

`R-GRID-15`. `ae/workspace/section` takes `{"text": <string>, "section": <string>}`, where `text` is
the whole text of a kit, saved or not, and `section` is the name of one of its sections. Params that
do not have the form of their
[schema](../../../../contracts/schemas/serve-section-params.schema.json) are `-32602`
`Invalid params`. The request reads no file and no open document. It is answered in every state in
which the two requests above are, waits for no compile, starts none and is answered while one runs.

`R-GRID-16`. The result has the form of its
[schema](../../../../contracts/schemas/serve-section.schema.json) and holds `snapshot` and `rows`.
`rows` has the shape of the section's grid in the kit result: the rows from the top down, each a list
from left to right. A cell is null where the grid is empty, and otherwise holds `block` and
`properties`. A cell painted with a role holds the role's block, and a cell painted with a brace
holds the brace's `flat` block. No block is turned, since a kit's blocks are written for a path that
runs east (`R-KIT-18`).

`R-GRID-17`. The registry dump and the block pack families are those of the retained snapshot, the
last binding the session keeps, and `snapshot` is its identity, as the other workspace results give
it. A binding keeps them when its elements were lowered, which needs a stored snapshot of the site's
dimension and a registry dump. With no retained snapshot, or with one that does not keep them,
`snapshot` is null and each block is as the kit writes it: its id, and only the properties it
writes.

`R-GRID-18`. The section stands on an endless straight level path that runs east. A column of the
grid places a cell across the path, south toward the right, and a row places it above or below the
others, and the cells before and after a cell along the path hold what the cell holds. Every other
cell is air, the cells where the grid is empty among them. Nothing of a stored world is read, and
`at` and `bay` change nothing.

`R-GRID-19`. A cell holds the state the plan would give it there: the registry dump's default state
of the block with the written properties over it (`R-PLAN-60`), and then what the plan predicts from
the cells around it. That is its corner (`R-NEAR-5` to `R-NEAR-8`), the sides its connection rules
give, covered ones among them (`R-PLAN-65`, `R-PLAN-66`, `R-NEAR-1` to `R-NEAR-3`), its post
(`R-PLAN-301` to `R-PLAN-306`, and `R-NEAR-20` under a block that raises a post) and the distance
of a leaf that is not kept (`R-PLAN-200`). Every other property keeps its value (`R-PLAN-309`).

The cells beside a cell along the path are copies of it, which settles two things. A stair's shape is
predicted `straight`, since the stair beside it continues its run. A leaf's distance is counted from
the logs through the leaves and never read from a neighbor's `distance`, so it is the least value the
path gives however long it is: leaves with no log within reach across the path hold 7.

`R-GRID-20`. A block that the registry dump does not list, or that the kit writes with a property or
a value the dump does not give it, is given as the kit writes it. To the cells around it, its
content is unknown. A side that would be predicted from it keeps its value, a corner that has to
read it is not predicted (`R-NEAR-7`), a post that has to read it keeps its value
(`R-PLAN-307`), a side of a wall under it that connects takes `connected` (`R-NEAR-3`), and no
leaf's path leads through or to it.

`R-GRID-21`. A kit is read as `ae/workspace/kit` reads it, with no registry. A request that cannot
be answered gets the first of these errors that applies.

| Error | Code | When | `data` |
|---|---|---|---|
| `Invalid params` | `-32602` | `R-GRID-15` | none |
| `Unreadable kit` | `-32803` | The text has a finding | none |
| `Unknown section` | `-32602` | The kit has no section of that name | `section` |

## Cases

A row that asks for several variants is several directories, whose names start with the name of the
row.

| Case | Requirements | What it shows |
|---|---|---|
| `read-sample` | `R-GRID-5` | The sample kit of the kit fixtures |
| `read-findings` | `R-GRID-5`, `R-GRID-6` | Several findings in order, and no kit |
| `read-syntax` | `R-GRID-6` | A syntax finding, whose name is null |
| `read-unlisted-block` | `R-GRID-5` | A block no registry has, read with no finding |
| `read-parts` | `R-GRID-5` | Parts with and without `else`, and a cell away by another amount each way |
| `paint-one-cell` | `R-GRID-9`, `R-GRID-11` | One changed cell, one edit, and every other byte kept |
| `paint-nothing` | `R-GRID-7`, `R-GRID-11` | The grid as it is and an empty list, both with no edits |
| `paint-comments` | `R-GRID-11` | Comments between rows and in the legend, tabs, and rows that share a line |
| `paint-line-endings` | `R-GRID-11`, `R-GRID-12` | A text with carriage returns keeps them, and a new letter's line has one |
| `paint-two-letters` | `R-GRID-9` | A role with two letters: unchanged cells keep the second, painted ones get the first |
| `paint-new-letter` | `R-GRID-10`, `R-GRID-12`, `R-GRID-13` | A role and a brace with no letter, in a legend on one line |
| `paint-new-letter-lines` | `R-GRID-12` | A legend with a letter to a line and a comment after the last |
| `paint-letters-taken` | `R-GRID-10` | A name whose letters are all taken, and one with digits and underscores |
| `paint-letter-order` | `R-GRID-10` | Two paints that want one letter, with the sections of the request in another order than the file |
| `paint-empty-legend` | `R-GRID-12` | A legend with no letter, written `{}`, `{ }` and with a comment inside, a case each |
| `paint-utf16` | `R-GRID-11` | Positions after a character outside the basic plane, in UTF-16 |
| `paint-part-named-as-section` | `R-GRID-8`, `R-GRID-11` | A part with the painted section's name keeps its text |
| `refuse-` cases | `R-GRID-14` | Each row of the table, and each pair of neighboring rows that can meet |
| `section-parapet` | `R-GRID-16`, `R-GRID-18`, `R-GRID-19` | Walls on a deck connect along the path and drop their posts, and an empty cell is null |
| `section-wall-under-wall` | `R-GRID-19` | A wall under a wall takes `tall` where it is covered and `low` where it is not, and a post stays up where the sides form no line |
| `section-wall-under-arms` | `R-GRID-19` | A wall under a fence takes `tall` where an arm covers it and drops its post under arms along its line, and a block that raises a post with no arms raises it |
| `section-beside-a-block` | `R-GRID-19` | A fence and a wall connect to the full face of a block and not to air |
| `section-stairs` | `R-GRID-19` | Stairs that would turn a corner at a single station are straight, whatever shape the kit writes |
| `section-leaves` | `R-GRID-18`, `R-GRID-19` | Leaves beside a log, leaves away from it, leaves with none in reach and kept leaves |
| `section-brace` | `R-GRID-16`, `R-GRID-18` | A brace cell takes the `flat` block, and `at` and `bay` change nothing |
| `section-unlisted` | `R-GRID-20` | A block the registry dump lacks and a state it does not give, each beside and above a wall |
| `section-no-snapshot` | `R-GRID-17` | No retained snapshot, so each block is as written |
| `refuse-section-` cases | `R-GRID-21` | Each row of the table of `R-GRID-21`, and each pair of neighboring rows that can meet |
