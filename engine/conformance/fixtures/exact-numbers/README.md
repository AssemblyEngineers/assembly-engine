# Exact numbers fixtures

These conformance fixtures cover exact numbers. A case is a design file and the
element kinds it is read against, or the kinds alone, and their expected results: the
syntax findings, the canonical form, the findings of binding, the reads a lowerer makes, the
findings of registration, or what the editor offers. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The design file. A case without it is a registration case |
| `canonical.ae` | The canonical form of `design.ae`; present exactly when the file matches the grammar, and equal to its own canonical form |
| `kinds.txt` | The element kinds the design is read against, or the kinds a registration case registers |
| `findings.txt` | The findings the case expects, one to a line, absent when there are none |
| `reads.txt` | The reads of the first block of the design, one `call \| answer` to a line |
| `editor.txt` | What the editor offers for the design, one `query \| answer` to a line |

A design the grammar refuses holds `design.ae`, `findings.txt` and `case.txt` alone. A design that
matches the grammar and has a finding of the syntax stage adds `canonical.ae`, and may add an
`editor.txt` of `range` queries. `reads.txt` belongs to a design that binds without a finding and
needs `kinds.txt`, and so does an `editor.txt` with any query but `range`. A registration case
holds `kinds.txt`, `findings.txt` and `case.txt`.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `kind <name>` | Starts an element kind. The kinds of a design case are registered without a finding |
| `kernel <name>` | Starts a kernel block type, such as `site`, with the members the case needs. The registry registers no kernel block type, so it applies none of its rules to one |
| `member <name> <type> <presence>` | A member, with the type `BOX`, `INTEGER`, `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `POSITIONS` or `NUMBER`, and the presence `required` or `optional` |
| `feature <name> <type> <presence>` | A feature the kind publishes |

The model binds the type of each value and nothing else of binding: a block of a design case
holds each required member its kind declares, once, and no member the kind does not declare.

A line of `findings.txt` is a finding of the syntax or binding stage as the language fixtures write
it, `code cause path line:column`, or a refusal of the registry, `code cause kind`. The findings
are in language finding order, and the refusals in order of code, cause and kind.
A refusal of `AE8014` is the one that a registration of the kinds
can raise here, `optional_feature`.

A call of `reads.txt` is a call of `Element`, or of a `Rational` it gives, with the names written
bare and `null` for a null. The answer is the value the call gives, or the name of the exception
the call throws. A `Rational` is written `numerator/denominator`. The calls are:

| Call | Answer |
|---|---|
| `number(<member>)` | The `Rational` of a member of type `NUMBER` |
| `number(<member>).numerator()`, `.denominator()`, `.floor()`, `.ceil()`, `.round()` | The `long` that field or helper gives |
| `has(<member>)` | `true` or `false` for an optional member |
| `integer(<member>)` | The value of a member of type `INTEGER` |
| `box`, `resourceId`, `positions` and `dataFile` of a member | The exception they throw for a member of another type |

A query of `editor.txt` is one of these:

| Query | Answer |
|---|---|
| `completion members` | The members of the first block's kind that the block does not hold, as `name/TYPE` in declaration order |
| `hover <member>` | `type=<TYPE> presence=<required\|optional>` |
| `range <line:column>` | The range of a diagnostic placed there, `line:column-line:column`: from the place to the end of the token that holds it |

`ExactNumbersConformanceTest` runs the design cases against the engine's reader, binder and lowerer
with the kinds registered in a test component. It compares the findings, canonical form and read
answers with the case. `ExactNumbersRegistrationConformanceTest` runs the registration cases
through the engine's `Registry`. From `engine/` with Java 25, run both with
`./gradlew --daemon --max-workers=2 :engine:conformance --tests '*ExactNumbers*'`.

## Cases that need the member shapes

Four cases hold an optional member or feature in their `kinds.txt`. Three test member behavior:
`reads-optional-number` (`has`, and `number` of an absent
member), `register-number-feature` and `register-order` (an optional feature is `optional_feature`
of `AE8014`, which comes before `number_feature`). The fourth, `editor-members`, only reads the
presence of a member. The conformance run checks all four.

## Fixture jars

The [components fixtures](../components/README.md#cases) provide the jars that Gradle's
`fixtureJars` task prepares for the loader tests.

| Case | What it shows |
|---|---|
| `shapes-legacy-member` declares API level `0.5.0` and registers a kind with `new Member(name, type)` | The component loads and registers required members |
| `numbers-declared` declares API level `0.5.6` and registers a kind with `Member.number` | It loads, its kind binds the numbers, and its lowerer reads a number with `Element.number` and rounds it with `floor`, `ceil` and `round`, which passes the allow-list and gives the `Rational`s of the reads cases |
| `numbers-wrapping`, whose lowerer adds two numerators near the end of the range | Its result wraps as a `long` does, and the same forms come out on every run |
| `ComponentRegistryTest` in the engine, which packs a component that registers a feature of type `NUMBER` into a jar | The load gives `AE8015` `number_feature` |

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `decimals-valid` | `R-NUM-3` | Decimals are accepted, with a minus sign and a point after a zero |
| `fractions-valid` | `R-NUM-3` | Fractions are accepted, with a minus sign on the numerator |
| `refused-leading-point` | `R-NUM-3` | `.5` is refused at the point |
| `refused-trailing-point` | `R-NUM-3` | `5.` is refused after the point |
| `refused-exponent` | `R-NUM-3` | `1e3` is refused at the `e` |
| `refused-signed-denominator` | `R-NUM-3` | `1/-2` is refused at the minus sign |
| `refused-missing-denominator` | `R-NUM-3` | `1/` is refused after the slash |
| `refused-plus` | `R-NUM-3` | `+1.5` is refused at the plus sign |
| `refused-negative-zero` | `R-NUM-3` | `-0.0` is refused, since a zero has no sign |
| `refused-spaces-in-a-fraction` | `R-NUM-3` | `1 / 2` is refused at the slash |
| `refused-leading-zero` | `R-NUM-3` | `01.5` is refused at the 1 |
| `refused-denominator-leading-zero` | `R-NUM-3` | `1/02` is refused at the 2 |
| `refused-signed-zero-fraction` | `R-NUM-3` | `-0/5` is refused at the slash, since a zero has no sign |
| `refused-exponent-after-decimal` | `R-NUM-3` | `1.5e3` is refused at the `e` |
| `number-in-a-list` | `R-NUM-4` | A decimal in a position is refused at the point |
| `fraction-in-a-list` | `R-NUM-4` | A fraction in a position is refused at the slash |
| `decimal-trailing-zeros` | `R-NUM-5` | The zeros that end a decimal are dropped but the first digit after the point |
| `fraction-reduced` | `R-NUM-6` | A fraction is divided by the greatest common divisor, and stays a fraction |
| `forms-kept` | `R-NUM-7` | An integer, a decimal and a fraction of one value keep their forms |
| `canonical-over-limit` | `R-NUM-5`, `R-NUM-6` | A decimal and a fraction with a part of 257 digits, and a decimal with a whole part over the limit, are written as they were, with no reduction |
| `unchanged-files` | `R-NUM-8` | A file the language grammar accepts keeps its canonical form |
| `bounds-in-range` | `R-NUM-9` | Numbers at the ends of the range, and numbers that fit once reduced, are accepted |
| `bounds-out-of-range` | `R-NUM-9` | A number whose reduced value does not fit is a finding at its first character |
| `digits-at-limit` | `R-NUM-9` | A part of 256 digits is accepted when the reduced value fits, in a decimal, a numerator, a negative numerator and a denominator |
| `digits-over-limit` | `R-NUM-9`, `R-NUM-10` | A part of 257 digits is a finding at the number's first character although the value would fit, and a zero denominator after such a numerator is only a `zero_denominator` |
| `digits-at-limit-whole` | `R-NUM-5`, `R-NUM-9` | A whole part of 256 digits, with or without a minus sign, is a finding, and its canonical form drops the zeros that end the digits after the point, since the minus sign is no digit |
| `digits-over-limit-whole` | `R-NUM-5`, `R-NUM-9` | A whole part of 257 digits, with or without a minus sign, is a finding, and its canonical form keeps the zeros that end the digits after the point |
| `findings-order` | `R-NUM-9` | A finding of `AE1004` on a line above one of `AE1001` is listed first |
| `zero-denominator` | `R-NUM-10` | A zero denominator is a finding at the denominator, with no second finding for a large numerator |
| `grammar-before-bound` | `R-NUM-11` | A file the grammar refuses gets no finding of the bound |
| `integer-literal-range` | `R-NUM-12` | An integer keeps the range of `AE1001` where a number is declared |
| `bind-number-values` | `R-NUM-13` | A number member takes an integer, a fraction and a decimal |
| `bind-number-wrong-type` | `R-NUM-13` | A string, a list and a record are `wrong_type` |
| `bind-number-for-other-type` | `R-NUM-14` | A decimal or a fraction in an integer or a resource id member is `wrong_type` |
| `bind-whole-number-for-integer` | `R-NUM-14` | `2.0` and `4/2` are `wrong_type` in an integer member although their value is whole |
| `bind-number-for-kernel-block` | `R-NUM-14` | A decimal or a fraction in a member of a kernel block type, such as `language = 1/1`, is `wrong_type` |
| `reads-values` | `R-NUM-15`, `R-NUM-16` | `number` gives reduced values, equal for equal values written in other words |
| `reads-rounding-positive` | `R-NUM-17`, `R-NUM-18` | `floor`, `ceil` and `round` of positive values, a half going up |
| `reads-rounding-negative` | `R-NUM-17`, `R-NUM-18` | `floor`, `ceil` and `round` of negative values, a negative half going toward positive infinity |
| `reads-rounding-large` | `R-NUM-17`, `R-NUM-18` | The helpers do not overflow near the ends of the range |
| `reads-refusals` | `R-NUM-19` | `number` and the typed reads throw for a member of another type, an undeclared member and a null |
| `reads-optional-number` | `R-NUM-20` | `has`, and `number` of an optional member the design left out |
| `register-number-feature` | `R-NUM-21` | A required feature of type `NUMBER` is refused, and an optional one is `optional_feature` of `AE8014` |
| `register-order` | `R-NUM-22` | A kind gets the finding of the first rule it breaks, whatever the order of its features, the rules of the member shapes included |
| `editor-members` | `R-NUM-23` | Completion and hover give `NUMBER` |
| `editor-ranges` | `R-NUM-24` | A diagnostic covers the number from its place to its end |
