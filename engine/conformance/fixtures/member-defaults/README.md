# Default elements and data files

An element kind can say which element or which data file an optional member stands for when a design
leaves it out: a structure with no `type` has the plain type its extension ships, and a bridge with
no `kit` is built with the plain kit. The Engine has to know the default. A lowerer cannot fetch one
itself, since it reads only what its element names, and a solver that picked one alone would leave
every element that relies on it looking current after the default changed.

The defaults of integers, exact numbers and choices are the subject of the member presentation
fixtures. The rules here are those of a default that is an element or a data file.

## What a kind declares

`R-DEFAULT-1`. The presentation of an optional member of type `ELEMENT` can give the name of an
element as its default. The presentation of an optional member of type `DATA_FILE` whose file is raw
or a kit can give a string as its default, in the form of `R-LIBFILE-1`: a library's id, a colon and
a path. A path alone is refused, because it would mean a different file for each owner of a design
file. The member belongs to an element kind or to a part kind.

`R-DEFAULT-2`. These are `AE8014` `invalid_member_default`: a default on a required member, on a
member of another type, on a list of elements, on a solved data file, on a record field or on a
setting; an element's name for a data file and the reverse; a string that has not the form of
`R-LIBFILE-1`; a path under `solved/` or `stores/`; and, for a member that names a kit, a path that
does not end in `.aekit`. A declaration that inherits a setting has no default, as before.

`R-DEFAULT-3`. The registry judges the form of a default and nothing else. Whether the site has the
element or the file is a question for each site.

## What a site makes of it

`R-DEFAULT-4`. An element that leaves out a member with such a default uses the default. It counts as
named by the element wherever the Engine follows what an element names:

- every read the kind declares through the member, of a feature, a facet, a composed facet or a
  digest, is of the default element, which is lowered first, and a loop through it is a `cycle`;
- the default file is one of the plan's `data_files`, is covered by the model hash, is read once with
  the others, and is an input an editor watches;
- a default file whose name ends in `.aekit` is read and judged as a kit the element names;
- `ae solve --stale` and every other listing of pending solves put the element after its default
  element when the kind reads a digest through the member;
- a solve captures the default element and the default file as it captures named ones.

`R-DEFAULT-5`. `Element.has` stays false for the member. `Element.element`, `Element.dataFile` and
`Element.kit` read what the design wrote, so they throw for it as for any member left out.
`Element.elementOrDefault`, `Element.dataFileOrDefault` and `Element.kitOrDefault` take the member's
declaration and give what the design wrote, or else the default. Without either they throw
`IllegalArgumentException`, as `integerOrDefault` does. `dataFileDigest` gives the digest of the
bytes that `dataFileOrDefault` gives, and still throws `IllegalStateException` for a member that is
left out and has no default. The reads of `R-DEFAULT-4` need no other call.

`R-DEFAULT-6`. The digests of an element are those it would have with its default elements and default
files written out. So `digest` covers the name of a default element, `digestOf` covers that and the
bytes of a default file, and writing a default into the design, or taking it out again, changes no
digest. Defaults of integers, numbers and choices stay outside the digests, as they were.

`R-DEFAULT-7`. A new version of a component that names another default changes the digests of the
elements that rely on it as writing out the new default would, and of no others. The path of a file
is in no digest, so another path with the same bytes changes none. An edit to the bytes of a default
file changes the digests that cover them. An edit to a default element changes what `digestOf` gives
through the member. An element that writes the member with another element or file is touched by none
of these. One that writes the default itself follows edits to that element or file as if it left the
member out, and does not follow a new default.

`R-DEFAULT-8`. A lowerer, a part lowerer, a rule, a report contributor, a solver and a tool that are
given one element over one capture of the site get the same defaults.

`R-DEFAULT-9`. The context of an accepted solve records a default that the solver looked up, by
`elementOrDefault`, `dataFileOrDefault`, `kitOrDefault` or a read through the member, as a row of
`memberDefaults`: the type is `ELEMENT` or `DATA_FILE`, spelled as the types of the other rows are,
and the value is the name or the string as the kind declares it. A lookup that threw because the
member has no default is a row with a null value, as it is for the other defaults. The solve is stale
once the row no longer holds. A solve that looks up none keeps its context's bytes.

## When the site does not have it

`R-DEFAULT-10`. A default the site does not have is `AE2344`, one finding for each element that
relies on it, placed at the element's name. It names the default as declared. Two members of one
element that share a missing default give one finding, since one library is the remedy. The cause
is `unknown_element` when no element of the design files has the name, `unlocked_library` when
`ae.lock` names no library of the id, `missing` when the library has no such file, and
`unreadable_kit` when the file is a kit with findings, which are reported in the kit. The first three
are findings of binding. The last comes when kits are read (`R-KIT-23`).

`R-DEFAULT-11`. The finding's explanation names the members of the element that rely on the default,
in the order in which the kind declares them, and the library to add. For a file it is the library of
the string. For an element it is the library with the id of the component that declares the kind,
because a component carries its library under its own id (`R-DIST-44`).

`R-DEFAULT-12`. An element that writes the member gets no such finding, whatever the default is. A
kind that no element of the site uses gives none either.

## What an editor shows

`R-DEFAULT-13`. The members reply gives the default as `default`: the element's name, or the string
of the file. Hover on the member's name says ``Default: `plain_stone`.``, or for a file
``Default: `"urban_infrastructure:kits/plain_stone.aekit"`.``, whether or not the element writes the
member. The hover of a number or a choice shows no default. Printing a member with the value of its
default writes it, as for any other value.

`R-DEFAULT-14`. An element is renamed by hand. Those that relied on its old name as a default get
`AE2344`.

## Cases

The command line's `MemberDefaultsConformanceTest` compiles the component of its
`fixture/fallback` sources and runs these files with it. Its `post` kind gives `style`, `kit` and
`notes` the defaults `plain_style`, `fixture.fallback:kits/plain.aekit` and
`fixture.fallback:notes/plain.txt`, and reads the style's digest and its published `height`. A
`style` has a `width` and a `finish` file with defaults of their own. The `pair` and `gate` kinds
each give two members one default, the `ring` kind reads a feature through a member whose default is
the ring named `loop`, a `pier` carries `main_deck` by default and `chair` is a part kind with a
default style. A `style` and a `post` can be solved.

| Files | What they show | Rules |
|---|---|---|
| `site/` | `bare` leaves the three members out, `written` writes the three defaults and `own` writes others. `styles.ae` is a design file of the site, or of the library in the plan case | |
| `library/` | The locked library, with the default kit, notes and finish | |
| `base/kinds.txt` | The kinds, for the test that keeps every fixture in canonical form | |
| `plan/cells.txt` | The plan's cells: element, position and block. The height comes from the style, the block from the notes and one more cell from a kit with a section named `tall` | `R-DEFAULT-1`, `R-DEFAULT-4`, `R-DEFAULT-5` |
| `solve/` | What the solver of each post is given | `R-DEFAULT-5`, `R-DEFAULT-8` |
| `missing/` | The designs with defaults the site lacks, and the findings without the library, without its files and with a kit that cannot be read | `R-DEFAULT-10`, `R-DEFAULT-12` |
| `cycle/` | Two rings that read each other, one of them through its default | `R-DEFAULT-4` |
| `spans/` | A refused pier silences the deck it carries, whether it writes `carries` or leaves it out. Without the pier the deck has `AE4173` | `R-DEFAULT-4` |
| `parts/` | A part kind's element stamps the block its default style chooses | `R-DEFAULT-1`, `R-DEFAULT-8` |
| `renamed/findings.txt` | The default style renamed in its design file, and the post that relied on it | `R-DEFAULT-14` |
| `refused/findings.txt` | A component whose kinds declare defaults no member can have | `R-DEFAULT-2` |

The test also plans a site whose one post leaves everything out, and checks the manifest's
`data_files` (`R-DEFAULT-4`). It accepts each solve, then edits the default style and each default
file and writes the defaults into `bare`, and checks which solves are stale (`R-DEFAULT-6`,
`R-DEFAULT-7`) and in which order they run (`R-DEFAULT-4`). In a findings file, `<digest>` stands
for the digits of a jar or of a library.
