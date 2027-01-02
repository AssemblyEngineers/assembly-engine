# Syntax recovery and tested edits

A broken design still blocks planning. Recovery supplies diagnostics only.

## Scope

Use the file selection and grammar of `SiteCheck.inspect`. In a world, recover only
in design files read with `SourceReader.readDesign`, including the selected assembly's
library designs. Keep `world.ae`, `assembly.ae`, kits, data files and legacy `site.ae`
on their existing paths. Never accept design-only syntax in the legacy grammar.

Keep `SourceReader.read`, `readDesign`, `Parser` and the formatter strict for direct
reads. Formatting, printing, conversion and any operation that supplies data to a
solver still require a complete design. The terminal and the editor use one diagnostic
pass over the selected bytes, including open documents. A syntax refusal still gives
`SiteCheck.Inspection` no bound design, elements, settings, uses or open design.
Never send a recovered tree to a tool, a component rule, a solver or a plan writer.

## Reading past a slip

Run the existing grammar first. Valid files take the same path as before. Invalid
UTF-8 and a list or record deeper than 64 stop reading that file. Keep their existing
findings and continue with other files. After a grammar failure, resume at the next
line that starts a top-level block. Use `Parser` and the tokens of the original
`SourceText`, keeping the path, offsets and line endings. Skip comments, strings
and escapes. A candidate begins at the first token on a line after whitespace.
Recognize the complete header, including an optional assembly qualifier, and the
start of its record or call. A call may stand alone. A definition starts with
`template`, a kind and a name, with optional input declarations. Two words beginning
with `template` can still be an ordinary block. A nested child or an `each` row is
never a new top-level block.

Keep the first grammar failure for each unread block. Advance past the failed token
or to a later proven header on every restart. Resume inside a record only at a
proven entry boundary. A second error in the same unread block must not turn its
trailing tokens into new declarations. Check numbers in independently complete
blocks as usual. Update the catalog's file-wide statements for AE1001 and AE1004
to describe this exception for design diagnostics. Keep the integer, decimal and
fraction checks and their ranges.

Use the opening brace of the unfinished block for a missing closing brace. Link the
next header or the end of the file. Where the next header can also be a legal child,
use the enclosing kind's declared children and the surrounding delimiters to decide.
If the boundary is ambiguous, retain the first failure and offer no edit across it.
Never split a valid nested block, record, list or template body on its indentation alone.
An unfinished string, list, argument or inner record retains its own failure. A
header alone cannot prove that the enclosing block needs a brace.

For a member with no value, mark its name and say “`size` needs a value.” A line break
alone is insufficient evidence. A value can start on the following line. Check for
the next assignment, a closing delimiter or the end of the block. Continue at the
next unambiguous entry. Keep the existing syntax code and machine cause. A missing
value cannot be filled by the Engine.

For these two diagnoses, create the recovered finding at the member name or the
unmatched opening brace. Keep AE1001 and the grammar's original
`unexpected_character` or `unexpected_end` cause and one-line message. Use the
primary label and explanation for the specific wording. The reported point and the
start of the primary range agree. Link the next header or the zero-width end of
file as evidence for the missing brace. Preserve the ordinary first failure when
the evidence is insufficient.

An unmatched opening brace identifies the block left open by the written delimiters.
The missing brace may belong to a nested record or child. For a recovered missing
brace, name an insertion point only when exactly one gap makes the entire affected
block read correctly. Try the entry boundaries inside its braces, including before
written closing braces and after the last token. Layout and comments in a gap do
not create additional choices. Put the point after the preceding significant token,
outside any comment.

Use the same block boundaries, capture, strict reads, token checks and trial limits
as for tested edits. Also check the block against its actual member declarations
in the supplying scope, including required and optional members, nested records
and values. A grammatical reading that leaves a field in the wrong record fails.
An alternative that depends on an unverified reference, file or scope is still
possible. Its uncertainty prevents another reading from establishing uniqueness.
If several gaps work, none works, the declarations or other necessary facts are
unavailable, or the trials run out, identify the open block and leave the position
to the author. The linked boundary is evidence of where reading stopped. This
diagnosis gives advice only and never supplies an edit.

## What can still be checked

Keep the names of unread declarations as unavailable in their own scope. Use the
same identity, visibility, effective kits and binding order as a complete read.
Collect proven headers across the selected files before checking references, so a
forward reference works the same way as a backward one. Keep the namespaces for
elements, templates and nested entries distinct wherever the binder does. A name
from another assembly or an inaccessible library cannot satisfy a local reference.

- Reserve only identities supported by a readable header. A truncated header
  cannot stand for every missing name. A known unread declaration can still
  conflict with another declaration of the same identity. Report the conflict at
  the written names and leave the identity unavailable.
- An unread template makes its callers unavailable, including calls through other
  templates. Propagate this through the actual dependency graph to a fixed point,
  including cycles. Retain independently provable errors in a caller, such as a
  second bad member unrelated to the call.
- For a nested block or a named row, use the normal path or expanded identity only
  when the enclosing names and row header establish it. Keep the written range.
  Never synthesize a row, an input value or an expanded name from guessed text.
- Use the ordinary lookup for a reference. Suppress a missing-name finding only
  when an unavailable declaration could supply that identity. Skip checks of its
  kind, aspects, fields and values that require the missing body. A different
  missing name, a wrong member on a known kind and a duplicate in a complete
  block still get their own findings. Do not suggest an unavailable target as a fix.
- Run only checks whose inputs are known. In particular, omit whole-design
  completeness checks that need a missing body. A failed header, kit or registry
  check can prevent a dependent binding check, but never the independent reading
  of another file.

For example, if `template pulse tone` has an unread body, `pulse first = tone()`
cannot supply the values of `first`. A reference to `first` gets no missing-name
error. A required reference to `second` in the same file still fails if nothing
declares it. A second assembly's `tone` cannot make the first one readable.

## Trying an edit

Use the same finding and tested edits in the editor, terminal and JSON.
Replace the whole-file comma and delimiter probes in `SourceExplanations.syntax`
with a trial confined to the original top-level block, including its header and
nested entries. Use the captured source and the proven boundaries from recovery.
Try a candidate on the exact original block with the same grammar and number
checks. Require a complete read with the same block boundary. Preserve the
other entries, tokens and comments.
Do not solve, plan or reread the rest of the file. A later broken block cannot invalidate
an otherwise sound edit here. An edit that repairs the first error but leaves the block
unreadable is withheld. Keep the advice.

For bracket and comma mistakes, try the local insertion, deletion or replacement at
the missing separator or delimiter. Compare the parsed alternatives and their layout.
Use the surrounding entries and the formatter's layout as evidence, never as a
reason to rewrite unrelated text. Only offer an edit when the evidence singles out
one reading. If two fit equally well, explain the choice and offer neither.
A comma between members and a missing brace before the next list item remain
distinct cases. Consider a missing brace only when the enclosing record is a
list item and the continuation fits the next item. Preserve the existing advice
for repeated commas even when no single removal can repair the whole block.

Certain means the trial succeeded and there is only one sensible correction, such as
replacing a colon with an equals sign after a member name. Likely means the trial
succeeded but a choice rests on a guess. Keep confidence independent of preference.
A successful read alone is insufficient. A deletion that silently absorbs a
neighbor or changes the interpretation of an unaffected entry fails the trial.
Never invent a missing value. An uncertain boundary, absent source or an
unverifiable trial leaves the advice without an edit.

## Confidence and writes

Record `sure` with value `certain` or `likely` for each tested syntax fix in
`Explanation.Fix`. Show the same distinction in human help. Keep `preferred` and
LSP `isPreferred` independent of confidence. A likely edit requires a person's
choice. Missing confidence gives no permission to apply a syntax edit. Keep the
catalog's existing rules for mechanical semantic fixes.

Today `SiteFixer` refuses syntax failures before `SiteFixes` runs its mechanical
passes. The only automatic syntax repair is the certain replacement
of a colon by an equals sign at a member assignment. Require a unique tested
edit, an editable design file and no overlap or shared token. Recheck the exact
original bytes and strictly read all the editable files with the combined edits
in memory before entering the existing passes. If any syntax error remains,
refuse without writing. Never write a locked library or a stale buffer. Do not
grant automatic application merely because a code action is preferred. Bracket
and comma edits always require a person's choice, even when certain.

Proposed initial trial limits are 64 KiB per original or edited block, 16 candidates
per block and 1 MiB of trial input per file. Count the full candidate input in
UTF-8 bytes, including replacements, before allocating it. Charge failed trials
too. Use deterministic file and candidate order and share the results across
renderers. If the relevant alternatives cannot all be tried within the limit,
keep the message and withhold the edit. Measure these limits before settling
them. Successful reads do no trial work.

## Compatibility

Keep the existing event members, code, cause, standing, one-line message, exit
status and result. Use the ranges and labels of [Finding places](finding-places.md)
and the edit coordinates of [Terminal findings](terminal-findings.md). Convert
both endpoints against the original text in the negotiated editor encoding.
Keep related places ordered and clear obsolete diagnostics on the next check.
Studio 0.7.0 rejects a terminal refusal containing an unexpected key in a fix.
Keep default JSON unchanged. Include `sure` in `explanation.fixes` only when the
caller supplies `--json --fix-confidence` before the command. The option requires
JSON and is global. Advertise `experimental.ae.fixConfidence: true` in the LSP
server capabilities. Include `sure` in diagnostic fixes and the corresponding
code action data only when the client's initialization capabilities request
the same flag. Keep edit objects unchanged. Test both
forms, including a second unrelated finding in the same refusal. Update the
independent `LspFixtures` checker and recorded serve and
LSP replays to the same rules.

Keep the grammar, extension APIs, plan bytes, digests and checkpoint format.
Use the existing finding place, expectation and labelled marks for the recovered
diagnosis. Derive edits from the captured bytes, never from a different revision
on disk. Do not persist a recovered binding, a trial or permission to edit.
A restored finding without enough evidence keeps its ordinary message and
offers no speculative fix.

## Proof

Use two unrelated slips in one file, an empty member followed by a valid assignment,
an unclosed block followed by a legal sibling, a nested child that resembles a header,
and an unread declaration with direct and indirect dependents. Include comments,
strings, CRLF, Unicode, EOF, templates, library prefixes and the nesting limit. Compare
exact ranges and order across terminal, JSON and the editor. Keep the strict callers
and valid plan bytes under test. Check the same broken design before and after
an editor restart, then repair it and verify that all stale findings clear.
Exercise a stale action, a locked library, an overlapping edit and a combined
repair that still fails strict reading. Each refusal leaves every file unchanged.

Drop each bracket and comma in the formatted example corpus in turn. Apply every
offered edit to a copy. Compare with the original parsed tree, ignoring only shifted source offsets.
Check names, values, entry order and comments. Fail on a wrong
repair, including a readable but different tree. Count correct, wrong and withheld
edits separately. Include deliberately ambiguous and unformatted cases. Measure
the largest example with and without a slip, report time and bytes reread, and prove
that an oversized block still gets its diagnostic without a trial. Test each
limit at and just beyond its boundary, including multibyte input and several
broken blocks sharing the file budget. Record median and maximum trial time
outside the compiler. The earlier script's 66 correct edits and 14 withheld
out of 80 trials are a comparison, not a quota.

## Measurements

Across the four formatted examples, dropping punctuation produced 12 correct
edits, no wrong edits and 120 withheld cases. Keep the proposed limits. These
measurements cover the offered edits only. Brackets and commas remain manual.

On the test machine, replace the first member separator with a colon. After
100 warmups, take 501 samples per case. Times are median and maximum in
microseconds. The clean read charged zero trial bytes in both cases.

| Example | Input bytes | Trial bytes | Clean read | Slipped read and explanation | Trial alone |
| --- | ---: | ---: | ---: | ---: | ---: |
| Largest formatted example, templates/positions | 512 | 150 | 19.4 / 561.0 | 81.4 / 5604.3 | 10.7 / 1291.7 |
| Long data path, hall.ae | 10075 | 10074 | 40.1 / 97.8 | 180.6 / 805.5 | 68.8 / 201.9 |

Trial time starts after recovery with a fresh budget. The slipped read includes
the strict read, recovery and explanation. These are observations, not time
limits. The byte and candidate limits govern whether an edit can be offered.
