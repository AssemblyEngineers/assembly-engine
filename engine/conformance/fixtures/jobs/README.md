# Jobs fixtures

A case's input describes a captured binding, a later planning binding or a solver's payload.
The trace rows state the expected observations so they can be checked against those inputs.
Run the following checks from `engine/`.

```sh
./gradlew :engine:conformance --tests '*JobsConformanceTest'
./gradlew :cli:test --tests '*Jobs*ConformanceTest'
./gradlew :serve:test --tests '*JobsRunningConformanceTest'
```

`JobsConformanceTest` checks the fixture inventory, solved data and planner behavior.
The CLI tests cover worker and callback behavior, captured data, generation replacement,
pinned tools and acceptance. `JobsRunningConformanceTest` covers an already-running job
taking precedence over a missing capture.

## Cases

| Case | Requirements |
|---|---|
| `framing` | `R-JOB-27`, `R-JOB-8`, `R-JOB-11` |
| `conventional-binding` | `R-JOB-16`, `R-JOB-17`, `R-JOB-18`, `R-JOB-24`, `R-JOB-25` |
| `solved-editor` | `R-JOB-20`, `R-JOB-21`, `R-JOB-22`, `R-JOB-23` |
| `missing-capture` | `R-JOB-3` |
| `blocked-before-missing` | `R-JOB-3` |
| `params-before-missing` | `R-JOB-3` |
| `readiness-before-missing` | `R-JOB-3` |
| `missing-before-unknown` | `R-JOB-3` |
| `missing-before-session` | `R-JOB-3` |
| `snapshot-unknown` | `R-JOB-4` |
| `snapshot-air` | `R-JOB-4` |
| `no-selection` | `R-JOB-4` |
| `equal-context` | `R-JOB-28`, `R-JOB-10` |
| `changed-setting` | `R-JOB-28`, `R-JOB-10` |
| `member-mismatch` | `R-JOB-28`, `R-JOB-10` |
| `member-order` | `R-JOB-10` |
| `legacy-raw` | `R-JOB-8`, `R-JOB-28`, `R-JOB-13` |
| `ordinary-raw` | `R-JOB-8` |
| `payload-bytes` | `R-JOB-8` |
| `raw-magic-bytes` | `R-JOB-8` |
| `unsupported-version` | `R-JOB-28`, `R-JOB-13` |
| `truncated-frame` | `R-JOB-28`, `R-JOB-13` |
| `pinned-generation` | `R-JOB-1`, `R-JOB-2` |
| `tool-captured` | `R-JOB-14` |
| `tool-failed-compile` | `R-JOB-14` |
| `tool-legacy` | `R-JOB-15` |
| `tool-params-first` | `R-JOB-15` |
| `tool-running-first` | `R-JOB-15` |
| `tool-blocked-first` | `R-JOB-15` |
| `tool-readiness-first` | `R-JOB-15` |
| `tool-missing-first` | `R-JOB-15` |
| `scratch-no-element` | `R-JOB-15` |
| `recovery-complete` | `R-JOB-1`, `R-JOB-3` |
| `recovery-mismatch` | `R-JOB-1`, `R-JOB-3` |
| `recovery-legacy` | `R-JOB-1`, `R-JOB-3` |
| `recovery-malformed` | `R-JOB-1`, `R-JOB-3` |
| `canonical-context` | `R-JOB-11`, `R-JOB-12` |
| `group-selection` | `R-JOB-11`, `R-JOB-12` |
| `typed-context` | `R-JOB-11`, `R-JOB-12` |
| `file-before-invalid` | `R-JOB-28`, `R-JOB-10` |
| `invalid-unknown-read` | `R-JOB-28`, `R-JOB-10` |
| `stale-cycle` | `R-JOB-28`, `R-JOB-10` |
| `invalid-dependency` | `R-JOB-28`, `R-JOB-10` |
| `changed-bounds` | `R-JOB-28`, `R-JOB-10` |
| `changed-protections` | `R-JOB-28`, `R-JOB-10` |
| `oversize-header` | `R-JOB-28`, `R-JOB-13` |
| `accepted-restart` | `R-JOB-27`, `R-JOB-28` |
| `named-absent` | `R-JOB-2` |
| `named-cells` | `R-JOB-2` |
| `named-unrelated` | `R-JOB-2` |
| `named-extension` | `R-JOB-2` |
| `wrong-shape` | `R-JOB-28`, `R-JOB-12` |
| `noncanonical` | `R-JOB-28`, `R-JOB-12` |
| `short-context` | `R-JOB-28` |
| `solved-declaration` | `R-JOB-5` |
| `solved-required` | `R-JOB-5` |
| `solved-feature` | `R-JOB-5` |
| `solved-field` | `R-JOB-5` |
| `solved-setting` | `R-JOB-5` |
| `solution-raw` | `R-JOB-6` |
| `solution-solved` | `R-JOB-6`, `R-JOB-19` |
| `optional-absent` | `R-JOB-8` |
| `accept-order` | `R-JOB-27` |
| `accept-collision` | `R-JOB-27` |
| `empty-payload` | `R-JOB-27`, `R-JOB-8` |

`framing` uses bounds from `[0,0,0]` through `[1,1,1]`, no groups or protections, the member
`route`, and the payload bytes in `payload.hex`. `context.txt` is the canonical JSON byte string
with its final line feed excluded. `file.hex` is the exact envelope, and `sha256.txt` is the
lowercase digest of those envelope bytes. The payload includes a zero byte, the envelope magic,
and `ff`, so no magic delimiter can terminate it.

`conventional-binding` has one compile per line:
`owner|element|written members|available files|expected`. The element's kind declares two
solved members, `grade` and `mesh`, and an optional raw file member, `raw`. The library root is
`.ae/libraries/locked`. A dash means no element, members or files. The `link:` prefix marks
a symbolic link. Expected members are in name order. A written member refusal points at the
member name. An orphan refusal points at the whole site file and names the path.
Each `refused` row has one line in `findings.txt`, in case order: code, cause and name.

The trace cases each have a single `case.txt` line. `start|early|capture|response` gives a
start's applicable refusal (`none`, `params`, `blocked`, `uninitialized`, `unknown` or `session`),
whether its capture is `complete` or `missing`, and its response. `world|selection|cell|answer` gives a selected or
absent snapshot, the selected cell's `air` or `unknown` state, and the observed block or exception.
`data|declaration|file|context|planning|authoring` gives the declaration (`solved` or `raw`),
the name of its hex file in `base`, the name of the current context in `base`, the planning
observation and the authoring read. These small models fix ordering and the distinction
between re-solving and planning. They do not replace the runtime conformance run.
`bytes|declaration|file|expected` checks the exact solved payload as hex, or the SHA-256 of the
entire raw file when it begins with the envelope magic.
`generation|start|replacement|reads` gives two distinct captured generations in `base` and the
ordered reads observed after the replacement. Each generation holds concrete element members,
data bytes in hex, a setting, bounds, protections and a selected snapshot cell. The runtime case
overwrites the same paths and binds the second generation while the first solve is held, then
restarts from a transferred checkpoint.
`callback|capture|replacement|change|reads` models the tool callback's data bytes, own digest and
named digest in that order. The two callback records in `base` give distinct hex values for the
same paths. The change is `paths` or a `failed_compile` of replacement inputs. The digest values
are model stand-ins, not a definition of the digest algorithm. The runtime cases change paths
after capture and retry after a failed later compile, checking digests computed under the existing
digest rules from the captured binding.
`tool|mode|condition|capture|response` models begin or scratch, the applicable refusal, and
whether existing element callback material is complete. The missing begin's response also records
that no callback or current-file read occurs. A missing capture in scratch denotes only missing
existing element data. The model does not call a tool or verify checkpoint transport.
`recovery|capture|checkpoint|response` models a retained capture and a checkpoint's binding and
generation identities. The fixture uses the SHA-256 of its capture record as a stand-in for each
identity, without specifying the production identity algorithm. A legacy checkpoint lacks a
generation identity; a mixed checkpoint names a different generation.
The malformed checkpoint gives identities of the wrong types.
`canonical-context` gives an unordered source with a reducible rational, absent and empty values,
and its exact canonical context. It distinguishes declaration and protection order from the order
of list values, which must remain in the order supplied.
`group-selection` gives candidate component groups, site use flags, the solved element's component
and direct name bindings. The unresolved direct name contributes no group. The expected context
includes both ambiguous used groups, the first unused group for each other name, and the directly
named component's otherwise unselected group.
`typed-context` contains each supported setting type, ordered choices, record fields and list
values, and a required absent setting. Its number is reduced before encoding.

`preflight|file|metadata|dependency|findings` combines raw-file binding, solved-envelope
validation and dependency findings. `missing` is a missing *named raw file*, not an absent
conventional slot. It prevents validation of the present envelope.
`members|name:cause,...|firstCause` models three failing solved members in source order. The
first name in code point order supplies the single finding's cause.
`restart|file|context|operations|planning|authoring` checks the envelope after replacement,
discard and restart. A fresh planner reads the accepted file without a source edit.
`named|scope|target|answer` reads the name `bridge`, with `scope` direct or unrelated and a
target that is absent, a kernel cells block or an extension element.
`declaration|type|presence|location|answer` tests a member with the `SOLVED` flag. A
`solution|declaration|outcome` tests which declared member a returned solution names.
`result|file|element|member|operations` gives the staged envelope and conventional destination.
`collision|existing|precondition|outcome` places another file at a destination offered as absent.
Refusal and discard preserve those intervening bytes.

The packaged serve case `solved-editor` reads `answer input|mesh input|answer state|mesh state`.
`missing` leaves that conventional file absent; `raw` writes an unframed byte. A member name
writes an envelope with that name in its context and the binding's other constraints. The host
asks for completion, print and members, including after a form finding and a later failed binding.
`mesh-world` records that the selected snapshot has no block entity at `[0,-64,0]`. It must be
`current` when the snapshot is available, even without a registry dump or a lowering pass. Its
`world` is the older list, one row for each question, which a stored file can still hold. The
[world read fixtures](../world-reads/README.md) say what a solve writes.

## Registered setting defaults

The version 1 envelope can include `settingDefaults` in its canonical context, independently of
`areas` and `world`. Each row is `[component, setting, value]`, sorted by component id and then
setting name in code point order. A row records a typed fallback lookup for an unwritten optional
setting. Integers are JSON integers, exact numbers are reduced rational strings with a denominator
of 1 omitted, and choices are design words. A null value records that the lookup found no
registered default. A written setting takes precedence and contributes only its ordinary setting
row. `settingDefaults: []` records that there were no fallback lookups when unwritten optional
scalars make that distinction necessary. If the base context already accounts for every
possible setting fallback, the writer omits the empty field and preserves the existing bytes.

Planning and editor facts compare each retained lookup to the corresponding registered default.
Legacy contexts without `settingDefaults` remain readable. They are stale if a selected group
could have supplied a default unaccounted for by the old context, even if today's declaration has
no default. Re-solving records the missing evidence. When the old context accounts for all
setting values that could have depended on a default, its usual freshness checks still apply.

`SolvedSettingDefaultsTest` covers an accepted omitted fallback changed from 3 to 5 and a written
setting that shadows the same change. `RegisteredDefaultsConformanceTest` compares fresh CLI and
transferred worker results against the same expected envelope bytes and verifies both consumers
after acceptance.

## Registered element and record field defaults

The optional `memberDefaults` field in a version 1 context holds a nonempty list of
`[path, type, value]` rows.
A path consists of the element and member names, followed by a field name for a records member.
Rows are unique and sorted by path in code point order. Every record in the member shares its
field registration. Integers use JSON integers, exact numbers use reduced `[numerator,
denominator]` pairs, and choices use the zero-based index the solver reads. Null retains a
missing default, since a solver can catch the refusal and still finish. Written reads and unused
defaults add no rows. The default of an element or a data file member is a row of type `ELEMENT` or
`DATA_FILE`, whose value is the name or the file string as the kind declares it (`R-DEFAULT-9`).

Planning and editor facts replay these lookups in the target's current scope. An accepted solve
with an observed change is stale. Contexts without the field retain their existing checks, and a
solve that makes no such reads keeps the older context format. The CLI conformance case checks the
bytes after acceptance and repeats the solve after a component registration update, including
written values and a caught missing default.

## Checkpoint coverage

These are codec tests, not jobs fixture rows. Run them with `:workspace:test`.

| Test | Requirements |
|---|---|
| `CheckpointCodecTest` | `R-JOB-26` |

For two declarations with the same component and kind name, decoding refuses every ordered
pair of solved declaration forms before returning a snapshot:

| First declaration | Second: omitted | Second: empty list | Second: with members |
|---|---|---|---|
| Omitted (legacy) | Refused | Refused | Refused |
| Empty list (`solved: []`) | Refused | Refused | Refused |
| With members | Refused | Refused | Refused |

A third, intervening declaration does not hide a duplicate. The same kind name in two
different components is valid, and legacy checkpoints may omit solved facts.
