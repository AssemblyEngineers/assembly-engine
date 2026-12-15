# Explain fixtures

These conformance fixtures cover `ae explain`, which
prints the catalog entry of one finding code. They show the event stream, the finding lines, the
text layout and the exit status of each run. Every file here is exact bytes, so `.gitattributes`
turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json` that prints findings, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

From `engine/`, run `./gradlew :cli:conformance --tests '*ExplainConformanceTest'`.
The test runs every case twice. One run is in an empty directory, which must
still be empty after the run. The other is in a directory that holds files an explain must neither
read nor change: a `findings.json`, another at `org/assemblyengine/cli/findings.json`, a `site.ae`
that does not parse, an `ae.lock` that names a component that does not exist and a `servers.json`
that names a server that does not exist. That run must print what the case holds, leave those files
byte for byte as they were, and open no connection to any address, which the test sees through a
proxy selector that records every route a connection asks for. To verify the expected entry,
compare the case's output with the named entry in `contracts/findings.json`. For a refusal
or usage error, compare the finding with the corresponding catalog template.

Run `./gradlew :cli:test --tests '*CatalogTest'` to compare the bundled and checked-in
catalogs byte for byte (`R-EXPLAIN-4`). The same test class checks engine faults when
the bundled catalog is missing or malformed. In the decoy run, `site.ae`, `ae.lock`
and `findings.json` make use of the local site or catalog detectable through its effect
on the result (`R-EXPLAIN-5`).

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `text-downgradable` | `R-EXPLAIN-1`, `R-EXPLAIN-4`, `R-EXPLAIN-5`, `R-EXPLAIN-6`, `R-EXPLAIN-12`, `R-EXPLAIN-14` | The entry of a downgradable code with one cause, the same in an empty directory and among the decoy files |
| `text-several-causes` | `R-EXPLAIN-6`, `R-EXPLAIN-12` | An entry with three causes and an example with an empty line |
| `json-several-causes` | `R-EXPLAIN-6`, `R-EXPLAIN-8`, `R-EXPLAIN-9`, `R-EXPLAIN-10` | The same entry as an event stream, with the example's line feeds escaped |
| `json-downgradable` | `R-EXPLAIN-10`, `R-EXPLAIN-14` | `downgradable` as the boolean `true` |
| `refused-text` | `R-EXPLAIN-7`, `R-EXPLAIN-13`, `R-EXPLAIN-14` | A code of the form with no entry: `AE8013` `unknown`, exit 1 |
| `refused-json` | `R-EXPLAIN-7`, `R-EXPLAIN-8`, `R-EXPLAIN-9`, `R-EXPLAIN-11`, `R-EXPLAIN-14` | The same refusal as an event stream, the finding named by the code |
| `usage-missing-code` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | No code: `missing_option` |
| `usage-json-missing-code` | `R-EXPLAIN-3` | A usage error with `--json` prints no event |
| `usage-invalid-lowercase` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A lowercase code: `invalid_value` |
| `usage-invalid-stage` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A stage digit of 9: `invalid_value`, not an unknown code |
| `usage-invalid-stage-zero` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A stage digit of 0: `invalid_value` |
| `usage-invalid-length` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | Five digits after `AE`: `invalid_value` |
| `usage-invalid-then-extra` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A first argument that is no code and a second: `invalid_value`, not `unexpected_argument` |
| `usage-component-code` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A code with a component's segment: `invalid_value` |
| `usage-option-first` | `R-EXPLAIN-2`, `R-EXPLAIN-3` | An option where the code goes: `unknown_option` |
| `usage-option-after-code` | `R-EXPLAIN-2`, `R-EXPLAIN-3` | `--json` after the command word: `unknown_option` |
| `usage-second-argument` | `R-EXPLAIN-1`, `R-EXPLAIN-3` | A second code: `unexpected_argument` |
| `usage-json-help` | `R-EXPLAIN-3`, `R-HELP-3` | With `--json`, `--help` is `unknown_option` |
| `help-explain` | `R-HELP-1`, `R-HELP-2` | `explain --help` prints its help on standard output and exits 0 |
| `help-after-code` | `R-HELP-1`, `R-HELP-2` | `explain AE8002 --help` prints the same help and exits 0, not `unexpected_argument` |
