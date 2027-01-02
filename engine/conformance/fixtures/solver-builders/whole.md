# Whole-element ownership cases

The rows in `whole/cases.jsonl` give the exact observation and the complete positions, if
available. The digest covers the ordered position and observed state pairs.

The [contract](../../../../contracts/whole-ownership.md) defines R-BUILDER-25 through
R-BUILDER-28. The lifecycle cases use a synthetic element that writes a single cell.
Keep both saved solutions, even when only one is named by the design.

| History | Expected answer or replay |
|---|---|
| Before the first apply | Complete, empty |
| Apply the first solution | The first solution stays current, and a new query sees the written cell |
| Move, apply and save a solution at the new place | A query sees the new cell |
| Roll back the move | A query sees the old cell. The newer solution is stale |
| Roll back the first apply | Complete, empty. A solution that saw the old cell is stale |
| Refuse the store after the second rollback and restore it | Unavailable, then empty. Each transition is stale |
| Rename the target | The new name has no writes |
| Exclude a candidate from the capture | Unavailable with its position, even with other qualifying cells |
| Remove or damage the plan needed to trace a share | Unavailable with its position |
| Apply a different solution under the same name | Its gain makes the earlier solution stale |
| Change and revert an unrelated design input | A gain loses and regains its proof |
| Use the same local name in another assembly or dimension | Only the selected identity and dimension contribute |
| Ask the list overload alone | No whole-element observation |

## Cost trial

From `engine`, run `./gradlew :engine:test --tests "*OwnedTrialTest" -PwholeOwnershipCost=1000000`.
Each case creates ten merged receipts and a checked index once. Fresh readers answer one
point, the whole question and its replay. The uniform case runs at 2 GiB and 4 GiB. The mixed
case reads a protocol snapshot with alternating states at 2 GiB. The sampler reports JVM
heap use at one millisecond intervals and excludes fixture construction. Set
`wholeOwnershipCost=2000000` to check twenty receipts at 2 GiB.
