# Carried spans fixtures

These conformance fixtures cover spans and carriers: how an element says that a stretch of it has
nothing of its own to stand on, how another element says that it carries that stretch, and the
finding of a stretch that nothing carries. A case states the extension elements of a site, the forms
each element's lowerer returned, the roles an element's `owns` block lists and the site's bounds. The
expected results are the cells each element sets, the findings and the cells of each finding. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Rules

`R-CARRY-1`. A lowerer returns `Form.Span(box, label)` for a box in which its element's cells stand
on nothing of their own. The label says which stretch it is, in the component's words. It has at
least 1 and at most 200 code points and no line break, and a `Form.Span` with any other label is
refused where it is made, with an `IllegalArgumentException`.

`R-CARRY-2`. A lowerer returns `Form.Carrier(element, box)` to say that its element carries the named
element inside the box. The name can be that of any element. One that no element of the site has
carries nothing.

`R-CARRY-3`. Neither form sets a cell, takes one from another form or gives another element anything
to read. An element can return any number of both, and an element can have spans and be a carrier.
The order of the forms changes no cell and no finding.

`R-CARRY-4`. The box of a span holds at least one cell that the element's forms set, or that a guarded
form of the element fills where its guard allows it, before an `owns` block drops any. An element with
a span that does not is `AE3003` `span_outside` and sets no cell. The cause comes after every other
cause of `AE3003`, those found while elements are settled included. A guarded cell counts whatever
stands in it, so the world decides nothing here. Three kinds of span are not judged: one of an element
whose cells are not all known, one of an element that sets a cell outside the site, which `AE5001`
reports, and one among the forms a solver lowers, which need not be all of the element's.

`R-CARRY-5`. The cells of a span are the cells inside its box that the element sets, once its `owns`
block has dropped the roles it does not list, and that it owns in the plan, alone or with another
element. A cell whose block is another element's, such as a lane laid over a deck, still stands on
what the deck stands on. A cell with no owner is not one of them. A span with no cells left asks for
nothing.

`R-CARRY-6`. A cell of a span is carried when it lies in the box of a carrier that names the element
and counts. A carrier counts when the element that returned it is another element, is in the plan and
has a block of its own there: a cell that holds a block other than air from one of its forms, or one
that a guarded form of it leaves as it stands. An element that only clears cells, one whose `owns`
block drops every part it builds and one whose every block another element replaces carry nothing. The
cells of a span can be carried by several elements, each some of them, and a cell can be carried by
more than one. The plan does not follow what a carrier stands on in turn, so two elements that carry
each other both count.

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

`R-CARRY-11`. An element keeps its cells when it has the finding. The plan is written and blocks,
unless a `downgrade` block of the element names `AE4173`, which makes every finding of the code at
that element a warning. `downgrades.json` has one entry for the element and the code, however many
labels were found, and each label is still in a warning of the command's output. The block waives the
whole element, so it also covers a stretch whose carrier is deleted later. `ae check` evaluates no
span.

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
| `findings.txt` | The findings of `AE4173`, one to a line as `code cause file line:column`, in the order the plan prints them; absent when there are none |
| `uncarried.txt` | The findings of `AE4173` again, in the order of `findings.txt`, each as `element\|label\|cells`, with every cell that is not carried as positions separated by semicolons in ascending order of y, then z, then x; absent when there are none |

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
findings of `AE3003`, `AE5001` and `AE4173` separated by semicolons, in the order the plan prints
them. A case states no finding of another code, and `blocking` counts these alone. No two elements
of a case set one cell.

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
| `span-outside` | `R-CARRY-4`, `R-CARRY-9` | A span over no cell of its element is `AE3003` `span_outside`, for an element that sets cells elsewhere and for one that sets none |
| `owns-drop` | `R-CARRY-4`, `R-CARRY-5` | A span is judged for `span_outside` before the `owns` block drops a role, and asks for nothing where the dropped role was |
| `failed-carrier` | `R-CARRY-8`, `R-CARRY-9` | A refused bridge that names a deck and a bridge held out of the plan that names another silence both decks, while a refused element that names neither silences nothing |
| `carrier-clears` | `R-CARRY-6` | A carrier whose element only clears cells does not count, and one whose element builds and clears does |
| `span-past-site` | `R-CARRY-4` | An element that sets a cell outside the bounds is not judged for `span_outside`, while one inside them is |

`R-CARRY-1`'s refusals are in `ApiValuesTest` of `extension-api`. Engine tests show what the layout
cannot state: cells that elements share (`R-CARRY-5`), carriers that another element replaces or
that a guard leaves standing (`R-CARRY-6`), guarded forms and the causes that come before
`span_outside` (`R-CARRY-4`), a failed element that names the deck through a record and through a
list, one failed by each code of `R-CARRY-8`, an element held for a conflict (`R-CARRY-9`) and the
entry of `downgrades.json` (`R-CARRY-11`). The plan fixtures `span-carried`,
`span-uncarried` and `downgrade-span` show the rules on a site with the component `fixture.spans`,
where the floor the deck stands on is solid stone and still does not count (`R-CARRY-10`,
`R-CARRY-11`).
