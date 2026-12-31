# Shared claim fixtures

Proposed golden cases for [ASS-736](../../../../contracts/shared-claims.md).
Use a fresh isolated world per case. These tables supply synthetic lowered
cells and expected observations. They need no live server or extension.

## Inputs

Use this `world.ae` and `.ae-world/format.json` (canonical JSON without a
trailing newline).

```ae
world hall {
  format = 2
  language = 1
}
```

```json
{"features":["shared-claims"],"format":2,"world":"hall"}
```

Use this `amber/assembly.ae` and substitute `blue` for `amber` in
`blue/assembly.ae`.

```ae
assembly amber {
  dimension = "minecraft:overworld"
  bounds = {
    min = [0, 0, 0]
    max = [4095, 15, 15]
  }
}
```

Let P be [1, 1, 1], Q be [2, 1, 1] and R be [1, 2, 1]. Start with
`minecraft:stone` at P and Q and air at R. Use a fixed registry, complete
snapshot and identical settings in paired runs. The made-up kinds `dab`
and `pin` each set a single cell with one owner. Use these defaults.

| Element | Kind | Position | Standing | Content |
| --- | --- | --- | --- | --- |
| amber.a | dab | P | yielding earth | minecraft:dirt |
| blue.b | dab | P | structure | minecraft:gold_block |
| blue.c | pin | R | structure | minecraft:torch |

Use a yielding earth role for yielding earth, a body role for structure and
a clear for air. The pin requires P as its support. Use only the listed
elements for each case. Unless stated otherwise they are finished. Compile
and solve each assembly separately. Plan and apply only the named assembly
at each step, with a fresh snapshot after each write. Use A, B and C for
the respective full element names above. A dash means an empty claim set.

## Ranking and removal

Use A and B. In each order compare the plan with both designs present.
The design winner is B throughout. Check the applied records after every
step, including the hidden set and the saved original at P.

| Order | Step | Visible content | Owner | Hidden | Writes at P |
| --- | --- | --- | --- | --- | --- |
| A then B | Apply A | dirt | A | - | 1 |
| A then B | Apply B | gold_block | B | A | 1 |
| B then A | Apply B | gold_block | B | - | 1 |
| B then A | Apply A | gold_block | B | A | 0 |
| Both | Remove B and apply blue | dirt | A | - | 1 |
| Both | Remove A and apply amber | stone | none | - | 1 |

Repeat through the second apply, then remove A first. Expect one index-only
receipt, B alone and gold_block. Removing B now restores stone. Repeat with
A a clear. Removing B must expose air owned by A. Removing A restores stone.
With A a gap, expect no A contribution and stone on removal of B.

After both applies, change A to yielding earth with `minecraft:granite`.
Apply amber with zero writes. Removing B must now expose granite. Roll
back the removal, then the update. Removing B again after restoring A's
design to dirt must expose dirt. Check the original stone throughout.

## Conflicts and handover

Change A to structure. Plan each assembly first in a fresh world. Both plans
block at P with the same ordered contenders `amber.a`, `blue.b`. Neither
can apply. Repeat with B unfinished. A alone can apply. Finish B and repeat
the conflict check against the built A.

Append `yields amber { to = [blue] }` to `world.ae`. In both build orders
expect the ranking table, with a warning for A at P naming B. Reverse the
yield and expect A to win. Remove the yield after planning and refuse the
stale apply before a transaction. Reject self yields, missing targets and
the two opposite directions together.

With the original yield, give A and B the same gold_block. Apply A then B.
The second receipt confirms B with zero writes, keeps A hidden and preserves
stone. Remove B and confirm A with zero writes. Remove A and restore stone
with one write. Repeat in reverse build order and compare the final owner
before removal. In a separate run remove A and add a new same-content
`amber.d` at P in one plan with no B. Expect the same confirmation rule.

## Support and history

Use B and C with initial air at P. Plan C in blue with B instead in amber
as `amber.b`. Before the support is built, C blocks at R, naming P and
the required amber apply.
Apply amber, then blue. The second request writes R and records P as a
support. Refuse rollback of the first receipt with the second receipt,
blue, P and the support cause. Removing B while C stands must also block.
Undo blue first, then amber. Expect air at R
and air at P. Repeat with both elements in blue, applied in separate
steps. Repeat with both added in one plan. Place P before R and undo R
before P.

Use the B then A ranking run. Refuse rollback of B while the later
index-only A receipt survives, naming that receipt, amber, P and the
claim change. Undo A offline, then undo B. Expect stone and no owner.
Repeat with the later A receipt in blue as `blue.a`. For A then B,
undo B first and check that A and dirt return. Edit both designs before
undo and check that their bytes stay unchanged. A failed later apply or
one fully undone leaves no blocker. A later claim at P in another dimension
also leaves no blocker.

## Isolation and refusal

Move B to Q. Save amber's plan bytes and ID. Change only B's content,
refresh blue and plan amber again against the same snapshot. Compare all
plan files byte for byte, with zero amber solves. Move B to P with
structure A and require a conflict. An earlier amber plan must now refuse
apply. With stale or missing coverage for the overlap, require a refresh
of blue and start no blue solve. In the A then B ranking run, remove the
record of hidden A after both applies. Refuse removal and rollback of B
without writing.

Measure moving A from P to Q with no blue elements, then with 24 finished
blue dabs at [256 + 16i, 1, 1] for i from 0 through 23. Warm both runs,
alternate the same move and its reverse and compare paired timings against
repeat runs of the baseline. Expect no slowdown beyond normal variation,
no distant solves or lowering and identical amber plans for each direction.

Open the feature world with a reader lacking shared claims and initialize
with a format 2 client that omits feature support. Both refuse before any
edit, job or recovery. Compare the entire tree before and after. Repeat
with an unsupported feature on a plan or receipt. A plain single-assembly
world with an empty feature list keeps its previous behavior.
