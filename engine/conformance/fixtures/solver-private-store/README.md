# Solver private store fixtures

`cases.jsonl` holds one case per line. Numeric citations identify `R-SOLVESTORE` requirements.
Job inputs map qualified paths (`filename` or `owner/filename`) to the UTF-8 bytes of each
value. `after`, if present, replaces the live store after capture. `writes` are
proposed upserts, not edits of the input maps. `expected.files` is the list of
relative companion paths that belong in the job directory, regardless of acceptance.
`expected.fingerprint` is present only when the edit carries a store precondition.

`validation` uses explicit name lists or the count and sizes of generated regular
files. A single size applies to every file. `api` describes the authoring API; `planner`
changes only the store and lists the compile observations that stay equal.
`misplaced` and `orphan` give the offending directory and the exact solve refusal. `raw` names
a present private file from a raw data member. `findings.txt` lists their codes and causes.
`wire.json` is the standalone terminal event for `replacement-and-creation`, with
fixed site and job identities and a guarded solved-file operation followed by companion updates.
`wire-live.jsonl` gives a store-dependent offer, a refusal and an offer without a private store.

`acceptance.jsonl` models acceptance, including a failure after a successful companion
write, crashes on either side of the durable commit marker, competing accepts, stale
offers and wrong job paths that hold the right bytes. Its `read`, `entry` and `overlay`
cases cover individual captured reads, confinement and resulting store budgets.

Clients can replay each `accept` row. `previous` is the captured solved file's initial UTF-8
bytes, or absence when omitted. `noStore` omits the store operation. `accept` takes the shared
lock, recovers and checks the offer. `data` and `store` install staged bytes; `sync` makes them
durable. `commit` makes the marker durable; `undo` restores the review checkpoint. `compete`
attempts another accept while the lock is held. `expected` is the outcome and the entire final
file and directory map. A key ending in `/` denotes an existing owner directory, even when empty.
Undo and recovery restore only destinations in the offer and remove directories the accept created.
An intervening design edit survives both. `verifies` cites additional guarded-offer requirements.

`acceptance-context.json` supplies the bound design, element, member, component, job and initial
file map. Every disk key, including an owner directory marker, is site-relative. Each row's
`companions` lists its qualified `path` and proposed `bytes`. An empty list writes no companions.
`source` and `destination` on a companion override its URIs; `staged` overrides its live bytes.
`solution` overrides the staged envelope. Null means missing, not empty. Hash complete UTF-8 bytes.
`storeDesign` and `storeSolution` override the paired guards, not the staged files. `modifiedPath`
selects the file changed by `modify-store`; `restore-data` restores only the solved destination.
`listedDirectory` supplies an empty directory by its exact site-relative spelling after the offer.
The host checks the names in the parent listing, even if the volume would resolve the expected name.
`precedence-N` fails acceptance checks N and N+1; only N is reported.
The optional `recovery` string is the model-checked outcome supplied to the disk host, not a journal encoding.

`unlistable` names an existing bound directory whose entries cannot be listed (`.` is the site root).
`unreadable` names existing file bytes the host cannot read. Neither field removes the entry.
`openBuffer.readable: false` prevents reading the open text, independently of reading its version.
`unreadableAcceptanceInputs` exercises these refusals with POSIX permissions, including an unreadable journal manifest.
The Actions `check` job runs as an ordinary Linux user. Only a filesystem without POSIX permissions skips these cases;
permission bypass on a POSIX filesystem fails the test instead.

## Generated acceptance comparisons

`SolverStoreConformanceTest.generatedAcceptanceTransactions` compares the gate's model with the
disk host. It checks the refusal or commit and the entire site tree, including empty directories,
unoffered files, job artifacts and private staging. A prior accept, failed sync or checkpoint undo
is compared separately before a second client uses the original capture. No worker is started.

The generator varies each of the eleven checks, including missing inputs and read failures.
It tests every pair of failing checks with the other checks valid. For operations, retirement,
version and paired guards, an unavailable host reader throws when that check asks for its input.
For a store or staged file, the test removes real read permission and restores it before comparing
the trees. Only an existing entry can lose permission. An absent store and a present empty store
have the same inventory, but their directory entries remain distinguishable on disk.

The suite crosses store shapes with offer shapes and prior outcomes. It denies access at each
existing directory and file, including an owner not named by any move, after each prior outcome.
Fresh attempts expose faults that a stale destination would otherwise mask. Individual guard faults run with
and without a store, with read-only, flat, owned and mixed offers, and after each prior outcome.
Testing one or two simultaneous faults bounds the run: once the first failing check is known,
a third later failure adds no new ordering comparison.

Each solved and companion URI is varied separately, live and against a separately captured
retirement record. Cases cover percent-encoded unreserved characters, dot segments, scheme case,
an empty authority, in-site parent traversal and site escapes. The generator changes each path
component's case on the wire, renames the three reserved directories on disk, and replaces each
bound file and ancestor with a real symbolic link. It also varies move-list shape, order, owners,
duplicate destinations and the identity fields that must distinguish a live offer from a retired one.

The generator reads the canonical offer table. For each offer member it removes the
member, substitutes other JSON types, and exercises that member's grammar boundaries. Each case
checks the published schema separately from the model and the disk host. A canonical test offer
is retired before binding, so an unrelated binding failure cannot mask a decode error.
Transport-only variants are also tested against a separate retirement record from the other
transport. Valid non-offer results still return `unsupported`.

`SolverStoreConformanceTest.fileOffersKeepTheirNamesWhenDirectoriesAppearAfterCompletion` and
`SolverStoreConformanceTest.standaloneFileOfferKeepsItsNameWhenADirectoryAppearsAfterCapture`
check `R-SERVE-152` on emitted offers from both transports. Both use a POSIX site root with
a backslash. The serve test also checks the companion guard before projection.

The manifest probe checks readability and version only. The generator does not replay a crash
journal, simulate a real crash, overlap clients, test binary bytes or size limits, or compare
filesystem metadata changes (permissions, timestamps or inode identity). Permission changes are
inputs to refusal tests, not recovery evidence. The disk comparison covers names, entry types,
link targets and UTF-8 contents.

## Start refusal coverage

This running-worker case changes the site's store layout after binding. Run it with
`:cli:conformance`.

| Test | Requirements |
|---|---|
| `SolverStoreConformanceTest.startRefusesAMisspelledStoreAddedAfterBinding` | `R-SERVE-142` |
