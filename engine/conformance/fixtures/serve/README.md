# `ae serve` fixtures

These conformance fixtures cover `ae serve`. Cases include session transcripts, traces through
the queues and processes, transfer and scene request rows, handle constraints, and help text.
Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Run the checks

Run the packaged command replay and the independent model tests from `engine/`.

```sh
./gradlew :serve:conformance --tests '*ServeRuntimeConformanceTest'
./gradlew :build-logic:test --tests '*ServeReferenceReplayTest'
./gradlew :cli:conformance --tests '*SettingsProtectionsConformanceTest'
```

The packaged replay runs the supported sessions and the help cases, with additional tests
for restart, shutdown, checkpoints and worker behavior. The reference tests check selected
refusal and edit transcripts and selected queue, compile and restart traces. The settings
test checks protections after an edit binds and needs a solve.

Run the row replays from the same directory.

```sh
./gradlew :cli:conformance --tests '*SceneTilesConformanceTest.retainedSceneAvailability'
./gradlew :build-logic:test --tests '*ServeTransferReferenceTest'
```

The following tests independently exercise production transfer framing, routing and scene requests.

```sh
./gradlew :serve:test --tests '*ControlTransferTest' --tests '*Router*Test'
./gradlew :cli:test --tests '*ServeCommandTest'
```

## Layout

Every directory is a case, and each holds `case.txt`, which says what the case shows and cites the
requirements it verifies. What else it holds says which kind of case it is:

| Kind | Files | Holds |
|---|---|---|
| Transfer | `transfer.json` | Independent prior and candidate states, bounded transfer events and exact expected state and observations |
| Scene availability | `scene.jsonl` | Requests, retained availability facts and exact responses |
| Solved member facts | `widths.txt` | Design width, answer file input, expected answer state, mesh state and `AE3005` cause, separated by `\|` |
| Trace | `trace.txt` | Events through the reader, the queues, the compile process, the worker and the client, and the states they leave |
| Handles | `handles.txt` | A handle's constraints, a position the client sends and the position the tool is given, one to a line |
| Help | `command.txt`, `exit.txt`, `stdout.txt` | The arguments after `ae`, one to a line, the exit status and the standard output |
| Session | `client.jsonl`, `server.jsonl`, `scenario.json`, `site/`, `kinds.txt` | A session and the declarations its components give |

### Sessions

A session is read as follows: `client.jsonl` and `server.jsonl` hold one
canonical JSON message to a line, `file:///site` stands for the case's site, and `scenario.json`
copies the stored files, the lock and the jars of each `base` before `site/`, then gives the turns.
A turn with `compile: true` waits for the compile of the current inputs before its server lines.
A turn may use the fixture-only `legacyRetained` object with boolean `bindingNumber` and
`authoringDeclarations` members, and an optional boolean `inputsCaptured` member, to omit those
items from the actual retained checkpoint before its client messages. The control requires a
previous successful compile, keeps that checkpoint's real snapshot, sources and versions, and adds
no field to the protocol or stored checkpoint. `inputsCaptured: false` means the captured inputs
are absent; a complete empty captured input set is represented by omitting this member.

A session selects both stored files of its base or neither. With neither, `inputs` is
`{"registry":false,"snapshot":false}` and a compile runs the checks that need no stored file: the
component load, binding and the read test. With both, the compile runs every check, and the site is
one that `ae plan` with the same selectors plans with no finding, so its sessions publish no
diagnostics. A request comes in a turn of its own after the compile it is answered from, and a turn
has no disk change.

The model captures regular data files at each compile and retains the captured paths with the bound
snapshot. Its temporary site preserves symbolic links so data paths through them are refused.

`kinds.txt` states what the components the site uses register, as the model reads it, one line to a
declaration with fields separated by single spaces:

| Line | Holds |
|---|---|
| `component <id>` | Starts a component that the site uses |
| `kind <name>` | An element kind of the latest component |
| `part <name>` | A part kind of the latest component, with the kernel's `on` and `slot` after its declared members |
| `group <name>` | A group of settings of the latest component |
| `member <name> <TYPE> <required\|optional> [<word>...]` | A member of the latest kind or group, its type, whether it is required and, for a `CHOICE`, its words |
| `field <name> <TYPE> [<word>...]` | A field of the latest `RECORDS` member, of a scalar type |

The bases are `plan-determinism/site`, whose jar `fixture.gate` registers the group `corridor` and
the kinds `abutment`, `deck`, `pool` and `tail` with a member of every type, and
`components/settings-declared`, whose jar `fixture.settings` registers the group `transport`, and
`lowering/base/site`, whose jar `fixture.shapes` registers the part kind `bollard`. Each
case's `kinds.txt` states the declarations of those jars that its site uses, so a conformance run
that loads the jars and the model that reads `kinds.txt` answer alike.

The model adds the kernel's presentation to the members of `cells` and to a part's `on` and
`slot`: the label and description `R-SERVE-157` requires, and for `adopt` the label and
description of its word `in_place`. None of these jars declares presentation of its own, so no
other member carries a presentation fact.

The reference replay parses each selected session's design files
of the effective site with `language.ebnf` at each compile barrier, binds each block to `kinds.txt`
and the kernel's block types, and holds a design that does not bind or names an absent data file to
be a problem of the case. A compile with no syntax finding binds, replaces the retained snapshot and
gets the next compile number, whose snapshot identity the model works out as `R-LSP-45` has it, with
the stored files when the session selects them. The model answers `initialize`, `shutdown`,
`ae/workspace/members`, `ae/workspace/settings`, `ae/workspace/print`, and the requests of
`ae/tool/` and `ae/job/`, other than `ae/job/pending`, for a site whose components have no
authoring module, and compares each
server line with its answer exactly, and each result also with its schema. It also answers
`ae/workspace/kit`, `ae/workspace/paint` and `ae/workspace/section` in any turn, by the rules of
the [kit grid fixtures](../kit-grids/README.md): a read of a kit with no finding or with malformed
blocks alone, a paint of any kit, and a section of any kit while no design can be retained, which
is until the first compile or in a session with no stored file. A client line that holds a lone
surrogate while a document is open is a body no reader accepts, after which the model holds
`ae/workspace/print` to be refused until the session ends. A change a client sends
for a document after print offered an edit of it must be one of those edits applied to the text it
was made for. A `textDocument/publishDiagnostics` line is held to its uri, its version, and whether
it has diagnostics, which a document with a syntax finding has and a document published before and
now clean has not. The lines here are the bytes `ae lsp`
sends, and the conformance run compares them.

### Workspace settings

`ae/workspace/settings` accepts omitted params or an object with optional `snapshot`,
`effective`, and `protections` members. `snapshot` is a string. The other two members are
booleans and default to false. Unknown members and values of the wrong type, including null,
give `Invalid params`. A well-formed request for a different retained snapshot gives
`Content modified`. See the [request schema](../../../../contracts/schemas/serve-settings-params.schema.json)
and [result schema](../../../../contracts/schemas/serve-settings.schema.json).

When `protections` is true, the result includes the boxes from all design files if the
current compile has finished, produced the selected binding, and captured the complete
list. A compile with findings can produce that binding and return both `stale: true` and
`protections`. A request waits for a pending compile. If that compile fails to bind,
retained settings carry their original compile number and document versions without
`protections`. The field is also omitted when the capture lacks site constraints.
Boxes are in code point order of protection name. Each box contains only `min` and `max`,
inclusive `[x, y, z]` corners of signed 64-bit integers. An empty array confirms the site has
no protections.

### Pending solves

`ae/job/pending` lists what `ae solve --stale` would solve of the retained snapshot, open buffer
text included, without starting a job or writing a file. It accepts omitted params or an object
with an optional string `snapshot`, and any other params give `Invalid params`. Its guards are
those of `ae/job/start`, in the same order: a compile stopped at its time limit gives
`Compile stopped`, and a snapshot other than the retained one, no retained snapshot, or a
capture that lacks what a solver reads gives `Content modified`, the last only when the compile
lowered the site and none of its findings stops a run. A file that cannot be read gives
`Listing failed`. It does not wait for a running job.

The result holds the `snapshot` it is of, `pending` and `refused`. `pending` has the elements in
the order a run solves them, each with its kind, the first finding that makes it pending and,
when exactly one solver lists its kind, that solver and its component. `refused` has the
findings a run would refuse with before its first job, and is empty when it would refuse nothing.
A finding has no cells. `pending` is null when what is pending is not known, as when the compile
lowered nothing because the session does not have both stored files selected, the snapshot is of
another dimension or an error stops the compile. See the
[result schema](../../../../contracts/schemas/serve-pending-solves.schema.json) and the
[rules for listing a run](../solve-stale/README.md#listing-a-run-before-it-starts).

### Failures of the virtual machine

`R-SERVE-168`. When the Java virtual machine fails on a thread that the compile process or the
worker needs, as it does when memory or the stack runs out, that process does not go on. It writes
one line that names the error to standard error, cut to 1,000 characters, and exits with status 3,
waiting no more than a second for the line to be written. A process that has no memory left at all
may end without the line. `ae serve` takes this as it takes any end of the process by itself: each
request it holds for the process is answered with `-32803`, `Compile stopped` or `Worker stopped`
with the reason `exited`, and the rule for starting another is unchanged. The compile process ends
the same way for any other Java error that ends the publication of a compile, or a compile that no
later change has replaced, such as a failed assertion. Such an error of a replaced compile is dropped
with it. An error that a part of the authoring module throws is reported as the
[authoring cases](../authoring/README.md) have it and does not end the worker.

`R-SERVE-169`. When the virtual machine fails in this way in `ae serve` itself, it writes its line
and exits with status 3 as a child process does. It answers nothing more, so the connection closing
is how the client is told.

### Traces

A line of `trace.txt` is an event, a state the model must be in after the events before it, a
setting, a comment starting with `#`, or blank:

| Line | Means |
|---|---|
| `limit <seconds>` | The compile limit of the session, 120 when no line gives one |
| `serve <n>` | The session's number, which job ids cover, 1 when no line gives one |
| `uninitialized` | The session has had no `initialize` yet; without this line it has |
| `client request <id> <method> <bytes> [<name>=<value>...]` | The client sends a request with a body of that many bytes and those parameters |
| `client notify <method> <bytes> [<name>=<value>...]` | The client sends a notification; `identity` gives the snapshot identity, `uri` identifies a buffer, and `full=yes` marks its full-text change |
| `client cancel <id> <bytes>` | The client sends `$/cancelRequest` for the id |
| `client garbage <bytes>` | The client sends a body that is not JSON; the front sends the client pair and queues a resynchronization control for the compile process |
| `client reads` | The client reads the first message of its queue |
| `client stalls` | The client has read nothing for 30 seconds; it reads again at its next `client reads` |
| `compile takes`, `worker takes` | The process takes the first message of its queue |
| `compile answers <id> [<bytes>]`, `worker answers <id> [<bytes>]` | The process answers a request it took, with a body of that many bytes or 0 |
| `old compile answers <id>`, `old worker answers <id>` | A response an ended process wrote before it ended, for a request a stop answered |
| `old compile publishes <uri>`, `old worker previews <session>`, `old worker progress <job>` | A notification a process that has ended wrote before it ended |
| `compile publishes <uri>`, `compile clears <uri>` | The compile process sends diagnostics of a document, or an empty array for it; a compile publishes in code point order of the paths, and each path published before, those a new process was handed among them |
| `compile status [bound]` | The compile process sends a status; with `bound` the compile bound and is the retained one |
| `compile starts <identity>` | The compile process starts a compile of inputs of that identity |
| `compile past-limit`, `compile exits` | The compile runs longer than the limit, or the compile process ends by itself |
| `worker previews <session>`, `worker progress <job>` | The worker sends a preview of a session or the progress of a job |
| `worker writes <job> <file>` | A running job writes a file into its directory |
| `worker ends <job> <done\|failed\|stopped>` | A running job ends |
| `worker exits`, `worker unresponsive`, `worker cancel-overdue` | The worker's process ends by itself, spends 30 seconds in the call of a tool request it took, or holds a job cancel for 10 seconds |
| `front fails` | The Java virtual machine fails in `ae serve` itself |
| `= <part> <value>` | The state of one part, below |

| Part | Value |
|---|---|
| `compile`, `worker`, `client` | The messages in that queue, first to last, separated by ` \| `, or `-` |
| `taken compile`, `taken worker` | The ids of the requests the process took and did not answer, joined by `,`, or `-` |
| `sessions`, `directories`, `files` | The open sessions, the jobs whose directory is there, or the files in them as `<job>/<file>`, joined by `,` in code point order, or `-` |
| `open`, `waiting` | The accepted open buffers or those awaiting full text, joined by `,` in code point order, or `-` |
| `seed-open`, `seed-waiting` | The accepted open buffers and waiting state passed to the latest replacement, in the same format |
| `jobs` | Each job as `<id>:<outcome>` in code point order, with `running` for one that runs, or `-` |
| `started compile`, `started worker` | How many compile processes or workers have started |
| `blocked` | The identity of the compile that ran past the limit, which no compile may start, or `-` |
| `scheduled` | `yes` when a compile is scheduled after a stop and has not started |
| `compile-number`, `retained` | The compile number of the latest status, and of the latest that bound |
| `exit` | The exit status of `ae serve`, or `-` while it runs |

A pending internal control is `resynchronize` after malformed input or `overflow-resynchronize`
after an overflow. Neither control sends another client notification when accepted.

A request in a queue is `#<id> <method>`, a notification is its method, with its key for a move as
`<session>/<handle>/<index>`, and a cancel is `$/cancelRequest #<id>`. In the client queue a response
is `#<id> result`, with `session=<n>` for a begun session, `job=<id>` for a started job and the
outcome for a job's result, with `edit=null` after an outcome other than `done`, or
`#<id> error <code> <message>` with the reason of a stop, the job of
`Job running` (or `start=<id>` when no job runs yet) or the bound of `Response too large` after it;
a notification is its method with the
uri, session or job it is for, an empty diagnostics array is marked `[]`, `ae/compile/stopped` has
its reason and limit, and `ae/worker/stopped` its reason and the sessions and jobs it ended. A job is
written as the first twelve hex digits of its id, which the model works out from the `component`,
`element`, `snapshot` and `solver` of the start and the session's number. The bound of each queue
and the requests that need a compile follow the server's rules.

### Handles and help

A line of `handles.txt` is `axes=<axes> snap=<n> range=<min>:<max> current=<p> move=<p> | <p>`, with
the axes and snap of the handle as the tool list gives them, the range the session last returned for
the point, `-` for none, and each position written `x,y,z` in thousandths of a block; after the bar
is the position the tool is given.

Run `./gradlew :cli:test --tests '*ToolMotionTest'` for the runtime arithmetic checks
on fixed axes, snapping and range limits.

A help case runs `ae serve --help` or `ae --help`. The first prints the serve help text.
The second prints the help of `engine/conformance/fixtures/fmt/help-root/stdout.txt`
with the line of `serve` after the line of `lsp`, as picocli lays out the other descriptions: in the
column the line of `lsp` starts its description in, on one line when the whole line fits in 80
characters, as the line of `render` does, and otherwise wrapped at 79 with a further line indented by
two more than that column, as the line of `serve` is. Use the serve case's `stdout.txt`
for the expected line.

## Reviewing the expectations

In a transfer case, `prior` and `candidate` are fixture-owned complete state values, and
`scenarios` holds independent attempts. A scenario may replace `candidate` with malformed content.
The finite state representation includes a format version, checkpoint identity, binding, lowered
scene cells and accepted buffers, context, published paths and pending resynchronization state.
Each scenario gives its direction, identity, configured `seconds`, taken-unanswered and queued
`requests`, ordered `carried`, `pending` and `fresh` obligations, and `steps`. Piece steps give a
zero-based ordinal and separate body and envelope byte lengths. Completion gives the piece count
and the encoded marker length. The lengths represent bounded data without allocating those bytes.
`publish`, `interrupt`, `resource`, later `request`, `input` and `idle` steps describe state and
readiness transitions. Follow the steps to derive the retained state reference, readiness,
attempt count and ordered events. Resource cases keep newer accepted buffers in `prior`
than the versions captured in `candidate`. A later request captures a new seed from the
then-current retained state. The scenarios include exact-boundary success, incomplete
publication, malformed content, both resource-failure directions and seed ordering.

`ServeTransferReferenceTest` derives the complete observation for each scenario without starting
a child or allocating the stated byte lengths. The rows specify the transfer policy at the level
of ordered pieces, a sealed candidate, and atomic publication. For example, the model rejects a
duplicate marker before `publish`. `ControlTransfer` returns a reconstructed value at its first
valid marker and detects a trailing duplicate on the next read. Its envelopes carry numbered
JSON tree events, and its marker has fixed fields. The fixture's exact-boundary marker states the
encoded-size rule. The fixture's versioned state and cell tuples describe validation before
publication. `CheckpointCodec` and the restart seed decoder have their own shapes.

The resource rows check reply order, captured versions, the configured limit, and idle routing
until new demand. Their event objects show the response payloads with fixture URI keys. The
front adds JSON-RPC envelopes and uses site-relative paths as version keys. The seed-order row
checks the model's restore, carry, resynchronize and readiness barriers before later input. In
production a pending resynchronization is a control, and a seed's `awaiting` paths are a sorted
set. The row's per-URI pending and fresh events illustrate queue order in the reference model.

In a scene availability case, each JSON line gives `availability`, `request` and `response`.
The retained identity is `0123456789abcdef` repeated four times. `LEGACY` omits availability,
`NO_LOWERING` records that lowering did not occur, and `PRESENT` holds an empty lowered design.
The request uses the scene fixtures' shared inputs; the response holds `error` or `result`.
The replay supplies the corresponding `RetainedCompile` to the engine on a fresh temporary site
with the shared scene assets and snapshots. It compares the entire response for both methods,
including identity, shape, region, snapshot and asset precedence, and the world-only result.

When reviewing the transcripts and traces, look for these distinctions: a document's
diagnostics published and then cleared; each encoding, the
default, smallest and largest compile limit and each way an `initialize` option is refused; each
member type read and refused; a number respelled; a number and an integer at the bound and past it,
and at the limit of digits and past it; a range in UTF-16 that differs from one in code points; a
`cells` element and an extension element; the first, a later and an older compile in a tag; each way
a request is made for a snapshot that is not the retained one; a session with the stored files
selected, and a change that applies an offered edit; a settings block written and not; each way a
print rewrites a block, into an open and a closed file and into a settings block; each row of the
print refusals, the first row for a start that names nothing in a changed file, and each pair of
neighboring rows that can meet (the first row with an unknown element, and a locked library with an
unknown member, a null required member and an invalid value); the first rows of the refusals of a
begin, a scratch and a start, the first row before the row of nothing bound; each coalescing key,
with a newer message going to the end, a move kept across an insert or a remove and one that takes
the place of another past a request of no session; a message without a key kept beside one of its
method; each overflow, at the bound and past it, after a coalesced move and by a cancel to either
process, a response too large for any queue, and a client that stops reading; each cancel, shutdown
and exit, and what exit writes and removes; each reason a compile process or worker is ended, and
what it answers, restarts, schedules, keeps and drops, a late notification among them; each request
that needs a compile, refused while a compile is blocked; tool requests refused
and a move dropped while a job runs, from the moment its start is queued, with two jobs running;
a client past the bound that is still reading; requests for the worker before `initialize` and while
resynchronizing; a message the compile process takes while a scene request it took is unanswered,
and a request and a scene request it answers before a scene request it took earlier; and the life
of sessions and jobs. The other neighboring rows of the print refusals never meet: an unknown target has no block or file, and
a member that is unknown has no type to be required or valid.

## Worker sessions

These cases describe sessions against a component whose authoring part registers a tool
and a solver.

| Case | What it shows |
|---|---|
| A tool and a solver listed | `ae/tool/list` and `ae/job/list` give each with its component, name and kinds, and a handle with its axes and snap (`R-SERVE-54`, `R-SERVE-55`) |
| A session begun, moved, with a point inserted and removed, and committed | The handles of the begin, insert and remove, every point with its position and its range or null, a preview after moves, and a commit whose edit is the block in canonical form (`R-SERVE-57`, `R-SERVE-60`, `R-SERVE-61`, `R-SERVE-66`) |
| A scratch session committed | The edit inserts the new block at the end of the file (`R-SERVE-58`, `R-SERVE-66`) |
| A begin, a scratch and a start that name no element, a wrong kind, a held name, a library file, and a begin while a session is open | The later rows of the refusals (`R-SERVE-87`) |
| A commit after the element's closed file changed during the drag | `Content modified`, and the session ends (`R-SERVE-88`) |
| A job started, its progress and its guarded result | The job directory, progress, report and replacement of the stable solved file; no text edit (`R-SERVE-68`, `R-SERVE-71`, `R-SERVE-73`, `R-SERVE-74`, `R-SERVE-146`) |
| A solver and a tool that print to `System.out` and `System.err` | The job's lines are in its `worker.log`, which `files` does not list, the tool's on the standard error of `ae serve`, and standard output holds the protocol alone (`R-SERVE-92`) |
| A solver that prints more than 16 MiB | Its `worker.log` holds the first 16777216 bytes and then the line `output cut at 16777216 bytes`, and nothing after (`R-SERVE-92`) |
| A result for a file with a syntax finding, in a library, for a missing element or with changed source | `edit` is null with the corresponding `refused` reason (`R-SERVE-147`) |

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `transfer-complete` | `R-SERVE-101`, `R-SERVE-102`, `R-SERVE-103`, `R-SERVE-105` | Complete checkpoint and seed publication with exact-boundary pieces and marker |
| `transfer-interrupted` | `R-SERVE-102`, `R-SERVE-103`, `R-SERVE-104`, `R-SERVE-105`, `R-SERVE-110` | Interrupted and incomplete transfer preserves prior state and cannot publish |
| `transfer-invalid` | `R-SERVE-101`, `R-SERVE-102`, `R-SERVE-103`, `R-SERVE-104`, `R-SERVE-110` | Structural and content faults remain internal faults with prior state intact |
| `transfer-resource` | `R-SERVE-104`, `R-SERVE-107`, `R-SERVE-108` | Exact resource outcomes, captured versions and demand-driven replacement |
| `transfer-seed-order` | `R-SERVE-106` | Seed, carried notifications, pending and fresh resynchronizations, then later inputs |
| `scene-availability` | `R-SERVE-95`, `R-SERVE-96`, `R-SERVE-97`, `R-SERVE-98` | Scene responses with legacy, no-lowering and empty retained designs |
| `probe-columns` | [Column probe schema](../../../../contracts/schemas/serve-column-probe.schema.json) | Exact local snapshot, manifest and registry reads before compilation |
| `initialize-options` | `R-SERVE-6`, `R-SERVE-7`, `R-SERVE-12` | Refused compile limits and options, then UTF-16 and a limit of 1 |
| `members` | `R-SERVE-33`, `R-SERVE-35`, `R-SERVE-36`, `R-SERVE-37`, `R-SERVE-38`, `R-SERVE-39`, `R-SERVE-144`, `R-SERVE-157`, `R-SERVE-41`, `R-SERVE-42`, `R-SERVE-43`, `R-SERVE-44`, `R-SERVE-46`, `R-SERVE-47`, `R-SERVE-145` | The members of decks, a `cells` element and an abutment, and the settings, with each refusal; the kernel's presentation of `cells`; incomplete checkpoints, parameter precedence and recovery, including print refusal before unknown-target lookup while members and settings keep their behavior with captured inputs absent |
| `members-solved` | `R-SERVE-139` | An edit invalidates the accepted mesh payload; each member verdict agrees with its compile on live and retained replies |
| `members-utf16` | `R-SERVE-7`, `R-SERVE-39`, `R-SERVE-43` | Ranges in UTF-16 after a character outside the basic plane, and the largest limit |
| `print` | `R-SERVE-33`, `R-SERVE-34`, `R-SERVE-35`, `R-SERVE-47`, `R-SERVE-48`, `R-SERVE-49`, `R-SERVE-50`, `R-SERVE-148` | A value of each type printed into a block, an edit applied, and the next compile's members |
| `print-comments` | `R-SERVE-49` | Nested comments retained on replacement and removal, and absent members added after trailing comments or in a comments-only block |
| `print-parity` | `R-SERVE-33`, `R-SERVE-148` | An edit applied in a session with the stored files selected, which plans with no finding |
| `print-refusals` | `R-SERVE-33`, `R-SERVE-145`, `R-SERVE-52` | Each row of the refusals, the neighboring rows that meet, an invalid value of each type, a missing data file, and numbers at the bounds of the syntax stage |
| `settings-groups` | `R-SERVE-45`, `R-SERVE-46`, `R-SERVE-47`, `R-SERVE-49`, `R-SERVE-145` | Two groups in order, one with no block, and a print into each |
| `settings-protections` | [Workspace settings](#workspace-settings) | Opt-in protection boxes across design files and open edits, with omission for an older binding or missing capture |
| `slot` | `R-SERVE-36`, `R-SERVE-144`, `R-SERVE-157`, `R-SERVE-49`, `R-SERVE-50`, `R-SERVE-145`, `R-SERVE-52` | A part's members, with the kernel's labels for its host and slot, and slot printing, including refusals |
| `kits` | `R-GRID-1`, `R-GRID-5`, `R-GRID-6`, `R-GRID-11`, `R-GRID-12`, `R-GRID-14`, `R-GRID-16`, `R-GRID-17`, `R-GRID-21` | A kit read, painted, shown and refused in UTF-16, with characters outside the basic plane |
| `kits-any-state` | `R-GRID-2`, `R-GRID-15`, `R-GRID-17` | A kit read, painted and shown before the first compile and while the server resynchronizes |
| `kits-compile-stopped` | `R-GRID-2`, `R-GRID-15` | A read, a paint and a shown section of a kit queued while no compile may run |
| `before-bound` | `R-SERVE-35`, `R-SERVE-87` | Requests before any compile has bound |
| `no-authoring` | `R-SERVE-53`, `R-SERVE-59`, `R-SERVE-64`, `R-SERVE-65`, `R-SERVE-67`, `R-SERVE-75`, `R-SERVE-87` | Tools and jobs of a site with no authoring module |
| `reader` | `R-SERVE-13`, `R-SERVE-14`, `R-SERVE-17`, `R-SERVE-21`, `R-SERVE-22` | The reader takes every message while both processes are busy, and shutdown is answered at once |
| `scene-alongside` | `R-SERVE-165`, `R-SERVE-166`, `R-SERVE-167` | The compile process takes and answers the messages behind a tiles request while it builds, a second tiles request among them |
| `reader-refuses` | `R-SERVE-80` | Requests for the worker before `initialize` and while resynchronizing |
| `reader-job-priority` | `R-SERVE-80`, `R-SERVE-91` | Reader readiness takes precedence over queued and running job refusals |
| `deadlock` | `R-SERVE-15`, `R-SERVE-16`, `R-SERVE-19` | The deadlock case of a shared queue, which coalescing and a pump that never waits remove |
| `coalescing` | `R-SERVE-16`, `R-SERVE-17`, `R-SERVE-59` | Diagnostics, status and moves coalesce to the end, and responses stay |
| `move-barrier` | `R-SERVE-16`, `R-SERVE-81` | A move is kept across a remove of the same session |
| `worker-bound` | `R-SERVE-18` | The bound after a coalesced move, and a cancel that overflows |
| `compile-cancel-bound` | `R-SERVE-18`, `R-SERVE-20`, `R-SERVE-94` | A cancel overflows a full compile queue; the queued change is carried and the client resynchronizes |
| `client-disconnect` | `R-SERVE-82` | A response too large for any queue is refused, a reading client past the bound goes on, and a client that has stopped reading ends the session once its queue passes the bound |
| `solve-running` | `R-SERVE-87`, `R-SERVE-91` | Tool requests while a long solve runs are refused at once, and the job ends as done |
| `start-pipelined` | `R-SERVE-91` | A begin sent before a start's response is refused at once, one queued ahead of it is served, and two running jobs are named in code point order |
| `worker-overflow` | `R-SERVE-18`, `R-SERVE-28`, `R-SERVE-29`, `R-SERVE-30`, `R-SERVE-31`, `R-SERVE-63` | The worker's queue overflows, and the next request starts a worker |
| `worker-exited` | `R-SERVE-28`, `R-SERVE-29`, `R-SERVE-91` | The worker's process ends by itself, answering a queued start, and the next tool request is not refused |
| `worker-hangs` | `R-SERVE-28`, `R-SERVE-29`, `R-SERVE-85`, `R-SERVE-93` | A tool call and a job cancel the worker holds too long, and the stopped job's result with no edit |
| `hang-ahead-of-start` | `R-SERVE-28`, `R-SERVE-29` | A tool call taken ahead of a start hangs and ends the worker, with the start queued and with its job running |
| `compile-overflow` | `R-SERVE-18`, `R-SERVE-23`, `R-SERVE-24`, `R-SERVE-25`, `R-SERVE-26`, `R-SERVE-32`, `R-SERVE-80`, `R-SERVE-83`, `R-SERVE-94` | The compile queue overflows, the queued change is carried, worker requests wait for resynchronization, a compile is scheduled, the number goes on and the bound result stays |
| `compile-overflow-change` | `R-SERVE-18`, `R-SERVE-24`, `R-SERVE-94` | An overflowing change is lost, and queued opens and the resynchronization survive another stop |
| `restart-notifications` | `R-SERVE-94` | A replacement restores accepted state and replays pending changes and resynchronization in order |
| `compile-time-limit` | `R-SERVE-23`, `R-SERVE-24`, `R-SERVE-25`, `R-SERVE-27`, `R-SERVE-32`, `R-SERVE-87` | A compile runs past the limit, and its inputs are not compiled again until they change |
| `change-during-stuck` | `R-SERVE-26`, `R-SERVE-27`, `R-SERVE-94` | A change during a stuck compile is carried and compiled when it ends |
| `compile-exited` | `R-SERVE-23`, `R-SERVE-24`, `R-SERVE-25`, `R-SERVE-26`, `R-SERVE-85`, `R-SERVE-94` | The compile process ends by itself, restarts on demand with accepted state and queued changes, and compiles at once |
| `restart-state` | `R-SERVE-32`, `R-SERVE-83`, `R-SERVE-84`, `R-SERVE-85` | The published paths and the bound result across a restart, and a late publication dropped |
| `machine-failure` | `R-SERVE-168`, `R-SERVE-169` | The virtual machine fails in the compile process and in the worker, whose requests are answered, and then in `ae serve`, which ends with status 3 |
| `cancel` | `R-SERVE-19`, `R-SERVE-20`, `R-SERVE-91` | Cancels of a queued, a taken and an unknown request, and of a queued start, after which a tool request is served |
| `exit-without-shutdown` | `R-SERVE-22` | `exit` with no `shutdown` ends with status 1 |
| `sessions` | `R-SERVE-62`, `R-SERVE-63`, `R-SERVE-64`, `R-SERVE-86` | Sessions counted from 1, one at a time, ended by commit and cancel, and unknown after |
| `jobs` | `R-SERVE-69`, `R-SERVE-70`, `R-SERVE-72`, `R-SERVE-75`, `R-SERVE-89`, `R-SERVE-90` | Job ids from what a job ran on, a second start of a running job, cancels, discards, results and directories |
| `handles` | `R-SERVE-56` | The constraints of a handle on a position the client sends |
| `help-serve` | `R-SERVE-2` | The help of `ae serve` |
| `help-root` | `R-SERVE-3` | The help of `ae` with `serve` after `lsp` |
