# Inspection record fixtures

Behavior fixtures for `ae receipt note`, which writes the inspection record of a plan of the site
in the working directory. They show the event
stream, the finding lines, the exit status and the record the run leaves. The fixtures of the live
gate that reads the record are cases of `engine/conformance/fixtures/apply/`. Every file here is
exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `site/` | Files laid over the starting site; absent when the starting site is enough |
| `record.json` | The record the run leaves at `.ae/reviews/<plan id>.json`, or with `--rollback` at `.ae/reviews/<plan id>.rollback.json`, byte for byte; absent for a run that writes none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test in `cli` runs every case in a copy of the `one-box` site of the plan directory
fixtures, with its plan `p-fa33de085ac59a25` and its stored snapshot, and the files of the case's
`site/` laid over it. The one-box site holds no render and no record, so the renders a case notes
are its own. A render here is a stand-in: a line of text in a file named as a render, since the
record holds the fingerprint of whatever bytes the file holds. After the run, the site must hold
exactly the files it started with, except that the path the note writes holds `record.json` when the
case has one.

## Shapes

The shapes of `fmt` hold, with these events for a note. A stream is `started`, then exactly one of
`finished`, `refused` or `failed`, with no `progress`.

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`receipt note`), `plan_id` |
| `finished` | `path` (the record's path relative to the site), `plan_id` |

Without `--json`, a note that finishes prints `noted: <path>`. A refusal prints one finding line
for each finding, and a failure one fault line on standard error.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `noted-text` | `R-REVIEW-1`, `R-REVIEW-2`, `R-REVIEW-3`, `R-REVIEW-4`, `R-REVIEW-5`, `R-REVIEW-6`, `R-REVIEW-7`, `R-REVIEW-8`, `R-REVIEW-9`, `R-REVIEW-10`, `R-REVIEW-15`, `R-REVIEW-17`, `R-REVIEW-18`, `R-REVIEW-22`, `R-REVIEW-23` | Two renders noted by `maintainer`, given in the other order: the record lists them in code point order of `file`, with the manifest's snapshot, and the site gains no file but the record |
| `noted-json` | `R-REVIEW-9`, `R-REVIEW-17`, `R-REVIEW-19`, `R-REVIEW-20`, `R-REVIEW-21`, `R-REVIEW-23` | One render noted by `site-lead` as a JSON event stream, with `--by` before `--render` |
| `noted-again` | `R-REVIEW-15`, `R-REVIEW-18` | The note of `noted-text` in a site that holds an earlier record of the plan, which is not JSON: the note does not read it, and the new record replaces it |
| `refused-unknown-plan` | `R-REVIEW-13`, `R-REVIEW-16`, `R-REVIEW-22`, `R-REVIEW-23` | A plan id with no directory in `.ae/plans/` is `AE5006` `unknown`, placed at the directory it names |
| `refused-plan-files` | `R-REVIEW-13`, `R-REVIEW-16` | A plan directory that holds a file its plan does not list is one the plan reader refuses at `wrong_files`, so the note is `AE5006` `wrong_files`, placed at the plan directory |
| `refused-missing-render` | `R-REVIEW-14`, `R-REVIEW-16` | Three renders named, of which the site holds one: `AE7005` `missing` for each of the other two, in code point order of their paths, each placed at its path |
| `failed-reviews-file` | `R-REVIEW-18`, `R-REVIEW-22`, `R-REVIEW-23` | `.ae/reviews` is a file, so the record cannot be moved into place: an I/O fault at the record's path, exit status 4, and the site as it was |
| `usage-missing-command` | `R-REVIEW-12` | `receipt` with nothing after it is `missing_command` |
| `usage-unknown-command` | `R-REVIEW-12` | `receipt show` is `unknown_command` |
| `usage-invalid-plan` | `R-REVIEW-9`, `R-REVIEW-12` | A prefix of the plan id is not a plan id in full, so `invalid_value` |
| `usage-by-twice` | `R-REVIEW-9`, `R-REVIEW-12` | `--by` given a second time is `unexpected_argument` |
| `usage-missing-render` | `R-REVIEW-9`, `R-REVIEW-12` | `--by` without any `--render` is `missing_option` |
| `usage-missing-value` | `R-REVIEW-12` | `--render` with no value after it is `missing_option` |
| `usage-unknown-option` | `R-REVIEW-11`, `R-REVIEW-12` | `--server` is `unknown_option` |
| `usage-render-twice` | `R-REVIEW-11`, `R-REVIEW-12` | The same `--render` value twice is `unexpected_argument` |
| `usage-invalid-name` | `R-REVIEW-10`, `R-REVIEW-12` | `--by Maintainer` is not a name, so `invalid_value` |
| `usage-render-of-other-plan` | `R-REVIEW-10`, `R-REVIEW-12` | A render of another plan than the command line names is `invalid_value` |
| `usage-camera-render` | `R-REVIEW-10`, `R-REVIEW-12`, `R-RNDR-83` | The image of a moved camera, `iso.after.camera.png`, is not a render the note takes, so it is `invalid_value` |
| `noted-rollback` | `R-REVIEW-9`, `R-REVIEW-10`, `R-REVIEW-21`, `R-REVIEW-28`, `R-REVIEW-29`, `R-REVIEW-30` | The rollback of the plan noted with its two `before` images: the record goes to `.ae/reviews/p-fa33de085ac59a25.rollback.json`, and a record of the plan for an apply stays as it was |
| `usage-rollback-other-image` | `R-REVIEW-10`, `R-REVIEW-12` | With `--rollback`, a render whose image is not `before` is `invalid_value` |
| `usage-rollback-twice` | `R-REVIEW-11`, `R-REVIEW-12` | `--rollback` given a second time is `unexpected_argument` |
| `usage-rollback-first` | `R-REVIEW-12` | `--rollback` where the plan id is due is `missing_option` |
