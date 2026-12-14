# Integer lists fixtures

These conformance fixtures cover integer lists. A case is a design file and the
kinds it is read against, or the kinds alone, and their expected results: the syntax
findings, the canonical form, the findings of binding, the reads a lowerer makes, the JSON and the
printed values of `ae serve`, the stop rows, the findings of registration or what the editor
offers. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `kinds.txt` | The element kinds, part kinds and groups of settings the design is read against, or that a registration case registers |
| `design.ae` | The design file. A case without it is a registration case |
| `findings.txt` | The findings the case expects, one to a line, absent when there are none |
| `canonical.ae` | The canonical form of a design that binds without a finding |
| `reads.txt` | Reads a lowerer makes, one `element \| call \| answer` to a line |
| `values.json` | The JSON of each block's integers members, by the block's name and the member's: the value `ae serve` gives for an element's member and a solver's context for a setting |
| `presentation.json` | The presentation `ae serve` gives each integers member that has one, by `kind.member` |
| `print.txt` | Prints of a member's JSON value, one `element \| member \| JSON \| outcome` to a line. The outcome is the printed text, `invalid` for a value the printer refuses as an invalid value, `unreadable` for JSON that makes the request's frame no value of canonical JSON, so it gets a Parse error before print, `required` for null for a required member of the block, or `omitted` for null for an optional one, which print leaves out with null text. The frame is the request object with the JSON as `value` in its `params`, so the JSON sits two levels below the frame's top for the depth limit, and a key repeated in one of its objects makes the frame unreadable too |
| `stops.txt` | Stop subject rows, one `element \| member \| row \| valid` or `refused` to a line |
| `editor.txt` | What the editor offers, one `query \| answer` to a line |

A design the grammar refuses, or with an integer out of range, holds `case.txt`, `kinds.txt`,
`design.ae` and `findings.txt` alone, and so does a design with a binding finding. The kinds of a
design case register without a finding. A registration case holds `case.txt`, `kinds.txt` and,
when the registry refuses a declaration, `findings.txt`.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `kind <name>`, `part <name>`, `group <name>` | Starts an element kind, a part kind or a group of settings |
| `member <name> <type> <presence> [<fact> <value>]...` | A member, with the type's `Member.Type` name, the presence `required` or `optional`, and presentation facts: `minimum`, `maximum`, `unit`, `singular`, `default`, `coordinate` or `inherits` |
| `feature <name> <type> <presence>` | A feature the kind publishes |
| `field <member> <name> <type> <presence>` | A field of the records member named first |

A bound written as an integer is an `IntegerValue`, and one written as a fraction, such as `1/2`, is
a `NumberValue`. The model binds the members of type `INTEGERS` and `INTEGER` and nothing else of
binding: a block of a design case holds each required member its kind declares, once, and no
member the kind does not declare. A `settings` block binds against the group its name names.

A finding of the syntax stage or of binding is `code cause design.ae line:column`, in the order of
the file. A finding of registration is `code cause name`, where the name is the kind's or the
group's, followed by `.` and the member's for a finding of presentation, in code point order.

A read is a call on the element's members: `integers`, `has`, `integer`, `box`, `resourceId`,
`positions`, `number`, `dataFile`, `choice`, `count`, `element` and `record` with the name, or
`element` and `record` with the name and an index. `mutate(name)` tries to change the list
`integers` gives. `setting(name).integers()` and `setting(name).integer()` read the setting of the
element's component. The answer is the value as `List.toString` writes it, or the exception thrown.

An editor query is `detail kind.member` (the completion item's detail), `hover kind.member` (the
type and the presence the hover gives), or `offer element` (the members the block body offers, in
the order the kind declares them, or `none`).

## Cases

| Case | Requirements |
|---|---|
| `bind-values` | `R-INTS-2`, `R-INTS-7` |
| `bind-wrong-type` | `R-INTS-3` |
| `bounds-suggested` | `R-INTS-6` |
| `editor` | `R-INTS-19`, `R-INTS-20` |
| `entry-decimal` | `R-INTS-4` |
| `entry-fraction` | `R-INTS-4` |
| `entry-past-long` | `R-INTS-5` |
| `entry-whole-decimal` | `R-INTS-4` |
| `reads-optional-absent` | `R-INTS-11`, `R-INTS-12` |
| `reads-refusals` | `R-INTS-8`, `R-INTS-9`, `R-INTS-10` |
| `register-accepted` | `R-INTS-13`, `R-INTS-17` |
| `register-feature` | `R-INTS-14`, `R-INTS-15` |
| `register-field` | `R-INTS-16` |
| `register-presentation` | `R-INTS-17`, `R-INTS-18` |
| `serve-values` | `R-INTS-21`, `R-INTS-22`, `R-INTS-23` |
| `settings-block` | `R-INTS-12`, `R-INTS-21`, `R-INTS-22`, `R-INTS-24` |
| `settings-wrong-type` | `R-INTS-3` |
| `stops` | `R-INTS-25` |
