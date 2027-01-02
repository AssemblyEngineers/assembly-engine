# The extension APIs

The guides on the website show [how to write an extension](https://assemblyengine.org/docs/latest/extensions/overview/).
This page covers the newest calls and what each one requires.

Use `org.assemblyengine:extension-api:0.5.41` to register kinds and lower elements,
and `org.assemblyengine:authoring-api:0.2.23` for tools and solvers. Published versions
are available from GitHub Packages. Keep the API dependencies on the compile classpath.
The Engine supplies their classes at runtime.
Set `api` in `component.json` to the extension API level the component requires. An engine
that carries extension API 0.5.41 accepts components declaring 0.5.41 and earlier 0.5
patches. The version of `ae` is counted on its own. `ae` 0.7.0 carries extension API 0.5.34.

For [socket choices](../contracts/socket-choices.md), declare `"api": "0.5.41"`.
Use `Member.choice(name, socket)` for a member, setting or record field. Read it
with `choiceWord(name)` and handle the returned `Name` directly. A default must
come from the declaring component or a direct requirement. Explicit selections
can use any offered word. Update Studio before editing socket choices. Studio
0.7.0 selects the first word for an unset field and fails on an empty list.

For [sockets](../contracts/sockets.md), declare `"api": "0.5.38"` in `component.json`.
Export a public, non-sealed interface with its `Socket<T>` declaration and open it with
`Registry.socket`. Providers that require the owner directly can register a word
with `Registry.offer`. The owner can offer words too. Keep the returned `Offers<T>`
with the registered work and read it after the load succeeds. Use `words()` for
the available names in code point order and `find(word)` for an optional implementation.

For [authoring sockets](../contracts/authoring-sockets.md), declare `"api": "0.2.23"`
inside `authoring`. Export the authoring interface from that part and register it with
`AuthoringRegistry.socket` and `AuthoringRegistry.offer`. When both parts open the
same socket, each word must come from the same component on both sides. A mismatch
refuses the authoring catalog with `AE8022`. Run a solve against the locked jars in
a disposable world to check both registrations and exercise the provider.

For a library that uses [templates](../contracts/templates.md), declare at least
`"api": "0.5.36"` in `component.json`. For named `each` rows, declare at least
`"api": "0.5.37"`. Earlier engines refuse the component with `AE8006` before loading it.
An engine that reads the syntax also refuses a library that declares too low a level.
A template or named row written directly in a design requires no component declaration.

For the internal [published values proposal](../contracts/published-values.md), declare `"api": "0.5.35"`
and set `"api": "0.2.22"` inside `authoring` in `component.json` for a solver.
Use `ElementKind.withValues` to declare the keys a solver can read and the
solved member that publishes each value. Select a source with `Problem.reference`,
`valueSources` or `valueSourcesNear`, then ask for a declared key with `Problem.value`.
Supply each declared output of a returned member once with `Problem.publish`.
These calls require a test world with `published_values` already set.
No public command enables the feature.

For [field aspects](../contracts/field-aspects.md), declare `"api": "0.5.34"`
in `component.json`. Use `Member.needing(Aspect.Id... alternatives)` on an
element reference or list to require each supplied target's kind to claim at
least one of the given aspects. Each ID must belong to this component or a
direct requirement. `requiredAspects()` gives the alternatives in declaration
order. A matching member shape alone cannot satisfy the requirement. The reader
still checks the values. An Engine carrying extension API 0.5.33 refuses the
component with `AE8006 unsupported_api` before loading its entry class.

For [field names](../contracts/field-names.md), declare `"api": "0.5.33"` in
`component.json`. Use `requiringElement()` on an element reference or list to
check each supplied name before solving. Use `acceptingKinds(Name...)` to
require one of the given kinds as well. An open name can request a warning
with `warningOnUnmatchedName()` when its scope has no matching definition
in the assembly or its effective kits. Each method returns a copy. Omitted
optional fields stay optional.

For [whole-element ownership](../contracts/whole-ownership.md), declare
`"api": "0.2.21"` inside `authoring` in `component.json`.
A solver can ask `Problem.ownBlocks()` for all its target's writes in the snapshot dimension.
The result is either a complete list or a reason the engine could not answer in full.

For [aspect picks](../contracts/aspect-picks.md), declare `"api": "0.5.32"` and
`"api": "0.2.20"` inside `authoring` in `component.json`. The five-argument
`Pick` constructor accepts an `Aspect.Id` after the count bounds. The explicit
kind list may be empty. A component may use its own definition or one from a
direct requirement. A worker carrying authoring API 0.2.19 refuses the part
with `AE8022 unsupported_api` before loading it.

Declare `"api": "0.5.32"` in `component.json` to define an `Aspect` with
`Registry.aspect` or claim one with `ElementKind.withAspects`. Update `ae` before
installing such a component. An Engine carrying extension API 0.5.31 refuses it
with `AE8006 unsupported_api` before it loads the entry class.

The reader exports the aspect ID, which pairs its full component ID with a local
name. The claiming component lists the reader in `requires`. Registration checks
the kind's top-level writable member names and types. A claim promises those
declarations alone. The reader must still check whether optional values are
present, whether values are usable and whether they agree with one another.
Having matching members does not create a claim. See the
[aspect contract](../contracts/aspects.md) for an example.

Declare `"api": "0.5.31"` in `component.json` to register a `NestedBlock` with
`Registry.nestedBlock`. Each block adds a row to the kind's records member.
An engine carrying extension API 0.5.30 refuses the component with
`AE8006 unsupported_api` before it calls the entry class.

## Component releases

If your extension must still load in `ae` 0.6.0, leave both `minimumVersions`
and `compatibleSince` out of `component.json`. That release refuses either
member with `AE8006 invalid_members`, even if it supports the declared API level.
Update `ae` before installing a component that uses either field. These fields
first ship in Assembly Engine 0.7.0. They do not require a higher
extension API level.

Write the component's release in the main `Implementation-Version` attribute
of its outer jar. Use three decimal numbers, each with at most nine digits and
no leading zero. A consumer can require a release of a direct dependency in
`component.json`.

```json
{
  "id": "sample.chime",
  "api": "0.5.28",
  "requires": ["sample.pulse"],
  "minimumVersions": {"sample.pulse": "2.0.0"},
  "exports": [],
  "entry": "sample.chime.Entry"
}
```

If `sample.pulse` breaks compatibility at 2.0.0, set `"compatibleSince": "2.0.0"`
in its descriptor. Every direct consumer must then declare a minimum for
`sample.pulse` of at least 2.0.0. The Engine checks the locked jars offline
before running component code. The same declarations cover authoring and
Studio parts.

To update both components in one operation, use
`ae component add sample.chime sample.pulse --distribution <file> --replace`.
For local jars, use
`ae component add --file <chime.jar> --file <pulse.jar> --replace`.
Include other affected consumers in the same command.

## Extension API calls

Declare extension API `0.5.30` to call `Kit.hasSurface(name)`. It returns true
for a role with declared partial heights and false for a plain or missing role.

To let water run through a cell an element sets to air, declare extension API `0.5.27`
and pass `true` as the fourth argument of `RoleDeclaration`. The role's air then counts
as in place when it holds `minecraft:water` with a nonzero `level`, including falling
water. Source water still differs. The three-argument constructor keeps ordinary air.

To validate a solution without setting cells, register
`ElementKind.noCells(name, members, reads, lowerer)` and require extension API `0.5.28`.
The lowerer still runs and may refuse the element. Return an empty list on success.
The Engine accepts it without `AE5007 sets_no_cells` and refuses any forms it returns.
Use `ElementKind.dataOnly` for a kind that only holds design data and needs no lowerer.

Finished-plan rules require extension API `0.5.28` for `Registry.finishedRule`.
Declare that level in the component descriptor. For example, a rule can test the
cell immediately above a member's position using the composed block.

```java
registry.finishedRule(new FinishedRuleDeclaration(
    new Name("shelf"), new Name("clear"), 1, new Clear()));
```

The `Clear` rule reads the cell above a position the shelf sets. A problem
blocks planning and still lets the solver of another element clear it. See the
[finished-plan examples](../engine/conformance/fixtures/finished-rules/README.md).

To present a ground outline, attach `MemberPresentation.builder().footprint().build()`
to a `POSITIONS` member on an element or part kind and declare that the component
requires `0.5.23`. An editor uses the X/Z coordinates as the horizontal footprint
and preserves each written Y. `closedWhen` still controls when the outline closes.
On a `BOX` member or record field, the same flag preserves both written Y bounds.
The [members response schema](../contracts/schemas/serve-members.schema.json) defines
the wire flag.

For local integration, run `./gradlew publishAllPublicationsToStagingRepository` from
`engine/`. This writes the modules, POMs, source and Javadoc jars to
`engine/build/api-repository`. [Assembly Studio](https://github.com/AssemblyEngineers/assembly-studio)
publishes the separate desktop API and test kit.
