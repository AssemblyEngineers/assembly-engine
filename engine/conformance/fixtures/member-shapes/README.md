# Member shapes fixtures

These conformance fixtures cover member shapes. A case is a design file and the
element kinds it is read against, or the kinds alone, and their expected results: the
syntax findings, the canonical form, the findings of binding, the reads a lowerer makes, the
findings of registration, what lowering makes of the elements, or what the editor offers. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The design file. A case without it is a registration case |
| `canonical.ae` | The canonical form of `design.ae`; present exactly when the file has no syntax finding, and equal to its own canonical form |
| `kinds.txt` | The element kinds the design is read against, or the kinds a registration case registers |
| `findings.txt` | The findings the case expects, one to a line, absent when there are none |
| `reads.txt` | The reads of the first block of the design, one `call \| answer` to a line |
| `lowering.txt` | What lowering makes of each element of the design, one to a line, then the order of the lowerers |
| `editor.txt` | What the editor offers for the design, one `query \| answer` to a line |

A case with a syntax finding holds `design.ae`, `findings.txt` and `case.txt` alone. `reads.txt`,
`lowering.txt` and `editor.txt` belong to a design that binds without a finding, and need
`kinds.txt`. A registration case holds `kinds.txt`, `findings.txt` and `case.txt`.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `kind <name>` | Starts an element kind. The kinds of a design case are registered without a finding |
| `member <name> <type> <presence> [values]` | A member, with the type `BOX`, `INTEGER`, `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `POSITIONS`, `CHOICE`, `RECORDS` or `ELEMENTS`, the presence `required` or `optional`, and for a `CHOICE` its values in declaration order |
| `field <member> <name> <type> <presence> [values]` | A field of an earlier member of type `RECORDS` |
| `feature <name> <type> <presence> [values]` | A feature the kind publishes |
| `read <member> <feature\|facet\|composed> <name>` | A read through an element member: a feature name, or a role name for the other two |
| `lowerer <member> <reads\|checks\|catches\|unsettled\|nulls\|checked\|errors\|foreign>` | How the kind's lowerer goes about the reads through an element member, at most once for a member, and in the order of the lines: `reads` calls them and lets a failure end the lowerer, `checks` calls `has` first and reads only when the block holds the member, `catches` calls them, catches the failure and carries on to return forms, and `unsettled` reads a facet through the member that the case states comes out different once its publisher is resolved, then carries on, and is `reads` for a member the block leaves out. `nulls`, `checked`, `errors` and `foreign` call them, catch the failure of a member the block leaves out and end the lowerer by returning a null, throwing a checked exception, throwing an error, or returning a part of a role its component did not register, and read a member the block holds and return forms. A list is read by counting it, which is the first call, and then at each of its items, so a lowerer that reads a list the block leaves out is refused at the count. A kind with no line for a member makes no read through it |

A line of `findings.txt` is a finding of the syntax or binding stage as the language fixtures write
it, `code cause path line:column` and for `AE2003` the member, or a refusal of the registry,
`code cause kind`. The findings are in language finding order, and the refusals in
order of code, cause and kind.

A call of `reads.txt` is a call of `Element` or of the `RecordValue` it gives, with the names
written bare, `null` for a null, `self` for the record the call is on, and an index as an integer.
Its answer is the value the call gives, `view` for a record, `served` for a read through an element
member that the lowerer is given a value for, or the name of the exception the call throws,
followed by `refused` when the engine refuses the element at that call (`R-SHAPE-40`). The
answers that are values are the member's text, an index, a count, a box as `x,y,z..x,y,z`, and
`bytes` or `positions` for the members that hold them.

A query of `editor.txt` is one of these:

| Query | Answer |
|---|---|
| `completion members` | The members of the first block's kind that the block does not hold, as `name/TYPE` in code point order |
| `completion choice <member>` | The member's values, each once and in code point order, as `value/20/CHOICE` |
| `completion elements` | The names of the elements of the design, as `name/18/kind` in code point order |
| `references <name>` | The `line:column` of each string that names the element in a member of type `ELEMENT` or `ELEMENTS` |
| `hover <member>` | `type=<TYPE> presence=<required\|optional>`, then `values=` for a choice and `fields=` for a records member, in declaration order |

A line of `lowering.txt` is an element's name and `lowered` or `AE3003` and the cause, in order of
name, then `order:` and the names of the elements in the order the engine calls their lowerers,
a refused element among them if its lowerer was called, and `-` when none was. The elements of
phase 1 come before those of phase 2, which are the kinds that declare a read of a composed facet,
whatever members the blocks hold. The model leaves out an element that reads an element of phase
2 from phase 1, and an element that reads one with `unsettled_facet`.

The `memberShapesFixtures` task checks each case with a validator of its own, independent of every
implementation. A conformance run maps a design case to the engine's reader, binder and lowerer
with the kinds registered in a test component, and compares the findings, the canonical form, the
answers of each read and the order of the lowerers with the case. It maps a registration case to
registrations made through the engine's `Registry`.

## Fixture jars the implementation adds

No case here needs a jar. The implementation adds these cases to the components fixtures, built
with `tools/FixtureJars.java`:

| Case | What it shows |
|---|---|
| A component built against `0.5.0` that registers a kind with `new Member(name, type)` | It loads at level `0.5.10`, and its members are required |
| A component built against `0.5.7` that registers an optional member, a choice, a records member and an element list | It loads, and its kind binds the members |
| A component whose lowerer reads `has`, `choice`, `count` and `record` | It passes the allow-list, and a record it receives is a guarded proxy |
| A component whose lowerer reads through an optional element member the design left out, in one kind without catching the failure, in another catching it and returning forms, and in a third throwing a `LoweringRefusal` | All three elements get `AE3003` `dependency`, set no cell, the plan goes on, and an element that reads any of them gets `dependency` |
| A component whose lowerer reads through an optional element member the design left out, catches the failure, and returns a null, or a list that holds a null (`R-LOWER-33`) | The element gets `AE3003` `dependency` and no other finding, sets no cell, and the plan goes on: no `NullPointerException` ends it |
| A component whose lowerer reads through an optional element member the design left out, catches the failure, and throws a checked exception (`R-LOWER-32`) | The element gets `AE3003` `dependency` and no other finding, sets no cell, and the plan goes on: no `UndeclaredThrowableException` ends it |
| A component whose lowerer reads through an optional element member the design left out, catches the failure, and throws an error (`R-LOWER-31`) | The element gets `AE3003` `dependency` and no other finding, sets no cell, and the plan goes on: the error ends nothing |
| A component whose lowerer reads through an optional element member the design left out, catches the failure, and returns invalid forms, such as a part of a role its component did not register (`R-LOWER-34`) | The element gets `AE3003` `dependency` alone, not `foreign_role`, sets no cell, and the plan goes on |
| A component whose lowerer reads an optional member of type `INTEGER` that the design left out and lets the failure propagate | The plan ends by throwing the `IllegalStateException` (`R-LOWER-31`), and no element is refused |
| A component whose lowerer tests `has` and skips the read of an optional element member the design left out | Its element is lowered and planned |
| A component that registers a feature of type `CHOICE` | The load gives `AE8014` `choice_feature` |
| A component that registers a records member with a `DATA_FILE` field | The load gives `AE8014` `field_type` |

The change that brought optional members and choices built the first row as the components case
`shapes-legacy-member`, and the optional member and the choice of the second row and the `has` and
`choice` reads of the third as `shapes-optional-choice`. The change that brought lists of records
built the records member of the second row and the `count` and `record` reads of the third as
`shapes-records`, whose lowerer finds that a record it receives equals itself and no other view of
the same record, which only a guarded proxy does. The change that brought lists of elements built
the element list of the second row and the rows that need the refusal of an element as
`shapes-elements`, whose kinds go about a read through an absent optional element in each way the
rows name, and whose junctions read a list by index and check their own reads. The two rows for an optional member
the lowerer reads, `INTEGER` and `has`, are run with lowerers registered in
`OptionalMembersLoweringTest`, since a jar adds nothing to them. The rows for a feature of type
`CHOICE` and for a records member with a `DATA_FILE` field are run in `ComponentRegistryTest`, which
packs a component with that declaration at test time and loads it: the components fixture check
does not know `AE8014` until the run is on, so a jar of either cannot be a components case.
`MemberShapesRegistrationConformanceTest` checks the registry's refusals and does not load.

## Conformance tests

`MemberShapesConformanceTest` in `engine/src/conformance` runs every design case for the syntax
and canonical form of its design under `language.ebnf`, and each case for the stages its files give
it: binding, reads, the editor and lowering; `MemberShapesRegistrationConformanceTest` runs the
registration cases. The reads of a case go through the proxy a component's lowerer is given, so a
record is read as a component reads it, and the lowerers of a lowering case are registered behind
the proxy a loaded component's are. A case with a lowerer that reads a facet that comes out
unsettled is lowered with one more element, which sets the ground the publisher stands on, and the
answers leave that element out.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `records-in-a-list` | `R-SHAPE-4`, `R-SHAPE-5`, `R-SHAPE-8` | A list of two records on one line is accepted, and its canonical form puts each record on lines of its own |
| `one-record` | `R-SHAPE-4`, `R-SHAPE-8` | The example is in canonical form |
| `empty-record-in-a-list` | `R-SHAPE-5`, `R-SHAPE-8` | `[{}]` is a list of one empty record |
| `mixed-scalar-then-record` | `R-SHAPE-4`, `R-SHAPE-5` | `[1, {}]` is refused at the record |
| `mixed-record-then-scalar` | `R-SHAPE-4`, `R-SHAPE-5` | `[{}, 1]` is refused at the scalar |
| `record-in-an-inner-list` | `R-SHAPE-4`, `R-SHAPE-5` | `[[{}]]` is refused at the record |
| `comments-in-a-list` | `R-SHAPE-4`, `R-SHAPE-6`, `R-SHAPE-8` | Comments before, between and after the items of a list are accepted and kept in order |
| `comment-in-an-empty-list` | `R-SHAPE-6`, `R-SHAPE-8` | An empty list with a comment takes three lines |
| `comment-in-an-inner-list` | `R-SHAPE-4`, `R-SHAPE-7` | A comment inside a list inside a list is refused at the hash sign |
| `comments-between-records` | `R-SHAPE-6`, `R-SHAPE-8` | Comments between records follow the comma of the record before |
| `comments-before-a-comma` | `R-SHAPE-4`, `R-SHAPE-6`, `R-SHAPE-8` | A comment before the comma of an item is accepted in a list of scalars and in a list of records, and canonical form moves the comma ahead of it |
| `scalar-lists-stay-on-a-line` | `R-SHAPE-9` | A file the language grammar accepts keeps its canonical form |
| `optional-left-out` | `R-SHAPE-10` | A design that leaves out optional members binds without a finding |
| `optional-given` | `R-SHAPE-10` | A design that gives optional members binds without a finding |
| `required-missing` | `R-SHAPE-10` | Each missing required member is a finding at the block's type |
| `choice-unsupported` | `R-SHAPE-11` | A string that is no value of a choice is `AE2500` |
| `choice-not-a-string` | `R-SHAPE-11` | A choice given an integer is `wrong_type` alone |
| `records-not-a-list` | `R-SHAPE-12` | A record or a list of scalars is not a records value |
| `records-empty` | `R-SHAPE-12` | An empty list is a records value |
| `record-fields` | `R-SHAPE-13` | A missing, an undeclared and a repeated field of a record in a list |
| `record-field-values` | `R-SHAPE-11`, `R-SHAPE-14` | A field is checked against its type |
| `record-field-box` | `R-SHAPE-14` | A box field is checked as a box, and a resource id as one |
| `elements-repeated` | `R-SHAPE-15` | An element list may name an element twice |
| `elements-malformed` | `R-SHAPE-15` | A string in an element list is `quoted_word`, and the other items are not affected |
| `elements-wrong-type` | `R-SHAPE-15` | A list with an integer and a single name are `wrong_type` |
| `elements-empty` | `R-SHAPE-15` | An empty element list is valid |
| `reads-optional-members` | `R-SHAPE-16`, `R-SHAPE-17`, `R-SHAPE-18` | `has` and the typed reads of a member the design left out |
| `reads-absent-members` | `R-SHAPE-18`, `R-SHAPE-40` | Every read of an absent element member throws and refuses the element before any index is checked, including `feature`, `facet` and `composedFacet` through either kind of member, `count` of an absent list is no 0, a null role refuses nothing, and the reads of an absent member of another type throw and refuse nothing |
| `reads-choice-order` | `R-SHAPE-19` | `choice` counts in the order the kind declares its values, which is not the code point order when the kind declares them out of it |
| `reads-records` | `R-SHAPE-19`, `R-SHAPE-20`, `R-SHAPE-21`, `R-SHAPE-22`, `R-SHAPE-23`, `R-SHAPE-44` | `choice`, `count`, `record` and the guard of a record, and a null name |
| `reads-element-lists` | `R-SHAPE-20`, `R-SHAPE-24`, `R-SHAPE-25`, `R-SHAPE-40`, `R-SHAPE-44` | `element` and the reads of an element list take an index, a null name throws, and a declared read through an absent optional member throws |
| `lower-list-order` | `R-SHAPE-26` | A junction is lowered after each name of its list |
| `lower-bad-name` | `R-SHAPE-27`, `R-SHAPE-28` | One bad name stops the lowerer, and the dependency cascades |
| `lower-absent-read` | `R-SHAPE-28`, `R-SHAPE-40` | A lowerer that reads through an optional element the design left out is refused with `dependency` at the read, and its neighbor cascades |
| `lower-absent-caught` | `R-SHAPE-40`, `R-SHAPE-41` | A lowerer that catches the failure of that read is refused all the same |
| `lower-absent-ends` | `R-SHAPE-40`, `R-SHAPE-41` | A lowerer that catches the failure and then returns a null, throws a checked exception, throws an error or returns a foreign part is refused with `dependency` alone, and the plan goes on |
| `lower-absent-checked` | `R-SHAPE-29` | A lowerer that tests `has` and skips the read is lowered and planned as any other |
| `lower-absent-phase` | `R-SHAPE-43` | A kind that declares a composed read through an optional member is in phase 2 although the block leaves the member out |
| `lower-unsettled-then-absent` | `R-SHAPE-42` | A facet read that comes out unsettled and then a read through an absent member: the first refusal stands |
| `lower-absent-then-unsettled` | `R-SHAPE-42` | A read through an absent member that is caught and then a facet read that comes out unsettled: the first refusal stands |
| `lower-empty-list` | `R-SHAPE-30`, `R-SHAPE-40` | An empty list has no publisher and counts 0, and a list left out is refused at the count |
| `lower-cycle` | `R-SHAPE-28` | A list that names its element, or closes a loop, is a cycle |
| `lower-feature-read` | `R-SHAPE-27` | A name whose kind lacks the feature stops the lowerer |
| `register-feature-types` | `R-SHAPE-32` | Features of the new types and optional features are refused |
| `register-choices` | `R-SHAPE-33` | A choice with no value, a repeated value or a value that is no name |
| `register-records` | `R-SHAPE-34` | A records member with no field, a field that holds a data file or two fields of one name is refused, and optional, number and element name fields are accepted |
| `register-element-reads` | `R-SHAPE-31` | A read through an element list is accepted and one through another member is refused |
| `register-order` | `R-SHAPE-35` | A kind gets the finding of the first rule it breaks |
| `editor-members` | `R-SHAPE-36` | Unused members are offered with the name of their type, and a member the block holds is not |
| `editor-choice` | `R-SHAPE-37` | The values of a choice are offered in code point order |
| `editor-elements` | `R-SHAPE-38` | The strings of an element list are completed and referenced |
| `editor-hover` | `R-SHAPE-39` | A hover gives a member's type, presence, values and fields |
