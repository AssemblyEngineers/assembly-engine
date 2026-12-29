# Solve stale elements cases

The cases of `ae solve --stale`. Each directory is one case.
From `engine/`, run `./gradlew :cli:conformance --tests '*SolveStaleConformanceTest'`.
The test compares the command's offers with an independent acceptance client and checks
the recorded findings, events and text. A second run checks that the settled site is unchanged.

A run without `--snapshot` and `--registry` lowers nothing, so it cannot tell what waits for a
solve. Its events and its status are those of an empty review set. Without `--json`, on a site
with elements whose kind has solved data, it says that it cannot tell, names both options and
lists those elements, in place of `nothing to solve`.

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
| `kinds.txt` | The kinds: `kind <name>`, then its `member <name> <type> required\|optional` lines, a `read <member> digest` line for each digest read, `solved <member>` for its `SOLVED` member, and `hangs` for a kind whose lowerer sets one cell and states a span over it, or `hangs nowhere` when the span is over the cell beside it, which the element does not set. A `sets <x> <y> <z> <block>` line of a kind with one `SOLVED` member is a cell that its lowerer sets to the `minecraft` block once the solved file is current, and `<property>=<value>` after it gives the block that property. The types are `INTEGER`, `ELEMENT` and `ELEMENTS` |
| `world.json` | The stored snapshot of a case whose world holds built blocks, in place of the common one, which holds one stone on the lowest layer |
| `site.txt` | `solver <component> <solver> <kind>...` for each solver of a component the site uses, `accepted <element>` for each solved file present, `locked <element>` for an element in a locked library, `incomplete` for a capture that lacks material, `outcome <element> stopped\|failed\|cancelled` for a job that does not end `done`, `interrupt <element>` for an interruption delivered while no job runs, before the job of the element would start, `interrupt after <element>` for an interruption delivered after the job of the last element in solve order ends, so no job would start after it, `dimension <id>` for a site of another dimension than its stored snapshot, `registry <path>` for a dump among the fixtures that is stored in place of the common one, `vanilla` for a site that locks the vanilla block pack and stores its registry dump, `modified <element>` for a solved file changed before acceptance, `spelling <path>` for a `data/stores` at the site root spelled `<path>` when the compile runs, which binding refuses with `AE2343` naming the first misspelled directory from the site root, `<data> must be spelled data` for a misspelled `data` and `data/<stores> must be spelled data/stores` otherwise, `misplaced <component>` for an entry at `.ae/stores/<component>`, `owner <component> <name>` for each owner directory of the component's store, and `stages <element> <path>` for each store file the job of the element stages |
| `plan.txt` | The compile's findings of lowering: code, cause, element and standing (`pending` or `error`). Empty when binding refuses the site or the compile otherwise stops before it lowers, since nothing is then lowered. A finding placed at a whole file is not listed, and neither is one that names nothing, as one of a `cells` block's box does |
| `run.txt` | The run, one line for each thing it does, in order, below |
| `findings.txt` | The run's refusal findings, code, cause and name, without their places, when it refuses. The name of a finding that names nothing is `-` |
| `again.txt` | A second run once the review set is accepted |
| `planned.txt` | What `ae plan` writes once the review set is accepted, for some cases: `clear` or `blocked` for the plan, then each of its findings as `findings.txt` writes them |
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

## An ambiguous solver

`R-SOLVE-37`. An `ambiguous_solver` finding has `steps`. A step has a `text` and, as its
`example`, a command that runs one solver on one element alone:
`ae solve <element> --component <id> --solver <name> --snapshot <digest> --registry <digest>`, with
the digests of the stored files the compile read, in full. The steps begin with one for each
element that the run had picked a solver for before it reached the ambiguous one, in the order of
the run, with that solver and the text `Solve <element> with <solver> of <component> first.` Each
of them is run, and its result accepted, before the next. Then comes one step for each solver that
lists the ambiguous element's kind, in code point order of component id and then of solver name,
with the text `Solve <element> with <solver> of <component>.`, of which one is run. Without
`--json` a run prints each command after the finding, on a line of its own that begins with
`step: `. `ae/job/pending` gives the same steps. An ambiguous element of a locked library has no
steps at all, since `ae solve` refuses it. The `ambiguous` and `ambiguous-after-pending` cases pin
the steps in `events.jsonl` and `stdout.txt`, and `ambiguous-locked` that there are none.

## Listing a run before it starts

`ae/job/pending` is a request of `ae serve`. It answers what `ae solve --stale` would do at the
retained snapshot, so that a client can show it before anything runs. Its result has the schema
[`serve-pending-solves.schema.json`](../../../../contracts/schemas/serve-pending-solves.schema.json).

`R-PENDING-1`. The params are an object with an optional member `snapshot`, a string, or are
omitted. Any other params give `Invalid params`. The guards that follow are those of `ae/job/start`,
in its order and with its answers: a compile stopped at its time limit, a `snapshot` that is not the
retained one, no retained snapshot, and a retained snapshot whose capture lacks what a solver reads.
The last of these gives the answer of a start only when the compile lowered the site and none of its
findings stops a run. Otherwise the answer is a result with `pending` null and `refused` as
`R-PENDING-4` says.

`R-PENDING-2`. `pending` holds each element that a run would start a job for, in the order the run
would start them, by the rules of the run. An element that waits only on another one is among them,
since the compile reports it as pending. An element that is current now and that a proposal of the
run could make stale is not, since a run solves what one compile found. It is in the answer after
the review set is accepted and the site has compiled again.

`R-PENDING-3`. An entry gives the element's name and kind and the first finding of the compile, in
the compile's order, that makes it pending. It gives `component` and `solver` when exactly one
solver of the used components lists the kind, and neither otherwise.

`R-PENDING-4`. `refused` holds the findings a run would refuse with before its first job, the same
ones in the same order but without their `cells`, and is empty when the run would start. `cancelled` is never among them, and
neither is `incomplete_capture`, since the guards of the request answer such a capture.
`pending` keeps its entries when the run would refuse, so that a client can show what is waiting
beside the reason nothing can run. It is empty when the digest reads of the site have a loop, since
the elements then have no order. A site with an error that stops its compile before it lowers, such
as a `cells` block outside the bounds, a view outside the bounds or overlapping protections, has the
findings of that run in `refused` and `pending` null.

`R-PENDING-5`. When the session does not have both stored files selected, a compile binds the site
and lowers nothing, so what is pending is not known. `pending` is then null, and `refused` holds the
findings a run of the same selection would refuse with. An empty `refused` beside a null `pending`
does not mean that a run would solve anything, since a run that lowers nothing finds nothing to
solve. The same holds when a compile stops before it lowers, as it does for a snapshot of another
dimension.

`R-PENDING-6`. The answer is of the retained snapshot, the text of open buffers included, and
`snapshot` names it. A run reads the saved site, so a client saves its buffers first. A later
compile that does not bind leaves the retained snapshot as it was, and its findings reach the client
as diagnostics and not here.

`R-PENDING-7`. The request starts no job, allocates no ownership file and leaves every file of the
site as it was. It checks the solver stores as a run does, which only reads them. Requests at one
snapshot, with the same stored files selected and no file of the site changed between them, give the
same bytes. A `snapshot` covers the content of each selected file that could be read, so selecting a
file that does not exist can change the answer and not the `snapshot`. When a file of the
site or of a solver store cannot be read, the answer is the error -32803 `Listing failed` with
`data.reason` `io`, and a job that is running goes on.

Each case with a `design.ae` holds `pending.txt`, the answer for the site as the run of the case
would find it. A line `<element> <kind> <component> <solver> <code> <cause>` is an entry, with `-`
for a component and a solver that are absent. A case whose site does not bind, and `incomplete`, hold
the one line `content_modified`, the answer when no snapshot is retained and when the capture lacks
material. The one line `null` is a null `pending`, and an empty file is an empty `pending`.
`refused` is `findings.txt` where the run refuses
before its first job for a reason other than an interruption, and empty in every other case. The
entries of a case whose run ends with status 0 are the elements of the `job` lines of its `run.txt`.

The command line has no option for this. A run prints each element as its job starts.

## Cases

| Case | Requirements |
|---|---|
| `absent` | `R-SOLVE-26`, `R-SOLVE-29`, `R-SOLVE-30` |
| `accept-refused` | `R-SOLVE-33` |
| `ambiguous` | `R-SOLVE-27`, `R-SOLVE-37` |
| `ambiguous-after-pending` | `R-SOLVE-27`, `R-SOLVE-37` |
| `ambiguous-locked` | `R-SOLVE-27`, `R-SOLVE-37` |
| `cancelled` | `R-SOLVE-31`, `R-SOLVE-34` |
| `chain` | `R-SOLVE-23`, `R-SOLVE-26`, `R-SOLVE-28`, `R-SOLVE-29`, `R-SOLVE-30`, `R-SOLVE-32`, `R-SOLVE-33`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `command-line` | `R-SOLVE-20`, `R-SOLVE-21`, `R-SOLVE-22` |
| `cycle` | `R-SOLVE-24`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `error` | `R-SOLVE-23`, `R-SOLVE-25` |
| `failed` | `R-SOLVE-31`, `R-SOLVE-32`, `R-SOLVE-34` |
| `floating` | `R-SOLVEADMIT-7` |
| `floating-block` | `R-SOLVEADMIT-7` |
| `incomplete` | `R-SOLVE-27` |
| `interrupted` | `R-SOLVE-31`, `R-SOLVE-34` |
| `interrupted-compile` | `R-SOLVE-31` |
| `interrupted-last` | `R-SOLVE-31` |
| `interrupted-refused` | `R-SOLVE-27`, `R-SOLVE-31` |
| `lantern` | `R-SOLVEADMIT-7` |
| `locked` | `R-SOLVE-27` |
| `locked-store` | `R-SOLVE-27` |
| `misplaced-spelling` | `R-SOLVE-23`, `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `misplaced-store` | `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `named` | `R-SOLVE-26`, `R-SOLVE-30` |
| `no-solver` | `R-SOLVE-27` |
| `nothing-pending` | `R-SOLVE-28`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `orphan-store` | `R-SOLVE-27` |
| `other-dimension` | `R-SOLVE-23`, `R-SOLVE-25` |
| `outside-bounds` | `R-SOLVE-23`, `R-SOLVE-25` |
| `rows` | `R-SOLVE-27` |
| `stopped` | `R-SOLVE-31`, `R-SOLVE-32`, `R-SOLVE-34`, `R-SOLVE-35`, `R-SOLVE-36` |
| `store` | `R-SOLVE-30`, `R-SOLVE-33` |
| `store-spelling` | `R-SOLVE-23`, `R-SOLVE-27`, `R-SOLVE-34`, `R-SOLVE-36` |
| `tie` | `R-SOLVE-26`, `R-SOLVE-30`, `R-SOLVE-36` |
| `transitive` | `R-SOLVE-26`, `R-SOLVE-29`, `R-SOLVE-30` |
| `two-components` | `R-SOLVE-30`, `R-SOLVE-33` |
| `uncarried` | `R-SOLVEADMIT-6` |
| `uncarried-error` | `R-SOLVE-25`, `R-SOLVEADMIT-6` |
| `wall-post` | `R-SOLVEADMIT-7` |
