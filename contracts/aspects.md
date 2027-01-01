# Aspects of element kinds

An aspect names a set of writable members and their types. The component that reads
those members defines the aspect. Each kind that offers it claims it explicitly.
The registry checks the declarations, so a reader can find the kinds that make the
promise without inspecting individual elements.

## Declaration and identity

The proposed extension API uses `Aspect.Id(String component, Name name)`,
`Aspect.Need(Name member, Member.Type type)` and
`Aspect(Aspect.Id id, List<Aspect.Need> needs)`. The defining component exports
the package containing the public ID and registers the definition once.

```java
public static final Aspect.Id TUNABLE = new Aspect.Id("sample.music", new Name("tunable"));

registry.aspect(new Aspect(TUNABLE, List.of(
    new Aspect.Need(new Name("pitch"), Member.Type.INTEGER),
    new Aspect.Need(new Name("tones"), Member.Type.INTEGERS))));
```

The component that registers `bell` lists `sample.music` in its `requires` and
uses the exported ID.

```java
registry.elementKind(bell.withAspects(TUNABLE));
```

The full component ID and local name together identify the aspect. For example,
`sample.music:tunable` and `sample.echo:tunable` are distinct even with identical
needs. Use the component ID rules of `component.json` and the usual `Name` rules.
The registry checks the owner against the registering component. A kind can claim
its own component's aspect or one from a direct requirement. A shared spelling,
matching members or access to a transitive export grants no claim. The registry
uses the owner's registered definition for every check, independently of Java
object identity and class loaders.

An aspect has at least one need and each member name occurs once. A kind can claim
several aspects. `ElementKind.withAspects(Aspect.Id... ids)` returns a copy with
the supplied claims replacing the previous list. `aspects()` exposes an immutable
list. Copy all inputs and reject null values. Preserve the existing constructors
and their binary signatures with an empty list by default. Keep claims through
`withPresentation`, all element kind registration overloads and reconstruction.
Preserve data-only and no-cells behavior. `Registry.aspect(Aspect)` is a default
method so existing registries still link. A registry without aspect support
reports unsupported registration if called.

## Registration

Collect declarations and claims during registration. Resolve them after all
components have registered, before giving any caller the resulting registry.
Registration order within a component and the order of the components make no
difference. Keep the checked IDs with the registered kind in ordinary, captured
and replayed registrations. Preserve the existing all-or-nothing load rule.

Refuse a repeated definition, an incorrect owner, an empty or repeated need,
a repeated claim, an unknown aspect or a claim outside the allowed requirements.
For an unknown aspect, distinguish an owner missing from the claimant's
`requires` from an owner in scope that defines no such aspect. In the first
case name the missing direct requirement. In the second name the owner's
release from the verified jar manifest and list its defined aspects in code
point order, or say it defines none. Say the release is unavailable when
the manifest gives no valid release. Apply the same definition check to
the claimant's own aspects.
For every claim, compare each need with the kind's top-level writable members by
name and exact `Member.Type`. A feature or a field inside a record cannot stand
in for a member. An optional declaration counts. The promise concerns the
declaration alone. Presence on a particular element, values, units, ranges and
relationships among fields remain the extension's responsibility.

Give a registration finding at the responsible component's jar. Name the aspect
by its full ID, the kind for a claim, and the offending member and expected type
for a missing or mismatched member. Give the actual type for a mismatch. For
example, `bell claims sample.music:tunable but its member pitch has type INTEGERS.
It needs INTEGER.` Use stable causes and catalog advice in the terminal and JSON.
Order aspect findings by component, kind, aspect and member in code point order, with
stable cause ordering for ties. Report a bad definition once at its source.

## Later uses of the same identity

This change covers declaration and registration. Field checks, completions and
tool picks have their own contracts. They use the same checked claims. A field
can have more than one valid reason to refer to an element. Allow a field to
accept any one of several aspects. For example, a field can take something
tunable or something with named positions. Another field can select one of
those positions. Which alternative that selection requires and whether the
selected position exists on that element remain solver checks.

The field's error names all alternatives in a stable order, joined by `or`,
and points to the offending name. For example, `source needs sample.music:tunable
or sample.music:positioned. pebble has neither.` List the elements that fit
using the same lookup as completions. A more specific explanation comes from
the extension's declared text. The Engine supplies general wording using the
names alone. An unrestricted field continues to accept the same references.

## Compatibility and rollout

Raise the extension API to 0.5.32 in the same change, including the build,
level checks, bundled pack, API documentation and publication inventory.
Document the required level on each new public operation. The public API
documentation must explain that a claim guarantees declarations and types,
leaving actual presence, validity of values and relationships to the reader.
Components defining
or claiming aspects declare `"api": "0.5.32"` in `component.json`. A level
0.5.31 Engine refuses that declaration with `AE8006 unsupported_api` before
loading any component class. Verify this with the older Engine and a new jar,
and verify that the new Engine accepts the previous level. Keep the existing
failure code and give upgrade advice.

An existing component keeps loading without a rebuild. An unclaimed kind
has no aspects, even when its members match. Existing code that reads by
member shape keeps doing so. A definition or claim alone makes no reference
more restrictive. Keep design syntax, solved data, plan and payload bytes
unchanged for the same inputs. Applying, checking and undoing plans load no
component code.

First publish the reader's definition and exported ID while keeping the
existing reader permissive. Then publish the claiming kinds, with a direct
requirement and a minimum release for the component exporting that ID.
Check all existing uses, including alternative targets, before switching
any field or tool. Coordinate the releases and update the affected jars
together. Where the reader needs to exclude older consumers, use its
compatibility floor and matching minima on those consumers. This protects
direct requirements only. Keep the existing field open wherever a valid
target still lacks a claim. Never infer one from shape.

## Conformance

Start with independently specified fixtures for two components, one defining
the aspect and the other claiming it. Verify a second claim on the same kind,
two owners using the same local name, a claim before its definition and a
matching kind without a claim. Exercise an actual exported ID across jars.
Check missing and mistyped members separately, including the exact names and
types in each finding. Cover invalid ownership, missing requirements, duplicate
declarations and claims, and deterministic results when registrations are
reordered. Verify a failed load gives no partial registry.

Load a component built against the previous API without recompiling it.
Check the old constructors, presentation copies and alternate registration
paths. Compare existing fixture plan and payload hashes and check that a
previously current solve stays current. Verify the older Engine's refusal
before the new entry can run.
