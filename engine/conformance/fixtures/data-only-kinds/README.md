# Data-only kinds fixtures

These conformance fixtures cover data-only kinds. `cases.txt` holds one case to a
line, `name|requirements|declaration|output|finding`, in ascending order of name.

| Field | Holds |
|---|---|
| `name` | The case's name: lower case words joined by hyphens |
| `requirements` | The requirement ids the case verifies, separated by commas |
| `declaration` | `data_only` for an element of a kind its component registers with `ElementKind.dataOnly`, otherwise `undeclared` |
| `output` | What the element's kind makes of it: `none` when it sets no cell, `in_place` when it sets cells and every one is in place, `written` when it sets a cell that is not in place |
| `finding` | `-` when the plan gives the element no finding, otherwise `AE5007` and its cause, separated by a space |

An element of a data-only kind sets no cell, so its output is always `none`. Each case is one
element on its own, since the finding is the element's, whichever elements are beside it.

## Names inside an element

A data-only kind often holds records that name each other: a guide has a name, and a brace runs from
one guide to another. Its component declares those members as local names, with
`Member.definesName` where a name is given and `Member.refersToName` where it is used, and the Engine
then reports a use with no definition when it binds the design. A name that the element cannot
define, such as a role of a kit, is declared with `Member.openName` and is checked by the solver that
reads the kit. The [local names fixtures](../local-names/README.md) give the rules, which hold for
every element kind.

An `ELEMENT` member is only for the name of an element of the site.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `built-in-place` | `R-DATAKIND-6` | A built element whose cells are all in place keeps `nothing_written`, as a renamed built element does |
| `built-written` | `R-DATAKIND-6` | A built element with a cell to write gets no finding |
| `data-only` | `R-DATAKIND-5` | An element of a kind declared data-only gets no finding for setting no cell |
| `undeclared-empty` | `R-DATAKIND-6` | An element whose lowerer gives no forms, in a kind not declared data-only, keeps `sets_no_cells` |
