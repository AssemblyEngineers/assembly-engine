# Member presentation fixtures

From `engine/`, run `./gradlew :lsp:conformance --tests '*MemberPresentationConformanceTest'`.
The language server test compares the wire replies and editor observations. Its task also
runs `:engine:memberPresentationConformance` for registration and lowering. Run that
Engine task on its own when changing only a declaration or read case.

`base/components.json` is a data-only model of the shapes, groups and authored facts of
locked components. Its `members`, `fields`, `words` and `groups` lists are in declaration
order. A presentation entry omits `declaration` to attach to the declaration with its name;
if present, it supplies the complete declaration the author tried to attach. Numbers in
presentation use reduced exact strings, integers use JSON integers and choices use their
design words. A case's `input.json` supplies requests or attempted registrations, while
`expected.json` or `findings.txt` records the expected outcomes.
Part kinds set `part` to `true` and list only author-declared members. In the expected
reply, the kernel's required `on` and `slot` and their presentation follow those
members. Only requested elements enter the members lookup.

The members replies use UTF-32 positions and a fixture snapshot id: SHA-256 of canonical
JSON containing the design model hash, the selected `uses` and the fingerprints of those
component declarations. It is not a runtime checkpoint id or the digest of a component jar.
The checkpoint case selects the library's uses, not the site's, and checks restored selection
with the same captured id. Its golden compares the identity, component and a distinguishing
label. The runtime test compares the complete replies and checks the change of the
`stale` flag after restoration.
Members cases state `binds` and `finding`. A bound design without a finding gives fresh
members. A bound design with a finding gives stale members. A first design that does not
bind gives `Content modified` for every request, including an unaffected element.
For a refusal, `case.txt` states the exact code, cause, owner and requirement.
Use these literals and the canonical model hash in `input.json` to review the expected
reply from the design and the component declarations.

For the ordinary-read comparison, the fixture supplies binding and the lowerer's forms and
cleared cells by written inputs. The lowering test compares the observations selected by the
annotated and bare registries with those inputs.
Every supplied observation, even one neither registry selects, must match
[`member-presentation-observations.schema.json`](../../../../contracts/schemas/member-presentation-observations.schema.json).
Each row supplies at least one `Clear` form with an ordered box and one cleared cell
position. Positions are triples of signed 64-bit integers.
Each named fallback read checks the actual receiver, accessor type and whether the result
came from a written value, a registered default, or a refused read.
Both ordinary omission reads must target an optional declaration with a default in the
annotated registry and the same declaration in the bare registry. The order case derives
the reported code, cause and subject for each competing violation. No two may give
the same finding, since reversing those checks would otherwise be unobservable.
The editor case records the visible hover signature and authored Markdown prose, and only the
design names and words from completion, not the response envelopes or insertion edits.

The completion case uses its own component and design. Each input marks the cursor with
`|` and lists the expected labels in order. The expected facts are keyed by label.

Use UTF-8 without a byte order mark for the recorded inputs and outcomes. Each JSON file
contains one value with unique keys. Its numbers are signed 64-bit integers written
without a fraction, exponent or negative zero. Compare member results with the wire schema.

The condition registration cases use the terrain kind from `base/components.json`.
The inspector case checks the conditions from schema-validated members replies, then models
their interpretation using only those replies. Its comparisons include a controller with no
presentation, a condition on the controller itself, authored word order, and distinct rows
using a written or defaulted choice. The neutrality case compares the ordinary binder and
lowerer with and without the terrain kind's presentation, using the same written design.

The footprint cases model registration and compare wire facts, editor mode and edits for
marked and unmarked boxes, at member scope and within a record row. The packaged serve
test uses `footprint/positions.json` to check marked and ordinary position triples and
round-trip a horizontal edit through the printer.

## Cases

| Case | Requirements |
|---|---|
| `attachments` | `R-PRESENT-2` |
| `checkpoint` | `R-SERVE-156` |
| `completion` | `contracts/completions.md` |
| `condition-inspector` | `R-SERVE-158`, `R-SERVE-159`, `R-SERVE-160`, `R-SERVE-161` |
| `condition-neutrality` | `R-PRESENT-11`, `R-PRESENT-12` |
| `condition-registration` | `R-PRESENT-8`, `R-PRESENT-9`, `R-PRESENT-10` |
| `defaults` | `R-PRESENT-3` |
| `editor` | `R-PRESENT-6`, `R-LSP-95`, `R-LSP-173`, `R-SHAPE-37` |
| `footprint` | `R-PRESENT-12`, `R-SERVE-162`, `R-SERVE-163`, `R-SERVE-164` |
| `footprint-registration` | `R-PRESENT-12` |
| `kernel` | `R-SERVE-157`, `R-LSP-24`, `R-SERVE-33` |
| `lowering` | `R-PRESENT-4`, `R-PRESENT-5` |
| `order` | `R-PRESENT-7` |
| `text` | `R-PRESENT-1` |
| `unbound` | `R-SERVE-35` |
| `wire` | `R-SERVE-153`, `R-SERVE-154`, `R-SERVE-155` |
