# Explicit cell take fixtures

Proposed cases for the [draft contract](../../../../contracts/explicit-cell-takes.md).
These are inputs and expected observations for Coordination. The notation describes
lowered cells and member values. It leaves the API and serialized format open.

## Common inputs

Use two invented kinds, `slablet` and `insetlet`. Each sets the listed positions with an
unscoped structure body under its own role. Use a registry with distinct plain blocks for
`a`, `b`, `c` and `d`, with a stable floor below them. The snapshot holds dirt at
`p = (2, 1, 3)` and `q = (3, 1, 3)`. Use an empty ownership index, no other setters
and no findings from unrelated rules. Unless specified, each named element sets only
`p` to the block of its name.

`a` is an `insetlet` with the single element member `base = b`. Its lowerer explicitly
declares a take through `base` at `p`. `b` is a `slablet` that also sets `q`. A sequence
such as `a b` gives source order in one file. A slash starts a second file. `a > b`
denotes evidence that `a` took `b` at `p`. The evidence must identify the cell and
both names in the plan and the review of that plan.

## Required cases

| Case | Input | Expected |
|---|---|---|
| Before | `a b` | `a` alone owns `p`, `b` owns `q`, evidence `a > b`. |
| After | `b a` | Same awards and evidence as Before. |
| Split | `a / b` and `b / a` | Same awards and evidence in both assignments of the two files. |
| One position | `a b`, both also set `q` | `a` wins at `p`, `b` wins by source order at `q`. Only `p` has explicit evidence. |
| Reference alone | Keep `base = b` and omit the declaration | `a b` gives `b` the cell, `b a` gives `a` the cell. `a / b` gives both AE3004 `structure`, no write at `p` and a blocked plan. No explicit evidence. |
| Unnamed third | `b a d`, with `d` an unrelated `slablet` | `d` wins at `p` by ordinary source order. No evidence that `a` took `d`. |
| Unrelated conflict | `b a / d` | The declaration cannot settle the conflict between `a` and `d`. Both get AE3004 `structure`, no write at `p` and the plan blocks. |
| Solved pair | Make `b` solvable and compare `b a` with and without the declaration | Neither gives AE3006 because `a` names `b`. Only the explicit case records a take. |
| Ordinary loss | `b d` with solved `b` and no references | Both get AE3006 `taken_from_solved` listing only `p` and naming the other. `d` owns `p` and the plan builds. |
| Remove declaration | Recompile Before with the take disabled, same snapshot and index | `b` owns both cells. No explicit evidence survives. Re-enable and reproduce Before byte for byte. |
| Remove taker | Delete `a` from Split and recompile | `b` owns both cells. No explicit evidence. |

In Before, After and Split both cells are writes from dirt, with no AE3004 or AE3006.
Compare awards and evidence across different sources. Compare complete bytes only for
identical sources and inputs, since the model hash covers the source files.

## Cases for the open decisions

These expected outcomes follow the proposals in the draft. Fix them with the contract
before recording golden bytes.

| Case | Input | Proposed observation |
|---|---|---|
| Wrong cell | `b` sets only `q`, `d` sets `p` to the same block as `b` | Block at `a`, identifying `base`, `b` and `p`. No successful take. Repeat with `b` skipping `p` conditionally. |
| Invalid member | Use an absent member, a member of another declaration, a raw name, or `base = a` | Reject each declaration. No arbitrary setter can become the target. |
| Default | Omit `base` where its kind supplies `b` as default | Same result as Before if defaults qualify. Without the take the default gives no priority. |
| Different standings | Give `a` envelope standing, then give `b` envelope standing instead | Structure wins in each direction if the declaration is ignored. If rejected, block at `a`. Neither case records a take. |
| Equal content | Give both setters the same structure block, then the same envelope block. Repeat with the taker renamed `z` so `b` sorts first. | The taker wins even when ordinary selection by name would choose `b`. Verify ownership as well as content. |
| Shared rules | Use an overlay on a surface, then two mergeable overlays. Run each with and without the declaration. | With the declaration `a` alone wins the pair. Without it preserve surface co-ownership or merged properties and co-ownership. Repeat with scoped roles to check their restrictions. |
| Chain | `c` is a `slablet`, `b` is an `insetlet` taking `c` at `p`. Run all six source orders and put each element in a separate file. | `a` wins at `p`, `b` keeps `q`. Show `a > b` and `b > c`, never a direct `a > c`. Remove just `b > c` in the split case and check the conflict with `c`. |
| Unrelated file | `d a / b` | Under survivor composition `a` wins over `d` by order. Under preservation of the original cross-file conflict the plan blocks. |
| Competing takes | `a` and `c` both take `b` at `p`, in one file and in separate files | Block on ambiguity. Reverse the order and check the same participants. |
| Duplicate or two targets | Repeat `a > b`, then replace the duplicate with `a > c` at the same cell | Decide whether identical declarations collapse. Reject two distinct targets. |
| Cycles | `a > b`, `b > a`, then `a > b`, `b > c`, `c > a` | Refuse deterministically in either order with no winning write. Record whether validation or composition detects the cycle. |
| Placement | Offset or rotate the taking form so its local origin lands at `p`. Repeat with a second stamp at `q`. | Match the final site position. Decide whether each stamp carries a declaration and how to handle a stamp outside the target. |
| Held setter | Give either party a separate invalid cell. Repeat with a live scoped claim at `p`. | Preserve the ordinary hold and claim checks. Decide whether a held target invalidates the take. No successful apply or AE3006 for the held pair. |

## Plan, review and reversal

1. Apply Split with a snapshot at `p` containing a block with distinct state and payload.
   Verify the plan's `from` and the applied receipt against that exact content. Check
   the index for the winning role. Roll back and compare block, state, payload and
   ownership to the pre-plan values. The proposed block of `b` never stood at `p`.
2. Apply a plan of `b` alone first. Plan Split against that result, apply and replan
   against the new snapshot. Verify the same direct take in review even when the
   content is already in place. Roll back the second apply and check that `b`'s prior
   content and record return. Repeat with identical content and different owners.
3. Run apply, check and rollback with the lowering component unavailable. Exercise
   partial application and an intervening edit under the existing receipt rules.
   Verify the inverse covers only changes actually applied and preserves refusal
   on intervening changes.
4. Read an ordinary old plan, then an explicit plan. Change just the target in the
   evidence with the original manifest and review intact. The reader must refuse
   the changed bytes. Test missing, duplicate and out-of-order records and an unknown
   element with recomputed fingerprints under the agreed schema.
5. Compare every plan file, plan id, findings and review bytes for ordinary inputs
   against the existing [plan directory](../plan-directory/README.md) and
   [taken cells](../taken-cells/README.md) fixtures. Include a component compiled
   against the previous API. Recompile the new cases under different locales and
   seeds and compare exact bytes. Check that an engine below the required API level
   refuses the new component.
