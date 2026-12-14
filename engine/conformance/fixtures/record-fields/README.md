# Record field fixtures

`base/kinds.txt` uses the member shapes fixture declaration format and declares every kind the
cases use. Every other directory is a case with `design.ae`, `case.txt` and either `findings.txt`
or the expected results below. `canonical.ae` holds the whole formatted design. `reads.txt` gives
an element, a member shapes fixture call and its result, separated by ` | `. `digests.txt` gives
each element's own digest. `members.json` gives, for each element, the descriptors of the fields of
its records member and the JSON value a form receives; the check lays each element's entry out as a
members result and validates it against `contracts/schemas/serve-members.schema.json`.
`print.txt` gives a block, a JSON value and `same` when printing the value leaves the block as the
design wrote it or `invalid` when the printer must refuse the value.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `all-optional` | `R-RFLD-2`, `R-RFLD-5`, `R-RFLD-6`, `R-RFLD-7`, `R-RFLD-9`, `R-RFLD-10` | A record whose fields are all optional may be empty: it binds, holds nothing, hashes and prints as `{}` and reaches a form as an empty object |
| `invalid` | `R-RFLD-2`, `R-RFLD-3`, `R-RFLD-4` | A missing required field, duplicate and unknown fields, and the wrong values for a number and an element name |
| `invalid-number` | `R-RFLD-3` | A fraction with a zero denominator has its syntax finding before binding |
| `valid` | `R-RFLD-1`, `R-RFLD-2`, `R-RFLD-3`, `R-RFLD-4`, `R-RFLD-5`, `R-RFLD-6`, `R-RFLD-7`, `R-RFLD-8`, `R-RFLD-9`, `R-RFLD-10` | Omission, typed reads, canonical tokens, digests, projected values and accepted and rejected print inputs, an inverted box among them |
