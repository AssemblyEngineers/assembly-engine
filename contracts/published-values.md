# Published values

This is an internal proposal, including the single-assembly format.
The records and activation protocol may change before release.
No public command enables `published_values`. The activation steps below
describe proposed behavior.

The [fixtures](../engine/conformance/fixtures/published-values/) give the
questions, observable answers and review outcomes for the example component
`test.spark`.

## Scope

The [world contract](worlds.md) defines the format 2 layout. Published
values are an opt-in feature for local reads within one assembly.
The default feature list is empty. A declaration, question or solved
file cannot turn the feature on. Refuse use without `published_values`
in `.ae-world/format.json`.

Both `published_values` and [`shared_claims`](shared-claims.md) may be
enabled in the same world. Each value still belongs to one assembly.
Neither a peer query nor a written reference can read a value across
that boundary. A world with only `published_values` has one assembly.

Follow the [Studio handshake](worlds.md#studio-handshake) before enabling
this feature.

## Enabling published values

When a component requires published values, `ae component add` previews
the change to the world and asks for confirmation. Use `--replace` for a
component already in the lock. Explain that the world will require the new feature,
that older versions of ae and Studio cannot open it, and that undoing
a conversion will be refused. Confirm the component change and the
addition of `published_values` to the sorted feature list together.
Keep every other enabled feature. Refusal or cancellation leaves the
lock and world declaration unchanged.

If a component already in the lock requires the feature, the missing
feature finding from `ae plan` and `ae solve` names that component and
gives the exact `ae component add` command with `--replace` to enable it.
Never ask for this change in a world without a component that needs it.

A solver needs a fact determined by another solve, such as a set of positions.
It can discover the other element during the solve. Its design alone cannot
answer the question. A new solve can change the fact without changing the
design, or change the file without changing the fact.

## One question

The component declares publications on a kind with `ElementKind.withValues`
and identifies the solved member that supplies them. A reader declares the
defining component, name, type and exact version it understands. The reader
asks a question during a
solve. A declaration alone establishes no dependency. A publication travels
with its producer's solution and becomes visible with that solution.

For a local question the source is a peer returned in this problem
or an element identified by a written reference on the reader.
Resolve it to a full element name and solved member.
Project one declaration and one answer. Return immutable typed data only.
The Engine alone resolves the binding, checks freshness and records evidence.
The component defines the meaning. No reader calls the publisher's code.

For example, `test.spark` declares `marks` on one kind. A solver in `east`
finds `east.a` and asks for `marks`.
A change to a second value `level` alone leaves that answer current.

## Declarations and bytes

Use a local Name for the value and the existing component identity.
A component defines the value. A kind in that component or a component
depending on it may publish the value. A reader needs access to the defining
component alone. Reject claims without that dependency. A kind can publish
the same local name from distinct defining components. One kind has at most
one declaration per defining component and name, with exactly one owning solved
member. Reject duplicates, ambiguous slots, unknown types, missing versions,
versions outside 1 through 2147483647 and missing or invalid size limits.
A version identifies the meaning and representation. Change it when either
changes. Never infer it from a component release or a file version.

There are two types. `integer` is a signed 64-bit integer. `positions` is
a set of existing Engine positions. Encode each as `[x,y,z]` and order
the set by y, then z, then x. Apply the existing coordinate checks. Reject
duplicates and unsorted stored sets. Copy and sort the input set at publication.
An empty set is a value. Reject null, fractions, strings in numeric positions,
coercions and extra fields. No paths, file bytes or untyped objects pass here.

Each declaration sets an inclusive byte limit for the canonical UTF-8 JSON
value alone. The limit ranges from 1 through 1048576, with a total declared budget
of 4194304 bytes and at most 64 names per element across its solved members.
Require at least 2 bytes for a set. Check limits before allocating from untrusted lengths,
while decoding and before staging. A well-typed value above the limit
publishes only `["unavailable",size,limit]` with its exact canonical byte
count. The producer succeeds. Validate the entire output even on overflow.
For example, `[[1,4,2],[3,4,2]]` needs exactly 17 bytes. A set of n positions
needs 2 bytes when empty and otherwise 1 plus the sum of each triple's
canonical byte length plus one per triple. The 200 consecutive positions
from `[0,4,2]` through `[199,4,2]` need 1891 bytes. Never clip or sample a set to fit.

For each solved member returned by a successful solve, supply every value
declared on that member exactly once. Reject omitted, extra, duplicate,
or mistyped outputs. A solution can leave other members untouched.
Keep each omitted member's file, publications and observations intact, or
leave it unsolved if it had no file. Check its currency independently.
An omitted member cannot acquire a new publication from this solve.
There is no implicit publication from an old payload. The canonical projection
is `[component,name,version,type,limit,value]`, using the defining component
and substituting the unavailable record for an oversized value. Its fingerprint is `sha256:` and the
lowercase SHA-256 of those canonical bytes alone. Keep the publisher's identity
separate. For the example the projection is

```json
["test.spark","marks",1,"positions",17,[[1,4,2],[3,4,2]]]
```

Its fingerprint is
`sha256:2cbff2df29921e537071902f208d2ec7ecd9c0158057fb47afb83a22bb1c0bf8`.
The fingerprint of another declaration or of the complete file never substitutes
for this one.

## Discovery and authority

Keep existing peer scope, component and kind checks, reach, exclusions,
unknown-place rules and restrictions on proposals. A reader may select
names using the existing membership question or a new names-only nearby
question. For the latter, use the same raw boxes and matching rules as
`peersNear`, including its sorting and deduplication of unexpanded boxes.
Return only the ordered names. Record the exact question,
including target, component, kind and unexpanded boxes, and the complete
answer including an empty list. A peer view obtained through an existing
question still records its own digest wherever that question requires it.
The narrower question gives no view, digest or member. A reader requiring
those inputs must ask for them separately.

Only a positive result of an authorized selection in this problem grants
access to that local peer. Bind each read to its selection. Reject fabricated,
foreign, expired or self handles, including the target returned by a second
question. A bare name, an element reference or a qualified name supplied
by the solver grants no authority. Treat a returned name as authority only
when the Engine can match it to that selection in this problem. No local
query crosses an assembly. Preserve eligible library peers and their
immutable identities. A library result must pass the same checks in the
consuming assembly. A missing library solve cannot be scheduled locally.
Keep existing peer restrictions on files, kits and dependent digests.

A written reference grants access through its member and zero-based index
in design order. Use index zero for a single reference. The reader asks for
the value by its defining identity alone. Require a resolved
reference in this problem and recheck the exact target on replay. Apply the
same declaration, currency and cycle checks. A member may declare values-only
access. Its references add no whole-file digest and any attempt to read a file
through that member refuses the solve. Other members keep their existing
behavior, including whole-file digests when applicable.

## Answers and refusals

Check authority and the exact reader declaration first. For a declared
value, refuse an unknown, missing or incompatible type or version before
exposing bytes. Never choose the closest version. A malformed declaration,
corrupt evidence or unsupported format is a hard refusal. Report the reader,
peer, requested name and reason. For an incompatible version include the
expected and producer versions.

| Answer | Test | Consequence |
| --- | --- | --- |
| `absent` | The kind has no such declaration | No payload or producer wait. An optional reader may proceed. A required reader refuses the missing value. |
| `stale` | The declaration exists but the solution is missing, pending, failed or not demonstrably current | No payload. Record the unavailable answer and block this attempt. |
| `known` | A matching publication passes all currentness and integrity checks | Return the typed value, including an empty set or zero. |
| `unavailable` | A current publication exceeds its declared limit | Return the measured size and limit to an optional reader. Refuse a required reader with the producer, value, size and limit. |

An omitted question records nothing. An omitted publication on a returned
member is invalid. An old file predating a new declaration requires
a fresh solve. A missing mandatory record for a file that claims the feature
is invalid. A stale read cannot produce an accepted solution even when the
solver catches the failure, ignores the answer or offers a fallback. The
Engine enforces this at the boundary of the attempt. A failed producer never
supplies staged bytes or revives an old answer for that attempt.

## Currentness and replay

Use one frozen binding, effective components, settings, snapshot, registry
and ownership evidence for the attempt. Verify the source's complete solved
binding and context for the owning member, including current inputs, pending
proposals, lowerer refusals and transitive dependencies, using the same checks
as planning. An unrelated stale member cannot supply a value or invalidate
a current member on its own. A refusal that covers the element covers all
its members.
Missing evidence that prevents proof of currency blocks the read. Do not
make unrelated pending elements prerequisites. An unchecked proposal in this
run blocks the read, including through other readers. An earlier checked
proposal in this run can supply the answer, subject to final replay.
Another session's unaccepted offer leaves the committed answer in force.
If it commits before acceptance, replay the resulting binding under the lock.

For each selection keep the question and exact ordered result.
For each value read keep the reader and slot, origin question, source,
requested declaration and mode, resolved binding and answer tag. For a
known answer record the projection fingerprint. For absence retain the source and
requested name. For a blocked attempt retain the stale answer and reason
in run evidence. Never duplicate private source bytes into the reader's
solution. Repeated questions see the same answer in a frozen attempt.
Attach all observations of the attempt to every returned solved member.
The solver can use any answer in any output, so recording it only on the
first member would leave another output current after a dependency changed.

For review, use the following logical records. All element names in
evidence are full names. A selection uses the solver's component and an
eligible kind. The origin is the exact selection question, including its
arguments. The source is a selected peer or the referenced element.

| Question | Answer |
| --- | --- |
| `[members,component,kind]` | Ordered full names |
| `[near,component,kind,boxes]` | Ordered full names |
| `[reference,member,index]` | Full name |
| `[value,origin,source,component,name,type,version,mode]` | `[absent]`, `[stale,reason]`, `[known,binding,fingerprint]` or `[unavailable,binding,size,limit]` |

Tags and names are strings. The reader and its slot come from the enclosing
record. The mode is `optional` or `required`. The internal binding is the
full producer/member pair. Store that pair only in Engine evidence. The
solver sees the typed answer and selected peer. An absent answer has no
binding. Never store a stale answer as accepted evidence.
Use `missing` for an absent solved member and `out_of_date` when the
member's currency cannot be established. An unchecked offer in this run
blocks its readers transitively until the proposed binding passes review.
A failed producer ends the run.
Keep the actual producer in the run's wait graph. Require an exact origin
row for every value row. For `members` and `near`, require the source in the
ordered answer. For `reference`, require the exact source. Reject invented origins, duplicate rows, missing selections,
extra fields and contradictory answers.

Replay the original question against the new binding, including negative
lookups and full peer membership. Revalidate authority before following a
binding. Compare identities, declarations, answer tags and
known fingerprints exactly. An added or removed match invalidates the
selection even if all values agree. A different publisher with the same value
invalidates the read. An unrelated edit, a changed unasked value or a
new file with the same current projection leaves the reader current if
its other observations match. Replaying questions starts no solver.
Existing whole-file readers still depend on the entire file.

An optional unavailable answer stays current only while its binding,
size and limit match. A value that fits again invalidates that answer.
Replay of a stale answer can confirm continued blockage.
That comparison never proves a solution current. A stale prerequisite
blocks use until it is current. Once it is current compare the last accepted
known answer again before deciding to solve the reader. A changed answer
makes the reader stale and blocks planning until resolved. A matching answer
can clear the blockage without running the reader. Never rewrite an accepted
observation to match a new answer without a successful solve.

## Ordering and guarded progress

Extend the existing digest graph with an edge from reader to actual producer
for each known or unavailable read or declared stale wait. A selection alone, absence or
unasked declaration adds no edge. Recheck saved edges against the current binding.
Keep the existing digest edges, including defaults and lists. At element level take the union
of the edges from every member, including untouched members. A proposal
replaces only the reads of its returned members, even when it switches to
an equal value from another source.
Keep the accepted evidence until replacement commits. A changed selection
invalidates its old origin. Do not order a new attempt by an edge to a
producer that the replayed selection no longer authorizes.

Before starting a run check known edges. During the run add discovered waits
before scheduling another attempt. Check the complete graph for a self-edge
or a mutually reachable group, including mixed loops.
Refuse with `AE8029 cycle` naming every member in full-name code point order,
groups ordered by first name. Exclude elements that only lead into a loop.
Check proposed edits against the edited graph before staging and again at
acceptance. A loop refuses the run and discards its stage.

A batch covers exactly one assembly. Reject mixed targets before starting
work. An earlier checked proposal can supply a local read within that batch.

A single solve that encounters a stale prerequisite stops and names
what must be solved first. A local run covering both targets can discover a loop
even with no saved files. If `east.a` waits for `east.b`, keep that edge
while trying `east.b`. If it waits for `east.a`, refuse both immediately.
Separate single attempts report their own waits. Use one common run to
diagnose a local loop.

## Local batch progress and acceptance

In a batch select ready work in existing deterministic order, breaking
ties by full name. Keep the existing admission, solver selection and
review rules. A blocked attempt stages no outputs, edits or store changes.
Retry only after a prerequisite has made progress and the question is
rechecked in the updated stage. Recheck pending consumers after each
producer. If a producer solves again in the batch and a saved reader's
answers and other inputs still match, keep the reader's accepted solution.
Start no reader job, even if the producer's complete file changed.
A successful element
stages at most once per run. Never retry an unchanged wait. A stale
producer outside the run, an unresolvable wait, a failed job or a cycle
stops the batch without a partial review. Do not run unrelated elements
to resolve a wait.

Replay every staged question against the complete proposed binding, including
the consumer's own inputs and edits, before offering the set and under the
operation lock before accepting it. Keep existing proposal guards. Reject
changed membership, changed consumer inputs, changed
answers, lost authority, newly stale prerequisites or a changed write target.
If an edit would put a source of the reader out of date, refuse the offer.
Name the edit, the source and the unsupported change. The refusal also
applies when the solver offers only the edit.
Check existing captured inputs and publication integrity independently of
projection equality. An equal fact cannot excuse a conflicting write or
an altered offer. Publish the whole set or none. Report any other affected
elements for a later run.

Use a shared acceptance capture. Within one acceptance,
hash each unchanged input once and replay each unchanged question once
against the final proposed binding. Share the results across all jobs
and members. Match questions by their complete arguments, authority,
reader context and relevant binding. Keep separate evidence for each
member. A different context or changed input requires its own check.
Discard the capture when acceptance ends. Never reuse the review capture
as proof at acceptance.

Keep the final check immediately before the commit decision. Verify that
the captured inputs, binding, guards and write targets still match under
the operation lock. An input that changed or cannot be proved unchanged
requires refusal. Reuse the verified capture for unchanged inputs. The
final check must still detect a change after replay, even if the changed
input would give the same projection.

## Storage and compatibility

Use world format 2. Check required features before opening a worker,
reading payloads or writing. Stage 2 proceeds independently without this
feature.
Older clients must refuse a required feature before use. A component using
`ValueKey`, `ValueDeclarations` or `ElementKind.withValues` declares
`"api": "0.5.35"` in `component.json`. A solver using `ValueAnswer` or
the published value operations on `Problem` also declares `"api": "0.2.22"`
inside `authoring`. An Engine carrying extension API 0.5.34 refuses
the new level with `AE8006 unsupported_api`. A worker carrying authoring
API 0.2.21 refuses the new authoring level with `AE8022 unsupported_api`.
Existing components, solved payloads, whole-file readers and worlds without
these features retain their existing behavior.

Use one new feature-gated envelope for opted-in solves. Keep the
`AEJOBDAT` magic, length checks and opaque payload. Use a distinct framing
version and a canonical context declaring the world format and required
features with the old context and the complete publication and observation
record. The checked binding covers the entire file, including the new
record. Refuse unknown versions before reading
the payload. The existing reader insists on the version byte and end of
context, so appending fields to version 1 is unsafe.

A slot with a declaration or a solver using these questions must opt in.
Require the record for each opted-in pair, including empty lists when a
particular solve reads or publishes nothing. For each pair keep exactly
the full pair, writer component and kind, sorted publications and sorted
observations. Use canonical JSON, unique keys and code point ordering of
names. Sort observations by their canonical question bytes, with repeated
identical questions recorded once. Include each selection and value question. Check the
complete record against the slot, component declarations, authorized
questions and file before use. Include the binding and record in the
guarded review and plan input evidence. A changed record, missing entry,
duplicate, transplanted pair, mismatched digest,
unknown field or malformed value refuses use. An import must supply and
validate the same evidence. Never infer missing observations from the payload.

Stage the file, binding and any design and store edits together under
the world operation lock. Keep the existing
`solutionBindings` operation and final `solveGuard`. A feature change
requires a guarded world operation with compatible readers. Ordinary
acceptance checks the declaration and refuses a change during review.
Check the old versions before committing. Use the existing recoverable publication decision.
After interruption refuse access until recovery restores the complete old
set or finishes the complete new set. A missing or inconsistent journal
or unprovable pairing requires refusal with the affected path. Never combine
a new file with old answers or expose a partial stage to another run.

A separate companion in the binding would need an independent integrity
anchor covering the canonical record and its file fingerprint. A digest
stored only beside mutable data cannot prove that a record was never omitted
or replaced. For example, dropping a value question could make an outdated
reader appear current while the old file fingerprint still matches. The
envelope prevents that omission from passing the existing whole-file check.
