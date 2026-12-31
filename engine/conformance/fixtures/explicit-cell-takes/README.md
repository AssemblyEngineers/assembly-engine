# Explicit cell take fixtures

These cases exercise [explicit cell takes](../../../../contracts/explicit-cell-takes.md).
The notation describes lowered cells and member values.

## Common inputs

Enable the world feature for takes. Use two invented kinds, `slablet` and `insetlet`. Each sets the listed positions with an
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
| Unnamed third | `b a d`, with `d` an unrelated `slablet` | `d` wins at `p` by ordinary source order. No take appears in the plan or review. |
| Unrelated conflict | `b a / d` | The declaration cannot settle the conflict between `a` and `d`. Both get AE3004 `structure`, no write at `p` and the plan blocks. No take appears. |
| Solved pair | Make `b` solvable and compare `b a` with and without the declaration | Neither gives AE3006 because `a` names `b`. Only the explicit case records a take. |
| Ordinary loss | `b d` with solved `b` and no references | Both get AE3006 `taken_from_solved` listing only `p` and naming the other. `d` owns `p` and the plan builds. |
| Remove declaration | Recompile Before with the take disabled, same snapshot and index | `b` owns both cells. No explicit evidence survives. Re-enable and reproduce Before byte for byte. |
| Remove taker | Delete `a` from Split and recompile | `b` owns both cells. No explicit evidence. |

In Before, After and Split both cells are writes from dirt, with no AE3004 or AE3006.
Compare awards and evidence across different sources. Compare complete bytes only for
identical sources and inputs, since the model hash covers the source files.

## Validation and composition

Each declaration error blocks the plan with a finding that says what to change.
Check the same text and participants in every source order. Use AE3004 only for
an ordinary conflict among survivors.

| Case | Input | Expected |
|---|---|---|
| Wrong cell | `b` sets only `q`, `d` sets `p` to the same block as `b` | Block at `a`, identifying `base`, `b` and `p`. No successful take. Repeat with `b` skipping `p` conditionally. |
| Missing cells | `a` declares a take through `base` for `p` and `q` in one cells form, `b` sets neither | One finding at `a` names `base`, `b` and both positions. For Wrong cell the message tells the designer to move the inset to a cell of `b` or remove the take. |
| Invalid member | Use an absent member, a member of another declaration, a list, a record field, a raw name, or `base = a` | Reject each declaration. No arbitrary setter can become the target. |
| Different assembly | Resolve `base` to an element of a second assembly at the same position | Refuse the declaration. A take cannot settle a conflict between assemblies. |
| Default | Omit `base` where its kind supplies `b` as default | Same result as Before. Without the take the default gives no priority. |
| Target kinds | Replace `b` with a box setter, a locked library element and a part bound to a host in turn | Each sets `p` in the assembly. The result at `p` is the same as Before. |
| Lower standing | Give `a` envelope standing and leave `b` at structure | Block at `a`. The message tells the designer to use equal standing or remove the take. No take is recorded. |
| Higher standing | Give `b` envelope standing and leave `a` at structure | `a` wins by standing with no take recorded. |
| Equal content | Give both setters the same structure block, then the same envelope block. Repeat with the taker renamed `z` so `b` sorts first. | The taker wins even when ordinary selection by name would choose `b`. Verify ownership as well as content. |
| First name | Use yielding earth, then air, then equal firm earth. Rename `a` to `z`. | The taker wins over `b` at equal standing. Without the declaration `b` wins by name. |
| Shared rules | Use an overlay on a surface, then two mergeable overlays. Run each with and without the declaration. | With the declaration `a` alone wins the pair. Without it preserve surface co-ownership or merged properties and co-ownership. Repeat with scoped roles to check their restrictions. |
| Chain | `c` is a `slablet`, `b` is an `insetlet` taking `c` at `p`. Run all six source orders and put each element in a separate file. | `a` wins at `p`, `b` keeps `q`. Show `a > b` and `b > c`, never a direct `a > c`. Remove just `b > c` in the split case and check the conflict with `c`. |
| Unrelated file | `d a / b` | `a` wins over `d` by order and the evidence shows `a > b`. Removing `a` exposes AE3004 at `d` and `b`. |
| Competing takes | `a` and `c` both take `b` at `p`, in one file and in separate files | Block on ambiguity. Reverse the order and check the same participants. |
| Duplicate or two targets | Repeat `a > b`, then replace the duplicate with `a > c` at the same cell | Identical declarations collapse to one take. Reject two distinct targets. |
| Cycles | `a > b`, `b > a`, then `a > b`, `b > c`, `c > a` | Refuse at the earliest stage that sees the cycle. No winning write. |
| Placement | Offset or rotate the taking form so its local origin lands at `p`. Repeat with a second stamp at `q`. | Both positions carry the take. Remove `q` from `b` and check the missing-cell finding at `q`. |
| Held setter | Give either party a separate invalid cell. Repeat with a live scoped claim at `p`. | Preserve the ordinary hold and claim checks. For a held or refused target report only the existing reason. No successful apply or AE3006 for the held pair. |
| Paired blocks and support | Take only one half of a paired block, then a cell needed to support another block | Each plan blocks under the existing checks. The take cannot authorize the unsafe result. |

## Solve, drift and handover

Use a solved `slablet` `b` that sets both cells and uses the original ground in its
solution. Give `p` and `q` different plain ground states. Compare the target's
answers and result with a control build of `b` alone. Check the original states,
the target's own cells and the saved solution after each operation. Only the
taker's design changes between plans.

1. Build Split with the take already present on the first apply. Solve `b` again.
   At `p` the snapshot shows `b`'s block and state, `ownBlocks` includes `p`,
   `firstBlocks` gives the original ground and `builders` omits `p`, even though
   `b` never wrote there. Another element sees `a` and its block. Check the
   recorded answers and replay them against the same view.
   It sees neither the taker's name nor its design. Its solution matches the control.
   Plan again with the same snapshot content. There is no change to apply.
2. Repeat with `b` built first, then apply the take. Check the saved solution before
   solving again. Move `a` from `p` to `q`. The next plan restores `b` at `p` and
   records `a > b` at `q` only. Apply and check that both originals and the solution
   stay current. Check and drift expect `b` at `p` and `a` at `q`. A change by hand
   at `q` is drift against `a` alone.
3. Remove `a`, plan and apply. Both cells now hold `b`'s block and both originals
   remain the ground from before the first build. Remove `b` and check that the
   ground to restore is that original at each position.
4. Repeat with the two setters giving identical content. Applying the take transfers
   ownership to `a` without a block write. Removing `a` transfers it back to `b`
   without a block write. Verify both handovers in history, the original ground and
   the saved solution. Roll back each handover in reverse order and check the prior
   owner and unchanged block. Without an explicit take use the ordinary equal-content
   behavior.
5. Give `b` a connecting block at `q` whose side changes when `a` takes `p`.
   Apply the take and then give the cell back. Check the predicted state in
   both directions. The neighbor stays `b`'s, with no drift or stale solution.
6. Build `b`, apply the take, then change `b` to set only `q` and solve only
   `b`. The next plan blocks at `a` with the missing-cell finding for `base`,
   `b` and `p`.
7. Repeat the target's solve and saved-answer check using ownership history
   without the taker's plan. The target's evidence remains available.

## Plan, review and reversal

1. Apply Split with a snapshot at `p` containing a block with distinct state and payload.
   Verify the plan's `from` and the applied receipt against that exact content. Check
   the index for the winning role. Roll back and compare block, state, payload and
   ownership to the pre-plan values. The proposed block of `b` never stood at `p`.
2. Apply a plan of `b` alone first. Plan Split against that result, apply and replan
   against the new snapshot. Verify the same direct take in review even when the
   content is already in place. Roll back the second apply and check that `b`'s prior
   content and record return, including the original ground before either apply.
3. Run apply, check and rollback with the lowering component unavailable. Exercise
   partial application and an intervening edit under the existing receipt rules.
   Verify the inverse covers only changes actually applied and preserves refusal
   on intervening changes.
4. Read an ordinary old plan, then an explicit plan. Change just the target in the
   evidence with the original manifest and review intact. The reader must refuse
   the changed bytes. Test missing, duplicate and out-of-order records and an unknown
   element with recomputed fingerprints. Verify that no evidence file appears for
   an ordinary design or when an unrelated setter wins.
5. Compare every plan file, plan id, findings and review bytes for ordinary inputs
   against the existing [plan directory](../plan-directory/README.md) and
   [taken cells](../taken-cells/README.md) fixtures. Include a component compiled
   against the previous API. Recompile the new cases under different locales and
   seeds and compare exact bytes. Check that an engine below the required API level
   refuses the new component.
6. With the feature disabled, plan an ordinary design, then a design that declares
   a take but loses to `d`. Only the latter blocks and says how to enable the feature.
   Enable it and apply Split. Older `ae` and Studio readers refuse the world before
   comparing its history and name the required version. Check refusal of the
   unsupported plan file separately.
7. Enable the feature in a converted world. Check the notice that conversion
   cannot be undone afterward. Verify the seal with `features` reset to `[]`
   for comparison. Changes to other fields, identities or the archive still fail.
