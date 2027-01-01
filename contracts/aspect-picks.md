# Aspect picks

A tool can ask for elements of named kinds, elements whose kinds claim an
aspect, or either. This rule applies to the pick alone. The tool's own kinds
still say which elements the tool can edit or create.

## Declaration

Keep the public constructor `Pick(Name name, List<Name> kinds, int min, int max)`
and its accessors. Add an overload with a final `Aspect.Id aspect` and an
`Optional<Aspect.Id> aspect()` accessor. An empty list of names is legal only
with an aspect. For example, with the ID from [Aspects](aspects.md):

```java
new Pick(new Name("sources"), List.of(), 1, 2, TUNABLE);
new Pick(new Name("sources"), List.of(new Name("drum")), 1, 2, TUNABLE);
```

The second declaration also accepts a drum with no claim. A kind matching
both alternatives counts once. Keep the explicit names in their supplied
order in `kinds()`. Copy the list, reject nulls and repeated names, and keep
the inclusive bounds from 0 through 64. The original constructor still
requires a nonempty list. Preserve the old binary signatures and the value
semantics of existing picks. Include the aspect in equality for new picks.

Use the full component and local name for the aspect. During authoring
registration verify that the tool's component owns it or directly requires
its owner and that the owner registered the ID. A valid definition can have
zero claimants. Refuse an invalid declaration before publishing the catalog.
Name the tool, pick and full ID and distinguish a missing direct requirement
from an unknown definition as in the aspect registration rules. Keep the
existing behavior for explicit kind names, including names with no installed
kind. A claim promises member declarations and types. The reader still checks
presence and values on the selected element.

## Resolution and delivery

Use the checked registration of the same generation as the tool. Carry the
definition IDs, direct requirements and claims by component and kind through
editor metadata, worker delivery and retained bindings. Preserve them when
restoring a checkpoint or replacing a worker. An older capture that lacks
these facts must be rebuilt before resolving a new pick. Never infer a claim
from a member map, a spelling or the contents of an element.

Resolve against the kinds of the components used by the relevant assembly.
For listing, use the current load. For a session, use the load and elements
captured at open. A catalog shared across assemblies must resolve separately
for their uses. A later compile cannot change an open session's selection
rules. Use one resolution for the advertised candidates and the input check.

In `ae/tool/list` and all session and preview pick objects, retain `name`,
`min`, `max` and, where present, `elements`. For a pick with an aspect:

* `kinds` is the sorted, unique union of explicit names and matching kind
  names. An empty array means there are no candidates, even for a positive
  minimum. The tool remains available.
* Add `aspect` with the full ID as text, `explicitKinds` with the sorted
  explicit names, and `matches` with the matching pairs of `component` and
  `kind`. Sort pairs by component and then kind. Use code point order
  throughout. Include each claimant once, even if also named explicitly.

The following listing shows both alternatives.

```json
{
  "name": "sources",
  "min": 1,
  "max": 2,
  "kinds": ["bell", "drum", "pipe"],
  "aspect": "sample.music:tunable",
  "explicitKinds": ["drum"],
  "matches": [
    {"component": "sample.brass", "kind": "bell"},
    {"component": "sample.wind", "kind": "pipe"}
  ]
}
```

The client accepts an explicit name or a matching pair. This distinction
matters when two components register the same kind name. A kind-only pick
keeps its existing nonempty `kinds` array and exact wire shape. Update the
tool listing, gesture and session schemas together. Require the three new
fields together and allow empty `kinds` only in that form. No request changes.

When no element in the open assembly fits, Studio shows “Nothing in this
design fits.” It offers no pick action that would lead to an empty chooser.
Keep the aspect ID out of the message. A Studio that understands the new
fields works unchanged with an Engine that sends only the original form.

## Session checks

The server looks up each submitted identity in the captured elements. It
checks the actual component and kind against the resolved rule, independently
of what the client displayed. Keep the existing precedence of unknown pick,
count, duplicate, unknown element and wrong kind. A mismatch returns
`-32602` with `Wrong kind` and the offending `element` and `kind`. Refuse
the entire selection before invoking the tool or changing state. Preserve
submission order, the initial empty selection, clearing at minimum zero and
the existing handoff of names and available values. Apply the same check to
ordinary and scratch sessions.

## Compatibility and rollout

Raise the authoring API from 0.2.19 to 0.2.20 in the same change, including
the worker level, build, publication checks and API documentation. Mark the
new operations with their required level. The extension API stays at 0.5.32.
A component using the new pick declares `authoring.api` 0.2.20 and uses
extension API 0.5.32 or later for the aspect ID. A 0.2.19 worker refuses the
new part with `AE8022 unsupported_api` before loading authoring classes.
An Engine below 0.5.32 refuses the extension level with `AE8006`.

Existing tools keep working without recompilation. Ship client support for
empty candidate lists and qualified matches before publishing tools that
use the new form. Merge the Engine first, then pin and update Studio, then
publish the first such tool. Older clients can reject empty lists or display extra
candidates with a shared kind name. The server always enforces the rule.
Publish the definition and claims before switching a tool, preserving any
other valid targets by name. No change to design syntax, solved files, plans
or payloads.

## Conformance

Use a tool in the defining component and two independent components that
require it and claim the same aspect on different kinds. Check list, open,
pick and preview results. Accept both in one ordered submission. Refuse a
third kind with identical members and no claim, including in a mixed
selection, with no callback or state change. Test a same-named kind from
another component, a second owner with the same aspect word, a name-only
match, overlap, no claimants and an unused claimant. Exercise a retained
session across a changed load, worker restoration and both session kinds.
Compare the exact wire bytes for a name-only pick with the previous
listing and session replies. Run a tool compiled against 0.2.19 without
rebuilding it. Verify the older worker's refusal of a new part.
