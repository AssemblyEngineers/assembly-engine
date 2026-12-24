# Broken text fixtures

A component that cuts a text in the middle of an emoji hands over half of a surrogate pair, a UTF-16
code unit with its other half missing. UTF-8 cannot write one, so no diagnostic, plan or report can
hold it. These rules say what the Engine does with each text of a component that holds one. A
surrogate that has its other half is an ordinary character and no rule here touches it.

A jar's `component.json` and block packs are JSON whose reader refuses an unpaired surrogate, and a
kit file is UTF-8 with no escape that could write one. Only a component's code can hand one over.

## Rules

`R-TEXT-1`. Text for people from a component's engine part is kept, with each unpaired surrogate
replaced by U+FFFD where the Engine takes the text over, before anything measures, sorts or hashes
it. These texts are the message of a `LoweringRefusal`, the label of a `Form.Span`, each text a rule
gives (from `Rule.check` or as the text of a `PositionedRule.Problem`) and the message of an
exception that a component throws and that stops a command or a compile.

`R-TEXT-2`. A part's tag that holds an unpaired surrogate gives its element `AE3003`
`malformed_tag`. A block id that holds one gives `AE3003` `malformed_resource_id`, in a part
(`R-LOWER-439`) as in the lists a form holds (`over` of a `GuardedSolid`, `passes` of `Columns` and
of a ground anchor, `blocks` of a `Removal`) and in a feature whose value is a resource id. A
property and a payload text that hold one get the findings of `R-LOWER-439` and of the payload
rules. The element sets no cell and the plan goes on.

`R-TEXT-3`. A key or a string of a report that holds an unpaired surrogate gives its element
`AE3003` `malformed_report`. The contributor's file holds no member for that element. Reports are
made after composition, so the element keeps its cells, and the plan is blocked. It is a failed
element for its spans (`R-CARRY-8` and `R-CARRY-9` of the
[carried spans fixtures](../carried-spans/README.md)).

`R-TEXT-4`. A block id of a seam or a support condition that holds an unpaired surrogate refuses the
registration with `AE8008` `malformed_block`.

`R-TEXT-5`. A tool session whose proposal writes a value that holds an unpaired surrogate is
refused as one that writes a value its member does not take.

`R-TEXT-6`. A solve whose summary or stop text holds an unpaired surrogate ends `failed` with
nothing offered, with the check and the wording that `R-SURVEY-13` gives a survey. A design edit
whose text holds one is refused (`R-SOLVEEDIT-20`).

`R-TEXT-7`. `ae plan`, `ae lsp` and `ae serve` give these findings, and an `ae lsp` or `ae serve`
session goes on after them. A component's exception stops what it stops whatever its message holds.

Other texts are refused before they can reach a diagnostic. A name, a role, a choice word, a
condition word and a data or store file path are held to a pattern, and a label, singular,
description, unit, group label or choice label of a presentation gives `AE8008`
`invalid_member_presentation`.

## Cases

`BrokenTextConformanceTest` in `cli` runs them with components built from the classes of
`cli/src/conformance/java/fixture/brokentext`. The `mode` member of an element chooses the text its
component breaks.

| Case | What it holds |
|---|---|
| `plan/` | One element for each text of an engine part. `ae plan`, `ae lsp` and `ae serve` give the findings of `findings.txt` with the messages of `messages.txt`, and both sessions compile the design again after it changes. |
| `conditions/` | A seam condition and a support condition that each list a broken block id. |
| `solve/` | One element for each text of a solver, solved by `ae solve` and by `ae serve` with the outcomes of `outcomes.txt`. |
