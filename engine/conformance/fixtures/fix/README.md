# Fix fixtures

These conformance fixtures cover `ae fix`. A case is a run of `ae` in a site, laid out as the cases of `engine/conformance/fixtures/fmt` are, with the element kinds the site is bound against. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `command.txt` | The arguments after `ae`, one per line |
| `kinds.txt` | The components the site's lock holds and the element kinds they register, for a run that binds the site |
| `libraries.txt` | When present, the libraries the site's lock holds: one line per library, its id, its digest and the components its `uses` lists. Its files are under `site/.ae/libraries/<digest>/` |
| `site/` | The working directory before the run; left out when the command does not read it |
| `after/` | The files the run writes, with their bytes after the run; absent when it writes none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |

`kinds.txt` stands for the site's `ae.lock` and the components it names, and its lines are those of `engine/conformance/fixtures/tuned-syntax/README.md`. A conformance run writes a lock that holds a test component registering those kinds, except in a case whose `site/` holds an `ae.lock` of its own.

The ten cases whose names start with `today-` are the files of the maintainers' comparison of today's syntax with tuned syntax: each `site/` holds a file as a site writes it today, and its `after/` the same file in tuned syntax. Fragments 5 and 9 of the comparison are each wrapped in a `bridge_type` block.

A conformance test in `cli` runs every case in a copy of `site/`. The `fixFixtures` task checks each case with a model of its own, independent of every implementation, and runs the model again on the files a case writes to see that it applies no fix and writes no file. The model applies a finding's fix only when `findings.json` marks the fix of its code and cause mechanical, and offers, as an editor does, a rename for a member spelled one edit from exactly one declared member, which the catalog does not list. It binds a library's files with the site's and models only a library that uses the components the site uses.

## Cases

| Case | Requirements |
|---|---|
| `findings-left` | `R-FIX-5`, `R-FIX-7` |
| `help-fix` | `R-FIX-12` |
| `help-root` | `R-FIX-12` |
| `json` | `R-FIX-1`, `R-FIX-10` |
| `json-refused-syntax` | `R-FIX-3`, `R-FIX-10` |
| `library-left` | `R-FIX-5`, `R-FIX-8` |
| `lock-not-a-value` | `R-FIX-4` |
| `misspelled-member` | `R-FIX-7` |
| `quoted-words` | `R-FIX-1`, `R-FIX-5`, `R-FIX-8`, `R-FIX-9`, `R-FIX-11` |
| `second-run` | `R-FIX-9`, `R-FIX-11` |
| `syntax-finding-writes-nothing` | `R-FIX-3`, `R-FIX-11` |
| `today-1` | `R-FIX-8` |
| `today-2` | `R-FIX-5`, `R-FIX-8` |
| `today-3` | `R-FIX-9` |
| `today-4` | `R-FIX-5`, `R-FIX-8` |
| `today-5` | `R-FIX-5`, `R-FIX-8` |
| `today-6` | `R-FIX-5`, `R-FIX-8` |
| `today-7` | `R-FIX-5`, `R-FIX-8` |
| `today-8` | `R-FIX-5`, `R-FIX-8` |
| `today-9` | `R-FIX-8` |
| `today-10` | `R-FIX-9` |
| `usage-unexpected-argument` | `R-FIX-2` |
| `usage-unknown-option` | `R-FIX-2` |
| `uses-word` | `R-FIX-5`, `R-FIX-6` |
