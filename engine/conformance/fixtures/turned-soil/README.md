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
in every cell of every unit sent, so a turned cell can't be sent with it. When a cell
that the rollback sends has turned, the whole inverse goes without `running_water_of`:
soil as read, water as read at the cells the apply's `running_water` lists, and
everything else exact. The engine doesn't look up the apply for such a rollback. It
chooses the form once for each submission, after the read. Without turned soil nothing
changes.

On a sandbox this loses nothing, since the inverse with `running_water_of` would fail
at the turned cell. A live rollback could have left the unit of the turned cell and
sent the rest with `running_water_of`. It sends that unit instead, so running water at
a cell the apply doesn't list is a difference, and the unit that holds it is left.

A turned cell in a unit that is left doesn't count. With `running_water_of`, a unit
that holds a turned cell is left for any change that would leave it without, running
water included.

A transaction sent without `running_water_of` because of turned soil can fail with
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
