# Design questions

The design questions of R-LINK-1 through R-LINK-6 use authoring API 0.2.13. A
`DesignLink(subject, component, kind, reference, members)` takes the actual target from
`Problem.element()` or an element returned to this solve by a peer query. Use the
same view when asking twice. A name alone, `Problem.named` or a view from another solve
cannot stand for a returned peer. The member list is distinct and can be empty. The reference
is always part of the answer, whether or not the list includes it.

* `Problem.incoming(link)` gives an immutable list of `DesignRow` in name order. A row gives
  component, kind, name, reference, referenced names in member order, whether the reference
  came from a default, and a map of requested members as written. A missing map entry for
  a requested member means omission. A written empty list has an entry. The map follows
  member name order. There is no file, setting, digest or further lookup in a row.
* `Problem.outgoing(link)` follows the subject's reference and returns one row per name,
  in member order with repetitions. Each row gives the subject's effective reference and
  its source, and the matching element's requested written members. An omitted optional
  reference without a default returns no rows. Use `Problem.requireOutgoing(link)` after
  reading an answer to require equality before and after edits under an offer guard.
* A `DesignValue` is an `IntegerValue`, `NumberValue`, `Word` (including a choice or an element
  name), `Words`, `Integers`, `Positions`, `BoxValue`, `ResourceId` or `Records`. Records keep
  their order and carry written fields by name. Numbers give the exact reduced fraction.
* `Problem.predictLinks(link, additions)` identifies all new matches for one asked question.
  Supply a distinct list of names once, in any order. Omission predicts none. A proposal
  containing several additions may need to predict the same name for several questions.
* `Problem.requireUnlinked(link, additions)` asks for absence before an edit, followed
  by exactly the listed fresh additions. Here the link takes an empty member list. The key
  in `Problem.requireUnlinked(link, key, addition)` is a `DesignKey` with an INTEGER or local
  NAME member and its written value. The keyed condition requires one name. Neither call
  gives an answer to the solver.
* `Problem.firstUnused(candidates)` chooses and immediately reserves the first unused name
  from a nonempty list of distinct names. Every reservation must be spent once on a new
  element. Any collision among this job's additions refuses it, including unreserved ones.

## Saved answers

Only a continuing question adds `links` to a solved context. It is
`[solverComponent, [question, ...]]` with at least one question. Each question is

```text
["incoming", [subjectName, subjectComponent, subjectKind], origin,
 component, kind, reference, [requestedMember, ...], [declaration, ...], [row, ...]]
```

The target has a null origin. An ordinary peer has
`["peers", solverComponent, peerKind]` and must be in that answer. The other origins append
the query argument to the same three slots. Use `peersNear` with the canonical raw boxes,
`peerNeighborhoods` with the neighborhood subject's name, or `peerByName` with the lookup
name. The corresponding answer must supply this view. The full question order
is direction, subject name, component, kind, reference and requested names, then origin.
Compare lists lexicographically in code point order. The requested names are sorted.
The declarations cover their union with the reference, once each, sorted by member name.

Each declaration is `[name, type, optional, choices, fields, localNames, default]`. Choices
and fields use declaration order. Fields have the same shape and no nested fields.
`localNames` is `[scope, use]` for a local name and null otherwise. A default is the
reference's default element name when declared, and null otherwise. A projection observes
only the written values of its other members. It reads no fallback for them.

A row is `[name, source, effective, [written, ...]]` in code point order of name. Source is
`written` or `default`. The effective reference is a name or a list of names in design order,
including duplicates. The written values follow the requested names. Omission is null.
Values are the bound design values, including exact number spellings, `min` and `max` corners
of a box and records with only their written fields. A requested reference must agree with
its source and effective value. A row always names the subject through the reference. A
matching element occurs once even if it names the subject several times.

An outgoing question uses `outgoing` in the first slot. The declarations start with the
subject's reference, followed by the related kind's requested members in order. Its last
slot is `[[source, effective], [[written, ...], ...]]`. A missing reference without a
default uses `["absent", null]`. An explicit empty list uses `["written", []]`. The
effective names give the rows' identities and order. Repeated names carry equal values.

The reader rejects malformed or duplicate questions, declarations and rows. A valid answer
that cannot be replayed, including a lost scope or peer, is stale. Unknown directions are
invalid until supported. The Engine saves the verified post-edit answer. It never silently
accepts a change to a captured row. The original peer and namer observations still replay
against the edited site. The same answers belong to each solved member the job offers.

## Proposed members

Call `Problem.proposed(members)` once with the member assignments the solution will return.
The returned `ProposedView` gives access to the edited target through `element()`.
Use `peersNear(kind)` for its full declared place or `peersNear(kind, boxes)` for explicit
raw boxes with its edited reach. Follow an actual returned element with
`peersNear(peer, kind)`. The view's `incoming` and `outgoing` accept subjects from that
view alone. The same peer in the original design carries separate authority.

A continuing question on the edited design adds a `proposed` object to each solved context.
Its `solver` and `target` identify the root. The optional `peerNeighborhoods` field uses the
full-place format with the target as the root of a first query. The optional `peersNear` field
uses the raw-box format. The optional `links` field uses the design question format above.
An origin must be present in this same object. A direct request for the edited target adds
its lowercase own `digest`. Omit the whole object when the view supplied no answers.

The private review retains the exact written assignments even for a no-op edit, together
with any observed answers and the optional member presence of the supplied views.
The host binds the edit on each staged input, checks the questions, then checks the complete
proposal. The accepted design supplies the answers on later compiles.

## Acceptance evidence

An incoming question, explicit outgoing condition, creation assertion or name selection
guards the offer. The worker retains `links` with the guarded proposal.
This evidence is separate from the solved context. It identifies the solver component and
target, each original question and its predicted additions and checked answer, each absence
assertion with its optional key and predicted names, each ordered choice and its candidates,
and the proposed additions. The host checks the evidence against each job's input and exact
edited design, then checks the absence assertions on the entire resulting design. The first
unused selections follow the original call order. A failure names the target and the changed
condition. No condition authorizes an edit on its own.

The examples in [link-wire.jsonl](link-wire.jsonl) use the sites in [inputs.md](inputs.md).
The first two are projections of the same `gaps` capture. The third uses `peer-cover` with
the `under` solver and a sample peer digest. All examples have one continuing question.
