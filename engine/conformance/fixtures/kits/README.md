# Kit fixtures

These conformance fixtures cover kits. A kit is a text file that holds a structure's look: the
blocks it is built from, the cross-sections drawn as grids and the small stamps. A case is a kit
file and either the kit it reads as or its findings. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `kit.aekit` | The kit file |
| `registry.json` | Optional. The registry dump the kit's blocks are judged against. Without it the kit is read with no registry |
| `families.json` | Optional, beside `registry.json`. The families of the locked block packs, as a pack's `families.json` declares them. Without it the kit is read without them |
| `kit.json` | The kit the file reads as, valid against `contracts/schemas/kit.schema.json`, for a case with no finding |
| `findings.txt` | The findings, for a case that has any |
| `canonical.aekit` | Optional. The canonical form of `kit.aekit`. Without it, a kit that matches the grammar is its own canonical form |

A case holds exactly one of `kit.json` and `findings.txt`.

A line of `findings.txt` is `code cause path line:column name`, with lines and columns counted from
1 in code points. The name is what fills `{member}` or `{name}` in the message, and a syntax
finding has none. The lines are in the order of `R-KIT-19`.

From `engine/`, run `./gradlew -p build-logic test --tests '*KitFixturesTest'`. That test reads every
case with a reader of its own, written from the rules below and the language grammar, and compares
the findings, the kit and the canonical form with the files here.

## The file

`R-KIT-1`. A kit is a file whose name ends in `.aekit`. It has the encoding, the grammar and the
syntax findings of a design file, `AE1001` and `AE1004`. A kit with any of those has no other
finding.

`R-KIT-2`. A kit is not a design file. Its blocks are entries and not elements, so no element kind
is looked up for them, their names never meet an element's name, and no lowerer sees them. A reader
of its own reads them, because a legend and a grid have no member type an element kind could
declare. The path rules of a data file are all that binding checks. The findings below come from the
reader, wherever a kit is read.

`R-KIT-3`. An entry is a `kit`, a `brace`, a `section` or a `part`. Any other block is `AE2600`
`unknown_entry`, placed at the block's type and naming the type. Nothing inside it is judged.

`R-KIT-4`. A file holds exactly one `kit` entry, in any place among the others. Its name is the
kit's name and does not have to match the file's. A file with none is `AE2600` `no_kit`, placed at
1:1 and naming `kit`. Each one after the first is `AE2600` `several`, placed at its type and naming
it, and nothing inside it is judged.

`R-KIT-5`. The keys of each entry are the ones below, and every key is required unless the table
says otherwise. A key the entry does not have is `AE2003` `unknown`, placed at the key, and its
value is not judged. A key written more than once is `AE2003` `duplicate` at each place it is
written. A key left out is
`AE2003` `missing`, placed at the entry's type, or at the opening brace of a cell. The keys of
`roles` and `legend` are the author's, and a repeated one is `duplicate` too.

| Entry | Key | Value |
|---|---|---|
| `kit` | `version` | The integer `1`, or `2` with surfaces |
| `kit` | `surfaces` | Required only for version 2. A nonempty record of role names and nonempty lists of partial variants |
| `kit` | `roles` | A record that gives each role a block string. It can be empty |
| `kit` | `legend` | A record that gives each letter a word. It can be empty |
| `brace` | `flat`, `gentle`, `diagonal`, `steep` | A block string for each slope band |
| `section` | `bay` | An integer, at least 1 |
| `section` | `at` | A list of two integers, across and down |
| `section` | `rows` | A list of strings |
| `part` | `cells` | A list of records. It can be empty |
| `part` | `else` | Optional. A word |
| cell of a part | `at` | A list of three integers, forward, up and right |
| cell of a part | `role` | A word |

`R-KIT-6`. A value of another type is `AE2004` `wrong_type`, and a string where a word belongs is
`AE2004` `quoted_word`. Both are placed at the value and name the key. A list with an item of the
wrong type is placed at the list, except that a `rows` list of nothing but strings and words is
`wrong_type` at each word, as a list of strings in a design file is, so an editor can offer to quote
the word. Such a value is judged no further, and nothing that needs it is judged: with no `roles`
record to read, no role is undeclared, and with no `legend` record no letter is.

`R-KIT-7`. Each value of a repeated key, and each entry of a repeated name, is judged. A rule that
compares a value with others of the file takes the first of a repeated key and the first entry of a
repeated name for those others:

- The first `roles`, `legend` and `rows` are the ones that names, letters and each `at` of a section
  are judged against.
- `duplicate_cell` looks at the first `at` of each cell and at no other.
- `else_loop` follows the first `else` of the first part of each name, and is raised at no other.

Two findings look across every value of a repeated key. `undeclared_letter` is raised once for each
character of a section over all the `rows` it writes, and `duplicate_cell` compares a cell with
every earlier cell of the part over all the `cells` it writes.

`R-KIT-8`. `version` is the version of this format. An integer other than 1 or 2 is `AE2600`
`unsupported_version`, placed at the integer and naming the kit. A file with such a finding has
findings of no other kind, because the rules of another version are not known.

Version 2 follows the surface heights contract. Each variant requires a block string and
an exact height. A name missing from roles gets `AE2602` `undeclared_role` at the name.
For `AE2605`, mark the empty record or list, the invalid or repeated height, or the
repeated block string. Compare states within one role, including the full block, using
registry defaults when available. Name the role, or `surfaces` for an empty record.

`R-KIT-9`. Two braces, two sections or two parts of one name are `AE2600` `duplicate_name`, placed
at the name of each. A brace that has the name of a role is `duplicate_name` as well, placed at the
brace's name, because a legend can name either. A name that breaks both rules has one finding. A
section and a part can share a name, and either can share one with a role or a brace.

## Blocks

`R-KIT-10`. A block string is a block id, and after it an optional list of properties in brackets,
as in `minecraft:stone_brick_stairs[facing=east,half=top]`:

```ebnf
blockString ::= id ( '[' property ( ',' property )* ']' )?
id          ::= [a-z0-9_.-]+ ':' [a-z0-9_./-]+
property    ::= word '=' word
word        ::= [a-z0-9_]+
```

It holds no spaces. An id has at most 256 characters, a word has at most 64, and no property is
given twice. The properties can come in any order. Any other string is `AE2601` `malformed_block`,
placed at the string's opening quote and naming the string.

`R-KIT-11`. A property the string leaves out takes the value of the block's default state. The sides
of a block that connects to its neighbors, such as a wall, and the shape of a stair come from the
finished run instead, as they do for any planned cell.

`R-KIT-12`. A kit read with a registry has its blocks judged against it. A block the registry does
not list is `AE2601` `unlisted_block`. A property the block does not have, or a value the property
does not take, is `AE2601` `invalid_state`. Both are placed at the string's opening quote and name
the string. A kit read with no registry, as a formatter reads one, gets neither.

When the kit is read with the families of the site's locked block packs as well, a block whose
sides or shape follow its neighbors in a way that no pack describes is `AE2601`
`undescribed_state`, unless the string writes those properties out. `R-NEAR-10` to `R-NEAR-13` in
`../neighbor-states/README.md` say which blocks those are.

The registry and those families are all a kit's blocks are judged against. A block with a block
entity that no locked block pack describes is refused with `AE5001` when a design places it, as any
planned block is.

`R-KIT-13`. A kit holds no block entity data in version 1. A block that has a block entity gets its
default payload.

## Roles and paints

`R-KIT-14`. A kit's role is a name for a block, and the Engine gives the name no meaning. It is not
an ownership role, which is the `Role` a component registers with a spatial class. A kit states no
ownership role, spatial class or firmness. The component that uses the kit gives each cell its
ownership role when it lowers.

`R-KIT-15`. A legend gives a letter from `a` to `z` to a role or to a brace. Any other key is
`AE2003` `unknown`. A word that names neither a role nor a brace is `AE2602` `undeclared_role`,
placed at the word and naming it, and the letter still counts as declared. A role or a brace can
have no letter, and it can have more than one. A cell painted with a brace takes one of the brace's
four blocks, by the slope of the path where the section is built. The kit gives the blocks and does
not say which slope a station has. What builds a section at a station says that.

## Sections

`R-KIT-16`. A section is one cross-section of a path, drawn as it is seen looking along the path.
The first row is the top, and each row runs from left to right. Each character is one cell: a dot is
an empty cell, and a letter is a cell of the paint the legend gives it.

- `rows` with no row, or with an empty first row, is `AE2603` `empty_grid`, placed at the list's
  opening bracket. Nothing else about the rows is judged, and `at` is not checked against the grid.
- The first row gives the width. Each other row of another length is `AE2603` `row_length`, placed
  at the row's opening quote.
- A character that is neither a dot nor a letter of the legend is `AE2602` `undeclared_letter`,
  naming the character. It is raised once for each such character of a section, at the first place
  it stands, reading the rows in order.
- `at` is the cell that lies on the path, as its column and its row, counted from 0 at the top left.
  A cell that is not in the grid is `AE2603` `outside_grid`, placed at the list.
- `bay` is how many blocks a preview repeats the section over. It changes nothing that is built. A
  `bay` below 1 is `AE2603` `invalid_bay`, placed at the integer.

An `AE2603` finding names the section.

## Parts

`R-KIT-17`. A part is a small stamp. A cell's `at` is how many blocks forward, up and to the right of
the placing point it lies, any of them negative for the other way, and its `role` is one of the
kit's roles.

- A `role` that names no role, a brace's name among them, is `AE2602` `undeclared_role`, placed at
  the word and naming it.
- A cell at a place an earlier cell of the part has is `AE2604` `duplicate_cell`, placed at the
  later cell's `at` list and naming the part.
- `else` names the part to use where this one does not fit. A word that names no part is `AE2602`
  `undeclared_part`, placed at the word and naming it.
- Parts whose `else` leads back to themselves, over any number of steps, are `AE2604` `else_loop`,
  one for each part on the loop, placed at its `else` word and naming the part. A part that leads
  into a loop it is not on has no finding.

`R-KIT-18`. Every block in a kit is written for a path that runs east: a stair with `facing=east`
climbs along the path. A use of the kit turns the block from there. The Engine turns the cells of a
part it stamps by the stamp's turns, and the block of a brace it lays by the way the brace climbs.
It lays the sections of a sweep as they are given, so what builds a sweep's sections from a kit's
section turns their blocks to the way the path runs.

## Results

`R-KIT-19`. Findings are in ascending order of line and then of column, and at one place in code
point order of code, then cause, then name.

`R-KIT-20`. A kit with a finding gives no kit. One with none reads as `kit.json` shows: roles,
letters, entries and cells in the order of the file, block properties in code point order of their
names and only those the file gives, each section's cells as rows of role and brace names with
`null` for an empty cell, and `else` only for a part that has one. The same bytes and the same
registry give the same kit and the same findings.

`R-KIT-21`. The canonical form of a kit is the canonical form of a design file, except that the
`rows` of a `section` entry, when the list is not empty, always has one item to a line. A formatter
needs only the grammar, so a kit with findings has a canonical form whenever it matches the grammar.

## Where a kit lives

A kit can be any data file: it lies anywhere under the `data/` directory of a site or of a library,
under the path rules of `AE2340`, and `data/kits/` is only the usual place. A library ships a kit in
its own `data/` directory. A component's lowerer reads nothing but the data files its element names,
so a component ships a kit in a library too, not as a resource of its jar. A member names a data
file by those path rules, which look under the `data/` of the site or library whose design file
names it, or of a library whose id starts the string, as the next section says.

## Data files of a library

A path alone names a file of the site or library whose design file holds the member, so it gives
a site no way to name what a library ships. A string that starts with a library's id and a colon
does, as in `"example.tiles:kits/blue.aekit"`. These rules hold for every data
file, a kit or not.

`R-LIBFILE-1`. The string of a raw data member can be a library's id, a colon and a path. The id is
a key of the lock's `libraries`, in the form a component id has, and the path has the form `AE2340`
gives. It names the file at that path under the `data/` of that library's directory. It means the
same in a design file of the site and in one of any locked library, the named library itself
included. A string with no colon keeps its meaning.

`R-LIBFILE-2`. A string with a colon whose id or path does not have its form, or that has a second
colon, is `AE2340` `malformed_path`. An id that `ae.lock` does not name under `libraries` is
`AE2340` `unlocked_library`, and the file is then not looked for. A file that is not there is
`missing`. Each finding is placed at the opening quote and names the string as written.

`R-LIBFILE-3`. A path under `solved/` or `stores/` of a library is `missing` in this form, whatever
is there. A library's solved files and stores are not for others to read.

`R-LIBFILE-4`. The file's bytes are covered as those of a site's own data file: by the digest of the
member's file, by the digest of the element that others take, and by the plan's `data_files` and
model hash, at its path relative to the site inside the library's directory. The digests take the
bytes and neither the id nor the path, so a new version of a library that keeps the bytes of a file
leaves the elements that name it current, and one that changes them makes those elements stale.

An applied plan is out of date once the lock no longer names the library directory that a file of its
`data_files` lies in, whether or not that directory is still on disk: `ae check` answers `AE6010`
`designs_changed`, as it does when a site's own data file changes. The plan holds paths and not ids,
so a lock that only exchanges the ids of two libraries it still names is not noticed until the site
is planned again.

`R-LIBFILE-5`. A kit named in this form is read and judged as any other, and its findings are placed
in the library's file.

`R-LIBFILE-6`. In an editor, a string in this form gets what one without a colon gets: hover says
which file it names, in which library, and whether it is there.

## Kits a site names

`R-KIT-22`. A compile of a site reads each kit the site names: each file whose name ends in `.aekit`
that a raw data member of a bound element names, an element of a locked library included. It reads
the file once, however many members name it, and judges it as `R-KIT-12` does, against the registry
the site is compiled with and the families of the site's locked block packs. A kit that no member
names is not read. A kit without a finding changes nothing about the
plan: the member still gives the lowerer the bytes, and `data_files` and the model hash hold the
file as they hold any other data file.

`R-KIT-23`. A kit with a finding refuses the site before any element is lowered, as a finding of
binding does, so nothing is planned and no solver starts. The kit's findings are placed in the kit,
at its path relative to the site. Each member that names the kit also has `AE2340`
`unreadable_kit`, placed at the member's string and naming the path as written, which is what leads
from the kit to the elements that need it. The findings are in ascending order of path in code point
order, and those of one file are in the order of `R-KIT-19`.

`R-KIT-24`. Kits are read once every member is bound. A site with a finding of an earlier stage has
those findings and none of its kits'.

## A kit in a lowerer or a solver

`R-KIT-25`. A data file member can be declared to name a kit, with `Member.kitFile`. It binds, moves
and is digested as a raw data member: `dataFile` gives the bytes of the file and `dataFileDigest`
their digest. A path that does not end in `.aekit` is `AE2340` `not_a_kit`, placed at the member's
string, since nothing else would read, format or check that file as a kit. It names a locked
library's kit as `R-LIBFILE-1` says, and a path of that form is refused the same way. `R-KIT-22` to
`R-KIT-24` hold for it as they do for a raw member that names a kit.

`R-KIT-26`. `Element.kit` gives a lowerer, a part lowerer, a rule, a report contributor, a solver
and a tool the kit such a member names. They are given an element over one capture of the site, so
they get the same kit. None of them runs over a kit with a finding (`R-KIT-23`): no element is
lowered, no solver starts and a tool does not begin, since the finding refuses the site as any other
finding of its sources does.

`R-KIT-27`. A kit gives its name and the names of its roles, braces, sections and parts, each list in
the order of the file. Each kind of entry has a question that says whether the kit has one of a name.
Asking for one that it does not have is an `IllegalStateException`, as reading an optional member
that the design left out is, so a component asks first and stops with a message of its own that
names the role, the kit and whatever asked for it.

`R-KIT-28`. The kit gives blocks and the component gives ownership. Wherever the kit makes parts for
a form, it asks the component's `KitPainter` for each paint: a role or a brace, by name, with the
block to place. The painter gives the part, or none to leave the paint's cells out. The kit asks in
the order of the cells it builds, once for each cell. The kit gives the block already turned where
the kernel would not turn it, which is in a section, and as the file writes it where the kernel turns
it, which is in a part and in a brace.

`R-KIT-29`. A brace gives the four parts of a `Brace.Parts`, with the blocks as the file writes them.
The kernel picks one by the slope of each line and turns it the way the line climbs. A painter that
leaves one of the four out is an `IllegalArgumentException`, because a brace has a part for every
slope.

`R-KIT-30`. A part gives the cells of a `Form.Stamp`, by their offset from its origin before any
turn: `forward` is x, `up` is y and `right` is z. The stamp's turns are 0 for a path that runs east,
1 for south, 2 for west and 3 for north, and `Kit.turns` gives them for a side. The kernel turns the
offsets and the blocks. A block with a directional property that it cannot turn is `AE3003`
`undeclared_direction`, as in any stamp. The kit says whether a part has an `else` part and names
it. Whether a part fits is the component's to judge.

`R-KIT-31`. A section is built at a station: for the way the path runs there, and for the rise and
the run of the slope the station is on. It gives the sections of a sweep's profile or of a key. The
cell `at` lies on the path. A cell `n` columns to the right of it has `across` `n`, and one `n` rows
above it is `n` up. In each column, cells next to each other whose parts are equal are one section,
from the lowest to the highest. The sections are in ascending order of `across` and then of height,
and none has a name. A slot or a brace that follows a section needs a name, which the component
gives when it copies the section or adds one of its own.

`R-KIT-32`. A cell painted with a brace takes the block of the slope band that `Brace.Parts` gives
the rise and the run it was asked for, with their signs left out of the choice of band: `flat` with
no rise, `gentle` when the rise is less than half the run, `diagonal` up to twice the run and
`steep` above that. The run is not below 0. The component knows the leg the station is on, so it
gives the slope of the leg. The heights of neighboring stations would not do: a path that rises 1 in
4 has three flat steps and one diagonal one, and none that is gentle.

`R-KIT-33`. A section's blocks are turned from east to the way the path runs, with the rule of a
stamp. A brace's block is turned the way the slope climbs, which is against the path when the rise is
below 0. When a block has a directional property that the turn does not know, the section cannot be
built there and the kit throws a `LoweringRefusal` whose message names the section, the block and the
side. A lowerer that lets it pass gets the finding of any refused lowering. A solver can catch it
and stop. No block is turned to face east, so such a kit still works for a path that runs east,
except for a brace on a falling slope, which is turned to face west.

`R-KIT-34`. The Engine gives no name in a kit a meaning here either. Nothing in the API names a kind
of structure, and no result depends on what a role, a brace, a section or a part is called.

`R-KIT-35`. A solve records each block that a kit turns for its solver, in the kits of the target and
of the elements it names, as `Problem.lower` records the blocks of its forms, under `loweredBlocks`
(`R-FORMS-12`). The block is recorded before a refusal is thrown, since a solver can catch it, and
with no registry the registry is recorded as unavailable. A block that is not turned is not looked up
and not recorded. So a registry that turns such a block another way, or can no longer turn it, leaves
the solved file stale. A tool records nothing.

## A kit in an editor

These rules say what the language server does with a kit a client holds open. Its formatting is
`R-FMT-5`.

`R-LSP-178`. A document is a kit when its URI's path ends in `.aekit` and it is a data file of the
site or of a locked library. The server decides by the path alone and ignores the `languageId` the
client sends, so a client can send the same one as for a design file.

`R-LSP-179`. A compile takes the text of an open kit in place of the file, as it does for an open
design file: opening, changing, saving or closing one starts a compile, the compile's versions hold
it, and closing it brings back the file's bytes. A member that names a kit which is open and not yet
saved to disk is still `missing`, because the text has no file. What a solve captures holds the open
text as well, so a solved file that depends on an unsaved kit is stale on disk until the kit is
saved. The lock is checked against the saved files, so an open file of a locked library is compiled
as the editor holds it and the library is not refused for what has not been saved.

`R-LSP-180`. An open kit gets every finding of its reader as diagnostics at their places in the open
text, judged as `R-KIT-12` judges it: against the registry of the compile and the families of the
locked block packs that the compile reads. A compile whose lock does not load reads no family, so it
finds no block undescribed. This holds for a kit no member names, and for one in a site whose
compile stops at an earlier stage (`R-KIT-24`), since a person who edits a kit has to see what is
wrong with it either way. A kit that no member names refuses nothing: the site compiles and plans as
it would with the kit closed.

`R-LSP-181`. Each member that names a kit with a finding gets the diagnostic `AE2340`
`unreadable_kit` in its design file (`R-KIT-23`), from the same compile that gives the kit its own.
Both clear with the compile of the text that mends the kit.

`R-LSP-182`. Completion outside every entry offers the entry types `brace`, `kit`, `part` and
`section`, without `kit` when the file has one. Inside an entry, where a key belongs, it offers the
entry's keys that are not written yet, and inside a cell of a part the cell's. `roles` and `legend`
have the author's own keys, so nothing is offered for one.

`R-LSP-183`. Completion of a word offers the names of the open text that can stand there:

- the roles and braces at a value of `legend`,
- the roles at the `role` of a cell,
- the other parts at an `else`.

`R-LSP-184`. Completion inside a block string, at a value of `roles` or a band of a `brace`, offers
the ids of the registry's blocks before the opening bracket. Inside the brackets it offers the
properties of the named block that the string does not give yet, and after a property's `=` that
property's values. Without a registry, and for a block it does not list, it offers nothing.

`R-LSP-185`. Hover over an entry type or one of its keys says what it holds. Hover over a role, where
it is declared or used, gives its block string and its letters. Over a brace it gives the four
blocks and the letters. Over a letter, at its key in `legend` or in a row of a section, it gives the
role or brace the letter paints and that one's block or blocks.

`R-LSP-186`. Definition leads from a role or brace in `legend` and from the `role` of a cell to the
key or the entry's name that declares it, from an `else` to the name of the part, and from a letter in
a row to its key in `legend`. A repeated name leads to the first, as it does for the reader
(`R-KIT-7`).

`R-LSP-187`. References of a role, a brace, a part or a letter are its uses in the kit, in the order
of the file, with its declaration when the client asks for it. They are the same whether the cursor
is on the declaration or on a use.

`R-LSP-188`. Definition from the string of a raw data member that names a kit leads to the start of
that file, in the site or in a locked library (`R-LIBFILE-1`). A member that names no kit, or one
that is not there, leads nowhere.

`R-LSP-189`. A kit has no document symbols, no quick fix and no rename. The first two answer an empty
list, and a rename answers as one at a place with no name does. A kit in a locked library gets
everything else above but no edit.

## Cases

`R-KIT-2`, `R-KIT-11`, `R-KIT-13`, `R-KIT-14` and `R-KIT-18` say how a kit is used once it is read,
so no case here shows them. `R-KIT-22` to `R-KIT-24` need a site, and the plan fixtures `planned-kit`,
`refused-kit` and `refused-kit-unbound` show them. `R-KIT-25` to `R-KIT-35` need a component, and the
lowering and solver fixtures whose names start with `kit-` show them, as this table lists them. The
lowering cases are under `lowering/`, the `kit-solve-` cases under `solver-kits/` and `kit-member`
under `components/`. The rules of a kit in an editor need a server, and the cases under `lsp/`
whose names start with `kit-` show them.

| Requirement | Cases that show it |
|---|---|
| `R-KIT-25` | `kit-not-a-kit`, `kit-headings`, `kit-broken`, `kit-member`, `kit-solve-library` (a library's kit) |
| `R-KIT-26` | `kit-headings` (a lowerer and a part lowerer), `kit-ask` (a rule), `kit-report` (a report contributor), `kit-solve-walls` and `kit-solve-library` (a solver), `kit-broken` and `kit-solve-broken` (neither runs), and `ServeCommandTest` of the CLI (a tool does not begin) |
| `R-KIT-27` | `kit-ask`, `kit-missing-entry` |
| `R-KIT-28` | `kit-headings` (a paint left out), `kit-ask` (the order, and the blocks as given), `kit-solve-walls` |
| `R-KIT-29` | `kit-braces`, `kit-ask` |
| `R-KIT-30` | `kit-stamps`, `kit-unturnable-part`, `kit-ask` |
| `R-KIT-31` | `kit-headings`, `kit-curve` |
| `R-KIT-32` | `kit-slopes`, `kit-ask` |
| `R-KIT-33` | `kit-headings`, `kit-curve`, `kit-slopes`, `kit-unturnable-section`, `kit-ask`, `kit-solve-unturnable` |
| `R-KIT-34` | No case can show the absence of a meaning. Each kit of these cases names its entries freely and the components choose what to build from them |
| `R-KIT-35` | `kit-solve-record`, `kit-solve-unturnable` |

The rules of a data file of a library need a site too: the language fixtures `library-file-named`,
`library-file-refused` and `library-file-malformed` show `R-LIBFILE-1` to `R-LIBFILE-3`, the
lowering fixture `data-file-library-named`, the plan fixture `planned-data-file-library`, the check
fixture `not-checked-library-upgraded`, `DigestsTest` and `VerifierTest` of the engine show
`R-LIBFILE-4`, the plan fixture `refused-kit-library` shows `R-LIBFILE-5`, and
`LibraryFileEditorTest` of the engine shows `R-LIBFILE-6`.

| Case | Requirements | What it shows |
|---|---|---|
| `sample` | `R-KIT-3`, `R-KIT-4`, `R-KIT-5`, `R-KIT-10`, `R-KIT-12`, `R-KIT-16`, `R-KIT-17`, `R-KIT-20`, `R-KIT-21` | A kit with a brace, a section and a part, judged against a registry, and already in canonical form |
| `paints` | `R-KIT-4`, `R-KIT-9`, `R-KIT-10`, `R-KIT-15`, `R-KIT-16`, `R-KIT-17`, `R-KIT-20` | A brace with a letter, two letters for one role, empty cells, an `else` chain, negative offsets, comments and names shared between entries of different types |
| `minimal` | `R-KIT-5`, `R-KIT-20` | A kit with no role, no letter and no other entry |
| `layout` | `R-KIT-20`, `R-KIT-21` | Rows written on one line get a line each, a single row does too, and short records are joined |
| `syntax` | `R-KIT-1` | A kit the grammar refuses has its syntax finding and no other |
| `numbers` | `R-KIT-1`, `R-KIT-21` | A number out of range, a fraction over 0 and an integer out of range, which hide the kit's other mistakes and leave it a canonical form |
| `no-kit` | `R-KIT-4`, `R-KIT-6` | A file with no `kit` entry, whose section raises nothing about its letters |
| `several-kits` | `R-KIT-4` | A second and a third `kit` entry, with nothing inside them judged |
| `entries` | `R-KIT-3`, `R-KIT-7`, `R-KIT-9` | An unknown entry, repeated names and a brace with a role's name |
| `repeats` | `R-KIT-7`, `R-KIT-9` | Which of a repeated key's values and a repeated name's entries the others are judged against |
| `across-keys` | `R-KIT-5`, `R-KIT-7`, `R-KIT-16`, `R-KIT-17` | One finding for a letter over two `rows` of a section, and a place taken across two `cells` of a part |
| `version` | `R-KIT-8` | Other versions are the file's only findings |
| `keys` | `R-KIT-5`, `R-KIT-7`, `R-KIT-15`, `R-KIT-19` | Unknown and repeated keys, and missing keys of a brace, a section, a part and a cell |
| `missing` | `R-KIT-5`, `R-KIT-19` | A kit with none of its keys, and a cell with no role |
| `values` | `R-KIT-6` | A value of the wrong type for each key, quoted words and unquoted rows |
| `unread-names` | `R-KIT-6` | `roles` and `legend` that are not records leave roles and letters unjudged |
| `blocks-malformed` | `R-KIT-10`, `R-KIT-12` | Strings that are not block strings, the longest id and words that are one, and an unlisted block that no registry judges |
| `blocks-refused` | `R-KIT-12` | A block the registry does not list, a property a block does not have and a value a property does not take |
| `undescribed` | `R-KIT-11`, `R-KIT-12`, `R-NEAR-10`, `R-NEAR-11`, `R-NEAR-12`, `R-NEAR-13` | A fence, a stair, a rail and bars whose sides or shape no family describes, beside blocks that a family describes and blocks the registry refuses |
| `written-state` | `R-KIT-11`, `R-KIT-12`, `R-NEAR-12`, `R-NEAR-13` | The same kit with those sides and shapes written out |
| `no-families` | `R-KIT-12`, `R-NEAR-13` | The same blocks read with a registry and no families |
| `names` | `R-KIT-15`, `R-KIT-16`, `R-KIT-17` | Undeclared roles, letters and parts, with one finding for each letter of a section, and a row counted in code points |
| `grids` | `R-KIT-16` | Rows of the wrong length, empty grids, an `at` outside the grid on each side and a `bay` of 0 |
| `parts` | `R-KIT-17` | A repeated cell, a part that is its own `else`, loops of two and of three, and a part that leads into one |
| `surfaces` | `R-KIT-8` | Partial heights remain in file order and the role supplies the full block |
| `surface-refused` | `R-KIT-8` | Missing role, empty list, repeated completed state, height 1 and duplicate exact heights |
