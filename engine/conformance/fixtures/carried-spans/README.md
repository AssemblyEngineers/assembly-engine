# Carried spans fixtures

These conformance fixtures cover spans and carriers: how an element says that a stretch of it has
nothing of its own to stand on, how another element says that it carries that stretch, the finding
of a stretch that nothing carries and the finding of a span that holds none of its element's cells. A
case states the extension elements of a site, the forms
each element's lowerer returned, the roles an element's `owns` block lists and the site's bounds. The
expected results are the cells each element sets, the findings and the cells of each finding. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Rules

`R-CARRY-1`. A lowerer returns `Form.Span(box, label)` for a box in which its element's cells stand
on nothing of their own. The label says which stretch it is, in the component's words. It has at
least 1 and at most 200 code points and no line break, and a `Form.Span` with any other label is
refused where it is made, with an `IllegalArgumentException`. An unpaired surrogate in a label is
replaced by U+FFFD (`R-TEXT-1` of the [broken text fixtures](../broken-text/README.md)).

`R-CARRY-2`. A lowerer returns `Form.Carrier(element, box)` to say that its element carries the named
element inside the box. The name can be that of any element. One that no element of the site has
carries nothing.

`R-CARRY-3`. Neither form sets a cell, takes one from another form or gives another element anything
to read. An element can return any number of both, and an element can have spans and be a carrier.
The order of the forms changes no cell and no finding.

`R-CARRY-4`. The box of a span holds at least one cell that the element's forms can set, before an
`owns` block drops any. A solid, a clear, a guarded solid, columns and a removal can set every cell
of their box, whatever stands there. The other forms can set the cells they give. For each label of
an element with a box that holds no such cell, the element has one finding of `AE4174` `no_cells`,
placed at its name, with the label after the message in place of its final full stop. A lowerer that
gives such a span has a mistake in it, so no `downgrade` block can name the code. An element that
sets a cell outside the site has none of these findings, since `AE5001` reports it, and neither do
the forms a solver lowers, which need not be all of the element's. Nor does an element with a sweep
that leaves the site under a role its `owns` block drops, since the cells of that sweep are not
known, nor does one held out of the plan for a conflict, which `AE3004` reports.

`R-CARRY-5`. The cells of a span are the cells inside its box that the element has in the plan. The
element has a cell that its forms set, once its `owns` block has dropped the roles it does not list,
when it owns the cell in the plan, alone or with another element. A guarded solid that leaves a cell
as it stands gives it to the element when the solid's block is not air, no form or element sets the
cell to another block, and no element of a higher standing than the solid's part sets it: structure
parts stand highest, then envelope parts, then firm earth, then air, then yielding earth. Once a plan
is applied, a guarded solid skips the cells it filled, and they hang there as they did before. A cell
whose block is another element's, such as a lane laid over a deck, still stands on what the deck
stands on. A cell with no owner is not one of them. A cell in conflict belongs to nobody, so a guarded
solid that leaves it does not make it the element's. A span with no cells left asks for nothing. The
cells of columns that were built are not known to a later plan, so a span over columns alone is judged
only while they are not there.

A removal, a guarded solid and columns read the block at a cell, and a clear or a removal can empty
what another form then fills. So which cells an element has can differ between a plan and the next
one after it is applied. For example:

- A guarded surface under another element's overlay of another block has the cell while it fills it,
  and not once the overlay's block stands there.
- A clear under the element's own guarded solid empties, in the next plan, the cells the solid
  filled, and the element no longer has them.
- A guarded solid under another element's guarded solid of a higher standing has the cells once both
  skip them.

No such change matters to a span whose box lies inside the box of a carrier: whichever of its cells
the element has, they are carried as long as the carrier counts by `R-CARRY-6`. A carrier with the
columns that rule names counts on every plan it is in. Any other carrier counts only while its own
element keeps a cell that holds a block other than air, and that cell can change in the same ways.

`R-CARRY-6`. A cell of a span is carried when it lies in the box of a carrier that names the element
and counts. A carrier counts when the element that returned it is another element, is in the plan and
either has a cell by `R-CARRY-5` that holds a block other than air, or returned a `Form.Columns` of a
block other than air under a role its `owns` block keeps. Such columns count whatever cells they set,
since what columns set depends on the ground, and their own blocks are ground once they stand, so
they give the same answer before and after a plan is applied. The price is that they count even where
another element replaces every cell of them, and where the ground in them is natural throughout and
they build nothing. Without such columns, an element that only clears cells, by a guarded solid of air
too, one whose `owns` block drops every part it builds and one whose every block another element
replaces carry nothing. The cells of a span can be carried by several elements, each some of them,
and a cell can be carried by more than one. The plan does not follow what a carrier stands on in
turn, so two elements that carry each other both count.

`R-CARRY-7`. The spans of an element with one label are one stretch. For each label of an element
under which some cell is not carried, the element has one finding of `AE4173` `uncarried`, placed at
its name. The label stands after the message in place of its final full stop, and the finding's cells
are the cells that are not carried, cut as the cells of every finding are.

`R-CARRY-8`. An element that a failed element names has no finding of `AE4173`. A failed element is
one with a finding of `AE3003`, `AE3005`, `AE3510` or `AE5001`. It names each element that a member
of it of type `ELEMENT` or `ELEMENTS` holds, in a record or not. It can be the carrier whose boxes
the plan does not know, and its own finding blocks the plan.

`R-CARRY-9`. A failed element's own spans are not judged, and its carriers do not count.

`R-CARRY-10`. The plan reads no block of the world to judge a span. Deleting an element from a design
releases its cells and leaves their blocks standing, so a snapshot taken after the build still shows
the carrier that the design no longer has. The component decides where its element needs carrying,
from what its solver or its members say.

`R-CARRY-11`. An element keeps its cells when it has a finding of `AE4173` or `AE4174`, and the plan
is written and blocks. A `downgrade` block of the element that names `AE4173` makes every finding of
that code at the element a warning. `downgrades.json` has one entry for the element and the code, however many
labels were found, and each label is still in a warning of the command's output. The block waives the
whole element, so it also covers a stretch whose carrier is deleted later. `ae check` evaluates no
span, and `AE4173` refuses no solve (`R-SOLVEADMIT-6` of the
[solve admission cases](../solve-admission/README.md)).

`R-CARRY-12`. Two elements that carry one stretch are most often one too many, such as a copy of a
bridge that stayed in the design. For each element with spans, take the cells it has by `R-CARRY-5`,
whether or not they lie in a span. Each other element claims the ones that lie in the boxes of its
carriers that name the element. Two elements share a stretch when the cells that both claim are more
than half of the smaller of their two claims, and at least one of those cells lies in a span. Each of
the two then has one finding of `AE4175` `shared_stretch`. The cells on standing ground count, so a
wall that goes on from a bridge shares one column of its whole length and not one of the few that
hang. A stretch that two elements claim whole gives the finding, and so does one that lies within the
stretch of a longer carrier, while two carriers that overlap by half of the shorter one or less do
not. Three elements that claim one stretch make three pairs, and each has two findings.

`R-CARRY-13`. For `R-CARRY-12` an element claims cells when its forms set a cell to a block other than
air, or hold a `Form.Columns` or a `Form.GuardedSolid` of one, under a role its `owns` block keeps.
Such a solid and such columns claim whatever stands in their cells, so the finding is the same before
and after a plan is applied. Where the stored blocks a guarded solid asks about are unknown, its
element has `AE5001` `unknown_content`, is failed and claims nothing. It does not matter whether the
element has such a cell in the plan: of two copies in one file the later takes every cell, and two
copies in different files are both held out of the plan by `AE3004`. The spans of a failed element or
of one held out of the plan are not judged, and a failed element claims nothing.

`R-CARRY-14`. `AE4175` is a warning, so it neither blocks a plan nor refuses a solve, and no
`downgrade` block can name it. It is placed at the name of the element that claims, with
`<other element> on <carried element>` after the message in place of its final full stop, and its
cells are the ones both claim, cut as the cells of every finding are. An `AE4173` of the carried
element stands beside it: the one asks which cells are carried, and the other who says so.

## Layout

`components/` holds the source of the component `fixture.spans`, which the plan fixtures named under
[Cases](#cases) use, and `fixtureJars` compiles it. Every other directory is a case. A case is a
directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `elements.txt` | The elements, one to a line, in ascending order of name, with the fields below separated by vertical bars |
| `forms.txt` | The forms the lowerers returned, one to a line, the lines of one element together in the order the lowerer returned them and the elements in ascending order |
| `owns.txt` | The roles an element's `owns` block lists, one element to a line as the name and the roles separated by commas, in ascending order of name; absent when no element has a block |
| `bounds.txt` | The site's bounds as one line, the lowest and the highest cell inside them separated by a vertical bar; absent when the case states none, and then the bounds hold every position the case names |
| `expected.txt` | The expected outcome, below |
| `findings.txt` | The findings of `AE4173` and `AE4174`, one to a line as `code cause file line:column`, in the order the plan prints them; absent when there are none |
| `uncarried.txt` | The findings of `AE4173` again, in the order of `findings.txt`, each as `element\|label\|cells`, with every cell that is not carried as positions separated by semicolons in ascending order of y, then z, then x; absent when there are none |
| `empty.txt` | The findings of `AE4174` again, in the order of `findings.txt`, each as `element\|label`; absent when there are none |
| `shared.txt` | The findings of `AE4175`, in the order the plan prints them, each as `element\|file line:column\|other\|carried\|cells` with every cell as in `uncarried.txt`; absent when there are none |

The fields of an element, in this order:

| Field | Holds |
|---|---|
| `name` | The element's name |
| `names` | `-`, or the elements that its members hold, separated by commas |
| `fails` | `-`, or `refused` for an element whose lowerer refuses it, which has no line in `forms.txt` |
| `place` | `file:line:column` of the element's name in its design file |

A line of `forms.txt` is one of these, where a position is `x,y,z`:

```
element|solid|min|max[|role]
element|clear|min|max
element|span|min|max|label
element|carrier|name|min|max
```

The role of a part is `main` when a line names none. The stored world of a case is air.

The first line of `expected.txt` is `blocking: true` or `blocking: false`. Each line after it is one
element, in the order of `elements.txt`, as `name|sets|findings`. The `sets` are how many cells the
element's forms set once the roles its `owns` block does not list are dropped, and 0 for an element
with a finding of `AE3003`. The `findings` are `-`, or the codes and causes of the element's
findings of `AE3003`, `AE5001`, `AE4173` and `AE4174` separated by semicolons, in the order the
plan prints them. Beside those of `AE4175` in `shared.txt`, a case states no finding of another code,
and `blocking` counts the findings of `expected.txt` alone, since `AE4175` is a warning. No two
elements of a case set one cell.

From `engine/`, run `./gradlew :engine:conformance --tests '*CarriedSpansConformanceTest'`.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `carried` | `R-CARRY-1`, `R-CARRY-2`, `R-CARRY-3`, `R-CARRY-6` | A deck with a span and a bridge that carries the whole of it have no finding |
| `carrier-deleted` | `R-CARRY-6`, `R-CARRY-7`, `R-CARRY-11` | The same deck without the bridge has one finding with every cell of the span, and none of the cells outside it |
| `carrier-short` | `R-CARRY-6`, `R-CARRY-7` | A bridge that covers part of the span leaves the rest in the finding |
| `carrier-moved` | `R-CARRY-2`, `R-CARRY-6` | A bridge that carries another deck over the same box, and one that names no element of the site, carry nothing of this one |
| `several-carriers` | `R-CARRY-6` | A bridge and a wall that overlap carry a span between them that neither covers alone |
| `carrier-without-cells` | `R-CARRY-6` | A carrier of an element that sets no cell and a carrier that names its own element do not count |
| `chain` | `R-CARRY-3`, `R-CARRY-6` | A bridge that carries a deck has a span of its own, which a second element carries |
| `labels` | `R-CARRY-3`, `R-CARRY-7` | Two boxes with one label are one finding, a third box with another label is a second, and the findings are in order of message |
| `span-outside` | `R-CARRY-4`, `R-CARRY-11` | A span over no cell of its element is `AE4174` `no_cells`, for an element that sets cells elsewhere and for one that sets none, and both keep their cells |
| `owns-drop` | `R-CARRY-4`, `R-CARRY-5` | A span holds a cell for `AE4174` before the `owns` block drops a role, asks for nothing where the dropped role was, and a span beside every part is `AE4174` |
| `failed-carrier` | `R-CARRY-8`, `R-CARRY-9` | A refused bridge that names a deck and a bridge held out of the plan that names another silence both decks, while a refused element that names neither silences nothing |
| `carrier-clears` | `R-CARRY-6` | A carrier whose element only clears cells does not count, and one whose element builds and clears does |
| `span-past-site` | `R-CARRY-4` | An element that sets a cell outside the bounds has no `AE4174`, while one inside them does |
| `shared-whole` | `R-CARRY-12`, `R-CARRY-14` | Two bridges whose piers stand between each other's and that claim one stretch each have `AE4175`, and the plan does not block |
| `shared-shifted` | `R-CARRY-12` | Two bridges that overlap by one cell more than half of the shorter one have it, with the shared cells alone |
| `shared-half` | `R-CARRY-12` | The same two bridges that overlap by exactly half of the shorter one have no finding |
| `shared-three` | `R-CARRY-12` | Three bridges over one stretch have two findings each |
| `shared-decks` | `R-CARRY-12` | One bridge that claims two decks shares only the one that a second bridge claims too |
| `shared-clears` | `R-CARRY-13` | An element that only clears cells claims nothing beside a bridge |
| `shared-wall` | `R-CARRY-12` | A bridge and a wall that goes on from it over standing ground share one column and have no finding |
| `shared-ground` | `R-CARRY-12` | Two carriers that share cells on standing ground alone have no finding |
| `shared-parallel` | `R-CARRY-12`, `R-CARRY-14` | Two bridges that both carry two decks have a finding for each deck |
| `shared-chain` | `R-CARRY-12`, `R-CARRY-13` | Two bridges that hang and are carried themselves claim the deck they carry |
| `shared-climb` | `R-CARRY-12`, `R-CARRY-14` | Two bridges under a deck on two heights list the shared cells from the bottom up |

`R-CARRY-1`'s refusals are in `ApiValuesTest` of `extension-api`. Engine tests show what the layout
cannot state: forms other than solids and clears (`R-CARRY-4`), cells that elements share and that a
guarded solid leaves as they stand (`R-CARRY-5`), carriers that another element replaces, whose
cells a guard leaves or that return columns (`R-CARRY-6`), a failed element that names the deck through
a record and through a list, one failed by each code of `R-CARRY-8`, an element held for a conflict
(`R-CARRY-4`, `R-CARRY-5`) and the entry of `downgrades.json` (`R-CARRY-11`). The plan fixtures `span-carried`,
`span-uncarried` and `downgrade-span` show the rules through `R-CARRY-11` on a site with the component `fixture.spans`,
where the floor the deck stands on is solid stone and still does not count (`R-CARRY-10`,
`R-CARRY-11`), and `span-shared` shows there that `AE4175` leaves the plan unblocked (`R-CARRY-14`).
Engine tests also show claims that the layout cannot state, such as those of copies, of columns, of
guarded solids and of failed elements (`R-CARRY-13`).
