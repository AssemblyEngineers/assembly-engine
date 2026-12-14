# Render fixtures

Behavior fixtures for `ae render`, which draws one view of a plan of the site in the working
directory as one image kind and records it in the plan's `renders/` as
the render settings require. They show the command line, the event stream, the finding lines,
the exit status and the files a run leaves. The files of `renders/` and the rules they keep are the
business of the renders fixtures in `engine/conformance/fixtures/renders`; the cases here are the
commands around them. Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

The cases do not state the bytes of an image. They depend on the platform's zlib, and
on how a cell is drawn, which changes when the models of the asset archive are read. A case that
writes an image lists it in `created.txt`, and the test checks that it is there.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `base.txt` | The path under `engine/conformance/fixtures` of the site to start from; absent for the `plan-directory/one-box` site |
| `delete.txt` | Paths of the starting site to remove before the run, one per line; absent when none is removed |
| `site/` | Files laid over the starting site; absent when the starting site is enough |
| `after/` | Files that must exist after the run with these bytes, over the starting files; absent when the run changes none |
| `created.txt` | Paths of files the run creates, whose bytes are not stated; absent when it creates none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test in `cli` runs every case in a temporary site that starts with the files of the
base site and the renders fixtures' asset archive as `assets.zip`. After the run, the site must
hold exactly the starting files, the files of `after/` and the files of `created.txt`.

## Shapes

A stream is `started`, then exactly one of `finished`, `refused` or `failed`. A render fires no
progress, since it makes one image.

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`render`), `image`, `plan_id` and `view`, as the command line gave them |
| `finished` | `findings`, empty when the image was written and holding the finding of the failed view otherwise, and `path` (the image relative to the site) when it was written |

Without `--json`, a render that wrote its image prints `rendered: <path>`. A failed view prints its
finding line and writes no image; it is no refusal, so it exits 0.

## Cases

| Case | What it shows |
|---|---|
| `rendered-text` | The one-box plan's `top` view as the `after` image: `renders.json` and the image are created and the path is printed |
| `rendered-json` | The same as a JSON event stream, with the options in another order, for the `iso` view of the `change` image |
| `rendered-adopted` | The `adopt-all-in-place` plan of the plan directory fixtures, whose four cells are all `confirm` cells, is framed by them and its `top` view rendered as the `change` image, not failed as a plan without cells |
| `failed-no-cells` | A plan without cells has no frame: `AE7001` `no_cells`, exit 0, no image, and the failed entry in `renders.json` |
| `failed-no-cells-json` | The same as a JSON event stream |
| `rendered-view` | The plan of `plan-directory/views` drawn from its declared view `hall` as the `after` image, named by the view's name (`R-RNDR-71`) |
| `refused-unknown-plan` | A plan id with no directory is `AE5006` `unknown` |
| `refused-unknown-view` | A view that is a `Name` but not `top`, `iso` or a view the plan declares is `AE7002` `unknown_view`, and the site is left as it was (`R-RNDR-4`, `R-RNDR-71`) |
| `refused-unknown-view-no-snapshot` | The same unknown view in a plan whose stored snapshot is missing is `AE7002` `unknown_view`, not `AE8003`: the view is checked once the plan is read and before the snapshot is (`R-RNDR-4`) |
| `refused-unknown-snapshot` | A plan whose stored snapshot is missing is `AE8003` `unknown`, naming the digest |
| `refused-assets-missing` | An archive path with no file is `AE7003` `missing` |
| `refused-assets-not-a-zip` | A file that is not a zip file is `AE7003` `not_a_zip` |
| `render-without-jar` | The plan of the report fixtures' shelf `solo`, which has two report files, rendered in a site that no longer holds the jar of the component that wrote them: the render reads the files as data, loads no contributor and draws the plan (`R-LOWER-341`, `R-LOWER-342`). The plan is `reports/planned/site` there |
| `reader-bad-name` | The same plan with a file `reports/shelf.json`, whose name is not two names and `.json`: `AE5006` `invalid_reports` (`R-PLAN-360`, `R-PLAN-370`) |
| `reader-noncanonical` | The same plan with a report file that is an object but not in canonical form: `AE5006` `invalid_reports`, not `wrong_files` (`R-PLAN-361`, `R-PLAN-370`) |
| `usage-missing-option` | A render without its `--image` |
| `usage-repeated-option` | An option written twice |
| `usage-invalid-view` | A view that is not a `Name` of `language.ebnf` (`R-RNDR-1`) |
| `usage-invalid-image` | An image that is not `change`, `before` or `after` |
| `usage-plan-prefix` | A plan id that is not written in full |
| `usage-unknown-option` | An option the command does not take |
