# Rollback liquids fixtures

These conformance fixtures cover liquid rollback. A plan case states the units of an
apply request in the order the request lists them, what each cell found and wrote, and the units each
holds back in the plan. It gives the expected `rollback_order` that apply
writes, the undos that are late, and the units a rollback sends. A receipt case
holds a `receipt.json` and says whether its shape is accepted. A reading case also holds the apply
receipt that its rollback receipt names, and says whether a reader accepts the rollback receipt's
units. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Layout

Every directory is a case, and is a plan case, a receipt case or a reading case by the files it
holds.

| Entry | Plan case | Receipt case | Reading case |
|---|---|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies | The same | The same |
| `units.txt` | The units of the apply request, one to a line, in the order of the request | Absent | Absent |
| `stages.txt` | For a plan made with `--stage`, one line for each stage, in order, holding the names of its units separated by commas; absent otherwise | Absent | Absent |
| `left.txt` | For a live rollback that leaves units, the one line that holds the names of the units `left` holds, separated by commas; absent otherwise | Absent | Absent |
| `receipt.txt` | For a named receipt written before the rule, the one line `rollback_order: absent`; absent otherwise | Absent | Absent |
| `receipt.json` | Absent | The receipt, as canonical JSON | The rollback receipt, which may hold `left` |
| `request.json` | Absent | The request the receipt names, when it has one | The rollback receipt's request |
| `named-receipt.json` | Absent | Absent | The apply receipt that the rollback receipt rolls back, with or without `rollback_order` |
| `named-request.json` | Absent | Absent | The request of that apply receipt |
| `expected.txt` | The expected outcome, as the table below gives it | One line, `shape: ` and the outcome | The same |

The fields of a unit in `units.txt`, separated by vertical bars:

| Field | Holds |
|---|---|
| `name` | The unit's name, lower case words, each name once |
| `lowest` | The position of the unit's lowest cell, `x,y,z`; no two units share a cell |
| `expect` | The content the apply found at each of the unit's cells, separated by semicolons, which the undo writes back |
| `write` | The content the apply wrote at each of those cells, in the same order, which the undo expects |
| `holds` | `-`, or the names of the units this unit holds back in the plan, which go after it, separated by commas |

A content is a block id, then its properties in brackets: `minecraft:oak_slab[type=top,waterlogged=true]`.
A cell with a block entity has no place here. The cells of a unit lie in one column, directly above
the lowest cell. The case lists a unit's cells from the lowest up, and the check cannot tell which
cell of a unit of more cells than one a content is, so it refuses a falling block in the `expect` of
such a unit. A unit that holds another back goes before it in the file, so the file is a valid order
of the plan, and a hold cycle is refused. The check does not work out the order of the plan.

A falling block is a block the gravity rule reads as falling (`R-PLAN-160`), taken from the `falls`
lines of `engine/packs/vanilla-1.20.1/source.txt`. A liquid is a content that holds one by `R-WATER-1`
and `R-WATER-2`. A unit is a liquid unit when the `write` of any of its cells holds a liquid, which
the apply decides. Its undo restores a liquid when the `expect` of any of its cells holds one, which
is the `write` of the undo's cells.

The lines of `expected.txt` of a plan case, in this order:

| Line | Holds |
|---|---|
| `rollback_order` | The positions in the request, counted from 0, of every unit once, in the order a rollback sends their undos, separated by commas, or `absent` when `receipt.txt` says so. For a staged plan, one such list for each stage in stage order, separated by semicolons, with the positions counted in that stage's request (`R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-13`) |
| `late undos` | The names of the units whose undo is late, in the order of the request, or `-`; for a staged plan, one list for each stage separated by semicolons (`R-RESTORE-7`) |
| `rollback` | The names of the units in the order a rollback sends their undos, leaving out the units of `left.txt`; for a staged plan, the stages last first, separated by semicolons (`R-RESTORE-8`, `R-RESTORE-9`, `R-RESTORE-12`) |

An undo holds another back when the other unit's `holds` names the first unit, or when the first
restores a liquid and the other's `expect` is a falling block in a cell directly over one of its
cells. A hold between units of different stages counts for neither stage's order. The order is the
one `R-RESTORE-7` gives: of the undos not yet placed whose holders are placed (holders on a hold
cycle with the undo aside), the one first by rank, then the higher position first. The ranks are 0
for the undo of a liquid unit that restores no liquid, 1 for any other undo that restores no liquid,
2 for an undo that restores a liquid and is not late, and 3 for a late undo. A late undo restores a
liquid and holds no other undo back, whether or not the named receipt has the member. For a receipt
without the member the `rollback` line is the plain reverse order.

The outcome of a receipt case is `accepted`, `refused by the schema` or `refused, rollback_order is
not a permutation of the positions of the units`. A case refused by the schema is valid without its
`rollback_order`. The outcome of a reading case is `accepted` or `refused, the units are not the
named receipt's undos in its order`: the check builds the undos of the named request in the order
of its `rollback_order`, or in reverse order without the member, leaves out each unit that has a
cell in the rollback receipt's `left`, exchanges the found and written content of each cell and
lists the cells of each unit from the last to the first, and accepts the receipt exactly when its
units are those.

The `rollbackLiquidsFixtures` task checks each case with a validator of its own, independent of
every implementation. A conformance run maps a plan case to the request an apply builds and the
named receipt a rollback reads, and compares the `rollback_order` apply writes and the order of the
rollback's units with `expected.txt`. It maps a receipt case to a store with that receipt and reads
it with the receipt reader, and a reading case to a store with both receipts.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `bank-beside-water` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | Water replaced by stone beside a bank the apply cleared: the water's undo is late, and the bank comes back first |
| `water-cleared` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | The same with the water cleared to air |
| `clear-and-replace` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8`, `R-RESTORE-11` | Water cleared, water replaced, an inlet of two cells and cleared lava are all late alike, after the bank |
| `slab-and-lantern` | `R-RESTORE-1`, `R-RESTORE-2`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | A waterlogged slab that a lantern stood on holds the lantern's undo back, so it is not late and goes before the lantern; the water is late |
| `sand-over-slab` | `R-RESTORE-1`, `R-RESTORE-3`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | Restored sand directly over a restored waterlogged slab: the slab holds the sand's undo back, so the bank comes back first, then the slab, then the sand |
| `sand-holds-torch` | `R-RESTORE-1`, `R-RESTORE-2`, `R-RESTORE-3`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | A falling hold delays the sand's undo, and a support trait delays the torch's undo behind it: both holds bind, though both undos have a higher position than the bank |
| `slab-replaces-water` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | Water replaced by a waterlogged slab has a late undo that goes after the stone, while a pool placed over air removes a placed liquid and goes first |
| `liquid-removal-first` | `R-RESTORE-2`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | A waterlogged slab placed over air goes before stone that has a higher position, once the lantern that holds it back has gone |
| `liquid-removal-waits` | `R-RESTORE-1`, `R-RESTORE-3`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | A pool placed over sand waits for the restored water under it, so the bank beside it is removed before the pool's water |
| `hold-cycle` | `R-RESTORE-1`, `R-RESTORE-2`, `R-RESTORE-3`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | Two undos that hold each other back, by a trait and by a falling block: neither waits, and rank orders them |
| `inlet-under-sand` | `R-RESTORE-1`, `R-RESTORE-3`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | Sand directly over the upper cell of a two-cell undo that restores water there: the undo holds the sand back |
| `staged` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8`, `R-RESTORE-12`, `R-RESTORE-13` | Two stages: each records its own order over its own request, and a hold across stages does not make the slab of the later stage a liquid support |
| `left-drops-lantern` | `R-RESTORE-1`, `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8`, `R-RESTORE-14` | A live rollback that leaves the only unit the slab holds back: the recorded order stands and the slab still goes before the water |
| `receipt-without-member` | `R-RESTORE-9` | A named receipt written before the rule: plain reverse order |
| `plain-reverse` | `R-RESTORE-4`, `R-RESTORE-7`, `R-RESTORE-8` | A request with no liquid to restore and no falling hold: the order is plain reverse |
| `receipt-apply` | `R-RESTORE-4` | An apply receipt with a permutation as `rollback_order` is accepted |
| `receipt-empty` | `R-RESTORE-6` | An empty `rollback_order` for a request of three units is refused |
| `receipt-short` | `R-RESTORE-6` | A `rollback_order` that lists two of three units is refused |
| `receipt-repeated` | `R-RESTORE-6` | A `rollback_order` with a repeated position is refused by the schema |
| `receipt-out-of-range` | `R-RESTORE-6` | A position that is not below the count of units is refused |
| `receipt-rollback` | `R-RESTORE-5` | A rollback receipt with the member is refused by the schema |
| `receipt-index-only` | `R-RESTORE-5` | An index-only receipt with the member is refused by the schema |
| `read-rollback-ordered` | `R-RESTORE-15` | A rollback receipt whose units follow the named receipt's `rollback_order`, which is not reverse order, is accepted |
| `read-rollback-reversed` | `R-RESTORE-15` | A rollback receipt in plain reverse order, of a named receipt that has `rollback_order`, is refused |
| `read-rollback-without-member` | `R-RESTORE-15` | A rollback receipt in reverse order, of a named receipt without the member, is accepted |
| `read-rollback-unordered` | `R-RESTORE-15` | A rollback receipt not in reverse order, of a named receipt without the member, is refused |
| `read-rollback-left` | `R-RESTORE-15` | A rollback receipt that leaves a unit holds the member's order without that unit |
