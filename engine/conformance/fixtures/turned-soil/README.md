# Turned soil

The game turns `minecraft:grass_block`, `minecraft:mycelium` and `minecraft:dirt` into
one another by its own ticks. Covered grass and mycelium die back to dirt, and both
spread onto open dirt. Snow above sets `snowy` on grass and mycelium. A cell where an
apply wrote one of the three can hold another by the time the apply is rolled back.

## Rollback

Where the apply wrote one of the three, and the cell now holds one of them with no
property but `snowy` and no payload, a rollback expects the content it read and writes
the original block. The same goes for a cell where only `snowy` differs. A cell that
compares equal under the request's masks keeps the apply's write as its expectation.
Any other block keeps the usual rules: a sandbox transaction fails at it and a live
rollback leaves its unit. An index-only receipt sends no request and reads nothing.

The rule adds no protocol version and no member of a request, receipt or manifest, so
it holds for a receipt that an earlier engine wrote.

The rollback reads before it sends. A live rollback reads every cell of the request. A
sandbox rollback reads the cells where the apply wrote one of the three, along with the
cells that the receipt lists in [`running_water`](../running-water/README.md), and
adds no read when there are neither.

The mod checks each expectation again in the tick that writes the cell. A cell that
turns between the read and that tick fails the transaction with `expectation_failed`,
and nothing changes. A later rollback reads the cells again. A submission whose answer
is unknown is reconciled by its key: nothing is read again and no request with other
expectations follows it.

## With running water

A mod checks a request that names `running_water_of` against the apply's exact writes
in every cell of every unit sent, so a turned cell can't be sent with it. A rollback
therefore has two selections from its one read:

- The exact one goes without `running_water_of`. It expects turned soil as read, and
  water as read at the cells the apply's `running_water` lists. Running water anywhere
  else is a difference.
- The proven one goes with `running_water_of`. It admits running water wherever the
  apply wrote air or flowing water. A turned cell is a difference for it.

A live rollback takes the selection that leaves fewer cells, and the proven one when
both leave the same number. A unit that the proven one leaves for turned soil is
reported like any other left unit, with the turned cell as `changed`. Where the proven
one is chosen and can't be used (a mod below 0.4.0, no record of the apply, or a request
that is too large), the rollback sends the exact one, with the findings that case has
without turned soil. A sandbox rollback sends every cell or none, so with a turned cell
it sends the exact one. Without turned soil the proven selection never leaves more, so
nothing changes. The engine doesn't look up the apply when the exact selection leaves
fewer. It chooses once for each submission, after the read.

A `support_removed` failure can lead to another attempt, which reads and chooses again.
Both selections leave every unit with a cell beside a place that the mod has named. Whether
that attempt is sent is judged in the selection that the failed one sent, whichever one is
chosen now: it has to leave more cells than it did, or the run ends with that failure. An
unchanged world always gives more, since a unit that was sent is now beside a named place.
The chosen selection can leave as many cells as the failed attempt, or fewer, where it is
the other one.

A transaction that takes the exact selection for turned soil can fail with
`expectation_failed` at a cell where the apply wrote air or flowing water. `AE6007` is
then followed by `AE6022` in place of `AE6020`, on any protocol. `findings.txt` gives that
finding for a failed water cell beside a turned one.

## Reading a rollback receipt

The rollback request's `expect` may be one of the three blocks where the apply's
`write` is one of them, with the limits on properties and payload given above. A
request that names `running_water_of` admits no such cell. An engine from before this
rule refuses a store that holds such a receipt.

[`rolled-back-turned-soil`](../receipt/README.md#cases) is a store with such a receipt.
The apply laid two layers of grass. At the rollback, the covered layer is dirt and one
cell of the open layer is snowy.
The [rollback case](../rollback/README.md#cases) of the same name runs it through `ae`.
