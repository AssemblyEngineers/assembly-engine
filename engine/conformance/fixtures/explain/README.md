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

A conformance test in `cli` runs every case twice. One run is in an empty directory, which must
still be empty after the run. The other is in a directory that holds files an explain must neither
read nor change: a `findings.json`, another at `org/assemblyengine/cli/findings.json`, a `site.ae`
that does not parse, an `ae.lock` that names a component that does not exist and a `servers.json`
that names a server that does not exist. That run must print what the case holds, leave those files
byte for byte as they were, and open no connection to any address, which the test sees through a
proxy selector that records every route a connection asks for. The catalog every answer is drawn
from is the finding catalog, so a case that prints an entry changes with that entry: the
`explainFixtures` task computes the expected bytes from the catalog and names the case that differs.

The `explainFixtures` task checks each case with a validator of its own, independent of every
implementation. It parses the command line and decides the run: a usage
error, help, an entry or a refusal. It then computes the exact standard output, standard error,
exit status and finding lines from the catalog's message templates. For
help it checks that the output is the usage line of `ae explain` and nothing on standard error,
since the wrapping of help is picocli's. It fails when a case disagrees, when the table and the
directories differ, when a requirement has no case, and when there are no cases.

What the fixtures do not show:

- that the copy of the catalog the tool carries is the file as it was built (`R-EXPLAIN-4` holds
  for every case that prints an entry, since the validator reads the file itself; `CatalogTest`
  compares the copy with the file byte for byte, and the decoy run shows that the answer does not
  come from a `findings.json` in the directory);
- the four parts of `R-EXPLAIN-5` beyond what a run can show. A read of a site or machine file is
  shown only when it would change the answer, which the `site.ae`, `ae.lock` and `findings.json`
  decoys would; a write is shown by the directory being left as it was. Loading extension code is
  shown only through the `ae.lock` and `site.ae` decoys, which name a component that a load would
  fail to find. A request is shown for every kind of connection, since each asks the proxy selector
  for a route;
- a `failed` explain with exit status 3, which no case brings about since the tool carries its
  catalog. `CatalogTest` shows that a catalog that is missing, not JSON, not an object, or has an
  entry that lacks a member raises an engine fault.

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
