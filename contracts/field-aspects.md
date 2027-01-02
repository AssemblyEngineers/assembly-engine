# Element fields that need an aspect

The [field lookup](field-names.md) accepts another form of requirement. Use
the checked identities in [aspects](aspects.md). The same declaration and
the same lookup govern binding, advice and completions.

## Declaration

An extension can require any one of a nonempty list of aspects on a writable
`ELEMENT` or `ELEMENTS` member. For example, with two IDs defined by
`sample.music`:

```java
new Member(new Name("source"), Member.Type.ELEMENT).needing(TUNABLE)
Member.elements(new Name("voices")).needing(TUNABLE, POSITIONED)
```

`Member.needing(Aspect.Id... alternatives)` returns a copy. Keep an immutable
list in declaration order, available as `requiredAspects()`. Reject a null
array or entry, an empty list, duplicate IDs, a different member type, a
read-only member or a second requirement of any form. An explicit kind list,
existence alone and aspect alternatives are separate choices. A field
without a requirement keeps its existing behavior. Keep binary constructors
and factories, including those that take the previous kind requirement.
Preserve the declaration in record fields, optional copies, presentation,
registration, projection and reconstruction.

Check each ID against the declaring component and its direct requirements
at registration, including fields inside records and groups. Report an
unknown owner or a missing definition as for claims. For an owner in scope
give its version and defined aspects. A known aspect can have no claimants.
Its definition and all claims still follow the registration rules.

## Lookup and messages

Resolve the target using the existing assembly, library and qualification
rules. Test its kind's checked claims by component and kind, comparing the
full aspect IDs. A claim of any alternative suffices. Include each target
once, in the existing order for fields without a kind list. A matching member
shape, a shared local word or another kind's claim supplies no evidence.
The solver still checks the actual values, their presence and relationships.
An extension can give its own explanation. The Engine uses general wording.

Require existence for every supplied reference. Use AE2530 at each bad
word, with the existing rules for uncertainty and spelling. For an existing
target that lacks the requested claim, name the field, target and all
alternatives in declaration order, joined by `or`. For example, “`source`
needs `sample.music:tunable` or `sample.music:positioned`. `pebble` has
neither.” For a single alternative say that the target lacks it. For three
or more say that the target has none of them. For an absent target say it
is missing. List fitting elements with the same bounds
and nearest-name advice as for kinds. If none fit, say so. Never suggest an
ineligible target. Check each list item independently, including references
inside records, and check supplied defaults at their existing location.
Omission stays legal for optional fields. Refuse a failing design before
starting a solver.

Use the same candidates in partial input, including its qualification and
prefix rules. Rebuild older captures that lack the declarations or claims
before answering. Preserve the existing lookup for other requirements and
the independent rules for tool picks.

## Compatibility and proof

Raise the extension API in the same change, using the next free level after
0.5.33. Document it on the new operations and require it in component
declarations using the feature. Update the level checks, bundled pack,
inventory and publication documentation. Verify that the previous Engine
refuses the new level with AE8006 before loading code and that old binaries
still work. Keep existing design syntax and the bytes of existing plans and
payloads.

Pair errors and completions for a fitting element, an unclaimed element
with the same members and a mixed list. Include two owners with the same
aspect word, equal kind words from distinct components, a kind claiming
both alternatives, a second alternative alone and zero claimants. Test
registration failures, record and default handling, a qualified name,
spelling ties, a restart and unchanged unrestricted fields. Verify the
exact range, the eligible names and the absence of solver calls on failure.
