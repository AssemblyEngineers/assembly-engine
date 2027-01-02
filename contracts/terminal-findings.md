# Terminal findings for ASS-829

This contract covers `ae plan`, `ae solve` (including `--stale`), `ae fmt` (including `--check`) and `ae fix`. It applies to every finding those commands emit, including warnings, pending solves and findings on successful runs. It covers the next public release.

## One explanation

Use the editor's explanation of the actual finding, with the source and context from the operation that produced it. Keep that context through rendering. A formatter or fix can replace the file before output, so rereading the path can put the mark or edit on the wrong text. Rendering never starts another compile, solve or plan, or changes which edits run.

Use the same summary, facts, details, steps, related places, fixes, root and references as the editor. For a finding outside a compile, use the same catalog fallback with the available facts. Preserve specific grammar expectations, missing names and paths, and reasons from the operation. A missing source or missing advice must never hide a finding.

Keep the event order, finding order, streams, exit codes, plan contents and command decisions. A blocked plan can still finish successfully. Preserve the information from ASS-701, including the missing type or input, solver choice commands, job and result path, report, stop reasons, boxes and subjects. A report is separate from the finding and remains available in every form.

## Full text

The default writes a finding to standard output in this order. Only the heading is required.

1. One line with the effective standing, code and plain summary. Use `error`, `warning` or `pending` from the operation, including downgrades and propagated waits.
2. The primary place. Print the site-relative path alone for a whole file, or `path:line:column` for a position. With a captured line, show it and mark the range with `^` or the reported point with one `^`. At the end of a line put the mark just after the last character. With no place omit this part.
3. Each related place the editor already supplies, in order, with its message. Use `-` for its known range. A second place may be in another file. Show the location and message even without a source excerpt.
4. Facts in explanation order, one `= note:` per fact, with a readable label and the value. Keep essential reasons and consequences here when the summary needs them. Long catalog background belongs in JSON and `ae explain`.
5. One `= help:` with the first applicable step, including its example when needed. If the editor supplies only a fix, use its title. Omit help when there is no action to offer. Keep the separate solver choice list when a decision requires it.

For example, a synthetic extension can declare `pulse` with a `rate` member. The following illustrates the layout for a misplaced colon.

```text
error[AE1001]: Members are written with `=`, so `rate:` should be `rate =`.
 --> pulse.ae:2:7
  |
2 |   rate: 4
  |       ^
  = note: Character `:`
  = note: Expected a member such as `block = "minecraft:stone"`, or `}` to close the block
  = help: Write `rate =` instead of `rate:`.
```

Align the gutter to the widest displayed line number. Count source columns from 1 in Unicode code points. Align marks to the displayed text after escaping controls and accounting for character width. Use a fixed width table in the code for both clipping and alignment, independent of the terminal and locale. Escape untrusted text, including terminal controls in paths, source and reports. For long lines use a deterministic window of at most 120 display columns including ASCII ellipses, keeping the mark visible. Keep the original coordinates. Color is optional and repeats the marks and labels. Plain output works in a log.

## Help for a cause

Keep the handler's own step or the first fix title ahead of catalog guidance. The catalog can give a `steps` object with one plain instruction per listed cause, keyed by its machine spelling. Require a step for every cause of AE3003, AE3004, AE4090, AE5001, AE5007 and AE5271. Use the step for the reported cause in the shared explanation. For a single cause with no step, the catalog remedy can serve as the instruction if it fits. For a code with several causes and no matching instruction, point to the code with a short line such as `See ae explain AE3003 for the next step.` Keep the complete remedy in `ae explain`.

Count words in the displayed help after escaping, including any example or fix title. A word is a nonempty run of characters between whitespace characters. Allow at most 60 words. If a longer instruction would print, use the short pointer instead of cutting off the instruction. Check the catalog steps and the rendered help in the build, including a failing case for 61 words.

Print each distinct help text only at its first occurrence in a command run. Compare the complete displayed instruction and example. Keep all headings, places, facts and reports, and keep different instructions even for the same code. A new source capture within the run keeps the previous help history. A new run starts fresh. This rule applies only to full text. JSON keeps the steps of every finding and the existing fields of both finding events and `ae explain`.

Check the command examples against the world commands. Select the assembly in the plan examples for AE8017, AE5260 and AE8003, the pending solve for AE8029 and the local element solve for AE8027. Both store paths in AE8027 are relative to that assembly. The old path is still `.ae/stores/`. For AE6008 identify the world's receipt store at `.ae-world/history/entries` and keep the advice to preserve the receipts.

Use the captured ranges and labels in [Finding places](finding-places.md). Omit a primary label that repeats the heading's summary. Do not guess a word boundary, invent a related place or infer a repair. ASS-836 supplies tested repairs and confidence levels.

## Short text

Write `--short` once before the command, as in `ae --short plan`. It takes no value and is exclusive with `--json`. Reject duplicate or conflicting modes using the existing usage error path. List the option in help for the four commands.

Print one physical line per finding with the same heading and optional place. Both text forms always include the code in the heading so readers can look it up with `ae explain`. Escape embedded line breaks. Keep other command output, including reports and solver choices.

```text
error[AE1001] at pulse.ae:2:7: Members are written with `=`, so `rate:` should be `rate =`.
```

## JSON

Keep the existing canonical event lines and add one `explanation` object to each emitted finding. Preserve every existing member, its value, type and presence rules. In particular, `message` stays the exact one-line finding message, including its original cause spelling and reason. Consumers comparing it can continue to do so. Keep `code`, `cause`, optional `name`, `path`, `line`, `column`, `cells`, `cells_omitted`, `standing` and the existing `steps` for ambiguous solves. Keep the result, including null, and all other event fields. No terminal markup appears in JSON.

The new object has these members. Arrays preserve explanation order and are empty when there are no entries. Optional single values are null when absent.

| Member | Value |
| --- | --- |
| `standing` | Effective `error`, `warning` or `pending` |
| `category` | `source`, `input`, `component`, `environment` or `engine` |
| `summary` | The same plain summary as the heading |
| `source` | The complete captured primary line without its line ending, or null |
| `facts` | Objects with string `name` and `value` |
| `details` | Strings with all further context |
| `steps` | Objects with `text` and nullable `example` |
| `primary` | An object with `path`, `start`, `end` and `message`, or null |
| `related` | Objects with `path`, `start`, `end` and `message` |
| `fixes` | Objects with `title`, `effect`, boolean `preferred` and an array of `edits` |
| `root` | The underlying finding in the existing finding format, or null |
| `references` | Repository-relative documentation references |

Each edit has `path`, `start`, `end` and `text`. Positions are one-based `[line, column]` in Unicode code points, with an inclusive start and exclusive end. Convert the editor's offsets against the exact original text, including its line endings. Equal endpoints insert, empty text deletes. Preserve replacement text exactly, including newlines. All edits in a fix refer to the same original set of files. Keep the editor's preferred flag and never turn it into permission to apply an edit.

In the second form of the events, which `ae --json --events 2` before the command asks for, each tested syntax fix has a `sure` member. It is `certain` or `likely` as defined in [Syntax recovery](syntax-recovery.md). Omit it for other fixes and in the first form. [The forms of the JSON events](json-events.md) has the rules for both.

For example, the edit that changes the separator in `  rate: 4` on line 2 is

```json
{"end":[2,8],"path":"pulse.ae","start":[2,7],"text":" ="}
```

The existing line and column give the reported point. A checked solver stop can supply an explanation range even when the finding has no point. Keep the original `message` and `cause` available even when the new summary uses different words.

## Wording and verification

Use ordinary words for the cause in the editor explanation and human output. A catalog fallback must also read naturally. For example, say that the name is undefined instead of printing `undefined_name`. Preserve identifiers from the design and literal solver evidence. Keep stable machine fields and catalog templates separate from the prose a reader sees.

The build checks generated prose against the catalog's causes, including fallback summaries, steps and details. Exercise every supported code and cause combination, including findings without a source. Check the rendered full and short text and the new JSON prose. Distinguish generated words from substituted names, paths, quoted source, literal edits and external reports by testing with controlled inputs. Include a negative case that fails on a leaked cause and a case where the same spelling is a legitimate name.

Pin all three forms for each of the four commands with synthetic examples. Compare the explanations to the editor on the same inputs. Check exact JSON fields and apply the recorded edits to copies of the original text. Cover Unicode, tabs, controls, long lines, end of file, missing source, related places, multiple edits and a finding without a fix. Check stable bytes across locales and repeated runs. Verify the successful and refused paths, warnings, pending solves, downgrades and retained reports. Check that the original event fields, exit codes and written files still match the existing contracts.

Include a synthetic component's rule under AE4360 or AE4361 and a solver stop under AE8026. Keep the component's problem text and the solver's reason intact in all three forms. The Engine owns the codes.

Keep the JSON messages for AE8026, AE3004 and AE2340 exactly as published. Exercise their human wording and preserve the solver reason, conflict and file details respectively. The shared renderer accepts future catalog entries and revisions without special cases for AE6008 or AE6020. ASS-794 owns those changes.
