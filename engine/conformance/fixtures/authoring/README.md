# Component parts and authoring fixtures

These conformance fixtures cover authoring. A site case is a site directory laid out
as in `engine/conformance/fixtures/components/`, whose jars may carry an authoring part and a studio
part, with the outcome of loading it and, for a load that registers with an authoring part
declared, the outcome of the worker. A session case is the requests one worker gets for a tool's
sessions and what it does with each. A settings case is what a solver reads of a site's settings.
A job case is the solves of one worker and what the worker gives `ae serve` for each.
A load lifetime case holds `case.txt` and `lifetime.txt`. Each line of `lifetime.txt` has a load
change (`same` or `changed`), its open work (`idle`, `session` or `job`), a point (`load` or `end`),
and the expected old worker state (`retained` or `retired-silently`). An `end` point follows the
end of the named open work; it is invalid for idle work. Each line starts with a live worker for the
prior load and is independent of the other lines.
An assignment case holds `case.txt` and `assignment.txt`: each line proposes assigning a named live
worker to a named load and gives `accepted` or `refused`. The rows give a sequence of distinct
worker candidates for one load. The names are abstract identities and the rows only prescribe the
cardinality constraint.
Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Layout

Every directory but `api` is a case. `api` holds the Java source of a stub of the authoring API's
`Authoring` and `AuthoringRegistry`, which the authoring parts are compiled against until the
authoring API module exists.

A site case holds:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `ae.lock` | The lock |
| `.ae/components/<digest>.jar` | The jar of each locked component |
| `sources/<component id>/` | The Java source of the classes of that component's engine part |
| `stubs/<component id>/` | The Java source of classes that component's engine part names and no jar's engine part holds, which it is compiled against |
| `parts/<component id>/authoring/`, `parts/<component id>/studio/` | The Java source of the classes of that component's authoring part or studio part, when the part is a jar |
| `parts/<component id>/platform/` | The Java source of a class of the authoring part in a package of the platform's `java.xml` module |
| `parts/<component id>/stubs/` | The Java source of classes that component's authoring part names and the part does not hold, which it is compiled against |
| `findings.txt` | For a load with a finding, the findings of the load as in the components fixtures |
| `registrations.txt` | For a load that registers, its registrations as in the components fixtures: each component's entry registers one element kind, named for the last segment of the component's id |
| `thrown.txt` | For a load that throws, the throwables in the chain of causes, the thrown one first |
| `lookup.txt` | For a load that throws, the one lookup that ends it: the component whose engine part names the class, a space, and the binary name of the class |
| `worker/` | For a load that registers with an authoring part declared, the outcome of the worker |

A site case holds exactly one of `findings.txt`, `registrations.txt` and `thrown.txt`, and
`lookup.txt` with `thrown.txt` alone. `worker/` holds:

| Entry | Holds |
|---|---|
| `findings.txt` | When a part has a finding, every finding of the parts, ordered by code, cause, place and named part |
| `lookups.txt` | For a worker with no finding, one line for each name an authoring part looks up, in code point order of the requesting id and then of the class: the requesting component's id, the binary name of the class, and the result, which is `platform`, `api`, `<id>/authoring` or `<id>/engine` for the part whose class loader defines the class, or `missing` |
| `parts.txt` | For a worker whose names all resolve, the ids of the components whose authoring part it loads, in code point order |
| `thrown.txt` | For a worker with a name that is `missing`, the throwables in the chain of causes, the thrown one first |

A worker holds `findings.txt` alone, or `parts.txt` or `thrown.txt` with any `lookups.txt`. A
worker with a `missing` name has that one, since the first one ends its load.

A session case holds `case.txt` and `session.txt`, one line for each request in the order they
arrive: `begin`, `scratch`, `move`, `insert`, `remove`, `commit` or `cancel`, a space, and `called`
when the worker calls the part, `threw` when it calls the part and the call throws, or `refused` when
it calls nothing. A `begin` or `scratch` that is called is the call that opens the session and the
call of its `state`. `unknown_handle` and `index_gap` are a call of `begin`, `scratch`, `move`,
`insert` or `remove` whose `State` has a point of a handle the tool does not declare, or a gap in a
handle's indexes, which ends the session as `threw` does.

A settings case holds `case.txt`, `settings.txt` and `reads.txt`. `settings.txt` has one line for
each fact of the site, each a word and its fields separated by single spaces: `component`, an id and
`used` or `unused`, whether the site's `uses` lists it; `group`, a component's id and the name of the
group it registers; `setting`, a component's id, a setting of its group and `required` or `optional`;
and `block`, a group's name and each setting the site's block of it holds as `name=value`. A setting
is an integer, since the read rules do not depend on a setting's type. `reads.txt` has one line for
each read a solver makes: the group, the setting, `has` or `integer`, and what the read gives:
`true`, `false`, a number, `IllegalArgumentException`, or `IllegalStateException` followed by the
exception's expected message when present.

A job case holds `case.txt` and `job.txt`. `job.txt` begins with `element` and the solved element's
name, then a `member` line for each member its kind declares, with the member's name and type. Then
come the solves, each a `start` line and then, in the order they happen, what the solver and
`ae serve` do:

- `progress`, the `done` of a `Job.progress` call, its `total` or `-` for the one-argument form, and
  `sent` when the worker gives `ae serve` the progress, `dropped` when it gives nothing, or
  `IllegalArgumentException` when the call throws;
- `cancel`, `ae serve`'s cancel of the job reaching the worker;
- `cancelled` and what `Job.cancelled` gives, `true` or `false`;
- the end of the solve: `returns solution`, the member the `Solution` names and its count of stops;
  `returns stopped` and its count of stops; `returns null`; `throws`, the throwable's binary class
  name and its message, if any; or `hangs` for a solve that does not return;
- `gives` and what the worker gives `ae serve` for that end: `done` or `stopped` with the count of
  stops, `failed` with the summary, `ended` for a cancelled solve that returned or threw, or
  `nothing`.

After a solve's `gives` line may come `progress` lines its solver reports late, before the next
`start`.

## Jars

The jars are made as the jars of the components fixtures are: stored entries dated 1980-01-01
00:00, and each class entry the output of `javac --release 25 -g:none` for its source. A component's
engine part is compiled against the extension API and its `stubs/`. An authoring
part is compiled against the extension API, the stub of `api/` and its `parts/<id>/stubs/`, and a
studio part against nothing. The source under `parts/<id>/platform/` is compiled with
`javac -g:none --patch-module java.xml=<that directory>` instead, since `--release` refuses a class
in a package of a platform module. A part that is a jar is a stored entry of the outer jar, whose own
entries are made the same way. The test build materializes each source-reproducible part before
its outer jar.

In a case whose load has a finding, the class entries of a component refused before its classes
are read are empty, and those of every other component have the major version 65535. Some parts
are not jars, which the case says: their data is the nine bytes `not a jar`. Two jars give a size in
their central directory that their data does not have, which the case says, so that the bound of
`R-COMP-55` is crossed without a jar of 64 MiB. Each other broken part of `worker-part-jar` is the
jar of its compiled class with the one change its case gives: a local header name, a CRC-32, the
entry twice, a second name of the class, a manifest, or a copy under `META-INF/versions/25/`.

The `duplicate-entry` recipe appends one copy of the named entry with the same name.
The `duplicate-class` recipe appends one copy under its explicit `name`, without changing the
class payload. The original local and central entries stay first. Each appended entry preserves
the source metadata, encoded payload and CRC, with its own computed local offset.

## Run the checks

Run the component loading, authoring API and worker load cases from `engine/`.

```sh
./gradlew :engine:conformance --tests '*AuthoringPartsConformanceTest'
./gradlew :authoring:conformance --tests '*CoreAuthoringConformanceTest'
./gradlew :serve:test --tests '*WorkerLoadConformanceTest'
```

`AuthoringPartsConformanceTest` compares Engine registration, findings and exception
chains. `CoreAuthoringConformanceTest` checks the authoring part loads and class lookups
as well as sessions, settings reads and solver results. `WorkerLoadConformanceTest` reads
`worker-load-lifetime/lifetime.txt` and `worker-load-assignment/assignment.txt` and replays
them through the serve router with in-memory children. A lifetime row observes the old
worker after a bound checkpoint or after the session or job finishes. The session ends
with a cancel and the worker's next input request. The job ends with a completion report
and the reply to a pending `ae/job/result` request. Silent retirement is checked through
the successor's first request, by which point the router would have sent any stop notice.
For assignment, each candidate prompts a list request on the same registered load. A
worker launch counts as `accepted`. Reusing the live worker counts as `refused` for the
additional assignment, and the list request still succeeds.

`./gradlew :serve:conformance --tests '*ServeRuntimeConformanceTest'` exercises packaged
worker lifetimes, including reuse when site uses change and replacement when an idle worker's
load changes.

To review a part refusal, follow the site's lock to its `component.json` and compare the
ordered findings. For a class lookup, follow the transitive `requires` closure and inspect
the classes and exports of the engine and authoring parts. `./gradlew findingCatalogCheck`
checks expected code and cause pairs in `findings.txt` against the catalog.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `members-invalid` | An authoring member with no `exports` and a studio member with an `exports` each get `invalid_members`, and a component that declares both as the schema has them gets none. The load has findings, so the worker loads no part | `R-AUTHOR-1`, `R-AUTHOR-8` |
| `missing-part` | A declared authoring part and a declared studio part the jar does not hold each get `missing_part` | `R-AUTHOR-2` |
| `undeclared-part` | An authoring part with no member, a studio part with no member and another file under `META-INF/assembly/` each get `undeclared_part`, and directory entries beside two declared parts get nothing. The part findings alone stop the load | `R-AUTHOR-3`, `R-AUTHOR-29` |
| `part-too-large` | A part whose size alone takes the jar past the bound gets the jar `entries_too_large` | `R-AUTHOR-5` |
| `load-order-pairs` | Each kind of earlier rule wins over a part rule: the schema, the entry, a class in an API package, a class outside the allow-list, and the last component rule next to the first part rule; and a missing part before an undeclared one, given among the other findings | `R-AUTHOR-6`, `R-AUTHOR-29` |
| `order-undeclared-shared` | A component with an undeclared part still counts for a package it shares with another, and both get `shadows_component` | `R-AUTHOR-6` |
| `parts-declared` | Two declared parts, the studio's level being Studio's, and two directory entries load, and the worker loads the authoring part | `R-AUTHOR-1`, `R-AUTHOR-3` |
| `part-contents-unread` | A part that names a class outside the allow-list and shares another component's package, and a studio part that is no jar, load. The worker refuses the authoring part for the shared package and gives the studio part nothing | `R-AUTHOR-4`, `R-AUTHOR-14`, `R-AUTHOR-18` |
| `engine-misses-authoring` | An engine part's class literal of a class only its authoring part holds throws, and the worker loads nothing | `R-AUTHOR-7`, `R-AUTHOR-8` |
| `engine-misses-studio` | An engine part's class literal of a class only its studio part holds throws | `R-AUTHOR-7` |
| `worker-part-jar` | A part that breaks each jar rule gets its cause: no zip, an entry too large, a local name and a CRC-32 that differ from the central directory, a name twice, a class twice, a manifest that is none, a Class-Path, and versioned classes. A sound part is not loaded either | `R-AUTHOR-9`, `R-AUTHOR-17` |
| `worker-order-pairs` | An api of another major, of another minor and of a higher patch, an export of the engine part's package, a second export not held after a held one, the engine part's entry as the part's entry, classes in each API, packages of its own engine part and of another part, each neighboring pair of the worker's order, and a part not counted for a shared package | `R-AUTHOR-10`, `R-AUTHOR-11`, `R-AUTHOR-12`, `R-AUTHOR-13`, `R-AUTHOR-14`, `R-AUTHOR-15` |
| `worker-entry-invalid` | Abstract, interface, unrelated, argument-only, hidden-constructor and non-public entries each get `invalid_entry`, and entries that are an `Authoring` through a superclass or through an interface of the part do not | `R-AUTHOR-16`, `R-AUTHOR-17` |
| `worker-routes` | Each route: the platform outside the allow-list, a class the platform loader and not the bootstrap loader defines, and a platform class the part also holds; the two APIs, an authoring export of a required component and of one reached through it, the own engine part's unexported class, another engine part's export and the own part. The studio part is no jar and is not read | `R-AUTHOR-18`, `R-AUTHOR-19`, `R-AUTHOR-20`, `R-AUTHOR-21`, `R-AUTHOR-22` |
| `worker-misses-unexported` | An unexported class of a required component's authoring part is not found | `R-AUTHOR-23` |
| `worker-misses-engine-internal` | An unexported class of a required component's engine part is not found | `R-AUTHOR-23` |
| `worker-misses-studio` | A class of the same jar's studio part is not found | `R-AUTHOR-23` |
| `worker-misses-outside` | An authoring export of a locked component outside the closure is not found | `R-AUTHOR-23` |
| `worker-misses-engine` | A class of the engine outside the two APIs is not found | `R-AUTHOR-23` |
| `session-drag` | A session begun on an element with a move, an insert and a remove in order and a commit, and a scratch session cancelled | `R-AUTHOR-24`, `R-AUTHOR-25`, `R-AUTHOR-26` |
| `session-refused` | Each request refused in a state that cannot take it, before a session, while one is open and after a commit and a cancel | `R-AUTHOR-27` |
| `session-throws` | A begin, a scratch, a move, an insert, a remove and a commit that throw end their session, and nothing more of it is called | `R-AUTHOR-28` |
| `session-bad-state` | A begin, an insert and a remove whose State names an undeclared handle or leaves a gap in a handle's indexes end their session, and nothing more of it is called | `R-AUTHOR-39` |
| `solver-settings` | A solver's reads of a used group beside an unused component that registers it too, a group unknown, ambiguous or with an undeclared setting, a group only unused components register, read as the first one's, and a required setting with no block | `R-AUTHOR-30`, `R-AUTHOR-31`, `R-AUTHOR-32`, `R-AUTHOR-33` |
| `job-outcomes` | Progress with and without a total, two that throw, and one after the solve returned; a Solution with stops and without, a Stopped, a throw with a message and without, a Solution naming a member that is no data file member or not declared, and a null outcome | `R-AUTHOR-34`, `R-AUTHOR-54`, `R-AUTHOR-37` |
| `job-cancel` | A solve that polls the cancel sees it, its progress is dropped after it, and a return, a Stopped or a throw after it gives only that the job ended; one that ignores it gives nothing | `R-AUTHOR-35`, `R-AUTHOR-38` |
| `worker-load-lifetime` | An unchanged load and a changed load with no work, an open session or an open job, including the end of each kind of work | `R-AUTHOR-40`, `R-AUTHOR-41`, `R-AUTHOR-42` |
| `worker-load-assignment` | A second live worker cannot be assigned to the same load | `R-AUTHOR-40` |
