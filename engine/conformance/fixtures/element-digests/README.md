# Element digests fixtures

These conformance fixtures cover element digests. A case is a design file, the
element kinds it is read against and the data files its members name, with their expected results:
the digest each read gives, the exceptions the reads throw, and what lowering makes of the
elements. A case of the kinds alone holds the refusals of the registry. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The design file. A case without it is a registration case |
| `kinds.txt` | The element kinds the design is read against, or the kinds a registration case registers |
| `data/` | The files the data file members of the design name, at the paths they name under `data/` |
| `digests.txt` | The reads of the design, one `call \| answer` to a line |
| `lowering.txt` | What lowering makes of each element of the design, one to a line, then the order of the lowerers |
| `findings.txt` | The refusals of the registry a registration case expects, one to a line |

A design case holds `design.ae`, `kinds.txt` and `case.txt`, and `digests.txt`, `lowering.txt` or
both, with a `data/` when a member names a file. A registration case holds `kinds.txt`,
`findings.txt` and `case.txt`, and holds no `findings.txt` when the registry refuses nothing.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `kind <name>` | Starts an element kind. The kinds of a design case are registered without a finding |
| `kind <name> part` | Starts a part kind, whose blocks also hold the members `on` and `slot` |
| `kernel <name>` | Starts a kernel block type, such as `cells`, which is no extension element. It declares nothing, and the model checks none of its blocks |
| `member <name> <type> <presence>` | A member, with the type `BOX`, `INTEGER`, `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `POSITIONS`, `CHOICE`, `RECORDS`, `ELEMENTS` or `NUMBER`, and the presence `required` or `optional` |
| `read <member> digest` | A digest read through a member, which is `Read.OfDigest` |
| `read <member> <feature\|facet> <name>` | A read of a feature or of a facet through a member. Only a registration case holds one, to show that it is no digest read |
| `lowerer <member> <reads\|checks>` | How the kind's lowerer goes about the digest read through a member, at most once for a member: `reads` makes it whether or not the block holds the member, and `checks` calls `has` first and reads only when the block holds it. A kind with no line for a member makes no read through it |

To review the input to a digest, check each value against the declared member type.
A design case's block gives each required member once, and a data file member refers
to a file in `data/`.

A call of `digests.txt` is made by the lowerer of the element named first, which must be an element
whose lowerer the engine calls. Written with `rule ` or `contributor ` before it, it is made by a
rule or a report contributor of the plan instead, for an element that lowered. The names are written
bare, `null` for a null, and an index as an integer. The calls are:

| Call | Answer |
|---|---|
| `digest(<element>)` | The digest of the element's own members, as 64 lowercase hexadecimal digits |
| `digestOf(<element>, <member>)` | The digest of the element a name in the member names, or the exception the call throws |
| `digestOf(<element>, <member>, <index>)` | The same for the name at the index of a member of type `ELEMENTS` |
| `dataFileDigest(<element>, <member>)` | The digest of the bytes of the file the member names, or the exception the call throws |

The exception is named by its class, followed by `refused` when the engine refuses the element at
that call. A lowerer's read can refuse the element. A rule or contributor read reports
its own failure. Use the design and the bytes in `data/` to verify the digest the
case records.

A line of `lowering.txt` is an element's name and `lowered` or `AE3003` and the cause, in order of
name, for the extension elements of the design, then `order:` and the names of the elements in the
order the engine calls their lowerers, a refused element among them if its lowerer was called, and
`-` when none was.

A line of `findings.txt` is a refusal of the registry, `code cause kind`, in order of code, cause and
kind.

From `engine/`, run `./gradlew :engine:conformance --tests '*ElementDigests*ConformanceTest'`.
The design test uses the engine's reader, binder and lowerer with
the kinds registered in a test component, and compares the digests, the exceptions and the order of
the lowerers with the case. It maps a registration case to registrations made through the engine's
`Registry`.

## The digest of a data file

A solver records what it read, and its lowerer refuses the solved file once that has changed. For a
data file that takes a digest of its bytes, which a lowerer has no way to work out inside the
allow-list.

`R-DIGEST-20`. `dataFileDigest(member)` gives the SHA-256 digest of exactly the bytes that
`dataFile(member)` gives: the whole file for a member of kind `RAW`, and the solve payload for one of
kind `SOLVED`. Each call gives a new read-only buffer at position 0 that holds 32 bytes.

`R-DIGEST-21`. The digest covers nothing else. The path of the file, the element's other members and
its name and kind change nothing, and `digest()` and `digestOf` cover what they covered without this
read. It needs no declared read, because the file is the element's own.

`R-DIGEST-22`. The read throws what `dataFile(member)` throws, for the same calls: a null name, a
member of another type or one the kind does not declare, and a member the design left out. The
exception is a member left out that has a default, whose digest is of the default file
(`R-DEFAULT-5`). A solver or tool that holds a solved file which is not valid gets the
`IllegalStateException` that `dataFile` throws for it, and never a digest of the broken file.

`R-DIGEST-23`. A lowerer, a rule, a report contributor and a solver that are given one element over
one capture of the site read the same digest. The bytes are those the plan or the job captured, so a
file that changes during a run changes no digest of that run, and an editor compile after the change
reads the new one.

## Component loading cases

The [components fixtures](../components/README.md) contain these jars.
`./gradlew :engine:conformance --tests '*ComponentsConformanceTest'` checks component loading.
`./gradlew :engine:test --tests '*DigestComponentTest'` exercises the loaded components'
digest reads. Both use the jars materialized by `fixtureJars`.

| Case | What it shows |
|---|---|
| `digest-legacy-feature-read`: a component built against `0.5.0` that registers a kind with a read of a feature | It loads at the level the API declares when the implementation lands |
| `digest-reads`: a component built at that level that registers a kind with `Read.OfDigest` | It loads, and its lowerer is given the digests of the cases above in the shape the API fixes |
| `digest-solved-file`: a component whose lowerer compares `digest()` with the first 32 bytes of a data file it names | It passes the allow-list, and refuses with a `LoweringRefusal` exactly when the members change |
| `digest-integer-member`: a component that registers a digest read through a member of type `INTEGER` | The load gives `AE8008` `not_element_member` |

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `own-digest-value` | `R-DIGEST-3` | The digest of an element's own members is a SHA-256 value of their texts |
| `own-layout-ignored` | `R-DIGEST-4` | Spaces and line breaks of the design file change no digest |
| `own-comments-ignored` | `R-DIGEST-4` | Comments before, between and after the members change no digest |
| `own-comment-in-list` | `R-DIGEST-4` | A comment inside a list of positions changes nothing, and the list stays on one line |
| `own-box-layouts` | `R-DIGEST-4` | A box has the lines canonical form gives a record, and one layout or another gives one digest |
| `own-long-list` | `R-DIGEST-4` | A list of positions past 120 code points has its one-line text, so no rule that wraps long lines changes a digest |
| `own-long-list-in-record` | `R-DIGEST-4` | A list of positions in a record of a list of records keeps its one-line text past 120 code points |
| `own-numbers` | `R-DIGEST-4` | A number has its canonical form for a text, which reduces and drops zeros and keeps the form |
| `own-record-text` | `R-DIGEST-4` | A list of records has the text canonical form gives it, a comment and a layout inside it change nothing, and the order of the fields of a record does |
| `own-order-ignored` | `R-DIGEST-5` | The order of the members in the file changes no digest |
| `own-name-and-kind-ignored` | `R-DIGEST-5` | Two names and two kinds with the same members give one digest |
| `own-values-covered` | `R-DIGEST-6` | A changed value, an added optional member and another element named in a member each change the digest |
| `own-part-members` | `R-DIGEST-6` | A part element's `on` and `slot` are covered |
| `own-data-excluded` | `R-DIGEST-7` | A data file member's path and bytes, and its absence, change no own digest |
| `named-digest-value` | `R-DIGEST-19` | The digest of a named element differs from its own digest, with an empty list of data files |
| `named-data-files` | `R-DIGEST-19`, `R-DIGEST-9`, `R-DIGEST-10` | The bytes of a data file are covered and its path is not, and a list is read at an index |
| `named-list-repeated` | `R-DIGEST-10` | A name a list holds twice gives one digest at both indexes |
| `named-reads-refused` | `R-DIGEST-11` | Each way a digest read is called wrongly throws the expected exception |
| `read-absent-member` | `R-DIGEST-12` | A read through an optional member the block leaves out throws before the index is checked, and the element and its readers are refused |
| `absent-checked` | `R-DIGEST-15` | A lowerer that tests `has` reads nothing through an absent member, and its element is lowered |
| `lower-order` | `R-DIGEST-13` | A reader is lowered after its publisher whatever the code point order of the names |
| `lower-unknown-element` | `R-DIGEST-13`, `R-DIGEST-14` | A name that is no element is `unknown_read`, and the readers of the element get `dependency` |
| `lower-kernel-element` | `R-DIGEST-13` | A `cells` element is no extension element, so reading its digest is `unknown_read` |
| `lower-unknown-in-list` | `R-DIGEST-13` | One bad name of a list stops the lowerer |
| `lower-cycle` | `R-DIGEST-14` | Two elements that read each other get `cycle`, and a reader of one gets `dependency` |
| `lower-self-cycle` | `R-DIGEST-14` | An element that reads its own name through a member gets `cycle` |
| `lower-loop-unknown` | `R-DIGEST-13` | A loop through an element with `unknown_read` is no loop: the other element gets `dependency` |
| `rule-and-contributor-reads` | `R-DIGEST-18` | A rule and a report contributor read the digests a lowerer would, and an absent member refuses nothing |
| `file-digest-value` | `R-DIGEST-20`, `R-DIGEST-21`, `R-DIGEST-7` | The digest of a data file is the SHA-256 digest of its bytes, whatever its path and the element's other members are, and an empty file has one |
| `file-digest-refused` | `R-DIGEST-22`, `R-DIGEST-23` | Each way the read is called wrongly throws the expected exception, and a rule and a report contributor read what a lowerer reads |
| `register-digest-reads` | `R-DIGEST-16` | A digest read is accepted through required and optional element members and lists |
| `register-not-element-member` | `R-DIGEST-16` | A digest read through another type or an undeclared member is refused |
| `register-duplicate-read` | `R-DIGEST-17` | Two equal digest reads are refused as `duplicate_read` |
| `register-reads-differ` | `R-DIGEST-17` | A digest read, a read of a feature and a read of a facet through one member are three reads |
| `register-order` | `R-DIGEST-17` | A kind that breaks two rules gets the finding of the first |
