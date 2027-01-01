# The extension APIs

The guides on the website show [how to write an extension](https://assemblyengine.org/docs/latest/extensions/overview/).
This page covers the newest calls and what each one requires.

Use `org.assemblyengine:extension-api:0.5.31` to register kinds and lower elements,
and `org.assemblyengine:authoring-api:0.2.19` for tools and solvers. Published versions
are available from GitHub Packages. Keep the API dependencies on the compile classpath.
The Engine supplies their classes at runtime.
Set `api` in `component.json` to the extension API level the component requires. An engine
that carries extension API 0.5.31 accepts components declaring 0.5.31 and earlier 0.5
patches. The version of `ae` is counted on its own. `ae` 0.6.0 carries extension API 0.5.30.

Declare `"api": "0.5.31"` in `component.json` to register a `NestedBlock` with
`Registry.nestedBlock`. Each block adds a row to the kind's records member.
An engine carrying extension API 0.5.30 refuses the component with
`AE8006 unsupported_api` before it calls the entry class.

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
