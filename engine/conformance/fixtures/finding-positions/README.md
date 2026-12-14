# Finding positions fixtures

These conformance fixtures cover finding positions. A case states the findings the
engine found, with the cells each is about in any order and with repeats, and the expected results:
the findings as an event holds them, the finding lines and the cell members of the
diagnostics' `data`. The conformance run executes every case, and
compares what it states with what the engine makes of the case's plan. The cases do not hold a plan
directory, whose bytes are the business of the plan directory fixtures. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory but `components/` is a case. A finding case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `found.json` | A JSON array of the findings the engine found, in any order, one object to a line |
| `findings.json` | The canonical JSON array the `findings` of an event holds for them, in expected order, with a line feed at the end |
| `lines.txt` | The finding lines a command prints for them, in the same order |
| `data.json` | The canonical JSON array of the members `cells` and `cellsOmitted` of the `data` of their diagnostics, in the same order, with a line feed at the end |
| `summaries.txt` | For a case with a finding whose refusal had a reason, one line for each finding in the same order: the first line of the message of its diagnostic, which is the finding's message when it holds a reason, and `-` for a finding without a summary; absent otherwise |
| `plan.txt` | For a case tied to a plan fixture, the name of the case under `engine/conformance/fixtures/plan/` whose plan raises exactly these findings |
| `command.txt`, `base.txt`, `site/` | For a case that holds its own site, the three entries of a plan fixture of the same names |

A case has `plan.txt` or the site entries, never both and never neither, so every case is run.

The case `plan-id` holds `case.txt` and `plans.txt`, the plan fixtures whose plans have the findings
above, one to a line in ascending order of name, each with the plan id its `planned.txt` gives.

An object of `found.json` has the members `code`, `cause`, `path`, `line` and `column`, which are
the finding's code, cause and place, `name` when the code's message names a part, `cells` when the
engine found cells, an array of arrays `[x, y, z]` that may repeat a cell and list them in any
order, and `reason` for a refused finding whose refusal had a message, which the case's message,
event, lines and summaries hold after the cause and which has no member of its own in the event or
the `data`. A refusal made with an empty message has `"reason": ""`, and its message is the
catalog's. The `name` of an `AE4360` finding is its whole message, the component's id, a slash, the
rule's name, a colon, a space and the rule's text, which may be empty.

A case tied to a plan fixture states the cells that plan's design produces, which the validator does
not work out. The conformance run compares them with the plan the
engine makes. Such a case also shows that a cell changes no line: the plan fixture's `findings.txt`
names these findings, in this order, and its `stdout.txt` starts with these lines. The plan fixtures
use the sites of `plan-directory/`, `rules/` and `conditions/`, which their README names.

A case that holds its own site is laid out as a plan fixture is. Its `base.txt` names the site under
`engine/conformance/fixtures` it starts from, its `site/` is laid over that, and its `command.txt`
is the `ae plan` command line. The run plans the site and compares its findings and their cells
with the case's, and the lines with the start of the standard output. Every finding is placed in a
file that the site or its base holds. A component that the site uses and the lock does not lock is
one whose jar the implementation adds, and the case's `site/` has no lock for it yet: its Java
source is under `components/<id>/`, the layout of the sources of the other fixtures, and a source
no site uses is refused.

## The jars the implementation adds

The implementation that switches the run on builds this jar from `components/` the way the other
fixture jars are built, with `javac --release 25 -g:none` against the API it adds, and adds to the
`site/` of each case that uses it an `ae.lock` that locks it and the jar at `.ae/components/`:

| Component | Source | Jar for the cases |
|---|---|---|
| `fixture.positioned` | `components/fixture.positioned/` | `rule-problems`, `rule-cap` and `refusal-reason` |

It needs `PositionedRule` and `LoweringRefusal(String)`, which the implementation adds, so no jar
can be built before it. The other cases need no jar the repository does not hold.

## Validation

The `findingPositionsFixtures` task checks each case with a validator of its own, independent of
every implementation. It reads `found.json`, puts the findings in the order of `R-LANG-2` and
`R-PLAN-343` and then of `R-FPOS-12`, lists each finding's cells as `R-FPOS-1` and `R-FPOS-2` say,
and works out the event, the lines, the `data` members and the summaries from the finding catalog's
templates, with a refusal's reason after the cause. It fails when a case differs.

What the fixtures do not show:

- the cells a physics rule or an extension rule finds, which they state and the conformance run
  compares;
- the API values, which `ApiValuesTest` verifies;
- the abort of the compile for a rule text that breaks its bounds and for a null problem, which has
  no findings to show and which the unit tests of the rule host, `ExtensionRulesTest`, hold.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `unsupported-component` | `R-FPOS-1`, `R-FPOS-3`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10` | `AE4090`: the three cells of a component the plan does not write, sorted |
| `support-removed` | `R-FPOS-3`, `R-FPOS-4`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10` | `AE4090` and `AE5004` of one element, the dependent block and the door that floats |
| `falling-block` | `R-FPOS-5`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10` | `AE4160`: the one sand block over a pit |
| `leaf-decay` | `R-FPOS-6`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10` | `AE4161`: the two leaves that decay, and not the one beside the log |
| `identical-lines` | `R-FPOS-3`, `R-FPOS-4`, `R-FPOS-8`, `R-FPOS-10`, `R-FPOS-11`, `R-FPOS-12` | Two `AE4090` lines of one element told apart by their cells and ordered by them, between the line of another element and an `AE5004` |
| `cap` | `R-FPOS-1`, `R-FPOS-2`, `R-FPOS-5`, `R-FPOS-6`, `R-FPOS-8`, `R-FPOS-10` | 20 cells listed as 16 with `cells_omitted` 4, and exactly 16 listed with no count |
| `rule-plain` | `R-FPOS-7`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10`, `R-FPOS-13` | The two `AE4360` of a plain `Rule`, with no cell |
| `other-codes` | `R-FPOS-7`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10` | Three `AE4171`, a code about cells that has none |
| `rule-problems` | `R-FPOS-1`, `R-FPOS-8`, `R-FPOS-10`, `R-FPOS-12`, `R-FPOS-13`, `R-FPOS-14` | Five problems of one rule: a cell past the margin, repeated and unsorted cells, a list that is a prefix of another, and one text with and without a cell |
| `rule-cap` | `R-FPOS-2`, `R-FPOS-8`, `R-FPOS-10`, `R-FPOS-12`, `R-FPOS-13` | Two problems of one text whose first 16 cells are the same, told apart by the count they leave out |
| `refusal-reason` | `R-FPOS-7`, `R-FPOS-8`, `R-FPOS-9`, `R-FPOS-10`, `R-FPOS-15`, `R-FPOS-20` | Refusals of a lowerer and a part lowerer with a reason, one with none and one with an empty one, and a `dependency` |
| `plan-id` | `R-FPOS-16` | The plan ids of the plan fixtures that raise the five codes and of one other |
