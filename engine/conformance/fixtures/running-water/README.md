# Running water in owned air

The fourth argument of `RoleDeclaration`, `runningWater`, defaults to false. The plan and
index manifests record it as `running_water` on the role, present only as true. A reader
refuses false or any other value. Older engines refuse a manifest with this field.

When the primary owner's role admits running water, a cell set to `minecraft:air` is in
place if it holds air or `minecraft:water` with a present, nonzero `level`. Falling water
counts. Source water, a solid block and water without a level differ. A cell that sets
another block, a cell with no owner and a cell under an ordinary role use the usual
comparison. A co-owner's role cannot change the result. A cell the design no longer sets
can be restored to its original block even when water runs through it.

Planning and the editor use the composed source. A checkpoint keeps `running_water` on
the sparse air cells of that role, including ones already in place. The editor reconstructs
the same result from the checkpoint. The solver sees the actual world and the same
ownership evidence as before.

An apply rechecks a confirmation of such air against the air it adopts. The running water
may have changed level, arrived or drained since the plan. A check uses the role in the
applied plan. Index diff and the judgments of which blocks still stand use the role in
the index. A merge takes the value in the plan for each role it declares, including an
omitted value, and keeps the role's id. A different class or scope still refuses the merge.

The cases use a component that sets air under `channel:flow` or `channel:dry` over a
stone floor. Each row gives the role, the block observed after the apply, the number
of writes when planned again, the check verdict and the number of drifted records.
Water is given by its level. The cases use the same snapshot for all three judgments.
The mixed plan and index use `roles.json` and `index-roles.json` as the exact role
tables. The old role is applied with a three-argument declaration, then upgraded
and downgraded while its id stays fixed. The taken cell exercises each winner
in turn. Moving the channel writes stone where the water ran and opens the new bed.

## Rollback

Each receipt can list `running_water`, the zero-based ordinals of its own request's
air writes under such a role, counting cells in unit order. The list is strictly
ascending and absent when empty. A reader refuses an empty list, a repeated or
descending ordinal, one outside the request or one naming a write other than air.
Older engines refuse a receipt with this field.

On protocol 0.2.0 or 0.3.0, the apply receipt alone authorizes a rollback to expect running water at a listed
cell. A later change to the role cannot authorize it retroactively. The rollback
reads those cells before sending, using the live rollback's existing read when
applicable. It expects the water at the level it read, or air when dry. The original
expectation stays in force for a source or a solid, so the sandbox transaction fails
and a live rollback leaves the unit. A sandbox rollback with no listed cell adds
no read, unless it reads for [turned soil](../turned-soil/README.md), the one solid
that another expectation can replace. Every inverse write must still equal the apply's
expectation.

A unit checks its expectations again in the tick that writes it. If the water
drains or changes level before then, the transaction can fail with
`expectation_failed` and restore its earlier writes. An apply that writes over
water still expects the snapshot's level.

The engine requests 0.4.0 with `Assembly-Protocol` on each info read. The mod
defaults to 0.3.0 for older clients. The engine repeats the header on the inverse
lookup and submission only when the returned info supports them. A replacement
0.3.0 mod refuses the unfamiliar query or cell member before any write.

On protocol 0.4.0, rollback can expect air or running water in every inverse cell
whose apply wrote either, including air outside the listed cells, unless the exact
expectations leave fewer cells because of
[turned soil](../turned-soil/README.md#with-running-water). The engine looks
up the apply with `inverse=true` and checks the request fingerprint before sending.
The mod checks the original journal line as well as the completed state. A missing
or different record, or an inverse larger than 64 MiB with the extra members,
leaves the older rules in force. Each eligible inverse cell keeps
the apply's exact write as its expectation and names the completed transaction
in `running_water_of`. The mod checks the inverse against its own journal, even
when the live rollback leaves whole units out. This affects neither comparisons
of restored cells nor the meaning of the receipt's `running_water` list.

The two-batch case in `RunningWaterRollbackTest` clears 4,097 cells. A rollback
expects air in the last cell. Water arrives before the first check and drains
between the two writes. The last cell still gets its stone back. The same rule
applies to a small rollback while water is draining. A source or a placed block
in that cell fails the second check and the mod restores the first batch, including
the actual water level it held. Water outside the inverse can still move with the
game's ticks. A later comparison can report a difference while it drains.

The failed rollback cases in `findings.txt` name the cell where the apply wrote
air. After `AE6007` and any `AE6019`, `AE6020` gives the reason that the server
used an exact expectation, or `changed` when it verified the inverse and still
found a difference. The mod can report only the cells it checked and names in
the failure. An ordinary expectation failure alone adds no finding. A plan with
marked air or an explicit water write can have flowing water outside the marked
path. The failure may name such an air cell, including on a repeat attempt.

On 0.4.0, `AE6021` warns when the server cannot prove the inverse or the extra
members would make the request too large. The engine checks the actual canonical
bytes before publishing a receipt, selects whole units again for an exact live
rollback and reports the warning before sending. This applies even when the
exact rollback succeeds. A body that still exceeds the limit is refused before
submission, with no prepared receipt.

The rollback receipt lists only sent air writes for which the plan and index
prove that the undo restores an earlier owner under a role that admits running
water. The list serves only to compare the restored cells against a later snapshot.
Unowned air and air without proof of that ownership are compared exactly. Water
still draining there counts as a difference until a later snapshot shows air.

The scripted sandbox reads level 11 at a cell cleared from stone, after no
snapshot held that level. A second case reads air. The live server reads level
12 at three cells in two units. The ordinary cell in the first unit leaves both
cells of that unit behind. Only the remaining cell gets a fresh expectation.
The inverse of a stone cover restores a channel's air under its earlier owner.
The same cover over unowned air gives no such evidence.
