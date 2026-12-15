# Solve stale elements cases

The cases of `ae solve --stale`. Each directory is one case.
From `engine/`, run `./gradlew :cli:conformance --tests '*SolveStaleConformanceTest'`.
The test compares the command's offers with an independent acceptance client and checks
the recorded findings, events and text. A second run checks that the settled site is unchanged.

## The fixture component

The cases use one fixture component, `test.chain`, whose kinds are test kinds. Its solver `lay`
lists the kinds a case's `site.txt` gives it. Its lowerer of a kind with a `SOLVED` member compares
the digests the payload records with the digests it reads, and refuses with `stale_solution` when
they differ and with `missing_solution` when the solved file is absent. The conformance
test installs the fixture component in the temporary site.

## Layout of a case

| File | Holds |
|---|---|
| `case.txt` | What the case shows and the requirements it verifies |
| `design.ae` | The site's design in tuned syntax, which is its own canonical form, the one design file of the site, at its root under that name beside the site file `site.ae`. A finding of a lowering is placed in it, at the element's name, as a single solve places it. A finding of binding is placed at the whole site file `site.ae`, with no line or column |
| `kinds.txt` | The kinds: `kind <name>`, then its `member <name> <type> required\|optional` lines, a `read <member> digest` line for each digest read, and `solved <member>` for its `SOLVED` member. The types are `INTEGER`, `ELEMENT` and `ELEMENTS` |
| `site.txt` | `solver <component> <solver> <kind>...` for each solver of a component the site uses, `accepted <element>` for each solved file present, `locked <element>` for an element in a locked library, `incomplete` for a capture that lacks material, `outcome <element> stopped\|failed\|cancelled` for a job that does not end `done`, `interrupt <element>` for an interruption delivered while no job runs, before the job of the element would start, `interrupt after <element>` for an interruption delivered after the job of the last element in solve order ends, so no job would start after it, `modified <element>` for a solved file changed before acceptance, `spelling <path>` for a `data/stores` at the site root spelled `<path>` when the compile runs, which binding refuses with `AE2343` naming the first misspelled directory from the site root, `<data> must be spelled data` for a misspelled `data` and `data/<stores> must be spelled data/stores` otherwise, `misplaced <component>` for an entry at `.ae/stores/<component>`, `owner <component> <name>` for each owner directory of the component's store, and `stages <element> <path>` for each store file the job of the element stages |
| `plan.txt` | The compile's findings of lowering: code, cause, element and standing (`pending` or `error`). Empty when binding refuses the site, since nothing is then lowered |
| `run.txt` | The run, one line for each thing it does, in order, below |
| `findings.txt` | The run's refusal findings, code, cause and name, without their places, when it refuses |
| `again.txt` | A second run once the review set is accepted |
| `events.jsonl` | The `--json` events of the run, for some cases |
| `stdout.txt` | Standard output without `--json`, for some cases that give `events.jsonl`, whose job ids it names |
| `usage.txt`, `help.txt` | Command lines and the command help, in the `command-line` case |

The lines of `run.txt`:

| Line | Means |
|---|---|
| `writes .ae/jobs/serve-1` | The run allocates its ownership file, before its first job |
| `job <element> <component> <solver>` | A job starts for the element |
| `capture <element>.<member> proposal\|accepted\|absent` | The job captures that solved file as the proposal of an earlier job of the run, as the accepted file or as absent; one line for each element the job's element names whose kind has a `SOLVED` member, in code point order |
| `capture data/stores/<component>/<path> proposal <element>` | The job captures that store file as the job of the element, the latest earlier job of the run with the same component that staged it, left it; one line for each such file, in code point order, after the solved files |
| `outcome <element> done\|stopped\|failed\|cancelled` | How the job ends |
| `saves <element>` | The job's `result.json` is saved, with `review.json` once every job is done |
| `removes <element>` | The job's directory is removed |
| `review <element>...` | The review set, in solve order |
| `accept <element>...` | Accepting the set replaces the solved file of every element of it |
| `accept refused <reason> <element>` | Accepting the set is refused at that element's offer, and nothing is replaced |
| `commits data/stores/<component>/<path> <element>` | Accepting the set writes that store file once, with the bytes the last job in solve order that staged it, the job of the element, staged; one line for each such file, in code point order |
| `exit <status>` | The run's status |

## Cases

| Case | Requirements |
|---|---|
| `absent` | `R-SOLVE-26`, `R-SOLVE-29`, `R-SOLVE-30` |
| `accept-refused` | `R-SOLVE-33` |
| `ambiguous` | `R-SOLVE-27` |
| `cancelled` | `R-SOLVE-31`, `R-SOLVE-34` |
| `chain` | `R-SOLVE-23`, `R-SOLVE-26`, `R-SOLVE-28`, `R-SOLVE-29`, `R-SOLVE-30`, `R-SOLVE-32`, `R-SOLVE-33`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `command-line` | `R-SOLVE-20`, `R-SOLVE-21`, `R-SOLVE-22` |
| `cycle` | `R-SOLVE-24`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `error` | `R-SOLVE-23`, `R-SOLVE-25` |
| `failed` | `R-SOLVE-31`, `R-SOLVE-32`, `R-SOLVE-34` |
| `incomplete` | `R-SOLVE-27` |
| `interrupted` | `R-SOLVE-31`, `R-SOLVE-34` |
| `interrupted-compile` | `R-SOLVE-31` |
| `interrupted-last` | `R-SOLVE-31` |
| `interrupted-refused` | `R-SOLVE-27`, `R-SOLVE-31` |
| `locked` | `R-SOLVE-27` |
| `locked-store` | `R-SOLVE-27` |
| `misplaced-spelling` | `R-SOLVE-23`, `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `misplaced-store` | `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `named` | `R-SOLVE-26`, `R-SOLVE-30` |
| `no-solver` | `R-SOLVE-27` |
| `nothing-pending` | `R-SOLVE-28`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `orphan-store` | `R-SOLVE-27` |
| `rows` | `R-SOLVE-27` |
| `stopped` | `R-SOLVE-31`, `R-SOLVE-32`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `store` | `R-SOLVE-30`, `R-SOLVE-33` |
| `store-spelling` | `R-SOLVE-23`, `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-36` |
| `tie` | `R-SOLVE-26`, `R-SOLVE-30`, `R-SOLVE-36` |
| `transitive` | `R-SOLVE-26`, `R-SOLVE-29`, `R-SOLVE-30` |
| `two-components` | `R-SOLVE-30`, `R-SOLVE-33` |
