# Original gravity order fixtures

These fixtures describe unit ordering after cells and ordinary holds have been computed.
From `engine/`, run `./gradlew :engine:conformance --tests '*OriginalGravityOrderConformanceTest'`.
The test passes the recorded cells and holds to the Engine's ordering code and checks the
unit order, staging or refusal against the case.

Each case has `case.txt` (requirement ids on the first line and a description on the second),
`input.txt` and exactly one of `order.txt` and `findings.txt`. An order lists unit names,
space-separated. A finding lists its code, cause and the source of the offending support
write, represented by its unit name. A staged order also has `stages.txt`: the maximum
cells on the first line, then the units per stage, with stages separated by semicolons.

An input starts with `top Y`, the highest cell of the captured dimension. Then come the records:

- `cell X,Y,Z FOUND PLANNED UNIT` gives a written cell, or `cell X,Y,Z FOUND - -` a captured cell
  that is not written. Blocks use their full resource id. A suffix `+waterlogged` gives the block
  `waterlogged=true`. Unlisted positions in the captured columns are air.
- `hold FIRST THEN` gives an ordinary hold. The cases with a hold or a unit of several cells use
  synthetic traits. Holds are not inferred from the fixture's block names.
- `replaceable BLOCK` marks a block as replaceable in the case's registry.

Falling blocks are the entries marked `falls` in the vanilla pack source. A captured content
token of `@falling` expands the case once for every such block. To check an expected order
by hand, trace reachability between the units using the ordinary holds and the holds required
by captured falling blocks.

| Case | What it shows |
|---|---|
| `sand-column` | The failed four-write column, with an unrelated bank that stays ahead of both water units |
| `untouched-sand` | A write must not strand captured sand outside the set of written cells |
| `replaced-with-gravel` | Replacing sand with another falling block does not keep it supported |
| `mixed-cycle` | An ordinary hold cannot override original gravity, even as part of a cycle |
| `waterlogged-support` | A waterlogged solid can retain original sand above it |
| `same-unit` | No precedence edge is needed for two cells in one unit |
| `replaceable-floor` | A replacement other than air or liquid can also remove support |
| `top-layer` | No gravity edge or refusal when the write is on the top layer |
| `falling-kinds-staged` | Every pack-declared falling block, including anvils, dragon eggs and concrete powder, forces a late water unit ahead of the clear of its support in the next stage |
| `first-refusal` | The first unsafe support removal in coordinate order wins across distinct causes and input rows |
