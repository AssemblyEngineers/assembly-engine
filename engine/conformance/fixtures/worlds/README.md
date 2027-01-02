# World format fixtures

These fixtures exercise [world format 2](../../../../contracts/worlds.md).
They pair golden inputs with expected results for conversion, planning,
rollback and client compatibility. Paths below start at
`engine/conformance/fixtures/` unless stated. Use a fresh isolated
directory for each run and an isolated server for the server cases.

Run these checks from `engine/` to verify the fixture archives, doorway
conversion and plan identities.

```sh
./gradlew fixtureJarInventory
./gradlew :engine:test --tests '*ConversionTest'
./gradlew :cli:conformance --tests '*PlanConformanceTest'
```

Follow the package matrix below to repeat the compatibility trials with
published clients.

## Plan command identities

The `plan-case-ids.txt` rows pair the original and world plan IDs of the
command cases in `../plan/`, without the `p-` prefix. Use assembly `bay`.
Convert the original inputs and apply the case's edits to the assembly.
Equal original IDs must still give equal world IDs. Keep the original
diagnostic order, codes and positions and project only typed element names
and visible paths. Check the model against the current world headers and
named files, the manifest against all of its file fingerprints and the ID
against the canonical identity. Cases that inject a fault do so after the
conversion, so the command itself has to find the fault.

The `blocking-other-dimension` case now refuses the mismatched snapshot
before publication. The `refused-receipt-store` case sees an unsettled
apply first. Both must leave the files byte for byte unchanged.

## A built doorway

Assemble a 0.5 site from these complete fixture inputs. Preserve file bytes
and directory names, including hidden entries. Use only the first receipt.
The [doorway case](doorway.json) gives the source-to-destination directory
map, expected headers and canonical JSON values, post-build snapshot edits
and expected outcome as data. The post-build tick is 1728004.

| Source | Destination in the old root |
| --- | --- |
| `plan-directory/door-and-floor-removed/` | its entire contents at the root |
| `receipt/doorway-twice/receipts/r-000000000001/` | `receipts/r-000000000001/` |
| `index/merged-doorway/index/` | `index/` |

The original plan clears two halves of a door and the stone below it. The
transaction has two units and three writes. The inverse order is `[1,0]`.
All three cells have a live `core:base` record with owner ID 1, `since=1`,
`until=0` and no co-owners. The pre-build snapshot has the door and stone.
For the post-build input, take the same registry and a complete snapshot
covering the same box, replacing exactly those three states with air and
advancing its tick past 1728003. Keep the pre-build snapshot for evidence.
Never plan against the old snapshot and call the result a post-build check.

Run `ae world convert --assembly bay --preview --json`, then confirm
with `ae world convert --assembly bay --confirm <fingerprint>`. Expect
the two headers printed in the contract, `doorway.ae` unchanged at
`bay/doorway.ae`, no lock, no transaction and no new receipt.
The source has no root `site.ae` after
conversion. Keep the same protection name `hall`. The original directory
`.ae/plans/p-992437b4bcb6525f/` is now
`.ae-world/history/legacy/plans/p-992437b4bcb6525f/`. The original receipt
and request are under `.ae-world/history/entries/r-000000000001/`. The
original index remains under `.ae-world/ownership/` with this new
`scope.json` (one canonical JSON value, no trailing newline).

```json
{"elements":{"bay.doorway":1},"manifest":"sha256:c9c990c46be862629c52acf390c043506d5339b67af57af794f98e53facc29a2"}
```

| Evidence | Expected value |
| --- | --- |
| Plan ID | `p-992437b4bcb6525f` |
| Original model | `sha256:942b127dc6c453c883f81970b945148a2414b4c2f30ac2436051f0b06e8a9fd7` |
| Original plan manifest | `sha256:6f1ae7ca73fe7460df3fa85757e2ab8b2494b0e5089b578a8a3589f81d5db666` |
| Original request and receipt result request | `sha256:b7bb91b7943de351fe4f39a7afc213959395e3008e1af35088e190174658d81e` |
| Original index and receipt index.after | `sha256:c9c990c46be862629c52acf390c043506d5339b67af57af794f98e53facc29a2` |
| Original chunk | `sha256:8666df406dc7875aae521b1bc8863b89cf42312f9bee0da443c0ebc213a2d87f` |
| Original snapshot | `sha256:7bdb73a4d4731ae73fdd025c938f2224f870a0823f3b7478e9482dad787a9d99` |
| Original registry | `sha256:f72c60b95293c7c0705cbe2d9f1736ea09d4cfe7ee43a266e03c3eed5e3b37aa` |
| Archive of the exact input above, without post-build snapshot | `sha256:f2f6dd4a84d1c8b5ec2b80f90785edf453e0b100b663f306580d1d75f22782f7` |

For the archive example supply the post-build snapshot as a separate
in-memory planning input after conversion. For a persisted post-build
snapshot, include it in the archive and recompute its digest. The legacy
record for the exact input above is

```json
{"features":[],"format":2,"legacy":{"acceptances":0,"archive":"sha256:f2f6dd4a84d1c8b5ec2b80f90785edf453e0b100b663f306580d1d75f22782f7","assembly":"bay","manifest":"sha256:c9c990c46be862629c52acf390c043506d5339b67af57af794f98e53facc29a2","plans":{"p-992437b4bcb6525f":"sha256:6f1ae7ca73fe7460df3fa85757e2ab8b2494b0e5089b578a8a3589f81d5db666"},"receipts":1},"world":"hall"}
```

Preserve all three origin answers, including the original door properties.
A historical query returns owner `bay.doorway` at each of
`[3,-1,1]`, `[3,0,1]` and `[3,1,1]`. The next plan against the matching
post-build input is empty, unblocked, with no releases, confirmations or
disowned cells. It has one already-built finding, `AE5007`, for
`bay.doorway`. Apply of that plan refuses empty, `AE5002`. The original
plan is available to check. The stored request supplies the inverse. Direct
apply of its ID refuses a historical plan. Test the inverse on a separate
copy using an isolated server or the transaction fixture harness. The
next receipt is `r-000000000002`. Restore both halves and the stone in
the original inverse order, unmerge the exact three records and leave
the original receipt bytes untouched. The projected status becomes
rolled back. A second rollback refuses. The old manifest fingerprint
remains historical evidence even after the first new index commit.

For a pure no-op planning case, also run `built-elements/everything-built`
with the four element and index names prefixed by `bay.`. Require
zero writes, no releases and all four existing findings in source order.
For `built-elements/adopting` keep `adopt = in_place` and the four
matching cells. Require four confirmations, zero writes, no releases,
no warning and AE5002 on apply. Compare the same four positions and
owners before and after conversion. For `built-elements/renamed`
qualify both old and new names. Require its
existing release behavior. An actual rename is distinct from qualification.

## Names and input checks

Use the doorway above. Independently replace the indicated source or stored
value. Check each refusal before publishing anything.

| Input | Expected result |
| --- | --- |
| `cells bay.doorway` in the assembly | Same identity and local lowering as `cells doorway` |
| Both declarations in two files | Duplicate `bay.doorway`, with both original source locations |
| `owns doorway`, `downgrade bay.doorway` or `allows = [doorway]` in otherwise valid blocks | Bind the same full owner |
| `other.doorway`, `bay..doorway`, `bay.doorway.extra` | Refuse foreign or malformed reference |
| Bare `doorway` as a world-level element selector | Require assembly context |
| `fixture.looks`, `core:base`, a string containing `doorway` or a decimal | Preserve the original non-element value |
| `dimension` on the world, missing assembly bounds, duplicate headers, a second assembly or mismatched directory | Refuse the exact offending member or path |
| `format = 3`, unknown feature, wrong world identity, missing scope, duplicate ID or changed request byte | Refuse unsupported or inconsistent evidence |
| A legacy plan copied into the new plan namespace | Refuse the missing format and identity |
| Symlink, path alias, unsafe assembly name, duplicate target path or a competing site header | Refuse before moving the original |

Use `plan/planned-solved-over-file` with its declared `plan-directory/one-box`
base and existing fixture component. Before conversion the `front` element
lowers to two stone cells. Under the original component, an old part sees
the local name `front`, original `look` data file and identical solved
payload. Require the same two cells and the following canonical
`.ae-world/bindings/bay.json`.

```json
{"data/solved/front.solved":{"bindings":[["bay.front","solved"]],"file":"sha256:0440c672e5b1d1217316fac236017ed273c96e000124f31cf411d98f319e2d25"}}
```

Keep the valid `front.solved` and add a byte-identical file
`data/solved/stray.solved` with no declared slot. Expect AE2342
`not_accepted` at that path during conversion, leaving every source
byte intact. Repeat after successful conversion, with and without a
fabricated scope entry for the stray file. Expect the same refusal
before lowering or planning. Removing only the orphan and its false
entry restores the original two-cell result.

Change the payload, the binding, the referenced raw file or the assembly
and rerun. A missing or wrong scope cannot validate the solve. A raw input
change triggers the original stale-data check. Do not consume the file
on a failed check. Check the locked jar and library maps separately with
`check/not-checked-library-upgraded/site/ae.lock`. Preserve its exact
fingerprint `sha256:a0fa778764d2cdbbeda086af09f599d1808eba906b19457302c0284959ee8001`, whitespace and both dotted IDs.
The library lock remains bound to the newer digest. A changed library
must not pass a historical comparison by substituting its newer digest.
For the complete component trial use the matching original fixture jars,
including a precompiled published 0.5 extension and authoring part.
Keep the archive and loaded jar bytes identical. Exercise all the
published read, solve, settings, tool and report paths. Check the binary
descriptors against the original jars. Retry with an unsupported API
level, a missing jar, a mismatched digest and an absent lock.

## Design with the header's filename

For each [assembly design case](assembly-design.json), write the input
files except those in `omit`, and create the listed empty directories.
Use the same snapshot and registry for both clients. Plan with 0.5.1
before conversion and retain its model fingerprint. Expect the preview
to show the move from `assembly.ae` to `bay/` plus the mapped value.
After conversion require exact `legacy.design_paths` and original bytes
at that path. The new `bay/assembly.ae` contains only the assembly
header. Existing files and directories at candidate names survive.

Compare the historical model using the original logical paths, including
`assembly.ae`. Require the old fingerprint and the same planned cells.
The new plan hashes the physical paths. A finding on `bay.sample` points
to the mapped design. A Studio module lists exactly the indicated
`module_designs` in order, excluding the virtual `site.ae`. Reading
`assembly.ae` returns the original design bytes. A proposed edit of
that path targets only the mapped file. A changed design reports a
different historical model and prevents undo.

Use separate copies for undo and collision checks. Immediate undo
restores all input bytes and empty directories, including the original
`assembly.ae`. Occupy a proposed destination after preview and refuse
the stale confirmation. Try a conflicting root `assembly.ae` before
undo, a modified mapping, a missing mapped file and a mapping to the
header. Refuse without overwriting either file. Repeat the name
selection on a case-insensitive filesystem with an equivalent occupied
spelling. A nested `sub/assembly.ae` remains at `bay/sub/assembly.ae`
and needs no mapping.

## Live inspection

Use the built doorway on an isolated server configured for live checks.
Before conversion, render `top.before.png` and make a rollback note
for `p-992437b4bcb6525f`. After conversion the image is at
`.ae-world/history/legacy/plans/p-992437b4bcb6525f/renders/top.before.png`.
The note at `.ae-world/reviews/p-992437b4bcb6525f.rollback.json` retains
its old `.ae/plans/` path. The live gate resolves it to the new path and
checks the original fingerprint. A successful live rollback captures
the exact note bytes in the new receipt and restores the three cells.
Repeat on a fresh copy with a new `iso.before.png` and a fresh rollback
note using the full historical path. A new note for a new plan uses
`.ae-world/plans/` instead.

On separate copies delete the record, substitute an apply note, use
another plan ID or a non-before image, delete the image, change one
byte or substitute the other namespace. Expect the existing missing,
invalid or changed-render refusal with the affected path. Verify no
receipt, protection change, transaction or block write. Test a missing
old plan separately. New note creation needs the plan. A valid existing
rollback record and checked receipt must still pass the live gate
without reading a plan, subject to independent history checks.

## Shared evidence and undo

Use receipt numbers in global order. These are small history inputs for
the rollback predicate, with complete checked plans, requests and index
records supplied by the test harness. Each row starts from a done apply
`r-000000000001` by `bay.floor` at `[4,10,7]` in
`minecraft:overworld`. Unless specified otherwise the later receipt is
`r-000000000002`, done by `bay.lamp` in the same dimension. Test
both directions across the legacy boundary. A format 2 world has
one assembly. A second dimension is a predicate test, not a second
assembly in the fixture.

| Later evidence | Rollback of receipt 1 |
| --- | --- |
| Replaces the floor cell, even with a null owner | Refuse touched, name receipt 2 |
| Writes a lamp at `[4,11,7]`, supports include `[4,10,7]` | Refuse dependent, name receipt 2 |
| Adds a scoped share or adopts the same cell without writing it | Refuse claimed or touched, name receipt 2 |
| Releases the last share with no transaction | Refuse touched, name receipt 2 |
| Writes outside the footprint, without a matching support or claim | No dependency |
| Same coordinates and support in `minecraft:the_nether` | No dependency |
| Failed or fully undone later write | No surviving dependency |
| Unresolved receipt, missing request or changed support evidence | Refuse incomplete history |
| Only the settled target's historical plan is missing | Use the checked receipt, request and index. No dependency arises from the missing plan. |

Also start with the first apply retiring a record at an unrequested
position. A later ownerless write there must block rollback, even if the
index no longer shows a live owner. Add a third, independent later
dependent at the same support. List both blockers and identify receipt 3
first. Verify refusal leaves the receipt count, server state and index
unchanged. Reuse `receipt/co-owner-held`, `receipt/co-owner-released`,
`receipt/co-owner-returned` and `receipt/doorway-twice-rolled-back` for
status and reversal coverage. Repeat with an accepted drift record and
the existing running-water fixtures. Do not infer an original state
across an ownership gap. Compare saved, unknown and first-block answers
on both sides of conversion using the same history prefix.

Preview conversion and undo without writing. Compare every displayed path,
unchanged input, qualification, archive size, existing output and refusal
with the intended operation. Require zero block writes and no server
change. Check the separate-copy warning with a reachable and
unavailable server. Decline confirmation and verify identical bytes.
Change a source after confirmation and require a new preview before any
move. Repeat for a conflicting target and a later apply that prevents undo.

For conversion and undo, interrupt each atomic move, sync, decision and
cleanup boundary in both directions. Restart twice. Before commit
expect the exact input. After commit expect the exact target, including
the same archive bytes. An interrupted root is unavailable to ordinary
commands. A damaged or ambiguous journal blocks recovery. Exercise an
old prepared or unmerged receipt, pending-index files, a concurrent
edit, unsupported atomic rename, insufficient space, a conflicting
target and a truncated pack. Refuse unsafe input without dropping an
original. A successful undo restores every input file byte and directory.
After a later apply, an index-only release, rollback, drift acceptance,
a changed design or a different lock, undo refuses with the first
differing receipt or path and leaves the world intact.

### Studio and conversion

Run `ae world inspect --json` without a server on the doorway world,
the original site, a fenced interruption and an unrelated folder.
Expect the example world response in the contract, then
`convertible`, `interrupted` and `invalid` with the correct reason,
path and pending operation. No lock or job appears. Compare new
Studio with an old Engine, old Studio with a new Engine and both
new with a 0.5 mod. Only the matching pair opens for writing.
The new pair uses unchanged server requests.

In both published Studio packages, exercise the new Engine's refusal
at `initialize` with a missing handshake and an unsupported format.
Compare the displayed message to
`This world uses world format 2, and the app that opened it doesn't support that. Update the app. Your files are unchanged.`
The message must stand alone and precede recovery, job creation or
file changes. Check the separate identity refusal for a different
world or assembly. Compare the complete file inventory.

With an unsettled apply and the server offline, require `inspect`
to return the pending path, operation `apply` and settlement command
`ae world settle`. Open Studio, edit a design, check it and solve a
valid element using stored inputs. Verify the pending receipt and
index are unchanged. Planning, apply, rollback and conversion wait for
settlement. Restore access and run the named command. It settles the
pending work without starting a new apply or rollback. For an
interrupted conversion or undo, require `ae world recover` instead.

Interrupt activation after the marker and after each published target,
including the scope removal in a converted world. Require inspection to
report `interrupted`, operation `activation`, the marker path and
`ae world settle` with no world identity or assemblies. Refuse recovery
from a child directory, or with damaged or competing evidence, without
changing any files. Settle from the root and compare every file with an
uninterrupted confirmation. A second settlement reports nothing to do.

Run the Studio module of the made-up `fixture.looks` component against
a locked fixture with a library design and kit. Check `ae.lock`, the exact library
digest, local names and exclusions in the virtual view. Verify that
`SiteFiles.list`, job paths, proposed edits and checkpoints round-trip
to the right assembly. Use a private `.ae/fixture_cache/` store with
binary files and an empty directory. Compare the bytes under
`.ae-world/studio/bay/fixture_cache/` and the old paths exposed to the
module. No physical site header or old lock appears. An unfinished external apply blocks
confirmation. A checkpoint from before conversion remains unavailable
until undo. Warn before the first design save that undo ends there.

In the same module, read the private state of a never-solved element.
Expect `NoSuchFileException` with the original logical path and a
missing-state result. Make the file unreadable and require the distinct
read failure. List an ordinary file as a directory and check
`NotDirectoryException` with its old path. Open a design and change its
text twice without saving. Each `readDesignText` returns the latest
buffer and `readText` still returns the saved bytes. Save and repeat
both reads. Test the same operations on the mapped design in
`assembly-design.json`. With no mapping, propose creating
`assembly.ae` and require refusal with the header untouched.

Check the preview as JSON data. Recompute its fingerprint from the
canonical preview alone. Match the original inputs, archive size,
qualification, outputs, unchanged paths, zero block writes and no
server change. Repeat with `.gitignore` hiding `bay/data/` and exposing
`.ae-world/undo.pack`. List both paths and preserve the original ignore
file. Change one input after display and require a new preview. A
client refusal, wrong fingerprint or cancelled confirmation leaves
all files intact.

Preview with a reachable server, then disconnect it and confirm with
the original fingerprint. Require successful conversion with unchanged
input files and sufficient space. Vary free space and add a client
refusal independently. The preview object and fingerprint stay equal.
Only `server`, `free_bytes` and `client_refusals` change. Insufficient
space or a remaining client refusal still prevents publication.

### Missing evidence and private state

Run `check/check-without-jar` and
`check/not-checked-unreadable-plan` with their fixture bases. Preserve
the old outcomes, including a successful check without loading the jar
and an unavailable plan where the original reader refuses it. Compare
each operation separately to 0.5.1. Remove an old snapshot, a plan
directory and a rollback render in separate copies. Report each gap
without reconstructing it or refusing conversion solely for it. A
fresh note needs a readable plan. The old live rollback gate needs the
record and matching before images. Use a missing plan with a valid
existing record to test that distinction.

For a successful settled rollback, start with the built doorway case
and remove `.ae/plans/p-992437b4bcb6525f/` before conversion. Keep the
settled receipt, request, index and matching server cells. Run 0.5.1
rollback on a separate control copy. Convert the other copy with the
gap reported. Require no reconstructed plan and no plan lookup for
the settled inverse. Roll back `r-000000000001` on the isolated server
with the same post-build state. Both clients restore the three original
cells in the recorded inverse order, retire the same live ownership
and record one reversal. A second rollback refuses. For a live case
use `rollback/live-rolled-back`, retaining its note and before image
but no plan files. A new note still requires a readable plan.

Repeat conversion without a usable snapshot or registry. The preview
reports an unavailable plan comparison, never an empty plan. Preserve
the original planning refusal. The missing capture alone must not
prevent conversion or an otherwise eligible settled rollback.

Use a made-up extension with two paired private files under `data/`.
One records a participant's local name, type and payload fingerprints,
the other the original content, a supersession, transfer and pending
return. Bind the pair by an anchor checked on every read. Start with a
cell at `[4,10,7]` whose original state is dirt and current state is
stone. Transfer responsibility from `first` to `second` at the same
stone state. Record the verified handover without writing a cell.
Convert a copy. Compare both files byte for byte, local and qualified
reference digests, participants and the next guarded restoration.
A matching empty plan alone cannot prove that obligation survived.

On a second copy solve the withdrawal of `second` and stop before
applying it. The history is settled. The pending return to dirt is
a design change. Compare the old and fresh plans on the same capture,
including every return, confirmation and release. Require the same
nonempty result. Solve again and compare pending payloads and plan.
Apply only the new plan, solve again and require an empty repeat.
Repeat without receipts and index. The private store must refuse
an unverified return with the same finding on both sides. A broken
anchor or missing paired file also preserves the old refusal.

## Real package matrix

Required integration trials. Use the unmodified public `ae` and Studio
packages for both 0.5.0 and 0.5.1, recording package digests, exact
commands, exit status, diagnostics, traffic and file inventories.
Use an isolated server for server cases. No launcher wrapper or access
restriction. Recreate the converted root for each run. Seed a valid
built history and direct old commands at the original plan and receipt
IDs, including a valid server selection. Repeat in the assembly, design
and store directories, with ordinary root discovery and explicit paths.
Record all changes outside the managed store separately.

Probe every exposed transition in both directions, including recovery
and each quarantine deletion. Start with an applicable plan and a
rollback-eligible receipt. Pause after the fence is durable, after
each move, at the commit decision, after publication, after each cleanup
intent and deletion, and before and after removing each marker. Simulate
the crash by releasing the operation lock while retaining the on-disk
state. Test both old versions directly on separate copies of each state.
Use a valid server file even when the header is missing. Expect the old
receipt check to refuse while `receipts/.ae-conversion` exists, including
with every old plan and receipt still present. Test apply, rollback,
reconciliation, fidelity and index-only release. Require unchanged blocks,
protections, history and ownership. Test the complete original before
the fence and after successful undo as positive controls. The completed
converted root must remain safe after the fence is gone.

| Client and operation | Required observation |
| --- | --- |
| Old `ae` offline plan, check, solve, format, index verify, receipt note and component add | No authoritative history, ownership, active lock, plans or solved inputs changed. Report refusals and incidental legacy files separately. |
| Old `ae serve` and Studio open, save, edit, solve, plan, restart and recovery | No converted history or ownership change. A stray job ledger cannot resume as a world job. |
| Old `ae` and Studio apply, rollback, recovery, drift acceptance and protection publication against an existing 0.5 server | No transaction, protection change, block, history or ownership change from the converted root. Use a working server and valid credentials. |
| New client after old jobs, `.ae/snapshots` or root `ae.lock` appear | Ignore or report them. Preserve the authoritative lock, store, owners and plan. Never silently adopt old files. |
| New clients with the existing 0.5 mod | Compare request bytes with the 0.5 encoder on the same plan and receipt IDs. Check expected states, protections, transaction keys, rollback and fidelity cleanup. |
| Two servers with a drift acceptance between applies | Preserve one local history and each server's normal checks. No extra server write for acceptance. |
| Server restored from backup | Use the existing lookup and expected-state rules. Preserve missing evidence and refusals. |
| Separate untouched 0.5 copy on the same mod | A fresh plan can overwrite a converted cell. The next fresh snapshot shows drift with no imported receipt or transfer of ownership. |
| Another old site on that server | Its own protection list and permitted writes survive conversion of the first root. |

Check every authoritative file byte, directory, receipt ID, live and retired
owner, transaction count, protection version and affected server cell before
and after. Include an ordinary old site as a positive control so that a
missing server, invalid token or broken package cannot produce a false pass.
Capture stray paths even if the old process exits successfully. A stale
copy on another computer or a checkout of the old Git revision is a
separate site. Its writes cannot be distinguished by the v1 transaction
body. The test must demonstrate that limitation.
