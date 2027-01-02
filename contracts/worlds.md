# World files and shared history

World format 2 stores one assembly in each world. The world owns the shared
history, cell ownership index and component lock. The assembly defines the
dimension and bounds for its designs. The [world fixtures](../engine/conformance/fixtures/worlds/)
specify byte checks, failure cases and package compatibility trials.

## Opening a world

A world is the directory containing `world.ae`. The opener identifies the root before
reading commands, recovering files, opening a worker, loading extensions or writing.
Use an explicit root or an unambiguous enclosing root. A nested world, a second
assembly, an interrupted conversion, a missing header, a mismatched identity or an
unsupported format or feature refuses the open with the path and reason. Never fall
back to a legacy reader or infer a world from the presence of a lock, a plan or a
directory. Opening a 0.5 site with a new client offers explicit conversion.

```text
hall/
  world.ae
  world.lock
  bay/
    assembly.ae
    doorway.ae
    data/solved/
  .ae-world/
    format.json
    components/<digest>.jar
    libraries/<digest>/
    bindings/bay.json
    studio/bay/<name>/
    snapshots/<digest>.json
    manifests/<digest>.json
    registry/<digest>.json
    plans/<plan_id>/
    reviews/
    history/
      entries/<receipt_id>/
      legacy/plans/<plan_id>/
    ownership/
    protections.json
    conversion.json
    undo.pack
```

Only the two headers and `format.json` are mandatory at creation.
The world store has no aliases to the old plans, receipts, index or lock.
Ignore or report stray `.ae/jobs`, `.ae/index/lock`, `.ae/snapshots` and
`ae.lock`. Refuse a competing root `site.ae`, `receipts/` or `index/`.
Never generate an openable 0.5 site inside a world.

```ae
world hall {
  format = 2
  language = 1
}
```

```ae
assembly bay {
  dimension = "minecraft:overworld"
  bounds = { min = [0, -1, 0] max = [15, 15, 15] }
}
```

Each header contains exactly its one block. The world has obligatory integer
`format = 2` and `language = 1` and optional `uses` with the existing component ID
list rules. The assembly has a required dimension resource ID and a required inclusive
box with the current coordinate and bounds checks. Keep existing default and omission
semantics. Unknown, duplicate and misplaced members are errors. Recognize the two
header kinds only at their exact paths, leaving extension kinds with those spellings
available in ordinary designs. The assembly name matches its directory. Both names
are immutable once opened for writing. A dimension change with history requires a
separate migration. The world name retains the
old protection list identity and must be unique on its server.

An error in a header carries the same finding and source position as in a design.
Use AE2002 for a block of the wrong type, AE2003 for member names, AE2004 for
member values and AE2006 for a repeated component. AE2007 covers a header with
no block or a repeated block, an unsupported format, a malformed component ID
and an assembly name that cannot name its directory. The opener reports the
first refusal. A missing file or a conflicting world store is an opening failure
with a path and reason.

Use the canonical JSON and fingerprint conventions of the current schemas.
Except where specified, reject unknown fields, duplicate keys, noncanonical JSON,
bad paths, unknown versions and inconsistent references. Require `format.json` to
have exactly these fields for a new world. Refuse a trailing line break
in `format.json` and identify it in the diagnostic.

```json
{"features":[],"format":2,"world":"hall"}
```

Creation and conversion write an empty feature list. No public command
enables [shared claims](shared-claims.md) or [published values](published-values.md).
Engine recognizes these flags in existing test worlds. Their records are
internal proposals and may change before release.

A converted world also has the required `legacy` record below. A reader must
understand every feature in the sorted unique list. Keep this declaration, the
history and its index together. A missing legacy record or required scope fails closed.
A missing undo archive disables undo. Header names must agree with the
stored identity. A world with no legacy record cannot admit legacy files.

## Creating a world

Run this command in the directory that will become the world.

```sh
ae world create hall --assembly bay --dimension minecraft:overworld --min 0,-1,0 --max 15,15,15
```

Supply the world name and all four options once. Give the inclusive corners
in x, y, z order with the same spelling as `ae query`. Check both names,
the dimension and the box by the same rules as the two headers. Reject
invalid arguments before writing. The assembly name cannot be `index`
or `receipts` because those paths belong to old sites.

Refuse an existing world or site, even a partial one, a nested or enclosing world
or site, an interrupted conversion, unsafe paths or any existing path the
command would create, including the assembly directory. Report the offending
path and reason. Preserve unrelated files such as a README or `servers.json`.

Write only `world.ae`, `bay/assembly.ae` and `.ae-world/format.json`.
Use the same header spelling as conversion, with UTF-8 and one final
newline. Write canonical JSON. Create `.ae-world/` exclusively first,
create each other path exclusively and publish `world.ae` last so discovery
cannot open a half-written world. On failure remove only paths this attempt
created. Report any cleanup failure. A second creator must leave the first
creator's files intact.

On success exit 0 and print one line.

```text
Created world hall. Put designs in bay/, then run ae plan --assembly bay --snapshot <hash> --registry <hash>.
```

With `--json` write one canonical JSON object followed by a newline.

```json
{"assembly":"bay","world":"hall"}
```

Use the usual usage diagnostic and exit 2 for invalid arguments. For a
refusal exit 1 and for a file error exit 4. Write the path and reason to
standard error, or one `failed` event to standard output with `--json`.

The world opens immediately with `ae world inspect --json`. Put designs
in `bay/` and plan with `ae plan --assembly bay` and the usual snapshot
and registry. Studio can use the same writer by running `ae world create`
in its new folder with the values from its form and `--json`. The folder
name is independent of the world name.

If the two headers are valid and the store is missing or empty, explain
how to start in a fresh directory with `ae world create`.
Never infer a missing format from existing files or offer to recreate
the store of a world with plans, history or ownership.

## Checking a server before creation

`ae info` uses the enclosing world root when one exists. Before creating a
world, run it in the final folder. The folder may be empty or contain
ordinary files. Apply the same directory checks as creation, except for
the availability of a particular assembly name. Pass the path to
`servers.json` relative to this folder
or as an absolute path, including a file outside the folder. The selected
server must list the final folder in `sites`. The usual file validation
and server checks apply.
The command sends one `GET /v1/info` on success and writes nothing.
An enclosing site, invalid world or interrupted conversion still refuses
the command. Other commands retain their world requirements.

Use the reported dimension and choose bounds for the assembly. After
fetching the snapshot and registry, set `snapshot` and `registry` to their
respective hashes for the last command.

```sh
ae info --servers ../servers.json --server main
ae world create hall --assembly bay --dimension minecraft:overworld --min 0,-1,0 --max 15,15,15
ae plan --assembly bay --snapshot "$snapshot" --registry "$registry"
```

## Public paths and version control

Paths below are relative to the world root. A command that reports a
path uses this spelling, including fetch and apply. Studio reads these
same files. Schema names refer to `contracts/schemas/<name>.schema.json`
with the changes below. A digest in a path is 64 lowercase hex digits.

| Path | Format | Treatment |
| --- | --- | --- |
| `world.ae`, `bay/assembly.ae`, `bay/<file>.ae` | Language 1, headers above | Edit and track |
| `world.lock` | lock | Track, update through component commands |
| `bay/data/`, `bay/data/solved/` | Raw inputs, solved framing below and private stores | Track, edit raw inputs only |
| `.ae-world/format.json`, `.ae-world/bindings/bay.json` | World identity and solution bindings | Track |
| `.ae-world/components/<digest>.jar`, `.ae-world/libraries/<digest>/` | component, library | Track or restore exact locked bytes |
| `.ae-world/studio/bay/<name>/` | Opaque module store | Preserve, track shared inputs |
| `.ae-world/snapshots/<digest>.json`, `.ae-world/manifests/<digest>.json` | snapshot, snapshot-manifest | Preserve referenced evidence, fetch new captures separately |
| `.ae-world/registry/<digest>.json` | registry-dump | Preserve referenced evidence |
| `.ae-world/plans/<id>/`, `.ae-world/history/legacy/plans/<id>/` | plan-manifest, plan-cells, plan-order, plan-stages, plan-views, plan-floating, plan-downgrades, registry-dump | Keep historical evidence, rebuild unused plans |
| `.ae-world/plans/<id>.coverage.json` | [Shared claim coverage proof](shared-claims.md#coverage-proof) | Renew with the same checked plan ID after a fresh comparison |
| `.ae-world/reviews/<id>.json`, `.ae-world/reviews/<id>.rollback.json` | inspection-record | Preserve, create notes through the Engine |
| Both plan directories under `renders/` | renders and PNG files | Rebuild only unreferenced images |
| `.ae-world/history/entries/<id>/` | receipt, receipt-request, inspection-record | Keep intact with the world |
| `.ae-world/ownership/` | index-manifest, index-acceptance, index-head for shared claims, scope and AEO1 chunks | Keep intact with receipts |
| `.ae-world/protections.json` | protections | Keep with publication |
| `.ae-world/conversion.json`, `.ae-world/undo.pack` | Inventory and archive below | Preserve locally for undo |
| `servers.json` | servers | Belongs to the machine and holds keys, so keep it outside the world, such as at `../servers.json`. Leave one inside alone, and do not track it |

Never hand-edit generated evidence. Preserve history, ownership and
the referenced inputs together when moving a built world. A design-only
checkout is not a substitute for the build record. Keep machine settings,
archives, journals, locks, transient jobs and caches out of version
control. Rebuild derived previews and caches from checked inputs.
Inspect existing `.gitignore` rules before conversion. Show any tracked
input that would become ignored and any newly exposed private path.
Preserve unrelated rules and never silently rewrite `.gitignore`.
Report the exact paths requiring a rule change before committing.

## Designs and names

Use the existing `Name` grammar, `[a-z][a-z0-9_]*`. A full element name is exactly
`Name "." Name`, with the assembly first. There is no world prefix. Resolve a bare
name only in a known assembly. `doorway` and `bay.doorway` bind the same element
there. Reject `other.doorway`, `hall.bay.doorway`, empty segments and a bare
world-level selector. No fallback search. The name `shared` is reserved, so
conversion offers a different assembly name if necessary. Compare decoded
names by code point. Order a set by full name, retain the order of lists and check
duplicates after qualification.

The second word of an element declaration can be local or qualified with its own
assembly. The same rule applies to element references, including typed extension
members and defaults, `owns`, `downgrade` and `protection.allows`. Parse a dotted token
in element positions only. Validate references after the kind is known. Do not split
a number, string, path, component or library ID, report name, role, setting, record
field or an extension's local name. Keep file-relative syntax and the original text
for source spans. For example, a finding on `doorway` identifies
`bay.doorway` and the actual span of the seven letters.

Run the existing design walk beneath the assembly directory, including
ordinary subdirectories.
Keep data, solved files and private extension stores beneath the same assembly's
`data/`. The path passed to a part remains relative to its assembly, so
`doorway.ae` resolves to `bay/doorway.ae` and `data/panel.bin` resolves to
`bay/data/panel.bin`. Exclude the assembly header from the design walk.
Apply existing hidden-directory and top-level data exclusions.
Neither header is editable through an extension's design edit. Keep settings blocks
in the design files, effective for this one assembly. Preserve library names,
content hashes, relative paths and library-local bindings. Never expose the archive
as a design, library or data path. Reject traversal, aliases, symlinks, duplicate
spellings and paths that cannot round-trip on the destination. Detect name and path
collisions before making a change.

### A design named assembly.ae

In 0.5, a root `assembly.ae` is an ordinary design. Reserve
`bay/assembly.ae` for the new header and move the old design unchanged
to `bay/assembly_design.ae`. If that name is occupied, try
`assembly_design_2.ae`, `assembly_design_3.ae` and so on. Choose the
first free spelling in the complete target inventory, including files,
directories and filesystem-equivalent spellings. Never replace an
existing entry. Show the chosen path in the preview. A newly occupied
destination invalidates confirmation.

Only for this exception, add `design_paths` to the `legacy` record.
It maps the old assembly-relative logical path to its visible
assembly-relative path, for example
`{"assembly.ae":"assembly_design_2.ae"}`. Require exactly this
one mapping with the selected spelling. Validate it against the
conversion inventory. Reject duplicate destinations, a header target,
traversal or a conflicting mapping. Other designs retain their paths.
The map is a translation, never a second file or filesystem alias.

Read the design once at its new path. New plans, findings and editor
locations use that physical path. For the old model and the Studio
module view, reverse the mapping before sorting or hashing paths.
The module sees `assembly.ae` as the design and never sees the new
header or the same design twice. Translate proposed edits back to
the mapped file, never the header. If the mapped file is later
removed, report it missing rather than substituting the header.
Undo restores the original path and bytes from the checked archive.
Refuse undo if the mapping, either file or an undo destination changed.

World commands use full names for element arguments, findings, output, editor
requests, subject links, owners, co-owners, release lists and searches. A command
that needs a whole assembly takes its name, for example `ae plan --assembly bay`.
An explicit assembly context may expand a local argument, for example
`ae solve --assembly bay doorway`. Require a matching qualifier if supplied.
Plan and receipt ID selectors stay world-wide. Use a full name as the stable editor
identity, independent of file moves. A presentation label can be local within an
assembly. Never rewrite prose, extension payloads or a finding's quoted source.

## Locks and extensions

Use `schemas/lock.schema.json` unchanged for `world.lock`. Copy existing
bytes, including formatting, or preserve absence as the empty lock. Keep the same
`components` and `libraries` maps, dotted IDs and `sha256:` fingerprints. Verify
every resolved jar or library against the lock and existing dependency and API
checks. The lock selects the identical bytes in the new store. Preserve library
internals, including a design file named `site.ae` inside a library. Never relock,
download, repackage, infer upgrades or silently drop a missing part.
A refused lock or incompatible part blocks
only operations that need it. Run compatible parts through the existing
worker with one assembly view. Apply, check and
rollback remain independent of extension code.

Keep published classes, modules, signatures, default methods, wire values and
registration contracts. In particular, `Name` still admits one local name. Pass
the local segment to `Element.name()`, `elementOrDefault`, typed name reads,
peers, tools, reports, solver subjects and design edits. Bind returned names in
that same assembly. Never pass `bay.doorway` to an old `Name` constructor.
Builders, fits and peers see local names. For a typed qualified reference,
preserve the old local `Element.digest()`, `digestOf(type)` and
`dataFileDigest` answers. Keep paired private files and their anchors,
supersessions, pending returns and verified transfers together.
Give the part the same settings, paths, files, bounds, dimension, protections,
snapshot, checks and omissions. Preserve local canonical member text for extension
digests. Translate references by declared type at the boundary. Opaque bytes and
strings remain opaque. An incompatible extension refuses before any job, plan or
world write. A 0.5 extension never opens the world format itself.

The published vocabulary at 74f201de includes the following references to
“site”. Update user-facing descriptions to say assembly or world as appropriate.
Keep any binary names and values that callers use.

* `extension-api` describes site scope in `Element`, `Member`,
  `MemberPresentation`, `RecordValue`, `Registry`, `Setting`,
  `SettingsDeclaration` and `lowering.Form`. The settings group and inherited
  values are the effective group of the current assembly.
* `authoring-api` uses it in `Axis`, `DesignEdit`, `LoweredSlot`, `Problem`,
  `Session`, `SnapshotWorld`, `Solution`, `StopSubject`, `SurveyProblem`,
  `SurveyProposal`, `Tool` and `ToolView`. Preserve the same bounded capture,
  local path rules, read restrictions and validation. The old prohibition on
  editing `site.ae` becomes a prohibition on editing either header.
* The exported `authoring.SiteSettings` class and the `ElementValues.element`
  overloads and `peer` accepting it retain their descriptors. Supply the effective
  assembly settings. Keep existing `SiteSettings` constructors. New methods or
  types are additive. A published jar needs no rebuild.

### Published Studio modules

Keep the `studio-api` binary contract. Studio supplies a read-only
view of one assembly with local names. Its virtual `site.ae` combines
the two headers in the old shape. Its `ae.lock`, `.ae/libraries/<digest>/`,
design files and `data/` appear at their old paths. Check the path
mapping and resolve each read against current content. `readText`
reads the file on disk. `readDesignText` reads the open editor's
current text, including unsaved changes, or the disk text if closed.
Preserve the original exceptions and logical paths. A missing file
raises `NoSuchFileException` and listing a file as a directory raises
`NotDirectoryException`, both naming the old path. Never materialize
a legacy root. Preserve library and kit discovery, including exclusions
for `site.ae`.

Translate paths in both directions for `Jobs`, `ProposedEdits`,
`SiteFiles.list` and `checkpointStore`. Validate proposed changes against
the world before publishing them. Refuse creation of a new `assembly.ae`
design, just as for `site.ae`. Only an existing mapped design can receive
an edit at that logical path. Move each module's private
`.ae/<name>/` store byte for byte to `.ae-world/studio/bay/<name>/`.
A module sees its own store through the old path. Preserve private
contents without interpreting them. Refuse ambiguous names or conflicts
with managed paths. Report unreadable libraries and kits.

## Solved data

A solved file belongs to its assembly and bound element/member pair. Retain the
`AEJOBDAT` version 1 framing (eight ASCII bytes, version byte, four-byte big-endian
context length, canonical context and payload). Do not search and replace inside
a payload, context or private store. In `.ae-world/bindings/<assembly>.json`, store
the full binding outside those bytes, keyed by the assembly-relative data path. The value is
an object with exactly `file` (fingerprint of the complete file) and `bindings`
(sorted unique pairs of full element name and local member name). For example,

```json
{"data/solved/front.solved":{"bindings":[["bay.front","shape"]],"file":"sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}}
```

The example fingerprint illustrates spelling. Derive pairs from the checked binding,
including all legal consumers of a shared file. Do not guess from a basename.
Missing, additional, changed or transplanted bindings cannot establish freshness.
Keep the existing reserved-directory walk. A file under `data/solved/` with
no declared slot gives AE2342 `not_accepted` at that path, even if a scope
entry claims it. Inspect all files, including library entries. Refuse
conversion on that finding and leave the source untouched. An explicit
solve or validated import publishes the file and its binding together,
with recovery before use. Rebind on an explicit move. Library solves
remain under the immutable library's identity and are checked
in the consuming assembly. Preserve recorded observations and check them normally.
The scope table does not grant freshness or waive evidence checks. Interpret typed
local identities in a legacy context through its bound assembly. New context
versions must declare their format and required features before reading a payload.

### Accepting a survey

A world survey names the initialized assembly in `ae/job/start`. Its data and
design changes end in exactly one `surveyGuard` with version 1, job and
fingerprint. The worker retains the checked proposal and original capture
identity in the job's `survey.json`. The fingerprint covers canonical JSON
with `evidence` (the proof's fingerprint) and `result` (the complete result
before the guard). Submit this one result and the current open buffers to
`ae check-solve`. It verifies the scope, layout, staged bytes and every
destination under the same rules as a site survey. A newer capture, a changed
setting or an unrelated design edit alone leaves the offer eligible. Apply all
changes together as one reviewed edit with one undo. See the survey-jobs
fixture for the acceptance rules.

### Accepting a solve

Every world offer requires `ae check-solve`. If `.ae/solver-store-accept.pending`
exists in a world, refuse acceptance and name the folder before reading the review.
Leave the journal untouched. Its paths describe the original site, so neither
Studio nor `ae` may replay it in the world.

In each member's `documentChanges`, place exactly one `solutionBindings`
operation immediately before the final
`solveGuard`. Its five fields are `kind`, `oldUri`, `newUri`, `previousFingerprint`
and `fingerprint`. The URIs are absolute file URIs for that member's
`.ae-world/jobs/<job>/bindings.json` and the open assembly's
`.ae-world/bindings/<assembly>.json`. Both fingerprints cover exact file bytes.
Use JSON null for an absent prior table only. An existing empty object has its
own fingerprint.

Derive the table from the final checked design and staged solutions. Each job
stages the same canonical UTF-8 JSON without a trailing newline. The guard
covers the ordered set and every operation. Recheck the original capture,
all staged files, the complete table and its prior fingerprint before approval.
Refuse a missing, repeated or misplaced operation, a different destination,
or a disagreement between members. A client that cannot interpret the
operation refuses the entire offer.

The publisher verifies the staged bytes and writes the table once in the same
recoverable transaction as the solved files. Compare the prior fingerprint
again immediately before moving the table into place. On a mismatch, refuse
with a finding identifying the changed table and asking for a new solve.
Recover the entire transaction before use. Undo and checkpoint restoration
restore the table with the solved files or refuse if it has changed.
A later standalone acceptance uses the same checks and writing order.

## Plans and history

With [shared claims](shared-claims.md#planning), a distant assembly can
cost just a header read and the nested-world check for design inputs.
For history, a new shared plan checks the entire inventory under the
lock and can omit disconnected requests and claim files under the
[selection rules](shared-claims.md#history-selection-for-planning).
Planning shares evidence only for that run. Apply checks the full
history again under the lock before starting a transaction. Worlds
without shared claims keep their existing history checks.

Use the existing plan schemas with these changes for format 2. Require
`format:2`, `world` and `assembly` in the manifest. Use full names for every typed
element field, including `elements`, `releases`, cell owners and co-owners,
contenders, and `downgrades.json`. A release can name only an element of this
assembly. Keep null owners, role identifiers, report names, view names and
uninterpreted report data. Preserve the position, dimension, stage, unit, mask,
ordering, support, protection and blocking rules. Use `data_files` paths from the world root,
`bay/data/...` or `.ae-world/libraries/<digest>/data/...`. Validate
each path against the selected assembly. The plan reader rejects missing or
inconsistent identity, a foreign owner or a plan in the wrong store.

Compute `model` as in `ModelHash`, hashing the canonical sorted array of
[path, fingerprint] pairs. Use paths from the world root for `world.ae`, the
assembly header, designs, library designs, bound data and applicable solution
bindings. Use canonical design fingerprints and exact data fingerprints. For
`.ae-world/bindings/bay.json` include only entries for bound paths.
Keep existing lock and registry validation. A new model fingerprint can differ
after a move. Legacy plan fingerprints continue to describe their original inputs.
For historical design comparison project the old inputs with their old paths and
header spelling. Use `legacy.design_paths` where present. Preserve the
original canonical site header in the archive.
Recognize the original binding only when all projected inputs match. Otherwise
report a difference or unavailable evidence under the existing check rules.
Never substitute a new model hash into an old plan.
Check the old header for semantic equivalence first. The legacy projection
retains its original member order, comments and omissions. If the new
headers differ in meaning, do not reuse that projection. Qualification in
new source changes the model hash even when the local extension digest is
identical.

As in `PlanReader`, hash canonical manifest members except `plan_id` and `info`,
including the new identity and all covered file hashes. Use `p-` plus the first
16 lowercase hex digits. A prefix must select exactly one plan across both
namespaces. Refuse a collision between distinct plans. Preserve historical plans
for check, replay and rollback only. Never apply a legacy plan directly.

### Live inspection

Resolve a plan ID once across both namespaces. Its render directory is
`.ae-world/plans/<id>/renders/` for a new plan or
`.ae-world/history/legacy/plans/<id>/renders/` for an imported one.
Keep existing render names `{iso,top}.{before,after,change}.png`. The
inspection records live at `.ae-world/reviews/<id>.json` for apply and
`.ae-world/reviews/<id>.rollback.json` for rollback. A receipt's own
`review.json` remains the captured evidence of its original operation.

Import the old `.ae/reviews/` records and plan images byte for byte.
For an imported record only, map a checked `.ae/plans/<id>/renders/<file>`
to the historical render directory for that exact ID. Keep its original
path in the record. New notes use the full world-relative render path,
including the legacy namespace when inspecting an imported plan. New
notes replace only the requested record. Never accept an arbitrary path,
a mixed namespace or a render for another ID. A legacy path is valid only
for the imported record with its original fingerprint. Missing old evidence stays missing.

Use the existing inspection schema with these path rules. A fresh note
reads the checked plan, including a historical plan for rollback, and
records its `info.snapshot`, reviewer, plan ID and sorted distinct render
paths with exact byte fingerprints. A rollback note admits only before
images. Live apply checks the plan ID and snapshot. Live rollback checks
the receipt's plan ID, the rollback record and its before images, retaining
the existing rule that rollback itself needs no plan or snapshot comparison.
Read the record once and hash each listed regular file at its resolved path.
Refuse a missing or invalid record, a missing image or a changed fingerprint
before preparing a receipt or sending a transaction. Retain the exact
accepted record bytes in the new receipt. Never use an apply note to
authorize rollback or silently regenerate a changed image.

Keep one instance of each snapshot or registry dump keyed by its existing digest.
Preserve tiled manifests, tile geometry, tick, dimension, fingerprints and snapshot
selector rules. A selector must match the assembly dimension and requested coverage.
Never substitute a snapshot of another dimension. Preserve all history evidence
needed for replay, including snapshots used for drift acceptance. Pruning cannot
break a surviving reference. Rebuild editor and render caches from authoritative
inputs. Do not import worker checkpoints or permit a 0.5 job to resume.

The world owns one receipt sequence, one index and one recovery lock.
Hold the lock through reconciliation, validation, publication, receipt
allocation, submission and index commit. Keep the existing durable
pending-index and publication protocols under `.ae-world/`. Settle before
planning, applying, rolling back or converting. Keep `r-` and 12 decimal
digits, continue above the greatest existing
receipt, include failures and index-only changes, and never reuse an ID. Refuse
exhaustion. A new receipt extends `schemas/receipt.schema.json` with required
`format:2`, `world`, `assembly`. The optional `ae_version` records the
release that prepared the entry, including failures, rollbacks and index-only
changes. Preserve it through recovery and state changes. An absent version
displays as unknown. Exclude it from prefix fingerprints and all decisions.
Its assembly must match the applied plan or
the target receipt of a rollback. Its checked plan and stage identify its owners.
Do not duplicate an owner list in a request. Preserve transaction keys, request
fingerprints, server binding, transaction results, support positions, release and
confirmation chunks, water permissions, review, retry and rollback evidence.
The request dimension, or the receipt dimension for an index-only change, is
authoritative for all positions. Keep the original receipt for a completed apply,
including its linkage to any later undo.

### Ownership and rollback

Keep the existing numerical chunk format in `ownership/`. The
format 2 manifest adds required `format:2` and `world`, and replaces element
keys with full names. Keep the role table, counters, chunk paths and fingerprints,
receipt pointer and all live and retired records. A chunk path includes the
dimension. Resolve primary and co-owner IDs through the same checked table.
Keep roles as resource IDs and their existing class and scope checks. A new
acceptance extends `schemas/index-acceptance.schema.json` with `format:2`,
`world` and full element and co-owner names. Preserve the receipt, snapshot,
dimension, tick, expected and found states and post-change manifest fingerprint.
Acceptance has its own world-wide sequence. Never allocate a fresh owner ID
just because the name gained a prefix.

If one element gives up a cell and another sets the same block there,
the plan records neither a write nor a confirmation. The index keeps
the original owner.

Before a rollback, settle pending work. Validate the receipt, target server,
stage and inverse, then check all later surviving applies in the world, regardless
of assembly or owner. Match by dimension and position, including ownerless
writes, confirmations, adoptions, releases, shared records, retirements and
replacements. A later claim or write on a cell that would change blocks the
undo. Include the cells a later request did not write but lists as supports.
Use the original request and recorded supports, including supports for hanging
and attached cells. Check later writes at released positions even when no
owner remains. Use both request evidence and checked index records. Distinguish
an indexed claim from a write and preserve current refusal precedence. A block
in another dimension at the same coordinates is independent. A later failed
or fully undone apply is no longer a blocker. Unsettled or unprovable history
refuses the operation.

Report the blocking receipt ID, its assembly, the dimension, position and cause.
For multiple blockers show all in receipt order and identify the most recent
one to undo first, respecting the stage order. A rejection creates no rollback
receipt and sends no transaction. For an eligible rollback retain existing
live checks, atomic units, running water and partial reversal rules. Restore
exactly the preceding records, including shares. Record the reversal under
the next receipt ID. Never recompile or edit designs during rollback.

After reconciliation a settled rollback uses the recorded request,
receipts and checked index. It can succeed without the original plan
or its server journal. Preserve the usual block pack, server and live
inspection checks. An unfinished apply can still require its plan
during reconciliation. A missing plan alone is not a rollback refusal.

### The legacy boundary

Treat a converted site as a single immutable source of local names. The
`legacy` object in `format.json` contains optional `design_paths` as
defined above and the required fields `assembly`, `receipts` and
`acceptances` (the last old sequence numbers, zero if empty), `manifest`
(the exact fingerprint of the old index manifest, or null if absent),
`archive` (fingerprint of `undo.pack`) and `plans` (map from every old plan
directory ID to its manifest fingerprint, or null if that manifest
was absent). A receipt may name a plan whose directory was already
missing. Report the gap without inventing a directory or map entry.
Keep failed, reversed and index-only receipts. Verify original
fingerprints of available evidence. Preserve old gaps and the
operation-specific refusals below. Bind legacy
plans and records only through this boundary. Never infer a scope from a
current design, path or prefix.

Move original plan directories into `history/legacy/plans/`. Keep old receipts
in the one `history/entries/` sequence and old acceptances in `ownership/accepted/`.
Preserve original bytes, including any review or request. Read each legacy
object with its existing schema and map every typed local name to
`legacy.assembly + "." + name`. This includes removed elements, historical
owners, co-owners, release and acceptance records and names found only in a
plan. Old receipts keep their ID, plan ID and original index digest. Legacy
plans and requests never become new transactions. If a new rollback reverses
an imported apply, derive its effective status from the new reversal receipt,
without editing the imported bytes. Match the target and verify the inverse
once. Preserve the old prefix projection used by `ReceiptStore.prefixReceipt`
and `OriginalBlocks.Prefix`, including normalized done states and acceptance
boundaries. A qualified display or a new reversal cannot silently replace an
old prefix fingerprint.

Copy `index/` into `ownership/` with the available bytes intact.
Write `ownership/scope.json` with exactly `manifest` (the old fingerprint) and
`elements` (the full-name table). For an absent index write neither file.
If a present index lacks a usable manifest, preserve its bytes and
original refusal. Never synthesize an owner table.
Validate equality with the complete, one-to-one qualification of the old
manifest. Use that table for every ownership query, including release
calculation. The first subsequent index mutation writes a format 2 manifest
with the full table, retaining IDs and counters. Remove the live scope
sidecar in the same recoverable commit. The old digest remains historical
evidence. Never reinterpret an unqualified manifest as a format 2 manifest,
accept an absent scope, or bind a new receipt to the old table. Record
the exact new manifest fingerprint in the new receipt or acceptance.
Read only a settled index.

## Conversion and undo

### Preview before any change

Preview and confirmation use the same data in Studio and the CLI.
`ae world convert --assembly bay --preview --json` and
`ae world undo-conversion --preview --json` return
`{"preview":<object>,"fingerprint":<digest>,"server":<status>,"free_bytes":<size>,"client_refusals":<list>}`.
The fingerprint is
`sha256:` plus the lowercase SHA-256 of the canonical UTF-8 preview
object alone. The preview requires these fields.

| Field | Value |
| --- | --- |
| `format`, `operation`, `root` | 2, `convert` or `undo`, canonical absolute root |
| `world`, `assembly`, `dimension` | Old site name, selected assembly and resource ID |
| `inputs` | Map from every managed input path to its exact fingerprint, null for a directory |
| `moves`, `create`, `remove`, `unchanged` | Ordered source and destination pairs, then sorted path lists |
| `archive` | Object with `path` and `bytes` |
| `outputs` | Current plans, receipts, snapshots, reviews, solves and ownership paths |
| `names` | Map of local to full names, including historical identities |
| `plan` | Object with `status`, `writes`, `confirmations`, `releases` and `disowned`, using null for unavailable results |
| `warnings`, `refusals` | Ordered objects with `path` and `reason` for stable Engine findings |
| `undo`, `block_writes`, `server_changes` | Undo limit as text, 0 and false |

Report the lock, solved bindings, conflicts, missing evidence, available
space, operation recovery and separate-copy warning. Use code point order
for paths and names. Never include credentials or volatile timestamps.
The preview writes nothing, including locks and jobs. Show the person
the data and require explicit `--confirm <fingerprint>` for the exact
operation. Recompute under the operation lock. Refuse a changed fingerprint
or any refusal before moving inputs.

The CLI text preview shows the number of entries in `preview.inputs`,
including directories. It groups moves by directory, shows what stays in
place and counts files moved, created and removed separately from directories.
It reports each warning and refusal on its own line with its path, explains
the limit on undo and states that the operation changes no blocks. When
confirmation is available, the last line is the command to run in the
displayed root with the exact fingerprint. A blocked preview omits that
command. Text confirmation and recovery show the outcome and its reason.
Confirmation and recovery report one running
`entries <done> of <total>` count on standard error. The total comes from
that input inventory, or the sealed `before` inventory during recovery.
Each entry counts once, even if it is moved, checked or removed more than
once. An interactive terminal can show every update. Redirected output
and unknown standard error destinations receive a newline every 250 entries
and at completion. The CLI uses this fallback when it can only detect the
standard input and output terminals. A refusal, a settled root or cleanup after journal
retirement has no entry count. Clients must not parse standard error.
With `--json`, standard output remains one canonical object. Progress is
outside the preview and its fingerprint.

Outside the fingerprint, `server` gives configured target names and
read-only status, and `free_bytes` gives available space at the staging
location. Use null for unavailable information. Studio supplies its own
ordered `client_refusals` with `path` and `reason`. The CLI returns an
empty list. These values cannot change the fingerprint, directly or
through a warning or refusal in `preview`. A server going offline alone
does not prevent confirmation. Recheck space and client refusals before
proceeding. Insufficient space blocks conversion. Studio must withhold
confirmation while any client refusal remains.

Undo ends at the first change to authoritative inputs, including a design edit. Say this in the
preview and in Studio before the first save. Studio checks its external
records for unfinished applies. Mark old checkpoints and window state
as belonging to the old site. Never restore a checkpoint with old paths
into a world. Offer it again only after undo.

`ae world convert --assembly bay --confirm <fingerprint>` runs once at
a 0.5 root. The original site name becomes the world name. Refuse invalid,
colliding or reserved
names. Use a single settled source. Close editors, workers and all old
writers first. Require a stable, exclusive tree, no pending publication,
job, fetch, journal, transaction, unmerge or unresolved receipt. Resolve
unfinished work before conversion. If the preview finds a pending index
update or unsettled receipt, name the affected path and tell the user to
finish that work with ae 0.5.2 first. Run the same checks
as 0.5.1 for each operation. Missing evidence that 0.5.1 tolerates
does not block conversion. Preserve the exact available bytes and
report gaps in the preview. A missing plan, jar, snapshot, index,
receipt or review cannot be inferred or fabricated. Preserve the
original outcome of open, plan, check and rollback independently.
For example, a missing jar can prevent planning while check still
works. A missing historical plan can prevent a fresh note while a
valid existing rollback note remains usable. Refuse an operation
whose required evidence is absent. Reject mixed histories, unsafe
paths and unresolved transactions. Convert one site at a time into its own world.

Check each original `.ae/jobs/serve-N` ledger with an exclusive lock on
the existing file. If a session holds one, close it and retry. Preview
releases its locks without creating any files. Conversion checks again
and holds every ledger through publication and cleanup, including after
renaming it. An unlocked empty ledger records no jobs. Archive it with
the other original files and restore it on undo. A nonempty ledger still
requires complete registrations and terminal results. Refuse partial
records and unregistered jobs.

Convert the old header by moving dimension and bounds into the assembly
header, retaining uses and language in the world header. Write both headers
in the canonical form of `ae fmt` so formatting them preserves their bytes
and the evidence for undo. Accept the exact original header projections
of earlier conversions when checking their recorded inventory. Move the original
design files, including settings and views, under `bay/` without changing
their bytes. Keep relative names except for the mapped `assembly.ae`.
Move data, private and solved files, the lock,
components, libraries, snapshots, registry, protections, plans, receipts
and index as above. Keep the current protection boxes and identity. Keep
unrelated files, repository metadata and connection configuration in place.
Account for every managed input. Refuse unresolved path conflicts. Exclude
transient locks and derived caches from the live world. Archive their
original bytes if removed. Never convert by editing
a checked file in place.

The archive is a single regular `undo.pack` file. Use the eight ASCII bytes
`AEUNDO02`, an unsigned big-endian 64-bit length, a canonical JSON array
of entries and their concatenated file bytes. Entries are sorted by original
relative path, with exactly `path`, `kind` (`directory` or `file`), `size`
and `fingerprint`. Directories have zero size and null fingerprint. Check
all sizes, paths and digests, reject duplicate or conflicting paths, short
reads, trailing data and unsupported entry types. Preserve empty directories
and exact input bytes. There is no runnable tree inside the root, no
automatic unpacking and no legacy aliases. Only undo may restore the
archive. Store the archive fingerprint in the legacy record. Keep a
separate immutable conversion inventory of the published files and their
fingerprints in `.ae-world/conversion.json`, excluding itself. Its exact
fields are `format:2`, `world`, `files` (relative path to fingerprint) and
`directories` (sorted unique paths). Include `world.ae`, the complete
managed tree, scope, archive and header. Retain this inventory as the undo
baseline. Validate its agreement with the archive and deterministic
conversion before undo. Do not include secrets in either inventory.

Before publication compare the available bindings, settings, fingerprints,
observations, owner records, original answers and rollback dependencies.
When both clients can plan on the same snapshot and registry, compare
the results block for block. Otherwise report the unavailable comparison
and reason in the preview. Preserve the original operation-specific
findings. Do not require a historical plan or a new capture to convert
a site that 0.5.1 can use. A fully built unchanged
design with a matching post-build snapshot must give zero writes, zero
releases, no disowned element and no new blocking finding. Preserve the
original confirmations, including in-place adoptions. Confirmations alone
do not make the plan applicable. Keep the existing already-built findings.
A pre-existing edit, drift or stale solve must remain visible. Never manufacture an empty plan
by dropping obligations or assuming a pre-build snapshot is current. No
game write, transaction, protection update, new receipt or new ownership
merge occurs during conversion.

### Interruption

Use a root operation lock and same-filesystem staging outside the root.
Require atomic rename and file and directory sync. Reject conflicting
staging, concurrent changes, unsafe names and nested mounts. Readers
check the marker and journal before opening either format. Stage only
packed restoration data and non-site files.

The sibling directory is `.<root-name>.ae-conversion/` and the root marker
is `.ae-conversion`. The marker contains the sibling directory's name.
The canonical `journal.json` records `format:2`, `direction` (`convert`
or `undo`), `root` (canonical absolute root path), `before` and `after`
(sorted inventory entries as in the archive), `moves` (ordered triples of
source path, destination path and expected fingerprint), the fence and
the ordered cleanup list. Move paths are relative to the parent of the
root, confined to the named root and sibling. Reject any other target.
Sync the complete journal before the first move and never rewrite it.
The canonical `progress.json` records `journal` (the fingerprint of the
complete journal), `decision` (`prepare` or `commit`), `phase`, `cursor`,
`intent` (the current triple or null) and `seal` (the fingerprint of
the other fields). Atomically replace and sync it and its parent before
each announced step. Change the decision only after verifying all staged
files and quarantine moves. A journal without progress means no moves
yet and requires the intact original inventory. Refuse progress without
the journal, a wrong seal, unknown phase or inconsistent cursor. Compare
the evidence at the cursor with the inventory before proceeding.

Reserve `.<root-name>.ae-conversion.complete/` alongside the sibling.
Refuse a collision or the presence of both directories. Once the verified
target and final removals are complete, sync `complete.json` with the
root, target inventory, original accept lock entry if present and
fingerprints of the journal and progress.
Atomically rename the sibling to the completion directory and sync its
parent. This directory authorizes only removal of the verified remaining
progress, journal and completion record in that order, then the empty
directory. Check the target again and refuse foreign or changed files.
Keep ordinary readers fenced until the completion directory is gone.

### Fence old writers

An interrupted Studio accept can leave `.ae/solver-store-accept.pending`.
Refuse conversion before inspecting or archiving its contents, even if the
journal is empty, unreadable or from an unknown version. Name the folder and
tell the person to open the site in the client that started the accept, let
it finish or put back the accept, then convert again. The client can settle
it on the original site only.
Refuse undo and conversion recovery if the folder is present. Never restore
one from an archive or publish one from an interrupted operation.

Studio accepts and their undo, conversion and conversion undo all take the
same exclusive `.ae/solver-store-accept.lock` in either layout, including
new worlds. Require an ordinary `.ae` directory and a single regular lock
file. Check the layout and absence of a pending accept again under the lock
before writing. Hold it through the whole transition, including recovery.
When the lock is absent, check for the pending folder before creating anything.
If it appears before acquisition, refuse and leave the new empty lock in place.
Preview never creates a lock.

Keep the lock inode in place, even on refusal, rollback, undo and cleanup.
An existing lock keeps its original bytes in the archive and at its path.
A newly created empty lock and its parent are incidental to the confirmed
inventory. Keep them in place so a waiting client still uses the same inode.
Verify the original accept lock before recovery changes any files, including
after publication and during completion cleanup. Refuse a missing or changed
original lock without recreating it. Even if the index lock has been retired,
take the accept lock before completing cleanup.

A missing `site.ae` alone does not prevent old apply or rollback. Both
take the legacy index lock and check the receipt store before any mutation.
Hold that lock across the transition and preserve its inode. After any
necessary creation of the lock and receipts directory, the first change
to the exposed inputs is atomic publication of a regular file
`receipts/.ae-conversion`, with the root marker's exact contents. Create
the receipts directory if absent. Old `ReceiptStore.readStore` rejects
every non-receipt entry, so `IndexFiles.settled` refuses even when all
the original receipts remain present. Sync the fence and parent before
moving a single input. Publish and sync the root marker before the
first move. The sibling journal records the fence identity,
whether its parent existed and the expected bytes. A stale fence without
a matching journal requires recovery, never automatic deletion.

Keep the fence through conversion, undo and recovery. Quarantine plans
and receipts first under numbered non-site names. Never move their parent
with the fence. Preserve the legacy lock inode. Restore from the checked
pack under the same fence. Stop old writers before starting, including
clients that have already loaded a plan.

Check the conversion fence before and after reserving a serve ledger,
before recovery or work. A session that encounters the fence releases
its own reservation. Old clients can start without checking this fence,
so keep them closed until the operation finishes.

Record and sync intent before each move. Move only managed paths. Sync
both parents and verify bytes and parent identities. Keep the journal
and marker through cleanup. Record the verified target and enter a
durable `cleanup` phase with the ordered list of quarantined files and
directories, deepest first. For each entry sync a deletion intent naming
its exact path and fingerprint or empty directory. Delete only that
verified entry, sync its parent and advance the durable cursor. On
restart an absent entry is allowed only for a completed deletion or
the current recorded intent. A present entry must still match. Never
replay a completed move by requiring its deleted source. Refuse any
unclassified or changed file. After verified cleanup record completion,
remove the fence and any temporary empty parent, then remove the root
marker and finally retire the sibling through the completion directory.
Sync each removal. A restart
after completion verifies the target and finishes only the outstanding
removals. A fully restored original may then be opened by old clients.

When restoring a serve ledger during undo or rollback, create its name
with a hard link that cannot replace a concurrent registration. Sync
the destination parent before unlinking the private source and syncing
its parent. Check support for links, inode identities and link counts
on the transaction filesystem before starting. During recovery accept
both names only for the current recorded restoration intent, with exactly
two links to one regular file and the expected bytes. A different file
at the destination requires closing the client and resolving the conflict
before retrying recovery. Preserve both files.
An incidental legacy `.ae/index/lock` is outside the new store. Preserve
its inode throughout conversion and restore the original lock if present
on undo. On recovery before commit restore the
complete original inventory before removing the fence, including when
the interrupted operation was undo.

| Interruption | Recovery under the same lock |
| --- | --- |
| Before intent is durable | Original tree is intact. Discard only verified private scratch. |
| Before the durable commit decision | Restore the original inventory, reversing completed moves. |
| After commit, before the new header appears | Finish publication from the checked staged bytes. |
| After publication or during cleanup | Verify the target and resume the recorded deletion cursor and final removals. |
| Missing, changed or ambiguous evidence | Refuse both normal opening and automatic recovery. Report the exact path. |

Before cleanup, match each move's fingerprint on exactly one side.
Recovery is idempotent. Never infer the decision from the visible header,
expose both headers or discard an unclassified file.

`ae world undo-conversion --confirm <fingerprint>` restores files only. Require the
checked archive, the exact conversion inventory and unchanged authoritative
inputs. The only additions allowed for opening and drawing a world are

- An empty `.ae-world/jobs` directory.
- The directories `.ae-world/scene`, `.ae-world/scene/tiles` and
  `.ae-world/scene/cells`, with only the scene files below.
- Canonical scene tiles in `.ae-world/scene/tiles` and canonical design cells
  in `.ae-world/scene/cells`. Require the corresponding file format, including
  array lengths, and a name of 64 lowercase hexadecimal digits followed by
  `.json`. For cells the digits must match the file digest. For tiles they
  name the request key.

These additions must be ordinary directories and single regular files.
Include them in the preview, confirmation and recovery inventory. Remove
them on undo. Every entry present at conversion must still match exactly.

Refuse later applies, including index-only changes, rollbacks,
drift acceptance, pending work, changed plans, designs, data, locks or
history, even if the visible blocks match. Report the first differing path
or receipt. Refuse any collision with stray legacy files. Explain that undo
restores the old file bytes and old clients' ability to open them. It does
not reverse blocks, remove server records or change server policy. Never
silently truncate the history.

## Compatibility and server writes

Direct 0.5.0 and 0.5.1 clients find no old plans, receipts, index or
active lock. They must never change blocks, history or ownership from
the converted root or a nested path. Old clients can leave incidental
jobs, snapshots, locks or `ae.lock`. Ignore or report these separately.
The guarantee rests on file layout and the transition fence.

A new Engine cannot run ordinary commands on an unconverted site. Before
upgrading, tell the user that planning, applying and rollback require
conversion. Opening an unconverted site and inspecting it both give this
message:

```text
This folder is a site from ae 0.5. This version works with worlds. Run ae world convert --assembly <name> --preview to see what would change; <name> is a name you choose for the design.
```

New versions of ae may inspect, preview and convert the old root.
Never convert on open.

For `ae plan`, `ae solve --stale` and `ae solve` with a local element
name, an omitted `--assembly` on an unconverted site gives the same
refusal as opening that site, including the failed event with `--json`.
In a world, plan and stale solve still ask for `--assembly`. A bare
element without an assembly still gives `invalid_value`. Other argument
errors keep their usual precedence.

### Studio handshake

Before starting `ae serve`, Studio runs `ae world inspect --json` at the
selected root. This is a single read, independent of the server. It
never acquires a write lock, recovers work, starts a job or changes files.
Return one canonical JSON object. For example,

```json
{"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
```

All fields are required. The Engine lists supported read and write
formats and the supported features required by this world. The root lists its required
features and assemblies in name order. Both feature lists are empty for an ordinary world.
The `kind` is `world`,
`convertible`, `interrupted` or `invalid`. For a site return its name
in `world`, empty assemblies, path `site.ae` and the conversion message.
For an interruption return the affected path, reason and operation
(`convert`, `undo` or `activation`). For an invalid root return its first reason and
path. Use null for unknown identity or absent reason or operation, and
empty arrays for absent lists. A world with unsettled work identifies
the operation and pending path, such as `apply`, `rollback`, `index`
or `publish`. The `settlement` field names the command to run.
Use `ae world settle` for unfinished world work. It reconciles the
recorded operation under the world lock without starting a new apply
or rollback. Unsettled work blocks planning, applying, rolling back
and converting. Studio can still open the world for editing, checking
and solving, including when the server is offline. Those operations
retain their own input checks and do not require settlement first.

An interrupted activation closes the entire root, including editing,
checking and solving. While `.ae-world/.activation-pending` exists,
report `interrupted` with operation `activation`, the marker path,
unknown world identity, empty assemblies and features, and settlement
`ae world settle`. Commands that encounter the marker direct the user
to run that command at the exact world root. Only there may settlement
resume the recorded activation before ordinary discovery. It uses the
existing locks and checks the complete decision and retained evidence
before making changes. Refuse damaged or competing evidence. Recovery
loads no extension and contacts no server. After successful recovery,
another settlement with no pending work reports nothing to do.

Use `ae world recover` only for an interrupted conversion or undo.
That root remains closed until recovery completes. Otherwise set
`settlement` to null.

Require `initializationOptions.ae` on `initialize` to include
`{"worldFormat":2,"world":"hall","assembly":"bay"}` for this example.
For a world with required features, also require the exact sorted list in
`initializationOptions.ae.features`. For an empty list allow omission or
`[]`. If the required list is omitted or the supplied list differs, refuse
before recovery, jobs or edits with this message.

> This world needs a newer client. Your files are unchanged.

Check these before recovery, job ledger creation or edits. If the client
omits the handshake or sends an unsupported format, return this message.

> This world uses world format 2, and the app that opened it doesn't support that. Update the app. Your files are unchanged.

If the world or assembly differs from the inspection, report the mismatch.
Name the first compatible Studio version in the release notes and release
Studio with the new reader first. A new Studio refuses an old Engine's
missing inspect command or malformed response before starting a session
and reports the required Engine version. A matching pair uses the existing mod.

### Server compatibility

World format 2 changes only local files. Use exactly the 0.5 requests, server
selection, transaction keys, expected-state checks, protections,
recovery and rollback. Publish the old site name as the protection
identity. Use the existing request schema and key derivation with the
selected plan and receipt IDs. A new plan ID can change the key. Keep
the existing protocol negotiation and fidelity cleanup,
including the empty restore request and automatic restoration on restart.
Existing mods remain compatible. Conversion makes no server change.
Index-only rollback and drift acceptance still work offline.

A separate old checkout can submit a fresh plan and overwrite a cell.
The server cannot distinguish it from another site. The transaction
body has no site identity. The world sees a mismatching state as drift
on a fresh snapshot. It imports no receipt from the other copy. Keep
the usual expected-state refusals.
