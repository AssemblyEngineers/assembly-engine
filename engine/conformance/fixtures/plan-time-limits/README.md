# Plan time limit fixtures

These conformance fixtures cover plan time limits. A case is one run of `ae plan`
with or without `--time-limit`: the command line, the site it starts from and the expected
standard output, standard error, exit status, finding lines and the
plan it writes, or the absence of all of them when the limit runs out. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory but `base` is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `command.txt` | The arguments after `ae`, one per line |
| `base.txt` | The path under `engine/conformance/fixtures` of the site to start from; absent for a case that reads no site, which is a usage error or help |
| `site/` | Files laid over the base site before the run; absent when the base is enough |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json` that prints findings, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |
| `planned.txt` | The plan directory the run writes, relative to the site; absent when the run writes no plan |
| `same-as.txt` | The case that has the same command line without `--time-limit` and its value; present exactly in a case with a limit that the run beats |

From `engine/`, run `./gradlew :cli:conformance --tests '*PlanTimeLimitsConformanceTest'`.
The test runs every case in a copy of its site and expects every file outside
`.ae/plans/` but `.ae/protections.json` to be unchanged, the plan directory in `planned.txt` to be
the only one written, and `.ae/protections.json` to be the base site's or the case's own unless the
run writes a plan. A case that times out writes nothing at all: its site must be as it began, and
its `site/.ae/protections.json` is one that a published plan would have replaced. The test compares
the directories of the copy as well as its files, before and after the run, because
`R-TLIMIT-6` forbids creating a directory: a timed-out run that leaves an empty `.ae/plans/` or an
empty scratch directory fails the case. The copy of a site that holds `.ae/snapshots/` holds the
snapshot store's three empty lock files too, as a store a fetch made does
so the lock a run takes creates no file there,
whether or not the limit ends it.

A case that times out ends the process it runs in, so a conformance test runs each case as a
process of its own with a timeout of the test's own to bound the wait, and does not call `Ae.run`
inside the test's JVM as the other CLI conformance tests do. In that JVM a correct timer ends the
whole test run, and a lowerer that never returns is never left. The cases that do not time out may
run either way.

A case with `same-as.txt` holds the output files of the case it names, byte for byte, and the same
`site/`, so the comparison of `R-TLIMIT-8` can be read from the files alone.

Run `./gradlew :cli:test --tests '*PlanTimeLimitTest'` to check the in-process decision
boundary. It verifies that a run decides before writing or printing and that a failure
also decides before leaving the command.

## The base site

`base/site/` is a site directory:

- `site.ae`, a site `yard` that uses `fixture.timelimit`, with bounds from [0, -1, 0] to
  [15, 15, 15];
- `ae.lock`, which locks the component `fixture.timelimit` alone, and its jar at
  `.ae/components/<digest>.jar`;
- the stored snapshot `bda5...` and the stored registry dump `505d...` of the extension rule
  fixtures, at `.ae/snapshots/` and `.ae/registry/`;
- `.ae/protections.json`, which holds no protection.

`base/sources/fixture.timelimit/` is the Java source of the classes in the jar, which no plan
reads. The jar is stored entries `component.json`, then `Entry`, `Kind` and `Spin` of the package
`fixture.timelimit`, each dated 1980-01-01 00:00 and each class the output of
`javac --release 25 -g:none` compiled against the classes of `org.assemblyengine.extension.api`.
`fixtureJars` builds the jar from those sources for the tests. The component's
`component.json` has the API level `0.5.1`.

The component registers one role, `body`, and two element kinds, each with the one member `at`, a
box:

| Kind | What its lowerer does |
|---|---|
| `slab` | Sets the box to `minecraft:stone` and returns |
| `spin` | Loops and never returns, so a plan of a design with a `spin` element ends only when the process does |

A case that holds a `spin` element in its `site/` must carry a limit, or its run would not end.

Two kinds of case start elsewhere to reach an ending the base site cannot give:

- The `fault-json` cases name `rules/base/site` as their base and lay over it the `bomb.ae` of the
  `plan/rule-throws` case, a design whose rule throws an `IllegalStateException`, so the run ends in
  an engine fault with exit status 3.
- The `io-failure-json` cases lay over the base site a directory where a stored snapshot belongs,
  `.ae/snapshots/aaaa...a.json/entry.txt`, as the `check/failed-snapshot-unreadable` case does. A
  file of the overlay cannot turn a file of the base into a directory, so the prefix `aaaa` names a
  snapshot the base site does not have, and reading it fails with exit status 4.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `without-limit` | `R-TLIMIT-8` | A plan of one slab, made with no limit, is written and its path printed |
| `without-limit-json` | `R-TLIMIT-8` | The same plan as a JSON event stream |
| `within-limit-seconds` | `R-TLIMIT-7`, `R-TLIMIT-8` | A limit of 90s that the run beats: the output, the plan and the plan id of `without-limit` |
| `within-limit-hours` | `R-TLIMIT-2`, `R-TLIMIT-8` | 24h, the longest limit, written before the other options: the run of `without-limit` |
| `within-limit-json` | `R-TLIMIT-8` | A limit of 5m with `--json`: the stream of `without-limit-json` |
| `refused-without-limit` | `R-TLIMIT-8` | A syntax finding refuses the run and nothing is written |
| `refused-within-limit` | `R-TLIMIT-7`, `R-TLIMIT-8` | The same refusal under a limit of 1h that has not run out: the run of `refused-without-limit` |
| `refused-json-without-limit` | `R-TLIMIT-8` | The refusal as a JSON stream: the started event, then the refused event, exit status 1 |
| `refused-json-within-limit` | `R-TLIMIT-7`, `R-TLIMIT-8` | The same stream under a limit of 1h: the held-back started event is printed, and the bytes are those of `refused-json-without-limit` |
| `fault-json-without-limit` | `R-TLIMIT-8` | A rule that throws ends the run in an engine fault: the started event, then the failed event, exit status 3 |
| `fault-json-within-limit` | `R-TLIMIT-7`, `R-TLIMIT-8` | The same fault under a limit of 1h: the bytes of `fault-json-without-limit`, the started event included |
| `io-failure-json-without-limit` | `R-TLIMIT-8` | A stored snapshot that is a directory ends the run in an I/O failure: the started event, then the failed event, exit status 4 |
| `io-failure-json-within-limit` | `R-TLIMIT-7`, `R-TLIMIT-8` | The same I/O failure under a limit of 1h: the bytes of `io-failure-json-without-limit` |
| `staged-without-limit` | `R-TLIMIT-8` | A plan made with `--stage 100` and no limit: one stage, and a plan id that names its `stages.json` |
| `staged-within-limit` | `R-TLIMIT-7`, `R-TLIMIT-8` | The same staged plan under a limit of 10m, written between the sources: the run of `staged-without-limit` |
| `timed-out` | `R-TLIMIT-4`, `R-TLIMIT-5`, `R-TLIMIT-6`, `R-TLIMIT-9` | A `spin` element under a limit of 1s: exit status 5, no output, and a site as it began |
| `timed-out-json` | `R-TLIMIT-4`, `R-TLIMIT-5`, `R-TLIMIT-6`, `R-TLIMIT-9` | The same with `--json`: not even the started event is printed |
| `usage-no-value` | `R-TLIMIT-1`, `R-TLIMIT-3` | `--time-limit` with no value is `AE1003` `missing_option` |
| `usage-twice` | `R-TLIMIT-1`, `R-TLIMIT-3` | `--time-limit` twice is `AE1003` `unexpected_argument` |
| `usage-twice-no-value` | `R-TLIMIT-1`, `R-TLIMIT-3` | `--time-limit 1m --time-limit` is `unexpected_argument` too, though the second has no value |
| `usage-no-unit` | `R-TLIMIT-2`, `R-TLIMIT-3` | `30` has no unit: `AE1003` `invalid_value` |
| `usage-unknown-unit` | `R-TLIMIT-2`, `R-TLIMIT-3` | `500ms` has a unit the table lacks |
| `usage-uppercase-unit` | `R-TLIMIT-2`, `R-TLIMIT-3` | `5S` writes the unit in capitals |
| `usage-zero` | `R-TLIMIT-2`, `R-TLIMIT-3` | `0s` is below the shortest limit |
| `usage-leading-zero` | `R-TLIMIT-2`, `R-TLIMIT-3` | `01s` has a leading zero |
| `usage-fraction` | `R-TLIMIT-2`, `R-TLIMIT-3` | `1.5s` is not a whole number |
| `usage-negative` | `R-TLIMIT-2`, `R-TLIMIT-3` | `-5s` has a sign |
| `usage-plus-sign` | `R-TLIMIT-2`, `R-TLIMIT-3` | `+5s` has a sign the range would not refuse |
| `usage-non-ascii-digit` | `R-TLIMIT-2`, `R-TLIMIT-3` | `١s` is written in a digit outside 0 to 9 |
| `usage-too-large` | `R-TLIMIT-2`, `R-TLIMIT-3` | `86401s` is above the longest limit |
| `usage-too-large-hours` | `R-TLIMIT-2`, `R-TLIMIT-3` | `25h` is above it too, whatever the unit |
| `usage-too-large-minutes` | `R-TLIMIT-2`, `R-TLIMIT-3` | `1441m` is one minute above the longest limit |
| `usage-overflow-hours` | `R-TLIMIT-2`, `R-TLIMIT-3` | `1193047h` is above 24h, though its seconds wrap in 32 bits to 1904 |
| `usage-overflow-minutes` | `R-TLIMIT-2`, `R-TLIMIT-3` | `71582789m` is above 1440m, though its seconds wrap in 32 bits to 44 |
| `usage-help-as-value` | `R-TLIMIT-2`, `R-TLIMIT-3`, `R-HELP-1` | `--time-limit --help` is `invalid_value`: `--help` is the option's value, not a request for help |
| `usage-json` | `R-TLIMIT-2`, `R-TLIMIT-3` | A usage error with `--json` prints the line on standard error and no event |
| `help-plan` | `R-TLIMIT-10`, `R-HELP-1`, `R-HELP-2` | `ae plan --help` lists `--time-limit <duration>` and what it does |
